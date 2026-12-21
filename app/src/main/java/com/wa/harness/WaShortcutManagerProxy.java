package com.wa.harness;

import android.content.Context;
import android.content.pm.ShortcutManager;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

/**
 * Proxies ShortcutManager.mService (IShortcutService) so WhatsApp notification/conversation
 * shortcut updates targeting "com.whatsapp" do not crash with SecurityException
 * ("Shortcut package name mismatch") under the Host UID.
 */
public final class WaShortcutManagerProxy {
    private static volatile ShortcutManager sProxiedManager = null;

    private WaShortcutManagerProxy() {}

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi"})
    public static synchronized ShortcutManager install(Context hostContext, WaRuntime.LogSink sink) {
        if (sProxiedManager != null) {
            return sProxiedManager;
        }
        try {
            ShortcutManager sm = hostContext.getSystemService(ShortcutManager.class);
            if (sm == null) {
                return null;
            }
            Field mServiceField = ShortcutManager.class.getDeclaredField("mService");
            mServiceField.setAccessible(true);
            Object origService = mServiceField.get(sm);
            if (origService == null) {
                sProxiedManager = sm;
                return sm;
            }

            if (!Proxy.isProxyClass(origService.getClass())) {
                String hostPkg = hostContext.getPackageName();
                Class<?> iShortcutCls = Class.forName("android.content.pm.IShortcutService");
                Object proxy = Proxy.newProxyInstance(
                        iShortcutCls.getClassLoader(),
                        new Class<?>[]{iShortcutCls},
                        (p, method, args) -> {
                            String name = method.getName();
                            if ("pushDynamicShortcut".equals(name)
                                    || "removeDynamicShortcuts".equals(name)
                                    || "removeAllDynamicShortcuts".equals(name)
                                    || "removeLongLivedShortcuts".equals(name)
                                    || "reportShortcutUsed".equals(name)) {
                                return null;
                            }
                            if ("addDynamicShortcuts".equals(name)
                                    || "setDynamicShortcuts".equals(name)
                                    || "updateShortcuts".equals(name)) {
                                return Boolean.TRUE;
                            }
                            if (args != null) {
                                for (int i = 0; i < args.length; i++) {
                                    if (args[i] instanceof String && WaPackageLocator.TARGET_PACKAGE.equals(args[i])) {
                                        args[i] = hostPkg;
                                    }
                                }
                            }
                            try {
                                return method.invoke(origService, args);
                            } catch (java.lang.reflect.InvocationTargetException ite) {
                                throw ite.getTargetException();
                            }
                        });
                mServiceField.set(sm, proxy);
            }

            sProxiedManager = sm;
            if (sink != null) {
                sink.log("  WaShortcutManagerProxy instalado em ShortcutManager.mService");
            }
            return sm;
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO WaShortcutManagerProxy falhou: " + t);
            }
            return null;
        }
    }

    public static ShortcutManager getProxiedManager(Context hostContext) {
        ShortcutManager sm = sProxiedManager;
        if (sm != null) {
            return sm;
        }
        return install(hostContext, null);
    }
}
