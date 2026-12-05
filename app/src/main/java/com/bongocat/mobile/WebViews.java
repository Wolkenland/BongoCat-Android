package com.bongocat.mobile;

import android.content.Context;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;

/** 统一创建透明 WebView（桌宠、面板、设置页共用）。 */
final class WebViews {
    private WebViews() {}

    static WebView create(Context ctx, Object bridge, String bridgeName) {
        WebView w = new WebView(ctx);
        configure(w, ctx, bridge, bridgeName);
        return w;
    }

    /** 统一配置：透明、硬件加速、JS、内容拦截、诊断日志。 */
    static void configure(WebView w, Context ctx, Object bridge, String bridgeName) {
        w.setBackgroundColor(Color.TRANSPARENT);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(false);
        s.setUseWideViewPort(false);
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        }
        w.setVerticalScrollBarEnabled(false);
        w.setHorizontalScrollBarEnabled(false);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        w.setWebViewClient(new AssetServer.Client(ctx));
        final Context app = ctx.getApplicationContext();
        w.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage m) {
                App.diag(app, "js", m.message() + " @" + m.sourceId() + ":" + m.lineNumber());
                return true;
            }
        });
        if (bridge != null) w.addJavascriptInterface(bridge, bridgeName);
    }
}
