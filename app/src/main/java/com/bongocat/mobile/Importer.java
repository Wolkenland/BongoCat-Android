package com.bongocat.mobile;

import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 导入桌宠模型：把 zip 解到 cache，找到 *.model3.json，搬到 files/models 并补全索引。 */
public final class Importer {
    private Importer() {}

    public static JSONObject importZip(Context c, Uri uri) throws Exception {
        // 先把选择器给的文件复制到缓存，避免过程中 Activity 被回收导致 URI 权限失效
        File cacheZip = new File(c.getCacheDir(), "import_" + System.currentTimeMillis() + ".zip");
        try {
            InputStream in0 = c.getContentResolver().openInputStream(uri);
            if (in0 == null) throw new Exception("无法读取文件");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(cacheZip);
            byte[] bb = new byte[65536];
            int nn;
            while ((nn = in0.read(bb)) > 0) fo.write(bb, 0, nn);
            fo.close();
            in0.close();
            App.diag(c, "import", "copied to cache " + (cacheZip.length() / 1048576) + "MB");
        } catch (Throwable t) {
            App.diag(c, "import", "copy fail " + t);
            throw new Exception("读取文件失败：" + t.getMessage());
        }
        InputStream raw = new java.io.FileInputStream(cacheZip);

        File tmp = new File(c.getCacheDir(), "import_" + System.currentTimeMillis());
        deleteRec(tmp);
        if (!tmp.mkdirs()) throw new Exception("无法创建临时目录");

        long total = 0;
        String zipRoot = null;
        ZipInputStream zin = new ZipInputStream(raw);
        ZipEntry e;
        byte[] buf = new byte[16384];
        while ((e = zin.getNextEntry()) != null) {
            String name = e.getName().replace('\\', '/');
            if (name.startsWith("__MACOSX/") || name.contains("/__MACOSX/")) continue;
            if (name.endsWith("/")) continue;
            name = name.replaceFirst("^\\./", "");
            if (zipRoot == null && name.contains("/")) {
                String top = name.substring(0, name.indexOf('/'));
                if (!top.isEmpty() && !top.startsWith(".")) zipRoot = top;
            }
            if (name.contains("..")) throw new Exception("压缩包路径非法");
            File out = new File(tmp, name);
            File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) continue;
            if (out.isDirectory()) continue;
            OutputStream os = new FileOutputStream(out);
            int n;
            while ((n = zin.read(buf)) > 0) {
                total += n;
                if (total > 200L * 1024 * 1024) { os.close(); throw new Exception("模型包过大"); }
                os.write(buf, 0, n);
            }
            os.close();
        }
        zin.close();
        raw.close();
        try { cacheZip.delete(); } catch (Throwable ignored) {}

        App.diag(c, "import", "zip extracted, total=" + (total / 1048576) + "MB");
        File modelJson = findModelJson(tmp, 0);
        if (modelJson == null) throw new Exception("压缩包里没有找到 *.model3.json");
        App.diag(c, "import", "modelJson=" + modelJson.getAbsolutePath().replace(tmp.getAbsolutePath(), ""));

        java.util.List<String> cfgExpr = new java.util.ArrayList<>();
        java.util.List<String> cfgMotion = new java.util.ArrayList<>();
        readConfigNames(modelJson.getParentFile(), cfgExpr, cfgMotion);

        String id = "m" + System.currentTimeMillis();
        File dst = new File(ModelStore.importedRoot(c), id);
        copyTree(modelJson.getParentFile(), dst);

        // 名称优先取压缩包内部：模型所在的最顶层目录名（去掉 A-/Z- 这类前缀）
        String inner = innerName(tmp, modelJson);
        String display = inner;
        if (display == null || display.isEmpty()) {
            String dn = displayName(c, uri);
            if (dn == null || dn.isEmpty() || dn.startsWith("document:") || dn.matches("[0-9]+")) {
                display = (zipRoot != null && !zipRoot.isEmpty()) ? zipRoot : "导入模型";
            } else {
                display = dn;
            }
        }
        try {
            JSONObject cat = prepare(c, dst, id, display, cfgExpr, cfgMotion);
            App.diag(c, "import", "ok id=" + id + " name=" + cat.optString("name"));
            return cat;
        } catch (Throwable t) {
            App.diag(c, "import", "prepare fail " + t);
            // 退路：至少把模型本体加进来，动作/表情留空，保证能选中
            JSONObject cat = minimalCatalog(dst, id, display);
            App.diag(c, "import", "fallback catalog id=" + id);
            return cat;
        }
    }


    /** 压缩包里模型路径的顶层目录名，去掉 A-/Z- 这类区分前缀。 */
    private static String innerName(File tmp, File modelJson) {
        try {
            String base = tmp.getAbsolutePath();
            String rel = modelJson.getAbsolutePath().substring(base.length());
            if (rel.startsWith("/")) rel = rel.substring(1);
            int slash = rel.indexOf('/');
            String top = slash > 0 ? rel.substring(0, slash) : "";
            top = top.trim();
            // A-千咲 / Z-有按键显示 → 千咲 / 有按键显示
            top = top.replaceFirst("^[A-Za-z][-_ ]", "");
            if (top.isEmpty() || top.startsWith(".")) return "";
            return top;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String displayName(Context c, Uri uri) {
        // 优先用系统的显示名（文件选择器里的真实文件名）
        try {
            android.database.Cursor cur = c.getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cur != null) {
                try {
                    if (cur.moveToFirst()) {
                        String n = cur.getString(0);
                        if (n != null && !n.isEmpty()) {
                            if (n.toLowerCase().endsWith(".zip")) n = n.substring(0, n.length() - 4);
                            return n;
                        }
                    }
                } finally { cur.close(); }
            }
        } catch (Throwable ignored) {}
        String s = uri.getLastPathSegment();
        if (s == null) s = "model";
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        if (s.toLowerCase().endsWith(".zip")) s = s.substring(0, s.length() - 4);
        return s;
    }

    private static File findModelJson(File dir, int depth) {
        java.util.List<File> found = new java.util.ArrayList<>();
        collectModelJson(dir, depth, found);
        File fallback = null;
        for (File f : found) {
            if (f.getAbsolutePath().toLowerCase().contains("standard")) return f;
            if (fallback == null) fallback = f;
        }
        return fallback;
    }

    private static void collectModelJson(File dir, int depth, java.util.List<File> out) {
        if (depth > 6) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isFile() && f.getName().toLowerCase().endsWith(".model3.json")) out.add(f);
        }
        for (File f : kids) {
            if (f.isDirectory() && !f.getName().startsWith(".")) collectModelJson(f, depth + 1, out);
        }
    }

    /** 贴图过大（BongoCat 资源包常见 8192）时按 2 的幂降采样到 2048，省显存。 */

    /** 在压缩包里找一张预览图当缩略图：优先制作者给的封面/预览/头像，没写名字就取最像封面的那张。 */
    private static void findThumb(File tmp, File modelDir, File dst) {
        try {
            if (new File(dst, "thumb.png").isFile()) return;
            java.util.List<File> imgs = new java.util.ArrayList<>();
            collectImages(tmp, 0, imgs);
            String[] good = {"cover", "封面", "preview", "预览", "icon", "图标", "头像", "avatar",
                             "立绘", "banner", "宣传", "thumbnail", "thumb", "主图"};
            String[] bad = {"教程", "说明", "步骤", "readme", "tutorial", "guide", "screenshot", "截图"};
            String modelPath = modelDir.getAbsolutePath();
            String tmpPath = tmp.getAbsolutePath();
            File best = null;
            long bestScore = Long.MIN_VALUE;
            for (File f : imgs) {
                String n = f.getName().toLowerCase();
                String path = f.getAbsolutePath().toLowerCase();
                /* 模型自己的贴图不是封面 */
                if (n.startsWith("texture") || path.contains("/tex/") || path.contains(".1024/")
                        || path.contains(".2048/") || path.contains(".4096/")) continue;
                boolean skip = false;
                for (String b : bad) if (n.contains(b)) { skip = true; break; }
                if (skip) continue;

                long score = 0;
                for (String h : good) if (n.contains(h)) { score += 1000; break; }
                if (f.getParentFile() != null) {
                    String parent = f.getParentFile().getAbsolutePath();
                    if (parent.equals(modelPath)) score += 300;                 // 和模型放一起
                    else if (parent.startsWith(modelPath)) score += 200;        // 模型目录里面
                    else if (parent.equals(tmpPath)) score += 120;              // 压缩包根目录
                }
                /* 同分时取更大的图（封面通常比示意图大） */
                score += Math.min(90, f.length() / 200000);
                if (score > bestScore) { bestScore = score; best = f; }
            }
            if (best == null) return;
            java.io.FileInputStream in = new java.io.FileInputStream(best);
            java.io.FileOutputStream out = new java.io.FileOutputStream(new File(dst, "thumb.png"));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close(); in.close();
        } catch (Throwable ignored) {}
    }

    private static void collectImages(File dir, int depth, java.util.List<File> out) {
        if (depth > 4) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isFile()) {
                String n = f.getName().toLowerCase();
                if (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")) out.add(f);
            } else if (!f.getName().startsWith(".")) {
                collectImages(f, depth + 1, out);
            }
        }
    }

    private static void shrinkTextures(Context c, File dir, JSONObject model) {
        try {
            JSONObject refs = model.optJSONObject("FileReferences");
            if (refs == null) return;
            JSONArray tex = refs.optJSONArray("Textures");
            if (tex == null) return;
            for (int i = 0; i < tex.length(); i++) {
                File tf = new File(dir, tex.getString(i));
                if (!tf.isFile()) continue;
                android.graphics.BitmapFactory.Options probe = new android.graphics.BitmapFactory.Options();
                probe.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(tf.getAbsolutePath(), probe);
                int max = Math.max(probe.outWidth, probe.outHeight);
                if (max <= 4096) continue;
                int sample = 1;
                while (max / sample > 4096) sample *= 2;
                android.graphics.BitmapFactory.Options opt = new android.graphics.BitmapFactory.Options();
                opt.inSampleSize = sample;
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory
                        .decodeFile(tf.getAbsolutePath(), opt);
                if (bmp == null) continue;
                FileOutputStream fo = new FileOutputStream(tf);
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fo);
                fo.close();
                bmp.recycle();
                App.diag(c, "import", "shrink " + tf.getName() + " " + max + " -> " + (max / sample));
            }
        } catch (Throwable t) {
            App.diag(c, "import", "shrink fail " + t);
        }
    }


    /** 解析 motion3：时长、驱动参数、最后一帧的值（>=0.5 视为“开启型”，可做开关）。 */
    private static void annotateMotion(Context c, File dir, JSONObject entry) {
        try {
            String file = entry.optString("file", "");
            File f = new File(dir, file);
            if (!f.isFile()) return;
            JSONObject m = new JSONObject(readText(f));
            double dur = 1.5;
            JSONObject meta = m.optJSONObject("Meta");
            if (meta != null) dur = meta.optDouble("Duration", 1.5);
            JSONArray curves = m.optJSONArray("Curves");
            JSONArray pids = new JSONArray();
            JSONArray vals = new JSONArray();
            boolean endsOn = false;
            if (curves != null) {
                for (int i = 0; i < curves.length(); i++) {
                    JSONObject cv = curves.optJSONObject(i);
                    if (cv == null) continue;
                    if (!"Parameter".equals(cv.optString("Target"))) continue;
                    String id = cv.optString("Id", "");
                    double last = 0;
                    JSONArray seg = cv.optJSONArray("Segments");
                    if (seg != null && seg.length() >= 3) {
                        // 末尾是最后一个关键帧的值
                        last = seg.optDouble(seg.length() - 1, 0);
                    }
                    if (last >= 0.5) endsOn = true;
                    if (!id.isEmpty()) { pids.put(id); vals.put(last); }
                }
            }
            entry.put("duration", dur);
            entry.put("params", pids);
            entry.put("vals", vals);
            entry.put("endsOn", endsOn);
            entry.put("hold", false);   // 先默认动画，稍后按“成对”判定
        } catch (Throwable t) {
            App.diag(c, "import", "annotate fail " + entry.optString("file") + ": " + t);
        }
    }


    /** 只有“同一组参数、一个结束在开、一个结束在关”的成对动作才按开关处理。 */
    private static void pairMotions(List<JSONObject> motions) {
        try {
            for (int i = 0; i < motions.size(); i++) {
                JSONObject a = motions.get(i);
                JSONArray pa = a.optJSONArray("params");
                if (pa == null || pa.length() == 0) continue;
                for (int j = i + 1; j < motions.size(); j++) {
                    JSONObject b = motions.get(j);
                    JSONArray pb = b.optJSONArray("params");
                    if (pb == null || pa.length() != pb.length()) continue;
                    if (!sameParams(pa, pb)) continue;
                    int cmp = compareVals(a.optJSONArray("vals"), b.optJSONArray("vals"));
                    if (cmp == 0) continue;          // 没有互补参数
                    JSONObject on = cmp > 0 ? a : b;
                    JSONObject off = cmp > 0 ? b : a;
                    on.put("hold", true);
                    off.put("hold", false);
                    on.put("opposite", off.optString("file"));
                }
            }
            // 没有配对、但结束在“开启”状态的形态动作（白发/心魔这类）也按开关处理
            for (int i = 0; i < motions.size(); i++) {
                JSONObject m = motions.get(i);
                if (m.optBoolean("hold")) continue;
                if (m.optBoolean("endsOn")) m.put("hold", true);
            }
        } catch (Throwable ignored) {}
    }

    /** 逐参数比较最终值：返回正数表示 a 更像“开启”，0 表示两者没有互补。 */
    private static int compareVals(JSONArray va, JSONArray vb) {
        if (va == null || vb == null || va.length() != vb.length()) return 0;
        int diff = 0;
        for (int i = 0; i < va.length(); i++) {
            double x = va.optDouble(i, 0), y = vb.optDouble(i, 0);
            if (Math.abs(x - y) >= 0.5) diff += (x > y ? 1 : -1);
        }
        return diff;
    }

    private static boolean sameParams(JSONArray a, JSONArray b) {
        try {
            java.util.TreeSet<String> sa = new java.util.TreeSet<>();
            java.util.TreeSet<String> sb = new java.util.TreeSet<>();
            for (int i = 0; i < a.length(); i++) sa.add(a.optString(i));
            for (int i = 0; i < b.length(); i++) sb.add(b.optString(i));
            return sa.equals(sb);
        } catch (Throwable t) { return false; }
    }


    /** 从资源包的 config.json 注释里取名字：按键顺序对应的中文名。 */
    private static void readConfigNames(File startDir, java.util.List<String> exprNames,
                                        java.util.List<String> motionNames) {
        File cfg = null;
        try {
            File dir = startDir;
            for (int i = 0; i < 4 && dir != null; i++) {
                File f = new File(dir, "config.json");
                if (f.isFile()) { cfg = f; break; }
                dir = dir.getParentFile();
            }
            if (cfg == null) return;
            String raw = readText(cfg);
            collectNames(raw, "keyboard", exprNames, motionNames);   // 标准（键鼠）布局
            if (motionNames.isEmpty()) collectNames(raw, null, exprNames, motionNames);
        } catch (Throwable ignored) {}
    }

    /** 只收集指定顶层段（standard/gamepad/keyboard）下的名字；section 为 null 时不限段。 */
    private static void collectNames(String raw, String wanted,
                                     java.util.List<String> exprNames,
                                     java.util.List<String> motionNames) {
        String top = "";
        String key = "";
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith("\"standard\"") || t.startsWith("\"gamepad\"")
                    || t.startsWith("\"keyboard\"")) {
                top = t.substring(1, t.indexOf('"', 1));
                key = "";
                continue;
            }
            if (line.contains("\"l2d_expression\"")) { key = "expr"; continue; }
            if (line.contains("\"l2d_motion_lockhand\"")) { key = "motion"; continue; }
            if (line.contains("\"l2d_motion\"") || line.contains("\"sounds\"")
                    || line.contains("\"face\"") || line.contains("\"keyboard\"")) {
                key = "";
                continue;
            }
            if (wanted != null && !wanted.equals(top)) continue;
            int ci = line.indexOf("//");
            if (ci < 0 || key.isEmpty()) continue;
            String name = line.substring(ci + 2).trim();
            if (name.isEmpty()) continue;
            name = name.replaceAll("\\s*[（(][^）)]*[）)]\\s*$", "");
            if (name.isEmpty()) continue;
            if ("expr".equals(key)) exprNames.add(name);
            else if ("motion".equals(key)) motionNames.add(name);
        }
    }

    static JSONObject prepare(Context c, File dir, String id, String display) throws Exception {
        return prepare(c, dir, id, display, null, null);
    }

    static JSONObject prepare(Context c, File dir, String id, String display,
                             java.util.List<String> cfgExpr, java.util.List<String> cfgMotion) throws Exception {
        File mj = new File(dir, "model3.json");
        if (!mj.isFile()) {
            // 找到原 model3.json 并统一改名为 model3.json
            File found = findModelJson(dir, 0);
            if (found == null) throw new Exception("缺少 model3.json");
            if (!found.getAbsolutePath().equals(mj.getAbsolutePath())) {
                if (!found.renameTo(mj)) throw new Exception("无法重命名 model3.json");
            }
        }
        JSONObject model = new JSONObject(readText(mj));
        JSONObject refs = model.optJSONObject("FileReferences");
        if (refs == null) { refs = new JSONObject(); model.put("FileReferences", refs); }

        String moc = refs.optString("Moc", "");
        if (moc.isEmpty() || !new File(dir, moc).isFile()) throw new Exception("模型缺少 .moc3 文件");
        patchMocVersion(c, new File(dir, moc));
        // 保留模型原图，不压缩贴图（清晰度优先）
        JSONArray tex = refs.optJSONArray("Textures");
        if (tex == null || tex.length() == 0) throw new Exception("模型缺少贴图");
        if (refs.optString("Physics", "").isEmpty() && new File(dir, "physics3.json").isFile()) {
            refs.put("Physics", "physics3.json");
        }

        List<JSONObject> expressions = new ArrayList<>();
        JSONArray outExpr = new JSONArray();
        JSONArray exprIn = refs.optJSONArray("Expressions");
        if (exprIn != null && exprIn.length() > 0) {
            for (int i = 0; i < exprIn.length(); i++) {
                JSONObject o = exprIn.optJSONObject(i);
                if (o == null) continue;
                String file = o.optString("File", o.optString("Name", ""));
                if (file.isEmpty() || !new File(dir, file).isFile()) continue;
                String name = o.optString("Name", file.replace(".exp3.json", ""));
                if (cfgExpr != null && expressions.size() < cfgExpr.size()) {
                    name = cfgExpr.get(expressions.size());
                }
                outExpr.put(new JSONObject().put("Name", name).put("File", file));
                expressions.add(new JSONObject().put("name", name).put("file", file).put("hotkey", ""));
            }
        } else {
            // VTube Studio 风格：表情是散装文件，自动发现
            File[] kids = dir.listFiles();
            if (kids != null) {
                for (File f : kids) {
                    if (!f.isFile() || !f.getName().toLowerCase().endsWith(".exp3.json")) continue;
                    String name = f.getName().substring(0, f.getName().length() - 10);
                    outExpr.put(new JSONObject().put("Name", name).put("File", f.getName()));
                    expressions.add(new JSONObject().put("name", name).put("file", f.getName()).put("hotkey", ""));
                }
            }
            refs.put("Expressions", outExpr);
        }

        List<JSONObject> motions = new ArrayList<>();
        JSONObject outMot = new JSONObject();
        boolean hasIdle = false;
        JSONObject motIn = refs.optJSONObject("Motions");
        if (motIn != null && motIn.length() > 0) {
            java.util.Iterator<String> it = motIn.keys();
            while (it.hasNext()) {
                String group = it.next();
                JSONArray arr = motIn.optJSONArray(group);
                if (arr == null) continue;
                JSONArray keep = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String file = o.optString("File");
                    if (file.isEmpty() || !new File(dir, file).isFile()) continue;
                    keep.put(o);
                    String mname = file.replace(".motion3.json", "");
                    if (cfgMotion != null && cfgMotion.size() > motions.size()) {
                        mname = cfgMotion.get(motions.size());
                    }
                    JSONObject entry = new JSONObject().put("name", mname)
                            .put("file", file).put("group", group).put("index", i).put("hotkey", "");
                    annotateMotion(c, dir, entry);
                    motions.add(entry);
                    if ("Idle".equalsIgnoreCase(group)) hasIdle = true;
                }
                if (keep.length() > 0) outMot.put(group, keep);
            }
        } else {
            File mdir = new File(dir, "motions");
            if (!mdir.isDirectory()) mdir = dir;
            File[] kids = mdir.listFiles();
            JSONArray idle = new JSONArray(), tap = new JSONArray();
            if (kids != null) {
                java.util.Arrays.sort(kids);
                for (File f : kids) {
                    if (!f.isFile() || !f.getName().toLowerCase().endsWith(".motion3.json")) continue;
                    String raw = f.getName().replace(".motion3.json", "");
                    String rel = mdir.equals(dir) ? f.getName() : "motions/" + f.getName();
                    boolean isIdle = raw.toLowerCase().startsWith("idle");
                    if (isIdle) {
                        idle.put(new JSONObject().put("File", rel).put("FadeInTime", 0.3).put("FadeOutTime", 0.3));
                        hasIdle = true;
                    } else {
                        tap.put(new JSONObject().put("File", rel).put("FadeInTime", 0.3).put("FadeOutTime", 0.3));
                        JSONObject entry = new JSONObject().put("name", raw).put("file", rel)
                                .put("group", "Tap").put("index", tap.length() - 1).put("hotkey", "");
                        annotateMotion(c, dir, entry);
                        motions.add(entry);
                    }
                }
            }
            if (idle.length() > 0) outMot.put("Idle", idle);
            if (tap.length() > 0) outMot.put("Tap", tap);
            refs.put("Motions", outMot);
        }

        writeText(mj, model.toString());
        if (!model.has("Groups")) model.put("Groups", new JSONArray());
        if (!model.has("HitAreas")) model.put("HitAreas", new JSONArray());

        // 缩略图
        String thumb = "";   /* 头像统一用软件图标，见 ModelStore.enrich */

        pairMotions(motions);
        JSONObject cat = new JSONObject();
        cat.put("id", id);
        cat.put("name", display);
        cat.put("subtitle", "用户导入模型");
        cat.put("accent", "#ff77c8");
        cat.put("model", "model3.json");
        cat.put("thumb", thumb);
        cat.put("builtin", false);
        JSONArray ex = new JSONArray();
        for (JSONObject o : expressions) ex.put(o);
        JSONArray mo = new JSONArray();
        for (JSONObject o : motions) mo.put(o);
        cat.put("expressions", ex);
        cat.put("motions", mo);
        cat.put("idle", hasIdle);
        writeText(new File(dir, "_catalog.json"), cat.toString());

        App.diag(c, "import", "ok id=" + id + " name=" + display
                + " expr=" + ex.length() + " motion=" + mo.length());
        return cat;
    }

    /** Cubism 6 的 moc3(v6) 内置 Core 解析不了，但结构兼容 v4：降版本字节后可以正常加载。 */

    /** prepare 失败时的兜底目录：直接列出 model3 里的动作/表情名。 */
    private static JSONObject minimalCatalog(File dst, String id, String display) {
        try {
            File[] kids = dst.listFiles();
            File mj = null;
            if (kids != null) {
                for (File f : kids) {
                    if (f.getName().toLowerCase().endsWith(".model3.json")) { mj = f; break; }
                }
            }
            JSONObject cat = new JSONObject();
            cat.put("id", id);
            cat.put("name", display);
            cat.put("kind", "imported");
            cat.put("builtin", false);
            cat.put("ySign", 1);
            cat.put("res", 3);
            cat.put("fps", 30);
            JSONArray motions = new JSONArray();
            JSONArray exprs = new JSONArray();
            if (mj != null) {
                JSONObject m = new JSONObject(readText(mj));
                JSONObject refs = m.optJSONObject("FileReferences");
                if (refs != null) {
                    JSONObject mg = refs.optJSONObject("Motions");
                    if (mg != null) {
                        java.util.Iterator<String> it = mg.keys();
                        while (it.hasNext()) {
                            String g = it.next();
                            JSONArray arr = mg.optJSONArray(g);
                            if (arr == null) continue;
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.optJSONObject(i);
                                if (o == null) continue;
                                String f = o.optString("File");
                                motions.put(new JSONObject().put("name", f.replace(".motion3.json", ""))
                                        .put("file", f).put("group", g).put("index", i).put("hotkey", ""));
                            }
                        }
                    }
                    JSONArray ea = refs.optJSONArray("Expressions");
                    if (ea != null) {
                        for (int i = 0; i < ea.length(); i++) {
                            JSONObject o = ea.optJSONObject(i);
                            if (o == null) continue;
                            exprs.put(new JSONObject().put("name", o.optString("Name",
                                    o.optString("File"))).put("file", o.optString("File")).put("hotkey", ""));
                        }
                    }
                }
            }
            cat.put("motions", motions);
            cat.put("expressions", exprs);
            writeText(new File(dst, "_catalog.json"), cat.toString());
            return cat;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void patchMocVersion(Context c, File mocFile) {
        try {
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(mocFile, "rw");
            byte[] head = new byte[5];
            raf.readFully(head);
            if (head[0] == 'M' && head[1] == 'O' && head[2] == 'C' && head[3] == '3' && head[4] > 4) {
                int old = head[4];
                raf.seek(4);
                raf.write(4);
                App.diag(c, "import", "moc3 v" + old + " -> v4 (" + mocFile.getName() + ")");
            }
            raf.close();
        } catch (Throwable t) {
            App.diag(c, "import", "moc version patch fail " + t);
        }
    }

    private static void copyTree(File src, File dst) throws Exception {
        if (src.isDirectory()) {
            if (!dst.isDirectory() && !dst.mkdirs()) throw new Exception("无法创建目录");
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(dst, k.getName()));
        } else {
            File parent = dst.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new Exception("无法创建目录");
            InputStream in = new java.io.FileInputStream(src);
            OutputStream out = new FileOutputStream(dst);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
        }
    }

    private static String readText(File f) throws Exception {
        InputStream in = new java.io.FileInputStream(f);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static void writeText(File f, String s) throws Exception {
        FileOutputStream os = new FileOutputStream(f);
        os.write(s.getBytes("UTF-8"));
        os.close();
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
