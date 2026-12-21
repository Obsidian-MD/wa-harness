package com.wa.mods.api;

/**
 * Lets a mod place its own entries in the harness settings. A mod may reuse a built-in category
 * ({@code "debug"}, {@code "personalization"}, {@code "system"}) or create a new one; categories are
 * shown in {@code order} then alphabetically. Everything added is removed when the mod is disabled.
 */
public interface Settings {
    /** Create or update a category. Safe to call repeatedly with the same id. */
    void category(String categoryId, String title, int order);

    /**
     * Add a top-level entry.
     * @param icon name from the harness icon set (see {@code docs/mods/README.md}); unknown names draw blank.
     * @param state dot next to the entry; may be {@code null}.
     * @param screen builds the entry's screen when opened.
     */
    void entry(String categoryId, String key, String title, String icon, StateSupplier state, Screen screen);
}
