package com.wa.harness;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Discovers the installed com.whatsapp package in read-only mode via PackageManager.
 */
public final class WaPackageLocator {
    public static final String TARGET_PACKAGE = "com.whatsapp";

    public static final class WaPackageInfo {
        public final ApplicationInfo appInfo;
        public final String sourceDir;
        public final String[] splitSourceDirs;
        public final String abiSplitPath;
        public final String densitySplitPath;
        public final List<String> i18nSplitPaths;
        public final String nativeLibraryDir;
        public final String versionName;
        public final long longVersionCode;
        public final long lastUpdateTime;
        public final int flags;
        public final int appThemeResId;
        public final Map<String, Integer> activityThemes;

        WaPackageInfo(
                ApplicationInfo appInfo,
                String sourceDir,
                String[] splitSourceDirs,
                String abiSplitPath,
                String densitySplitPath,
                List<String> i18nSplitPaths,
                String nativeLibraryDir,
                String versionName,
                long longVersionCode,
                long lastUpdateTime,
                int flags,
                int appThemeResId,
                Map<String, Integer> activityThemes) {
            this.appInfo = appInfo;
            this.sourceDir = sourceDir;
            this.splitSourceDirs = splitSourceDirs;
            this.abiSplitPath = abiSplitPath;
            this.densitySplitPath = densitySplitPath;
            this.i18nSplitPaths = Collections.unmodifiableList(i18nSplitPaths);
            this.nativeLibraryDir = nativeLibraryDir;
            this.versionName = versionName;
            this.longVersionCode = longVersionCode;
            this.lastUpdateTime = lastUpdateTime;
            this.flags = flags;
            this.appThemeResId = appThemeResId;
            this.activityThemes = Collections.unmodifiableMap(activityThemes);
        }
    }

    private WaPackageLocator() {}

    @SuppressWarnings("deprecation")
    public static WaPackageInfo locate(Context context) throws PackageManager.NameNotFoundException {
        PackageManager pm = context.getPackageManager();
        ApplicationInfo appInfo;
        PackageInfo pkgInfo;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appInfo = pm.getApplicationInfo(TARGET_PACKAGE,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA));
            pkgInfo = pm.getPackageInfo(TARGET_PACKAGE,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES));
        } else {
            appInfo = pm.getApplicationInfo(TARGET_PACKAGE, PackageManager.GET_META_DATA);
            pkgInfo = pm.getPackageInfo(TARGET_PACKAGE, PackageManager.GET_ACTIVITIES);
        }

        Map<String, Integer> activityThemes = new HashMap<>();
        if (pkgInfo.activities != null) {
            for (ActivityInfo ai : pkgInfo.activities) {
                if (ai == null || ai.name == null) {
                    continue;
                }
                int themeRes = ai.getThemeResource();
                if (themeRes == 0) {
                    continue;
                }
                String fullName = ai.name.startsWith(".")
                        ? TARGET_PACKAGE + ai.name
                        : ai.name;
                activityThemes.put(fullName, themeRes);
            }
        }

        String sourceDir = appInfo.sourceDir;
        String[] splits = appInfo.splitSourceDirs != null
                ? Arrays.copyOf(appInfo.splitSourceDirs, appInfo.splitSourceDirs.length)
                : new String[0];

        String abiSplit = null;
        String densitySplit = null;
        List<String> i18nSplits = new ArrayList<>();
        String abiSuffix = WaAbi.splitSuffix();

        for (String split : splits) {
            if (split == null) {
                continue;
            }
            if (split.contains(abiSuffix)) {
                abiSplit = split;
            } else if (split.contains("split_i18n_") || split.contains("i18n_")) {
                i18nSplits.add(split);
            } else if (split.contains("dpi.apk")) {
                densitySplit = split;
            }
        }

        long versionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? pkgInfo.getLongVersionCode()
                : pkgInfo.versionCode;

        return new WaPackageInfo(
                appInfo,
                sourceDir,
                splits,
                abiSplit,
                densitySplit,
                i18nSplits,
                appInfo.nativeLibraryDir,
                pkgInfo.versionName != null ? pkgInfo.versionName : "unknown",
                versionCode,
                pkgInfo.lastUpdateTime,
                appInfo.flags,
                appInfo.theme,
                activityThemes
        );
    }
}
