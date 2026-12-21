package com.wa.mods.capture.hooks;

import android.content.Context;
import android.os.Parcelable;

import com.wa.mods.api.Hooks;
import com.wa.mods.api.WhatsApp;
import com.wa.mods.capture.WaTrace;
import com.wa.mods.capture.WaTraceConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dumps bot-avatar video download metadata (and copies the decrypted .mp4) into the mod's public
 * botavatar/ folder, on the "botavatar" trace channel. The folder is kept under botavatar.maxMb.
 *
 * <p>Everything is resolved dynamically against the installed WhatsApp, with no obfuscated class,
 * method or field name hardcoded:
 * <ul>
 *   <li>the model is recognised by {@code toString()} starting with {@code "HatchSecureMedia("},
 *       and all of its String/long fields are dumped reflectively;</li>
 *   <li>the downloader method is the instance method of {@code HatchSecureMediaDownloader} that
 *       takes a {@link Parcelable} plus a {@link String} category (e.g. {@code "bot_avatar"});</li>
 *   <li>the file-store method is found by the stable log anchor
 *       {@code "BotVideoDownloader/storeDecryptedVideo"} via {@link WaDexAnchorIndex}.</li>
 * </ul>
 */
public final class WaBotAvatarDumpHook {
    public static final String CHANNEL = "botavatar";
    private static final String LIFECYCLE = "trace";
    private static final String MODEL_PREFIX = "HatchSecureMedia(";
    private static final String DOWNLOADER_CLASS =
            "com.whatsapp.bot.infra.securemedia.HatchSecureMediaDownloader";
    /** Full const-strings (the anchor index matches whole strings, not prefixes). */
    private static final String[][] ANCHORS = {
            { "STORE", "BotVideoDownloader/storeDecryptedVideo/stored transcoded video" },
            { "CACHE_HIT", "BotVideoDownloader/handleFromCache/cache hit for " },
            { "VIDEO_DOWNLOAD", "BotVideoDownloader/downloadVideo/starting download for " },
    };

    private static final ThreadLocal<Boolean> IN_CAPTURE = new ThreadLocal<>();
    private static final Object LOCK = new Object();
    private static final List<Hooker> INSTALLED = new ArrayList<>();
    private static final List<String> STATUS = new ArrayList<>();
    private static boolean sWanted;
    private static Thread sWorker;

    private WaBotAvatarDumpHook() {
    }

    public static void register() {
        WaTrace.addChannelStatus(CHANNEL, WaBotAvatarDumpHook::status);
        WaTrace.addChannelAction(CHANNEL, new WaTrace.ChannelAction("Apagar vídeos em cache", true, () -> {
            int n = purgeBotVideos();
            return n < 0 ? "WhatsApp não carregado" : n + " vídeo(s) de bot apagado(s)";
        }));
        WaTrace.addConfigListener(WaBotAvatarDumpHook::onConfig);
    }

    private static void onConfig(WaTraceConfig cfg) {
        enforceLimit();
        boolean on = cfg.channelOn(CHANNEL);
        synchronized (LOCK) {
            if (on == sWanted) return;
            sWanted = on;
            if (sWorker != null && sWorker.isAlive()) return;
            sWorker = new Thread(WaBotAvatarDumpHook::sync, "WaBotAvatarDumpHook");
            sWorker.setDaemon(true);
            sWorker.start();
        }
    }

    private static void sync() {
        boolean applied = !currentlyWanted();
        while (applied != currentlyWanted()) {
            applied = currentlyWanted();
            if (applied) install();
            else uninstall();
        }
    }

    private static boolean currentlyWanted() {
        synchronized (LOCK) {
            return sWanted;
        }
    }

    private static void install() {
        uninstall();
        List<String> status = new ArrayList<>();
        Hooks hooks = WaTrace.ctx().hooks();
        if (!hooks.ready()) {
            setStatus(List.of("motor indisponível: " + hooks.error()));
            return;
        }
        WhatsApp wa = WaTrace.ctx().wa();
        ClassLoader loader = wa.classLoader();

        hookDownloader(loader, status);
        hookAnchors(wa, loader, status);
        scanCache(wa, status);
        enforceLimit();

        setStatus(status);
        for (String line : status) {
            WaTrace.emit(CHANNEL, "install", "WaBotAvatarDumpHook", line);
        }
        WaTrace.report("[botavatar] WaBotAvatarDumpHook: " + INSTALLED.size() + " hook(s) ativo(s)");
    }

    /** Instance methods of the downloader taking a Parcelable plus a String category. */
    private static void hookDownloader(ClassLoader loader, List<String> status) {
        try {
            Class<?> cls = Class.forName(DOWNLOADER_CLASS, false, loader);
            int before = INSTALLED.size();
            for (Method m : cls.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (Modifier.isStatic(mod) || Modifier.isAbstract(mod)) continue;
                boolean hasParcelable = false, hasString = false;
                for (Class<?> p : m.getParameterTypes()) {
                    if (Parcelable.class.isAssignableFrom(p)) hasParcelable = true;
                    else if (p == String.class) hasString = true;
                }
                if (hasParcelable && hasString) hookOne(m, Kind.DOWNLOAD, status);
            }
            if (INSTALLED.size() == before) {
                status.add("downloader: nenhum método (Parcelable, String) encontrado");
            }
        } catch (Throwable t) {
            status.add("downloader não resolvido: " + t);
        }
    }

    /** BotVideoDownloader methods, found by the stable log strings their bodies load. */
    private static void hookAnchors(WhatsApp wa, ClassLoader loader, List<String> status) {
        try {
            List<String> wanted = new ArrayList<>();
            for (String[] a : ANCHORS) wanted.add(a[1]);
            Map<String, List<WaDexAnchorIndex.MethodRef>> found =
                    WaDexAnchorIndex.find(wa.apkPath(), wanted);
            for (String[] a : ANCHORS) {
                Kind kind = Kind.valueOf(a[0]);
                List<WaDexAnchorIndex.MethodRef> refs = found.get(a[1]);
                if (refs == null || refs.isEmpty()) {
                    status.add(kind + ": âncora \"" + a[1] + "\" não encontrada");
                    continue;
                }
                int before = INSTALLED.size();
                for (WaDexAnchorIndex.MethodRef ref : refs) {
                    if ("<init>".equals(ref.name) || "<clinit>".equals(ref.name)) continue;
                    Class<?> cls = Class.forName(ref.className(), false, loader);
                    for (Method m : cls.getDeclaredMethods()) {
                        if (!m.getName().equals(ref.name) || Modifier.isAbstract(m.getModifiers())) continue;
                        if (!ref.params.equals(WaHookResolver.descriptors(m.getParameterTypes()))) continue;
                        hookOne(m, kind, status);
                    }
                }
                if (INSTALLED.size() == before) {
                    status.add(kind + ": âncora achada em " + refs + ", mas nenhum método casou");
                }
            }
        } catch (Throwable t) {
            status.add("âncoras não resolvidas: " + t);
        }
    }

    private static void hookOne(Method target, Kind kind, List<String> status) {
        Hooker hooker = new Hooker(target, kind);
        String sig = target.getDeclaringClass().getName() + "#" + target.getName();
        try {
            Method backup = WaTrace.ctx().hooks().hook(target, hooker::callback);
            if (backup == null) throw new IllegalStateException("LSPlant recusou o hook");
            hooker.backup = backup;
            synchronized (LOCK) {
                INSTALLED.add(hooker);
            }
            status.add(kind + ": instalado em " + sig);
        } catch (Throwable t) {
            status.add(kind + ": falhou em " + sig + " (" + t + ")");
        }
    }

    private static void uninstall() {
        List<Hooker> current;
        synchronized (LOCK) {
            current = new ArrayList<>(INSTALLED);
            INSTALLED.clear();
        }
        for (Hooker h : current) {
            try {
                WaTrace.ctx().hooks().unhook(h.target);
            } catch (Throwable ignored) {
            }
        }
        if (!current.isEmpty()) {
            setStatus(List.of(current.size() + " hook(s) removido(s)"));
        }
    }

    private enum Kind {
        DOWNLOAD, STORE, CACHE_HIT, VIDEO_DOWNLOAD
    }

    static final class Hooker {
        final Method target;
        final Kind kind;
        final boolean isStatic;
        volatile Method backup;
        volatile long calls;
        volatile long dumps;
        volatile String lastError;

        Hooker(Method target, Kind kind) {
            this.target = target;
            this.kind = kind;
            this.isStatic = Modifier.isStatic(target.getModifiers());
        }

        Object callback(Object[] args) throws Throwable {
            Object self = isStatic ? null : args[0];
            Object[] params = isStatic ? args : java.util.Arrays.copyOfRange(args, 1, args.length);
            calls++;
            Object result;
            try {
                result = backup.invoke(self, params);
            } catch (InvocationTargetException e) {
                throw e.getCause() == null ? e : e.getCause();
            }
            if (IN_CAPTURE.get() == null && WaTrace.isEnabled(CHANNEL)) {
                IN_CAPTURE.set(Boolean.TRUE);
                try {
                    onCall(kind, target, self, params, result);
                    dumps++;
                } catch (Throwable t) {
                    lastError = String.valueOf(t);
                    WaTrace.emit(CHANNEL, "dump.error", "WaBotAvatarDumpHook", lastError);
                } finally {
                    IN_CAPTURE.remove();
                }
            }
            return result;
        }
    }

    private static void onCall(Kind kind, Method target, Object self, Object[] params, Object result)
            throws Exception {
        JSONObject root = new JSONObject();
        root.put("capturedAt", now());
        root.put("kind", kind.name().toLowerCase(Locale.US));
        root.put("method", target.getDeclaringClass().getName() + "#" + target.getName());

        Object model = null;
        String variant = null;
        File file = fileFromReturn(result);
        JSONArray strings = new JSONArray();
        // Coroutine bodies keep the File, model and variant in their own fields, not in the args.
        List<Object> candidates = new ArrayList<>(java.util.Arrays.asList(params));
        candidates.addAll(fieldValues(self));
        // The download request object carries the model and the variant in its own fields.
        for (Object p : params) {
            if (p != null && !(p instanceof String) && !(p instanceof File) && !(p instanceof Number)
                    && !(p instanceof Boolean) && p.getClass().getName().startsWith("X.")) {
                candidates.addAll(fieldValues(p));
            }
        }
        for (Object p : candidates) {
            if (p == null) continue;
            if (model == null && p instanceof Parcelable && String.valueOf(p).startsWith(MODEL_PREFIX)) {
                model = p;
            } else if (p instanceof String) {
                strings.put(p);
            } else if (variant == null && isAvatarVariant(p)) {
                variant = variantValue(p);
            } else if (file == null && p instanceof File) {
                file = (File) p;
            }
        }
        // The cache store call has no variant enum; the cache keeps one folder per variant.
        if (variant == null && file != null && file.getParentFile() != null) variant = file.getParentFile().getName();
        if (strings.length() > 0) root.put("stringArgs", strings);
        if (variant != null) root.put("avatarVariant", variant);
        if (model != null) root.put("model", new WaValueSerializer(6).toJson(model));
        root.put("returnType", result == null ? JSONObject.NULL : result.getClass().getName());
        if (self != null) root.put("thisClass", self.getClass().getName());

        if (file != null) {
            root.put("sourceFile", file.getAbsolutePath());
            File copy = copyFile(file, variant);
            root.put("copiedTo", copy != null ? copy.getAbsolutePath() : JSONObject.NULL);
        }

        String tag = "botavatar_" + kind.name().toLowerCase(Locale.US) + (variant != null ? "_" + variant : "");
        File out = saveJson(tag, root.toString(2));
        enforceLimit();
        WaTrace.emit(CHANNEL, kind.name().toLowerCase(Locale.US), "WaBotAvatarDumpHook",
                out != null ? out.getName() : "(sem arquivo)");
    }

    /** Deletes WhatsApp's cached bot videos so the next request downloads (and gets dumped) again. */
    public static int purgeBotVideos() {
        Context wa = WaTrace.ctx().wa().context();
        return wa == null ? -1 : deleteTree(new File(wa.getFilesDir(), "Bot Videos"));
    }

    private static int deleteTree(File f) {
        int n = 0;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) n += deleteTree(k);
        }
        if (f.isFile() && f.delete()) n++;
        else if (f.isDirectory()) //noinspection ResultOfMethodCallIgnored
            f.delete();
        return n;
    }

    private static List<Object> fieldValues(Object obj) {
        List<Object> out = new ArrayList<>();
        for (Class<?> c = obj == null ? null : obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v != null) out.add(v);
                } catch (Throwable ignored) {
                }
            }
        }
        return out;
    }

    private static File fileFromReturn(Object result) {
        return result instanceof File ? (File) result : null;
    }

    private static boolean isAvatarVariant(Object o) {
        if (!(o instanceof Enum)) return false;
        return o.getClass().getName().endsWith("AvatarVideoVariant");
    }

    /** Reads the enum's stable serverValue (idle/working/making_something) without naming the field. */
    private static String variantValue(Object o) {
        try {
            for (java.lang.reflect.Field f : o.getClass().getDeclaredFields()) {
                if (f.getType() == String.class && !Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v != null) return String.valueOf(v);
                }
            }
        } catch (Throwable ignored) {
        }
        return String.valueOf(o);
    }

    private static File copyFile(File src, String variant) {
        try {
            if (src == null || !src.isFile()) return null;
            File dir = outDir();
            if (dir == null) return null;
            String ext = src.getName().contains(".") ? src.getName().substring(src.getName().lastIndexOf('.')) : ".bin";
            String name = now() + "_botavatar" + (variant != null ? "_" + variant : "") + ext;
            File dst = new File(dir, name);
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst, false)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return dst;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Finds avatar/bot/hatch folders in WhatsApp's internal storage and copies every file inside
     * them to an adb/user-accessible folder. This is the path that recovers already-decrypted
     * avatar videos, whose hash filenames the hooks never see once they are cached.
     */
    private static void scanCache(WhatsApp app, List<String> status) {
        try {
            Context wa = app.context();
            if (wa == null) return;
            File dstDir = mediaOutDir();
            JSONArray dirs = new JSONArray();
            JSONArray copied = new JSONArray();
            int[] budget = { 120 };
            for (File root : new File[] { wa.getFilesDir(), wa.getCacheDir() }) {
                collectRelatedDirs(root, 0, dirs, copied, dstDir, budget);
            }
            JSONObject json = new JSONObject();
            json.put("capturedAt", now());
            json.put("kind", "cache_scan");
            json.put("relatedDirs", dirs);
            json.put("copiedFiles", copied);
            json.put("copiedTo", dstDir != null ? dstDir.getAbsolutePath() : JSONObject.NULL);
            saveJson("botavatar_cache", json.toString(2));
            status.add("cache: " + dirs.length() + " pasta(s), " + copied.length() + " vídeo(s) MP4 copiado(s)");
        } catch (Throwable t) {
            status.add("cache scan falhou: " + t);
        }
    }

    /** Recurses looking for avatar/bot/hatch folders; once inside one, copies out its whole subtree. */
    private static void collectRelatedDirs(File dir, int depth, JSONArray dirs, JSONArray copied,
                                           File dstDir, int[] budget) {
        if (dir == null || !dir.isDirectory() || depth > 8) return;
        String lower = dir.getName().toLowerCase(Locale.US);
        if (lower.contains("avatar") || lower.contains("bot") || lower.contains("hatch")) {
            try {
                dirs.put(dir.getAbsolutePath());
            } catch (Throwable ignored) {
            }
            copyTree(dir, dir, depth, copied, dstDir, budget);
            return;
        }
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) collectRelatedDirs(f, depth + 1, dirs, copied, dstDir, budget);
        }
    }

    private static void copyTree(File base, File dir, int depth, JSONArray copied, File dstDir, int[] budget) {
        if (dir == null || !dir.isDirectory() || depth > 12 || budget[0] <= 0) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (budget[0] <= 0) return;
            if (f.isDirectory()) {
                copyTree(base, f, depth + 1, copied, dstDir, budget);
            } else if (f.isFile() && isMp4(f)) {
                budget[0]--;
                String rel = f.getAbsolutePath();
                int cut = base.getParentFile() != null ? base.getParentFile().getAbsolutePath().length() + 1 : 0;
                if (cut > 0 && cut < rel.length()) rel = rel.substring(cut);
                File out = copyFlat(dstDir, rel, f);
                try {
                    copied.put(new JSONObject().put("path", f.getAbsolutePath()).put("length", f.length())
                            .put("copiedTo", out != null ? out.getAbsolutePath() : JSONObject.NULL));
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** ISO BMFF check ("ftyp" at offset 4); cached videos have hash names with no extension. */
    private static boolean isMp4(File f) {
        byte[] head = new byte[8];
        try (FileInputStream in = new FileInputStream(f)) {
            if (in.read(head) < 8) return false;
        } catch (Throwable t) {
            return false;
        }
        return head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p';
    }

    private static File copyFlat(File dstDir, String relName, File src) {
        try {
            if (dstDir == null || !(dstDir.isDirectory() || dstDir.mkdirs())) return null;
            String flat = relName.replace('/', '_').replace(' ', '_');
            File dst = new File(dstDir, flat);
            if (dst.isFile() && dst.length() == src.length()) return dst;
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst, false)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return dst;
        } catch (Throwable t) {
            return null;
        }
    }

    /** publicDir/botavatar: JSON dumps and copied videos; cache-scan copies go to its bot_media/. */
    public static File outDir() {
        File dir = new File(WaTrace.ctx().publicDir(), "botavatar");
        return (dir.isDirectory() || dir.mkdirs()) ? dir : null;
    }

    private static File mediaOutDir() {
        File base = outDir();
        if (base == null) return null;
        File dir = new File(base, "bot_media");
        return (dir.isDirectory() || dir.mkdirs()) ? dir : base;
    }

    private static File saveJson(String tag, String json) {
        File dir = outDir();
        if (dir == null) return null;
        File f = new File(dir, now() + "_" + tag + ".json");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    public static long usedBytes() {
        long n = 0;
        for (File f : files(outDir())) n += f.length();
        return n;
    }

    /** Deletes the oldest files under botavatar/ until it fits botavatar.maxMb. */
    static synchronized void enforceLimit() {
        long max = WaTrace.config().botAvatarMaxMb * 1024L * 1024L;
        List<File> all = files(outDir());
        long total = 0;
        for (File f : all) total += f.length();
        if (total <= max) return;
        all.sort((a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : all) {
            if (total <= max) break;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    private static List<File> files(File dir) {
        List<File> out = new ArrayList<>();
        File[] kids = dir == null ? null : dir.listFiles();
        if (kids == null) return out;
        for (File k : kids) {
            if (k.isDirectory()) out.addAll(files(k));
            else out.add(k);
        }
        return out;
    }

    private static String now() {
        return new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", Locale.US).format(new Date());
    }

    private static void setStatus(List<String> lines) {
        synchronized (STATUS) {
            STATUS.clear();
            STATUS.addAll(lines);
        }
    }

    private static List<String[]> status() {
        List<String[]> rows;
        synchronized (STATUS) {
            rows = WaTrace.lineRows(STATUS);
        }
        synchronized (LOCK) {
            for (Hooker h : INSTALLED) {
                String name = h.target.getDeclaringClass().getSimpleName() + "#" + h.target.getName();
                rows.add(new String[]{name, h.calls + " / " + h.dumps, h.lastError != null ? "bad" : "ok"});
            }
        }
        return rows;
    }
}
