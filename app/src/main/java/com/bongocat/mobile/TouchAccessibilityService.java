package com.bongocat.mobile;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 全局视线跟随（无障碍）。
 *
 * 说明：Android 不允许普通 App 读取「所有手指触摸点」——
 *   - 读取原始触摸需要 root / Shizuku 去读 /dev/input；
 *   - 无障碍的「事件转发 / 触摸探测」要么会吞掉触摸（手机就点不动了），要么会改变系统点按方式，
 *     都不能用在一个日常桌宠里。
 * 所以这里用「点击事件 + 被点控件位置」来近似手指落点：
 *   - 聊天、视频、浏览器、桌面、设置等普通界面：你点哪个控件，桌宠就看向哪里；
 *   - 游戏的全屏 GL 画面没有可访问性节点，拿不到坐标（这类场景必须 root/Shizuku 读输入设备）。
 * 只读取被点击控件的屏幕矩形，不读取界面内容，不拦截任何输入。
 */
public class TouchAccessibilityService extends AccessibilityService {
    static volatile TouchAccessibilityService instance;
    private long lastLog = 0L;

    public static boolean isConnected() {
        return instance != null;
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        App.diag(this, "a11y", "connected, eventTypes="
                + (getServiceInfo() == null ? -1 : getServiceInfo().eventTypes));
        OverlayService.onA11yStateChanged(true);
    }

    private long lastScrollAt = 0L;
    private long lastNullLog = 0L;

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            long now = System.currentTimeMillis();
            if (now - lastScrollAt < 55) return;
            lastScrollAt = now;
            int dx = 0, dy = 0;
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                try {
                    dx = event.getScrollDeltaX();
                    dy = event.getScrollDeltaY();
                } catch (Throwable ignored) {}
            }
            if (dx == 0 && dy == 0) return;
            int cx = -1, cy = -1;
            AccessibilityNodeInfo n = event.getSource();
            if (n != null) {
                try {
                    Rect r = new Rect();
                    n.getBoundsInScreen(r);
                    if (r.width() > 0 && r.height() > 0) {
                        cx = r.centerX();
                        cy = r.centerY();
                    }
                } catch (Throwable ignored) {
                } finally {
                    try { n.recycle(); } catch (Throwable ignored) {}
                }
            }
            OverlayService.onScroll(dx, dy, cx, cy);
            return;
        }
        boolean tap = type == AccessibilityEvent.TYPE_VIEW_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
                || type == AccessibilityEvent.TYPE_VIEW_SELECTED
                || type == AccessibilityEvent.TYPE_VIEW_FOCUSED;
        if (!tap) return;
        AccessibilityNodeInfo node = event.getSource();
        if (node == null) {
            long now = System.currentTimeMillis();
            if (now - lastNullLog > 4000) {
                lastNullLog = now;
                App.diag(this, "a11y", "tap type=" + type + " but node=null from="
                        + event.getPackageName());
            }
            return;
        }
        try {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) return;
            int x = r.centerX();
            int y = r.centerY();
            long now = System.currentTimeMillis();
            if (now - lastLog > 2000) {
                lastLog = now;
                App.diag(this, "a11y", "click " + x + "," + y + " bounds=" + r.toShortString()
                        + " from=" + event.getPackageName());
            }
            OverlayService.onGlobalTouch(x, y, MotionEvent.ACTION_DOWN);
        } catch (Throwable t) {
            App.diag(this, "a11y", "click read fail: " + t);
        } finally {
            try { node.recycle(); } catch (Throwable ignored) {}
        }
    }

    @Override public void onInterrupt() {}

    @Override public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        App.diag(this, "a11y", "unbind");
        OverlayService.onA11yStateChanged(false);
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        instance = null;
        super.onDestroy();
    }
}
