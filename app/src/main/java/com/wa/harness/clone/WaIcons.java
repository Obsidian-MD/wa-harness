package com.wa.harness.clone;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

/** Launcher icon presets: one activity-alias per icon (Icon01..Icon25), exactly one enabled. */
public final class WaIcons {
    public static final int COUNT = 25;
    public static final int DEFAULT = 1;
    /** A picture picked from the gallery; only copies can use it, since it is baked into the copy's APK. */
    public static final int CUSTOM = 0;
    private static final int SIZE = 432;

    private WaIcons() {}

    private static ComponentName alias(String pkg, int icon) {
        return new ComponentName(pkg, String.format(java.util.Locale.ROOT, "com.wa.harness.Icon%02d", icon));
    }

    /** The enabled preset of this package, or DEFAULT when none was switched yet. */
    public static int current(Context context, String pkg) {
        PackageManager pm = context.getPackageManager();
        for (int i = 1; i <= COUNT; i++) {
            int state = pm.getComponentEnabledSetting(alias(pkg, i));
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return i;
        }
        return DEFAULT;
    }

    /** Switches this package's launcher icon; only works on the calling package itself. */
    public static void apply(Context context, String pkg, int icon) {
        if (icon < 1 || icon > COUNT || icon == current(context, pkg)) return;
        PackageManager pm = context.getPackageManager();
        pm.setComponentEnabledSetting(alias(pkg, icon),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        for (int i = 1; i <= COUNT; i++) {
            if (i == icon) continue;
            pm.setComponentEnabledSetting(alias(pkg, i),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        }
    }

    /** Center-cropped square PNG of a picked image, sized for an adaptive icon foreground. */
    public static byte[] fromImage(Context context, android.net.Uri uri) throws Exception {
        android.graphics.Bitmap src = android.graphics.ImageDecoder.decodeBitmap(
                android.graphics.ImageDecoder.createSource(context.getContentResolver(), uri), (decoder, info, s) -> {
                    decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                    int min = Math.min(info.getSize().getWidth(), info.getSize().getHeight());
                    if (min > SIZE * 2) decoder.setTargetSampleSize(min / (SIZE * 2));
                });
        int side = Math.min(src.getWidth(), src.getHeight());
        android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(SIZE, SIZE, android.graphics.Bitmap.Config.ARGB_8888);
        new android.graphics.Canvas(out).drawBitmap(src,
                new android.graphics.Rect((src.getWidth() - side) / 2, (src.getHeight() - side) / 2,
                        (src.getWidth() + side) / 2, (src.getHeight() + side) / 2),
                new android.graphics.Rect(0, 0, SIZE, SIZE), new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png);
        return png.toByteArray();
    }

    public static String drawableName(int icon) {
        return String.format(java.util.Locale.ROOT, "neon_%02d", icon);
    }
}
