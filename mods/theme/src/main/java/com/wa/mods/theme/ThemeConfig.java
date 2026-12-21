package com.wa.mods.theme;

import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.util.SparseIntArray;

import java.util.Arrays;

/** Resolved visual theme: colors, text scale, font and wallpaper, plus a signature for cheap change checks. */
final class ThemeConfig {
    final boolean enabled;
    final int surfaceBgColor;
    final int surfaceElevatedColor;
    final int toolbarBgColor;
    final int toolbarTitleColor;
    final int primaryTextColor;
    final int secondaryTextColor;
    final int accentColor;
    final int fabBgColor;
    final int outgoingBubbleColor;
    final int incomingBubbleColor;
    final int chatWallpaperBgColor;
    final int linkAndTickColor;
    final int textScalePct;
    final Typeface customTypeface;
    final Bitmap chatWallpaperBitmap;
    final SparseIntArray colorOverrides;
    final int signature;

    ThemeConfig(boolean enabled, int surfaceBgColor, int surfaceElevatedColor, int toolbarBgColor,
                int toolbarTitleColor, int primaryTextColor, int secondaryTextColor, int accentColor,
                int fabBgColor, int outgoingBubbleColor, int incomingBubbleColor, int chatWallpaperBgColor,
                int linkAndTickColor, int textScalePct, Typeface customTypeface, Bitmap chatWallpaperBitmap,
                SparseIntArray colorOverrides) {
        this.enabled = enabled;
        this.surfaceBgColor = surfaceBgColor;
        this.surfaceElevatedColor = surfaceElevatedColor;
        this.toolbarBgColor = toolbarBgColor;
        this.toolbarTitleColor = toolbarTitleColor;
        this.primaryTextColor = primaryTextColor;
        this.secondaryTextColor = secondaryTextColor;
        this.accentColor = accentColor;
        this.fabBgColor = fabBgColor;
        this.outgoingBubbleColor = outgoingBubbleColor;
        this.incomingBubbleColor = incomingBubbleColor;
        this.chatWallpaperBgColor = chatWallpaperBgColor;
        this.linkAndTickColor = linkAndTickColor;
        this.textScalePct = Math.max(80, Math.min(140, textScalePct));
        this.customTypeface = customTypeface;
        this.chatWallpaperBitmap = chatWallpaperBitmap;
        this.colorOverrides = colorOverrides != null ? colorOverrides : new SparseIntArray();
        this.signature = Arrays.hashCode(new int[] {
                enabled ? 1 : 0, surfaceBgColor, surfaceElevatedColor, toolbarBgColor, toolbarTitleColor,
                primaryTextColor, secondaryTextColor, accentColor, fabBgColor, outgoingBubbleColor,
                incomingBubbleColor, chatWallpaperBgColor, linkAndTickColor, this.textScalePct,
                customTypeface != null ? customTypeface.hashCode() : 0,
                chatWallpaperBitmap != null ? chatWallpaperBitmap.hashCode() : 0
        });
    }

    static final ThemeConfig DISABLED = new ThemeConfig(
            false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 100, null, null, null);
}
