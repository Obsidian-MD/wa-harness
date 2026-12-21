package com.wa.harness;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.Resources;
import android.os.BadParcelableException;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.ContextThemeWrapper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Custom Instrumentation installed on ActivityThread:
 * - Instantiates real com.whatsapp.* Activities via waClassLoader when launched through Stub*Activity
 * - Injects WhatsApp Resources, Theme, WaContext, and AppShell Application reference prior to onCreate()
 */
public final class WaInstrumentation extends Instrumentation {
    private static volatile Field sActAppField;
    private static volatile Field sCtxBaseField;
    private static volatile Field sCtwResField;
    private static volatile Field sCtwThemeField;
    private static volatile Field sCtwThemeResField;
    private static volatile Field sResImplField;
    private static volatile boolean sFieldsResolved = false;

    private final Instrumentation base;
    private final WaRuntime.LogSink sink;

    public WaInstrumentation(Instrumentation base, WaRuntime.LogSink sink) {
        this.base = base;
        this.sink = sink;
        ensureCachedFields();
    }

    private static synchronized void ensureCachedFields() {
        if (sFieldsResolved) {
            return;
        }
        try {
            sActAppField = Activity.class.getDeclaredField("mApplication");
            sActAppField.setAccessible(true);
            sCtxBaseField = ContextWrapper.class.getDeclaredField("mBase");
            sCtxBaseField.setAccessible(true);
            sCtwResField = ContextThemeWrapper.class.getDeclaredField("mResources");
            sCtwResField.setAccessible(true);
            sCtwThemeField = ContextThemeWrapper.class.getDeclaredField("mTheme");
            sCtwThemeField.setAccessible(true);
            sCtwThemeResField = ContextThemeWrapper.class.getDeclaredField("mThemeResource");
            sCtwThemeResField.setAccessible(true);
            sResImplField = Resources.class.getDeclaredField("mResourcesImpl");
            sResImplField.setAccessible(true);
            sFieldsResolved = true;
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi"})
    public static boolean install(WaRuntime.LogSink sink) {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentAt = atClass.getDeclaredMethod("currentActivityThread");
            currentAt.setAccessible(true);
            Object activityThread = currentAt.invoke(null);

            Field instField = atClass.getDeclaredField("mInstrumentation");
            instField.setAccessible(true);
            Instrumentation orig = (Instrumentation) instField.get(activityThread);
            if (!(orig instanceof WaInstrumentation)) {
                instField.set(activityThread, new WaInstrumentation(orig, sink));
                if (sink != null) {
                    sink.log("  WaInstrumentation instalado em ActivityThread");
                }
            }
            return true;
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  ERRO WaInstrumentation.install: " + t);
            }
            return false;
        }
    }

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi"})
    public static void bindAppShellToActivityThread(
            Application appShell,
            ClassLoader waClassLoader,
            WaRuntime.LogSink sink) {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Method currentAt = atClass.getDeclaredMethod("currentActivityThread");
            currentAt.setAccessible(true);
            Object activityThread = currentAt.invoke(null);

            // Point mInitialApplication to AppShell so currentApplication() returns AppShell
            // during WhatsApp initialization.
            Field initAppField = atClass.getDeclaredField("mInitialApplication");
            initAppField.setAccessible(true);
            initAppField.set(activityThread, appShell);

            Field packagesField = atClass.getDeclaredField("mPackages");
            packagesField.setAccessible(true);
            Object mPackages = packagesField.get(activityThread);
            boolean loadedApkPatched = false;
            if (mPackages instanceof java.util.Map) {
                java.util.Map<?, ?> map = (java.util.Map<?, ?>) mPackages;
                String hostPkg = WaRuntime.get().getHostContext().getPackageName();
                Object ref = map.get(hostPkg);
                if (ref instanceof java.lang.ref.WeakReference) {
                    Object loadedApk = ((java.lang.ref.WeakReference<?>) ref).get();
                    if (loadedApk != null) {
                        // Preserve LoadedApk.mApplication as HostApplication so system BroadcastReceivers
                        // (e.g. WaBootReceiver) never fail in ActivityThread.handleReceiver with
                        // ClassCastException (WaContext cannot be cast to ContextImpl).
                        setFieldLogged(loadedApk, "mClassLoader", waClassLoader, sink);

                        WaPackageLocator.WaPackageInfo pkgInfo = WaRuntime.get().getPkgInfo();
                        if (pkgInfo != null) {
                            setFieldLogged(loadedApk, "mResDir", pkgInfo.sourceDir, sink);
                            setFieldLogged(loadedApk, "mSplitResDirs", pkgInfo.splitSourceDirs, sink);
                            setFieldLogged(loadedApk, "mSplitAppDirs", pkgInfo.splitSourceDirs, sink);
                        }
                        WaContext waCtx = WaRuntime.get().getWaContext();
                        if (waCtx != null) {
                            setFieldLogged(loadedApk, "mApplicationInfo", waCtx.getApplicationInfo(), sink);
                        }
                        WaAssetLoader assetLoader = WaRuntime.get().getAssetLoader();
                        if (assetLoader != null) {
                            setFieldLogged(loadedApk, "mResources", assetLoader.getResources(), sink);
                        }
                        loadedApkPatched = true;
                    }
                }
            }
            if (sink != null) {
                sink.log("  ActivityThread/LoadedApk patched=" + loadedApkPatched);
            }
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO bindAppShellToActivityThread: " + t);
            }
        }
    }

    private static void setFieldLogged(Object target, String fieldName, Object value, WaRuntime.LogSink sink) {
        try {
            Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("    [Field WARN] " + target.getClass().getSimpleName() + "." + fieldName + ": " + t);
            }
        }
    }

    static void setFieldIfPresent(Object target, String fieldName, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public Activity newActivity(ClassLoader cl, String className, Intent intent)
            throws InstantiationException, IllegalAccessException, ClassNotFoundException {
        if (intent != null && intent.hasExtra(WaActivityManagerProxy.EXTRA_TARGET_COMPONENT)) {
            ComponentName target = getTargetComponent(intent);
            if (target != null) {
                String realClassName = target.getClassName();
                intent.setComponent(target);
                ClassLoader waLoader = WaRuntime.get().getWaClassLoader();
                if (sink != null) {
                    sink.log("  [WaInstrumentation.newActivity] instanciando " + realClassName);
                }
                if (waLoader != null) {
                    long t0 = shouldLogPerf(realClassName) ? SystemClock.elapsedRealtime() : 0L;
                    Activity created = super.newActivity(waLoader, realClassName, intent);
                    if (t0 != 0L) {
                        Log.w("WaHarness", "[Perf] newActivity(" + shortClassName(realClassName) + ")="
                                + (SystemClock.elapsedRealtime() - t0) + "ms");
                    }
                    return created;
                }
            }
        }
        return base.newActivity(cl, className, intent);
    }

    @Override
    public void callActivityOnCreate(Activity activity, Bundle icicle) {
        String name = activity.getClass().getName();
        long t0 = shouldLogPerf(name) ? SystemClock.elapsedRealtime() : 0L;
        if (!name.startsWith("com.wa.harness.")) {
            if (icicle != null) {
                ClassLoader waCl = WaRuntime.get().getWaClassLoader();
                if (waCl != null) {
                    icicle.setClassLoader(waCl);
                }
            }
            patchWhatsAppActivityContext(activity, name);
        }
        base.callActivityOnCreate(activity, icicle);
        if (!name.startsWith("com.wa.harness.")) {
            // Prevent AutofillManagerService UID mismatch (com.wa.harness UID vs com.whatsapp ComponentName)
            // which stalls SyncResultReceiver.getIntResult() on the UI thread for 5000ms in Conversation.
            android.view.Window window = activity.getWindow();
            if (window != null) {
                android.view.View decor = window.getDecorView();
                if (decor != null) {
                    decor.setImportantForAutofill(
                            android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
                }
            }
            com.wa.harness.settings.WaSettingsHost.attachIfHost(activity);
            com.wa.harness.mods.ModRegistry.get().dispatchCreated(activity);
        }
        if (t0 != 0L) {
            Log.w("WaHarness", "[Perf] onCreate(" + shortClassName(name) + ")="
                    + (SystemClock.elapsedRealtime() - t0) + "ms");
        }
    }

    @Override
    public void callActivityOnResume(Activity activity) {
        WaRuntime.get().setCurrentActivity(activity);
        String name = activity.getClass().getName();
        com.wa.harness.clone.WaStatus.onResumed();
        long t0 = shouldLogPerf(name) ? SystemClock.elapsedRealtime() : 0L;
        base.callActivityOnResume(activity);
        if (t0 != 0L) {
            Log.w("WaHarness", "[Perf] onResume(" + shortClassName(name) + ")="
                    + (SystemClock.elapsedRealtime() - t0) + "ms");
        }
        if (!name.startsWith("com.wa.harness.")) {
            WaMessageInspectorHook.attachToActivity(activity);
            WaSettingsInjectorHook.attachIfSettings(activity);
            com.wa.harness.settings.WaSettingsHost.attachIfHost(activity);
            com.wa.harness.mods.ModRegistry.get().dispatchResumed(activity);
        }
        if ("com.whatsapp.home.ui.HomeActivity".equals(name)) {
            WaCompanionPairingHook.markLoggedIn();
            // Keep the QR HTTP port (8765 or next free) permanently available for reconnection after companion disconnects.
            WaCompanionHttpServer.ensureStarted(null);
            Context hostCtx = WaRuntime.get().getHostContext();
            if (hostCtx != null) {
                WaKeepAliveService.ensureStarted(hostCtx);
            }
            return;
        }
        WaCompanionPairingHook.onActivityResumed(activity, WaRuntime.get().getWaClassLoader());
        if (WaCompanionHttpServer.isQrPairingActivityName(name)) {
            WaCompanionHttpServer.triggerQrWatch(activity);
        }
    }

    private static boolean shouldLogPerf(String className) {
        return "com.whatsapp.Conversation".equals(className)
                || "com.whatsapp.home.ui.HomeActivity".equals(className);
    }

    private static String shortClassName(String className) {
        int idx = className.lastIndexOf('.');
        return idx >= 0 ? className.substring(idx + 1) : className;
    }

    @Override
    public void callActivityOnRestoreInstanceState(Activity activity, Bundle savedInstanceState) {
        if (isStubActivity(activity)) {
            return;
        }
        applyWaClassLoaderToState(activity, savedInstanceState);
        try {
            base.callActivityOnRestoreInstanceState(activity, savedInstanceState);
        } catch (RuntimeException e) {
            if (!isBadParcelableOrMissingClass(e)) {
                throw e;
            }
            Log.w("WaHarness", "[RestoreState] Ignored BadParcelableException on "
                    + activity.getClass().getName() + ": " + e.getMessage());
        }
    }

    @Override
    public void callActivityOnRestoreInstanceState(
            Activity activity,
            Bundle savedInstanceState,
            PersistableBundle persistentState) {
        if (isStubActivity(activity)) {
            return;
        }
        applyWaClassLoaderToState(activity, savedInstanceState);
        try {
            base.callActivityOnRestoreInstanceState(activity, savedInstanceState, persistentState);
        } catch (RuntimeException e) {
            if (!isBadParcelableOrMissingClass(e)) {
                throw e;
            }
            Log.w("WaHarness", "[RestoreState] Ignored BadParcelableException (persistent) on "
                    + activity.getClass().getName() + ": " + e.getMessage());
        }
    }

    private static void applyWaClassLoaderToState(Activity activity, Bundle savedInstanceState) {
        if (savedInstanceState == null || activity.getClass().getName().startsWith("com.wa.harness.")) {
            return;
        }
        ClassLoader waCl = WaRuntime.get().getWaClassLoader();
        if (waCl == null) {
            return;
        }
        savedInstanceState.setClassLoader(waCl);
        try {
            Bundle viewState = savedInstanceState.getBundle("android:viewHierarchyState");
            if (viewState != null) {
                viewState.setClassLoader(waCl);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isBadParcelableOrMissingClass(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof BadParcelableException || cur instanceof ClassNotFoundException) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStubActivity(Activity activity) {
        return activity instanceof StubActivity
                || activity instanceof StubSingleTaskActivity
                || activity instanceof StubSingleTopActivity
                || activity instanceof StubTranslucentActivity;
    }

    @Override
    public void callActivityOnPause(Activity activity) {
        if (WaRuntime.get().getCurrentActivity() == activity) {
            WaRuntime.get().setCurrentActivity(null);
        }
        base.callActivityOnPause(activity);
    }

    private void patchWhatsAppActivityContext(Activity activity, String activityName) {
        WaRuntime rt = WaRuntime.get();
        Application appShell = rt.getAppShell();
        WaAssetLoader assetLoader = rt.getAssetLoader();
        WaContext waContext = rt.getWaContext();
        if (assetLoader == null || waContext == null) {
            return;
        }

        try {
            ensureCachedFields();
            WaAutofillBlocker.disableForContext(activity);
            if (appShell != null && sActAppField != null) {
                sActAppField.set(activity, appShell);
            }

            // Replace mBase with a WaContext-backed wrapper preserving Activity's base chain,
            // and inject WhatsApp Resources + Theme.
            Context origBase = activity.getBaseContext();
            Resources waRes = assetLoader.getResources();
            setFieldIfPresent(origBase, "mResources", waRes);

            Context wrappedBase = new WaActivityBaseContext(origBase, waContext, assetLoader);
            if (sCtxBaseField != null) {
                sCtxBaseField.set(activity, wrappedBase);
            }

            ClassLoader waLoader = rt.getWaClassLoader();
            Object ctwRes = sCtwResField != null ? sCtwResField.get(activity) : null;
            if (ctwRes instanceof Resources
                    && isWhatsAppResourcesWrapper((Resources) ctwRes, waRes, waLoader)) {
                patchWaResourcesWrapper((Resources) ctwRes, waRes, waContext, sink);
            } else if (sCtwResField != null) {
                sCtwResField.set(activity, waRes);
            }

            // Main/WaActivity overrides getResources() to return its own WhatsApp Resources wrapper; patch it too.
            Resources activeRes = activity.getResources();
            if (isWhatsAppResourcesWrapper(activeRes, waRes, waLoader)) {
                patchWaResourcesWrapper(activeRes, waRes, waContext, sink);
            }

            int themeResId = WaRuntime.resolveThemeIdForActivity(activityName);
            Resources.Theme newTheme = waRes.newTheme();
            if (themeResId != 0) {
                newTheme.applyStyle(themeResId, true);
            }
            if (sCtwThemeField != null) {
                sCtwThemeField.set(activity, newTheme);
            }
            if (sCtwThemeResField != null) {
                sCtwThemeResField.setInt(activity, themeResId);
            }
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO patchWhatsAppActivityContext(" + activityName + "): " + t);
            }
        }
    }

    static boolean isWhatsAppResourcesWrapper(Resources res, Resources waRes, ClassLoader waLoader) {
        return res != null
                && res != waRes
                && !(res instanceof WaThemedResources)
                && waLoader != null
                && res.getClass().getClassLoader() == waLoader;
    }

    static void patchWaResourcesWrapper(
            Resources wrapper,
            Resources waRes,
            WaContext waContext,
            WaRuntime.LogSink sink) {
        ensureCachedFields();
        copyResourcesImpl(waRes, wrapper);
        ClassLoader wrapperCl = wrapper.getClass().getClassLoader();
        for (Class<?> c = wrapper.getClass(); c != null && c != Resources.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    if (Resources.class.isAssignableFrom(f.getType())) {
                        f.set(wrapper, waRes);
                        continue;
                    }
                    Object sub = f.get(wrapper);
                    if (sub != null && sub.getClass().getClassLoader() == wrapperCl) {
                        for (Field inner : sub.getClass().getDeclaredFields()) {
                            if (!Modifier.isStatic(inner.getModifiers())
                                    && Context.class.equals(inner.getType())) {
                                inner.setAccessible(true);
                                inner.set(sub, waContext);
                            }
                        }
                    }
                } catch (Throwable t) {
                    if (sink != null) {
                        sink.log("    [Field WARN] " + c.getSimpleName() + "." + f.getName() + ": " + t);
                    }
                }
            }
        }
    }

    static void copyResourcesImpl(Resources src, Resources dst) {
        ensureCachedFields();
        try {
            if (sResImplField != null) {
                sResImplField.set(dst, sResImplField.get(src));
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private static ComponentName getTargetComponent(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(
                    WaActivityManagerProxy.EXTRA_TARGET_COMPONENT, ComponentName.class);
        }
        return intent.getParcelableExtra(WaActivityManagerProxy.EXTRA_TARGET_COMPONENT);
    }

    /**
     * Activity base context wrapper that preserves Window/LayoutInflater services from the
     * Activity's real ContextImpl while exposing WhatsApp's Resources, ClassLoader, and sandbox.
     */
    private static final class WaActivityBaseContext extends ContextWrapper {
        private final WaContext waContext;
        private final WaAssetLoader assetLoader;

        WaActivityBaseContext(Context origBase, WaContext waContext, WaAssetLoader assetLoader) {
            super(origBase);
            this.waContext = waContext;
            this.assetLoader = assetLoader;
        }

        @Override
        public Context getApplicationContext() {
            return waContext.getApplicationContext();
        }

        @Override
        public Resources getResources() {
            return assetLoader.getResources();
        }

        @Override
        public android.content.res.AssetManager getAssets() {
            return assetLoader.getAssetManager();
        }

        @Override
        public ClassLoader getClassLoader() {
            return waContext.getClassLoader();
        }

        @Override
        public String getPackageName() {
            return WaPackageLocator.TARGET_PACKAGE;
        }

        @Override
        public String getOpPackageName() {
            return waContext.getOpPackageName();
        }

        @Override
        public android.content.pm.ApplicationInfo getApplicationInfo() {
            return waContext.getApplicationInfo();
        }

        @Override
        public java.io.File getFilesDir() {
            return waContext.getFilesDir();
        }

        @Override
        public java.io.File getCacheDir() {
            return waContext.getCacheDir();
        }

        @Override
        public java.io.File getDataDir() {
            return waContext.getDataDir();
        }

        @Override
        public java.io.File getDir(String name, int mode) {
            return waContext.getDir(name, mode);
        }

        @Override
        public java.io.File getDatabasePath(String name) {
            return waContext.getDatabasePath(name);
        }

        @Override
        public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            return waContext.getSharedPreferences(name, mode);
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
                android.content.pm.ShortcutManager sm =
                        WaShortcutManagerProxy.getProxiedManager(waContext.getApplicationContext());
                if (sm != null) {
                    return sm;
                }
            }
            if (Context.ALARM_SERVICE.equals(name)) {
                android.app.AlarmManager am =
                        WaAlarmManagerProxy.getProxiedManager(waContext.getApplicationContext());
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
        public boolean bindService(Intent service, android.content.ServiceConnection conn, int flags) {
            if (WaVirtualServices.isWhatsAppServiceIntent(service)) {
                return WaVirtualServices.bindService(service, conn, flags);
            }
            return super.bindService(service, WaGmsBinderProxy.wrapIfGms(service, conn), flags);
        }

        @Override
        public boolean bindService(
                Intent service,
                int flags,
                java.util.concurrent.Executor executor,
                android.content.ServiceConnection conn) {
            if (WaVirtualServices.isWhatsAppServiceIntent(service)) {
                return WaVirtualServices.bindService(service, conn, flags);
            }
            return super.bindService(service, flags, executor, WaGmsBinderProxy.wrapIfGms(service, conn));
        }

        @Override
        public void unbindService(android.content.ServiceConnection conn) {
            if (WaVirtualServices.unbindIfVirtual(conn)) {
                return;
            }
            super.unbindService(WaGmsBinderProxy.unwrapForUnbind(conn));
        }
    }
}
