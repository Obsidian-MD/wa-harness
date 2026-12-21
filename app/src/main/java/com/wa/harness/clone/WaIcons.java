package com.wa.harness.clone;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

/** Launcher icon presets: one activity-alias per icon (Icon01..Icon25), exactly one enabled. */
public final class WaIcons {
    public static final int COUNT = 25;
    public static final int DEFAULT = 1;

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

    public static String drawableName(int icon) {
        return String.format(java.util.Locale.ROOT, "neon_%02d", icon);
    }
}
