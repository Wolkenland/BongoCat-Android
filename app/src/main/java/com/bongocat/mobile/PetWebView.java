package com.bongocat.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.webkit.WebView;

/** 桌宠 WebView：手势（拖动 / 点击 / 长按）在原生层处理，避免窗口跟着手指移动后坐标系错乱。 */
class PetWebView extends WebView {
    interface Gestures {
        void onDrag(int dx, int dy);
        void onDragEnd();
        void onTap();
        void onLongPress();
        void onLook(float x, float y);
    }

    private final Gestures gestures;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private float lastX, lastY, downX, downY;
    private long downAt;
    private boolean dragging;

    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (!dragging) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                gestures.onLongPress();
            }
        }
    };

    PetWebView(Context c, Gestures g, Object bridge) {
        super(c);
        this.gestures = g;
        WebViews.configure(this, c, bridge, "Android");
        setFocusable(false);
        setClickable(true);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getRawX();
                lastY = e.getRawY();
                downX = lastX;
                downY = lastY;
                downAt = SystemClock.uptimeMillis();
                dragging = false;
                handler.removeCallbacks(longPress);
                handler.postDelayed(longPress, 460);
                look(e);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float x = e.getRawX(), y = e.getRawY();
                if (!dragging && (Math.abs(x - downX) + Math.abs(y - downY)) > 8) {
                    dragging = true;
                    handler.removeCallbacks(longPress);
                }
                if (dragging) {
                    int dx = Math.round(x - lastX), dy = Math.round(y - lastY);
                    if (dx != 0 || dy != 0) {
                        lastX = x;
                        lastY = y;
                        gestures.onDrag(dx, dy);
                    }
                }
                look(e);
                return true;
            }
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(longPress);
                if (!dragging && SystemClock.uptimeMillis() - downAt < 460) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    gestures.onTap();
                }
                gestures.onDragEnd();
                return true;
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPress);
                gestures.onDragEnd();
                return true;
            default:
                return true;
        }
    }

    private void look(MotionEvent e) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        gestures.onLook(e.getX() / w * 2f - 1f, e.getY() / h * 2f - 1f);
    }

    void destroySelf() {
        handler.removeCallbacks(longPress);
        try { stopLoading(); } catch (Throwable ignored) {}
        try { removeJavascriptInterface("Android"); } catch (Throwable ignored) {}
        try { destroy(); } catch (Throwable ignored) {}
    }
}
