package com.wa.mods.api;

import android.content.Context;
import android.view.View;

/**
 * Builds one settings screen, Android-settings style: scope headers, rows and dividers. Rows are
 * appended in call order. Rich panels (the inspector's overlays) are drawn by the mod itself on the
 * activity window and do not use this.
 */
public interface ScreenUi {
    /** A list row; chain its trailing element and click, then {@link Row#add()}. */
    Row row(String icon, CharSequence label);

    /** Small grey section header. */
    void scope(String title);

    void divider();

    /** Multi-line explanatory text. */
    void note(CharSequence text);

    /** Escape hatch: append an arbitrary view (e.g. a search field or color panel). */
    void custom(View view);

    /** Open a subscreen of the same entry; {@code sub} is passed back to {@link Screen#build}. */
    void open(String sub);

    /** Go back one screen. */
    void back();

    /** Rebuild this screen in place (after the mod changed state it shows). */
    void rebuild();

    /** Ask the user for a file; the picked content is handed to {@code callback}. */
    void pickFile(String mimeType, FilePick callback);

    /** Offer a file for the user to save; {@code writer} fills its bytes. */
    void exportFile(String suggestedName, Exporter writer);

    /** Confirmation dialog before a destructive action. */
    void confirm(String title, String message, Runnable onConfirm);

    /** The host Context the screen is drawn with. */
    Context context();

    /** Long, selectable text in a dialog, with a "Copiar" button. */
    void textDialog(String title, CharSequence text);

    void toast(CharSequence text);

    /** True when the current screen palette is dark. */
    boolean dark();
}
