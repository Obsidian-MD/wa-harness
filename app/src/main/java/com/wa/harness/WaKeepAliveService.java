package com.wa.harness;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;

/**
 * Real Android ForegroundService keeping the WA Harness process and WhatsApp XMPP LongConnect
 * connection alive in background and after the app is swiped from Recents.
 */
public final class WaKeepAliveService extends Service {
    private static final String TAG = "WaHarness";
    public static final String ACTION_RESTART_KEEPALIVE = "com.wa.harness.ACTION_RESTART_KEEPALIVE";
    private static final String CHANNEL_ID = "wa_harness_keepalive";
    private static final int NOTIF_ID = 0x57410001;
    private static final long WATCHDOG_INTERVAL_MS = 120_000L;
    private static final long RESTART_DELAY_MS = 1_500L;

    private static volatile boolean sIsForegroundActive = false;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable watchdogRunnable = new Runnable() {
        @Override
        public void run() {
            kickMessageServiceIfBooted();
            mainHandler.postDelayed(this, WATCHDOG_INTERVAL_MS);
        }
    };

    public static boolean hasLoggedInSession(Context context) {
        if (context == null) {
            return false;
        }
        File sandbox = new File(context.getFilesDir(), "wa_sandbox");
        File msgstore = new File(sandbox, "databases/msgstore.db");
        File meFile = new File(sandbox, "files/me");
        return msgstore.isFile() || meFile.isFile();
    }

    public static void ensureStarted(Context context) {
        if (context == null || sIsForegroundActive) {
            return;
        }
        try {
            Context appCtx = context.getApplicationContext();
            appCtx.startForegroundService(new Intent(appCtx, WaKeepAliveService.class));
        } catch (Throwable t) {
            Log.w(TAG, "[WaKeepAliveService] ensureStarted WARN: " + t);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        promoteToForeground();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        promoteToForeground();
        WaCompanionHttpServer.ensureStarted(null);
        if (WaRuntime.get().getAppShell() == null) {
            WaBootstrap.ensureHeadlessBootAsync(this, this::kickMessageServiceIfBooted);
        } else {
            kickMessageServiceIfBooted();
        }
        mainHandler.removeCallbacks(watchdogRunnable);
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_INTERVAL_MS);
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Log.w(TAG, "[WaKeepAliveService] onTaskRemoved: scheduling keepalive restart");
        if (hasLoggedInSession(this)) {
            scheduleRestartBroadcast(this, RESTART_DELAY_MS);
        }
    }

    @Override
    public void onDestroy() {
        sIsForegroundActive = false;
        mainHandler.removeCallbacks(watchdogRunnable);
        if (hasLoggedInSession(this)) {
            scheduleRestartBroadcast(this, RESTART_DELAY_MS);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void promoteToForeground() {
        ensureNotificationChannel();
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        } else {
            startForeground(NOTIF_ID, notification);
        }
        sIsForegroundActive = true;
    }

    private void ensureNotificationChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        NotificationChannel existing = nm.getNotificationChannel(CHANNEL_ID);
        if (existing != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "WA Harness Segundo Plano",
                NotificationManager.IMPORTANCE_MIN);
        channel.setDescription("Mantém a conexão do WhatsApp ativa para receber mensagens.");
        channel.setShowBadge(false);
        channel.enableVibration(false);
        channel.enableLights(false);
        channel.setSound(null, null);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        Intent launchIntent = new Intent(this, StubActivity.class);
        launchIntent.putExtra(
                WaActivityManagerProxy.EXTRA_TARGET_COMPONENT,
                new ComponentName(WaPackageLocator.TARGET_PACKAGE, "com.whatsapp.Main"));
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this,
                NOTIF_ID,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_wa_notify)
                .setContentTitle("WA Harness ativo")
                .setContentText("Recebendo mensagens em segundo plano")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(contentIntent)
                .build();
    }

    private void kickMessageServiceIfBooted() {
        if (WaRuntime.get().getAppShell() == null) {
            return;
        }
        Intent msgSvc = new Intent();
        msgSvc.setClassName(
                WaPackageLocator.TARGET_PACKAGE,
                "com.whatsapp.messageservice.messaging.MessageService");
        WaVirtualServices.startService(msgSvc);
    }

    private static void scheduleRestartBroadcast(Context context, long delayMs) {
        try {
            AlarmManager am = context.getSystemService(AlarmManager.class);
            if (am == null) {
                return;
            }
            Intent restartIntent = new Intent(context, WaBootReceiver.class);
            restartIntent.setAction(ACTION_RESTART_KEEPALIVE);
            PendingIntent pi = PendingIntent.getBroadcast(
                    context,
                    NOTIF_ID,
                    restartIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pi);
        } catch (Throwable t) {
            Log.w(TAG, "[WaKeepAliveService] scheduleRestartBroadcast WARN: " + t);
        }
    }
}
