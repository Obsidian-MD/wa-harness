package com.wa.harness.clone;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Status of each copy, kept by the main harness. A copy pushes its status.json here at boot, when it comes to the
 * foreground and when its registration changes; the copies screen observes the URI and redraws.
 * Only com.wa.harness.cN may write row N, and only the main harness itself may read.
 */
public final class WaStatusProvider extends ContentProvider {
    public static final String KEY_JSON = "json";
    private File dir;

    public static Uri uri(int n) {
        return Uri.parse("content://" + WaApkCloner.BASE_PACKAGE + ".status/" + n);
    }

    public static Uri root() {
        return Uri.parse("content://" + WaApkCloner.BASE_PACKAGE + ".status");
    }

    @Override
    public boolean onCreate() {
        dir = new File(getContext().getFilesDir(), "clone_status");
        return true;
    }

    private static int number(Uri uri) {
        try {
            return Integer.parseInt(uri.getLastPathSegment());
        } catch (Exception e) {
            return -1;
        }
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        int n = number(uri);
        String caller = getCallingPackage();
        if (n < 2 || !WaApkCloner.packageFor(n).equals(caller)) throw new SecurityException("not copy " + n + ": " + caller);
        String json = values != null ? values.getAsString(KEY_JSON) : null;
        if (json == null || json.length() > 16384) throw new IllegalArgumentException("json");
        try {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File tmp = new File(dir, n + ".json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(new File(dir, n + ".json"))) throw new IllegalStateException("rename");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        getContext().getContentResolver().notifyChange(uri, null);
        return uri;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        if (!getContext().getPackageName().equals(getCallingPackage())) throw new SecurityException("main harness only");
        MatrixCursor c = new MatrixCursor(new String[]{KEY_JSON});
        File f = new File(dir, number(uri) + ".json");
        try {
            if (f.isFile()) c.addRow(new Object[]{new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)});
        } catch (Exception ignored) {
        }
        return c;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }
}
