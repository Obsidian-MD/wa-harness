/*
 * Module: harness_jni.c
 * Purpose: JNI bridge for WA Harness (runtime initialization, /proc/self/maps inspection,
 *          and anonymous ELF module loading via wa_loader_load_ex).
 */

#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "wa/loader.h"
#include "wa/log.h"
#include "wa/mod_api.h"

#define WA_HARNESS_TAG "WaHarness"
#ifndef WA_HARNESS_VERSION
#define WA_HARNESS_VERSION "dev"
#endif
#define MAX_ANON_MODS 16

typedef struct {
    char id[64];
    char name[96];
    char version[32];
    uintptr_t base_addr;
    size_t total_size;
    int init_rc;
} wa_loaded_mod_record_t;

static wa_module_t g_anon_mods[MAX_ANON_MODS];
static wa_loaded_mod_record_t g_mod_records[MAX_ANON_MODS];
static size_t g_num_anon_mods = 0;
static wa_theme_override_t g_theme_override = {
    0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 0u, 100u
};

static char g_sandbox_dir[512] = {0};
static char g_base_apk_path[512] = {0};

static void wa_host_log_info(const char* tag, const char* msg) {
    WA_LOG_INFO(tag != NULL ? tag : WA_HARNESS_TAG, "%s", msg != NULL ? msg : "");
}

static void wa_host_set_theme_override(const wa_theme_override_t* theme) {
    if (theme == NULL) {
        return;
    }
    g_theme_override = *theme;
}

/* ---- v2 host services: WaTrace bridge and hooks on system-loaded libraries ---- */

#define MAX_PENDING_HOOKS 32

typedef struct {
    char lib_suffix[96];
    char symbol[96];
    void* replacement;
    void** original;
    size_t hits;
    int done; /* hooked, or the library is loaded and does not import the symbol */
} wa_pending_hook_t;

static JavaVM* g_vm = NULL;
static jclass g_trace_class = NULL;
static jmethodID g_trace_emit = NULL;
static volatile int g_native_trace_on = 0;
static pthread_key_t g_attach_key;
static pthread_mutex_t g_hooks_lock = PTHREAD_MUTEX_INITIALIZER;
static wa_pending_hook_t g_hooks[MAX_PENDING_HOOKS];
static size_t g_num_hooks = 0;

static void wa_detach_thread(void* unused) {
    (void)unused;
    if (g_vm != NULL) (*g_vm)->DetachCurrentThread(g_vm);
}

static JNIEnv* wa_env_for_current_thread(void) {
    JNIEnv* env = NULL;
    if (g_vm == NULL) return NULL;
    if ((*g_vm)->GetEnv(g_vm, (void**)&env, JNI_VERSION_1_6) == JNI_OK) return env;
    if ((*g_vm)->AttachCurrentThreadAsDaemon(g_vm, &env, NULL) != JNI_OK) return NULL;
    /* Native WhatsApp threads attached here are detached when they exit. */
    pthread_setspecific(g_attach_key, env);
    return env;
}

static void wa_host_trace_emit(const char* channel, const char* kind, const char* payload) {
    if (!g_native_trace_on || g_trace_class == NULL || channel == NULL || kind == NULL) return;
    JNIEnv* env = wa_env_for_current_thread();
    if (env == NULL) return;
    if ((*env)->PushLocalFrame(env, 4) != 0) return;
    jstring j_channel = (*env)->NewStringUTF(env, channel);
    jstring j_kind = (*env)->NewStringUTF(env, kind);
    jstring j_source = (*env)->NewStringUTF(env, "native");
    jstring j_payload = payload != NULL ? (*env)->NewStringUTF(env, payload) : NULL;
    if (j_channel != NULL && j_kind != NULL && j_source != NULL) {
        (*env)->CallStaticVoidMethod(env, g_trace_class, g_trace_emit, j_channel, j_kind, j_source, j_payload);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->PopLocalFrame(env, NULL);
}

static size_t wa_host_hook_loaded_symbol(const char* lib_suffix, const char* symbol, void* replacement,
                                         void** original) {
    if (lib_suffix == NULL || symbol == NULL || replacement == NULL) return 0;
    pthread_mutex_lock(&g_hooks_lock);
    size_t hits = 0;
    if (g_num_hooks < MAX_PENDING_HOOKS) {
        wa_pending_hook_t* h = &g_hooks[g_num_hooks++];
        snprintf(h->lib_suffix, sizeof(h->lib_suffix), "%s", lib_suffix);
        snprintf(h->symbol, sizeof(h->symbol), "%s", symbol);
        h->replacement = replacement;
        h->original = original;
        h->hits = wa_loader_hook_loaded_symbol(h->lib_suffix, h->symbol, replacement, original);
        h->done = h->hits > 0 || wa_loader_is_lib_loaded(h->lib_suffix);
        hits = h->hits;
    }
    pthread_mutex_unlock(&g_hooks_lock);
    return hits;
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void)reserved;
    g_vm = vm;
    pthread_key_create(&g_attach_key, wa_detach_thread);
    JNIEnv* env = NULL;
    if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) == JNI_OK) {
        jclass cls = (*env)->FindClass(env, "com/wa/harness/trace/WaTrace");
        if (cls != NULL) {
            g_trace_class = (jclass)(*env)->NewGlobalRef(env, cls);
            g_trace_emit = (*env)->GetStaticMethodID(env, cls, "emit",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V");
        }
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            g_trace_class = NULL;
        }
    }
    wa_log_init();
    wa_log_set_level(WA_LOG_LEVEL_DEBUG);
    WA_LOG_INFO(WA_HARNESS_TAG, "JNI_OnLoad initialized (%s, page_size=%ld)",
                WA_HARNESS_VERSION, sysconf(_SC_PAGESIZE));
    return JNI_VERSION_1_6;
}

JNIEXPORT jstring JNICALL Java_com_wa_harness_NativeBridge_nativeInit(
    JNIEnv* env, jclass clazz, jstring j_sandbox_dir, jstring j_base_apk_path,
    jobjectArray j_split_paths) {
    (void)clazz;

    if (j_sandbox_dir != NULL) {
        const char* s_dir = (*env)->GetStringUTFChars(env, j_sandbox_dir, NULL);
        if (s_dir != NULL) {
            snprintf(g_sandbox_dir, sizeof(g_sandbox_dir), "%s", s_dir);
            (*env)->ReleaseStringUTFChars(env, j_sandbox_dir, s_dir);

            char log_path[600];
            snprintf(log_path, sizeof(log_path), "%s/harness_native.log", g_sandbox_dir);
            wa_log_set_file(log_path);
        }
    }

    if (j_base_apk_path != NULL) {
        const char* b_path = (*env)->GetStringUTFChars(env, j_base_apk_path, NULL);
        if (b_path != NULL) {
            snprintf(g_base_apk_path, sizeof(g_base_apk_path), "%s", b_path);
            (*env)->ReleaseStringUTFChars(env, j_base_apk_path, b_path);
        }
    }

    jsize split_count = (j_split_paths != NULL) ? (*env)->GetArrayLength(env, j_split_paths) : 0;
    WA_LOG_INFO(WA_HARNESS_TAG, "nativeInit: sandbox=%s baseApk=%s splits=%d",
                g_sandbox_dir, g_base_apk_path, (int)split_count);

    for (jsize i = 0; i < split_count; i++) {
        jstring j_split = (jstring)(*env)->GetObjectArrayElement(env, j_split_paths, i);
        if (j_split != NULL) {
            const char* split_str = (*env)->GetStringUTFChars(env, j_split, NULL);
            if (split_str != NULL) {
                WA_LOG_INFO(WA_HARNESS_TAG, "  split[%d]=%s", (int)i, split_str);
                (*env)->ReleaseStringUTFChars(env, j_split, split_str);
            }
            (*env)->DeleteLocalRef(env, j_split);
        }
    }

    return (*env)->NewStringUTF(env, WA_HARNESS_VERSION);
}

JNIEXPORT jstring JNICALL Java_com_wa_harness_NativeBridge_nativeScanMaps(
    JNIEnv* env, jclass clazz, jstring j_filter) {
    (void)clazz;

    const char* filter = NULL;
    if (j_filter != NULL) {
        filter = (*env)->GetStringUTFChars(env, j_filter, NULL);
    }

    FILE* fp = fopen("/proc/self/maps", "r");
    if (fp == NULL) {
        if (filter != NULL) {
            (*env)->ReleaseStringUTFChars(env, j_filter, filter);
        }
        return (*env)->NewStringUTF(env, "ERROR: unable to open /proc/self/maps");
    }

    size_t cap = 65536;
    size_t used = 0;
    char* out = (char*)malloc(cap);
    if (out == NULL) {
        fclose(fp);
        if (filter != NULL) {
            (*env)->ReleaseStringUTFChars(env, j_filter, filter);
        }
        return (*env)->NewStringUTF(env, "ERROR: out of memory");
    }
    out[0] = '\0';

    char line[1024];
    int total_lines = 0;
    int matched_lines = 0;
    int truncated = 0;

    while (fgets(line, sizeof(line), fp) != NULL) {
        total_lines++;
        int match = 0;
        if (filter == NULL || filter[0] == '\0') {
            if (strstr(line, ".so") != NULL || strstr(line, ".apk") != NULL ||
                strstr(line, "com.whatsapp") != NULL || strstr(line, "r-xp") != NULL) {
                match = 1;
            }
        } else if (strstr(line, filter) != NULL) {
            match = 1;
        }

        if (match) {
            matched_lines++;
            size_t len = strlen(line);
            if (used + len + 128 >= cap) {
                if (cap < 262144) {
                    size_t new_cap = cap * 2;
                    char* grown = (char*)realloc(out, new_cap);
                    if (grown != NULL) {
                        out = grown;
                        cap = new_cap;
                    } else {
                        truncated = 1;
                        break;
                    }
                } else {
                    truncated = 1;
                    break;
                }
            }
            memcpy(out + used, line, len);
            used += len;
            out[used] = '\0';
        }
    }
    fclose(fp);

    if (filter != NULL) {
        (*env)->ReleaseStringUTFChars(env, j_filter, filter);
    }

    char footer[192];
    snprintf(footer, sizeof(footer),
             "\n[maps summary] total_lines=%d matched=%d truncated=%d\n",
             total_lines, matched_lines, truncated);

    size_t footer_len = strlen(footer);
    if (used + footer_len + 1 <= cap) {
        memcpy(out + used, footer, footer_len + 1);
    }

    jstring result = (*env)->NewStringUTF(env, out);
    free(out);
    return result;
}

JNIEXPORT jint JNICALL Java_com_wa_harness_NativeBridge_nativeLoadAnonymousMod(
    JNIEnv* env, jclass clazz, jstring j_mod_so_path) {
    (void)clazz;

    if (j_mod_so_path == NULL) {
        return -1;
    }
    if (g_num_anon_mods >= MAX_ANON_MODS) {
        WA_LOG_ERROR(WA_HARNESS_TAG, "Max anonymous mods reached (%d)", MAX_ANON_MODS);
        return -2;
    }

    const char* path = (*env)->GetStringUTFChars(env, j_mod_so_path, NULL);
    if (path == NULL) {
        return -3;
    }

    wa_module_t* mod = &g_anon_mods[g_num_anon_mods];
    wa_loaded_mod_record_t* rec = &g_mod_records[g_num_anon_mods];
    memset(mod, 0, sizeof(*mod));
    memset(rec, 0, sizeof(*rec));
    int rc = wa_loader_load_ex(mod, path, NULL, 0, WA_LOAD_ANONYMOUS);
    if (rc == 0) {
        rec->base_addr = mod->base_addr;
        rec->total_size = mod->total_size;
        snprintf(rec->id, sizeof(rec->id), "%s", mod->name != NULL ? mod->name : "unknown");
        snprintf(rec->name, sizeof(rec->name), "%s", rec->id);
        snprintf(rec->version, sizeof(rec->version), "%s", "0.0.0");
        rec->init_rc = 0;

        wa_mod_init_fn init_fn = (wa_mod_init_fn)wa_loader_symbol(mod, "wa_mod_init");
        if (init_fn != NULL) {
            /* Static: mods may keep the pointer and call back into it after init returns. */
            static wa_mod_host_t host;
            if (host.size == 0) {
                host.api_version = WA_MOD_API_VERSION;
                host.sandbox_dir = g_sandbox_dir;
                host.log_info = wa_host_log_info;
                host.set_theme_override = wa_host_set_theme_override;
                host.trace_emit = wa_host_trace_emit;
                host.hook_loaded_symbol = wa_host_hook_loaded_symbol;
                host.size = (uint32_t)sizeof(host);
            }

            wa_mod_info_t info;
            memset(&info, 0, sizeof(info));
            info.size = (uint32_t)sizeof(info);
            rec->init_rc = init_fn(&host, &info);
            if (info.id != NULL) {
                snprintf(rec->id, sizeof(rec->id), "%s", info.id);
            }
            if (info.name != NULL) {
                snprintf(rec->name, sizeof(rec->name), "%s", info.name);
            }
            if (info.version != NULL) {
                snprintf(rec->version, sizeof(rec->version), "%s", info.version);
            }
        }

        g_num_anon_mods++;
        WA_LOG_INFO(WA_HARNESS_TAG,
                    "Loaded anonymous mod id=%s ver=%s at base=0x%lx size=%zu init_rc=%d",
                    rec->id, rec->version, (unsigned long)mod->base_addr, mod->total_size,
                    rec->init_rc);
    } else {
        WA_LOG_ERROR(WA_HARNESS_TAG, "Failed to load anonymous mod %s (rc=%d)", path, rc);
    }

    (*env)->ReleaseStringUTFChars(env, j_mod_so_path, path);
    return (jint)rc;
}

JNIEXPORT jintArray JNICALL Java_com_wa_harness_NativeBridge_nativeGetThemeOverride(
    JNIEnv* env, jclass clazz) {
    (void)clazz;
    jint values[14];
    values[0] = (jint)g_theme_override.enabled;
    values[1] = (jint)g_theme_override.surface_bg_color;
    values[2] = (jint)g_theme_override.surface_elevated_color;
    values[3] = (jint)g_theme_override.toolbar_bg_color;
    values[4] = (jint)g_theme_override.toolbar_title_color;
    values[5] = (jint)g_theme_override.primary_text_color;
    values[6] = (jint)g_theme_override.secondary_text_color;
    values[7] = (jint)g_theme_override.accent_color;
    values[8] = (jint)g_theme_override.fab_bg_color;
    values[9] = (jint)g_theme_override.outgoing_bubble_color;
    values[10] = (jint)g_theme_override.incoming_bubble_color;
    values[11] = (jint)g_theme_override.chat_wallpaper_bg_color;
    values[12] = (jint)g_theme_override.link_and_tick_color;
    values[13] = (jint)(g_theme_override.text_scale_pct != 0 ? g_theme_override.text_scale_pct : 100u);

    jintArray arr = (*env)->NewIntArray(env, 14);
    if (arr != NULL) {
        (*env)->SetIntArrayRegion(env, arr, 0, 14, values);
    }
    return arr;
}

JNIEXPORT jstring JNICALL Java_com_wa_harness_NativeBridge_nativeGetLoadedModsSummary(
    JNIEnv* env, jclass clazz) {
    (void)clazz;
    char buf[4096];
    size_t used = 0;
    buf[0] = '\0';

    for (size_t i = 0; i < g_num_anon_mods; i++) {
        const wa_loaded_mod_record_t* rec = &g_mod_records[i];
        int n = snprintf(buf + used, sizeof(buf) - used,
                         "%s%s (%s v%s) base=0x%lx size=%zu init_rc=%d",
                         i == 0 ? "" : "\n",
                         rec->id, rec->name, rec->version,
                         (unsigned long)rec->base_addr, rec->total_size, rec->init_rc);
        if (n < 0 || (size_t)n >= sizeof(buf) - used) {
            break;
        }
        used += (size_t)n;
    }

    return (*env)->NewStringUTF(env, buf);
}

JNIEXPORT void JNICALL Java_com_wa_harness_NativeBridge_nativeSetNativeTrace(JNIEnv* env, jclass clazz,
                                                                            jboolean enabled) {
    (void)env;
    (void)clazz;
    g_native_trace_on = enabled ? 1 : 0;
}

/* Retries every hook whose library was not loaded yet; returns how many are still pending. */
JNIEXPORT jint JNICALL Java_com_wa_harness_NativeBridge_nativeApplyPendingHooks(JNIEnv* env, jclass clazz) {
    (void)env;
    (void)clazz;
    jint pending = 0;
    pthread_mutex_lock(&g_hooks_lock);
    for (size_t i = 0; i < g_num_hooks; i++) {
        wa_pending_hook_t* h = &g_hooks[i];
        if (!h->done) {
            h->hits = wa_loader_hook_loaded_symbol(h->lib_suffix, h->symbol, h->replacement, h->original);
            h->done = h->hits > 0 || wa_loader_is_lib_loaded(h->lib_suffix);
        }
        if (!h->done) pending++;
    }
    pthread_mutex_unlock(&g_hooks_lock);
    return pending;
}

JNIEXPORT jstring JNICALL Java_com_wa_harness_NativeBridge_nativeGetNativeHookSummary(JNIEnv* env,
                                                                                     jclass clazz) {
    (void)clazz;
    char out[2048];
    size_t len = 0;
    out[0] = 0;
    pthread_mutex_lock(&g_hooks_lock);
    for (size_t i = 0; i < g_num_hooks && len < sizeof(out) - 160; i++) {
        const char* state = g_hooks[i].hits > 0 ? "" : g_hooks[i].done ? " (sem esse import)" : " (pendente)";
        len += (size_t)snprintf(out + len, sizeof(out) - len, "%s*%s: %zu slot(s)%s\n", g_hooks[i].symbol,
                                g_hooks[i].lib_suffix, g_hooks[i].hits, state);
    }
    pthread_mutex_unlock(&g_hooks_lock);
    return (*env)->NewStringUTF(env, out);
}
