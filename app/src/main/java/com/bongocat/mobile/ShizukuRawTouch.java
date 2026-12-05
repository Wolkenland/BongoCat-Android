package com.bongocat.mobile;

import android.content.Context;
import android.content.pm.PackageManager;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

import rikka.shizuku.Shizuku;

/**
 * 原始触摸追踪（需要 Shizuku）。
 *
 * 通过 Shizuku 以 shell 身份跑 `getevent`，直接读 /dev/input 的触摸事件，
 * 于是游戏、自绘 UI 这种没有无障碍节点的界面也能拿到手指坐标。
 * 只读取触摸坐标，不注入、不修改任何输入。
 */
public class ShizukuRawTouch {
    public interface Listener {
        void onTouch(float sx, float sy, boolean down);
        void onError(String msg);
    }

    private Context ctx;
    private Listener listener;
    private Process proc;
    private Thread thread;
    private volatile boolean running;

    private String devicePath;
    private String deviceName;
    private float minX = 0, maxX = 1, minY = 0, maxY = 1;

    private float rawX = -1, rawY = -1;
    private boolean haveX, haveY, pressed;
    private int logged = 0;
    private int loggedLines = 0;
    private volatile int binEvents = 0;
    private volatile boolean textFallback = false;

    public static boolean ready() {
        try {
            return Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String readyDetail() {
        try {
            return "ping=" + Shizuku.pingBinder()
                    + " perm=" + (Shizuku.pingBinder() ? Shizuku.checkSelfPermission() : -999);
        } catch (Throwable t) {
            return "ready err " + t;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public void start(Context c, Listener l) {
        stop();
        ctx = c.getApplicationContext();
        listener = l;
        if (!ready()) {
            if (l != null) l.onError("Shizuku 未运行或未授权");
            return;
        }
        running = true;
        thread = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "raw-touch");
        thread.start();
    }

    public void stop() {
        running = false;
        Process p = proc;
        proc = null;
        if (p != null) {
            try { p.destroy(); } catch (Throwable ignored) {}
        }
        Thread t = thread;
        thread = null;
        if (t != null) {
            try { t.interrupt(); } catch (Throwable ignored) {}
        }
    }

    private void loop() {
        try {
            discover();
            if (!running || devicePath == null) return;
            for (int attempt = 0; running && attempt < 5; attempt++) {
                try {
                    stream();
                } catch (Throwable t) {
                    App.diag(ctx, "raw", "stream fail " + t);
                }
                if (!running) return;
                Thread.sleep(800);
            }
        } catch (Throwable t) {
            App.diag(ctx, "raw", "loop fail " + t);
            if (listener != null) listener.onError("读取触摸失败：" + t.getMessage());
            stop();
        }
    }

    private static class Block {
        String path;
        String name;
        float xMin, xMax, yMin, yMax;
        boolean hasX, hasY;
        float area() { return (xMax - xMin) * (yMax - yMin); }
    }

    /** getevent -p：找到触摸屏设备以及它的坐标范围。 */
    private void discover() throws Exception {
        App.diag(ctx, "raw", "discover: getevent -pl");
        Process p = Shizuku.newProcess(new String[]{"sh", "-c", "getevent -pl 2>&1 || /system/bin/getevent -pl 2>&1"}, null, null);
        BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
        List<Block> blocks = new ArrayList<>();
        Block cur = null;
        String line;
        StringBuilder raw = new StringBuilder();
        while ((line = r.readLine()) != null) {
            if (raw.length() < 12000) raw.append(line).append('\n');
            // 兼容单点触摸设备（没有 ABS_MT_POSITION_X 的）
            if (line.startsWith("add device")) {
                int i = line.indexOf("/dev/input/");
                cur = new Block();
                cur.path = i >= 0 ? line.substring(i).trim() : null;
                blocks.add(cur);
            } else if (cur != null && line.trim().startsWith("name:")) {
                String n = line.substring(line.indexOf(':') + 1).trim().replace("\"", "");
                cur.name = n;
            } else if (cur != null && line.contains(": value") && line.contains("min ")) {
                // getevent -p 的 ABS 参数行：首行带 "ABS (0003):" 前缀，后续行是缩进续行
                String code = paramName(line);
                float[] rng = range(line);
                if (code != null && rng != null) {
                    boolean mtX = code.equals("ABS_MT_POSITION_X") || code.equals("0035");
                    boolean mtY = code.equals("ABS_MT_POSITION_Y") || code.equals("0036");
                    boolean stX = code.equals("ABS_X") || code.equals("0000");
                    boolean stY = code.equals("ABS_Y") || code.equals("0001");
                    if (mtX) { cur.xMin = rng[0]; cur.xMax = rng[1]; cur.hasX = true; }
                    else if (mtY) { cur.yMin = rng[0]; cur.yMax = rng[1]; cur.hasY = true; }
                    else if (!cur.hasX && stX) { cur.xMin = rng[0]; cur.xMax = rng[1]; cur.hasX = true; }
                    else if (!cur.hasY && stY) { cur.yMin = rng[0]; cur.yMax = rng[1]; cur.hasY = true; }
                }
            }
        }
        try { r.close(); } catch (Throwable ignored) {}
        try { p.destroy(); } catch (Throwable ignored) {}

        Block best = null;
        for (Block b : blocks) {
            if (b.path == null || !b.hasX || !b.hasY) continue;
            if (b.xMax <= b.xMin || b.yMax <= b.yMin) continue;
            if (best == null || b.area() > best.area()) best = b;
        }
        if (best == null) {
            int code = -1;
            try { code = p.exitValue(); } catch (Throwable ignored) {}
            String snippet = raw.length() > 2500 ? raw.substring(0, 2500) : raw.toString();
            App.diag(ctx, "raw", "no touchscreen found, exit=" + code + " out="
                    + snippet.replace('\n', '|'));
            // 再补一条目录信息，方便判断是不是没权限
            try {
                Process p2 = Shizuku.newProcess(new String[]{"sh", "-c", "ls -l /dev/input 2>&1"}, null, null);
                BufferedReader r2 = new BufferedReader(new InputStreamReader(p2.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String l2;
                while ((l2 = r2.readLine()) != null) sb.append(l2).append('|');
                App.diag(ctx, "raw", "dev/input: " + sb);
                try { p2.destroy(); } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
            if (listener != null) listener.onError("没找到触摸屏设备（详见诊断日志）");
            stop();
            return;
        }
        devicePath = best.path;
        deviceName = best.name;
        minX = best.xMin; maxX = best.xMax; minY = best.yMin; maxY = best.yMax;
        App.diag(ctx, "raw", "device=" + devicePath + " x=" + minX + ".." + maxX
                + " y=" + minY + ".." + maxY);
    }

    /** 从 "ABS_MT_POSITION_X  : value 0, min 0, max 1079 ..." 里取参数名。 */
    private static String paramName(String line) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([A-Za-z0-9_]+)\\s*:\\s*value").matcher(line);
        return m.find() ? m.group(1) : null;
    }

    private static float[] range(String line) {
        int a = line.indexOf("min ");
        int b = line.indexOf("max ");
        if (a < 0 || b < 0) return null;
        try {
            int comma = line.indexOf(',', a);
            String minStr = line.substring(a + 4, comma < 0 ? line.length() : comma).trim();
            int end = line.indexOf(',', b);
            String maxStr = line.substring(b + 4, end < 0 ? line.length() : end).trim();
            return new float[]{Float.parseFloat(minStr), Float.parseFloat(maxStr)};
        } catch (Throwable t) {
            return null;
        }
    }

    /** 直接读 /dev/input 的二进制事件流（shell 在 input 组里，有读权限）。 */
    private void stream() throws Exception {
        App.diag(ctx, "raw", "bin stream start " + devicePath);
        proc = Shizuku.newProcess(new String[]{"cat", devicePath}, null, null);
        final java.io.InputStream in = proc.getInputStream();
        java.util.Timer timer = new java.util.Timer();
        timer.schedule(new java.util.TimerTask() {
            @Override public void run() {
                if (binEvents == 0 && running) {
                    App.diag(ctx, "raw", "bin stream no event in 6s, fallback to text");
                    try { proc.destroy(); } catch (Throwable ignored) {}
                    textFallback = true;
                }
            }
        }, 6000);
        byte[] buf = new byte[24];
        long lastReport = System.currentTimeMillis();
        int reported = 0;
        try {
            while (running) {
                int got = readFully(in, buf);
                if (got < 24) break;
                // struct input_event (aarch64): tv_sec(8) tv_usec(8) type(u16) code(u16) value(s32)
                int type = (buf[16] & 0xff) | ((buf[17] & 0xff) << 8);
                int code = (buf[18] & 0xff) | ((buf[19] & 0xff) << 8);
                int value = (buf[20] & 0xff) | ((buf[21] & 0xff) << 8)
                        | ((buf[22] & 0xff) << 16) | ((buf[23] & 0xff) << 24);
                if (reported < 3) {
                    reported++;
                    App.diag(ctx, "raw", "bin ev type=" + type + " code=" + code + " value=" + value);
                }
                if (type == 3) {
                    if (code == 0x35) { rawX = value; haveX = true; }
                    else if (code == 0x36) { rawY = value; haveY = true; }
                    else if (code == 0x39) { pressed = value != -1; }
                } else if (type == 1) {
                    if (code == 0x14a) pressed = value != 0;
                } else if (type == 0 && code == 0) {
                    binEvents++;
                    emit();
                }
                long now = System.currentTimeMillis();
                if (now - lastReport > 3000) {
                    lastReport = now;
                    App.diag(ctx, "raw", "bin rate=" + binEvents + "/3s raw=" + rawX + "," + rawY);
                }
            }
        } finally {
            timer.cancel();
        }
        int events = binEvents;
        App.diag(ctx, "raw", "bin stream ended events=" + events);
    }

    /** 兜底：解析 getevent -lt 文本输出。 */
    private void streamText() throws Exception {
        App.diag(ctx, "raw", "text stream start");
        proc = Shizuku.newProcess(new String[]{"sh", "-c", "getevent -lt 2>&1"}, null, null);
        BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()));
        String line;
        int lines = 0, events = 0;
        while (running && (line = r.readLine()) != null) {
            lines++;
            if (lines <= 6) App.diag(ctx, "raw", "tline: " + line);
            boolean mine = (devicePath != null && line.contains(devicePath))
                    || (deviceName != null && !deviceName.isEmpty() && line.contains(deviceName));
            if (!mine) continue;
            String ev = codeOf(line);
            if (ev == null) continue;
            if (ev.equals("ABS_MT_POSITION_X") || ev.equals("0035")) {
                rawX = hexValue(line); haveX = true;
            } else if (ev.equals("ABS_MT_POSITION_Y") || ev.equals("0036")) {
                rawY = hexValue(line); haveY = true;
            } else if (ev.equals("ABS_MT_TRACKING_ID") || ev.equals("0039")) {
                long v = longValue(line);
                pressed = (v != 0xffffffffL && v != -1L);
            } else if (ev.equals("BTN_TOUCH") || ev.equals("014a")) {
                pressed = longValue(line) != 0;
            } else if (ev.equals("SYN_REPORT") || ev.equals("0000")) {
                events++;
                emit();
            }
        }
        App.diag(ctx, "raw", "text stream ended lines=" + lines + " events=" + events);
    }

    private static int readFully(java.io.InputStream in, byte[] b) throws Exception {
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n < 0) return off;
            off += n;
        }
        return off;
    }

    /** "EV_ABS ABS_MT_POSITION_X 00000364" -> 代码 */
    private static String codeOf(String line) {
        int c = line.indexOf(':');
        if (c < 0) return null;
        String rest = line.substring(c + 1).trim();
        String[] parts = rest.split("\\s+");
        if (parts.length < 2) return null;
        // "EV_ABS ABS_MT_POSITION_X 00000123" -> 倒数第二个是代码/名字
        return parts[parts.length - 2];
    }

    private static long longValue(String line) {
        int i = line.lastIndexOf(' ');
        if (i < 0) return 0;
        String s = line.substring(i + 1).trim();
        try { return Long.parseLong(s, 16) & 0xffffffffL; } catch (Throwable t) {}
        try { return (long) Float.parseFloat(s); } catch (Throwable t) { return 0; }
    }

    private static float hexValue(String line) {
        return (float) longValue(line);
    }

    private void emit() {
        if (!haveX || !haveY) return;
        float rx = (maxX > minX) ? (rawX - minX) / (maxX - minX) : 0.5f;
        float ry = (maxY > minY) ? (rawY - minY) / (maxY - minY) : 0.5f;
        if (rx < 0) rx = 0; else if (rx > 1) rx = 1;
        if (ry < 0) ry = 0; else if (ry > 1) ry = 1;

        float nx, ny;
        int rot = rotation();
        switch (rot) {
            case 1: nx = ry; ny = 1f - rx; break;
            case 2: nx = 1f - rx; ny = 1f - ry; break;
            case 3: nx = 1f - ry; ny = rx; break;
            default: nx = rx; ny = ry; break;
        }
        int[] size = screenSize();
        float sx = nx * size[0];
        float sy = ny * size[1];
        if (logged < 6) {
            logged++;
            App.diag(ctx, "raw", "rot=" + rot + " raw=" + rawX + "," + rawY
                    + " -> " + Math.round(sx) + "," + Math.round(sy) + " down=" + pressed);
        }
        if (listener != null) listener.onTouch(sx, sy, pressed);
    }

    private int rotation() {
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                return wm.getDefaultDisplay().getRotation();
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private int[] screenSize() {
        try {
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            return new int[]{dm.widthPixels, dm.heightPixels};
        } catch (Throwable t) {
            return new int[]{1080, 1920};
        }
    }
}
