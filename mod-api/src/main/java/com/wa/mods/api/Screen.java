package com.wa.mods.api;

/** Builds a settings screen's content. {@code sub} is empty for the entry's root, else a subscreen key. */
public interface Screen {
    void build(ScreenUi ui, String sub);

    /** Toolbar title for a subscreen; null keeps the entry's title. */
    default String title(String sub) {
        return null;
    }
}
