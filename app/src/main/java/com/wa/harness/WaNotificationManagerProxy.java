package com.wa.harness;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Person;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.Process;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Proxies NotificationManager.sService (INotificationManager) so notifications posted from
 * WhatsApp's virtualized context ("com.whatsapp") under Host UID succeed with valid host icons
 * and package names instead of failing with SecurityException or Bad notification icon errors.
 */
public final class WaNotificationManagerProxy {
    private static final String TAG = "WaHarness";
    private static final int MAX_LARGE_ICON_PX = 128;

    private static volatile boolean sInstalled = false;

    private WaNotificationManagerProxy() {}

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi", "DiscouragedPrivateApi"})
    public static synchronized boolean install(Context hostContext, WaRuntime.LogSink sink) {
        if (sInstalled) {
            return true;
        }
        try {
            Context appCtx = hostContext.getApplicationContext();
            String hostPkg = appCtx.getPackageName();

            Method getService = NotificationManager.class.getDeclaredMethod("getService");
            getService.setAccessible(true);
            Object originalService = getService.invoke(null);
            if (originalService == null) {
                if (sink != null) {
                    sink.log("  AVISO WaNotificationManagerProxy: INotificationManager nulo");
                }
                return false;
            }

            if (!Proxy.isProxyClass(originalService.getClass())) {
                Field sServiceField = NotificationManager.class.getDeclaredField("sService");
                sServiceField.setAccessible(true);

                Class<?> iNmCls = Class.forName("android.app.INotificationManager");
                Object proxy = Proxy.newProxyInstance(
                        iNmCls.getClassLoader(),
                        new Class<?>[] { iNmCls },
                        (p, method, args) -> invokeProxied(originalService, hostPkg, method, args));
                sServiceField.set(null, proxy);
            }

            sInstalled = true;
            if (sink != null) {
                sink.log("  WaNotificationManagerProxy instalado em NotificationManager.sService");
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "[WaNotificationManagerProxy] install failed", t);
            if (sink != null) {
                sink.log("  AVISO WaNotificationManagerProxy falhou: " + t);
            }
            return false;
        }
    }

    private static Object invokeProxied(
            Object originalService,
            String hostPkg,
            Method method,
            Object[] args) throws Throwable {
        boolean targetsWhatsApp = false;
        Notification sanitizedNotification = null;

        if (args != null) {
            int waUid = resolveWhatsAppUid();
            int hostUid = Process.myUid();
            String methodName = method.getName();

            for (int i = 0; i < args.length; i++) {
                Object arg = args[i];
                if (arg instanceof String && WaPackageLocator.TARGET_PACKAGE.equals(arg)) {
                    args[i] = hostPkg;
                    targetsWhatsApp = true;
                } else if (arg instanceof Notification) {
                    sanitizedNotification = sanitizeNotification(hostPkg, (Notification) arg);
                }
            }

            if (targetsWhatsApp && waUid > 0 && waUid != hostUid && methodName.contains("ForPackage")) {
                for (int i = 0; i < args.length; i++) {
                    if (args[i] instanceof Integer && ((Integer) args[i]) == waUid) {
                        args[i] = hostUid;
                    }
                }
            }
        }

        try {
            return method.invoke(originalService, args);
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getTargetException();
            if (sanitizedNotification != null
                    && method.getName().startsWith("enqueueNotificationWithTag")
                    && (cause instanceof IllegalArgumentException || cause instanceof SecurityException)) {
                Log.w(TAG, "[WaNotificationManagerProxy] enqueue retry clearing shortcut/bubble/contentUris: " + cause);
                clearShortcutAndBubble(sanitizedNotification);
                stripWhatsAppContentUris(sanitizedNotification);
                try {
                    return method.invoke(originalService, args);
                } catch (InvocationTargetException retryIte) {
                    throw retryIte.getTargetException();
                }
            }
            throw cause;
        }
    }

    private static int resolveWhatsAppUid() {
        WaPackageLocator.WaPackageInfo info = WaRuntime.get().getPkgInfo();
        return (info != null && info.appInfo != null) ? info.appInfo.uid : -1;
    }

    @SuppressWarnings({"JavaReflectionMemberAccess", "DiscouragedPrivateApi", "deprecation"})
    private static Notification sanitizeNotification(String hostPkg, Notification n) {
        try {
            Icon fallbackIcon = Icon.createWithResource(hostPkg, R.drawable.ic_wa_notify);
            Icon small = n.getSmallIcon();
            if (small == null || isWhatsAppResourceIcon(small)) {
                setFieldIfPresent(Notification.class, n, "mSmallIcon", fallbackIcon);
                n.icon = R.drawable.ic_wa_notify;
            }

            Icon large = n.getLargeIcon();
            if (isWhatsAppResourceIcon(large)) {
                Bitmap rendered = renderWhatsAppIconBitmap(large);
                Icon replacement = rendered != null ? Icon.createWithBitmap(rendered) : fallbackIcon;
                setFieldIfPresent(Notification.class, n, "mLargeIcon", replacement);
            }

            if (n.extras != null) {
                sanitizeExtraIcon(n.extras, Notification.EXTRA_LARGE_ICON, hostPkg, fallbackIcon);
                sanitizeExtraIcon(n.extras, Notification.EXTRA_LARGE_ICON_BIG, hostPkg, fallbackIcon);
                sanitizeExtraIcon(n.extras, Notification.EXTRA_SMALL_ICON, hostPkg, fallbackIcon);
            }

            if (n.actions != null) {
                for (Notification.Action action : n.actions) {
                    if (action == null) {
                        continue;
                    }
                    Icon actionIcon = action.getIcon();
                    if (isWhatsAppResourceIcon(actionIcon)) {
                        setFieldIfPresent(Notification.Action.class, action, "mIcon", fallbackIcon);
                        action.icon = R.drawable.ic_wa_notify;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "[WaNotificationManagerProxy] sanitizeNotification WARN: " + t);
        }
        return n;
    }

    @SuppressWarnings("deprecation")
    private static void sanitizeExtraIcon(
            Bundle extras,
            String key,
            String hostPkg,
            Icon fallbackIcon) {
        if (!extras.containsKey(key)) {
            return;
        }
        Object val = extras.get(key);
        if (val instanceof Icon && isWhatsAppResourceIcon((Icon) val)) {
            Bitmap rendered = renderWhatsAppIconBitmap((Icon) val);
            if (Notification.EXTRA_SMALL_ICON.equals(key)) {
                extras.putParcelable(key, Icon.createWithResource(hostPkg, R.drawable.ic_wa_notify));
            } else {
                extras.putParcelable(key, rendered != null ? Icon.createWithBitmap(rendered) : fallbackIcon);
            }
        }
    }

    private static boolean isWhatsAppResourceIcon(Icon icon) {
        return icon != null
                && icon.getType() == Icon.TYPE_RESOURCE
                && WaPackageLocator.TARGET_PACKAGE.equals(icon.getResPackage());
    }

    private static Bitmap renderWhatsAppIconBitmap(Icon icon) {
        try {
            WaAssetLoader loader = WaRuntime.get().getAssetLoader();
            if (loader == null) {
                return null;
            }
            Resources waRes = loader.getBaseResources();
            if (waRes == null) {
                waRes = loader.getResources();
            }
            if (waRes == null) {
                return null;
            }
            Drawable d = waRes.getDrawable(icon.getResId(), null);
            if (d == null) {
                return null;
            }
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                Bitmap bmp = ((BitmapDrawable) d).getBitmap();
                if (bmp.getWidth() <= MAX_LARGE_ICON_PX && bmp.getHeight() <= MAX_LARGE_ICON_PX) {
                    return bmp;
                }
            }
            int w = Math.min(MAX_LARGE_ICON_PX, Math.max(48, d.getIntrinsicWidth()));
            int h = Math.min(MAX_LARGE_ICON_PX, Math.max(48, d.getIntrinsicHeight()));
            Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            d.setBounds(0, 0, w, h);
            d.draw(canvas);
            return bitmap;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings({"JavaReflectionMemberAccess", "DiscouragedPrivateApi"})
    private static void clearShortcutAndBubble(Notification n) {
        setFieldIfPresent(Notification.class, n, "mShortcutId", null);
        setFieldIfPresent(Notification.class, n, "mBubbleMetadata", null);
    }

    /**
     * Strips any content://com.whatsapp.* Uri or URI-backed Icon from the Notification so
     * NotificationManagerService does not reject enqueue with SecurityException for Host UID.
     */
    private static void stripWhatsAppContentUris(Notification n) {
        if (n == null) {
            return;
        }
        if (isBlockedWhatsAppContentUri(n.sound)) {
            n.sound = null;
        }
        try {
            if (isUriIconForWhatsApp(n.getSmallIcon())) {
                // Keep small icon valid via host package icon already enforced during sanitize
                setFieldIfPresent(Notification.class, n, "mSmallIcon", null);
            }
            if (isUriIconForWhatsApp(n.getLargeIcon())) {
                setFieldIfPresent(Notification.class, n, "mLargeIcon", null);
            }
        } catch (Throwable ignored) {
        }
        if (n.extras != null) {
            stripBundleWhatsAppContentUris(n.extras, 0);
        }
    }

    private static void stripBundleWhatsAppContentUris(Bundle bundle, int depth) {
        if (bundle == null || depth > 5) {
            return;
        }
        List<String> keys = new ArrayList<>(bundle.keySet());
        for (String key : keys) {
            Object val;
            try {
                val = bundle.get(key);
            } catch (Throwable ignored) {
                continue;
            }
            if (val instanceof Uri) {
                if (isBlockedWhatsAppContentUri((Uri) val)) {
                    bundle.remove(key);
                    if ("uri".equals(key)) {
                        bundle.remove("type");
                    }
                }
            } else if (val instanceof String && isBlockedWhatsAppContentUriString((String) val)) {
                if ("android.backgroundImageUri".equals(key) || "uri".equals(key)) {
                    bundle.remove(key);
                    if ("uri".equals(key)) {
                        bundle.remove("type");
                    }
                }
            } else if (val instanceof Icon) {
                if (isUriIconForWhatsApp((Icon) val)) {
                    bundle.remove(key);
                }
            } else if (Build.VERSION.SDK_INT >= 28 && val instanceof Person) {
                Person cleaned = stripPersonIconIfBlocked((Person) val);
                if (cleaned != val) {
                    bundle.putParcelable(key, cleaned);
                }
            } else if (val instanceof Bundle) {
                stripBundleWhatsAppContentUris((Bundle) val, depth + 1);
            } else if (val instanceof Parcelable[]) {
                Parcelable[] arr = (Parcelable[]) val;
                for (int i = 0; i < arr.length; i++) {
                    Parcelable p = arr[i];
                    if (p instanceof Bundle) {
                        stripBundleWhatsAppContentUris((Bundle) p, depth + 1);
                    } else if (p instanceof Uri && isBlockedWhatsAppContentUri((Uri) p)) {
                        arr[i] = null;
                    } else if (p instanceof Icon && isUriIconForWhatsApp((Icon) p)) {
                        arr[i] = null;
                    } else if (Build.VERSION.SDK_INT >= 28 && p instanceof Person) {
                        arr[i] = stripPersonIconIfBlocked((Person) p);
                    }
                }
            } else if (val instanceof ArrayList<?>) {
                ArrayList<?> list = (ArrayList<?>) val;
                boolean modified = false;
                ArrayList<Object> cleanedList = new ArrayList<>(list.size());
                for (Object item : list) {
                    if (item instanceof Bundle) {
                        stripBundleWhatsAppContentUris((Bundle) item, depth + 1);
                        cleanedList.add(item);
                    } else if (item instanceof Uri && isBlockedWhatsAppContentUri((Uri) item)) {
                        modified = true;
                    } else if (item instanceof Icon && isUriIconForWhatsApp((Icon) item)) {
                        modified = true;
                    } else if (Build.VERSION.SDK_INT >= 28 && item instanceof Person) {
                        Person cp = stripPersonIconIfBlocked((Person) item);
                        if (cp != item) {
                            modified = true;
                        }
                        cleanedList.add(cp);
                    } else {
                        cleanedList.add(item);
                    }
                }
                if (modified) {
                    try {
                        @SuppressWarnings("unchecked")
                        ArrayList<Parcelable> parcelList = (ArrayList<Parcelable>) (ArrayList<?>) cleanedList;
                        bundle.putParcelableArrayList(key, parcelList);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static Person stripPersonIconIfBlocked(Person person) {
        if (Build.VERSION.SDK_INT < 28 || person == null) {
            return person;
        }
        Icon icon = person.getIcon();
        if (!isUriIconForWhatsApp(icon)) {
            return person;
        }
        Person.Builder builder = new Person.Builder()
                .setName(person.getName())
                .setKey(person.getKey())
                .setBot(person.isBot())
                .setImportant(person.isImportant());
        String pUri = person.getUri();
        if (pUri != null && !isBlockedWhatsAppContentUriString(pUri)) {
            builder.setUri(pUri);
        }
        return builder.build();
    }

    private static boolean isUriIconForWhatsApp(Icon icon) {
        if (icon == null || Build.VERSION.SDK_INT < 28) {
            return false;
        }
        int type = icon.getType();
        if (type == Icon.TYPE_URI || (Build.VERSION.SDK_INT >= 30 && type == Icon.TYPE_URI_ADAPTIVE_BITMAP)) {
            return isBlockedWhatsAppContentUri(icon.getUri());
        }
        return false;
    }

    private static boolean isBlockedWhatsAppContentUri(Uri uri) {
        return uri != null && isBlockedWhatsAppContentUriString(uri.toString());
    }

    private static boolean isBlockedWhatsAppContentUriString(String uriStr) {
        return uriStr != null && uriStr.startsWith("content://com.whatsapp");
    }

    private static void setFieldIfPresent(Class<?> owner, Object target, String name, Object value) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
        }
    }
}
