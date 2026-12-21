package com.wa.harness;

import android.app.AlarmManager;
import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * Proxies AlarmManager.mService (IAlarmManager) so WhatsApp XMPP keepalive/reconnect alarms
 * pass the host package name instead of "com.whatsapp" under the Host UID.
 */
public final class WaAlarmManagerProxy {
    private static final String TAG = "WaHarness";
    private static volatile AlarmManager sProxiedManager = null;

    private WaAlarmManagerProxy() {}

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi", "DiscouragedPrivateApi"})
    public static synchronized AlarmManager install(Context hostContext, WaRuntime.LogSink sink) {
        if (sProxiedManager != null) {
            return sProxiedManager;
        }
        try {
            Context appCtx = hostContext.getApplicationContext();
            AlarmManager am = appCtx.getSystemService(AlarmManager.class);
            if (am == null) {
                return null;
            }
            Field mServiceField = AlarmManager.class.getDeclaredField("mService");
            mServiceField.setAccessible(true);
            Object origService = mServiceField.get(am);
            if (origService == null) {
                sProxiedManager = am;
                return am;
            }

            if (!Proxy.isProxyClass(origService.getClass())) {
                String hostPkg = appCtx.getPackageName();
                Class<?> iAlarmCls = Class.forName("android.app.IAlarmManager");
                Object proxy = Proxy.newProxyInstance(
                        iAlarmCls.getClassLoader(),
                        new Class<?>[] { iAlarmCls },
                        (p, method, args) -> {
                            if (args != null) {
                                for (int i = 0; i < args.length; i++) {
                                    if (args[i] instanceof String
                                            && WaPackageLocator.TARGET_PACKAGE.equals(args[i])) {
                                        args[i] = hostPkg;
                                    }
                                }
                            }
                            try {
                                return method.invoke(origService, args);
                            } catch (InvocationTargetException ite) {
                                Throwable cause = ite.getTargetException();
                                if (cause instanceof SecurityException
                                        && method.getName().startsWith("set")) {
                                    Log.w(TAG, "[WaAlarmManagerProxy] blocked " + method.getName()
                                            + ": " + cause.getMessage());
                                }
                                throw cause;
                            }
                        });
                mServiceField.set(am, proxy);
            }

            sProxiedManager = am;
            if (sink != null) {
                sink.log("  WaAlarmManagerProxy instalado em AlarmManager.mService");
            }
            return am;
        } catch (Throwable t) {
            Log.w(TAG, "[WaAlarmManagerProxy] install failed", t);
            if (sink != null) {
                sink.log("  AVISO WaAlarmManagerProxy falhou: " + t);
            }
            return null;
        }
    }

    public static AlarmManager getProxiedManager(Context hostContext) {
        AlarmManager am = sProxiedManager;
        if (am != null) {
            return am;
        }
        return install(hostContext, null);
    }
}
