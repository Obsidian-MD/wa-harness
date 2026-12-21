package com.wa.harness.mods;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.util.Log;
import android.util.SparseIntArray;

import com.wa.harness.WaRuntime;
import com.wa.mods.api.ActivityListener;
import com.wa.mods.api.Activities;
import com.wa.mods.api.ModContext;
import com.wa.mods.api.ModLog;
import com.wa.mods.api.ModResources;
import com.wa.mods.api.PackHandler;
import com.wa.mods.api.PackInfo;
import com.wa.mods.api.Packs;
import com.wa.mods.api.Screen;
import com.wa.mods.api.Settings;
import com.wa.mods.api.StateSupplier;

import java.io.File;
import java.util.List;

/** The harness side of {@link ModContext}: every call records into the mod's {@link ModRegistry.Loaded}. */
final class ModContextImpl implements ModContext {
    private final ModManifest manifest;
    private final File dataDir;
    private final Context host;
    private final ModRegistry.Loaded record;
    private final com.wa.harness.trace.hooks.WaModHooks hooks = new com.wa.harness.trace.hooks.WaModHooks();
    private final ModNatives natives = new ModNatives();

    ModContextImpl(ModManifest manifest, File dataDir, Context host, ModRegistry.Loaded record) {
        this.manifest = manifest;
        this.dataDir = dataDir;
        this.host = host;
        this.record = record;
        record.cleanups.add(hooks::unhookAll);
        record.cleanups.add(natives::release);
    }

    @Override public String id() { return manifest.id; }

    @Override public File dataDir() {
        //noinspection ResultOfMethodCallIgnored
        dataDir.mkdirs();
        return dataDir;
    }

    @Override public Context hostContext() { return host; }

    @Override public ModLog log() {
        return new ModLog() {
            @Override public void i(String m) { Log.i("WaHarness", "[" + manifest.id + "] " + m); }
            @Override public void w(String m, Throwable e) { Log.w("WaHarness", "[" + manifest.id + "] " + m, e); }
        };
    }

    @Override public Activities activities() {
        return listener -> record.listeners.add(listener);
    }

    @Override public Settings settings() {
        return new Settings() {
            @Override public void category(String categoryId, String title, int order) {
                record.categories.put(categoryId, new ModRegistry.Category(categoryId, title, order));
            }
            @Override public void entry(String categoryId, String key, String title, String icon, StateSupplier state, Screen screen) {
                record.entries.add(new ModRegistry.Entry(manifest.id, categoryId, key, title, icon, state, screen));
            }
        };
    }

    @Override public Packs packs() {
        return new Packs() {
            @Override public void handle(String type, PackHandler handler) {
                record.packHandlers.put(type, handler);
                try {
                    handler.onChanged(WaModLoader.get().enabledPacks(type));
                } catch (Throwable t) {
                    Log.w("WaHarness", "[" + manifest.id + "] pack handler", t);
                }
            }
            @Override public List<PackInfo> list(String type) {
                return WaModLoader.get().packsOfType(type);
            }
            @Override public File exportDir(File dir, String suggestedName) throws Exception {
                return WaModLoader.get().exportFolder(dir, suggestedName, ".wapack");
            }
        };
    }

    @Override public ModResources resources() {
        return new ModResources() {
            @Override public void setColorOverrides(SparseIntArray overrides) {
                record.colorOverrides = overrides;
                WaModLoader.get().onResourcesChanged();
            }
            @Override public void setTypeface(Typeface typeface) {
                record.typeface = typeface;
                WaModLoader.get().onResourcesChanged();
            }
            @Override public void clear() {
                record.colorOverrides = null;
                record.typeface = null;
                WaModLoader.get().onResourcesChanged();
            }
            @Override public Resources waResources() {
                return WaRuntime.get().getAssetLoader().getBaseResources();
            }
        };
    }

    @Override public File publicDir() {
        File dir = new File(WaStorage.root(host), ModZip.sanitizeSlug(manifest.id));
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    @Override public com.wa.mods.api.Hooks hooks() { return hooks; }

    @Override public com.wa.mods.api.Natives natives() { return natives; }

    @Override public com.wa.mods.api.WhatsApp wa() {
        return new com.wa.mods.api.WhatsApp() {
            @Override public ClassLoader classLoader() { return WaRuntime.get().getWaClassLoader(); }
            @Override public String apkPath() { return WaRuntime.get().getPkgInfo().sourceDir; }
            @Override public long versionCode() { return WaRuntime.get().getPkgInfo().longVersionCode; }
            @Override public Context context() { return WaRuntime.get().getWaContext(); }
        };
    }
}
