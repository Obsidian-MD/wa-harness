package com.wa.harness;

import android.os.Build;

import java.io.File;
import java.lang.reflect.Method;

/**
 * Unlocks hidden Android framework APIs (ActivityThread, LoadedApk, IActivityTaskManager)
 * using WhatsApp's own libhiddenapis2.so + ApiExemption when available, with VMRuntime fallback.
 */
public final class WaHiddenApiHelper {
    private static volatile boolean sAttempted = false;
    private static volatile boolean sExempted = false;

    private WaHiddenApiHelper() {}

    public static synchronized boolean ensureExempted(
            ClassLoader waClassLoader,
            File libsSpoDir,
            Method guestLoadMethod) {
        if (sExempted) {
            return true;
        }
        if (sAttempted) {
            return false;
        }
        sAttempted = true;

        // First try direct VMRuntime hidden API exemption (no extra .so loads needed).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                Method forName = Class.class.getDeclaredMethod("forName", String.class);
                Method getDeclaredMethod = Class.class.getDeclaredMethod(
                        "getDeclaredMethod", String.class, Class[].class);
                Class<?> vmRuntimeClass = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
                Method getRuntime = (Method) getDeclaredMethod.invoke(
                        vmRuntimeClass, "getRuntime", new Class<?>[0]);
                Method setExemptions = (Method) getDeclaredMethod.invoke(
                        vmRuntimeClass, "setHiddenApiExemptions", new Class<?>[] { String[].class });
                Object runtime = getRuntime.invoke(null);
                setExemptions.invoke(runtime, (Object) new String[] { "L" });
                sExempted = true;
                return true;
            } catch (Throwable ignored) {
                // Fall back to WhatsApp's native hiddenapis2 helper below.
            }
        }

        try {
            if (libsSpoDir != null && guestLoadMethod != null) {
                File forceDlopen = new File(libsSpoDir, "libforce_dlopen.so");
                if (forceDlopen.exists()) {
                    guestLoadMethod.invoke(null, forceDlopen.getAbsolutePath());
                }
                File hiddenApis = new File(libsSpoDir, "libhiddenapis2.so");
                if (hiddenApis.exists()) {
                    guestLoadMethod.invoke(null, hiddenApis.getAbsolutePath());
                }
            }
            Class<?> apiExemptionCls = Class.forName(
                    "com.facebook.common.hiddenapis2.ApiExemption", true, waClassLoader);
            Method removeRestriction = apiExemptionCls.getDeclaredMethod("removeRestriction_DO_NOT_USE");
            Object res = removeRestriction.invoke(null);
            if (Boolean.TRUE.equals(res)) {
                sExempted = true;
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }

    public static boolean isExempted() {
        return sExempted;
    }
}
