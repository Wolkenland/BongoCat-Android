package com.bongocat.mobile;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

/** 设置页：模型库 / 桌宠参数 / 启动停止 / 导入模型。界面本体是 Assets 里的 home.html。 */
public class MainActivity extends Activity {
    private static final int REQ_OVERLAY = 1001;
    private static final int REQ_IMPORT = 1002;
    private static final int REQ_NOTIF = 1003;
    private static final int REQ_CAMERA = 1004;
    private static final int REQ_SHIZUKU = 1005;

    private WebView web;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean pendingStart = false;
    private boolean pendingFace = false;
    private boolean pendingRaw = false;

    private final rikka.shizuku.Shizuku.OnBinderReceivedListener binderListener =
            new rikka.shizuku.Shizuku.OnBinderReceivedListener() {
        @Override public void onBinderReceived() {
            App.diag(MainActivity.this, "shizuku", "binder received");
            pushState();
            if (App.flag(MainActivity.this, "rawTouch", false) && OverlayService.running) {
                try {
                    startService(new Intent(MainActivity.this, OverlayService.class)
                            .setAction("apply"));
                } catch (Throwable ignored) {}
            }
        }
    };

    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizukuListener =
            new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
        @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
            if (requestCode != REQ_SHIZUKU) return;
            boolean granted = grantResult == PackageManager.PERMISSION_GRANTED;
            if (granted && pendingRaw) {
                App.prefs(MainActivity.this).edit().putBoolean("rawTouch", true).apply();
                if (OverlayService.running) {
                    startService(new Intent(MainActivity.this, OverlayService.class)
                            .setAction("apply"));
                }
                toast("精确触摸已开启：游戏里也会跟着你的手指");
            } else {
                App.prefs(MainActivity.this).edit().putBoolean("rawTouch", false).apply();
                toast("Shizuku 权限没给，精确触摸没开");
            }
            pendingRaw = false;
            pushState();
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        if (Build.VERSION.SDK_INT >= 26) applySystemBars();

        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuListener);
            rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(binderListener);
            App.diag(this, "shizuku", "listeners registered ping="
                    + rikka.shizuku.Shizuku.pingBinder());
            try {
                rikka.shizuku.ShizukuProvider.requestBinderForNonProviderProcess(this);
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            App.diag(this, "shizuku", "register listeners fail " + t);
        }
        web = WebViews.create(this, new HomeApi(), "Android");
        web.setBackgroundColor(uiBg());
        setContentView(web);
        web.loadUrl(AssetServer.ORIGIN + "/home.html");
        App.diag(this, "home", "activity created, sdk=" + Build.VERSION.SDK_INT);
    }

    @Override public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        /* 深浅色切换时 Activity 不重建（manifest 里声明了 uiMode），这里手动跟上 */
        if (Build.VERSION.SDK_INT >= 26) applySystemBars();
        if (web != null) web.setBackgroundColor(uiBg());
        pushState();
    }

    @Override protected void onResume() {
        super.onResume();
        main.postDelayed(new Runnable() { @Override public void run() { leavingForResult = false; } }, 800);
        pushState();
        try {
            App.diag(this, "shizuku", "resume ping=" + rikka.shizuku.Shizuku.pingBinder()
                    + " perm=" + (rikka.shizuku.Shizuku.pingBinder()
                        ? rikka.shizuku.Shizuku.checkSelfPermission() : -999));
        } catch (Throwable ignored) {}
        if (getIntent() != null && getIntent().getBooleanExtra("openImport", false)) {
            getIntent().removeExtra("openImport");
            main.post(new Runnable() { @Override public void run() { new HomeApi().openImportPicker(); } });
        }
        if (getIntent() != null && getIntent().getBooleanExtra("requestShizuku", false)) {
            getIntent().removeExtra("requestShizuku");
            pendingRaw = true;
            main.post(new Runnable() {
                @Override public void run() {
                    try {
                        if (rikka.shizuku.Shizuku.pingBinder()) {
                            rikka.shizuku.Shizuku.requestPermission(REQ_SHIZUKU);
                        } else {
                            toast("Shizuku 没在运行，先打开 Shizuku 启动服务");
                            Intent i = getPackageManager()
                                    .getLaunchIntentForPackage("moe.shizuku.privileged.api");
                            if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
                        }
                    } catch (Throwable t) { toast("Shizuku 调用失败：" + t); }
                }
            });
        }
        if (getIntent() != null && getIntent().getBooleanExtra("requestCamera", false)) {
            getIntent().removeExtra("requestCamera");
            pendingFace = true;
            requestPermissions(new String[]{"android.permission.CAMERA"}, REQ_CAMERA);
        }
        if (pendingStart && Settings.canDrawOverlays(this)) {
            pendingStart = false;
            doStart();
        }
    }

    private boolean leavingForResult = false;
    private volatile boolean busy = false;

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // 用户切走（Home/最近任务）时把任务从后台移除；打开文件选择器/设置页时不这样做
        if (!leavingForResult && !busy) {
            try { finishAndRemoveTask(); } catch (Throwable ignored) {}
        }
    }

    @Override protected void onStop() {
        super.onStop();
        // 不可见时移除任务（切后台、Home、最近任务都会经过这里）
        if (!leavingForResult && !busy && !isChangingConfigurations()) {
            try { finishAndRemoveTask(); } catch (Throwable ignored) {}
        }
    }

    @Override protected void onDestroy() {
        try {
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuListener);
            rikka.shizuku.Shizuku.removeBinderReceivedListener(binderListener);
        } catch (Throwable ignored) {}
        App.flushNow(this);
        super.onDestroy();
    }

    private void pushState() {
        if (web == null) return;
        final String json = stateJson();
        main.post(new Runnable() {
            @Override public void run() {
                try {
                    web.evaluateJavascript("window.Home&&Home.setState(" + JSONObject.quote(json) + ")", null);
                } catch (Throwable ignored) {}
            }
        });
    }

    /** 系统当前是不是深色模式（App 皮肤跟着系统走）。 */
    private boolean isDark() {
        try {
            int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return mode == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return false;
        }
    }

    private int uiBg() { return isDark() ? 0xFF0E0F13 : 0xFFF5F6F8; }

    private void applySystemBars() {
        int bg = uiBg();
        try {
            getWindow().setBackgroundDrawable(new ColorDrawable(bg));
            getWindow().setStatusBarColor(bg);
            getWindow().setNavigationBarColor(bg);
            int flags = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (!isDark()) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        } catch (Throwable ignored) {}
    }

    private String stateJson() {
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
            o.put("prefs", p);
            o.put("a11y", App.a11yEnabled(this));
            o.put("a11yConnected", TouchAccessibilityService.isConnected());
            o.put("shizuku", ShizukuRawTouch.ready());
            p.put("rawTouch", App.flag(this, "rawTouch", false));
            o.put("running", OverlayService.running);
            o.put("canOverlay", Settings.canDrawOverlays(this));
            o.put("version", App.VERSION);
            o.put("dark", isDark());
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    private void toast(final String s) {
        runOnUiThread(new Runnable() {
            @Override public void run() { Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show(); }
        });
    }

    private void openA11ySettings() {
        try {
            toast("若开关是灰的：应用信息 → 右上角 ⋮ → 允许受限设置");
            leavingForResult = true;
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable t) {
            toast("无法打开无障碍设置：" + t);
        }
    }

    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }
    }

    private void doStart() {
        requestNotifPermission();
        Intent i = new Intent(this, OverlayService.class).setAction("start");
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
            toast("桌宠已启动，长按桌宠打开面板");
            /* 服务是异步起的，起来之后要再推一次状态，否则按钮还停在“启动桌宠” */
            main.postDelayed(new Runnable() { @Override public void run() { pushState(); } }, 600);
            main.postDelayed(new Runnable() { @Override public void run() { pushState(); } }, 1600);
        } catch (Throwable t) {
            App.diag(this, "home", "start service fail " + t);
            toast("启动失败：" + t.getClass().getSimpleName());
        }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_CAMERA) {
            boolean granted = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && pendingFace) {
                App.prefs(this).edit().putBoolean("faceTrack", true).apply();
                if (OverlayService.running) {
                    startService(new Intent(this, OverlayService.class).setAction("apply"));
                }
                toast("面捕已开启：它现在会跟着你的脸");
            } else {
                App.prefs(this).edit().putBoolean("faceTrack", false).apply();
                toast("没有拿到摄像头权限，面捕没开启");
            }
            pendingFace = false;
            pushState();
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        leavingForResult = false;
        if (req == REQ_OVERLAY) {
            if (Settings.canDrawOverlays(this) && pendingStart) {
                pendingStart = false;
                doStart();
            }
            pushState();
        } else if (req == REQ_IMPORT && res == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Throwable ignored) {}
            busy = true;
            toast("正在导入模型…");
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        JSONObject cat = Importer.importZip(MainActivity.this, uri);
                        final String name = cat.optString("name", "模型");
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                busy = false;
                                toast("已导入：" + name);
                                pushState();
                            }
                        });
                    } catch (final Throwable t) {
                        App.diag(MainActivity.this, "import", "fail " + t);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                busy = false;
                                toast("导入失败：" + t.getMessage());
                            }
                        });
                    }
                }
            }, "import").start();
        }
    }

    @Override public void onBackPressed() {
        if (web != null) {
            web.evaluateJavascript("window.Home&&Home.back&&Home.back()", null);
        }
        super.onBackPressed();
    }

    /* ------------------------------------------------------------------ */
    /* JS 桥                                                               */
    /* ------------------------------------------------------------------ */

    public class HomeApi {
        @JavascriptInterface public String state() { return stateJson(); }

        @JavascriptInterface public void select(String id) {
            if (ModelStore.get(MainActivity.this, id) == null) {
                toast("模型不存在");
                return;
            }
            App.prefs(MainActivity.this).edit().putString("model", id).apply();
            if (OverlayService.running) {
                main.post(new Runnable() {
                    @Override public void run() {
                        Intent i = new Intent(MainActivity.this, OverlayService.class).setAction("apply");
                        startService(i);
                    }
                });
            }
            pushState();
        }

        @JavascriptInterface public void deleteModel(String id) {
            if (id == null || id.isEmpty()) return;
            if (ModelStore.isBuiltin(MainActivity.this, id)) { toast("内置模型不能删除"); return; }
            ModelStore.deleteImported(MainActivity.this, id);
            App.diag(MainActivity.this, "model", "home delete " + id);
            if (id.equals(App.modelId(MainActivity.this))) {
                App.prefs(MainActivity.this).edit().remove("model").apply();
                if (ModelStore.ensureFallback(MainActivity.this) == null) {
                    toast("模型已删除，请导入一个模型");
                    if (OverlayService.running) {
                        main.post(new Runnable() { @Override public void run() {
                            startService(new Intent(MainActivity.this, OverlayService.class)
                                    .setAction("stop"));
                        }});
                    }
                } else if (OverlayService.running) {
                    main.post(new Runnable() { @Override public void run() {
                        startService(new Intent(MainActivity.this, OverlayService.class)
                                .setAction("apply"));
                    }});
                }
            }
            pushState();
        }

        @JavascriptInterface public void setNum(String key, double v) {
            android.content.SharedPreferences.Editor e = App.prefs(MainActivity.this).edit();
            if ("scale".equals(key)) e.putFloat("scale", (float) Math.max(0.3, Math.min(2.2, v)));
            else if ("alpha".equals(key)) e.putFloat("alpha", (float) Math.max(0.15, Math.min(1.0, v)));
            e.apply();
            if (OverlayService.running) {
                main.post(new Runnable() {
                    @Override public void run() {
                        startService(new Intent(MainActivity.this, OverlayService.class).setAction("apply"));
                    }
                });
            }
        }

        @JavascriptInterface public void setFlag(String key, boolean v) {
            if (!("follow".equals(key) || "mirror".equals(key) || "autoIdle".equals(key)
                    || "passthrough".equals(key) || "lock".equals(key)
                    || "globalFollow".equals(key) || "tapReact".equals(key)
                    || "faceTrack".equals(key) || "faceMirrorH".equals(key)
                    || "faceMirrorV".equals(key) || "rawTouch".equals(key)
                    || "passFade".equals(key) || "perfMode".equals(key))) return;
            if ("rawTouch".equals(key) && v && !ShizukuRawTouch.ready()) {
                pendingRaw = true;
                main.post(new Runnable() {
                    @Override public void run() {
                        try {
                            if (rikka.shizuku.Shizuku.pingBinder()) {
                                toast("请允许 Shizuku 授权（会弹出授权对话框）");
                                rikka.shizuku.Shizuku.requestPermission(REQ_SHIZUKU);
                            } else {
                                toast("Shizuku 没在运行，先打开 Shizuku 启动服务");
                                Intent i = getPackageManager()
                                        .getLaunchIntentForPackage("moe.shizuku.privileged.api");
                                if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
                            }
                        } catch (Throwable t) {
                            toast("Shizuku 调用失败：" + t);
                        }
                    }
                });
                return;
            }
            if ("faceTrack".equals(key) && v
                    && checkSelfPermission("android.permission.CAMERA")
                    != PackageManager.PERMISSION_GRANTED) {
                pendingFace = true;
                main.post(new Runnable() {
                    @Override public void run() {
                        toast("面捕需要摄像头权限（画面不外传、不保存）");
                        requestPermissions(new String[]{"android.permission.CAMERA"}, REQ_CAMERA);
                    }
                });
                return;
            }
            if ("globalFollow".equals(key) && v && !App.a11yEnabled(MainActivity.this)) {
                main.post(new Runnable() {
                    @Override public void run() {
                        toast("开启「BongoCat 全局视线跟随」后，打游戏/聊天时眼睛也会跟着手指");
                        openA11ySettings();
                    }
                });
            }
            App.prefs(MainActivity.this).edit().putBoolean(key, v).apply();
            if (OverlayService.running) {
                main.post(new Runnable() {
                    @Override public void run() {
                        startService(new Intent(MainActivity.this, OverlayService.class).setAction("apply"));
                    }
                });
            }
        }

        @JavascriptInterface public void start() {
            main.post(new Runnable() {
                @Override public void run() {
                    if (!Settings.canDrawOverlays(MainActivity.this)) {
                        pendingStart = true;
                        toast("请允许「显示在其他应用上层」");
                        try {
                            startActivityForResult(new Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:" + getPackageName())),
                                    REQ_OVERLAY);
                        } catch (Throwable t) {
                            toast("无法打开权限页：" + t);
                        }
                        return;
                    }
                    doStart();
                }
            });
        }

        @JavascriptInterface public void stop() {
            main.post(new Runnable() {
                @Override public void run() {
                    startService(new Intent(MainActivity.this, OverlayService.class).setAction("stop"));
                    toast("桌宠已关闭");
                }
            });
        }

        @JavascriptInterface public void panel() {
            main.post(new Runnable() {
                @Override public void run() {
                    if (!Settings.canDrawOverlays(MainActivity.this)) {
                        toast("请先允许「显示在其他应用上层」");
                        start();
                        return;
                    }
                    startService(new Intent(MainActivity.this, OverlayService.class).setAction("panel"));
                }
            });
        }

        @JavascriptInterface public void importModel() {
            openImportPicker();
        }

        private void openImportPicker() {
            main.post(new Runnable() {
                @Override public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                                "application/zip", "application/x-zip-compressed", "application/octet-stream"});
                        leavingForResult = true;
                        startActivityForResult(i, REQ_IMPORT);
                    } catch (Throwable t) {
                        toast("无法打开文件选择器");
                    }
                }
            });
        }

        @JavascriptInterface public void removeModel(final String id) {
            main.post(new Runnable() {
                @Override public void run() {
                    ModelStore.deleteImported(MainActivity.this, id);
                    if (id.equals(App.modelId(MainActivity.this))) {
                        /* 内置模型已全部移除：删掉当前模型后清空选择，交给 ensureFallback 挑第一个导入的 */
                        App.prefs(MainActivity.this).edit().remove("model").apply();
                    }
                    if (OverlayService.running) {
                        startService(new Intent(MainActivity.this, OverlayService.class).setAction("apply"));
                    }
                    toast("已删除模型");
                    pushState();
                }
            });
        }

        @JavascriptInterface public void a11y() {
            main.post(new Runnable() {
                @Override public void run() { openA11ySettings(); }
            });
        }

        @JavascriptInterface public void overlaySettings() {
            main.post(new Runnable() {
                @Override public void run() {
                    try {
                        leavingForResult = true;
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Throwable t) {
                        toast("无法打开权限页");
                    }
                }
            });
        }

        @JavascriptInterface public void reset() {
            App.prefs(MainActivity.this).edit().clear().apply();
            if (OverlayService.running) {
                startService(new Intent(MainActivity.this, OverlayService.class).setAction("apply"));
            }
            toast("已恢复默认设置");
            pushState();
        }

        @JavascriptInterface public void diagNow() {
            App.flushNow(MainActivity.this);
            toast("诊断日志已写入 Download/BongoCatMobile/diag.log");
        }

        @JavascriptInterface public void toast(String s) {
            MainActivity.this.toast(s);
        }

        @JavascriptInterface public void log(String s) {
            App.diag(MainActivity.this, "home", s);
        }

        @JavascriptInterface public String version() { return App.VERSION; }
    }
}
