package com.wa.harness;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.Locale;

/**
 * Proxies ActivityTaskManager.IActivityTaskManagerSingleton so any startActivity() targeting
 * com.whatsapp.* (explicit component) is transparently routed to a declared Stub*Activity
 * while keeping callingPackage aligned with the Host UID.
 */
public final class WaActivityManagerProxy {
    public static final String EXTRA_TARGET_COMPONENT = "__wa_target_component";

    private static volatile boolean sInstalled = false;

    private WaActivityManagerProxy() {}

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi"})
    public static synchronized boolean install(String hostPackageName, WaRuntime.LogSink sink) {
        if (sInstalled) {
            return true;
        }
        try {
            Class<?> atmClass = Class.forName("android.app.ActivityTaskManager");
            Field singletonField = atmClass.getDeclaredField("IActivityTaskManagerSingleton");
            singletonField.setAccessible(true);
            Object singleton = singletonField.get(null);

            Class<?> singletonClass = Class.forName("android.util.Singleton");
            java.lang.reflect.Method getMethod = singletonClass.getDeclaredMethod("get");
            getMethod.setAccessible(true);
            Object originalAtm = getMethod.invoke(singleton);

            Field instanceField = singletonClass.getDeclaredField("mInstance");
            instanceField.setAccessible(true);

            Class<?> iAtmInterface = Class.forName("android.app.IActivityTaskManager");
            Object proxy = Proxy.newProxyInstance(
                    iAtmInterface.getClassLoader(),
                    new Class<?>[] { iAtmInterface },
                    (p, method, args) -> {
                        if (args != null && method.getName().startsWith("startActivity")) {
                            rewriteStartActivityArgs(hostPackageName, args, sink);
                        }
                        try {
                            return method.invoke(originalAtm, args);
                        } catch (java.lang.reflect.InvocationTargetException ite) {
                            throw ite.getTargetException();
                        }
                    }
            );

            instanceField.set(singleton, proxy);

            boolean amOk = installIActivityManagerProxy(hostPackageName, sink);
            sInstalled = true;
            if (sink != null) {
                sink.log("  WaActivityManagerProxy instalado (ATMS=true, AMS=" + amOk + ")");
            }
            return true;
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO WaActivityManagerProxy falhou: " + t);
            }
            return false;
        }
    }

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi"})
    private static boolean installIActivityManagerProxy(String hostPackageName, WaRuntime.LogSink sink) {
        try {
            Class<?> amClass = Class.forName("android.app.ActivityManager");
            Field singletonField = amClass.getDeclaredField("IActivityManagerSingleton");
            singletonField.setAccessible(true);
            Object singleton = singletonField.get(null);

            Class<?> singletonClass = Class.forName("android.util.Singleton");
            java.lang.reflect.Method getMethod = singletonClass.getDeclaredMethod("get");
            getMethod.setAccessible(true);
            Object originalAm = getMethod.invoke(singleton);

            Field instanceField = singletonClass.getDeclaredField("mInstance");
            instanceField.setAccessible(true);

            Class<?> iAmInterface = Class.forName("android.app.IActivityManager");
            Object proxy = Proxy.newProxyInstance(
                    iAmInterface.getClassLoader(),
                    new Class<?>[] { iAmInterface },
                    (p, method, args) -> {
                        String mName = method.getName();
                        if (mName.startsWith("clearApplicationUserData")) {
                            onClearApplicationUserDataBlocked("IActivityManager." + mName, sink);
                            return Boolean.FALSE;
                        }
                        if (args != null && needsPackageRewrite(mName)) {
                            rewriteCallingPackageArgs(hostPackageName, args);
                            if (mName.startsWith("startActivity")) {
                                rewriteStartActivityArgs(hostPackageName, args, sink);
                            } else if (mName.startsWith("getIntentSender")) {
                                rewriteIntentSenderArgs(hostPackageName, args, sink);
                            } else if (mName.startsWith("broadcastIntent")) {
                                rewriteBroadcastIntentArgs(hostPackageName, args);
                            } else if ("startService".equals(mName) || "stopService".equals(mName)
                                    || "bindService".equals(mName) || "bindServiceInstance".equals(mName)) {
                                Intent svcIntent = findFirstIntent(args);
                                if (WaVirtualServices.isWhatsAppServiceIntent(svcIntent)) {
                                    if ("startService".equals(mName)) {
                                        return WaVirtualServices.startService(svcIntent);
                                    }
                                    if ("stopService".equals(mName)) {
                                        return WaVirtualServices.stopService(svcIntent) ? 1 : 0;
                                    }
                                    return 0;
                                }
                            } else if ("stopServiceToken".equals(mName)) {
                                for (Object arg : args) {
                                    if (arg instanceof ComponentName && WaPackageLocator.TARGET_PACKAGE.equals(
                                            ((ComponentName) arg).getPackageName())) {
                                        return WaVirtualServices.stopService(new Intent().setComponent((ComponentName) arg));
                                    }
                                }
                            }
                        }
                        try {
                            return method.invoke(originalAm, args);
                        } catch (java.lang.reflect.InvocationTargetException ite) {
                            throw ite.getTargetException();
                        }
                    }
            );
            instanceField.set(singleton, proxy);
            return true;
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO IActivityManagerSingleton proxy falhou: " + t);
            }
            return false;
        }
    }

    private static boolean needsPackageRewrite(String name) {
        return name.startsWith("startActivity")
                || name.startsWith("startService")
                || name.startsWith("stopService")
                || name.startsWith("bindService")
                || name.startsWith("getIntentSender")
                || name.startsWith("registerReceiver")
                || name.startsWith("broadcastIntent")
                || name.startsWith("getContentProvider");
    }

    private static Intent findFirstIntent(Object[] args) {
        for (Object arg : args) {
            if (arg instanceof Intent) {
                return (Intent) arg;
            }
        }
        return null;
    }

    private static void rewriteCallingPackageArgs(String hostPackageName, Object[] args) {
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof String && WaPackageLocator.TARGET_PACKAGE.equals(args[i])) {
                args[i] = hostPackageName;
            }
        }
    }

    private static void rewriteStartActivityArgs(
            String hostPackageName,
            Object[] args,
            WaRuntime.LogSink sink) {
        // Rewrite callingPackage if a WhatsApp class passed "com.whatsapp" instead of hostPackageName.
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof String && WaPackageLocator.TARGET_PACKAGE.equals(args[i])) {
                args[i] = hostPackageName;
                break;
            }
        }

        for (Object arg : args) {
            if (arg instanceof Intent) {
                rewriteActivityIntent(hostPackageName, (Intent) arg, sink);
            }
        }
    }

    private static void rewriteActivityIntent(
            String hostPackageName,
            Intent intent,
            WaRuntime.LogSink sink) {
        if (intent == null) {
            return;
        }
        ComponentName target = intent.getComponent();
        if (target == null) {
            return;
        }
        String pkg = target.getPackageName();
        String cls = target.getClassName();
        // Do not rewrite our own Host activities.
        if (hostPackageName.equals(pkg) && cls.startsWith("com.wa.harness.")) {
            return;
        }
        if (WaPackageLocator.TARGET_PACKAGE.equals(pkg) || cls.startsWith("com.whatsapp.")) {
            String stubClassName = selectStubForTarget(cls);
            intent.putExtra(EXTRA_TARGET_COMPONENT, target);
            intent.setComponent(new ComponentName(hostPackageName, stubClassName));
            if (sink != null) {
                sink.log("  [ATMS Proxy] " + cls + " -> " + stubClassName);
            }
        }
    }

    private static void rewriteIntentSenderArgs(
            String hostPackageName,
            Object[] args,
            WaRuntime.LogSink sink) {
        int type = -1;
        for (Object arg : args) {
            if (arg instanceof Integer) {
                type = (Integer) arg;
                break;
            }
        }
        for (Object arg : args) {
            if (arg instanceof Intent) {
                rewritePendingIntentSingle(hostPackageName, type, (Intent) arg, sink);
            } else if (arg instanceof Intent[]) {
                Intent[] intents = (Intent[]) arg;
                for (Intent intent : intents) {
                    rewritePendingIntentSingle(hostPackageName, type, intent, sink);
                }
            }
        }
    }

    private static void rewritePendingIntentSingle(
            String hostPackageName,
            int intentType,
            Intent intent,
            WaRuntime.LogSink sink) {
        if (intent == null) {
            return;
        }
        // ActivityManager.INTENT_SENDER_ACTIVITY == 2
        if (intentType == 2) {
            rewriteActivityIntent(hostPackageName, intent, sink);
        }
        // Rewrite explicit target package so PendingIntents for XMPP ping broadcasts/services
        // are delivered back to com.wa.harness instead of official com.whatsapp.
        if (WaPackageLocator.TARGET_PACKAGE.equals(intent.getPackage())) {
            intent.setPackage(hostPackageName);
        }
    }

    private static void rewriteBroadcastIntentArgs(String hostPackageName, Object[] args) {
        for (Object arg : args) {
            if (arg instanceof Intent) {
                Intent intent = (Intent) arg;
                if (WaPackageLocator.TARGET_PACKAGE.equals(intent.getPackage())) {
                    intent.setPackage(hostPackageName);
                }
            }
        }
    }

    private static String selectStubForTarget(String targetClassName) {
        if ("com.whatsapp.home.ui.HomeActivity".equals(targetClassName)) {
            return StubSingleTaskActivity.class.getName();
        }
        return StubActivity.class.getName();
    }

    public static void onClearApplicationUserDataBlocked(String source, WaRuntime.LogSink sink) {
        Throwable stack = new Throwable(source);
        android.util.Log.e("WaHarness", "Blocked " + source + " — letting WA fall back to local cleanup", stack);
        if (sink != null) {
            sink.log("  [ClearData Guard] BLOQUEADO " + source);
        }

        try {
            Context hostCtx = WaRuntime.get().getHostContext();
            if (hostCtx == null) {
                return;
            }
            File filesDir = hostCtx.getFilesDir();
            File diagFile = new File(filesDir, "last_clear_data_diag.txt");

            StringBuilder out = new StringBuilder();
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            out.append("=== Blocked ").append(source).append(" at ").append(ts).append(" ===\n");
            StringWriter sw = new StringWriter();
            stack.printStackTrace(new PrintWriter(sw));
            out.append(sw).append("\n=== Last 200 lines of whatsapp.log ===\n");

            File waLog = new File(filesDir, "wa_sandbox/files/Logs/whatsapp.log");
            if (waLog.isFile()) {
                Deque<String> tail = new ArrayDeque<>(200);
                try (BufferedReader br = new BufferedReader(new FileReader(waLog))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (tail.size() >= 200) {
                            tail.removeFirst();
                        }
                        tail.addLast(line);
                    }
                }
                for (String line : tail) {
                    out.append(line).append('\n');
                }
            } else {
                out.append("(whatsapp.log not found at ").append(waLog.getAbsolutePath()).append(")\n");
            }

            try (FileOutputStream fos = new FileOutputStream(diagFile, false)) {
                fos.write(out.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }
}
