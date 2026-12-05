package com.bongocat.mobile;

import android.content.Context;
import android.graphics.Point;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;

/**
 * 前置摄像头人脸追踪（面捕）。
 *
 * 用 Camera1 的脸部检测（不引第三方模型、离线可用），把检测到的脸在画面里的位置
 * 换算成 -1..1 的视线坐标喂给桌宠。画面不显示、不保存、不上传。
 *
 * 方向：不依赖机型传感器角度，用「眼睛中点 - 嘴巴」求出脸在画面里的“上”方向，
 * 再由此得到“右”方向，把脸偏移投影到这两个轴上。前置镜头左右是镜像的，
 * 所以水平方向默认取反（prefs: faceMirrorH）。
 */
public class FaceTracker implements Camera.FaceDetectionListener {
    public interface Listener {
        void onFace(float nx, float ny);
        void onLost();
        void onError(String message);
    }

    private Camera camera;
    private SurfaceTexture texture;
    private Listener listener;
    private int previewW = 640, previewH = 480;
    private boolean mirrorH = true;
    private int logged = 0;
    private Context ctx;
    private boolean mirrorV = false;
    private boolean biasInit = false;
    private float biasX = 0f, biasY = 0f;

    public boolean isRunning() {
        return camera != null;
    }

    public void setMirrorH(boolean mirror) {
        this.mirrorH = mirror;
    }

    public void setMirrorV(boolean mirror) {
        this.mirrorV = mirror;
    }

    public void start(Context ctx, Listener l) {
        stop();
        listener = l;
        this.ctx = ctx;
        mirrorH = App.flag(ctx, "faceMirrorH", true);
        mirrorV = App.flag(ctx, "faceMirrorV", false);
        Camera.CameraInfo info = new Camera.CameraInfo();
        try {
            int index = -1;
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                fail(ctx, l, "没有可用的前置摄像头");
                return;
            }
            camera = Camera.open(index);
            Camera.Parameters p = camera.getParameters();
            try {
                Camera.Size best = null;
                for (Camera.Size s : p.getSupportedPreviewSizes()) {
                    if (s.width < s.height) continue;
                    int d = Math.abs(s.width * s.height - 640 * 480);
                    if (best == null || d < Math.abs(best.width * best.height - 640 * 480)) best = s;
                }
                if (best != null) {
                    previewW = best.width;
                    previewH = best.height;
                    p.setPreviewSize(previewW, previewH);
                }
            } catch (Throwable ignored) {}
            try { p.setPreviewFormat(android.graphics.ImageFormat.NV21); } catch (Throwable ignored) {}
            try { p.setPreviewFpsRange(15000, 30000); } catch (Throwable ignored) {}
            try { camera.setParameters(p); } catch (Throwable ignored) {}

            texture = new SurfaceTexture(0x10);
            camera.setPreviewTexture(texture);
            camera.setFaceDetectionListener(this);
            camera.startPreview();

            int max = 0;
            try { max = camera.getParameters().getMaxNumDetectedFaces(); } catch (Throwable ignored) {}
            if (max <= 0) {
                fail(ctx, l, "这台设备的前置摄像头不支持人脸检测");
                return;
            }
            camera.startFaceDetection();
            App.diag(ctx, "face", "started " + previewW + "x" + previewH
                    + " sensorOrient=" + info.orientation + " maxFaces=" + max
                    + " mirrorH=" + mirrorH);
        } catch (Throwable t) {
            App.diag(ctx, "face", "start fail " + t);
            fail(ctx, l, "摄像头打开失败：" + t.getClass().getSimpleName());
        }
    }

    private void fail(Context ctx, Listener l, String msg) {
        if (l != null) l.onError(msg);
        stop();
    }

    public void stop() {
        try {
            if (camera != null) {
                try { camera.stopFaceDetection(); } catch (Throwable ignored) {}
                try { camera.stopPreview(); } catch (Throwable ignored) {}
                camera.release();
            }
        } catch (Throwable ignored) {}
        camera = null;
        try { if (texture != null) texture.release(); } catch (Throwable ignored) {}
        texture = null;
    }

    @Override public void onFaceDetection(Camera.Face[] faces, Camera camera) {
        Listener l = listener;
        if (l == null) return;
        if (faces == null || faces.length == 0) {
            l.onLost();
            return;
        }
        Camera.Face f = faces[0];
        if (f.rect == null || f.rect.width() <= 0 || f.rect.height() <= 0) {
            l.onLost();
            return;
        }
        float cx = f.rect.centerX();
        float cy = f.rect.centerY();
        // 不同机型的人脸坐标空间差别很大（这台机器是「中心为原点」的负坐标），
        // 所以不按预览宽换算，而是按「人脸自身的尺寸」做归一化 + 自动回中：
        // 头移动 ≈ 一个脸宽/脸高 → 视线打满；静止时中心慢慢漂回原位。
        float span = Math.max(f.rect.width(), f.rect.height()) * 0.85f;
        if (span < 60f) span = 300f;
        if (!biasInit) {
            biasX = cx;
            biasY = cy;
            biasInit = true;
        } else {
            biasX += (cx - biasX) * 0.0045f;
            biasY += (cy - biasY) * 0.0045f;
        }
        float nx = (cx - biasX) / span;
        float ny = (cy - biasY) / span;      // 屏幕坐标：+y 向下
        if (mirrorH) nx = -nx;
        if (mirrorV) ny = -ny;
        nx = clamp(nx * 1.25f);
        ny = clamp(ny * 1.25f);

        if (logged < 12) {
            logged++;
            App.diag(ctx, "face", "rect=" + f.rect.toShortString()
                    + " span=" + Math.round(span) + " bias=" + Math.round(biasX)
                    + "," + Math.round(biasY) + " nx=" + nx + " ny=" + ny);
        }
        l.onFace(nx, ny);
    }

    private static boolean valid(Point p) {
        return p != null && p.x > -100 && p.y > -100;
    }

    private static float clamp(float v) {
        return v < -1f ? -1f : v > 1f ? 1f : v;
    }
}
