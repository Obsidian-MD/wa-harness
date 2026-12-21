package com.wa.harness.mods;

import com.wa.harness.NativeBridge;
import com.wa.harness.WaAbi;
import com.wa.harness.WaRuntime;
import com.wa.harness.trace.WaTrace;
import com.wa.mods.api.Natives;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** {@link Natives} for one mod. A native library cannot be unloaded, so builtins load once per process. */
final class ModNatives implements Natives {
    private static final Map<String, Integer> LOADED = new HashMap<>();
    private Listener listener;

    @Override public void setListener(Listener l) {
        listener = l;
        WaTrace.setListener(l);
    }

    @Override public void setEventsEnabled(boolean enabled) {
        NativeBridge.ensureLoaded();
        NativeBridge.nativeSetNativeTrace(enabled);
    }

    @Override public int loadBuiltin(String soName) {
        synchronized (LOADED) {
            Integer rc = LOADED.get(soName);
            if (rc != null) return rc;
            NativeBridge.ensureLoaded();
            File so = extract(soName);
            rc = so == null ? -100 : NativeBridge.nativeLoadAnonymousMod(so.getAbsolutePath());
            LOADED.put(soName, rc);
            return rc;
        }
    }

    @Override public int applyPendingHooks() {
        return NativeBridge.nativeApplyPendingHooks();
    }

    @Override public String hookSummary() {
        return NativeBridge.nativeGetNativeHookSummary();
    }

    /** Disabling the mod: stop emission and drop its listener (if it is still the active one). */
    void release() {
        try {
            if (listener != null && WaTrace.listener() == listener) {
                WaTrace.setListener(null);
                NativeBridge.nativeSetNativeTrace(false);
            }
        } catch (Throwable ignored) {
        }
    }

    private File extract(String soName) {
        try {
            File out = new File(WaRuntime.get().getSandboxRoot(), "mods/.builtin/" + soName);
            File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return null;
            try (ZipFile zip = new ZipFile(WaRuntime.get().getHostContext().getApplicationInfo().sourceDir)) {
                ZipEntry entry = zip.getEntry("lib/" + WaAbi.current() + "/" + soName);
                if (entry == null) return null;
                if (out.isFile() && out.length() == entry.getSize()) return out;
                try (InputStream in = zip.getInputStream(entry); FileOutputStream fos = new FileOutputStream(out, false)) {
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) fos.write(buf, 0, n);
                }
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }
}
