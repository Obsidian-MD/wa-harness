package com.wa.mods.theme;

import android.content.res.Resources;
import android.util.SparseIntArray;
import android.util.TypedValue;

/**
 * Dynamically resolves theme color resource IDs from base WhatsApp Resources/Theme at runtime
 * using stable Android framework attributes and resolved PackageManager theme IDs (no hardcoded 0x7f IDs).
 */
final class WdsTokenResolver {

    public static final class TokenPair {
        public final int semanticId;
        public final int leafId;
        public final boolean resolved;

        TokenPair(int semanticId, int leafId, boolean resolved) {
            this.semanticId = semanticId;
            this.leafId = leafId;
            this.resolved = resolved;
        }
    }

    public static final class ResolvedTokens {
        public final TokenPair surfaceBg;
        public final TokenPair surfaceElevated;
        public final TokenPair surfaceSecondary;
        public final TokenPair primaryText;
        public final TokenPair secondaryText;
        public final TokenPair brandAccent;
        public final TokenPair brandBright;
        public final TokenPair outgoingBubble;
        public final TokenPair incomingBubble;
        public final TokenPair wallpaperBg;
        public final TokenPair linkAndTick;
        public final int resolvedFromThemeCount;

        ResolvedTokens(
                TokenPair surfaceBg,
                TokenPair surfaceElevated,
                TokenPair surfaceSecondary,
                TokenPair primaryText,
                TokenPair secondaryText,
                TokenPair brandAccent,
                TokenPair brandBright,
                TokenPair outgoingBubble,
                TokenPair incomingBubble,
                TokenPair wallpaperBg,
                TokenPair linkAndTick,
                int resolvedFromThemeCount) {
            this.surfaceBg = surfaceBg;
            this.surfaceElevated = surfaceElevated;
            this.surfaceSecondary = surfaceSecondary;
            this.primaryText = primaryText;
            this.secondaryText = secondaryText;
            this.brandAccent = brandAccent;
            this.brandBright = brandBright;
            this.outgoingBubble = outgoingBubble;
            this.incomingBubble = incomingBubble;
            this.wallpaperBg = wallpaperBg;
            this.linkAndTick = linkAndTick;
            this.resolvedFromThemeCount = resolvedFromThemeCount;
        }
    }

    private WdsTokenResolver() {}


    public static ResolvedTokens resolve(Resources baseRes, int rootThemeResId) {
        if (baseRes == null || rootThemeResId == 0) {
            TokenPair empty = new TokenPair(0, 0, false);
            return new ResolvedTokens(empty, empty, empty, empty, empty, empty, empty, empty, empty, empty, empty, 0);
        }

        Resources.Theme theme = baseRes.newTheme();
        theme.applyStyle(rootThemeResId, true);

        int[] count = new int[] { 0 };
        TokenPair surfaceBg = resolveAttrPair(theme, android.R.attr.windowBackground, count);
        TokenPair surfaceElevated = resolveAttrPair(theme, android.R.attr.colorBackgroundFloating, count);
        TokenPair surfaceSecondary = resolveAttrPair(theme, android.R.attr.colorBackground, count);
        TokenPair primaryText = resolveAttrPair(theme, android.R.attr.textColorPrimary, count);
        TokenPair secondaryText = resolveAttrPair(theme, android.R.attr.textColorSecondary, count);
        TokenPair brandAccent = resolveAttrPair(theme, android.R.attr.colorAccent, count);
        TokenPair brandBright = resolveAttrPair(theme, android.R.attr.colorPrimary, count);
        TokenPair linkAndTick = resolveAttrPair(theme, android.R.attr.textColorLink, count);

        // View-level hooks style WDSFab, WDSWallpaper, WDSToolbar, and ConversationListViewImpl bubbles
        // dynamically without relying on stripped obfuscated 0x7f04/0x7f06 IDs that shift per APK version.
        TokenPair empty = new TokenPair(0, 0, false);
        return new ResolvedTokens(
                surfaceBg,
                surfaceElevated,
                surfaceSecondary,
                primaryText,
                secondaryText,
                brandAccent,
                brandBright,
                empty,
                empty,
                empty,
                linkAndTick,
                count[0]);
    }

    public static SparseIntArray buildColorOverrides(
            ResolvedTokens tokens,
            int surfaceBgColor,
            int surfaceElevatedColor,
            int primaryTextColor,
            int secondaryTextColor,
            int accentColor,
            int outgoingBubbleColor,
            int incomingBubbleColor,
            int chatWallpaperBgColor,
            int linkAndTickColor) {
        SparseIntArray map = new SparseIntArray();
        if (tokens == null) {
            return map;
        }
        putPair(map, tokens.surfaceBg, surfaceBgColor, 0, 0);
        putPair(map, tokens.surfaceElevated, surfaceElevatedColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        putPair(map, tokens.surfaceSecondary, surfaceElevatedColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        putPair(map, tokens.primaryText, primaryTextColor, tokens.surfaceBg.leafId, 0);
        putPair(map, tokens.secondaryText, secondaryTextColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        putPair(map, tokens.brandAccent, accentColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        putPair(map, tokens.brandBright, accentColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        putPair(map, tokens.outgoingBubble, outgoingBubbleColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        putPair(map, tokens.incomingBubble, incomingBubbleColor, tokens.surfaceBg.leafId, tokens.surfaceElevated.leafId);
        putPair(map, tokens.wallpaperBg, chatWallpaperBgColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        putPair(map, tokens.linkAndTick, linkAndTickColor, tokens.surfaceBg.leafId, tokens.primaryText.leafId);
        return map;
    }

    private static void putPair(
            SparseIntArray map,
            TokenPair pair,
            int color,
            int avoidLeafA,
            int avoidLeafB) {
        if (pair == null || color == 0) {
            return;
        }
        if (pair.semanticId != 0) {
            map.put(pair.semanticId, color);
        }
        if (pair.leafId != 0 && pair.leafId != avoidLeafA && pair.leafId != avoidLeafB) {
            map.put(pair.leafId, color);
        }
    }

    private static TokenPair resolveAttrPair(
            Resources.Theme theme,
            int attrId,
            int[] resolvedCounter) {
        int semanticId = 0;
        int leafId = 0;
        boolean resolved = false;
        try {
            TypedValue tvRaw = new TypedValue();
            if (theme.resolveAttribute(attrId, tvRaw, false) && isAppColorResId(tvRaw.resourceId, tvRaw.data)) {
                int id = tvRaw.resourceId != 0 ? tvRaw.resourceId : tvRaw.data;
                if (id != 0) {
                    semanticId = id;
                    resolved = true;
                }
            }
            TypedValue tvLeaf = new TypedValue();
            if (theme.resolveAttribute(attrId, tvLeaf, true) && isAppColorResId(tvLeaf.resourceId, 0)) {
                leafId = tvLeaf.resourceId;
                resolved = true;
            }
        } catch (Throwable ignored) {
        }
        if (resolved) {
            resolvedCounter[0]++;
        }
        return new TokenPair(semanticId, leafId, resolved);
    }

    private static boolean isAppColorResId(int resourceId, int data) {
        int id = resourceId != 0 ? resourceId : data;
        // WhatsApp color resource IDs use package byte 0x7f; avoid overriding Android framework (0x01) colors.
        return (id & 0xFF000000) == 0x7f000000 && id != 0;
    }
}
