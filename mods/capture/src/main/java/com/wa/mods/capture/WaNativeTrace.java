package com.wa.mods.capture;

import com.wa.mods.api.Natives;

/**
 * "native" channel: loads the harness's built-in wa_mod_trace_native the first time the channel turns
 * on, keeps retrying its hooks until WhatsApp has loaded the target libraries, and gates the events.
 * Hooks stay in place after the channel goes off; emission stops, which costs one flag check.
 */
public final class WaNativeTrace {
    public static final String CHANNEL = "native";
    private static final String MOD = "libwa_mod_trace_native.so";
    private static final long RETRY_MS = 2000;
    private static final int MAX_RETRIES = 300;

    private static volatile boolean sOn;
    private static boolean sLoaded;
    private static int sModRc = Integer.MIN_VALUE;
    private static volatile int sPending = -1;
    private static Thread sRetry;

    private WaNativeTrace() {
    }

    static void register() {
        natives().setListener(WaTrace::emit);
        WaTrace.addChannelStatus(CHANNEL, WaNativeTrace::status);
        WaTrace.addConfigListener(cfg -> onConfig(cfg.channelOn(CHANNEL)));
    }

    private static Natives natives() {
        return WaTrace.ctx().natives();
    }

    private static synchronized void onConfig(boolean on) {
        sOn = on;
        try {
            natives().setEventsEnabled(on);
        } catch (Throwable t) {
            WaTrace.report("[native] canal native indisponível: " + t);
            return;
        }
        if (!on) return;
        if (!sLoaded) {
            sLoaded = true;
            sModRc = natives().loadBuiltin(MOD);
            WaTrace.report("[native] wa_mod_trace_native carregado rc=" + sModRc);
        }
        if (sModRc == 0 && (sRetry == null || !sRetry.isAlive())) {
            sRetry = new Thread(WaNativeTrace::retryLoop, "WaNativeTrace");
            sRetry.setDaemon(true);
            sRetry.start();
        }
    }

    private static void retryLoop() {
        for (int i = 0; i < MAX_RETRIES && sOn; i++) {
            sPending = natives().applyPendingHooks();
            if (sPending == 0) break;
            try {
                Thread.sleep(RETRY_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
        WaTrace.report("[native] hooks nativos pendentes: " + sPending + "\n" + natives().hookSummary());
    }

    private static java.util.List<String[]> status() {
        java.util.List<String[]> rows = new java.util.ArrayList<>();
        if (!sLoaded) {
            rows.add(new String[]{"Mod", "não carregado", "bad"});
            return rows;
        }
        rows.add(new String[]{"Mod", "rc=" + sModRc, sModRc == 0 ? "ok" : "bad"});
        rows.add(new String[]{"Pendentes", String.valueOf(sPending), sPending > 0 ? "bad" : ""});
        String summary = "";
        try {
            summary = natives().hookSummary().trim();
        } catch (Throwable ignored) {
        }
        if (!summary.isEmpty()) {
            for (String line : summary.split("\n")) rows.add(new String[]{line.trim(), "", "ok"});
        }
        return rows;
    }
}
