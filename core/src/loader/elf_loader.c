/*
 * Module: elf_loader.c
 * Purpose: Standalone ELF shared object loader, dynamic linker, and relocator.
 *
 * Invariants & Architectural Context:
 * - PT_LOAD segments are mmap'ed directly from the file (MAP_PRIVATE) when the ELF layout is
 *   page-congruent, so /proc/self/maps shows the real path. Otherwise (e.g. 4 KB-aligned ELF
 *   on a 16 KB-page kernel) the bytes are copied into an anonymous mapping.
 * - Resolves symbols using a strict hierarchy:
 *   1. Caller-provided overrides, then the built-in dl* bridge.
 *   2. Previously mapped modules (e.g. libc++_shared.so).
 *   3. Host system libraries via dlsym(RTLD_DEFAULT).
 * - Applies RELATIVE / ABS / GLOB_DAT / JUMP_SLOT relocations for the build architecture (RELA on
 *   64-bit, REL with the addend stored in the slot on 32-bit), then DT_RELR, and executes
 *   DT_INIT_ARRAY constructors in order.
 * - Enforces W^X: image is RW during relocation, then each segment gets its p_flags.
 */

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include "wa/loader.h"
#include "wa/log.h"
#include <dlfcn.h>
#include <link.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#if defined(__LP64__)
#define WA_ELFCLASS ELFCLASS64
#define WA_DT_REL DT_RELA
#define WA_DT_RELSZ DT_RELASZ
#define WA_R_SYM(info) ELF64_R_SYM(info)
#define WA_R_TYPE(info) ELF64_R_TYPE(info)
#define WA_ADDEND(r, slot) ((uintptr_t)(r)->r_addend)
/* shortcut: REL slots lose their addend once relocated, so 32-bit hooks assume addend 0 (true for
 * function pointers); keep a copy of the addends at load time if data pointers need hooking. */
#define WA_HOOK_ADDEND(r) ((uintptr_t)(r)->r_addend)
#else
#define WA_ELFCLASS ELFCLASS32
#define WA_DT_REL DT_REL
#define WA_DT_RELSZ DT_RELSZ
#define WA_R_SYM(info) ELF32_R_SYM(info)
#define WA_R_TYPE(info) ELF32_R_TYPE(info)
#define WA_ADDEND(r, slot) (*(slot))
#define WA_HOOK_ADDEND(r) ((uintptr_t)0)
#endif

#if defined(__aarch64__)
enum { WA_EM = EM_AARCH64, WA_R_RELATIVE = 1027, WA_R_ABS = 257, WA_R_GLOB_DAT = 1025, WA_R_JUMP_SLOT = 1026 };
#elif defined(__x86_64__)
enum { WA_EM = EM_X86_64, WA_R_RELATIVE = 8, WA_R_ABS = 1, WA_R_GLOB_DAT = 6, WA_R_JUMP_SLOT = 7 };
#elif defined(__arm__)
enum { WA_EM = EM_ARM, WA_R_RELATIVE = 23, WA_R_ABS = 2, WA_R_GLOB_DAT = 21, WA_R_JUMP_SLOT = 22 };
#elif defined(__i386__)
enum { WA_EM = EM_386, WA_R_RELATIVE = 8, WA_R_ABS = 1, WA_R_GLOB_DAT = 6, WA_R_JUMP_SLOT = 7 };
#else
#error "unsupported architecture"
#endif

#define PAGE_SZ ((uintptr_t)sysconf(_SC_PAGESIZE))
#define ALIGN_PAGE_DOWN(x) ((uintptr_t)(x) & ~(PAGE_SZ - 1))
#define ALIGN_PAGE_UP(x) (((uintptr_t)(x) + PAGE_SZ - 1) & ~(PAGE_SZ - 1))

#define MAX_LOADED_MODULES 32
static wa_module_t* s_loaded_modules[MAX_LOADED_MODULES];
static size_t s_num_loaded_modules = 0;
static pthread_mutex_t s_dl_mutex = PTHREAD_MUTEX_INITIALIZER;
static wa_loader_resolver_fn s_resolver = NULL;
static wa_loader_dlsym_hook_fn s_dlsym_hook = NULL;
static __thread const char* s_dl_error = NULL;
static __thread char s_dl_error_buf[256];

static const wa_symbol_override_t* builtin_override(const char* name);

void wa_loader_set_resolver(wa_loader_resolver_fn fn) {
    s_resolver = fn;
}

void wa_loader_set_dlsym_hook(wa_loader_dlsym_hook_fn fn) {
    s_dlsym_hook = fn;
}

static uintptr_t find_override(const char* name, const wa_symbol_override_t* overrides,
                               size_t overrides_count) {
    if (overrides) {
        for (size_t i = 0; i < overrides_count; i++) {
            if (strcmp(overrides[i].symbol, name) == 0) {
                return overrides[i].func;
            }
        }
    }
    const wa_symbol_override_t* b = builtin_override(name);
    return b ? b->func : 0;
}

static uintptr_t resolve_symbol_address(const char* name) {
    for (size_t m = 0; m < s_num_loaded_modules; m++) {
        void* sym = wa_loader_symbol(s_loaded_modules[m], name);
        if (sym) {
            return (uintptr_t)sym;
        }
    }
    return (uintptr_t)dlsym(RTLD_DEFAULT, name);
}

static void apply_relocations(wa_module_t* mod, wa_rel_t* rela, size_t num_rela,
                              const wa_symbol_override_t* overrides, size_t overrides_count) {
    if (!rela) {
        return;
    }

    for (size_t i = 0; i < num_rela; i++) {
        wa_rel_t* r = &rela[i];
        uint32_t type = WA_R_TYPE(r->r_info);
        uint32_t sym_idx = WA_R_SYM(r->r_info);
        uintptr_t* target = (uintptr_t*)(mod->base_addr + r->r_offset);

        if (type == WA_R_RELATIVE) {
            *target = mod->base_addr + WA_ADDEND(r, target);
            continue;
        }

        uintptr_t sym_val = 0;
        if (sym_idx != 0) {
            ElfW(Sym)* sym = &mod->dynsym[sym_idx];
            const char* sym_name = (sym->st_name != 0) ? (mod->dynstr + sym->st_name) : NULL;

            if (sym_name && sym_name[0] != '\0') {
                sym_val = find_override(sym_name, overrides, overrides_count);
            }
            if (!sym_val) {
                if (sym->st_shndx != SHN_UNDEF) {
                    sym_val = mod->base_addr + sym->st_value;
                } else if (sym_name) {
                    sym_val = resolve_symbol_address(sym_name);
                    if (!sym_val && ELF64_ST_BIND(sym->st_info) != STB_WEAK) {
                        WA_LOG_WARN("loader", "Unresolved symbol: '%s' (module '%s')", sym_name,
                                    mod->name);
                    }
                }
            }
        }

        if (type == WA_R_ABS) {
            *target = sym_val + WA_ADDEND(r, target);
        } else if (type == WA_R_GLOB_DAT || type == WA_R_JUMP_SLOT) {
            if (sym_val) {
                *target = sym_val;
            }
        }
    }
}

/*
 * Maps every PT_LOAD of the file into [base, base + total). Tries file-backed mappings first;
 * falls back to copying when offsets are not congruent with the host page size.
 */
static bool map_segments(wa_module_t* mod, int fd, const ElfW(Phdr)* phdr, int phnum,
                         size_t file_size, bool anonymous) {
    /* anonymous: copy into anonymous memory so the file path never appears in /proc/self/maps. */
    bool congruent = !anonymous;
    for (int i = 0; congruent && i < phnum; i++) {
        if (phdr[i].p_type == PT_LOAD &&
            ((phdr[i].p_vaddr - phdr[i].p_offset) & (PAGE_SZ - 1)) != 0) {
            congruent = false;
        }
    }

    for (int i = 0; i < phnum; i++) {
        const ElfW(Phdr)* ph = &phdr[i];
        if (ph->p_type != PT_LOAD) {
            continue;
        }
        if (ph->p_offset + ph->p_filesz > file_size) {
            WA_LOG_ERROR("loader", "Segment %d exceeds file size in '%s'", i, mod->path);
            return false;
        }

        uintptr_t seg_addr = mod->base_addr + ph->p_vaddr;
        uintptr_t file_end = seg_addr + ph->p_filesz;
        uintptr_t mem_end = seg_addr + ph->p_memsz;

        if (congruent && ph->p_filesz > 0) {
            uintptr_t map_start = ALIGN_PAGE_DOWN(seg_addr);
            off_t map_off = (off_t)ALIGN_PAGE_DOWN(ph->p_offset);
            size_t map_len = ALIGN_PAGE_UP(file_end) - map_start;
            void* p = mmap((void*)map_start, map_len, PROT_READ | PROT_WRITE,
                           MAP_PRIVATE | MAP_FIXED, fd, map_off);
            if (p == MAP_FAILED) {
                WA_LOG_ERROR("loader", "File mmap failed for segment %d of '%s': %s", i, mod->path,
                             strerror(errno));
                return false;
            }
            /* Zero the tail of the last file page that belongs to .bss */
            if (mem_end > file_end) {
                uintptr_t page_end = ALIGN_PAGE_UP(file_end);
                uintptr_t zero_end = mem_end < page_end ? mem_end : page_end;
                memset((void*)file_end, 0, zero_end - file_end);
            }
        } else if (ph->p_filesz > 0) {
            if (pread(fd, (void*)seg_addr, ph->p_filesz, (off_t)ph->p_offset) !=
                (ssize_t)ph->p_filesz) {
                WA_LOG_ERROR("loader", "pread failed for segment %d of '%s'", i, mod->path);
                return false;
            }
        }

        /* Whole .bss pages stay in the anonymous (zeroed) reservation. */
    }
    mod->file_backed = congruent;
    return true;
}

/*
 * DT_RELR: relative relocations packed as a bitmap (modern NDK default). Each table entry is
 * either an address word (bit 0 clear) that rebases that slot and seeds a cursor, or a bitmap
 * (bit 0 set) whose set bits rebase the following word-size-minus-one words. Each rebase adds the
 * load bias.
 */
static void apply_relr(wa_module_t* mod) {
    uintptr_t* where = NULL;
    for (size_t i = 0; i < mod->num_relr; i++) {
        uintptr_t entry = mod->relr[i];
        if ((entry & 1) == 0) {
            where = (uintptr_t*)(mod->base_addr + entry);
            *where++ += mod->base_addr;
        } else {
            for (uintptr_t* w = where; (entry >>= 1) != 0; w++) {
                if (entry & 1) *w += mod->base_addr;
            }
            where += 8 * sizeof(uintptr_t) - 1;
        }
    }
}

int wa_loader_load(wa_module_t* mod, const char* path, const wa_symbol_override_t* overrides,
                   size_t overrides_count) {
    return wa_loader_load_ex(mod, path, overrides, overrides_count, 0);
}

int wa_loader_load_ex(wa_module_t* mod, const char* path, const wa_symbol_override_t* overrides,
                      size_t overrides_count, int flags) {
    if (!mod || !path) {
        return -EINVAL;
    }
    memset(mod, 0, sizeof(wa_module_t));
    snprintf(mod->path, sizeof(mod->path), "%s", path);
    const char* slash = strrchr(mod->path, '/');
    mod->name = slash ? slash + 1 : mod->path;

    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        int err = errno;
        WA_LOG_ERROR("loader", "Failed opening module file: path='%s', error='%s'", path,
                     strerror(err));
        return -err;
    }
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size < (off_t)sizeof(ElfW(Ehdr))) {
        close(fd);
        return -EINVAL;
    }
    size_t file_size = (size_t)st.st_size;

    ElfW(Ehdr) ehdr;
    if (pread(fd, &ehdr, sizeof(ehdr), 0) != (ssize_t)sizeof(ehdr) ||
        memcmp(ehdr.e_ident, ELFMAG, SELFMAG) != 0 || ehdr.e_ident[EI_CLASS] != WA_ELFCLASS ||
        ehdr.e_machine != WA_EM) {
        WA_LOG_ERROR("loader", "ELF header does not match this ABI: path='%s'", path);
        close(fd);
        return -ENOEXEC;
    }

    size_t ph_size = (size_t)ehdr.e_phnum * sizeof(ElfW(Phdr));
    ElfW(Phdr)* phdr = (ElfW(Phdr)*)malloc(ph_size);
    if (!phdr || pread(fd, phdr, ph_size, (off_t)ehdr.e_phoff) != (ssize_t)ph_size) {
        free(phdr);
        close(fd);
        return -EIO;
    }

    uintptr_t min_vaddr = UINTPTR_MAX;
    uintptr_t max_vaddr = 0;
    for (int i = 0; i < ehdr.e_phnum; i++) {
        if (phdr[i].p_type == PT_LOAD) {
            if (phdr[i].p_vaddr < min_vaddr) min_vaddr = phdr[i].p_vaddr;
            if (phdr[i].p_vaddr + phdr[i].p_memsz > max_vaddr)
                max_vaddr = phdr[i].p_vaddr + phdr[i].p_memsz;
        }
    }
    min_vaddr = ALIGN_PAGE_DOWN(min_vaddr);
    max_vaddr = ALIGN_PAGE_UP(max_vaddr);
    mod->total_size = max_vaddr - min_vaddr;

    /* Reserve the whole image (anonymous, zeroed, RW). File-backed segments overlay it;
     * copy mode and .bss use it directly. */
    void* map = mmap(NULL, mod->total_size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS,
                     -1, 0);
    if (map == MAP_FAILED) {
        int err = errno;
        WA_LOG_ERROR("loader", "mmap reservation failed: path='%s', bytes=%zu, error='%s'", path,
                     mod->total_size, strerror(err));
        free(phdr);
        close(fd);
        return -err;
    }
    mod->base_addr = (uintptr_t)map - min_vaddr;

    if (!map_segments(mod, fd, phdr, ehdr.e_phnum, file_size, (flags & WA_LOAD_ANONYMOUS) != 0)) {
        munmap(map, mod->total_size);
        free(phdr);
        close(fd);
        return -EIO;
    }
    close(fd);

    /* Headers live inside the first PT_LOAD (offset 0) for every Android .so. */
    mod->ehdr = (ElfW(Ehdr)*)mod->base_addr;
    mod->phdr = (ElfW(Phdr)*)(mod->base_addr + ehdr.e_phoff);
    free(phdr);
    phdr = mod->phdr;

    ElfW(Dyn)* dynamic = NULL;
    for (int i = 0; i < ehdr.e_phnum; i++) {
        if (phdr[i].p_type == PT_DYNAMIC) {
            dynamic = (ElfW(Dyn)*)(mod->base_addr + phdr[i].p_vaddr);
            break;
        }
    }

    if (dynamic) {
        for (ElfW(Dyn)* d = dynamic; d->d_tag != DT_NULL; d++) {
            switch (d->d_tag) {
                case DT_HASH: {
                    uint32_t* hash_table = (uint32_t*)(mod->base_addr + d->d_un.d_ptr);
                    mod->num_dynsym = hash_table[1];
                    break;
                }
                case 0x6ffffef5: /* DT_GNU_HASH */ {
                    if (mod->num_dynsym) break; /* DT_HASH already gave the exact count */
                    uint32_t* gnu_hash = (uint32_t*)(mod->base_addr + d->d_un.d_ptr);
                    uint32_t nbuckets = gnu_hash[0];
                    uint32_t symoffset = gnu_hash[1];
                    uint32_t bloom_size = gnu_hash[2];
                    uintptr_t* bloom = (uintptr_t*)(gnu_hash + 4);
                    uint32_t* buckets = (uint32_t*)(bloom + bloom_size);
                    uint32_t* chains = buckets + nbuckets;
                    uint32_t max_sym = 0;
                    for (uint32_t b = 0; b < nbuckets; b++) {
                        if (buckets[b] > max_sym) max_sym = buckets[b];
                    }
                    if (max_sym >= symoffset) {
                        while ((chains[max_sym - symoffset] & 1) == 0) {
                            max_sym++;
                        }
                        mod->num_dynsym = max_sym + 1;
                    }
                    break;
                }
                case DT_STRTAB:
                    mod->dynstr = (char*)(mod->base_addr + d->d_un.d_ptr);
                    break;
                case DT_SYMTAB:
                    mod->dynsym = (ElfW(Sym)*)(mod->base_addr + d->d_un.d_ptr);
                    break;
                case WA_DT_REL:
                    mod->rela = (wa_rel_t*)(mod->base_addr + d->d_un.d_ptr);
                    break;
                case WA_DT_RELSZ:
                    mod->num_rela = d->d_un.d_val / sizeof(wa_rel_t);
                    break;
                case DT_JMPREL:
                    mod->plt_rela = (wa_rel_t*)(mod->base_addr + d->d_un.d_ptr);
                    break;
                case DT_PLTRELSZ:
                    mod->num_plt_rela = d->d_un.d_val / sizeof(wa_rel_t);
                    break;
                case DT_INIT_ARRAY:
                    mod->init_array = (void (**)(void))(mod->base_addr + d->d_un.d_ptr);
                    break;
                case DT_INIT_ARRAYSZ:
                    mod->num_init_array = d->d_un.d_val / sizeof(void*);
                    break;
                case 36:           /* DT_RELR */
                case 0x6fffe000:   /* DT_ANDROID_RELR */
                    mod->relr = (uintptr_t*)(mod->base_addr + d->d_un.d_ptr);
                    break;
                case 35:           /* DT_RELRSZ */
                case 0x6fffe001:   /* DT_ANDROID_RELRSZ */
                    mod->num_relr = d->d_un.d_val / sizeof(uintptr_t);
                    break;
                default:
                    break;
            }
        }
    }

    apply_relocations(mod, mod->rela, mod->num_rela, overrides, overrides_count);
    apply_relocations(mod, mod->plt_rela, mod->num_plt_rela, overrides, overrides_count);
    apply_relr(mod);

    /* Enforce W^X: apply proper page protections to all PT_LOAD segments */
    for (int i = 0; i < ehdr.e_phnum; i++) {
        if (phdr[i].p_type == PT_LOAD) {
            uintptr_t seg_start = ALIGN_PAGE_DOWN(mod->base_addr + phdr[i].p_vaddr);
            uintptr_t seg_end = ALIGN_PAGE_UP(mod->base_addr + phdr[i].p_vaddr + phdr[i].p_memsz);
            int prot = 0;
            if (phdr[i].p_flags & PF_R) prot |= PROT_READ;
            if (phdr[i].p_flags & PF_W) prot |= PROT_WRITE;
            if (phdr[i].p_flags & PF_X) prot |= PROT_EXEC;
            mprotect((void*)seg_start, seg_end - seg_start, prot);
        }
    }
#if defined(__aarch64__) || defined(__arm__)
    __builtin___clear_cache((char*)map, (char*)map + mod->total_size);
#endif

    pthread_mutex_lock(&s_dl_mutex);
    if (s_num_loaded_modules < MAX_LOADED_MODULES) {
        s_loaded_modules[s_num_loaded_modules++] = mod;
    }
    pthread_mutex_unlock(&s_dl_mutex);

    if (mod->init_array && mod->num_init_array > 0) {
        WA_LOG_DEBUG("loader", "Executing init_array constructors: count=%zu, module='%s'",
                     mod->num_init_array, mod->name);
        for (size_t i = 0; i < mod->num_init_array; i++) {
            /* 0 and -1 are both "no-op" markers in init arrays */
            if (mod->init_array[i] && (uintptr_t)mod->init_array[i] != UINTPTR_MAX) {
                mod->init_array[i]();
            }
        }
    }

    WA_LOG_INFO("loader", "Loaded '%s': base=0x%lx, size=%zu, mapping=%s", mod->path,
                (unsigned long)mod->base_addr, mod->total_size,
                mod->file_backed ? "file" : "copy");
    return 0;
}

void* wa_loader_symbol(wa_module_t* mod, const char* symbol_name) {
    if (!mod || !mod->dynsym || !mod->dynstr || !symbol_name) {
        return NULL;
    }

    for (size_t i = 0; i < mod->num_dynsym; i++) {
        ElfW(Sym)* s = &mod->dynsym[i];
        if (s->st_name != 0 && s->st_shndx != SHN_UNDEF) {
            const char* name = mod->dynstr + s->st_name;
            if (strcmp(name, symbol_name) == 0) {
                return (void*)(mod->base_addr + s->st_value);
            }
        }
    }
    return NULL;
}

void* wa_loader_lookup_global(const char* symbol_name) {
    if (!symbol_name || symbol_name[0] == '\0') {
        return NULL;
    }
    for (size_t m = 0; m < s_num_loaded_modules; m++) {
        void* sym = wa_loader_symbol(s_loaded_modules[m], symbol_name);
        if (sym) {
            return sym;
        }
    }
    return NULL;
}

wa_module_t* wa_loader_find_module(const char* name) {
    if (!name) return NULL;
    for (size_t m = 0; m < s_num_loaded_modules; m++) {
        if (strcmp(s_loaded_modules[m]->name, name) == 0) {
            return s_loaded_modules[m];
        }
    }
    return NULL;
}

wa_module_t* wa_loader_module_for_addr(const void* addr) {
    uintptr_t a = (uintptr_t)addr;
    for (size_t m = 0; m < s_num_loaded_modules; m++) {
        wa_module_t* mod = s_loaded_modules[m];
        if (a >= mod->base_addr && a < mod->base_addr + mod->total_size) {
            return mod;
        }
    }
    return NULL;
}

static bool is_our_handle(const void* h) {
    for (size_t m = 0; m < s_num_loaded_modules; m++) {
        if ((const void*)s_loaded_modules[m] == h) return true;
    }
    return false;
}

/*
 * Runtime interposition: rewrites every relocation slot of `mod` (GOT, PLT GOT, vtables and other
 * pointer tables) that binds to `symbol`. Only data is written, never code, so code hashes stay
 * intact. *original receives the slot's previous target, so repeated hooks chain.
 */
static size_t hook_table(wa_module_t* mod, wa_rel_t* rela, size_t n, const char* symbol,
                         uintptr_t replacement, uintptr_t* previous) {
    size_t hits = 0;
    for (size_t i = 0; rela && i < n; i++) {
        uint32_t type = WA_R_TYPE(rela[i].r_info);
        uint32_t idx = WA_R_SYM(rela[i].r_info);
        if (!idx || (type != WA_R_GLOB_DAT && type != WA_R_JUMP_SLOT && type != WA_R_ABS)) continue;
        const ElfW(Sym)* sym = &mod->dynsym[idx];
        if (!sym->st_name || strcmp(mod->dynstr + sym->st_name, symbol) != 0) continue;
        uintptr_t* slot = (uintptr_t*)(mod->base_addr + rela[i].r_offset);
        uintptr_t addend = type == WA_R_ABS ? WA_HOOK_ADDEND(&rela[i]) : 0;
        uintptr_t value = replacement + addend;
        if (!*previous) *previous = *slot - addend;
        __atomic_store_n(slot, value, __ATOMIC_RELEASE);
        hits++;
    }
    return hits;
}

size_t wa_loader_hook_symbol(wa_module_t* mod, const char* symbol, void* replacement,
                             void** original) {
    if (!mod || !symbol || !replacement) return 0;
    uintptr_t previous = 0;
    pthread_mutex_lock(&s_dl_mutex);
    size_t hits = hook_table(mod, mod->plt_rela, mod->num_plt_rela, symbol, (uintptr_t)replacement,
                             &previous);
    hits += hook_table(mod, mod->rela, mod->num_rela, symbol, (uintptr_t)replacement, &previous);
    pthread_mutex_unlock(&s_dl_mutex);
    if (original) *original = (void*)previous;
    WA_LOG_INFO("loader", "hook '%s' in %s: %zu slot(s)", symbol, mod->name, hits);
    return hits;
}

/*
 * Same interposition for libraries loaded by the system linker (e.g. WhatsApp's Superpack .so).
 * Bionic leaves DT_* pointers unrelocated, so every address below is dlpi_addr + value. The GOT
 * may sit in RELRO, so the slot's page is made writable; it is left writable because restoring
 * read-only would break a page that was writable to begin with (a .got outside RELRO).
 */
typedef struct {
    const char* lib_suffix;
    const char* symbol;
    uintptr_t replacement;
    uintptr_t previous;
    size_t hits;
    int lib_found;
} wa_loaded_hook_job_t;

static int ends_with(const char* s, const char* suffix) {
    size_t ls = strlen(s), lx = strlen(suffix);
    return ls >= lx && strcmp(s + ls - lx, suffix) == 0;
}

static void hook_loaded_table(ElfW(Addr) base, const wa_rel_t* rela, size_t n, const ElfW(Sym)* symtab,
                              const char* strtab, wa_loaded_hook_job_t* job) {
    long page = sysconf(_SC_PAGESIZE);
    for (size_t i = 0; rela && i < n; i++) {
        uint32_t type = WA_R_TYPE(rela[i].r_info);
        uint32_t idx = WA_R_SYM(rela[i].r_info);
        if (!idx || (type != WA_R_GLOB_DAT && type != WA_R_JUMP_SLOT)) continue;
        if (strcmp(strtab + symtab[idx].st_name, job->symbol) != 0) continue;
        uintptr_t* slot = (uintptr_t*)(base + rela[i].r_offset);
        if (*slot == job->replacement) continue;
        void* start = (void*)((uintptr_t)slot & ~(uintptr_t)(page - 1));
        if (mprotect(start, (size_t)page, PROT_READ | PROT_WRITE) != 0) continue;
        if (!job->previous) job->previous = *slot;
        __atomic_store_n(slot, job->replacement, __ATOMIC_RELEASE);
        job->hits++;
    }
}

static int hook_loaded_cb(struct dl_phdr_info* info, size_t size, void* data) {
    (void)size;
    wa_loaded_hook_job_t* job = (wa_loaded_hook_job_t*)data;
    if (!info->dlpi_name || !ends_with(info->dlpi_name, job->lib_suffix)) return 0;
    job->lib_found = 1;
    if (!job->symbol) return 0;
    const ElfW(Dyn)* dyn = NULL;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = (const ElfW(Dyn)*)(info->dlpi_addr + info->dlpi_phdr[i].p_vaddr);
        }
    }
    if (!dyn) return 0;
    const ElfW(Sym)* symtab = NULL;
    const char* strtab = NULL;
    const wa_rel_t *jmprel = NULL, *rela = NULL;
    size_t jmprel_sz = 0, rela_sz = 0;
    for (; dyn->d_tag != DT_NULL; dyn++) {
        switch (dyn->d_tag) {
            case DT_SYMTAB: symtab = (const ElfW(Sym)*)(info->dlpi_addr + dyn->d_un.d_ptr); break;
            case DT_STRTAB: strtab = (const char*)(info->dlpi_addr + dyn->d_un.d_ptr); break;
            case DT_JMPREL: jmprel = (const wa_rel_t*)(info->dlpi_addr + dyn->d_un.d_ptr); break;
            case DT_PLTRELSZ: jmprel_sz = dyn->d_un.d_val; break;
            case WA_DT_REL: rela = (const wa_rel_t*)(info->dlpi_addr + dyn->d_un.d_ptr); break;
            case WA_DT_RELSZ: rela_sz = dyn->d_un.d_val; break;
            default: break;
        }
    }
    if (!symtab || !strtab) return 0;
    hook_loaded_table(info->dlpi_addr, jmprel, jmprel_sz / sizeof(wa_rel_t), symtab, strtab, job);
    hook_loaded_table(info->dlpi_addr, rela, rela_sz / sizeof(wa_rel_t), symtab, strtab, job);
    return 0;
}

size_t wa_loader_hook_loaded_symbol(const char* lib_suffix, const char* symbol, void* replacement,
                                    void** original) {
    if (!lib_suffix || !symbol || !replacement) return 0;
    wa_loaded_hook_job_t job = {lib_suffix, symbol, (uintptr_t)replacement, 0, 0, 0};
    pthread_mutex_lock(&s_dl_mutex);
    dl_iterate_phdr(hook_loaded_cb, &job);
    pthread_mutex_unlock(&s_dl_mutex);
    if (original && job.previous) *original = (void*)job.previous;
    WA_LOG_INFO("loader", "hook '%s' in loaded *%s: %zu slot(s)", symbol, lib_suffix, job.hits);
    return job.hits;
}

bool wa_loader_is_lib_loaded(const char* lib_suffix) {
    if (!lib_suffix) return false;
    wa_loaded_hook_job_t job = {lib_suffix, NULL, 0, 0, 0, 0};
    dl_iterate_phdr(hook_loaded_cb, &job);
    return job.lib_found != 0;
}

/* ------------------------------------------------------------------------- */
/* dl* bridge used by loaded modules                                         */
/* ------------------------------------------------------------------------- */

static void* bridge_dlopen(const char* filename, int flags) {
    if (!filename) {
        return dlopen(NULL, flags);
    }
    const char* slash = strrchr(filename, '/');
    const char* base = slash ? slash + 1 : filename;

    pthread_mutex_lock(&s_dl_mutex);
    wa_module_t* existing = wa_loader_find_module(base);
    pthread_mutex_unlock(&s_dl_mutex);
    if (existing) {
        WA_LOG_DEBUG("loader", "dlopen('%s') -> already loaded module %p", filename,
                     (void*)existing);
        return existing;
    }

    char path[512];
    if (s_resolver && s_resolver(base, path, sizeof(path))) {
        wa_module_t* mod = (wa_module_t*)calloc(1, sizeof(wa_module_t));
        if (mod && wa_loader_load(mod, path, NULL, 0) == 0) {
            WA_LOG_INFO("loader", "dlopen('%s') -> loaded from '%s'", filename, path);
            return mod;
        }
        free(mod);
        snprintf(s_dl_error_buf, sizeof(s_dl_error_buf), "wa_loader: failed to load '%s'", path);
        s_dl_error = s_dl_error_buf;
        WA_LOG_ERROR("loader", "dlopen('%s'): resolver found '%s' but load failed", filename,
                     path);
        return NULL;
    }

    void* h = dlopen(filename, flags);
    WA_LOG_DEBUG("loader", "dlopen('%s') -> host %p", filename, h);
    return h;
}

static void* bridge_dlsym(void* handle, const char* symbol) {
    if (is_our_handle(handle)) {
        void* p = wa_loader_symbol((wa_module_t*)handle, symbol);
        if (!p) {
            snprintf(s_dl_error_buf, sizeof(s_dl_error_buf), "undefined symbol: %s",
                     symbol ? symbol : "(null)");
            s_dl_error = s_dl_error_buf;
        }
        WA_LOG_DEBUG("loader", "dlsym(%s, '%s') -> %p", ((wa_module_t*)handle)->name, symbol, p);
        if (p && s_dlsym_hook) {
            p = s_dlsym_hook(((wa_module_t*)handle)->name, symbol, p);
        }
        return p;
    }
    if (handle == RTLD_DEFAULT) {
        void* p = wa_loader_lookup_global(symbol);
        if (p) return p;
    }
    return dlsym(handle, symbol);
}

static int bridge_dlclose(void* handle) {
    if (is_our_handle(handle)) {
        return 0; /* modules stay resident for the process lifetime */
    }
    return dlclose(handle);
}

static char* bridge_dlerror(void) {
    if (s_dl_error) {
        const char* e = s_dl_error;
        s_dl_error = NULL;
        return (char*)e;
    }
    return dlerror();
}

static int bridge_dladdr(const void* addr, Dl_info* info) {
    wa_module_t* mod = wa_loader_module_for_addr(addr);
    if (!mod) {
        return dladdr(addr, info);
    }
    memset(info, 0, sizeof(*info));
    info->dli_fname = mod->path;
    info->dli_fbase = (void*)mod->base_addr;
    uintptr_t best = 0;
    for (size_t i = 0; mod->dynsym && i < mod->num_dynsym; i++) {
        ElfW(Sym)* s = &mod->dynsym[i];
        if (s->st_shndx == SHN_UNDEF || s->st_name == 0) continue;
        uintptr_t start = mod->base_addr + s->st_value;
        if (start <= (uintptr_t)addr && start > best &&
            (uintptr_t)addr < start + (s->st_size ? s->st_size : 1)) {
            best = start;
            info->dli_sname = mod->dynstr + s->st_name;
            info->dli_saddr = (void*)start;
        }
    }
    return 1;
}

static const wa_symbol_override_t s_builtin_overrides[] = {
    {"dlopen", (uintptr_t)bridge_dlopen},   {"dlsym", (uintptr_t)bridge_dlsym},
    {"dlclose", (uintptr_t)bridge_dlclose}, {"dlerror", (uintptr_t)bridge_dlerror},
    {"dladdr", (uintptr_t)bridge_dladdr},
};

static const wa_symbol_override_t* builtin_override(const char* name) {
    if (name[0] != 'd' || name[1] != 'l') return NULL;
    for (size_t i = 0; i < sizeof(s_builtin_overrides) / sizeof(s_builtin_overrides[0]); i++) {
        if (strcmp(s_builtin_overrides[i].symbol, name) == 0) return &s_builtin_overrides[i];
    }
    return NULL;
}
