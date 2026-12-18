package com.mijia.devicesim.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * v560：型号库的「收藏」与「最近用过的型号」。
 *
 * <p>型号库有一万两千多个型号，翻到某个扫地机型号之后下次还得再翻一遍——
 * 收藏固定住常用的几个，最近则自动留最近看过的 20 个（打开详情或按该型号建过设备都算）。</p>
 *
 * <p>存成一个 {@code model-fav.json}：{@code {"fav":["modelA"],"recent":["modelB"]}}，
 * 顺序即用户看到顺序（收藏按加入先后，最近按时间倒序、新的在前）。文件很小（几百字节），
 * 读写都直接整份覆盖，不做增量。</p>
 */
public final class ModelFavStore {

    private static final String FILE = "model-fav.json";
    /** 最近列表上限：再多人也记不住，留 20 条够回看。*/
    private static final int RECENT_MAX = 20;

    private ModelFavStore() {
    }

    /** 收藏的型号，按加入先后。*/
    public static List<String> favs(Context ctx) {
        return readList(ctx, "fav");
    }

    public static boolean isFav(Context ctx, String model) {
        return model != null && favs(ctx).contains(model);
    }

    /** 切换收藏，返回切换后是否为已收藏。*/
    public static boolean toggleFav(Context ctx, String model) {
        if (ctx == null || model == null || model.trim().isEmpty()) return false;
        JSONObject o = read(ctx);
        List<String> fav = toList(o.optJSONArray("fav"));
        boolean now;
        if (fav.contains(model)) {
            fav.remove(model);
            now = false;
        } else {
            fav.add(0, model);   // 新收藏的排最前，最近加的一眼就能看到
            now = true;
        }
        writeList(o, "fav", fav);
        save(ctx, o);
        return now;
    }

    /** 最近用过（打开详情 / 按该型号建设备）的型号，新的在前。*/
    public static List<String> recents(Context ctx) {
        return readList(ctx, "recent");
    }

    /** 记一次使用：已存在就提到最前，超过上限丢最旧的。*/
    public static void touchRecent(Context ctx, String model) {
        if (ctx == null || model == null || model.trim().isEmpty()) return;
        JSONObject o = read(ctx);
        List<String> recent = toList(o.optJSONArray("recent"));
        recent.remove(model);
        recent.add(0, model);
        while (recent.size() > RECENT_MAX) recent.remove(recent.size() - 1);
        writeList(o, "recent", recent);
        save(ctx, o);
    }

    public static void clearRecents(Context ctx) {
        JSONObject o = read(ctx);
        writeList(o, "recent", new ArrayList<String>());
        save(ctx, o);
    }

    /* ---------- 文件读写 ---------- */

    private static List<String> readList(Context ctx, String key) {
        return toList(read(ctx).optJSONArray(key));
    }

    private static List<String> toList(JSONArray arr) {
        List<String> out = new ArrayList<String>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String m = arr.optString(i, "");
            if (!m.isEmpty() && !out.contains(m)) out.add(m);
        }
        return out;
    }

    private static void writeList(JSONObject o, String key, List<String> list) {
        JSONArray arr = new JSONArray();
        for (String m : new LinkedHashSet<String>(list)) arr.put(m);
        try {
            o.put(key, arr);
        } catch (Throwable ignored) {
        }
    }

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE);
    }

    private static JSONObject read(Context ctx) {
        if (ctx == null) return new JSONObject();
        File f = file(ctx);
        if (!f.isFile() || f.length() == 0) return new JSONObject();
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new JSONObject(new String(bo.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return new JSONObject();   // 文件坏了当空表，下次保存自然重写
        }
    }

    private static void save(Context ctx, JSONObject o) {
        File f = file(ctx);
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable t) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) tmp.delete();
    }

    /** 「收藏 N / 最近 N」那种括号里的数字，供界面拼标题用。*/
    public static int favCount(Context ctx) {
        return favs(ctx).size();
    }

    public static int recentCount(Context ctx) {
        return recents(ctx).size();
    }

    /** 内部：给型号库用的只读快照，避免同一轮刷新里反复读文件。*/
    public static final class Snapshot {
        public final Set<String> fav = new LinkedHashSet<String>();
        public final List<String> recent = new ArrayList<String>();

        public static Snapshot of(Context ctx) {
            Snapshot s = new Snapshot();
            s.fav.addAll(favs(ctx));
            s.recent.addAll(recents(ctx));
            return s;
        }

        /** 最近里的排序位次；不在最近里返回 {@link Integer#MAX_VALUE}。*/
        public int recentRank(String model) {
            int i = recent.indexOf(model);
            return i < 0 ? Integer.MAX_VALUE : i;
        }
    }
}