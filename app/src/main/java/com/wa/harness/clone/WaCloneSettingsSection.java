package com.wa.harness.clone;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;

/** Builds a side-by-side copy of the harness and hands it to the system installer. */
public final class WaCloneSettingsSection {
    private static final String TAG = "WaClone";
    private static final String ACTION_INSTALL_STATUS = "com.wa.harness.clone.INSTALL_STATUS";
    private static final String EXTRA_APK = "apk";
    private static boolean receiverRegistered;
    private static final java.util.ArrayDeque<Runnable> queue = new java.util.ArrayDeque<>();

    private WaCloneSettingsSection() {
    }

    /** Builds the next copy and hands it to the system installer; progress goes to status on the UI thread. */
    public static void start(Activity activity, Consumer<String> status) {
        Context host = com.wa.harness.WaRuntime.get().getHostContext();
        Context app = host != null ? host.getApplicationContext() : activity.getApplicationContext();
        if (!app.getPackageManager().canRequestPackageInstalls()) {
            status.accept("Permita que o harness instale apps e toque em \"Criar cópia\" de novo.");
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + app.getOpPackageName())));
            return;
        }
        int n = WaApkCloner.nextCloneNumber(app);
        String label = WaApkCloner.labelFor(n);
        status.accept("Gerando " + label + "...");
        new Thread(() -> {
            File apk = new File(app.getCacheDir(), "clone-" + n + ".apk");
            try {
                WaApkCloner.build(app, n, apk);
                install(app, n, apk);
                activity.runOnUiThread(() -> status.accept(label + " gerado. Confirme a instalação."));
            } catch (Throwable t) {
                Log.e(TAG, "clone failed", t);
                apk.delete();
                activity.runOnUiThread(() -> status.accept("Falha ao gerar " + label + ": " + t.getMessage()));
            }
        }, "wa-clone").start();
    }

    /** Installed copies, by number. shortcut: scans c2..c20, raise it if anyone ever makes more copies. */
    public static java.util.List<Integer> installed(Context context) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (int n = 2; n <= 20; n++) if (info(context, n) != null) out.add(n);
        return out;
    }

    /** A copy is outdated when it was installed before the running harness was last updated. */
    public static boolean outdated(Context context, int n) {
        android.content.pm.PackageInfo copy = info(context, n);
        android.content.pm.PackageInfo self = info(context, context.getOpPackageName());
        return copy != null && self != null && copy.lastUpdateTime < self.lastUpdateTime;
    }

    private static android.content.pm.PackageInfo info(Context context, int n) {
        return info(context, WaApkCloner.packageFor(n));
    }

    private static android.content.pm.PackageInfo info(Context context, String pkg) {
        try {
            return context.getPackageManager().getPackageInfo(pkg, 0);
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    /**
     * Rebuilds every installed copy from the running APK and installs it over the old one, one at a time.
     * Same package and same device key, so Android treats it as an update and the copy keeps its data.
     */
    public static void updateAll(Activity activity, Consumer<String> status) {
        Context host = com.wa.harness.WaRuntime.get().getHostContext();
        Context app = host != null ? host.getApplicationContext() : activity.getApplicationContext();
        if (!app.getPackageManager().canRequestPackageInstalls()) {
            status.accept("Permita que o harness instale apps e toque em \"Atualizar cópias\" de novo.");
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + app.getOpPackageName())));
            return;
        }
        java.util.List<Integer> copies = installed(app);
        if (copies.isEmpty()) {
            status.accept("Nenhuma cópia instalada.");
            return;
        }
        synchronized (queue) {
            if (!queue.isEmpty()) {
                status.accept("Atualização já em andamento.");
                return;
            }
            for (int n : copies) {
                String label = WaApkCloner.labelFor(n);
                queue.add(() -> {
                    activity.runOnUiThread(() -> status.accept("Gerando " + label + "..."));
                    File apk = new File(app.getCacheDir(), "clone-" + n + ".apk");
                    try {
                        WaApkCloner.build(app, n, apk);
                        install(app, n, apk);
                        activity.runOnUiThread(() -> status.accept(label + " gerado. Confirme a atualização."));
                    } catch (Throwable t) {
                        Log.e(TAG, "clone update failed", t);
                        apk.delete();
                        activity.runOnUiThread(() -> status.accept("Falha ao gerar " + label + ": " + t.getMessage()));
                        next();
                    }
                });
            }
        }
        next();
    }

    /** Runs the next queued copy once the installer reports the previous one. */
    private static void next() {
        Runnable job;
        synchronized (queue) {
            job = queue.poll();
        }
        if (job != null) new Thread(job, "wa-clone").start();
    }

    private static void install(Context app, int n, File apk) throws Exception {
        registerReceiver(app);
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(WaApkCloner.packageFor(n));
        params.setSize(apk.length());
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = in.read(buffer)) > 0; ) out.write(buffer, 0, read);
                session.fsync(out);
            }
            Intent status = new Intent(ACTION_INSTALL_STATUS).setPackage(app.getOpPackageName())
                    .putExtra(EXTRA_APK, apk.getPath());
            PendingIntent pi = PendingIntent.getBroadcast(app, id, status,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pi.getIntentSender());
        }
    }

    private static synchronized void registerReceiver(Context app) {
        if (receiverRegistered) return;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = (Intent) intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                }
                String apk = intent.getStringExtra(EXTRA_APK);
                if (apk != null) new File(apk).delete();
                String pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
                String text = code == PackageInstaller.STATUS_SUCCESS
                        ? "Cópia instalada: " + pkg
                        : "Instalação não concluída: " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                Toast.makeText(context, text, Toast.LENGTH_LONG).show();
                next();
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_INSTALL_STATUS);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(receiver, filter);
        receiverRegistered = true;
    }
}
