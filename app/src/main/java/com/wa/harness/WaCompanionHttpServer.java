package com.wa.harness;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Embedded HTTP server on port 8765 (or the next free one, e.g. a second Android user's copy) that captures and freezes the Companion QR Code
 * image (/qr.png) so the user can leave WA Harness, open official WhatsApp, and scan it from PC.
 */
public final class WaCompanionHttpServer {
    public static final int PORT = 8765;
    /** Ports tried after PORT when it is taken, e.g. by the harness of another Android user. */
    private static final int PORT_TRIES = 10;
    private static volatile int sPort = PORT;
    public static final String QR_BANNER_TAG = "__wa_qr_http_banner";
    private static final String TAG = "WaHarness";
    private static volatile boolean sStarted = false;
    private static volatile boolean sWatchingQr = false;
    private static volatile ServerSocket sServerSocket = null;
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    private static final Object sQrLock = new Object();
    private static byte[] sCachedQrPng = null;
    private static int sCachedQrHash = 0;
    private static String sCachedQrTime = "";
    private static String sCachedQrInfo = "";

    private WaCompanionHttpServer() {}

    public static boolean isRunning() {
        ServerSocket sock = sServerSocket;
        return sStarted && sock != null && !sock.isClosed();
    }

    /** Port actually bound (PORT unless it was taken). */
    public static int port() {
        return sPort;
    }

    public static List<String> getActiveUrls() {
        return collectDisplayUrls();
    }

    public static synchronized void ensureStarted(WaRuntime.LogSink sink) {
        if (sStarted) {
            return;
        }
        sStarted = true;
        Thread serverThread = new Thread(() -> runLoop(sink), "wa-qr-http");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    public static synchronized void stop() {
        if (!sStarted) {
            return;
        }
        sStarted = false;
        ServerSocket sock = sServerSocket;
        sServerSocket = null;
        if (sock != null) {
            try {
                sock.close();
            } catch (IOException ignored) {
            }
        }
        Log.i(TAG, "[QR HTTP] stopped");
    }

    public static void triggerQrWatch(Activity activity) {
        if (activity == null) {
            return;
        }
        ensureStarted(null);
        attachQrBanner(activity);
        // Try immediate capture once layout settles, plus periodic watch while activity stays active.
        sMainHandler.postDelayed(() -> captureQrFromActivity(activity, false), 600);
        if (sWatchingQr) {
            return;
        }
        sWatchingQr = true;
        Thread watcher = new Thread(() -> {
            try {
                int attempts = 0;
                while (true) {
                    Activity cur = WaRuntime.get().getCurrentActivity();
                    if (cur == null || cur.isFinishing() || cur.isDestroyed()) {
                        break;
                    }
                    String cls = cur.getClass().getName();
                    if (!isQrPairingActivityName(cls)) {
                        break;
                    }
                    attempts++;
                    boolean allowDecorFallback = attempts >= 3;
                    captureQrFromActivity(cur, allowDecorFallback);
                    Thread.sleep(1000);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                sWatchingQr = false;
            }
        }, "wa-qr-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    public static boolean isQrPairingActivityName(String clsName) {
        if (clsName == null) {
            return false;
        }
        return (clsName.contains("Companion") && !clsName.contains("CompanionBootstrap"))
                || clsName.contains("DeviceLinking")
                || clsName.contains("LinkDevices")
                || clsName.contains("Qr");
    }

    private static void attachQrBanner(Activity activity) {
        sMainHandler.post(() -> {
            try {
                if (activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                Window w = activity.getWindow();
                if (w == null) {
                    return;
                }
                View decor = w.getDecorView();
                if (!(decor instanceof ViewGroup)) {
                    return;
                }
                ViewGroup root = (ViewGroup) decor;
                if (root.findViewWithTag(QR_BANNER_TAG) != null) {
                    return;
                }
                List<String> urls = collectDisplayUrls();
                String primaryUrl = urls.get(0);
                for (String u : urls) {
                    if (!u.contains("127.0.0.1")) {
                        primaryUrl = u;
                        break;
                    }
                }
                final String copyUrl = primaryUrl.replace(" (via adb forward)", "");
                float d = activity.getResources().getDisplayMetrics().density;

                TextView pill = new TextView(activity);
                pill.setTag(QR_BANNER_TAG);
                pill.setText("QR HTTP fixo: " + copyUrl + " (toque p/ copiar)");
                pill.setTextColor(Color.parseColor("#E9EDEF"));
                pill.setTextSize(11f);
                pill.setTypeface(Typeface.MONOSPACE);
                pill.setGravity(Gravity.CENTER);
                pill.setElevation(24f);
                int padH = Math.round(12 * d);
                int padV = Math.round(7 * d);
                pill.setPadding(padH, padV, padH, padV);

                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.parseColor("#E6111B21"));
                bg.setCornerRadius(Math.round(16 * d));
                bg.setStroke(Math.round(1.2f * d), Color.parseColor("#25D366"));
                pill.setBackground(bg);

                pill.setOnClickListener(v -> {
                    ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("wa_qr_url", copyUrl));
                        Toast.makeText(activity, "URL copiada: " + copyUrl, Toast.LENGTH_SHORT).show();
                    }
                });
                pill.setOnLongClickListener(v -> {
                    com.wa.harness.settings.WaSettingsHost.open(activity, com.wa.harness.settings.WaSettingsScreens.HOME);
                    return true;
                });

                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
                lp.bottomMargin = Math.round(22 * d);
                pill.setLayoutParams(lp);
                root.addView(pill);
            } catch (Throwable ignored) {
            }
        });
    }

    private static void runLoop(WaRuntime.LogSink sink) {
        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            bindFirstFree(server);
            sServerSocket = server;
            List<String> urls = collectDisplayUrls();
            String msg = "  [QR HTTP] ativo em: " + String.join(" | ", urls);
            Log.w(TAG, msg);
            if (sink != null) {
                sink.log(msg);
            }

            while (sStarted && !Thread.currentThread().isInterrupted()) {
                Socket client = server.accept();
                Thread clientWorker = new Thread(() -> handleClient(client), "wa-qr-client");
                clientWorker.setDaemon(true);
                clientWorker.start();
            }
        } catch (IOException e) {
            if (sStarted) {
                String err = "  [QR HTTP] erro nas portas " + PORT + "-" + (PORT + PORT_TRIES - 1) + ": " + e;
                Log.w(TAG, err);
                if (sink != null) {
                    sink.log(err);
                }
            }
        } finally {
            sStarted = false;
            sServerSocket = null;
        }
    }

    private static void bindFirstFree(ServerSocket server) throws IOException {
        IOException last = null;
        for (int port = PORT; port < PORT + PORT_TRIES; port++) {
            try {
                server.bind(new InetSocketAddress(port));
                sPort = port;
                return;
            } catch (java.net.BindException e) {
                last = e;
            }
        }
        throw last;
    }

    private static void handleClient(Socket client) {
        try (Socket sock = client;
             BufferedReader in = new BufferedReader(
                     new InputStreamReader(sock.getInputStream(), StandardCharsets.US_ASCII));
             OutputStream out = sock.getOutputStream()) {
            sock.setSoTimeout(3000);
            String requestLine = in.readLine();
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String header;
            while ((header = in.readLine()) != null && !header.isEmpty()) {
                // drain headers
            }

            String path = "/";
            String[] parts = requestLine.split(" ");
            if (parts.length >= 2) {
                path = parts[1];
            }

            if (path.startsWith("/qr.png")) {
                Activity cur = WaRuntime.get().getCurrentActivity();
                if (cur != null && isQrPairingActivityName(cur.getClass().getName())) {
                    captureQrFromActivity(cur, true);
                }
                byte[] qrPng;
                synchronized (sQrLock) {
                    qrPng = sCachedQrPng;
                }
                if (qrPng == null) {
                    sendText(out, 503, "Service Unavailable", "text/plain; charset=utf-8",
                            "Nenhum QR capturado ainda. Abra a tela de QR Code (Conectar dispositivo adicional) no Harness.");
                } else {
                    sendBytes(out, 200, "OK", "image/png", qrPng);
                }
            } else if (path.startsWith("/status")) {
                sendText(out, 200, "OK", "application/json; charset=utf-8", buildStatusJson());
            } else if (path.startsWith("/screen.png")) {
                byte[] png = captureCurrentDecorPng();
                if (png == null) {
                    sendText(out, 503, "Service Unavailable", "text/plain; charset=utf-8",
                            "Nenhuma Activity em foco no momento.");
                } else {
                    sendBytes(out, 200, "OK", "image/png", png);
                }
            } else {
                sendText(out, 200, "OK", "text/html; charset=utf-8", buildIndexHtml());
            }
        } catch (Throwable ignored) {
        }
    }

    private static void captureQrFromActivity(Activity activity, boolean allowDecorFallback) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        CountDownLatch latch = new CountDownLatch(1);
        sMainHandler.post(() -> {
            try {
                if (activity.getWindow() == null) {
                    return;
                }
                View decor = activity.getWindow().getDecorView();
                if (decor.getWidth() <= 0 || decor.getHeight() <= 0) {
                    return;
                }

                QrCandidate candidate = findBestQrView(decor);
                View target = candidate.view;
                String sourceLabel = candidate.label;
                if (target == null && allowDecorFallback) {
                    target = decor;
                    sourceLabel = "decorView_fallback";
                }
                if (target == null) {
                    return;
                }

                int w = target.getWidth();
                int h = target.getHeight();
                if (w <= 0 || h <= 0) {
                    return;
                }

                int margin = 32;
                Bitmap bmp = Bitmap.createBitmap(w + margin * 2, h + margin * 2, Bitmap.Config.ARGB_8888);
                try {
                    Canvas canvas = new Canvas(bmp);
                    canvas.drawColor(Color.WHITE);
                    canvas.translate(margin, margin);
                    target.draw(canvas);

                    if (!hasQrContrast(bmp, margin, w, h)) {
                        return;
                    }
                    int hash = sampleHash(bmp);
                    synchronized (sQrLock) {
                        if (hash == sCachedQrHash && sCachedQrPng != null) {
                            return;
                        }
                    }

                    ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, baos);
                    byte[] pngBytes = baos.toByteArray();
                    String timeStr = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());

                    synchronized (sQrLock) {
                        sCachedQrPng = pngBytes;
                        sCachedQrHash = hash;
                        sCachedQrTime = timeStr;
                        sCachedQrInfo = sourceLabel + " (" + w + "x" + h + ")";
                    }
                    Log.w(TAG, "[QR HTTP] QR congelado: " + sourceLabel + " " + w + "x" + h
                            + " bytes=" + pngBytes.length + " hash=" + hash);
                } finally {
                    bmp.recycle();
                }
            } catch (Throwable t) {
                Log.w(TAG, "[QR HTTP] erro capturando QR: " + t);
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class QrCandidate {
        View view;
        String label = "";
        int score = 0;
    }

    private static QrCandidate findBestQrView(View root) {
        QrCandidate best = new QrCandidate();
        scanViewTree(root, best);
        return best;
    }

    private static void scanViewTree(View v, QrCandidate best) {
        if (v == null || v.getVisibility() != View.VISIBLE) {
            return;
        }
        int w = v.getWidth();
        int h = v.getHeight();
        if (w >= 180 && h >= 180) {
            String entryName = safeEntryName(v);
            String clsName = v.getClass().getName();
            String entryLower = entryName.toLowerCase(Locale.US);
            String clsLower = clsName.toLowerCase(Locale.US);

            int score = 0;
            if (entryLower.contains("qr")) {
                score = 100;
            } else if (clsLower.contains("qr")) {
                score = 90;
            } else if (v instanceof ImageView && Math.abs(w - h) <= 40 && w >= 280 && w <= 950) {
                score = 50;
            }

            if (score > best.score || (score > 0 && score == best.score && (w * h) > (best.view.getWidth() * best.view.getHeight()))) {
                best.score = score;
                best.view = v;
                best.label = (!entryName.isEmpty() ? entryName : v.getClass().getSimpleName());
            }
        }

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                scanViewTree(vg.getChildAt(i), best);
            }
        }
    }

    private static String safeEntryName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) {
            return "";
        }
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean hasQrContrast(Bitmap bmp, int margin, int w, int h) {
        int dark = 0;
        int light = 0;
        int stepX = Math.max(1, w / 16);
        int stepY = Math.max(1, h / 16);
        for (int y = margin; y < margin + h; y += stepY) {
            for (int x = margin; x < margin + w; x += stepX) {
                int px = bmp.getPixel(x, y);
                int lum = (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10;
                if (lum < 90) {
                    dark++;
                } else if (lum > 180) {
                    light++;
                }
            }
        }
        return dark >= 4 && light >= 4;
    }

    private static int sampleHash(Bitmap bmp) {
        int h = 1;
        int stepX = Math.max(1, bmp.getWidth() / 24);
        int stepY = Math.max(1, bmp.getHeight() / 24);
        for (int y = 0; y < bmp.getHeight(); y += stepY) {
            for (int x = 0; x < bmp.getWidth(); x += stepX) {
                h = 31 * h + bmp.getPixel(x, y);
            }
        }
        return h;
    }

    private static byte[] captureCurrentDecorPng() {
        Activity activity = WaRuntime.get().getCurrentActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }

        final byte[][] result = new byte[1][];
        CountDownLatch latch = new CountDownLatch(1);
        sMainHandler.post(() -> {
            try {
                if (activity.getWindow() == null) {
                    return;
                }
                View decor = activity.getWindow().getDecorView();
                int w = decor.getWidth();
                int h = decor.getHeight();
                if (w <= 0 || h <= 0) {
                    return;
                }
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                try {
                    Canvas canvas = new Canvas(bmp);
                    decor.draw(canvas);
                    ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
                    bmp.compress(Bitmap.CompressFormat.PNG, 90, baos);
                    result[0] = baos.toByteArray();
                } finally {
                    bmp.recycle();
                }
            } catch (Throwable t) {
                Log.w(TAG, "[QR HTTP] captura decor falhou: " + t);
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return result[0];
    }

    private static String buildStatusJson() {
        Activity cur = WaRuntime.get().getCurrentActivity();
        String actName = cur != null ? cur.getClass().getName() : "";
        boolean hasQr;
        int hash;
        String time;
        String info;
        synchronized (sQrLock) {
            hasQr = sCachedQrPng != null;
            hash = sCachedQrHash;
            time = sCachedQrTime;
            info = sCachedQrInfo;
        }
        return "{\"hasQr\":" + hasQr
                + ",\"hash\":" + hash
                + ",\"time\":\"" + escapeJson(time) + "\""
                + ",\"info\":\"" + escapeJson(info) + "\""
                + ",\"activity\":\"" + escapeJson(actName) + "\"}";
    }

    private static String buildIndexHtml() {
        return "<!doctype html>\n"
                + "<html lang=\"pt-BR\">\n"
                + "<head>\n"
                + "<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n"
                + "<title>WA Harness — QR Code Companion</title>\n"
                + "<style>\n"
                + "body{margin:0;background:#0b141a;color:#e9edef;font-family:system-ui,sans-serif;"
                + "display:flex;flex-direction:column;align-items:center;justify-content:center;min-height:100vh;padding:16px;box-sizing:border-box;}\n"
                + "h1{font-size:18px;color:#25d366;margin:0 0 8px 0;}\n"
                + ".meta{font-size:13px;color:#8696a0;margin-bottom:16px;text-align:center;}\n"
                + ".card{background:#ffffff;padding:24px;border-radius:16px;box-shadow:0 8px 32px rgba(0,0,0,0.45);}\n"
                + "img{display:block;max-width:75vw;max-height:68vh;min-width:260px;min-height:260px;object-fit:contain;}\n"
                + ".empty{color:#3b4a54;font-size:14px;padding:48px 24px;text-align:center;max-width:320px;}\n"
                + "button{margin-top:16px;padding:10px 18px;background:#25d366;color:#0b141a;"
                + "border:none;border-radius:8px;font-weight:700;cursor:pointer;}\n"
                + "</style>\n"
                + "</head>\n"
                + "<body>\n"
                + "<h1>WA Harness — QR Code Congelado</h1>\n"
                + "<div id=\"meta\" class=\"meta\">Aguardando QR Code...</div>\n"
                + "<div class=\"card\">\n"
                + "  <img id=\"qr\" src=\"/qr.png\" style=\"display:none\" alt=\"QR Code Companion\">\n"
                + "  <div id=\"empty\" class=\"empty\">Abra <b>Conectar dispositivo adicional</b> no WA Harness para capturar e congelar o QR Code aqui.</div>\n"
                + "</div>\n"
                + "<button onclick=\"pollStatus(true)\">Atualizar agora</button>\n"
                + "<script>\n"
                + "let lastHash = null;\n"
                + "async function pollStatus(force){\n"
                + "  try {\n"
                + "    const r = await fetch('/status', {cache:'no-store'});\n"
                + "    const s = await r.json();\n"
                + "    const meta = document.getElementById('meta');\n"
                + "    const img = document.getElementById('qr');\n"
                + "    const empty = document.getElementById('empty');\n"
                + "    if (s.hasQr) {\n"
                + "      meta.textContent = 'QR congelado às ' + s.time + ' (' + s.info + ') — pode sair do Harness e escanear no WhatsApp oficial.';\n"
                + "      if (force || s.hash !== lastHash) {\n"
                + "        lastHash = s.hash;\n"
                + "        img.src = '/qr.png?h=' + s.hash + '&t=' + Date.now();\n"
                + "      }\n"
                + "      img.style.display = 'block';\n"
                + "      empty.style.display = 'none';\n"
                + "    } else {\n"
                + "      meta.textContent = 'Activity atual: ' + (s.activity || '(aguardando)');\n"
                + "    }\n"
                + "  } catch(e) {}\n"
                + "}\n"
                + "pollStatus(true);\n"
                + "setInterval(() => pollStatus(false), 1500);\n"
                + "</script>\n"
                + "</body>\n"
                + "</html>\n";
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void sendText(
            OutputStream out, int code, String status, String contentType, String body)
            throws IOException {
        sendBytes(out, code, status, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(
            OutputStream out, int code, String status, String contentType, byte[] body)
            throws IOException {
        String headers = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store, no-cache, must-revalidate\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static List<String> collectDisplayUrls() {
        List<String> urls = new ArrayList<>();
        urls.add("http://127.0.0.1:" + sPort + "/ (via adb forward)");
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        urls.add("http://" + addr.getHostAddress() + ":" + sPort + "/");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return urls;
    }
}
