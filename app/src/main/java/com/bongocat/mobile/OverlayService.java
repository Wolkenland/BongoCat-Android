package com.bongocat.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** 桌宠悬浮窗服务：透明置顶窗口 + WebView(Live2D) + 面板窗口。 */
public class OverlayService extends Service implements PetWebView.Gestures {

    public static volatile boolean running = false;
    private static volatile OverlayService instance;

    /** 无障碍服务拿到的全局触摸位置 -> 喂给桌宠视线。 */
    public static void onGlobalTouch(float x, float y, int action) {
        OverlayService s = instance;
        if (s != null) s.handleGlobalTouch(x, y, action);
    }

    private WindowManager wm;
    private PetWebView pet;
    private WebView panel;
    private android.widget.FrameLayout panelBox;
    private WindowManager.LayoutParams lpPet;
    private WindowManager.LayoutParams lpPanel;
    private final Handler main = new Handler(Looper.getMainLooper());

    private float aspect = 0.72f;
    private boolean hidden = false;
    private boolean pageReady = false;
    private boolean moveMode = false;
    private String modelJson = "{}";
    private String loadedModel = "";
    private long lastLookAt = 0L;
    private int lastW = 0, lastH = 0;
    private FaceTracker faceTracker;
    private ShizukuRawTouch rawTouch;
    private long lastRawAt = 0L;
    private long lastRawToast = 0L;
    private int rawApplied = 0;
    private long lastA11yWarn = 0L;
    private boolean lastRawDown = false;
    private WindowManager petWm, panelWm, settingsWm;
    private int overlayType = 0;
    private final java.util.LinkedHashSet<String> activeExpr = new java.util.LinkedHashSet<>();
    private android.hardware.display.DisplayManager.DisplayListener displayListener;
    private long lastGlobalAt = 0L;
    private long lastTouchLog = 0L;
    private long lastCorrectionLog = 0L;
    private long lastLockToast = 0L;
    private boolean shuttingDown = false;

    @Override public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        instance = this;
        running = true;
        loadExprPrefs();
        App.diag(this, "svc", "onCreate sdk=" + Build.VERSION.SDK_INT);
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
            displayListener = new android.hardware.display.DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override public void onDisplayChanged(int displayId) {
                    main.postDelayed(new Runnable() {
                        @Override public void run() { handleGeometryChange(); }
                    }, 450);
                }
            };
            dm.registerDisplayListener(displayListener, main);
        } catch (Throwable t) {
            App.diag(this, "svc", "display listener fail " + t);
        }
        startForegroundCompat();
        main.postDelayed(shizukuWatchdog, 4000);
        main.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    if (pet != null && App.flag(OverlayService.this, "globalFollow", true)
                            && App.a11yEnabled(OverlayService.this)
                            && !TouchAccessibilityService.isConnected()) {
                        App.diag(OverlayService.this, "gaze", "a11y enabled but NOT connected");
                        if (System.currentTimeMillis() - lastA11yWarn > 60000) {
                            lastA11yWarn = System.currentTimeMillis();
                            notifyA11yLost();
                        }
                    }
                    if (pet != null && !pageReady) {
                        App.diag(OverlayService.this, "gaze", "pet page still not ready");
                    }
                } catch (Throwable ignored) {}
                main.postDelayed(this, 15000);
            }
        }, 15000);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "start" : String.valueOf(intent.getAction());
        App.diag(this, "svc", "onStartCommand " + action);
        if ("stop".equals(action)) { shutdown(); return START_NOT_STICKY; }
        if ("panel".equals(action)) { ensurePet(); main.postDelayed(new Runnable() {
            @Override public void run() { openPanel(); }
        }, 250); return START_STICKY; }
        if ("toggle".equals(action)) { ensurePet(); setHidden(!hidden); return START_STICKY; }
        if ("move".equals(action)) { startMoveMode(); return START_STICKY; }
        if ("apply".equals(action)) {
            ensurePet();
            String want = App.modelId(this);
            if (!want.equals(loadedModel)) {
                loadedModel = want;
                loadExprPrefs();
                modelJson = buildModelJson();
                pageReady = false;
                if (pet != null) pet.loadUrl(AssetServer.ORIGIN + "/pet.html?r=" + System.currentTimeMillis());
                return START_STICKY;
            }
            modelJson = buildModelJson();
            applySize();
            if (pet != null && lpPet != null) {
                lpPet.flags = baseFlags();
                try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
                if (!hidden) pet.setAlpha(petAlpha());
            }
            updateFaceTracking();
            updateRawTouch();
            js("Pet.setConfig(" + modelJson + ")");
            return START_STICKY;
        }
        if ("switch".equals(action)) {
            ensurePet();
            if (pet != null) {
                pageReady = false;
                modelJson = buildModelJson();
                pet.loadUrl(AssetServer.ORIGIN + "/pet.html?r=" + System.currentTimeMillis());
            }
            return START_STICKY;
        }
        ensurePet();
        return START_STICKY;
    }

    /* ------------------------------------------------------------------ */
    /* 悬浮窗                                                              */
    /* ------------------------------------------------------------------ */

    /** 优先用无障碍悬浮窗（trusted），否则退回普通应用悬浮窗（untrusted，穿透会被压暗）。 */
    private WindowManager pickOverlayWm() {
        TouchAccessibilityService a11y = TouchAccessibilityService.instance;
        if (a11y != null) {
            try {
                WindowManager w = (WindowManager) a11y.getSystemService(WINDOW_SERVICE);
                if (w != null) {
                    overlayType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
                    return w;
                }
            } catch (Throwable t) {
                App.diag(this, "svc", "a11y wm fail " + t);
            }
        }
        overlayType = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        return wm;
    }

    /** WebView 渲染进程崩溃后重建桌宠（WebGL 页面长时间跑可能崩）。 */
    public static void onWebViewGone() {
        OverlayService s = instance;
        if (s == null) return;
        s.main.post(new Runnable() {
            @Override public void run() { s.recreatePetView(); }
        });
    }

    private void recreatePetView() {
        App.diag(this, "svc", "recreate pet view after renderer gone");
        pageReady = false;
        if (pet != null) {
            try { petWm.removeView(pet); } catch (Throwable ignored) {}
            pet.destroySelf();
            pet = null;
        }
        ensurePet();
    }

    /** 无障碍开关变化：把窗口重建到新的窗口类型上。 */
    public static void onA11yStateChanged(boolean connected) {
        OverlayService s = instance;
        if (s == null) return;
        s.main.post(new Runnable() {
            @Override public void run() { s.recreateOverlays(); }
        });
    }

    private void recreateOverlays() {
        if (pet == null || lpPet == null) return;
        try { petWm.removeView(pet); } catch (Throwable ignored) {}
        petWm = pickOverlayWm();
        lpPet.type = overlayType;
        try {
            petWm.addView(pet, lpPet);
            App.diag(this, "svc", "pet re-added type=" + overlayType);
        } catch (Throwable t) {
            App.diag(this, "svc", "pet re-add fail " + t + " fallback");
            overlayType = Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            petWm = wm;
            lpPet.type = overlayType;
            try { petWm.addView(pet, lpPet); } catch (Throwable ignored) {}
        }
        closePanel();
    }

    private void ensurePet() {
        if (pet != null) {
            if (hidden) setHidden(false);
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            App.diag(this, "svc", "no overlay permission");
            Toast.makeText(this, "请先授予「显示在其他应用上层」权限", Toast.LENGTH_LONG).show();
            stopSelf();
            return;
        }
        JSONObject m = ModelStore.ensureFallback(this);
        if (m == null) {
            App.diag(this, "svc", "no model");
            Toast.makeText(this, "没有可用模型", Toast.LENGTH_SHORT).show();
            stopSelf();
            return;
        }
        loadedModel = App.modelId(this);
        loadExprPrefs();
        modelJson = buildModelJson();
        int h = petHeight();
        int w = Math.max(dp(90), Math.round(h * aspect));
        petWm = pickOverlayWm();
        lpPet = new WindowManager.LayoutParams(w, h, overlayType,
                baseFlags(), PixelFormat.TRANSLUCENT);
        lpPet.alpha = 1f;          // 窗口自身不额外降透明度（真正的透明度由 View alpha 控制）
        lpPet.dimAmount = 0f;
        lpPet.gravity = Gravity.TOP | Gravity.START;
        lastW = screenW();
        lastH = screenH();
        String pk = posSuffix();
        int defX = screenW() - w - dp(6), defY = screenH() - h - dp(90);
        android.content.SharedPreferences sp = App.prefs(this);
        lpPet.x = sp.getInt("x_" + pk, sp.getInt("x", defX));
        lpPet.y = sp.getInt("y_" + pk, sp.getInt("y", defY));
        clampPet();
        pet = new PetWebView(this, this, new PetApi());
        pet.setAlpha(petAlpha());
        App.diag(this, "svc", "pet loading model=" + loadedModel);
        pet.loadUrl(AssetServer.ORIGIN + "/pet.html");
        try {
            try {
                petWm.addView(pet, lpPet);
            } catch (Throwable t) {
                if (overlayType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                    App.diag(this, "svc", "a11y overlay reject, fallback: " + t);
                    overlayType = Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE;
                    petWm = wm;
                    lpPet.type = overlayType;
                    petWm.addView(pet, lpPet);
                } else {
                    throw t;
                }
            }
            App.diag(this, "svc", "pet added type=" + overlayType + " " + w + "x" + h
                    + " @" + lpPet.x + "," + lpPet.y);
            updateFaceTracking();
            updateRawTouch();
            updateRawTouch();
        } catch (Throwable t) {
            App.diag(this, "svc", "addView fail: " + t);
            pet = null;
            stopSelf();
        }
    }

    private int baseFlags() {
        int f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        if (hidden || (App.flag(this, "passthrough", false) && !moveMode)) {
            f |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        return f;
    }

    /** 桌宠透明度只由用户设置决定；穿透不再额外变淡。 */
    private float petAlpha() {
        return App.alpha(this);
    }

    /** 通知栏「移动」：临时允许拖动桌宠 10 秒（穿透模式下用）。 */
    private void startMoveMode() {
        main.post(new Runnable() { @Override public void run() {
            if (pet == null || lpPet == null) return;
            moveMode = true;
            lpPet.flags = baseFlags();
            try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
            if (!hidden) pet.setAlpha(petAlpha());
            updateNotification();
            Toast.makeText(OverlayService.this, "现在可以拖动桌宠了，10 秒后恢复穿透",
                    Toast.LENGTH_SHORT).show();
            main.removeCallbacks(moveEnd);
            main.postDelayed(moveEnd, 10000);
        }});
    }

    private final Runnable moveEnd = new Runnable() {
        @Override public void run() {
            moveMode = false;
            if (pet != null && lpPet != null) {
                savePos();
                lpPet.flags = baseFlags();
                try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
                if (!hidden) pet.setAlpha(petAlpha());
            }
            updateNotification();
            try {
                Toast.makeText(OverlayService.this, "移动结束，已恢复点击穿透",
                        Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {}
        }
    };

    private void setHidden(boolean hide) {
        hidden = hide;
        if (pet != null && lpPet != null) {
            lpPet.flags = baseFlags();
            pet.setAlpha(hide ? 0f : petAlpha());
            try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
        }
        updateNotification();
    }

    private void applySize() {
        if (pet == null || lpPet == null) return;
        lastW = screenW();
        lastH = screenH();
        int h = petHeight();
        lpPet.height = h;
        lpPet.width = Math.max(dp(90), Math.round(h * aspect));
        clampPet();
        try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
    }

    private void clampPet() {
        if (lpPet == null) return;
        int sw = screenW(), sh = screenH();
        lpPet.x = Math.min(Math.max(lpPet.x, -lpPet.width / 10), sw - lpPet.width * 9 / 10);
        lpPet.y = Math.min(Math.max(lpPet.y, -lpPet.height / 10), sh - lpPet.height * 9 / 10);
    }

    private String posSuffix() { return screenW() > screenH() ? "land" : "port"; }

    private void savePos() {
        if (lpPet == null) return;
        String k = posSuffix();
        App.prefs(this).edit().putInt("x_" + k, lpPet.x).putInt("y_" + k, lpPet.y).apply();
    }

    private int petHeight() {
        int sh = screenH();
        int base = Math.min(Math.round(sh * 0.42f), dp(430));
        int h = Math.round(base * App.scale(this));
        h = Math.max(dp(140), Math.min(h, Math.round(sh * 0.86f)));
        return h;
    }

    private int screenW() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.widthPixels;
    }

    private int screenH() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.heightPixels;
    }

    private int dp(float v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        App.diag(this, "svc", "config changed");
        main.postDelayed(new Runnable() {
            @Override public void run() { handleGeometryChange(); }
        }, 350);
    }

    /** 横竖屏切换：按相对位置还原桌宠位置，重算尺寸、关掉面板。 */
    private void handleGeometryChange() {
        int nw = screenW(), nh = screenH();
        if (nw == lastW && nh == lastH) return;
        final int oldW = lastW, oldH = lastH;
        // 旋转前先把旧方向的位置存下来
        boolean wasLand = oldW > oldH;
        if (lpPet != null) {
            String ok = wasLand ? "land" : "port";
            App.prefs(this).edit().putInt("x_" + ok, lpPet.x).putInt("y_" + ok, lpPet.y).apply();
        }
        float rx = 0.5f, ry = 0.5f;
        if (lpPet != null && pet != null && oldW > 0 && oldH > 0) {
            rx = (lpPet.x + lpPet.width / 2f) / oldW;
            ry = (lpPet.y + lpPet.height / 2f) / oldH;
        }
        closePanel();
        applySize();
        if (lpPet == null || pet == null) {
            lastW = nw;
            lastH = nh;
            return;
        }
        String nk = nw > nh ? "land" : "port";
        android.content.SharedPreferences sp2 = App.prefs(this);
        if (sp2.contains("x_" + nk) && sp2.contains("y_" + nk)) {
            // 该方向有单独保存的位置，直接用
            lpPet.x = sp2.getInt("x_" + nk, 0);
            lpPet.y = sp2.getInt("y_" + nk, 0);
        } else {
            lpPet.x = Math.round(rx * nw - lpPet.width / 2f);
            lpPet.y = Math.round(ry * nh - lpPet.height / 2f);
        }
        clampPet();
        lastW = nw;
        lastH = nh;
        try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
        savePos();
        App.diag(this, "svc", "rotated " + nw + "x" + nh + " pet=" + lpPet.width + "x"
                + lpPet.height + " @" + lpPet.x + "," + lpPet.y);
    }

    /* ------------------------------------------------------------------ */
    /* 手势（PetWebView.Gestures）                                         */
    /* ------------------------------------------------------------------ */

    @Override public void onDrag(int dx, int dy) {
        if (pet == null || lpPet == null || hidden) return;
        if (App.flag(this, "lock", false)) {
            long now = System.currentTimeMillis();
            if (now - lastLockToast > 4000) {
                lastLockToast = now;
                Toast.makeText(this, "位置已锁定：长按桌宠 → 设置 里可解锁", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        lpPet.x += dx;
        lpPet.y += dy;
        clampPet();
        try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
    }

    @Override public void onDragEnd() { savePos(); }

    @Override public void onTap() {
        js("Pet.press()");
        if (!App.flag(this, "tapReact", true)) return;
        js("Pet.react()");
    }

    @Override public void onLongPress() { openPanel(); }

    @Override public void onLook(float x, float y) {
        long now = System.currentTimeMillis();
        if (now - lastLookAt < 60) return;
        lastLookAt = now;
        js("Pet.look(" + round(x) + "," + round(y) + ")");
    }

    private final Runnable shizukuWatchdog = new Runnable() {
        @Override public void run() {
            try {
                if (App.flag(OverlayService.this, "rawTouch", false)) {
                    if (!ShizukuRawTouch.ready()) {
                        // 主动请求 Shizuku 重新下发 binder（更新 APK / 服务重启后常见）
                        try {
                            rikka.shizuku.ShizukuProvider
                                    .requestBinderForNonProviderProcess(OverlayService.this);
                        } catch (Throwable ignored) {}
                        App.diag(OverlayService.this, "shizuku", "watchdog: request binder "
                                + ShizukuRawTouch.readyDetail());
                    } else if (rawTouch == null || !rawTouch.isRunning()) {
                        App.diag(OverlayService.this, "shizuku", "watchdog: reconnect raw touch");
                        updateRawTouch();
                    }
                }
            } catch (Throwable t) {
                App.diag(OverlayService.this, "shizuku", "watchdog fail " + t);
            }
            main.postDelayed(this, 12000);
        }
    };

    private String motionKey() { return "effect_" + (loadedModel.isEmpty() ? App.modelId(this) : loadedModel); }

    private String loadMotion() {
        try { return App.prefs(this).getString(motionKey(), ""); } catch (Throwable t) { return ""; }
    }

    private JSONArray loadEffects() {
        try { return new JSONArray(loadMotion()); } catch (Throwable t) { return new JSONArray(); }
    }

    private void saveEffects(JSONArray arr) {
        try { App.prefs(this).edit().putString(motionKey(), arr.toString()).commit(); } catch (Throwable t) {}
    }

    private void saveMotion(String file) {
        JSONArray arr = loadEffects();
        JSONArray out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            String v = arr.optString(i, "");
            if (!v.isEmpty() && !v.equals(file)) out.put(v);
        }
        if (file != null && !file.isEmpty()) out.put(file);
        saveEffects(out);
    }

    private String oppositeOf(String file) {
        try {
            JSONObject m = ModelStore.ensureFallback(this);
            JSONArray ms = m == null ? null : m.optJSONArray("motions");
            if (ms != null) {
                for (int i = 0; i < ms.length(); i++) {
                    JSONObject o = ms.optJSONObject(i);
                    if (o != null && file.equals(o.optString("file"))) {
                        return o.optString("opposite", "");
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private String exprKey() {
        String m = loadedModel == null || loadedModel.isEmpty()
                ? App.modelId(this) : loadedModel;
        return "exprs_" + m;
    }

    private void loadExprPrefs() {
        try {
            String s = App.prefs(this).getString(exprKey(), "[]");
            JSONArray a = new JSONArray(s);
            synchronized (activeExpr) {
                activeExpr.clear();
                /* 表情是单选：偏好里攒了多条的话只留最后一条 */
                if (a.length() > 0) activeExpr.add(a.getString(a.length() - 1));
            }
            App.diag(this, "pet", "load expressions=" + a.length()
                    + " kept=" + (a.length() > 0 ? 1 : 0));
        } catch (Throwable ignored) {}
    }

    private void saveExprPrefs() {
        try {
            JSONArray a = new JSONArray();
            synchronized (activeExpr) { for (String f : activeExpr) a.put(f); }
            App.prefs(this).edit().putString(exprKey(), a.toString()).commit();
            App.diag(this, "pet", "save expressions=" + a.length() + " " + a);
        } catch (Throwable ignored) {}
    }

    private void restoreExpressions() {
        JSONArray a = new JSONArray();
        synchronized (activeExpr) { for (String f : activeExpr) a.put(f); }
        App.diag(this, "pet", "restore expressions=" + a.length());
        if (a.length() > 0) js("Pet.setExpressions(" + a.toString() + ")");
    }

    /** 开/关前置摄像头面捕。 */
    private void updateFaceTracking() {
        boolean want = App.flag(this, "faceTrack", false);
        if (want && checkSelfPermission(android.Manifest.permission.CAMERA)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            want = false;
            App.prefs(this).edit().putBoolean("faceTrack", false).apply();
            main.post(new Runnable() {
                @Override public void run() {
                    Toast.makeText(OverlayService.this, "没有摄像头权限，面捕已关闭", Toast.LENGTH_SHORT).show();
                }
            });
        }
        if (!want) {
            if (faceTracker != null) {
                faceTracker.stop();
                faceTracker = null;
                App.diag(this, "face", "stopped");
            }
            return;
        }
        if (faceTracker != null && faceTracker.isRunning()) {
            faceTracker.setMirrorH(App.flag(this, "faceMirrorH", true));
            return;
        }
        faceTracker = new FaceTracker();
        faceTracker.setMirrorH(App.flag(this, "faceMirrorH", true));
        faceTracker.start(this, new FaceTracker.Listener() {
            @Override public void onFace(float nx, float ny) { handleFace(nx, ny); }
            @Override public void onLost() {}
            @Override public void onError(final String msg) {
                App.diag(OverlayService.this, "face", "error " + msg);
                App.prefs(OverlayService.this).edit().putBoolean("faceTrack", false).apply();
                main.post(new Runnable() {
                    @Override public void run() {
                        try { Toast.makeText(OverlayService.this, msg, Toast.LENGTH_LONG).show(); }
                        catch (Throwable ignored) {}
                    }
                });
                if (faceTracker != null) { faceTracker.stop(); faceTracker = null; }
            }
        });
    }

    /** 开/关 Shizuku 原始触摸。 */
    private void updateRawTouch() {
        boolean want = App.flag(this, "rawTouch", false);
        App.diag(this, "raw", "update want=" + want + " " + ShizukuRawTouch.readyDetail());
        if (!want || !ShizukuRawTouch.ready()) {
            if (rawTouch != null) {
                rawTouch.stop();
                rawTouch = null;
                App.diag(this, "raw", "stopped");
            }
            return;
        }
        if (rawTouch != null && rawTouch.isRunning()) return;
        rawTouch = new ShizukuRawTouch();
        rawTouch.start(this, new ShizukuRawTouch.Listener() {
            @Override public void onTouch(float sx, float sy, boolean down) {
                handleRawTouch(sx, sy, down);
            }
            @Override public void onError(final String msg) {
                App.diag(OverlayService.this, "raw", "error " + msg + " (keep pref, will retry)");
                main.post(new Runnable() {
                    @Override public void run() {
                        if (System.currentTimeMillis() - lastRawToast > 30000) {
                            lastRawToast = System.currentTimeMillis();
                            try { Toast.makeText(OverlayService.this, msg, Toast.LENGTH_SHORT).show(); }
                            catch (Throwable ignored) {}
                        }
                    }
                });
                if (rawTouch != null) { rawTouch.stop(); rawTouch = null; }
            }
        });
    }

    private void handleRawTouch(float sx, float sy, boolean down) {
        if (pet == null || lpPet == null || hidden || !pageReady) return;
        if (!App.flag(this, "follow", true)) return;
        if (!App.flag(this, "rawTouch", false)) return;
        long now = System.currentTimeMillis();
        if (!down && now - lastRawAt < 50) return;
        lastRawAt = now;
        float[] n = gazeOf(sx, sy);
        if (n == null) return;
        if (rawApplied < 6) {
            rawApplied++;
            App.diag(this, "raw", "apply nx=" + round(n[0]) + " ny=" + round(n[1]) + " down=" + down);
        }
        postGaze(n[0], n[1]);
        if (down && !lastRawDown) js("Pet.press()");
        lastRawDown = down;
    }

    private void handleFace(float nx, float ny) {
        if (pet == null || hidden || !pageReady) return;
        if (!App.flag(this, "faceTrack", false)) return;
        if (!App.flag(this, "follow", true)) return;
        long now = System.currentTimeMillis();
        if (now - lastGlobalAt < 33) return;
        lastGlobalAt = now;
        js("Pet.face(" + round(nx) + "," + round(ny) + ")");
    }

    /** 把屏幕坐标换算成桌宠的 -1..1 视线坐标。 */
    private long lastDropLog = 0L;

    private void dropReason(String why) {
        long now = System.currentTimeMillis();
        if (now - lastDropLog > 5000) {
            lastDropLog = now;
            App.diag(this, "gaze", "dropped: " + why + " pageReady=" + pageReady
                    + " hidden=" + hidden);
        }
    }

    private void handleGlobalTouch(float x, float y, int action) {
        if (pet == null || lpPet == null) { dropReason("no pet"); return; }
        if (hidden) { dropReason("hidden"); return; }
        if (!pageReady) { dropReason("page not ready"); return; }
        if (!App.flag(this, "globalFollow", true)) { dropReason("globalFollow off"); return; }
        if (!App.flag(this, "follow", true)) { dropReason("follow off"); return; }
        long now = System.currentTimeMillis();
        if (now - lastGlobalAt < 50) return;
        lastGlobalAt = now;
        float[] n = gazeOf(x, y);
        if (n == null) return;
        float nx = n[0], ny = n[1];
        if (System.currentTimeMillis() - lastTouchLog > 1500) {
            lastTouchLog = System.currentTimeMillis();
            App.diag(this, "gaze", "tap=" + Math.round(x) + "," + Math.round(y)
                    + " -> " + round(nx) + "," + round(ny));
        }
        postGaze(nx, ny);
        if (action == android.view.MotionEvent.ACTION_DOWN) js("Pet.press()");
    }

    private int rotationNow() {
        try {
            return wm.getDefaultDisplay().getRotation();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 屏幕坐标 -> 桌宠视线坐标（-1..1，+y 向下）。 */
    // 视线更新做合并：每 30ms 最多发一次 JS，避免高频触摸把 WebView 打满
    private float pendingNx, pendingNy;
    private boolean pendingGaze, gazePosted;
    private final Runnable gazeFlush = new Runnable() {
        @Override public void run() {
            gazePosted = false;
            if (!pendingGaze) return;
            pendingGaze = false;
            js("Pet.look(" + round(pendingNx) + "," + round(pendingNy) + ")");
        }
    };

    private void postGaze(float nx, float ny) {
        pendingNx = nx;
        pendingNy = ny;
        pendingGaze = true;
        if (!gazePosted) {
            gazePosted = true;
            main.postDelayed(gazeFlush, 50);
        }
    }

    private float[] gazeOf(float x, float y) {
        if (lpPet == null) return null;
        float sw0 = screenW(), sh0 = screenH();
        if (x < 0 || y < 0 || x > sw0 || y > sh0) {
            // 横屏时部分机型/无障碍事件仍给「自然方向（竖屏）」坐标，转一下
            int rot = rotationNow();
            float nw = Math.min(sw0, sh0), nh = Math.max(sw0, sh0);
            float dx = x, dy = y;
            if (rot == 1) {
                dx = (nh - y) * (sw0 / nh);
                dy = x * (sh0 / nw);
            } else if (rot == 3) {
                dx = y * (sw0 / nh);
                dy = (nw - x) * (sh0 / nw);
            }
            if (System.currentTimeMillis() - lastCorrectionLog > 3000) {
                lastCorrectionLog = System.currentTimeMillis();
                App.diag(this, "gaze", "out-of-screen click " + Math.round(x) + "," + Math.round(y)
                        + " screen=" + Math.round(sw0) + "x" + Math.round(sh0)
                        + " rot=" + rot + " -> " + Math.round(dx) + "," + Math.round(dy));
            }
            x = dx;
            y = dy;
            if (x < 0) x = 0; else if (x > sw0) x = sw0;
            if (y < 0) y = 0; else if (y > sh0) y = sh0;
        }
        float cx = lpPet.x + lpPet.width / 2f;
        float cy = lpPet.y + lpPet.height / 2f;
        float sw = screenW(), sh = screenH();
        // 左右/上下分别用「到该侧屏幕边缘的距离」做分母，保证两边都能看到 ±1，
        // 否则桌宠停在角落时只能往一个方向看。
        float dnLeft = Math.max(cx, sw * 0.25f);
        float dnRight = Math.max(sw - cx, sw * 0.25f);
        float dnTop = Math.max(cy, sh * 0.25f);
        float dnBottom = Math.max(sh - cy, sh * 0.25f);
        float nx = (x - cx) / (x < cx ? dnLeft : dnRight);
        float ny = (y - cy) / (y < cy ? dnTop : dnBottom);
        if (nx < -1f) nx = -1f; else if (nx > 1f) nx = 1f;
        if (ny < -1f) ny = -1f; else if (ny > 1f) ny = 1f;
        nx *= 1.15f;
        ny *= 1.15f;
        if (nx < -1f) nx = -1f; else if (nx > 1f) nx = 1f;
        if (ny < -1f) ny = -1f; else if (ny > 1f) ny = 1f;
        return new float[]{nx, ny};
    }

    /** 无障碍滚动事件：划屏幕时让猫爪/身体跟着动。 */
    public static void onScroll(int dx, int dy, int x, int y) {
        OverlayService s = instance;
        if (s == null) return;
        s.handleScroll(dx, dy, x, y);
    }

    private void handleScroll(int dx, int dy, int x, int y) {
        if (pet == null || lpPet == null || hidden || !pageReady) return;
        if (!App.flag(this, "follow", true)) return;
        if (dx == 0 && dy == 0) return;
        float nx = 0, ny = 0;
        if (x >= 0 && y >= 0) {
            float[] n = gazeOf(x, y);
            if (n != null) { nx = n[0]; ny = n[1]; }
        }
        js("Pet.scroll(" + dx + "," + dy + "," + round(nx) + "," + round(ny) + ")");
    }

    private static String round(float v) {
        return String.format(java.util.Locale.US, "%.3f", v);
    }

    private void js(final String code) {
        if (pet == null) return;
        if (!pageReady && !code.startsWith("Pet.look")) return;
        main.post(new Runnable() {
            @Override public void run() {
                try { pet.evaluateJavascript(code, null); } catch (Throwable ignored) {}
            }
        });
    }

    /* ------------------------------------------------------------------ */
    /* 面板                                                                */
    /* ------------------------------------------------------------------ */

    /* ---------------- 设置页（悬浮窗） ---------------- */
    private WebView settingsWin;
    private WindowManager.LayoutParams lpSettings;

    public void openSettings() {
        main.post(new Runnable() { @Override public void run() {
            if (settingsWin != null) { closeSettings(); return; }
            int w = Math.min(Math.round(screenW() * 0.88f), dp(760));
            int h = Math.min(Math.round(screenH() * 0.70f), dp(820));
            settingsWm = pickOverlayWm();
            lpSettings = new WindowManager.LayoutParams(w, h, overlayType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lpSettings.gravity = Gravity.CENTER;
            try {
                settingsWin = WebViews.create(OverlayService.this, new SettingsApi(), "Android");
                settingsWin.loadUrl(AssetServer.ORIGIN + "/home.html?overlay=1");
                settingsWm.addView(settingsWin, lpSettings);
                App.diag(OverlayService.this, "svc", "settings overlay added " + w + "x" + h);
            } catch (Throwable t) {
                App.diag(OverlayService.this, "svc", "settings overlay fail " + t);
                settingsWin = null;
            }
        }});
    }

    private void closeSettings() {
        main.post(new Runnable() { @Override public void run() {
            if (settingsWin == null) return;
            try { settingsWm.removeView(settingsWin); } catch (Throwable ignored) {}
            settingsWin.destroy();
            settingsWin = null;
        }});
    }

    private void moveSettings(int dx, int dy) {
        if (lpSettings == null) return;
        lpSettings.x += dx;
        lpSettings.y += dy;
        try { settingsWm.updateViewLayout(settingsWin, lpSettings); } catch (Throwable ignored) {}
    }

    private void reapplySettings() {
        if (pet != null && lpPet != null) {
            lpPet.flags = baseFlags();
            try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
            if (!hidden) pet.setAlpha(petAlpha());
        }
        applySize();
    }

    private void resizeSettings(String edge, int dx, int dy) {
        if (lpSettings == null || settingsWin == null) return;
        int minW = dp(280), minH = dp(320);
        int w = lpSettings.width, h = lpSettings.height;
        if (edge == null) edge = "br";
        if (edge.contains("r")) w += dx;
        if (edge.contains("l")) { w -= dx; lpSettings.x += dx; }
        if (edge.contains("b")) h += dy;
        if (edge.contains("t")) { h -= dy; lpSettings.y += dy; }
        if (w < minW) { if (edge.contains("l")) lpSettings.x -= (minW - w); w = minW; }
        if (h < minH) { if (edge.contains("t")) lpSettings.y -= (minH - h); h = minH; }
        lpSettings.width = w;
        lpSettings.height = h;
        try { settingsWm.updateViewLayout(settingsWin, lpSettings); } catch (Throwable ignored) {}
    }

    private String settingsStateJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("models", ModelStore.allJson(this));
            o.put("selected", App.modelId(this));
            JSONObject p = new JSONObject();
            p.put("scale", (double) App.scale(this));
            p.put("alpha", (double) App.alpha(this));
            p.put("follow", App.flag(this, "follow", true));
            p.put("mirror", App.flag(this, "mirror", false));
            p.put("autoIdle", App.flag(this, "autoIdle", false));
            p.put("tapReact", App.flag(this, "tapReact", true));
            p.put("faceTrack", App.flag(this, "faceTrack", false));
            p.put("faceMirrorH", App.flag(this, "faceMirrorH", true));
            p.put("faceMirrorV", App.flag(this, "faceMirrorV", false));
            p.put("passthrough", App.flag(this, "passthrough", false));
            p.put("lock", App.flag(this, "lock", false));
            p.put("globalFollow", App.flag(this, "globalFollow", true));
            p.put("rawTouch", App.flag(this, "rawTouch", false));
            p.put("passFade", App.flag(this, "passFade", false));
            p.put("perfMode", App.flag(this, "perfMode", false));
            o.put("prefs", p);
            o.put("a11y", App.a11yEnabled(this));
            o.put("a11yConnected", TouchAccessibilityService.isConnected());
            o.put("shizuku", ShizukuRawTouch.ready());
            o.put("running", running);
            o.put("canOverlay", android.provider.Settings.canDrawOverlays(this));
            o.put("version", App.VERSION);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    public class SettingsApi {
        @JavascriptInterface public String state() { return settingsStateJson(); }
        @JavascriptInterface public void closeSettings() { OverlayService.this.closeSettings(); }
        @JavascriptInterface public void moveBy(double dx, double dy) {
            moveSettings((int) Math.round(dx), (int) Math.round(dy));
        }
        @JavascriptInterface public void resizeBy(String edge, double dx, double dy) {
            resizeSettings(edge, (int) Math.round(dx), (int) Math.round(dy));
        }
        @JavascriptInterface public void log(String m) { }
        @JavascriptInterface public void diagNow() { App.flushNow(OverlayService.this); }
        @JavascriptInterface public void panel() { openPanel(); }
        @JavascriptInterface public void stop() { shutdown(); }
        @JavascriptInterface public void start() {
            main.post(new Runnable() { @Override public void run() {
                Intent i = new Intent(OverlayService.this, OverlayService.class).setAction("start");
                startService(i);
            }});
        }
        @JavascriptInterface public void select(String id) {
            if (ModelStore.get(OverlayService.this, id) == null) return;
            App.prefs(OverlayService.this).edit().putString("model", id).apply();
            main.post(new Runnable() { @Override public void run() {
                startService(new Intent(OverlayService.this, OverlayService.class).setAction("apply"));
            }});
        }
        @JavascriptInterface public void setNum(String key, double v) {
            android.content.SharedPreferences.Editor e = App.prefs(OverlayService.this).edit();
            if ("scale".equals(key)) e.putFloat("scale", (float) Math.max(0.3, Math.min(2.2, v)));
            else if ("alpha".equals(key)) e.putFloat("alpha", (float) Math.max(0.15, Math.min(1.0, v)));
            e.apply();
            main.post(new Runnable() { @Override public void run() { applySize(); } });
        }
        @JavascriptInterface public void setFlag(String key, boolean v) {
            App.prefs(OverlayService.this).edit().putBoolean(key, v).apply();
            if ("faceTrack".equals(key) || "rawTouch".equals(key)) {
                try {
                    Intent i = new Intent(OverlayService.this, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if ("faceTrack".equals(key)) i.putExtra("requestCamera", true);
                    else if (v) i.putExtra("requestShizuku", true);
                    startActivity(i);
                } catch (Throwable ignored) {}
                return;
            }
            main.post(new Runnable() { @Override public void run() { reapplySettings(); } });
        }
        @JavascriptInterface public void deleteModel(String id) {
            ModelStore.deleteImported(OverlayService.this, id);
            if (id != null && id.equals(App.modelId(OverlayService.this))) {
                App.prefs(OverlayService.this).edit().remove("model").apply();
                if (ModelStore.ensureFallback(OverlayService.this) == null) shutdown();
                else switchModel(App.modelId(OverlayService.this));
            }
        }
        @JavascriptInterface public void importModel() {
            try {
                Intent i = new Intent(OverlayService.this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                i.putExtra("openImport", true);
                startActivity(i);
            } catch (Throwable ignored) {}
        }
        @JavascriptInterface public void overlaySettings() {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Throwable ignored) {}
        }
        @JavascriptInterface public void a11y() {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Throwable ignored) {}
        }
        @JavascriptInterface public void reset() {
            App.prefs(OverlayService.this).edit().clear().apply();
            main.post(new Runnable() { @Override public void run() { reapplySettings(); } });
        }
    }

    private void openPanel() {
        main.post(new Runnable() {
            @Override public void run() {
                if (panel != null) {
                    App.diag(OverlayService.this, "svc", "panel toggle->close");
                    closePanel();
                    return;
                }
                App.diag(OverlayService.this, "svc", "panel opening");
                boolean land = screenW() > screenH();
                int w = land ? Math.min(Math.round(screenW() * 0.82f), dp(980))
                             : Math.min(screenW() - dp(20), dp(580));
                // 竖屏时面板不要太高，避免挡住桌宠（约 52% 屏高，最高 560dp）
                int h = land ? Math.min(Math.round(screenH() * 0.92f), dp(640))
                             : Math.min(Math.round(screenH() * 0.52f), dp(560));
                panelWm = pickOverlayWm();
                lpPanel = new WindowManager.LayoutParams(w, h, overlayType,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                        PixelFormat.TRANSLUCENT);
                lpPanel.gravity = Gravity.CENTER;
                panel = WebViews.create(OverlayService.this, new PanelApi(), "Android");
                panel.loadUrl(AssetServer.ORIGIN + "/panel.html");
                panelBox = new android.widget.FrameLayout(OverlayService.this);
                panelBox.addView(panel, new android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
                addPanelHandles();
                try {
                    panelWm.addView(panelBox, lpPanel);
                    App.diag(OverlayService.this, "svc", "panel added");
                } catch (Throwable t) {
                    App.diag(OverlayService.this, "svc", "panel fail " + t);
                    panel = null;
                }
            }
        });
    }

    /** 面板原生的拖动条与四角手柄（不走 WebView 桥，避免桥接异常闪退）。 */
    private void addPanelHandles() {
        if (panelBox == null) return;
        // 顶部拖动条
        android.view.View bar = new android.view.View(this);
        android.widget.FrameLayout.LayoutParams blp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, dp(44), Gravity.TOP);
        blp.rightMargin = dp(70);   // 右侧留给页面自己的关闭按钮
        panelBox.addView(bar, blp);
        bar.setOnTouchListener(new android.view.View.OnTouchListener() {
            float lx, ly;
            @Override public boolean onTouch(android.view.View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: lx = e.getRawX(); ly = e.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        if (lpPanel != null) {
                            lpPanel.x += Math.round(e.getRawX() - lx);
                            lpPanel.y += Math.round(e.getRawY() - ly);
                            lx = e.getRawX(); ly = e.getRawY();
                            try { panelWm.updateViewLayout(panelBox, lpPanel); } catch (Throwable ignored) {}
                        }
                        return true;
                }
                return false;
            }
        });
        // 四角缩放手柄
        addCornerHandle(Gravity.TOP | Gravity.LEFT, "tl");
        addCornerHandle(Gravity.TOP | Gravity.RIGHT, "tr");
        addCornerHandle(Gravity.BOTTOM | Gravity.LEFT, "bl");
        addCornerHandle(Gravity.BOTTOM | Gravity.RIGHT, "br");
    }

    private void addCornerHandle(int gravity, final String edge) {
        android.view.View g = new android.view.View(this);
        // 手柄透明但可触摸：看不见，仍可拖角改大小
        g.setBackground(null);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(dp(22), dp(22), gravity);
        lp.setMargins(0, 0, 0, 0);
        panelBox.addView(g, lp);
        g.setOnTouchListener(new android.view.View.OnTouchListener() {
            float lx, ly;
            @Override public boolean onTouch(android.view.View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: lx = e.getRawX(); ly = e.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (lpPanel == null) return true;
                        int dx = Math.round(e.getRawX() - lx), dy = Math.round(e.getRawY() - ly);
                        lx = e.getRawX(); ly = e.getRawY();
                        int minW = dp(280), minH = dp(300);
                        int w = lpPanel.width, h = lpPanel.height;
                        if (edge.contains("r")) w += dx;
                        if (edge.contains("l")) { w -= dx; lpPanel.x += dx; }
                        if (edge.contains("b")) h += dy;
                        if (edge.contains("t")) { h -= dy; lpPanel.y += dy; }
                        if (w < minW) { if (edge.contains("l")) lpPanel.x -= (minW - w); w = minW; }
                        if (h < minH) { if (edge.contains("t")) lpPanel.y -= (minH - h); h = minH; }
                        lpPanel.width = w; lpPanel.height = h;
                        try { panelWm.updateViewLayout(panelBox, lpPanel); } catch (Throwable ignored) {}
                        return true;
                    }
                }
                return false;
            }
        });
    }

    private void closePanel() {
        main.post(new Runnable() {
            @Override public void run() {
                if (panel == null) return;
                App.diag(OverlayService.this, "svc", "panel closed");
                try { panelWm.removeView(panelBox != null ? panelBox : panel); } catch (Throwable ignored) {}
                panel.destroy();
                panel = null;
                panelBox = null;
            }
        });
    }

    private void switchModel(final String id) {
        App.prefs(this).edit().putString("model", id).apply();
        loadedModel = id;
        loadExprPrefs();
        modelJson = buildModelJson();
        pageReady = false;
        main.post(new Runnable() {
            @Override public void run() {
                if (pet != null) pet.loadUrl(AssetServer.ORIGIN + "/pet.html?r=" + System.currentTimeMillis());
                else ensurePet();
            }
        });
        closePanel();
    }

    private String buildModelJson() {
        JSONObject m = ModelStore.ensureFallback(this);
        if (m == null) return "{}";
        try {
            m.put("scale", (double) App.scale(this));
            m.put("alpha", (double) App.alpha(this));
            m.put("follow", App.flag(this, "follow", true));
            m.put("mirror", App.flag(this, "mirror", false));
            m.put("autoIdle", App.flag(this, "autoIdle", false));
            m.put("tapReact", App.flag(this, "tapReact", true));
            m.put("passthrough", App.flag(this, "passthrough", false));
            if (App.flag(this, "perfMode", false)) {
                // 性能模式只降帧率、关物理，不牺牲清晰度
                m.put("fps", 24);
                m.put("res", 2);
                m.put("noPhysics", true);
            }
        } catch (Throwable t) {
            App.diag(this, "model", "build json fail " + t);
        }
        return m.toString();
    }

    /* ------------------------------------------------------------------ */
    /* JS 桥                                                               */
    /* ------------------------------------------------------------------ */

    public class PetApi {
        @JavascriptInterface public String model() { return modelJson; }

        @JavascriptInterface public void ready() {
            pageReady = true;
            App.diag(OverlayService.this, "pet", "ready");
            restoreExpressions();
            try {
                JSONArray eff = loadEffects();
                for (int i = 0; i < eff.length(); i++) {
                    String f = eff.optString(i, "");
                    if (!f.isEmpty()) js("Pet.setEffect(" + JSONObject.quote(f) + ",true)");
                }
            } catch (Throwable t) { App.diag(OverlayService.this, "panel", "restore motion fail " + t); }
        }

        @JavascriptInterface public void aspect(double a) {
            if (a < 0.2 || a > 2.2) return;
            aspect = (float) a;
            main.post(new Runnable() { @Override public void run() { applySize(); } });
        }

        @JavascriptInterface public void log(String msg) {
            App.diag(OverlayService.this, "pet", msg);
        }

        @JavascriptInterface public void openPanel() { OverlayService.this.openPanel(); }

        @JavascriptInterface public void openSettings() {
            Intent i = new Intent(OverlayService.this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        }
    }

    public class PanelApi {
        @JavascriptInterface public String state() {
            try {
                JSONObject o = new JSONObject();
                o.put("models", ModelStore.allJson(OverlayService.this));
                o.put("selected", App.modelId(OverlayService.this));
                JSONObject p = new JSONObject();
                p.put("scale", (double) App.scale(OverlayService.this));
                p.put("alpha", (double) App.alpha(OverlayService.this));
                p.put("follow", App.flag(OverlayService.this, "follow", true));
                p.put("mirror", App.flag(OverlayService.this, "mirror", false));
                p.put("autoIdle", App.flag(OverlayService.this, "autoIdle", false));
                p.put("tapReact", App.flag(OverlayService.this, "tapReact", true));
                p.put("faceTrack", App.flag(OverlayService.this, "faceTrack", false));
                p.put("faceMirrorH", App.flag(OverlayService.this, "faceMirrorH", true));
                p.put("faceMirrorV", App.flag(OverlayService.this, "faceMirrorV", false));
                p.put("rawTouch", App.flag(OverlayService.this, "rawTouch", false));
                o.put("shizuku", ShizukuRawTouch.ready());
                p.put("passthrough", App.flag(OverlayService.this, "passthrough", false));
                o.put("prefs", p);
                o.put("hidden", hidden);
                o.put("a11y", App.a11yEnabled(OverlayService.this));
                int nightMode = OverlayService.this.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK;
                o.put("dark", nightMode == Configuration.UI_MODE_NIGHT_YES);
                return o.toString();
            } catch (Throwable t) {
                return "{}";
            }
        }

        @JavascriptInterface public boolean toggleExpr(String file) {
            if (file == null || file.isEmpty()) return false;
            boolean on;
            synchronized (activeExpr) {
                if (activeExpr.contains(file)) { activeExpr.remove(file); on = false; }
                else {
                    /* 表情单选：开一个就把前面的收掉 */
                    activeExpr.clear();
                    activeExpr.add(file);
                    on = true;
                }
            }
            js("Pet.toggleExpression(" + JSONObject.quote(file) + ")");
            saveExprPrefs();
            App.diag(OverlayService.this, "panel", "toggle expr " + file + " -> " + on);
            return on;
        }

        @JavascriptInterface public String activeMotion() { return loadMotion(); }

        @JavascriptInterface public void moveBy(double dx, double dy) {
            if (lpPanel == null || panel == null) return;
            lpPanel.x += (int) Math.round(dx);
            lpPanel.y += (int) Math.round(dy);
            try { panelWm.updateViewLayout(panel, lpPanel); } catch (Throwable ignored) {}
        }

        @JavascriptInterface public void resizeBy(String edge, double ddx, double ddy) {
            if (lpPanel == null || panel == null) return;
            int dx = (int) Math.round(ddx), dy = (int) Math.round(ddy);
            int minW = dp(280), minH = dp(300);
            int w = lpPanel.width, h = lpPanel.height;
            if (edge == null) edge = "br";
            if (edge.contains("r")) w += dx;
            if (edge.contains("l")) { w -= dx; lpPanel.x += dx; }
            if (edge.contains("b")) h += dy;
            if (edge.contains("t")) { h -= dy; lpPanel.y += dy; }
            if (w < minW) { if (edge.contains("l")) lpPanel.x -= (minW - w); w = minW; }
            if (h < minH) { if (edge.contains("t")) lpPanel.y -= (minH - h); h = minH; }
            lpPanel.width = w;
            lpPanel.height = h;
            try { panelWm.updateViewLayout(panel, lpPanel); } catch (Throwable ignored) {}
        }


        @JavascriptInterface public void deleteModel(String id) {
            ModelStore.deleteImported(OverlayService.this, id);
            App.diag(OverlayService.this, "model", "deleted " + id);
            if (id != null && id.equals(App.modelId(OverlayService.this))) {
                App.prefs(OverlayService.this).edit().remove("model").apply();
                main.post(new Runnable() { @Override public void run() {
                    if (ModelStore.ensureFallback(OverlayService.this) == null) {
                        Toast.makeText(OverlayService.this, "模型已删除，请先导入一个模型",
                                Toast.LENGTH_LONG).show();
                        shutdown();
                    } else {
                        switchModel(App.modelId(OverlayService.this));
                    }
                }});
            }
        }

        /**
         * 动作效果：按住 = 开、松手 = 关（跟电脑端按住键一样）。
         * persist 只有「长按钉住」时才为 true —— 那才写进偏好，普通按住不落盘，
         * 免得每按一下都 commit 一次。
         */
        @JavascriptInterface public boolean toggleEffect(String file, boolean on, boolean persist, boolean oneShot) {
            boolean hold = true;
            try {
                JSONObject m = ModelStore.ensureFallback(OverlayService.this);
                JSONArray ms = m == null ? null : m.optJSONArray("motions");
                if (ms != null) {
                    for (int i = 0; i < ms.length(); i++) {
                        JSONObject o = ms.optJSONObject(i);
                        if (o != null && file.equals(o.optString("file"))) {
                            hold = o.optBoolean("hold", false);
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            js("Pet.setEffect(" + JSONObject.quote(file) + "," + on + (oneShot ? ",true" : "") + ")");
            if (!hold) return false;          // 动画类：播一遍就好，不记录、不常亮
            if (!persist) return on;
            JSONArray cur = loadEffects();
            JSONArray out = new JSONArray();
            for (int i = 0; i < cur.length(); i++) {
                String v = cur.optString(i, "");
                if (!v.isEmpty() && !v.equals(file)) out.put(v);
            }
            if (on) out.put(file);
            saveEffects(out);
            return on;
        }

        @JavascriptInterface public String activeEffects() { return loadMotion(); }

        @JavascriptInterface public String activeEffect() {
            JSONArray a = loadEffects();
            return a.length() > 0 ? a.optString(0, "") : "";
        }

        @JavascriptInterface public String activeExprs() {
            JSONArray a = new JSONArray();
            synchronized (activeExpr) { for (String s : activeExpr) a.put(s); }
            return a.toString();
        }

        @JavascriptInterface public void resetAll() {
            synchronized (activeExpr) { activeExpr.clear(); }
            saveExprPrefs();
            saveEffects(new JSONArray());
            js("Pet.resetAll()");
            App.diag(OverlayService.this, "panel", "reset all (model " + loadedModel + ")");
        }

        @JavascriptInterface public void play(String kind, String file, String group, int index) {
            String code;
            if ("motion".equals(kind)) {
                code = "Pet.playMotion(" + JSONObject.quote(file) + "," + JSONObject.quote(group) + "," + index + ")";
            } else {
                code = "Pet.playExpression(" + JSONObject.quote(file) + ")";
            }
            js(code);
            if ("motion".equals(kind)) saveMotion(file);
        }

        @JavascriptInterface public void set(String key, String value) {
            try {
                android.content.SharedPreferences.Editor e = App.prefs(OverlayService.this).edit();
                if ("scale".equals(key)) {
                    float v = Float.parseFloat(value);
                    e.putFloat("scale", v).apply();
                    main.post(new Runnable() { @Override public void run() { applySize(); } });
                } else if ("alpha".equals(key)) {
                    float v = Float.parseFloat(value);
                    e.putFloat("alpha", v).apply();
                    if (pet != null && !hidden) pet.setAlpha(petAlpha());
                } else if ("follow".equals(key) || "mirror".equals(key)
                        || "autoIdle".equals(key) || "passthrough".equals(key)
                        || "lock".equals(key) || "globalFollow".equals(key)
                        || "tapReact".equals(key) || "faceTrack".equals(key)
                        || "faceMirrorH".equals(key) || "faceMirrorV".equals(key)
                        || "rawTouch".equals(key) || "passFade".equals(key)
                        || "perfMode".equals(key)) {
                    e.putBoolean(key, Boolean.parseBoolean(value)).apply();
                    boolean v = Boolean.parseBoolean(value);
                    if ("mirror".equals(key)) js("Pet.setMirror(" + v + ")");
                    else if ("follow".equals(key)) js("Pet.setFollow(" + v + ")");
                    else if ("autoIdle".equals(key)) js("Pet.setAutoIdle(" + v + ")");
                    else if ("faceTrack".equals(key)) {
                        main.post(new Runnable() { @Override public void run() {
                            if (v && checkSelfPermission(android.Manifest.permission.CAMERA)
                                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                App.prefs(OverlayService.this).edit()
                                        .putBoolean("faceTrack", false).apply();
                                try {
                                    Intent i = new Intent(OverlayService.this, MainActivity.class);
                                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    i.putExtra("requestCamera", true);
                                    startActivity(i);
                                } catch (Throwable ignored) {}
                            } else {
                                updateFaceTracking();
            updateRawTouch();
                            }
                        }});
                    }
                    else if ("faceMirrorH".equals(key)) {
                        if (faceTracker != null) faceTracker.setMirrorH(v);
                    }
                    else if ("faceMirrorV".equals(key)) {
                        if (faceTracker != null) faceTracker.setMirrorV(v);
                    }
                    else if ("rawTouch".equals(key)) {
                        main.post(new Runnable() { @Override public void run() {
                            if (v && !ShizukuRawTouch.ready()) {
                                App.prefs(OverlayService.this).edit()
                                        .putBoolean("rawTouch", false).apply();
                                try {
                                    Intent i = new Intent(OverlayService.this, MainActivity.class);
                                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    i.putExtra("requestShizuku", true);
                                    startActivity(i);
                                } catch (Throwable ignored) {}
                            } else {
                                updateRawTouch();
                            }
                        }});
                    }
                    else if ("globalFollow".equals(key)) {
                        if (v && !App.a11yEnabled(OverlayService.this)) {
                            main.post(new Runnable() { @Override public void run() {
                                try {
                                    Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    startActivity(i);
                                } catch (Throwable ignored) {}
                            }});
                        }
                    }
                    else if ("perfMode".equals(key)) {
                        main.post(new Runnable() { @Override public void run() {
                            modelJson = buildModelJson();
                            pageReady = false;
                            if (pet != null) pet.loadUrl(AssetServer.ORIGIN + "/pet.html?r="
                                    + System.currentTimeMillis());
                        }});
                    }
                    else if ("passFade".equals(key)) {
                        main.post(new Runnable() { @Override public void run() {
                            if (pet != null && !hidden) pet.setAlpha(petAlpha());
                        }});
                    }
                    else if ("passthrough".equals(key)) {
                        main.post(new Runnable() { @Override public void run() {
                            if (v && TouchAccessibilityService.instance == null) {
                                try {
                                    Toast.makeText(OverlayService.this,
                                            "开启无障碍服务可避免系统把穿透的桌宠压暗",
                                            Toast.LENGTH_LONG).show();
                                } catch (Throwable ignored) {}
                            }
                            if (lpPet != null && pet != null) {
                                lpPet.flags = baseFlags();
                                lpPet.alpha = 1f;
                                try { petWm.updateViewLayout(pet, lpPet); } catch (Throwable ignored) {}
                                pet.setAlpha(petAlpha());
                                pet.invalidate();
                                App.diag(OverlayService.this, "svc", "passthrough=" + v
                                        + " alpha=" + App.alpha(OverlayService.this));
                                                }
                        }});
                    }
                }
            } catch (Throwable t) {
                App.diag(OverlayService.this, "panel", "set fail " + t);
            }
        }

        @JavascriptInterface public void action(String what) {
            if ("close".equals(what)) closePanel();
            else if ("hide".equals(what)) setHidden(true);
            else if ("show".equals(what)) setHidden(false);
            else if ("exit".equals(what)) shutdown();
            else if ("settings".equals(what)) {
                openSettings();     // 悬浮窗形式的设置页
            } else if (what != null && what.startsWith("model:")) {
                switchModel(what.substring(6));
            } else if ("a11y".equals(what)) {
                try {
                    Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Throwable ignored) {}
            } else if ("reset".equals(what)) {
                synchronized (activeExpr) { activeExpr.clear(); }
                saveExprPrefs();
                js("Pet.clearExpressions()");
            } else if ("reload".equals(what)) {
                modelJson = buildModelJson();
                pageReady = false;
                if (pet != null) pet.loadUrl(AssetServer.ORIGIN + "/pet.html?r=" + System.currentTimeMillis());
            }
        }

        @JavascriptInterface public void log(String msg) {
            App.diag(OverlayService.this, "panel", msg);
        }

        @JavascriptInterface public void toast(final String msg) {
            main.post(new Runnable() {
                @Override public void run() {
                    try { Toast.makeText(OverlayService.this, msg, Toast.LENGTH_SHORT).show(); }
                    catch (Throwable ignored) {}
                }
            });
        }
    }

    /* ------------------------------------------------------------------ */
    /* 通知 / 生命周期                                                     */
    /* ------------------------------------------------------------------ */

    private void startForegroundCompat() {
        Notification n = buildNotification();
        try {
            startForeground(App.NOTIF_ID, n);
        } catch (Throwable t) {
            App.diag(this, "svc", "startForeground fail: " + t);
        }
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(App.CHANNEL_ID, "桌宠服务",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("BongoCat 桌宠正在运行");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int flags = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, App.CHANNEL_ID)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.bongo_launcher)
                .setContentTitle("BongoCat 手机版")
                .setContentText(hidden ? "桌宠已隐藏，点通知栏恢复" : "桌宠正在桌面上卖萌")
                .setOngoing(true)
                .setContentIntent(pi)
                .setShowWhen(false);
        b.addAction(new Notification.Action.Builder(0, "面板",
                PendingIntent.getService(this, 1, new Intent(this, OverlayService.class)
                        .setAction("panel"), flags)).build());
        b.addAction(new Notification.Action.Builder(0, hidden ? "显示" : "隐藏",
                PendingIntent.getService(this, 2, new Intent(this, OverlayService.class)
                        .setAction("toggle"), flags)).build());
        b.addAction(new Notification.Action.Builder(0, moveMode ? "移动中…" : "移动",
                PendingIntent.getService(this, 4, new Intent(this, OverlayService.class)
                        .setAction("move"), flags)).build());
        b.addAction(new Notification.Action.Builder(0, "关闭",
                PendingIntent.getService(this, 3, new Intent(this, OverlayService.class)
                        .setAction("stop"), flags)).build());
        return b.build();
    }

    private void notifyA11yLost() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel("a11y_fix", "无障碍修复提示",
                        NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 9, i, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "a11y_fix")
                    : new Notification.Builder(this);
            b.setSmallIcon(R.drawable.bongo_launcher)
                    .setContentTitle("全局视线跟随掉线了")
                    .setContentText("点这里去无障碍设置，把「BongoCat 全局视线跟随」关掉再打开")
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(9001, b.build());
        } catch (Throwable t) {
            App.diag(this, "gaze", "a11y notify fail " + t);
        }
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(App.NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {}
    }

    private void shutdown() {
        if (shuttingDown) return;
        if (faceTracker != null) { faceTracker.stop(); faceTracker = null; }
        shuttingDown = true;
        App.diag(this, "svc", "shutdown");
        closePanel();
        main.post(new Runnable() {
            @Override public void run() {
                if (pet != null) {
                    try { petWm.removeView(pet); } catch (Throwable ignored) {}
                    pet.destroySelf();
                    pet = null;
                }
            }
        });
        running = false;
        try { stopForeground(true); } catch (Throwable ignored) {}
        stopSelf();
    }

    @Override public void onDestroy() {
        super.onDestroy();
        running = false;
        if (instance == this) instance = null;
        main.removeCallbacks(shizukuWatchdog);
        if (faceTracker != null) { faceTracker.stop(); faceTracker = null; }
        if (pet != null) {
            try { petWm.removeView(pet); } catch (Throwable ignored) {}
            pet.destroySelf();
            pet = null;
        }
        if (panel != null) {
            try { panelWm.removeView(panel); } catch (Throwable ignored) {}
            panel.destroy();
            panel = null;
        }
        App.flushNow(this);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

}
