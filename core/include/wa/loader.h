/*
 * Header: loader.h
 * Purpose: ELF64 binary loader, segment mapper, relocation engine, and symbol lookup.
 *
 * Invariants & Architectural Context:
 * - Loads Android ELF64 shared objects into host virtual memory without /system/bin/linker.
 * - Segments are mapped straight from the file whenever the ELF alignment allows it, so the
 *   module shows up in /proc/self/maps with its real path (exactly like the system linker).
 *   Code that inspects its own mappings sees what it would see on a stock install.
 * - dlopen/dlsym/dlclose/dlerror/dladdr calls issued by loaded modules are bridged: names the
 *   registered library resolver can provide are loaded by this loader; everything else falls
 *   through to the host dynamic linker.
 */

#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <elf.h>
#include <link.h>

/* Android uses RELA on 64-bit ABIs and REL on 32-bit ones. */
#if defined(__LP64__)
typedef ElfW(Rela) wa_rel_t;
#else
typedef ElfW(Rel) wa_rel_t;
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    const char* symbol;
    uintptr_t func;
} wa_symbol_override_t;

typedef struct {
    char path[512];
    const char* name; /* basename inside path */

    uintptr_t base_addr;
    size_t total_size;
    bool file_backed;

    ElfW(Ehdr)* ehdr;
    ElfW(Phdr)* phdr;

    ElfW(Sym)* dynsym;
    char* dynstr;
    size_t num_dynsym;

    wa_rel_t* rela;
    size_t num_rela;

    wa_rel_t* plt_rela;
    size_t num_plt_rela;

    uintptr_t* relr; /* DT_RELR: packed relative relocations (modern NDK) */
    size_t num_relr;

    void (**init_array)(void);
    size_t num_init_array;
} wa_module_t;

/**
 * Resolver used by the dlopen bridge. Given a library basename (e.g. "libfoo.so"), writes
 * the path of a file that contains it and returns true, or returns false to let the host
 * linker handle the request.
 */
typedef bool (*wa_loader_resolver_fn)(const char* soname, char* out_path, size_t out_size);

void wa_loader_set_resolver(wa_loader_resolver_fn fn);

/**
 * Optional interposer for dlsym() calls made by loaded modules on bridged handles. Receives the
 * module basename, the symbol and its real address; returns the address to hand back.
 */
typedef void* (*wa_loader_dlsym_hook_fn)(const char* module, const char* symbol, void* addr);

void wa_loader_set_dlsym_hook(wa_loader_dlsym_hook_fn fn);

/**
 * Loads an ELF64 shared object (.so) into virtual memory, performs symbol binding
 * and relocations, and executes static initialization routines (.init_array).
 *
 * Returns 0 on success, or negative error code on failure.
 */
int wa_loader_load(wa_module_t* mod, const char* path, const wa_symbol_override_t* overrides,
                   size_t overrides_count);

/* Load flags for wa_loader_load_ex. */
#define WA_LOAD_ANONYMOUS 1 /* copy into anonymous memory: no file path in /proc/self/maps */

int wa_loader_load_ex(wa_module_t* mod, const char* path, const wa_symbol_override_t* overrides,
                      size_t overrides_count, int flags);

/**
 * Looks up exported symbol address by name within loaded module.
 * Returns pointer to symbol or NULL if not found.
 */
void* wa_loader_symbol(wa_module_t* mod, const char* symbol_name);

/**
 * Searches all loaded ELF modules for an exported symbol by name.
 * Returns pointer to symbol or NULL if not found.
 */
void* wa_loader_lookup_global(const char* symbol_name);

/**
 * Redirects every GOT/PLT/vtable slot of `mod` bound to `symbol` to `replacement` (data writes
 * only; code is never modified). *original receives the previous target. Returns slots changed.
 */
size_t wa_loader_hook_symbol(wa_module_t* mod, const char* symbol, void* replacement,
                             void** original);

/**
 * Same as wa_loader_hook_symbol, for a library already loaded by the system linker, found by
 * the suffix of its path (e.g. "/libwhatsapp.so"). Returns the number of slots rewritten
 * (0 when the library is not loaded yet or does not import the symbol).
 */
size_t wa_loader_hook_loaded_symbol(const char* lib_suffix, const char* symbol, void* replacement,
                                    void** original);

/** True when a library whose path ends with lib_suffix is loaded by the system linker. */
bool wa_loader_is_lib_loaded(const char* lib_suffix);

/** Returns the loaded module with the given basename, or NULL. */
wa_module_t* wa_loader_find_module(const char* name);

/** Returns the loaded module whose image contains addr, or NULL. */
wa_module_t* wa_loader_module_for_addr(const void* addr);

#ifdef __cplusplus
}
#endif
