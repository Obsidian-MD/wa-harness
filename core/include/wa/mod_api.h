/*
 * Header: mod_api.h
 * Purpose: Versioned C ABI contract between WA Harness and anonymously loaded mods (.so).
 */

#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define WA_MOD_API_VERSION 2u

typedef struct {
    uint32_t enabled;                /* 0 = disabled, non-zero = apply overrides */
    uint32_t surface_bg_color;       /* ARGB, 0 = unchanged */
    uint32_t surface_elevated_color; /* ARGB, 0 = unchanged */
    uint32_t toolbar_bg_color;       /* ARGB, 0 = unchanged */
    uint32_t toolbar_title_color;    /* ARGB, 0 = unchanged */
    uint32_t primary_text_color;     /* ARGB, 0 = unchanged */
    uint32_t secondary_text_color;   /* ARGB, 0 = unchanged */
    uint32_t accent_color;           /* ARGB, 0 = unchanged */
    uint32_t fab_bg_color;           /* ARGB, 0 = unchanged */
    uint32_t outgoing_bubble_color;  /* ARGB, 0 = unchanged */
    uint32_t incoming_bubble_color;  /* ARGB, 0 = unchanged */
    uint32_t chat_wallpaper_bg_color;/* ARGB, 0 = unchanged */
    uint32_t link_and_tick_color;    /* ARGB, 0 = unchanged */
    uint32_t text_scale_pct;         /* 100 = default scale */
} wa_theme_override_t;

typedef struct {
    uint32_t size;
    uint32_t api_version;
    const char* sandbox_dir;
    void (*log_info)(const char* tag, const char* msg);
    void (*set_theme_override)(const wa_theme_override_t* theme);
    /* v2: appended fields; mods built for v1 never read past set_theme_override. Check `size`. */
    /* Emits a WaTrace event; payload is UTF-8 text (usually JSON). No-op while capture is off. */
    void (*trace_emit)(const char* channel, const char* kind, const char* payload);
    /* Hooks `symbol` in a library loaded by the system linker; retried by the host until it loads. */
    size_t (*hook_loaded_symbol)(const char* lib_suffix, const char* symbol, void* replacement,
                                 void** original);
} wa_mod_host_t;

typedef struct {
    uint32_t size;
    uint32_t api_version;
    const char* id;
    const char* name;
    const char* version;
} wa_mod_info_t;

/* `host` stays valid for the life of the process: mods may keep the pointer. */
typedef int (*wa_mod_init_fn)(const wa_mod_host_t* host, wa_mod_info_t* out_info);

#ifdef __cplusplus
}
#endif
