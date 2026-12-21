package com.wa.harness;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.util.TypedValue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Mounts base.apk + split APKs into an isolated AssetManager/Resources instance.
 * Prefers PackageManager.getResourcesForApplication() (official public API with all splits),
 * falling back to AssetManager.addAssetPath() if needed.
 */
public final class WaAssetLoader {
    private final AssetManager assetManager;
    private final Resources baseResources;
    private final Resources resources;
    private final List<String> mountedPaths;

    private WaAssetLoader(AssetManager assetManager, Resources baseResources, List<String> mountedPaths) {
        this.assetManager = assetManager;
        this.baseResources = baseResources;
        this.resources = new WaThemedResources(baseResources);
        this.mountedPaths = Collections.unmodifiableList(mountedPaths);
    }

    @SuppressWarnings({"JavaReflectionMemberAccess", "DiscouragedPrivateApi", "deprecation"})
    public static WaAssetLoader create(Context hostContext, WaPackageLocator.WaPackageInfo pkgInfo)
            throws ReflectiveOperationException {
        List<String> mounted = new ArrayList<>();
        try {
            PackageManager pm = hostContext.getPackageManager();
            Resources pkgRes = pm.getResourcesForApplication(pkgInfo.appInfo);
            String appStr = pkgInfo.appInfo.labelRes != 0
                    ? pkgRes.getString(pkgInfo.appInfo.labelRes)
                    : WaPackageLocator.TARGET_PACKAGE;
            int mainLayoutId = pkgRes.getIdentifier("main_layout", "id", WaPackageLocator.TARGET_PACKAGE);
            mounted.add("PackageManager.getResourcesForApplication(com.whatsapp) [label=" + appStr
                    + " main_layout=0x" + Integer.toHexString(mainLayoutId) + "]");
            return new WaAssetLoader(pkgRes.getAssets(), pkgRes, mounted);
        } catch (Throwable ignored) {
            // Fall back to explicit AssetManager.addAssetPath below.
        }

        AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
        Method addAssetPath = AssetManager.class.getDeclaredMethod("addAssetPath", String.class);
        addAssetPath.setAccessible(true);

        List<String> pathsToAdd = new ArrayList<>();
        if (pkgInfo.sourceDir != null) {
            pathsToAdd.add(pkgInfo.sourceDir);
        }
        if (pkgInfo.densitySplitPath != null) {
            pathsToAdd.add(pkgInfo.densitySplitPath);
        }
        pathsToAdd.addAll(pkgInfo.i18nSplitPaths);

        for (String path : pathsToAdd) {
            Object cookieObj = addAssetPath.invoke(am, path);
            int cookie = (cookieObj instanceof Integer) ? (Integer) cookieObj : 0;
            if (cookie <= 0) {
                throw new IllegalStateException("AssetManager.addAssetPath returned cookie=" + cookie + " for " + path);
            }
            mounted.add(path + " (cookie=" + cookie + ")");
        }

        Resources hostRes = hostContext.getResources();
        Resources waRes = new Resources(am, hostRes.getDisplayMetrics(), hostRes.getConfiguration());
        return new WaAssetLoader(am, waRes, mounted);
    }

    public AssetManager getAssetManager() {
        return assetManager;
    }

    public Resources getBaseResources() {
        return baseResources;
    }

    public Resources getResources() {
        return resources;
    }

    public List<String> getMountedPaths() {
        return mountedPaths;
    }

    public static final class AssetHead {
        public final int totalLines;
        public final List<String> sampleLines;

        AssetHead(int totalLines, List<String> sampleLines) {
            this.totalLines = totalLines;
            this.sampleLines = sampleLines;
        }
    }

    public AssetHead readAssetTextHead(String assetPath, int maxSampleLines) throws IOException {
        int total = 0;
        List<String> samples = new ArrayList<>();
        try (InputStream is = assetManager.open(assetPath);
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                total++;
                if (samples.size() < maxSampleLines) {
                    samples.add(line);
                }
            }
        }
        return new AssetHead(total, samples);
    }
}
