package com.wa.harness;

import android.app.Application;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-process virtualization for WhatsApp Services (e.g. MessageService).
 * Avoids AMS SecurityException when WhatsApp workers call startService / stopService / bindService
 * with ComponentName{com.whatsapp/...} under the Host UID.
 */
public final class WaVirtualServices {
    private static final String TAG = "WaHarness";
    private static final Map<String, Service> sActiveServices = new HashMap<>();
    private static final Map<ServiceConnection, ComponentName> sVirtualBindings = new IdentityHashMap<>();
    private static final AtomicInteger sStartIdCounter = new AtomicInteger(1);
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    private WaVirtualServices() {}

    public static boolean isWhatsAppServiceIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        ComponentName cn = intent.getComponent();
        if (cn != null) {
            return WaPackageLocator.TARGET_PACKAGE.equals(cn.getPackageName())
                    || cn.getClassName().startsWith("com.whatsapp.");
        }
        return WaPackageLocator.TARGET_PACKAGE.equals(intent.getPackage());
    }

    public static ComponentName startService(Intent intent) {
        if (!isWhatsAppServiceIntent(intent) || intent.getComponent() == null) {
            return null;
        }
        ComponentName target = intent.getComponent();
        String className = target.getClassName();
        int startId = sStartIdCounter.getAndIncrement();
        Intent copy = new Intent(intent);

        runOnMain(() -> {
            try {
                Service service = getOrCreateService(className);
                if (service != null) {
                    service.onStartCommand(copy, 0, startId);
                    Log.w(TAG, "[WaVirtualServices] startService " + className + " id=" + startId);
                    if (className.endsWith(".MessageService")) {
                        Context hostCtx = WaRuntime.get().getHostContext();
                        if (hostCtx != null) {
                            WaKeepAliveService.ensureStarted(hostCtx);
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "[WaVirtualServices] startService WARN " + className + ": " + t);
            }
        });
        return target;
    }

    public static boolean stopService(Intent intent) {
        if (!isWhatsAppServiceIntent(intent) || intent.getComponent() == null) {
            return false;
        }
        String className = intent.getComponent().getClassName();
        final boolean[] existed = new boolean[1];
        synchronized (sActiveServices) {
            existed[0] = sActiveServices.containsKey(className);
        }

        runOnMain(() -> {
            Service removed;
            synchronized (sActiveServices) {
                removed = sActiveServices.remove(className);
            }
            if (removed != null) {
                try {
                    removed.onDestroy();
                    Log.w(TAG, "[WaVirtualServices] stopService destroyed " + className);
                } catch (Throwable t) {
                    Log.w(TAG, "[WaVirtualServices] stopService WARN " + className + ": " + t);
                }
            } else {
                Log.w(TAG, "[WaVirtualServices] stopService no-op (not running): " + className);
            }
        });
        return existed[0];
    }

    public static boolean bindService(Intent intent, ServiceConnection conn, int flags) {
        if (!isWhatsAppServiceIntent(intent) || intent.getComponent() == null || conn == null) {
            return false;
        }
        ComponentName target = intent.getComponent();
        String className = target.getClassName();
        Intent copy = new Intent(intent);

        runOnMain(() -> {
            try {
                Service service = getOrCreateService(className);
                if (service != null) {
                    IBinder binder = service.onBind(copy);
                    synchronized (sVirtualBindings) {
                        sVirtualBindings.put(conn, target);
                    }
                    conn.onServiceConnected(target, binder);
                    Log.w(TAG, "[WaVirtualServices] bindService " + className + " flags=" + flags);
                }
            } catch (Throwable t) {
                Log.w(TAG, "[WaVirtualServices] bindService WARN " + className + ": " + t);
            }
        });
        return true;
    }

    public static boolean unbindIfVirtual(ServiceConnection conn) {
        if (conn == null) {
            return false;
        }
        ComponentName target;
        synchronized (sVirtualBindings) {
            target = sVirtualBindings.remove(conn);
        }
        if (target == null) {
            return false;
        }
        runOnMain(() -> {
            Service service;
            synchronized (sActiveServices) {
                service = sActiveServices.get(target.getClassName());
            }
            if (service != null) {
                try {
                    service.onUnbind(new Intent().setComponent(target));
                } catch (Throwable ignored) {
                }
            }
        });
        return true;
    }

    private static Service getOrCreateService(String className) {
        synchronized (sActiveServices) {
            Service existing = sActiveServices.get(className);
            if (existing != null) {
                return existing;
            }
        }

        WaRuntime rt = WaRuntime.get();
        ClassLoader waLoader = rt.getWaClassLoader();
        WaContext waContext = rt.getWaContext();
        if (waLoader == null || waContext == null) {
            return null;
        }

        try {
            Class<?> cls = Class.forName(className, true, waLoader);
            Service service = (Service) cls.getDeclaredConstructor().newInstance();

            Method attachBase = ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
            attachBase.setAccessible(true);
            attachBase.invoke(service, waContext);

            Application appShell = rt.getAppShell();
            if (appShell != null) {
                setFieldIfPresent(service, Service.class, "mApplication", appShell);
            }
            setFieldIfPresent(service, Service.class, "mClassName", className);

            service.onCreate();
            synchronized (sActiveServices) {
                sActiveServices.put(className, service);
            }
            Log.w(TAG, "[WaVirtualServices] created " + className);
            return service;
        } catch (Throwable t) {
            Log.w(TAG, "[WaVirtualServices] create WARN " + className + ": " + t);
            return null;
        }
    }

    private static void setFieldIfPresent(Object target, Class<?> owner, String fieldName, Object value) {
        try {
            Field f = owner.getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            sMainHandler.post(action);
        }
    }
}
