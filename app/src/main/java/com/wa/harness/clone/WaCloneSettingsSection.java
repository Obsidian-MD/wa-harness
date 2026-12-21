package com.wa.harness.clone;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Builds, updates and removes the side-by-side copies, and hands APKs to the system installer one at a time. */
public final class WaCloneSettingsSection {
    private static final String TAG = "WaClone";
    private static final String ACTION_INSTALL_STATUS = "com.wa.harness.clone.INSTALL_STATUS";
    private static final String EXTRA_APK = "apk";
    public static final int KEEP = -1;
    private static boolean receiverRegistered;
    private static final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private static boolean busy;

    private WaCloneSettingsSection() {
    }

    static Context appContext(Activity activity) {
        Context host = com.wa.harness.WaRuntime.get().getHostContext();
        return host != null ? host.getApplicationContext() : activity.getApplicationContext();
    }

    /** False after sending the user to the "install unknown apps" screen. */
    public static boolean canInstall(Activity activity, Consumer<String> status, String retry) {
        Context app = appContext(activity);
        if (app.getPackageManager().canRequestPackageInstalls()) return true;
        status.accept("Permita que o harness instale apps e toque em \"" + retry + "\" de novo.");
        activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + app.getOpPackageName())));
        return false;
    }

    /** Builds a new copy with the given name and icon (customIcon: the PNG when icon is CUSTOM). */
    public static void create(Activity activity, String name, int icon, byte[] customIcon, Consumer<String> status) {
        if (!canInstall(activity, status, "Criar cópia")) return;
        Context app = appContext(activity);
        int n = WaApkCloner.nextCloneNumber(app);
        enqueue(activity, app, new WaCloneInfo(n, name, icon, System.currentTimeMillis(), selfVersion(app)),
                customIcon, status, "Confirme a instalação.");
    }

    /** Rebuilds copy N from the running harness; null name or icon KEEP keeps the current one. */
    public static void rebuild(Activity activity, int n, String name, int icon, byte[] customIcon, Consumer<String> status) {
        if (!canInstall(activity, status, "Atualizar")) return;
        Context app = appContext(activity);
        WaCloneInfo old = WaCloneInfo.of(app, n);
        int newIcon = icon != KEEP ? icon : old.icon;
        byte[] png = icon != KEEP ? customIcon : WaCloneInfo.customIcon(app, n);
        if (newIcon == WaIcons.CUSTOM && png == null) newIcon = WaIcons.DEFAULT;
        WaCloneInfo info = new WaCloneInfo(n, name != null ? name : old.name, newIcon,
                old.created > 0 ? old.created : System.currentTimeMillis(), selfVersion(app));
        enqueue(activity, app, info, png, status, "Confirme a atualização.");
    }

    /** Rebuilds every installed copy, one at a time; each keeps its package, data, name and icon. */
    public static void updateAll(Activity activity, Consumer<String> status) {
        List<Integer> copies = installed(appContext(activity));
        if (copies.isEmpty()) {
            status.accept("Nenhuma cópia instalada.");
            return;
        }
        if (!canInstall(activity, status, "Atualizar cópias")) return;
        Context app = appContext(activity);
        int skipped = 0;
        for (int n : copies) {
            if (WaApkCloner.signedHere(app, n)) rebuild(activity, n, null, KEEP, null, status);
            else skipped++;
        }
        if (skipped > 0 && skipped == copies.size()) {
            status.accept("Nenhuma cópia pode ser atualizada: todas foram assinadas por uma instalação anterior.");
        }
    }

    /** Opens the system uninstall confirmation for copy N; Android asks before removing it. */
    public static void uninstall(Activity activity, int n) {
        activity.startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + WaApkCloner.packageFor(n))));
    }

    /** Installed copies, by number. shortcut: scans c2..c20, raise it if anyone ever makes more copies. */
    public static List<Integer> installed(Context context) {
        List<Integer> out = new ArrayList<>();
        for (int n = 2; n <= 20; n++) if (packageInfo(context, WaApkCloner.packageFor(n)) != null) out.add(n);
        return out;
    }

    /** A copy is outdated when it was built from an older harness than the running one. */
    public static boolean outdated(Context context, int n) {
        PackageInfo copy = packageInfo(context, WaApkCloner.packageFor(n));
        PackageInfo self = packageInfo(context, context.getOpPackageName());
        return copy != null && self != null && copy.getLongVersionCode() < self.getLongVersionCode();
    }

    public static PackageInfo packageInfo(Context context, String pkg) {
        try {
            return context.getPackageManager().getPackageInfo(pkg, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static String selfVersion(Context app) {
        PackageInfo self = packageInfo(app, app.getOpPackageName());
        return self != null ? self.versionName : "";
    }

    private static void enqueue(Activity activity, Context app, WaCloneInfo info, byte[] customIcon, Consumer<String> status, String done) {
        synchronized (queue) {
            queue.add(() -> {
                activity.runOnUiThread(() -> status.accept("Gerando " + info.name + "..."));
                File apk = new File(app.getCacheDir(), "clone-" + info.number + ".apk");
                try {
                    WaApkCloner.build(app, info, customIcon, apk);
                    install(app, WaApkCloner.packageFor(info.number), apk);
                    activity.runOnUiThread(() -> status.accept(info.name + " gerado. " + done));
                } catch (Throwable t) {
                    Log.e(TAG, "clone failed", t);
                    apk.delete();
                    activity.runOnUiThread(() -> status.accept("Falha ao gerar " + info.name + ": " + t.getMessage()));
                    next();
                }
            });
            if (busy) return;
            busy = true;
        }
        next();
    }

    /** Runs the next queued job; called again when the installer reports the previous one. */
    private static void next() {
        Runnable job;
        synchronized (queue) {
            job = queue.poll();
            if (job == null) {
                busy = false;
                return;
            }
        }
        new Thread(job, "wa-clone").start();
    }

    /** Hands an APK to the system installer; the status receiver deletes it and runs the next queued job. */
    public static void install(Context app, String pkg, File apk) throws Exception {
        registerReceiver(app);
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(pkg);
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
                        ? "Instalado: " + pkg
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
