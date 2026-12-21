/*
 * Module: wa_mod_probe.c
 * Purpose: Probe mod loaded anonymously via WA_LOAD_ANONYMOUS to validate
 *          /proc/self/maps invisibility and WDS/Conversation visual theme overrides.
 */

#include <stddef.h>
#include <string.h>
#include "wa/mod_api.h"

__attribute__((visibility("default")))
int wa_mod_init(const wa_mod_host_t* host, wa_mod_info_t* out_info) {
    if (out_info != NULL && out_info->size >= sizeof(wa_mod_info_t)) {
        out_info->api_version = WA_MOD_API_VERSION;
        out_info->id = "wa_mod_probe";
        out_info->name = "WA Visual Probe Mod";
        out_info->version = "0.3.0";
    }

    if (host == NULL || host->api_version < WA_MOD_API_VERSION) {
        return -1;
    }

    if (host->log_info != NULL) {
        host->log_info("WaModProbe", "wa_mod_probe initialized anonymously via WA_LOAD_ANONYMOUS");
    }

    if (host->set_theme_override != NULL) {
        wa_theme_override_t theme;
        memset(&theme, 0, sizeof(theme));
        theme.enabled = 1u;
        theme.toolbar_bg_color = 0xFF1A2238u;
        theme.toolbar_title_color = 0xFFE6ECFFu;
        theme.accent_color = 0xFF7C4DFFu;
        theme.fab_bg_color = 0xFF7C4DFFu;
        theme.outgoing_bubble_color = 0xFF3B2D7Au;
        theme.incoming_bubble_color = 0xFF1F273Bu;
        theme.chat_wallpaper_bg_color = 0xFF0E1320u;
        theme.link_and_tick_color = 0xFF9E8CFFu;
        theme.text_scale_pct = 100u;
        host->set_theme_override(&theme);
    }

    return 0;
}
