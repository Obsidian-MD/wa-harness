package com.wa.harness;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Two-phase companion pairing hook; every WhatsApp class it touches is resolved structurally:
 * - Phase 1 (unregistered / pairing): mutates ClientPayload to WEB / CHROME via Protobuf wire
 *   encoding and strips <key_attestation> and <gpia> from outgoing <pair-device-sign> IQ stanzas.
 * - Phase 2 (registered session): only clears oc_ = false and lets native Android reconnect.
 */
public final class WaCompanionPairingHook {
    private static final String TAG = "WaCompanionPairingHook";
    private static final String SW_JS_URL = "https://web.whatsapp.com/sw.js";
    private static final Pattern CLIENT_REVISION_PATTERN =
            Pattern.compile("\\\\?\"client_revision\\\\?\":\\s*(\\d+)");
    private static final int DEFAULT_FALLBACK_TERTIARY = 1058578399;
    private static final int WEB_FETCH_TIMEOUT_MS = 4000;
    private static final long WATCHER_INTERVAL_MS = 500L;

    private static volatile int liveWebTertiary = -1;
    private static volatile boolean webVersionFetchStarted = false;
    private static volatile boolean clientPayloadHooked = false;
    private static volatile boolean workManagerPatched = false;
    private static volatile boolean watcherRunning = false;
    private static volatile boolean sLoggedIn = false;

    private static volatile Map<Object, Object> sCachedScopeMap = null;
    private static volatile Class<?> sCachedProtocolNodeCls = null;
    private static volatile Field sCachedProtocolTagField = null;
    private static volatile Field sCachedProtocolChildrenField = null;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private WaCompanionPairingHook() {}

    public static void markLoggedIn() {
        sLoggedIn = true;
    }

    public static void install(ClassLoader waCl, WaRuntime.LogSink sink) {
        if (waCl == null) {
            log(sink, "  AVISO WaCompanionPairingHook: waClassLoader == null");
            return;
        }
        prefetchLiveWebVersionAsync(sink);
        WaCompanionDexResolver.resolve(waCl, sink);
        patchWorkManagerDefaultProcess(waCl, sink);
        installClientPayloadHook(waCl, sink);
        ensureXmppWriterHooked(waCl, sink);
    }

    private static synchronized void patchWorkManagerDefaultProcess(ClassLoader waCl, WaRuntime.LogSink sink) {
        if (workManagerPatched) {
            return;
        }
        try {
            WaCompanionDexResolver.Anchors anchors = WaCompanionDexResolver.resolve(waCl, null);
            if (anchors == null) {
                log(sink, "  AVISO WorkManager patch: anchors == null");
                return;
            }

            String realProcessName = resolveCurrentProcessName();
            if (realProcessName == null || realProcessName.isEmpty()) {
                log(sink, "  AVISO WorkManager patch: realProcessName vazio");
                return;
            }

            Class<?> wmCls = Class.forName(anchors.workManagerImplClass, true, waCl);
            Object wm = findWorkManagerInstance(waCl, wmCls, anchors);
            if (wm == null) {
                if (sink != null) {
                    log(sink, "  WorkManager ainda nao instanciado no boot (sera patcheado no resume)");
                }
                return;
            }

            // Configuration has >= 2 Executor fields and a String defaultProcessName field.
            String prevDefaultProc = null;
            boolean configPatched = false;
            for (Field f : wm.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                Object candidate = f.get(wm);
                if (candidate == null || candidate == wm) {
                    continue;
                }
                if (looksLikeWorkManagerConfig(candidate.getClass())) {
                    Field procField = findSingleStringField(candidate.getClass());
                    if (procField != null) {
                        prevDefaultProc = (String) procField.get(candidate);
                        procField.set(candidate, realProcessName);
                        configPatched = true;
                        break;
                    }
                }
            }

            StringBuilder schedNote = new StringBuilder();
            int schedCount = 0;
            for (Field f : wm.getClass().getDeclaredFields()) {
                if (List.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Object schedObj = f.get(wm);
                    if (schedObj instanceof List<?>) {
                        List<?> schedulers = (List<?>) schedObj;
                        schedCount = schedulers.size();
                        for (Object sched : schedulers) {
                            if (sched == null) {
                                continue;
                            }
                            for (Field bf : sched.getClass().getDeclaredFields()) {
                                if (bf.getType() == boolean.class || bf.getType() == Boolean.class) {
                                    bf.setAccessible(true);
                                    if (Boolean.FALSE.equals(bf.get(sched))) {
                                        bf.set(sched, Boolean.TRUE);
                                        schedNote.append(" [").append(sched.getClass().getName())
                                                .append('.').append(bf.getName()).append(":false->true]");
                                    }
                                }
                            }
                        }
                        break;
                    }
                }
            }

            if (!configPatched && schedCount == 0) {
                return;
            }
            workManagerPatched = true;
            String msg = "WorkManager patched (" + wmCls.getName() + "): prevDefaultProc=" + prevDefaultProc
                    + " new=" + realProcessName
                    + " schedulers=" + schedCount + schedNote;
            Log.i(TAG, msg);
            log(sink, "  " + msg);
        } catch (Throwable t) {
            Log.e(TAG, "patchWorkManagerDefaultProcess failed", t);
            log(sink, "  AVISO WorkManager patch falhou: " + t);
        }
    }

    private static String resolveCurrentProcessName() {
        String realProcessName = null;
        if (Build.VERSION.SDK_INT >= 28) {
            realProcessName = Application.getProcessName();
        }
        if (realProcessName == null || realProcessName.isEmpty()) {
            Context hostCtx = WaRuntime.get().getHostContext();
            if (hostCtx != null) {
                realProcessName = hostCtx.getPackageName();
            }
        }
        return realProcessName;
    }

    private static Object findWorkManagerInstance(
            ClassLoader waCl,
            Class<?> wmCls,
            WaCompanionDexResolver.Anchors anchors) throws Exception {
        for (Field f : wmCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && wmCls.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                Object val = f.get(null);
                if (val != null) {
                    return val;
                }
            }
        }
        Map<?, ?> diCache = readDiStaticCache(waCl, anchors.diRegistryClass);
        if (diCache != null) {
            for (Object val : diCache.values()) {
                if (wmCls.isInstance(val)) {
                    return val;
                }
            }
        }
        Context ctx = WaRuntime.get().getAppShell();
        if (ctx == null) {
            ctx = WaRuntime.get().getWaContext();
        }
        if (ctx == null) {
            ctx = WaRuntime.get().getHostContext();
        }
        if (ctx != null && anchors.workManagerGetInstanceMethod != null) {
            try {
                Method mGet = wmCls.getDeclaredMethod(anchors.workManagerGetInstanceMethod, Context.class);
                mGet.setAccessible(true);
                return mGet.invoke(null, ctx);
            } catch (Throwable t) {
                Log.w(TAG, "WorkManagerImpl." + anchors.workManagerGetInstanceMethod + "(ctx) note: " + t);
            }
        }
        return null;
    }

    private static boolean looksLikeWorkManagerConfig(Class<?> cls) {
        int executorCount = 0;
        int stringCount = 0;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (Executor.class.isAssignableFrom(f.getType())) {
                executorCount++;
            } else if (f.getType() == String.class) {
                stringCount++;
            }
        }
        return executorCount >= 2 && stringCount >= 1;
    }

    private static Field findSingleStringField(Class<?> cls) {
        Field fallback = null;
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                f.setAccessible(true);
                if (fallback == null) {
                    fallback = f;
                }
            }
        }
        return fallback;
    }

    private static void prefetchLiveWebVersionAsync(WaRuntime.LogSink sink) {
        if (webVersionFetchStarted || liveWebTertiary > 0) {
            return;
        }
        webVersionFetchStarted = true;
        Thread t = new Thread(() -> fetchLiveWebVersion(sink), "wa-web-ver");
        t.setDaemon(true);
        t.start();
    }

    private static int resolveLiveWebTertiary() {
        int cached = liveWebTertiary;
        if (cached > 0) {
            return cached;
        }
        int fetched = fetchLiveWebVersion(null);
        if (fetched > 0) {
            return fetched;
        }
        Log.w(TAG, "Falling back to default WA Web tertiary: " + DEFAULT_FALLBACK_TERTIARY);
        return DEFAULT_FALLBACK_TERTIARY;
    }

    private static synchronized int fetchLiveWebVersion(WaRuntime.LogSink sink) {
        if (liveWebTertiary > 0) {
            return liveWebTertiary;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(SW_JS_URL).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(WEB_FETCH_TIMEOUT_MS);
            conn.setReadTimeout(WEB_FETCH_TIMEOUT_MS);
            conn.setRequestProperty("sec-fetch-site", "none");
            conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                Log.w(TAG, "fetchLiveWebVersion HTTP status=" + status);
                return -1;
            }
            StringBuilder sb = new StringBuilder(65536);
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int n;
                int total = 0;
                while ((n = br.read(buf)) != -1 && total < 2 * 1024 * 1024) {
                    sb.append(buf, 0, n);
                    total += n;
                    if (total >= 16384 && sb.indexOf("client_revision") != -1) {
                        Matcher m = CLIENT_REVISION_PATTERN.matcher(sb);
                        if (m.find()) {
                            int rev = Integer.parseInt(m.group(1));
                            if (rev > 0) {
                                liveWebTertiary = rev;
                                String msg = "Live WA Web version resolved: 2.3000." + rev;
                                Log.i(TAG, msg);
                                log(sink, "  " + msg);
                                return rev;
                            }
                        }
                    }
                }
            }
            Matcher m = CLIENT_REVISION_PATTERN.matcher(sb);
            if (m.find()) {
                int rev = Integer.parseInt(m.group(1));
                if (rev > 0) {
                    liveWebTertiary = rev;
                    String msg = "Live WA Web version resolved: 2.3000." + rev;
                    Log.i(TAG, msg);
                    log(sink, "  " + msg);
                    return rev;
                }
            }
            Log.w(TAG, "client_revision not found in sw.js (len=" + sb.length() + ")");
        } catch (Throwable t) {
            Log.w(TAG, "fetchLiveWebVersion failed: " + t);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return -1;
    }

    public static void onActivityResumed(Activity activity, ClassLoader waCl) {
        if (waCl == null) {
            return;
        }
        if (activity != null) {
            String actName = activity.getClass().getName();
            if (isUnregisteredOrPairingActivity(actName)) {
                // Ensure Phase 1 + XMPP stripping re-arm if WhatsApp disconnected mid-session.
                sLoggedIn = false;
            }
        }
        if (sLoggedIn) {
            return;
        }
        if (!workManagerPatched) {
            patchWorkManagerDefaultProcess(waCl, null);
        }
        if (!clientPayloadHooked) {
            installClientPayloadHook(waCl, null);
        }
        ensureXmppWriterHooked(waCl, null);
        if (activity != null && activity.getClass().getName().contains("Companion")) {
            startCompanionWatcher(activity, waCl);
        }
    }

    private static boolean isUnregisteredOrPairingActivity(String actName) {
        return actName.contains("EULA")
                || actName.contains("Companion")
                || actName.contains("RegisterPhone")
                || actName.contains("LinkDevices")
                || actName.contains("DeviceLinking");
    }

    private static void startCompanionWatcher(Activity activity, ClassLoader waCl) {
        if (watcherRunning) {
            return;
        }
        watcherRunning = true;
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                Activity a = actRef.get();
                if (a == null || a.isFinishing() || a.isDestroyed() || sLoggedIn) {
                    watcherRunning = false;
                    return;
                }
                if (!clientPayloadHooked) {
                    installClientPayloadHook(waCl, null);
                }
                ensureXmppWriterHooked(waCl, null);
                MAIN_HANDLER.postDelayed(this, WATCHER_INTERVAL_MS);
            }
        };
        MAIN_HANDLER.postDelayed(tick, WATCHER_INTERVAL_MS);
    }

    @SuppressWarnings("unchecked")
    private static synchronized void installClientPayloadHook(ClassLoader waCl, WaRuntime.LogSink sink) {
        if (clientPayloadHooked) {
            return;
        }
        try {
            WaCompanionDexResolver.Anchors anchors = WaCompanionDexResolver.resolve(waCl, null);
            if (anchors == null) {
                log(sink, "  AVISO WaCompanionPairingHook: anchors == null");
                return;
            }

            Class<?> diRegistryCls = Class.forName(anchors.diRegistryClass, true, waCl);
            Method mDiGetObject = findStaticIntToObjectMethod(diRegistryCls);
            if (mDiGetObject == null) {
                log(sink, "  AVISO WaCompanionPairingHook: metodo static(int)->Object ausente em "
                        + anchors.diRegistryClass);
                return;
            }

            Class<?> scopeManagerCls = Class.forName(anchors.scopeManagerClass, true, waCl);
            Object scopeManager = null;
            if (anchors.scopeManagerId >= 0) {
                Object candidate = mDiGetObject.invoke(null, anchors.scopeManagerId);
                if (scopeManagerCls.isInstance(candidate)) {
                    scopeManager = candidate;
                }
            }
            if (scopeManager == null) {
                for (int probeId = 0; probeId <= 40; probeId++) {
                    try {
                        Object candidate = mDiGetObject.invoke(null, probeId);
                        if (scopeManagerCls.isInstance(candidate)) {
                            scopeManager = candidate;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (scopeManager == null) {
                log(sink, "  AVISO WaCompanionPairingHook: scopeManager nao encontrado");
                return;
            }

            Method mGetScope = scopeManager.getClass().getMethod(anchors.scopeGetterMethod);
            Object scopeObj = mGetScope.invoke(scopeManager);
            if (scopeObj == null) {
                log(sink, "  AVISO WaCompanionPairingHook: scopeObj retornou null");
                return;
            }

            Map<Object, Object> scopeMap = extractScopeMap(scopeObj);
            if (scopeMap == null) {
                log(sink, "  AVISO WaCompanionPairingHook: Map do escopo nao encontrado em "
                        + scopeObj.getClass().getName());
                return;
            }
            sCachedScopeMap = scopeMap;

            Class<?> scopeSetHelperCls = Class.forName(anchors.scopeSetHelperClass, true, waCl);
            Class<?> scopeIfaceCls = Class.forName(anchors.scopeIfaceClass, true, waCl);
            Method mScopeSet = scopeSetHelperCls.getDeclaredMethod(
                    anchors.scopeSetHelperMethod, scopeIfaceCls, int.class);
            mScopeSet.setAccessible(true);
            Set<?> contributorSet = (Set<?>) mScopeSet.invoke(null, scopeObj, anchors.contributorSetId);
            if (contributorSet == null) {
                log(sink, "  AVISO WaCompanionPairingHook: Set(" + anchors.contributorSetId + ") retornou null");
                return;
            }

            // Force lazy DI population into scopeMap for every binding ID in contributorSet.
            for (Object ignored : contributorSet) {
                // Intentionally empty: iterator resolves each binding into scopeMap.
            }

            int[] bindingIds = extractBindingIds(contributorSet);
            if (bindingIds == null || bindingIds.length == 0) {
                log(sink, "  AVISO WaCompanionPairingHook: int[] de bindingIds vazio em "
                        + contributorSet.getClass().getName());
                return;
            }

            int lastId = bindingIds[bindingIds.length - 1];
            Object origLast = scopeMap.get(lastId);
            if (origLast == null) {
                log(sink, "  AVISO WaCompanionPairingHook: scopeMap.get(" + lastId + ") == null");
                return;
            }

            if (!Proxy.isProxyClass(origLast.getClass())) {
                Class<?> contributorIfaceCls = Class.forName(anchors.contributorIfaceClass, true, waCl);
                String targetMethodName = anchors.contributorMethodName;
                Object proxy = Proxy.newProxyInstance(
                        waCl,
                        new Class<?>[]{contributorIfaceCls},
                        (p, method, args) -> {
                            Object result = method.invoke(origLast, args);
                            if (targetMethodName.equals(method.getName()) && args != null && args.length >= 2) {
                                ensureXmppWriterHooked(waCl, null);
                                mutateClientPayload(waCl, args[0], args[1]);
                            }
                            return result;
                        });
                scopeMap.put(lastId, proxy);
            }

            clientPayloadHooked = true;
            log(sink, "  WaCompanionPairingHook ClientPayload OK: setId=" + anchors.contributorSetId
                    + " bindingIds=" + Arrays.toString(bindingIds)
                    + " wrapped[" + lastId + "]=" + origLast.getClass().getName());
        } catch (Throwable t) {
            Log.e(TAG, "installClientPayloadHook failed", t);
            log(sink, "  AVISO WaCompanionPairingHook.installClientPayloadHook: " + t);
        }
    }

    private static Method findStaticIntToObjectMethod(Class<?> diRegistryCls) {
        for (Method m : diRegistryCls.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 1 && pt[0] == int.class && m.getReturnType() == Object.class) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> extractScopeMap(Object scopeObj) {
        for (Method m : scopeObj.getClass().getMethods()) {
            if (m.getParameterTypes().length == 0
                    && Map.class.isAssignableFrom(m.getReturnType())
                    && !Modifier.isStatic(m.getModifiers())) {
                try {
                    Object res = m.invoke(scopeObj);
                    if (res instanceof Map<?, ?>) {
                        return (Map<Object, Object>) res;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // Fallback: inspect direct or 1-level nested ConcurrentHashMap field.
        for (Field f : scopeObj.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object val = f.get(scopeObj);
                if (val instanceof Map<?, ?>) {
                    return (Map<Object, Object>) val;
                }
                if (val != null && f.getType().getName().startsWith("X.")) {
                    for (Field nf : val.getClass().getDeclaredFields()) {
                        if (Map.class.isAssignableFrom(nf.getType())) {
                            nf.setAccessible(true);
                            Object mapVal = nf.get(val);
                            if (mapVal instanceof Map<?, ?>) {
                                return (Map<Object, Object>) mapVal;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static int[] extractBindingIds(Set<?> contributorSet) throws IllegalAccessException {
        for (Field f : contributorSet.getClass().getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && f.getType() == int[].class) {
                f.setAccessible(true);
                int[] ids = (int[]) f.get(contributorSet);
                if (ids != null && ids.length > 0) {
                    return ids;
                }
            }
        }
        return null;
    }

    private static void mutateClientPayload(ClassLoader waCl, Object ctxObj, Object builder) {
        try {
            ensureXmppWriterHooked(waCl, null);

            invokeNoArg(builder, "copyOnWrite");
            Object payload = getField(builder, "instance");
            if (payload == null) {
                Log.w(TAG, "builder.instance is null");
                return;
            }

            Object existingAccountJid = findAccountJidFieldValue(ctxObj);
            Object pairingData = getField(payload, "devicePairingData_");

            if (existingAccountJid == null && pairingData != null) {
                applyPhase1WebChrome(waCl, builder, payload, pairingData);
                Log.i(TAG, "Phase 1 (WEB/CHROME) applied to ClientPayload");
            } else {
                sLoggedIn = true;
                applyPhase2ClearOc(waCl, builder, payload);
                String msg = "Phase 2 (ANDROID native) passthrough (oc=false)";
                Log.i(TAG, msg);
                appendHookLog(msg);
            }
        } catch (Throwable t) {
            Log.e(TAG, "mutateClientPayload failed", t);
            appendHookLog("ERROR mutateClientPayload: " + t);
        }
    }

    private static Object findAccountJidFieldValue(Object ctxObj) {
        if (ctxObj == null) {
            return null;
        }
        for (Field f : ctxObj.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            String ftName = f.getType().getName();
            if (ftName.endsWith(".UserJid") || ftName.endsWith("UserJid")) {
                try {
                    f.setAccessible(true);
                    return f.get(ctxObj);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static void applyPhase2ClearOc(ClassLoader waCl, Object builder, Object payload) throws Exception {
        byte[] raw = (byte[]) invokeNoArg(payload, "toByteArray");
        List<WaProtoWire.FieldEntry> entries = WaProtoWire.parse(raw);
        int ocField = getStaticInt(payload.getClass(), "OC_FIELD_NUMBER", 23);
        if (WaProtoWire.hasField(entries, ocField)) {
            WaProtoWire.removeField(entries, ocField);
            Object patched = parseProtoFromBytes(waCl, payload.getClass(), WaProtoWire.encode(entries));
            setField(builder, "instance", patched);
        }
    }

    private static void applyPhase1WebChrome(
            ClassLoader waCl,
            Object builder,
            Object payload,
            Object pairingData) throws Exception {
        int webTertiary = resolveLiveWebTertiary();
        String webVersion = "2.3000." + webTertiary;

        Class<?> payloadCls = payload.getClass();
        Class<?> userAgentCls = payloadCls.getDeclaredField("userAgent_").getType();
        Class<?> appVersionCls = userAgentCls.getDeclaredField("appVersion_").getType();
        Class<?> webInfoCls = payloadCls.getDeclaredField("webInfo_").getType();
        Class<?> pairingDataCls = pairingData.getClass();

        // 1. Encode AppVersion (primary=2, secondary=3000, tertiary=liveWebTertiary).
        List<WaProtoWire.FieldEntry> appVerEntries = new ArrayList<>();
        appVerEntries.add(WaProtoWire.FieldEntry.varint(getStaticInt(appVersionCls, "PRIMARY_FIELD_NUMBER", 1), 2));
        appVerEntries.add(WaProtoWire.FieldEntry.varint(getStaticInt(appVersionCls, "SECONDARY_FIELD_NUMBER", 2), 3000));
        appVerEntries.add(WaProtoWire.FieldEntry.varint(getStaticInt(appVersionCls, "TERTIARY_FIELD_NUMBER", 3), webTertiary));
        appVerEntries.add(WaProtoWire.FieldEntry.varint(getStaticInt(appVersionCls, "QUATERNARY_FIELD_NUMBER", 4), 0));
        byte[] appVerBytes = WaProtoWire.encode(appVerEntries);

        // 2. Rebuild UserAgent preserving phoneId if present and setting platform=WEB(14), RELEASE(0).
        Object origUa = getField(payload, "userAgent_");
        List<WaProtoWire.FieldEntry> uaEntries = origUa != null
                ? WaProtoWire.parse((byte[]) invokeNoArg(origUa, "toByteArray"))
                : new ArrayList<>();

        Locale defLocale = Locale.getDefault();
        String lang = defLocale.getLanguage();
        if (lang == null || lang.isEmpty()) {
            lang = "en";
        }
        String country = defLocale.getCountry();
        if (country == null || country.isEmpty()) {
            country = "US";
        }

        String existingPhoneId = null;
        if (origUa != null) {
            try {
                existingPhoneId = (String) getField(origUa, "phoneId_");
            } catch (Throwable ignored) {
            }
        }
        String phoneId = (existingPhoneId != null && !existingPhoneId.isEmpty())
                ? existingPhoneId
                : UUID.randomUUID().toString();

        WaProtoWire.replaceVarint(uaEntries, getStaticInt(userAgentCls, "PLATFORM_FIELD_NUMBER", 1), 14);
        WaProtoWire.replaceBytes(uaEntries, getStaticInt(userAgentCls, "APP_VERSION_FIELD_NUMBER", 2), appVerBytes);
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "MCC_FIELD_NUMBER", 3), "000");
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "MNC_FIELD_NUMBER", 4), "000");
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "OS_VERSION_FIELD_NUMBER", 5), "Linux");
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "MANUFACTURER_FIELD_NUMBER", 6), "");
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "DEVICE_FIELD_NUMBER", 7), "Desktop");
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "OS_BUILD_NUMBER_FIELD_NUMBER", 8), "0.1");
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "PHONE_ID_FIELD_NUMBER", 9), phoneId);
        WaProtoWire.replaceVarint(uaEntries, getStaticInt(userAgentCls, "RELEASE_CHANNEL_FIELD_NUMBER", 10), 0);
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "LOCALE_LANGUAGE_ISO_639_1_FIELD_NUMBER", 11), lang);
        WaProtoWire.replaceString(uaEntries, getStaticInt(userAgentCls, "LOCALE_COUNTRY_ISO_3166_1_ALPHA_2_FIELD_NUMBER", 12), country);
        byte[] uaBytes = WaProtoWire.encode(uaEntries);

        // 3. Encode WebInfo -> webSubPlatform=WEB_BROWSER(0).
        List<WaProtoWire.FieldEntry> webInfoEntries = new ArrayList<>();
        webInfoEntries.add(WaProtoWire.FieldEntry.varint(
                getStaticInt(webInfoCls, "WEB_SUB_PLATFORM_FIELD_NUMBER", 4), 0));
        byte[] webInfoBytes = WaProtoWire.encode(webInfoEntries);

        // 4. Patch DevicePairingData -> MD5(webVersion) + DeviceProps (os=Linux, CHROME=1, preserve historySyncConfig).
        List<WaProtoWire.FieldEntry> pdEntries = WaProtoWire.parse((byte[]) invokeNoArg(pairingData, "toByteArray"));
        int buildHashField = getStaticInt(pairingDataCls, "BUILD_HASH_FIELD_NUMBER", 7);
        int devicePropsField = getStaticInt(pairingDataCls, "DEVICE_PROPS_FIELD_NUMBER", 8);

        WaProtoWire.replaceBytes(pdEntries, buildHashField, md5Bytes(webVersion));

        byte[] origDeviceProps = WaProtoWire.findBytes(pdEntries, devicePropsField);
        boolean preservedOrigProps = origDeviceProps != null && origDeviceProps.length > 0;
        List<WaProtoWire.FieldEntry> dpEntries = preservedOrigProps
                ? WaProtoWire.parse(origDeviceProps)
                : new ArrayList<>();
        // Companion.DeviceProps: 1=os, 2=version, 3=platformType, 4=requireFullSync, 5=historySyncConfig, 6=deviceName
        WaProtoWire.replaceString(dpEntries, 1, "Linux");
        WaProtoWire.replaceBytes(dpEntries, 2, appVerBytes);
        WaProtoWire.replaceVarint(dpEntries, 3, 1); // CHROME
        if (!WaProtoWire.hasField(dpEntries, 4)) {
            WaProtoWire.replaceVarint(dpEntries, 4, 1);
        }
        WaProtoWire.removeField(dpEntries, 6);
        WaProtoWire.replaceBytes(pdEntries, devicePropsField, WaProtoWire.encode(dpEntries));

        // 5. Rebuild ClientPayload via Protobuf wire + GeneratedMessageLite.parseFrom.
        List<WaProtoWire.FieldEntry> cpEntries = WaProtoWire.parse((byte[]) invokeNoArg(payload, "toByteArray"));
        WaProtoWire.removeField(cpEntries, getStaticInt(payloadCls, "OC_FIELD_NUMBER", 23));
        WaProtoWire.replaceBytes(cpEntries, getStaticInt(payloadCls, "USER_AGENT_FIELD_NUMBER", 5), uaBytes);
        WaProtoWire.replaceBytes(cpEntries, getStaticInt(payloadCls, "WEB_INFO_FIELD_NUMBER", 6), webInfoBytes);
        WaProtoWire.replaceBytes(cpEntries, getStaticInt(payloadCls, "DEVICE_PAIRING_DATA_FIELD_NUMBER", 19),
                WaProtoWire.encode(pdEntries));
        WaProtoWire.replaceVarint(cpEntries, getStaticInt(payloadCls, "CONNECT_REASON_FIELD_NUMBER", 13), 1); // USER_ACTIVATED
        WaProtoWire.replaceVarint(cpEntries, getStaticInt(payloadCls, "PULL_FIELD_NUMBER", 33), 1);

        Object patchedPayload = parseProtoFromBytes(waCl, payloadCls, WaProtoWire.encode(cpEntries));
        setField(builder, "instance", patchedPayload);

        String phase1Msg = "Phase 1 applied: version=" + webVersion + " locale=" + lang + "_" + country
                + " preservedProps=" + preservedOrigProps;
        Log.i(TAG, phase1Msg);
        appendHookLog(phase1Msg);
    }

    private static Object parseProtoFromBytes(ClassLoader waCl, Class<?> msgCls, byte[] encoded) throws Exception {
        Object defaultInst = getStaticField(msgCls, "DEFAULT_INSTANCE");
        try {
            Method mOwn = msgCls.getDeclaredMethod("parseFrom", byte[].class);
            mOwn.setAccessible(true);
            return mOwn.invoke(null, encoded);
        } catch (NoSuchMethodException ignored) {
            Class<?> clsGml = Class.forName("com.google.protobuf.GeneratedMessageLite", true, waCl);
            Method mBase = clsGml.getDeclaredMethod("parseFrom", clsGml, byte[].class);
            mBase.setAccessible(true);
            return mBase.invoke(null, defaultInst, encoded);
        }
    }

    public static void ensureXmppWriterHooked(ClassLoader waCl, WaRuntime.LogSink sink) {
        if (waCl == null || sLoggedIn) {
            return;
        }
        try {
            WaCompanionDexResolver.Anchors anchors = WaCompanionDexResolver.resolve(waCl, null);
            if (anchors == null) {
                return;
            }
            Class<?> writerIface = Class.forName(anchors.xmppWriterIfaceClass, true, waCl);
            int wrappedCount = 0;

            Map<?, ?> diCache = readDiStaticCache(waCl, anchors.diRegistryClass);
            if (diCache != null) {
                wrappedCount += wrapWriterFieldsInCollection(waCl, writerIface, diCache.values(), sink);
            }
            Map<Object, Object> scopeMap = sCachedScopeMap;
            if (scopeMap != null) {
                wrappedCount += wrapWriterFieldsInCollection(waCl, writerIface, scopeMap.values(), sink);
            }
            if (wrappedCount > 0) {
                Log.i(TAG, "ensureXmppWriterHooked wrapped " + wrappedCount + " field(s)");
            }
        } catch (Throwable t) {
            Log.e(TAG, "ensureXmppWriterHooked failed", t);
            appendHookLog("ERROR ensureXmppWriterHooked: " + t);
        }
    }

    private static int wrapWriterFieldsInCollection(
            ClassLoader waCl,
            Class<?> writerIface,
            Collection<?> instances,
            WaRuntime.LogSink sink) {
        int wrapped = 0;
        for (Object holder : instances) {
            if (holder == null) {
                continue;
            }
            for (Field f : holder.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != writerIface) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object currentWriter = f.get(holder);
                    if (currentWriter == null || Proxy.isProxyClass(currentWriter.getClass())) {
                        continue;
                    }
                    Object proxyWriter = Proxy.newProxyInstance(
                            waCl,
                            new Class<?>[]{writerIface},
                            (p, method, args) -> {
                                if (args != null && args.length == 1 && args[0] instanceof Message) {
                                    stripAttestationIfPairDeviceSign((Message) args[0]);
                                }
                                return method.invoke(currentWriter, args);
                            });
                    f.set(holder, proxyWriter);
                    wrapped++;
                    String msg = "XmppWriter wrapped: " + holder.getClass().getName()
                            + "." + f.getName() + " (" + currentWriter.getClass().getName() + ")";
                    Log.i(TAG, msg);
                    appendHookLog(msg);
                    log(sink, "  " + msg);
                } catch (Throwable t) {
                    Log.w(TAG, "wrap field failed on " + holder.getClass().getName() + "." + f.getName(), t);
                }
            }
        }
        return wrapped;
    }

    private static Map<?, ?> readDiStaticCache(ClassLoader waCl, String diRegistryClassName) {
        try {
            Class<?> diCls = Class.forName(diRegistryClassName, true, waCl);
            for (Field f : diCls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Object val = f.get(null);
                    if (val instanceof Map<?, ?>) {
                        return (Map<?, ?>) val;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void stripAttestationIfPairDeviceSign(Message msg) {
        try {
            Object obj = msg.obj;
            if (obj == null) {
                return;
            }
            if (!ensureProtocolNodeFields(obj.getClass())) {
                return;
            }

            String rootTag = (String) sCachedProtocolTagField.get(obj);
            if (!"iq".equals(rootTag)) {
                return;
            }
            Object[] children = (Object[]) sCachedProtocolChildrenField.get(obj);
            if (children == null) {
                return;
            }
            Class<?> nodeCls = sCachedProtocolNodeCls;
            for (Object child : children) {
                if (child == null) {
                    continue;
                }
                String childTag = (String) sCachedProtocolTagField.get(child);
                if ("pair-device-sign".equals(childTag)) {
                    Object[] pdsChildren = (Object[]) sCachedProtocolChildrenField.get(child);
                    if (pdsChildren == null) {
                        continue;
                    }
                    Object deviceIdentityNode = null;
                    for (Object sub : pdsChildren) {
                        if (sub != null && "device-identity".equals(sCachedProtocolTagField.get(sub))) {
                            deviceIdentityNode = sub;
                            break;
                        }
                    }
                    if (deviceIdentityNode != null) {
                        Object[] filtered = (Object[]) Array.newInstance(nodeCls, 1);
                        filtered[0] = deviceIdentityNode;
                        sCachedProtocolChildrenField.set(child, filtered);
                        String stripMsg = "Stripped key_attestation & gpia from <pair-device-sign>";
                        Log.i(TAG, stripMsg);
                        appendHookLog(stripMsg);
                    }
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "stripAttestationIfPairDeviceSign failed", t);
            appendHookLog("ERROR stripAttestationIfPairDeviceSign: " + t);
        }
    }

    private static boolean ensureProtocolNodeFields(Class<?> candidateCls) {
        if (sCachedProtocolNodeCls == candidateCls
                && sCachedProtocolTagField != null
                && sCachedProtocolChildrenField != null) {
            return true;
        }
        Field strField = null;
        Field selfArrayField = null;
        boolean hasByteArray = false;
        for (Field f : candidateCls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Class<?> ft = f.getType();
            if (ft == String.class && strField == null) {
                f.setAccessible(true);
                strField = f;
            } else if (ft.isArray() && ft.getComponentType() == candidateCls && selfArrayField == null) {
                f.setAccessible(true);
                selfArrayField = f;
            } else if (ft == byte[].class) {
                hasByteArray = true;
            }
        }
        if (strField != null && selfArrayField != null && hasByteArray) {
            sCachedProtocolNodeCls = candidateCls;
            sCachedProtocolTagField = strField;
            sCachedProtocolChildrenField = selfArrayField;
            return true;
        }
        return false;
    }

    private static byte[] md5Bytes(String input) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        return md.digest(input.getBytes(StandardCharsets.UTF_8));
    }

    private static Object invokeNoArg(Object target, String methodName) throws Exception {
        Class<?> cur = target.getClass();
        while (cur != null) {
            try {
                Method m = cur.getDeclaredMethod(methodName);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchMethodException(methodName + " on " + target.getClass().getName());
    }

    private static int getStaticInt(Class<?> cls, String name, int fallback) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Object getStaticField(Class<?> cls, String name) throws Exception {
        Field f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field f = findField(target.getClass(), name);
        return f.get(target);
    }

    private static void setField(Object target, String name, Object val) throws Exception {
        Field f = findField(target.getClass(), name);
        f.set(target, val);
    }

    private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        Class<?> cur = cls;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name + " on " + cls.getName());
    }

    private static synchronized void appendHookLog(String msg) {
        try {
            Context hostCtx = WaRuntime.get().getHostContext();
            if (hostCtx == null || msg == null) {
                return;
            }
            File f = new File(hostCtx.getFilesDir(), "pairing_hook.log");
            String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
            String line = ts + " " + msg + "\n";
            try (FileOutputStream fos = new FileOutputStream(f, true)) {
                fos.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void log(WaRuntime.LogSink sink, String msg) {
        appendHookLog(msg != null ? msg.trim() : null);
        if (sink != null) {
            sink.log(msg);
        }
    }
}
