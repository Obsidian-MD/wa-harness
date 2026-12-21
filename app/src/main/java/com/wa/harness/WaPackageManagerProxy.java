package com.wa.harness;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

/**
 * Proxies ActivityThread.sPackageManager and ApplicationPackageManager.mPM so background
 * WhatsApp workers (e.g. AbstractAppShellDelegate.performAsyncInit) do not crash when calling
 * setComponentEnabledSetting() on com.whatsapp components from the Host UID.
 */
public final class WaPackageManagerProxy {
    private static volatile boolean sInstalled = false;

    private WaPackageManagerProxy() {}

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi"})
    public static synchronized boolean install(Context hostContext, WaRuntime.LogSink sink) {
        if (sInstalled) {
            return true;
        }
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method getPmMethod = atClass.getDeclaredMethod("getPackageManager");
            getPmMethod.setAccessible(true);
            Object originalPm = getPmMethod.invoke(null);

            Class<?> iPmInterface = Class.forName("android.content.pm.IPackageManager");
            Object proxy = Proxy.newProxyInstance(
                    iPmInterface.getClassLoader(),
                    new Class<?>[] { iPmInterface },
                    (p, method, args) -> {
                        String name = method.getName();
                        if (name.startsWith("clearApplicationUserData")) {
                            WaActivityManagerProxy.onClearApplicationUserDataBlocked("IPackageManager." + name, sink);
                            Class<?> ret = method.getReturnType();
                            if (ret == boolean.class || ret == Boolean.class) {
                                return Boolean.FALSE;
                            }
                            return null;
                        }
                        if ("setComponentEnabledSetting".equals(name)
                                || "setComponentEnabledSettings".equals(name)
                                || "setApplicationEnabledSetting".equals(name)) {
                            if (targetsWhatsApp(args)) {
                                if (sink != null) {
                                    sink.log("  [IPackageManager Proxy] no-op " + name + " para com.whatsapp");
                                }
                                return null;
                            }
                        }
                        try {
                            return method.invoke(originalPm, args);
                        } catch (java.lang.reflect.InvocationTargetException ite) {
                            throw ite.getTargetException();
                        }
                    }
            );

            Field sPmField = atClass.getDeclaredField("sPackageManager");
            sPmField.setAccessible(true);
            sPmField.set(null, proxy);

            PackageManager hostPm = hostContext.getPackageManager();
            try {
                Field mPmField = hostPm.getClass().getDeclaredField("mPM");
                mPmField.setAccessible(true);
                mPmField.set(hostPm, proxy);
            } catch (Throwable ignored) {
            }

            sInstalled = true;
            if (sink != null) {
                sink.log("  WaPackageManagerProxy instalado em sPackageManager/mPM");
            }
            return true;
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO WaPackageManagerProxy falhou: " + t);
            }
            return false;
        }
    }

    private static boolean targetsWhatsApp(Object[] args) {
        if (args == null) {
            return false;
        }
        for (Object arg : args) {
            if (arg instanceof ComponentName) {
                if (WaPackageLocator.TARGET_PACKAGE.equals(((ComponentName) arg).getPackageName())) {
                    return true;
                }
            } else if (arg instanceof String && WaPackageLocator.TARGET_PACKAGE.equals(arg)) {
                return true;
            } else if (arg instanceof java.util.List) {
                for (Object item : (java.util.List<?>) arg) {
                    if (item != null && item.toString().contains(WaPackageLocator.TARGET_PACKAGE)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
