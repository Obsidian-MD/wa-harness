package com.wa.harness;

import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;


/**
 * Boots WhatsApp in the host process, for the launcher and for headless service starts:
 * 1. Initialize WaRuntime (16 DEXs, AssetManager, Superpack libs.spo, libwhatsapp.so)
 * 2. Exempt hidden APIs (WaHiddenApiHelper) + install system service proxies & WaInstrumentation
 * 3. Instantiate com.whatsapp.AppShell and call attachBaseContext(waContext)
 * 4. Install boot ContentProviders (WaVirtualProviders)
 * 5. Execute AppShell.onCreate() on the main thread
 * 6. Optionally launch com.whatsapp.Main through StubActivity (or MessageService headlessly)
 */
public final class WaBootstrap {
    private static final String TAG = "WaHarness";
    private static final String WA_LIGHT_PREFS = "wa_sandbox_com.whatsapp_preferences_light";
    private static final Object BOOT_LOCK = new Object();

    private static volatile boolean sBootComplete = false;
    private static boolean sBootInProgress = false;
    private static boolean sLaunchMainPending = false;
    private static final List<Listener> sPendingListeners = new ArrayList<>();
    private static final List<Runnable> sPendingReadyCallbacks = new ArrayList<>();

    public interface Listener {
        void onLine(String line);
        void onFinished(boolean success, String fullReport);
    }

    private WaBootstrap() {}

    public static void runAsync(Context hostContext, Listener listener) {
        startOrJoinBoot(hostContext.getApplicationContext(), true, listener, null);
    }

    public static void ensureHeadlessBootAsync(Context hostContext, Runnable onReady) {
        if (WaRuntime.get().getAppShell() != null) {
            if (onReady != null) {
                new Handler(Looper.getMainLooper()).post(onReady);
            }
            return;
        }
        startOrJoinBoot(hostContext.getApplicationContext(), false, null, onReady);
    }

    private static void startOrJoinBoot(
            Context appContext,
            boolean launchMain,
            Listener listener,
            Runnable onReady) {
        synchronized (BOOT_LOCK) {
            if (listener != null) {
                sPendingListeners.add(listener);
            }
            if (onReady != null) {
                sPendingReadyCallbacks.add(onReady);
            }
            if (launchMain) {
                sLaunchMainPending = true;
            }
            if (sBootInProgress) {
                return;
            }
            sBootInProgress = true;
        }

        Thread worker = new Thread(() -> runBackgroundPrep(appContext), "wa-boot");
        worker.start();
    }

    private static void emit(File reportFile, StringBuilder report, String msg) {
        Log.w(TAG, msg);
        report.append(msg).append('\n');
        if (reportFile != null) {
            try (FileOutputStream fos = new FileOutputStream(reportFile, true)) {
                fos.write((msg + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
        List<Listener> listeners;
        synchronized (BOOT_LOCK) {
            listeners = new ArrayList<>(sPendingListeners);
        }
        for (Listener listener : listeners) {
            listener.onLine(msg);
        }
    }

    private static String stackTraceOf(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private static void ensureLongConnectMode(Context hostContext, WaRuntime.LogSink sink) {
        try {
            // WhatsApp enables LongConnect (24/7 direct XMPP without FCM) when both
            // c2dm_reg_id and fbns_token are absent from com.whatsapp_preferences_light.
            SharedPreferences prefs = hostContext.getSharedPreferences(WA_LIGHT_PREFS, Context.MODE_PRIVATE);
            boolean hasC2dm = prefs.contains("c2dm_reg_id");
            boolean hasFbns = prefs.contains("fbns_token");
            if (hasC2dm || hasFbns) {
                SharedPreferences.Editor editor = prefs.edit();
                if (hasC2dm) {
                    editor.remove("c2dm_reg_id");
                }
                if (hasFbns) {
                    editor.remove("fbns_token");
                }
                editor.apply();
                if (sink != null) {
                    sink.log("  LongConnect: limpo c2dm_reg_id/fbns_token para manter XMPP direto");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "[WaBootstrap] ensureLongConnectMode WARN: " + t);
        }
    }

    private static void runBackgroundPrep(Context hostContext) {
        StringBuilder report = new StringBuilder();
        File reportFile = new File(hostContext.getFilesDir(), "boot_report.txt");
        if (reportFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            reportFile.delete();
        }

        sBootComplete = false;
        WaRuntime.LogSink sink = msg -> {
            if (!sBootComplete) {
                emit(reportFile, report, msg);
            }
        };
        emit(reportFile, report, "=== WA Harness — Boot WhatsApp (AppShell + Runtime) ===");

        try {
            emit(reportFile, report, "\n[1/6] Preparando WaRuntime (DEXs + Assets + WaContext)...");
            WaRuntime rt = WaRuntime.get();
            rt.ensurePrepared(hostContext, false, sink);

            emit(reportFile, report, "\n[2/6] Liberando Hidden APIs e instalando proxies...");
            boolean exempted = WaHiddenApiHelper.ensureExempted(
                    rt.getWaClassLoader(), rt.getLibsSpoDir(), rt.getGuestLoadMethod());
            emit(reportFile, report, "  WaHiddenApiHelper.isExempted() = " + exempted);
            if (rt.getAssetLoader().getResources() instanceof WaThemedResources) {
                ((WaThemedResources) rt.getAssetLoader().getResources()).syncImpl();
            }
            WaModManager.initializeOnBackground(
                    hostContext,
                    rt.getSandboxRoot(),
                    rt.getAssetLoader().getBaseResources(),
                    sink);
            com.wa.harness.mods.WaModLoader.get().init(hostContext);
            com.wa.harness.clone.WaStatus.onBoot(hostContext, rt.getSandboxRoot());
            ensureLongConnectMode(hostContext, sink);

            boolean atmsOk = WaActivityManagerProxy.install(hostContext.getPackageName(), sink);
            boolean pmOk = WaPackageManagerProxy.install(hostContext, sink);
            boolean smOk = WaShortcutManagerProxy.install(hostContext, sink) != null;
            boolean nmOk = WaNotificationManagerProxy.install(hostContext, sink);
            boolean amOk = WaAlarmManagerProxy.install(hostContext, sink) != null;
            boolean instOk = WaInstrumentation.install(sink);
            boolean ksOk = WaKeystoreAttestationBlocker.install(sink);
            if (!atmsOk || !pmOk || !smOk || !nmOk || !amOk || !instOk || !ksOk) {
                emit(reportFile, report, "  AVISO: atmsOk=" + atmsOk + " pmOk=" + pmOk
                        + " smOk=" + smOk + " nmOk=" + nmOk + " amOk=" + amOk
                        + " instOk=" + instOk + " ksOk=" + ksOk);
            }
            WaCompanionHttpServer.ensureStarted(sink);

            // Steps 3-6 must execute on the Android main thread because AppShell.onCreate()
            // creates Handlers/UI objects bound to Looper.getMainLooper().
            Handler mainHandler = new Handler(Looper.getMainLooper());
            mainHandler.post(() -> finishOnMainThread(hostContext, rt, reportFile, report, sink));

        } catch (Throwable t) {
            emit(reportFile, report, "\nFALHA NA PREPARACAO DO BOOT:\n" + stackTraceOf(t));
            emit(reportFile, report, "\n=== FIM BOOT (status=FAIL_PREP) ===");
            completeBoot(false, report.toString(), null);
        }
    }

    private static void finishOnMainThread(
            Context hostContext,
            WaRuntime rt,
            File reportFile,
            StringBuilder report,
            WaRuntime.LogSink sink) {
        boolean success = true;
        boolean launchMain;
        synchronized (BOOT_LOCK) {
            launchMain = sLaunchMainPending;
        }
        try {
            Application appShell = rt.getAppShell();
            if (appShell == null) {
                emit(reportFile, report, "\n[3/6] Instanciando com.whatsapp.AppShell...");
                Class<?> appShellCls = Class.forName("com.whatsapp.AppShell", true, rt.getWaClassLoader());
                appShell = (Application) appShellCls.getDeclaredConstructor().newInstance();
                rt.setAppShell(appShell);
                rt.getWaContext().setAttachedApplication(appShell);

                attachApplicationContext(appShell, rt.getWaContext());
                emit(reportFile, report, "  AppShell.attachBaseContext(WaContext) OK");

                WaInstrumentation.bindAppShellToActivityThread(appShell, rt.getWaClassLoader(), sink);

                emit(reportFile, report, "\n[4/6] Instalando ContentProviders virtuais...");
                WaVirtualProviders.installBootProviders(rt.getWaContext(), rt.getWaClassLoader(), sink);

                Resources waRes = rt.getAssetLoader().getResources();
                Context innerBase = rt.getWaContext();
                while (innerBase instanceof ContextWrapper) {
                    Context next = ((ContextWrapper) innerBase).getBaseContext();
                    if (next == null) {
                        break;
                    }
                    innerBase = next;
                }
                WaInstrumentation.setFieldIfPresent(innerBase, "mResources", waRes);

                emit(reportFile, report, "\n[5/6] Executando AppShell.onCreate() na Main Thread...");
                appShell.onCreate();
                emit(reportFile, report, "  AppShell.onCreate() concluiu sem excecao!");

                Resources appRes = appShell.getResources();
                if (WaInstrumentation.isWhatsAppResourcesWrapper(appRes, waRes, rt.getWaClassLoader())) {
                    WaInstrumentation.patchWaResourcesWrapper(appRes, waRes, rt.getWaContext(), sink);
                }

                WaCompanionPairingHook.install(rt.getWaClassLoader(), sink);
            } else {
                WaCompanionPairingHook.install(rt.getWaClassLoader(), sink);
                emit(reportFile, report, "\n[3-5/6] AppShell ja ativo; pulando reinicializacao.");
            }

            // Capture latest sLaunchMainPending in case runAsync arrived during main-thread setup.
            synchronized (BOOT_LOCK) {
                launchMain = launchMain || sLaunchMainPending;
            }
            if (launchMain) {
                emit(reportFile, report, "\n[6/6] Disparando com.whatsapp.Main via StubActivity...");
                Intent intent = new Intent();
                intent.setClassName(WaPackageLocator.TARGET_PACKAGE, "com.whatsapp.Main");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                rt.getWaContext().startActivity(intent);
                emit(reportFile, report, "  startActivity(com.whatsapp.Main) enviado!");
            } else {
                emit(reportFile, report, "\n[6/6] Modo headless: iniciando MessageService...");
                Intent msgSvc = new Intent();
                msgSvc.setClassName(
                        WaPackageLocator.TARGET_PACKAGE,
                        "com.whatsapp.messageservice.messaging.MessageService");
                WaVirtualServices.startService(msgSvc);
                emit(reportFile, report, "  MessageService acionado em segundo plano!");
            }
        } catch (Throwable t) {
            success = false;
            emit(reportFile, report, "\nFALHA NA MAIN THREAD DO BOOT:\n" + stackTraceOf(t));
        }

        emit(reportFile, report, "\n=== FIM BOOT (status=" + (success ? "LAUNCHED" : "CHECK_LOGS") + ") ===");
        sBootComplete = true;
        completeBoot(success, report.toString(), success ? hostContext : null);
    }

    private static void completeBoot(boolean success, String fullReport, Context keepAliveCtx) {
        List<Listener> listeners;
        List<Runnable> callbacks;
        synchronized (BOOT_LOCK) {
            sBootInProgress = false;
            sLaunchMainPending = false;
            listeners = new ArrayList<>(sPendingListeners);
            callbacks = new ArrayList<>(sPendingReadyCallbacks);
            sPendingListeners.clear();
            sPendingReadyCallbacks.clear();
        }
        if (keepAliveCtx != null && WaKeepAliveService.hasLoggedInSession(keepAliveCtx)) {
            WaKeepAliveService.ensureStarted(keepAliveCtx);
        }
        for (Listener listener : listeners) {
            listener.onFinished(success, fullReport);
        }
        if (success) {
            for (Runnable cb : callbacks) {
                try {
                    cb.run();
                } catch (Throwable t) {
                    Log.w(TAG, "[WaBootstrap] callback WARN: " + t);
                }
            }
        }
    }

    private static void attachApplicationContext(Application app, Context waContext) throws Exception {
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            attach.invoke(app, waContext);
        } catch (NoSuchMethodException e) {
            Method attachBase = ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
            attachBase.setAccessible(true);
            attachBase.invoke(app, waContext);
        }
    }
}
