package com.bongocat.mobile;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 公共常量、偏好设置、诊断日志（写入 Download/BongoCatMobile/diag.log，方便排查）。 */
public final class App {
    public static final String TAG = "BongoCatM";
    public static final String VERSION = "1.0.0";
    static final String PREFS = "bcm_prefs";
    static final String CHANNEL_ID = "pet_service";
    static final int NOTIF_ID = 7331;

    private static final SimpleDateFormat TS = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
    private static final StringBuilder BUF = new StringBuilder();
    private static long lastFlush = 0L;

    private App() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String modelId(Context c) { return prefs(c).getString("model", ""); }
    static float scale(Context c) { return prefs(c).getFloat("scale", 1.0f); }
    static float alpha(Context c) { return prefs(c).getFloat("alpha", 1.0f); }
    static boolean flag(Context c, String k, boolean def) { return prefs(c).getBoolean(k, def); }

    /** 全局视线跟随所需的无障碍服务是否已开启。 */
    static boolean a11yEnabled(Context c) {
        if (TouchAccessibilityService.isConnected()) return true;
        try {
            String enabled = android.provider.Settings.Secure.getString(
                    c.getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled == null) return false;
            String pkg = c.getPackageName();
            return enabled.contains(pkg + "/") && enabled.contains("TouchAccessibilityService")
                    || enabled.contains(pkg + "/.TouchAccessibilityService");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 记录一条诊断信息：内存缓冲 + logcat + 落盘到 Download。 */
    static void diag(Context c, String tag, String msg) {
        String line = TS.format(new Date()) + " [" + tag + "] " + msg;
        Log.i(TAG, line);
        synchronized (BUF) {
            BUF.append(line).append('\n');
            if (BUF.length() > 120000) BUF.delete(0, BUF.length() - 100000);
        }
        long now = System.currentTimeMillis();
        if (now - lastFlush > 1500) {
            lastFlush = now;
            flushAsync(c);
        }
    }

    private static void flushAsync(final Context c) {
        final String text;
        synchronized (BUF) { text = BUF.toString(); }
        new Thread(new Runnable() {
            @Override public void run() { writeDiagFile(c, text); }
        }, "diag").start();
    }

    static void flushNow(Context c) {
        final String text;
        synchronized (BUF) { text = BUF.toString(); }
        new Thread(new Runnable() {
            @Override public void run() { writeDiagFile(c, text); }
        }, "diag").start();
    }

    private static void writeDiagFile(Context c, String text) {
        try {
            final String rel = "BongoCatMobile";
            final String name = "diag.log";
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver r = c.getContentResolver();
                Uri col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                try {
                    String dirPath = Environment.DIRECTORY_DOWNLOADS + "/" + rel + "/";
                    android.database.Cursor cur = r.query(col,
                            new String[]{MediaStore.Downloads._ID},
                            MediaStore.Downloads.RELATIVE_PATH + "=?", new String[]{dirPath}, null);
                    if (cur != null) {
                        while (cur.moveToNext()) {
                            try {
                                r.delete(android.content.ContentUris.withAppendedId(col, cur.getLong(0)), null, null);
                            } catch (Throwable ignored) {}
                        }
                        cur.close();
                    }
                } catch (Throwable ignored) {}
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                v.put(MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/" + rel);
                Uri uri = r.insert(col, v);
                if (uri == null) return;
                OutputStream os = r.openOutputStream(uri, "w");
                if (os == null) return;
                os.write(text.getBytes("UTF-8"));
                os.close();
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), rel);
                if (!dir.isDirectory() && !dir.mkdirs()) return;
                FileOutputStream os = new FileOutputStream(new File(dir, name));
                os.write(text.getBytes("UTF-8"));
                os.close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "diag write failed: " + t);
        }
    }
}
