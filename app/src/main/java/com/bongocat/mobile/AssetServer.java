package com.bongocat.mobile;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 极简本地静态服务器：把 APK 内的 assets 和用户导入的模型统一挂到 https://pet.local/ 下，
 * 这样 WebView 页面可以用正常的 fetch/XHR 加载模型（file:// 在 Chromium 里取 JSON 会被拦）。
 */
public final class AssetServer {
    public static final String HOST = "pet.local";
    public static final String ORIGIN = "https://" + HOST;

    private AssetServer() {}

    public static class Client extends WebViewClient {
        private final Context ctx;
        public Client(Context c) { this.ctx = c.getApplicationContext(); }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (u != null && HOST.equals(u.getHost())) return false;
            return true; // 站外链接一律不跳（桌宠页面没有外链）
        }

        @Override public boolean onRenderProcessGone(WebView view,
                android.webkit.RenderProcessGoneDetail detail) {
            App.diag(ctx, "webview", "renderProcessGone didCrash="
                    + (detail != null && detail.didCrash()));
            try { OverlayService.onWebViewGone(); } catch (Throwable ignored) {}
            return true;
        }

        @Override public void onPageFinished(WebView view, String url) {
            App.diag(ctx, "http", "page finished " + url);
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            try {
                if (req != null && req.isForMainFrame()) {
                    App.diag(ctx, "http", "main error " + req.getUrl() + " code=" + err.getErrorCode()
                            + " " + err.getDescription());
                }
            } catch (Throwable ignored) {}
        }

        @Override public void onReceivedHttpError(WebView view, WebResourceRequest req, WebResourceResponse res) {
            try {
                if (req != null && req.isForMainFrame()) {
                    App.diag(ctx, "http", "main http " + res.getStatusCode() + " " + req.getUrl());
                }
            } catch (Throwable ignored) {}
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
            Uri u = req.getUrl();
            if (u == null || !HOST.equals(u.getHost())) return null;
            try {
                WebResourceResponse r = serve(ctx, u);
                if (r != null) return r;
            } catch (Throwable t) {
                App.diag(ctx, "http", "serve fail " + u + " : " + t);
            }
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                    headers(), new ByteArrayInputStream("not found".getBytes()));
        }
    }

    private static Map<String, String> headers() {
        Map<String, String> h = new HashMap<>();
        h.put("Cache-Control", "no-store, must-revalidate");
        h.put("Access-Control-Allow-Origin", "*");
        return h;
    }

    public static WebResourceResponse serve(Context ctx, Uri u) throws IOException {
        if (u == null || !HOST.equals(u.getHost())) return null;
        String path = u.getPath();
        if (path == null || path.equals("/") || path.isEmpty()) path = "/home.html";
        while (path.startsWith("/")) path = path.substring(1);
        if (path.contains("..")) return null;

        InputStream in;
        if (path.startsWith("m/")) {
            String[] parts = path.substring(2).split("/", 2);
            if (parts.length < 2) return null;
            in = ModelStore.open(ctx, parts[0], parts[1]);
        } else if (path.equals("icon.png")) {
            in = assets(ctx, "models/_icon.png");   /* 导入模型的统一头像：软件图标 */
        } else if (path.startsWith("lib/")) {
            in = assets(ctx, "lib/" + path.substring(4));
        } else {
            in = assets(ctx, "web/" + path);
        }
        if (in == null) return null;
        return new WebResourceResponse(mime(path), "utf-8", 200, "OK", headers(), in);
    }

    private static InputStream assets(Context c, String p) {
        try { return c.getAssets().open(p); } catch (Throwable t) { return null; }
    }

    private static String mime(String p) {
        String s = p.toLowerCase();
        if (s.endsWith(".html") || s.endsWith(".htm")) return "text/html";
        if (s.endsWith(".js")) return "application/javascript";
        if (s.endsWith(".css")) return "text/css";
        if (s.endsWith(".json")) return "application/json";
        if (s.endsWith(".png")) return "image/png";
        if (s.endsWith(".jpg") || s.endsWith(".jpeg")) return "image/jpeg";
        if (s.endsWith(".webp")) return "image/webp";
        if (s.endsWith(".svg")) return "image/svg+xml";
        if (s.endsWith(".flac")) return "audio/flac";
        if (s.endsWith(".mp3")) return "audio/mpeg";
        if (s.endsWith(".wav")) return "audio/wav";
        return "application/octet-stream";
    }

    /** 读 assets 里的文本文件。 */
    static String assetText(Context c, String p) {
        try {
            InputStream in = c.getAssets().open(p);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }
}
