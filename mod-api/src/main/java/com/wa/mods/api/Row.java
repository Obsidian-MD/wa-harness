package com.wa.mods.api;

/** A settings row. Set one trailing element and optionally a click, then call {@link #add()}. */
public interface Row {
    Row chevron();

    Row value(CharSequence text);

    Row swatch(int color);

    Row toggle(boolean checked, ToggleListener listener);

    /** Monospace, middle-ellipsized label (for @ids and class names). */
    Row mono();

    /** Red label and icon (for destructive rows). */
    Row danger();

    /** Tint the icon as "on" (green) or "off" (grey). */
    Row state(boolean on);

    Row onClick(Runnable action);

    /** Append the row to the screen. Terminal call. */
    Row add();
}
