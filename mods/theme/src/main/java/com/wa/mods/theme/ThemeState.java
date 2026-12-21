package com.wa.mods.theme;

/** Holds the active theme so the per-view layout guards can re-read it after relayout. */
final class ThemeState {
    static volatile ThemeConfig active = ThemeConfig.DISABLED;

    private ThemeState() {}
}
