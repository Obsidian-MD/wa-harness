package com.wa.harness.mods;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.util.Log;

import com.wa.harness.NativeBridge;
import com.wa.harness.WaRuntime;
import com.wa.mods.api.PackHandler;
import com.wa.mods.api.PackInfo;
import com.wa.mods.api.WaMod;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dalvik.system.InMemoryDexClassLoader;

/**
 * Generic, payload-agnostic loader for {@code .wamod} mods and {@code .wapack} packs under
 * {@code /sdcard/WaHarness/<account>/{mods,packs}}. It installs, enables (hot reload), disables,
 * exports and removes; it never looks at what a mod or pack contains.
 *
 * <p>Code stays anonymous in the process: dex is read into memory and loaded with
 * {@link InMemoryDexClassLoader} (parent = the harness loader, never WhatsApp's); native mods keep the
 * existing {@link NativeBridge#nativeLoadAnonymousMod} path. After each load a {@code /proc/self/maps}
 * scan checks that no mod file path leaked, and the result goes to the report.
 */
public final class WaModLoader {
    private static final String TAG = "WaHarness";
    private static final WaModLoader INSTANCE = new WaModLoader();

    public static WaModLoader get() {
        return INSTANCE;
    }

    public static final class Item implements PackInfo {
        public final ModManifest manifest;
        public final File dir;
        public boolean enabled;
        boolean restartPending;

        Item(ModManifest manifest, File dir, boolean enabled) {
            this.manifest = manifest;
            this.dir = dir;
            this.enabled = enabled;
        }

        @Override public String id() { return manifest.id; }
        @Override public String name() { return manifest.name; }
        @Override public String version() { return manifest.version; }
        @Override public File dir() { return dir; }
        @Override public boolean enabled() { return enabled; }
    }

    private Context host;
    private File stateFile;
    private final Map<String, Loaded> live = new java.util.LinkedHashMap<>();

    private static final class Loaded {
        WaMod instance;
        ClassLoader loader;
    }

    private WaModLoader() {}

    /** The storage root the live mods were loaded from. */
    private File root;

    /** True when all-files access arrived after boot, so the mods still run from the private fallback. */
    public synchronized boolean needsRelocation() {
        return host != null && root != null && !root.equals(WaStorage.root(host));
    }

    /**
     * Moves the private fallback folder into /sdcard/WaHarness/<account> and reloads the mods from there.
     * Nothing already in the public folder is overwritten; conflicting files stay in the old folder.
     */
    public synchronized String relocate() throws Exception {
        if (!needsRelocation()) return "Pasta relida";
        File from = root;
        File to = WaStorage.root(host);
        List<String> wasLive = new java.util.ArrayList<>(live.keySet());
        for (String id : wasLive) disableInternal(id);
        int kept = merge(from, to);
        root = to;
        installBundled(host);
        for (Item item : scanMods()) {
            if (item.enabled) {
                try {
                    enableInternal(item);
                } catch (Throwable t) {
                    Log.w(TAG, "[ModLoader] enable " + item.manifest.id, t);
                }
            }
        }
        notifyPackHandlers();
        onResourcesChanged();
        return kept == 0 ? "Mods movidos para " + to.getAbsolutePath()
                : "Mods movidos; " + kept + " arquivo(s) já existiam e ficaram em " + from.getAbsolutePath();
    }

    private static boolean sameContent(File a, File b) throws java.io.IOException {
        return a.length() == b.length() && java.util.Arrays.equals(
                java.nio.file.Files.readAllBytes(a.toPath()), java.nio.file.Files.readAllBytes(b.toPath()));
    }

    /** Moves src's children into dst without overwriting; identical duplicates go, differing files stay in src. */
    private static int merge(File src, File dst) throws java.io.IOException {
        File[] kids = src.listFiles();
        if (kids == null) return 0;
        //noinspection ResultOfMethodCallIgnored
        dst.mkdirs();
        int kept = 0;
        for (File k : kids) {
            File target = new File(dst, k.getName());
            if (!target.exists()) {
                if (!k.renameTo(target)) {
                    if (k.isDirectory()) ModZip.copyRecursive(k, target);
                    else java.nio.file.Files.copy(k.toPath(), target.toPath());
                    ModZip.deleteRecursive(k);
                }
            } else if (k.isDirectory() && target.isDirectory()) {
                kept += merge(k, target);
            } else if (k.isFile() && target.isFile() && sameContent(k, target)) {
                //noinspection ResultOfMethodCallIgnored
                k.delete();
            } else {
                kept++;
            }
        }
        //noinspection ResultOfMethodCallIgnored
        src.delete();
        return kept;
    }

    /** Called once on the background init thread. */
    public synchronized void init(Context hostContext) {
        this.host = hostContext;
        this.root = WaStorage.root(hostContext);
        File priv = WaStorage.privateRoot(hostContext);
        if (!priv.equals(root) && priv.isDirectory()) {
            try {
                int kept = merge(priv, root);
                Log.i(TAG, "[ModLoader] private folder moved to " + root + ", kept " + kept);
            } catch (Throwable t) {
                Log.w(TAG, "[ModLoader] move private folder", t);
            }
        }
        this.stateFile = new File(WaRuntime.get().getSandboxRoot(), "mods_state.json");
        try {
            WaMigration.runOnce(hostContext);
        } catch (Throwable t) {
            Log.w(TAG, "[ModLoader] migracao", t);
        }
        try {
            installBundled(hostContext);
        } catch (Throwable t) {
            Log.w(TAG, "[ModLoader] bundled", t);
        }
        for (Item item : scanMods()) {
            if (item.enabled) {
                try {
                    enableInternal(item);
                } catch (Throwable t) {
                    Log.w(TAG, "[ModLoader] enable " + item.manifest.id, t);
                }
            }
        }
        notifyPackHandlers();
    }

    // --- listing ---

    public synchronized List<Item> scanMods() {
        return scan(WaStorage.modsDir(host), false);
    }

    public synchronized List<Item> scanPacks() {
        return scan(WaStorage.packsDir(host), true);
    }

    private List<Item> scan(File dir, boolean packs) {
        List<Item> out = new ArrayList<>();
        File[] kids = dir.listFiles();
        if (kids == null) return out;
        JSONObject state = readState();
        for (File d : kids) {
            if (!d.isDirectory() || d.getName().startsWith(".")) continue;
            File mf = new File(d, "manifest.json");
            if (!mf.isFile()) continue;
            try {
                ModManifest m = ModManifest.parse(ModZip.readUtf8(mf), d.getName());
                if (packs != m.isPack()) continue;
                boolean enabled = state.optJSONObject(m.id) != null && state.optJSONObject(m.id).optBoolean("enabled", false);
                out.add(new Item(m, d, enabled));
            } catch (Exception e) {
                Log.w(TAG, "[ModLoader] manifesto invalido em " + d.getName() + ": " + e.getMessage());
            }
        }
        Collections.sort(out, Comparator.comparing(i -> i.manifest.name.toLowerCase(Locale.US)));
        return out;
    }

    public synchronized List<PackInfo> packsOfType(String type) {
        List<PackInfo> out = new ArrayList<>();
        for (Item i : scanPacks()) if (type.equals(i.manifest.type)) out.add(i);
        return out;
    }

    public synchronized List<PackInfo> enabledPacks(String type) {
        List<PackInfo> out = new ArrayList<>();
        for (Item i : scanPacks()) if (i.enabled && type.equals(i.manifest.type)) out.add(i);
        return out;
    }

    // --- enable / disable (hot reload) ---

    public synchronized void setEnabled(Item item, boolean enabled) throws Exception {
        if (enabled == item.enabled && enabled == live.containsKey(item.manifest.id)) return;
        if (enabled) {
            enableInternal(item);
        } else {
            disableInternal(item.manifest.id);
        }
        item.enabled = enabled;
        writeEnabled(item.manifest.id, enabled, enabled ? dexSha(item) : null);
        if (item.manifest.isPack()) {
            notifyPackHandlers();
        } else {
            onResourcesChanged();
        }
    }

    private void enableInternal(Item item) throws Exception {
        ModManifest m = item.manifest;
        if (m.isPack()) return;
        if (live.containsKey(m.id)) return;

        if (!m.entry.isEmpty()) {
            File dex = new File(item.dir, "classes.dex");
            if (!dex.isFile()) throw new Exception("classes.dex ausente");
            String sha = sha256(dex);
            String known = knownSha(m.id);
            if (known != null && !known.equals(sha)) {
                writeEnabled(m.id, false, null);
                throw new Exception("dex mudou desde a ativacao; mod desligado por seguranca");
            }
            ByteBuffer buf = readToBuffer(dex);
            ClassLoader loader = new InMemoryDexClassLoader(buf, getClass().getClassLoader());
            WaMod mod = (WaMod) loader.loadClass(m.entry).getDeclaredConstructor().newInstance();
            ModRegistry.Loaded record = ModRegistry.get().open(m.id);
            ModContextImpl ctx = new ModContextImpl(m, new File(item.dir, "data"), host, record);
            record.onDisable = mod::onDisable;
            mod.onEnable(ctx);
            Loaded l = new Loaded();
            l.instance = mod;
            l.loader = loader;
            live.put(m.id, l);
            checkAnonymity(item);
        } else if (!m.entrySo.isEmpty()) {
            File so = new File(item.dir, m.entrySo);
            if (!so.isFile()) throw new Exception(".so ausente: " + so.getName());
            int rc = NativeBridge.nativeLoadAnonymousMod(so.getAbsolutePath());
            Log.w(TAG, "[ModLoader] mod=" + m.id + " so load rc=" + rc);
            Loaded l = new Loaded();
            live.put(m.id, l);
            checkAnonymity(item);
        }
    }

    private void disableInternal(String modId) {
        ModRegistry.get().close(modId);
        Loaded l = live.remove(modId);
        if (l != null && l.loader != null) {
            // Dropping the only reference lets ART unmap the in-memory dex; a native .so cannot be unloaded.
            l.instance = null;
            l.loader = null;
        }
    }

    public synchronized void onResourcesChanged() {
        try {
            com.wa.harness.WaThemedResources.refreshFromMods();
        } catch (Throwable ignored) {
        }
        recreateCurrent();
    }

    private void recreateCurrent() {
        Activity a = WaRuntime.get().getCurrentActivity();
        if (a != null && !a.isFinishing()) {
            try {
                a.runOnUiThread(a::recreate);
            } catch (Throwable ignored) {
            }
        }
    }

    /** Hand every enabled mod's pack handler the current set of enabled packs of its type. */
    private void notifyPackHandlers() {
        for (ModRegistry.Loaded l : ModRegistry.get().records()) {
            for (Map.Entry<String, PackHandler> e : l.packHandlers.entrySet()) {
                try {
                    e.getValue().onChanged(enabledPacks(e.getKey()));
                } catch (Throwable t) {
                    Log.w(TAG, "[ModLoader] pack handler " + e.getKey(), t);
                }
            }
        }
    }

    // --- install / export / remove ---

    public synchronized Item install(Uri uri) throws Exception {
        // Granted all-files access since boot: move to the public folder first, so the new mod lands with the rest.
        if (needsRelocation()) relocate();
        File staging = new File(WaStorage.root(host), ".import_" + System.currentTimeMillis());
        try {
            ModZip.unzip(host, uri, staging);
            File root = ModZip.contentRoot(staging);
            File mf = new File(root, "manifest.json");
            if (!mf.isFile()) throw new Exception("Pacote sem manifest.json");
            ModManifest m = ModManifest.parse(ModZip.readUtf8(mf), "mod_" + System.currentTimeMillis());
            File targetDir = new File(m.isPack() ? WaStorage.packsDir(host) : WaStorage.modsDir(host), ModZip.sanitizeSlug(m.id));
            // An update replaces the code but keeps the mod's data/; the running instance stops first.
            if (live.containsKey(m.id)) disableInternal(m.id);
            clearState(m.id);
            File data = new File(targetDir, "data");
            File savedData = new File(targetDir.getParentFile(), "." + m.id + "_data");
            ModZip.deleteRecursive(savedData);
            if (data.isDirectory()) ModZip.copyRecursive(data, savedData);
            ModZip.deleteRecursive(targetDir);
            ModZip.copyRecursive(root, targetDir);
            if (savedData.isDirectory()) {
                ModZip.copyRecursive(savedData, new File(targetDir, "data"));
                ModZip.deleteRecursive(savedData);
            }
            Item item = new Item(m, targetDir, false);
            // The user chose this file, so enable it (recording its dex hash). Hand-copied folders stay off.
            setEnabled(item, true);
            return item;
        } finally {
            ModZip.deleteRecursive(staging);
        }
    }

    public synchronized File exportFolder(File dir, String suggestedName, String ext) throws Exception {
        String slug = ModZip.sanitizeSlug(suggestedName);
        File out = new File(exportsDir(), slug + ext);
        return ModZip.zipDir(dir, out);
    }

    public synchronized File exportMod(Item item) throws Exception {
        return exportFolder(item.dir, item.manifest.id, item.manifest.isPack() ? ".wapack" : ".wamod");
    }

    public synchronized void remove(Item item) {
        if (live.containsKey(item.manifest.id)) disableInternal(item.manifest.id);
        clearState(item.manifest.id);
        ModZip.deleteRecursive(item.dir);
        if (item.manifest.isPack()) notifyPackHandlers();
    }

    private File exportsDir() {
        File downloads = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
        if (downloads != null && (downloads.isDirectory() || downloads.mkdirs()) && WaStorage.hasAllFilesAccess()) {
            return downloads;
        }
        File d = new File(host.getExternalFilesDir(null), "exports");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    // --- bundled ---

    private void installBundled(Context ctx) throws Exception {
        String[] names;
        try {
            names = ctx.getAssets().list("mods");
        } catch (Exception e) {
            return;
        }
        if (names == null) return;
        File modsDir = WaStorage.modsDir(ctx);
        for (String name : names) {
            if (!name.endsWith(".wamod")) continue;
            File staging = new File(WaStorage.root(ctx), ".bundled_" + name);
            try {
                try (InputStream in = ctx.getAssets().open("mods/" + name)) {
                    unzipStream(in, staging);
                }
                File rootDir = ModZip.contentRoot(staging);
                File mf = new File(rootDir, "manifest.json");
                if (!mf.isFile()) continue;
                ModManifest m = ModManifest.parse(ModZip.readUtf8(mf), name);
                File target = new File(modsDir, ModZip.sanitizeSlug(m.id));
                File installedMf = new File(target, "manifest.json");
                boolean fresh = !installedMf.isFile();
                boolean newer = !fresh && isNewer(m.version, readVersion(installedMf));
                // Also update when the bundled dex differs from the installed one (same version, new build).
                boolean same = !fresh && !newer && !isNewer(readVersion(installedMf), m.version);
                boolean changed = same && dexDiffers(new File(rootDir, "classes.dex"), new File(target, "classes.dex"));
                if (fresh || newer || changed) {
                    // Preserve the mod's data/ across install, including the folder the migration
                    // pre-seeded before the mod itself first arrived (fresh install over migrated data).
                    File data = new File(target, "data");
                    File savedData = null;
                    if (data.isDirectory()) {
                        savedData = new File(target.getParentFile(), "." + m.id + "_data");
                        ModZip.deleteRecursive(savedData);
                        ModZip.copyRecursive(data, savedData);
                    }
                    ModZip.deleteRecursive(target);
                    ModZip.copyRecursive(rootDir, target);
                    if (savedData != null) {
                        ModZip.copyRecursive(savedData, new File(target, "data"));
                        ModZip.deleteRecursive(savedData);
                    }
                    if (fresh) {
                        writeEnabled(m.id, true, null);
                    } else {
                        // Bundled update of our own dex: refresh the recorded hash so the enable-time
                        // tamper check (knownSha vs dex) does not disable it.
                        JSONObject st = readState().optJSONObject(m.id);
                        if (st != null && st.optBoolean("enabled", false)) {
                            File dex = new File(target, "classes.dex");
                            writeEnabled(m.id, true, dex.isFile() ? sha256(dex) : null);
                        }
                    }
                }
            } finally {
                ModZip.deleteRecursive(staging);
            }
        }
    }

    // --- anonymity ---

    private void checkAnonymity(Item item) {
        try {
            String[] filters = {item.manifest.id, item.dir.getName(), ".wamod", ".wapack"};
            StringBuilder leaks = new StringBuilder();
            for (String f : filters) {
                String maps = NativeBridge.nativeScanMaps(f);
                if (maps != null && !maps.contains("matched=0")) {
                    leaks.append(f).append(' ');
                }
            }
            if (leaks.length() > 0) {
                Log.w(TAG, "[ModLoader] AVISO anonimato: mod=" + item.manifest.id + " vazou em maps: " + leaks);
            } else {
                Log.w(TAG, "[ModLoader] anonimato ok mod=" + item.manifest.id);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[ModLoader] scan maps falhou", t);
        }
    }

    // --- state file ---

    private JSONObject readState() {
        try {
            if (stateFile != null && stateFile.isFile()) return new JSONObject(ModZip.readUtf8(stateFile));
        } catch (Exception ignored) {
        }
        return new JSONObject();
    }

    private void writeEnabled(String modId, boolean enabled, String sha) {
        try {
            JSONObject state = readState();
            JSONObject o = state.optJSONObject(modId);
            if (o == null) o = new JSONObject();
            o.put("enabled", enabled);
            if (sha != null) o.put("sha", sha);
            state.put(modId, o);
            ModZip.writeUtf8(stateFile, state.toString(2));
        } catch (Exception e) {
            Log.w(TAG, "[ModLoader] gravar estado", e);
        }
    }

    private void clearState(String modId) {
        try {
            JSONObject state = readState();
            state.remove(modId);
            ModZip.writeUtf8(stateFile, state.toString(2));
        } catch (Exception ignored) {
        }
    }

    private String knownSha(String modId) {
        JSONObject o = readState().optJSONObject(modId);
        return o != null && o.has("sha") ? o.optString("sha") : null;
    }

    private String dexSha(Item item) {
        try {
            File dex = new File(item.dir, "classes.dex");
            return dex.isFile() ? sha256(dex) : null;
        } catch (Exception e) {
            return null;
        }
    }

    // --- helpers ---

    private static ByteBuffer readToBuffer(File file) throws Exception {
        try (FileInputStream fis = new FileInputStream(file); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            ModZip.copy(fis, bos);
            return ByteBuffer.wrap(bos.toByteArray());
        }
    }

    private static String sha256(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void unzipStream(InputStream in, File targetDir) throws Exception {
        ModZip.ensureDir(targetDir);
        String target = targetDir.getCanonicalPath() + File.separator;
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(in)) {
            java.util.zip.ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) { zis.closeEntry(); continue; }
                File dest = new File(targetDir, e.getName());
                if (!dest.getCanonicalPath().startsWith(target)) throw new SecurityException("Zip-Slip");
                ModZip.ensureDir(dest.getParentFile());
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(dest, false)) {
                    ModZip.copy(zis, fos);
                }
                zis.closeEntry();
            }
        }
    }

    private static String readVersion(File manifestFile) {
        try {
            return new JSONObject(ModZip.readUtf8(manifestFile)).optString("version", "0");
        } catch (Exception e) {
            return "0";
        }
    }

    private static boolean dexDiffers(File bundled, File installed) {
        try {
            if (!installed.isFile()) return true;
            if (!bundled.isFile()) return false;
            return !sha256(bundled).equals(sha256(installed));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isNewer(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int x = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int y = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }
}
