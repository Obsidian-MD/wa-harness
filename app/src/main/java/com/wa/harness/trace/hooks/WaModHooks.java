package com.wa.harness.trace.hooks;

import com.wa.mods.api.Hooks;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** {@link Hooks} for one mod, on {@link WaArtHook}. Remembers its targets so disabling the mod restores them. */
public final class WaModHooks implements Hooks {
    // LSPlant's UnHook while a thread is still inside the method (the XMPP reader blocks in one) corrupts the
    // heap and the next GC aborts in MarkRoots. So a method is hooked natively once per process and never
    // unhooked: unhook detaches the callback and the bridge calls the original; hooking again reattaches.
    private static final Map<Member, Bridge> BRIDGES = new HashMap<>();
    private final Set<Member> installed = new LinkedHashSet<>();

    @Override public boolean ready() {
        return WaArtHook.ensureReady();
    }

    @Override public String error() {
        return WaArtHook.error();
    }

    @Override public Method hook(Member target, Callback callback) {
        if (!WaArtHook.ensureReady()) return null;
        synchronized (BRIDGES) {
            Bridge bridge = BRIDGES.get(target);
            if (bridge == null) {
                bridge = new Bridge(target);
                bridge.callback = callback;
                Method backup;
                try {
                    backup = WaArtHook.hook(target, bridge, Bridge.method());
                } catch (NoSuchMethodException e) {
                    return null;
                }
                if (backup == null) return null;
                backup.setAccessible(true);
                bridge.backup = backup;
                BRIDGES.put(target, bridge);
            } else if (bridge.callback != null) {
                return null;
            }
            bridge.callback = callback;
            synchronized (installed) {
                installed.add(target);
            }
            return bridge.backup;
        }
    }

    @Override public boolean unhook(Member target) {
        synchronized (installed) {
            if (!installed.remove(target)) return false;
        }
        synchronized (BRIDGES) {
            Bridge bridge = BRIDGES.get(target);
            if (bridge != null) bridge.callback = null;
        }
        return true;
    }

    public void unhookAll() {
        List<Member> all;
        synchronized (installed) {
            all = new ArrayList<>(installed);
        }
        for (Member m : all) unhook(m);
    }

    // Public: LSPlant calls callback() from a stub class in another dex; a mod's own class would be
    // unreachable from there (IllegalAccessError), so the harness owns the hooker.
    public static final class Bridge {
        private final boolean isStatic;
        volatile Method backup;
        volatile Callback callback;

        Bridge(Member target) {
            this.isStatic = Modifier.isStatic(target.getModifiers());
        }

        static Method method() throws NoSuchMethodException {
            return Bridge.class.getDeclaredMethod("callback", Object[].class);
        }

        public Object callback(Object[] args) throws Throwable {
            Callback c = callback;
            if (c != null) return c.call(args);
            try {
                return isStatic ? backup.invoke(null, args) : backup.invoke(args[0], Arrays.copyOfRange(args, 1, args.length));
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
