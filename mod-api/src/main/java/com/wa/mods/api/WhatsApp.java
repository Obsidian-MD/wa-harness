package com.wa.mods.api;

import android.content.Context;

/** The hosted WhatsApp. */
public interface WhatsApp {
    /** Loads WhatsApp's classes. */
    ClassLoader classLoader();

    /** Path of WhatsApp's base APK. */
    String apkPath();

    long versionCode();

    /** WhatsApp's own Context (its files and cache dirs), or null before WhatsApp has started. */
    Context context();
}
