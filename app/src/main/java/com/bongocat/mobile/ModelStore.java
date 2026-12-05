package com.bongocat.mobile;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 模型库：APK 内置模型（assets/models） + 用户导入模型（files/models）。 */
public final class ModelStore {
    private ModelStore() {}

    public static File importedRoot(Context c) {
        File f = new File(c.getFilesDir(), "models");
        if (!f.isDirectory() && !f.mkdirs()) {
            // 失败也不致命
        }
        return f;
    }

    public static boolean isBuiltin(Context c, String id) {
        if (id == null) return false;
        try { c.getAssets().open("models/" + id + "/_catalog.json").close(); return true; }
        catch (Throwable t) { return false; }
    }

    public static InputStream open(Context c, String id, String rest) throws IOException {
        if (rest == null || rest.contains("..")) return null;
        if (isBuiltin(c, id)) return c.getAssets().open("models/" + id + "/" + rest);
        File f = new File(importedRoot(c), id + "/" + rest);
        if (!f.isFile()) return null;
        return new FileInputStream(f);
    }

    private static JSONObject read(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new JSONObject(new String(bos.toByteArray(), "UTF-8"));
    }

    /** 给目录里的 _catalog.json 补上可直接使用的 URL。 */
    static JSONObject enrich(JSONObject cat) throws Exception {
        String id = cat.getString("id");
        String model = cat.optString("model", "model3.json");
        String thumb = cat.optString("thumb", "");
        cat.put("modelUrl", "/m/" + id + "/" + model);
        boolean builtin = cat.optBoolean("builtin", false);
        /* 导入的模型统一用软件图标做头像（不再用压缩包里的图） */
        cat.put("thumbUrl", builtin
                ? (thumb.isEmpty() ? "" : "/m/" + id + "/" + thumb)
                : "/icon.png");
        if (!cat.has("expressions")) cat.put("expressions", new JSONArray());
        if (!cat.has("motions")) cat.put("motions", new JSONArray());
        return cat;
    }

    public static JSONObject get(Context c, String id) {
        if (id == null) return null;
        try {
            InputStream in = open(c, id, "_catalog.json");
            if (in == null) return null;
            return enrich(read(in));
        } catch (Throwable t) {
            App.diag(c, "model", "load catalog fail " + id + ": " + t);
            return null;
        }
    }

    public static List<JSONObject> all(Context c) {
        List<JSONObject> out = new ArrayList<>();
        // 内置：按 index.json 的顺序
        try {
            String idx = AssetServer.assetText(c, "models/index.json");
            if (idx != null) {
                JSONArray arr = new JSONObject(idx).optJSONArray("models");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String id = arr.getJSONObject(i).optString("id");
                        JSONObject cat = get(c, id);
                        if (cat != null) out.add(cat);
                    }
                }
            }
        } catch (Throwable t) {
            App.diag(c, "model", "index fail: " + t);
        }
        // 导入
        File root = importedRoot(c);
        File[] dirs = root.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                if (!d.isDirectory()) continue;
                JSONObject cat = get(c, d.getName());
                if (cat != null) out.add(cat);
            }
        }
        return out;
    }

    public static JSONArray allJson(Context c) {
        JSONArray arr = new JSONArray();
        for (JSONObject o : all(c)) arr.put(o);
        return arr;
    }

    public static JSONObject ensureFallback(Context c) {
        JSONObject m = get(c, App.modelId(c));
        if (m != null) return m;
        List<JSONObject> list = all(c);
        if (!list.isEmpty()) {
            JSONObject first = list.get(0);
            try {
                App.prefs(c).edit().putString("model", first.getString("id")).apply();
            } catch (Throwable ignored) {}
            return first;
        }
        return null;
    }

    public static void deleteImported(Context c, String id) {
        if (isBuiltin(c, id)) return;
        File d = new File(importedRoot(c), id);
        deleteRec(d);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
