package com.wa.harness;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;
import android.content.res.Resources;

import java.io.File;

/**
 * Hybrid Context for WhatsApp ART execution:
 * - sourceDir / splitSourceDirs point to the original read-only APKs (for Superpack/ZIP readers)
 * - FLAG_EXTRACT_NATIVE_LIBS = 0 preserved (triggers optimized Superpack split path)
 * - writable dirs (files, cache, databases, shared_prefs) isolated inside host sandbox
 * - getPackageName() returns "com.whatsapp" for internal WDS/AppShell/resources lookups
 */
public final class WaContext extends ContextWrapper {
    private static final int FLAG_EXTRACT_NATIVE_LIBS = 0x10000000;

    private final Context hostContext;
    private final ClassLoader waClassLoader;
    private final WaAssetLoader assetLoader;
    private final ApplicationInfo hybridAppInfo;
    private final File sandboxRoot;
    private final File sandboxFilesDir;
    private final File sandboxCacheDir;
    private final File sandboxCodeCacheDir;
    private final File sandboxNoBackupDir;
    private final File sandboxDatabasesDir;
    private volatile Application attachedApplication;

    public WaContext(
            Context hostContext,
            WaPackageLocator.WaPackageInfo pkgInfo,
            ClassLoader waClassLoader,
            WaAssetLoader assetLoader,
            File sandboxRoot) {
        super(hostContext);
        this.hostContext = hostContext;
        this.waClassLoader = waClassLoader;
        this.assetLoader = assetLoader;
        this.sandboxRoot = sandboxRoot;
        this.sandboxFilesDir = ensureDir(new File(sandboxRoot, "files"));
        this.sandboxCacheDir = ensureDir(new File(sandboxRoot, "cache"));
        this.sandboxCodeCacheDir = ensureDir(new File(sandboxRoot, "code_cache"));
        this.sandboxNoBackupDir = ensureDir(new File(sandboxRoot, "no_backup"));
        this.sandboxDatabasesDir = ensureDir(new File(sandboxRoot, "databases"));

        ApplicationInfo info = new ApplicationInfo(pkgInfo.appInfo);
        info.packageName = WaPackageLocator.TARGET_PACKAGE;
        // Keep processName aligned with the real host process so WorkManager's
        // ProcessUtils.isDefaultProcess() returns true and GreedyScheduler runs workers in-process
        // (required for HistorySyncWorkManager during CompanionBootstrapActivity).
        String hostProcess = hostContext.getApplicationInfo().processName;
        info.processName = (hostProcess != null && !hostProcess.isEmpty())
                ? hostProcess
                : hostContext.getPackageName();
        info.sourceDir = pkgInfo.sourceDir;
        info.publicSourceDir = pkgInfo.sourceDir;
        info.splitSourceDirs = pkgInfo.splitSourceDirs;
        info.splitPublicSourceDirs = pkgInfo.splitSourceDirs;
        info.dataDir = sandboxRoot.getAbsolutePath();
        info.deviceProtectedDataDir = sandboxRoot.getAbsolutePath();
        setHiddenStringField(info, "credentialProtectedDataDir", sandboxRoot.getAbsolutePath());
        // Preserve FLAG_EXTRACT_NATIVE_LIBS = 0 so WhatsAppLibLoader uses split APK Superpack path.
        info.flags &= ~FLAG_EXTRACT_NATIVE_LIBS;
        this.hybridAppInfo = info;
    }

    private static void setHiddenStringField(Object target, String fieldName, String value) {
        try {
            java.lang.reflect.Field field = target.getClass().getField(fieldName);
            field.set(target, value);
        } catch (ReflectiveOperationException ignored) {
            // Field may be hidden or absent depending on Android SDK level.
        }
    }

    private static File ensureDir(File dir) {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("Failed to create sandbox dir: " + dir.getAbsolutePath());
        }
        return dir;
    }

    public String getHostPackageName() {
        return hostContext.getPackageName();
    }

    public File getSandboxRoot() {
        return sandboxRoot;
    }

    public void setAttachedApplication(Application app) {
        this.attachedApplication = app;
    }

    @Override
    public Context getApplicationContext() {
        return attachedApplication != null ? attachedApplication : this;
    }

    @Override
    public Resources getResources() {
        return assetLoader.getResources();
    }

    @Override
    public AssetManager getAssets() {
        return assetLoader.getAssetManager();
    }

    @Override
    public ClassLoader getClassLoader() {
        return waClassLoader;
    }

    @Override
    public ApplicationInfo getApplicationInfo() {
        return hybridAppInfo;
    }

    @Override
    public String getPackageName() {
        return WaPackageLocator.TARGET_PACKAGE;
    }

    @Override
    public String getOpPackageName() {
        return hostContext.getOpPackageName();
    }

    @Override
    public String getPackageCodePath() {
        return hybridAppInfo.sourceDir;
    }

    @Override
    public String getPackageResourcePath() {
        return hybridAppInfo.sourceDir;
    }

    @Override
    public File getFilesDir() {
        return sandboxFilesDir;
    }

    @Override
    public File getCacheDir() {
        return sandboxCacheDir;
    }

    @Override
    public File getCodeCacheDir() {
        return sandboxCodeCacheDir;
    }

    @Override
    public File getNoBackupFilesDir() {
        return sandboxNoBackupDir;
    }

    @Override
    public File getDataDir() {
        return sandboxRoot;
    }

    @Override
    public File getDir(String name, int mode) {
        return ensureDir(new File(sandboxRoot, "app_" + name));
    }

    @Override
    public File getDatabasePath(String name) {
        File target = new File(name);
        if (target.isAbsolute()) {
            return target;
        }
        return new File(sandboxDatabasesDir, name);
    }

    @Override
    public SharedPreferences getSharedPreferences(String name, int mode) {
        return hostContext.getSharedPreferences("wa_sandbox_" + name, mode);
    }

    @Override
    public ComponentName startService(Intent service) {
        if (WaVirtualServices.isWhatsAppServiceIntent(service)) {
            return WaVirtualServices.startService(service);
        }
        return super.startService(service);
    }

    @Override
    public ComponentName startForegroundService(Intent service) {
        if (WaVirtualServices.isWhatsAppServiceIntent(service)) {
            return WaVirtualServices.startService(service);
        }
        return super.startForegroundService(service);
    }

    @Override
    public boolean stopService(Intent name) {
        if (WaVirtualServices.isWhatsAppServiceIntent(name)) {
            return WaVirtualServices.stopService(name);
        }
        return super.stopService(name);
    }

    @Override
    public Object getSystemService(String name) {
        if (Context.SHORTCUT_SERVICE.equals(name)) {
            android.content.pm.ShortcutManager sm = WaShortcutManagerProxy.getProxiedManager(hostContext);
            if (sm != null) {
                return sm;
            }
        }
        if (Context.ALARM_SERVICE.equals(name)) {
            android.app.AlarmManager am = WaAlarmManagerProxy.getProxiedManager(hostContext);
            if (am != null) {
                return am;
            }
        }
        if ("autofill".equals(name)) {
            Object svc = super.getSystemService(name);
            if (svc instanceof android.view.autofill.AutofillManager) {
                WaAutofillBlocker.disable((android.view.autofill.AutofillManager) svc);
            }
            return svc;
        }
        return super.getSystemService(name);
    }

    @Override
    public boolean bindService(Intent service, ServiceConnection conn, int flags) {
        if (WaVirtualServices.isWhatsAppServiceIntent(service)) {
            return WaVirtualServices.bindService(service, conn, flags);
        }
        return super.bindService(service, WaGmsBinderProxy.wrapIfGms(service, conn), flags);
    }

    @Override
    public boolean bindService(Intent service, int flags, java.util.concurrent.Executor executor, ServiceConnection conn) {
        if (WaVirtualServices.isWhatsAppServiceIntent(service)) {
            return WaVirtualServices.bindService(service, conn, flags);
        }
        return super.bindService(service, flags, executor, WaGmsBinderProxy.wrapIfGms(service, conn));
    }

    @Override
    public void unbindService(ServiceConnection conn) {
        if (WaVirtualServices.unbindIfVirtual(conn)) {
            return;
        }
        super.unbindService(WaGmsBinderProxy.unwrapForUnbind(conn));
    }
}
