package com.wa.harness;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.SparseIntArray;

/**
 * Delegating Resources wrapper for WhatsApp that shares the real ResourcesImpl of
 * com.whatsapp while overriding WDS color and font lookups with the overrides merged from enabled mods.
 */
@SuppressWarnings("deprecation")
public final class WaThemedResources extends Resources {
    private final Resources base;

    // Overrides contributed by enabled mods, merged.
    private static volatile SparseIntArray sModOverrides = new SparseIntArray();
    private static volatile Typeface sModTypeface;

    /** Pulls the merged color overrides and active font from the mod registry. Cheap; call on change. */
    public static void refreshFromMods() {
        sModOverrides = com.wa.harness.mods.ModRegistry.get().mergedColorOverrides();
        sModTypeface = com.wa.harness.mods.ModRegistry.get().activeTypeface();
    }

    public WaThemedResources(Resources base) {
        super(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration());
        this.base = base;
        WaInstrumentation.copyResourcesImpl(base, this);
    }

    public void syncImpl() {
        WaInstrumentation.copyResourcesImpl(base, this);
    }

    public Resources getBaseResources() {
        return base;
    }

    @Override
    public int getColor(int id) throws NotFoundException {
        int override = lookupColorOverride(id);
        return override != 0 ? override : base.getColor(id);
    }

    @Override
    public int getColor(int id, Theme theme) throws NotFoundException {
        int override = lookupColorOverride(id);
        return override != 0 ? override : base.getColor(id, theme);
    }

    @Override
    public ColorStateList getColorStateList(int id) throws NotFoundException {
        int override = lookupColorOverride(id);
        return override != 0 ? ColorStateList.valueOf(override) : base.getColorStateList(id);
    }

    @Override
    public ColorStateList getColorStateList(int id, Theme theme) throws NotFoundException {
        int override = lookupColorOverride(id);
        return override != 0 ? ColorStateList.valueOf(override) : base.getColorStateList(id, theme);
    }

    @Override
    public Typeface getFont(int id) throws NotFoundException {
        Typeface modTf = sModTypeface;
        if (modTf != null) {
            return modTf;
        }
        return base.getFont(id);
    }

    @Override
    public Drawable getDrawable(int id) throws NotFoundException {
        return base.getDrawable(id);
    }

    @Override
    public Drawable getDrawable(int id, Theme theme) throws NotFoundException {
        return base.getDrawable(id, theme);
    }

    @Override
    public Drawable getDrawableForDensity(int id, int density) throws NotFoundException {
        return base.getDrawableForDensity(id, density);
    }

    @Override
    public Drawable getDrawableForDensity(int id, int density, Theme theme) throws NotFoundException {
        return base.getDrawableForDensity(id, density, theme);
    }

    private static int lookupColorOverride(int id) {
        return sModOverrides.get(id, 0);
    }
}
