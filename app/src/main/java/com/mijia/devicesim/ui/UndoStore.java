/*
 * Author: Ctrl-Ling
 * Last Modified At: 2026-12-15
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.content.SharedPreferences;

import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v562：把首页「撤销」栈落到磁盘上。
 *
 * <p>以前撤销栈只是一个内存 ArrayDeque：误删之后只要 App 被系统杀过（这个模块常年挂后台，
 * 太容易发生），撤销条就凭空消失，而隔壁「恢复上一版配置」却能跨重启用三份备份 —— 同一类
 * 「后悔药」两种寿命，用户根本猜不到哪一颗还在。这里把最近两步抄到 SharedPreferences，
 * 冷启动后仍可点。</p>
 *
 * <p>为什么只留两步：一条 undo 里可能带着整份设备序列（拖拽快照）和删掉的整台设备 JSON，
 * 五步全存会让文件到几百 KB。两步覆盖了「手滑删了/刚改错」这类真实场景，更早的还能靠
 * 三份上一版备份捞。</p>
 *
 * <p>序列化只依赖 did 与字段快照，不存对象引用：读回来照旧按 did 定位，和内存里的撤销
 * 走完全同一条 {@code doUndo()} 路径。</p>
 *
 * <p>v563 补两件事：<b>世代校验</b>（落盘时记下配置的指纹，冷启动读回时对不上就把「整表顺序」
 * 这类快照丢掉，只留按 did 回填的部分，免得用旧快照覆盖进程死后的改动）与<b>后台序列化</b>
 * （每次 pushUndo 都会把最近两步重写一遍，含整表 order，设备多时是几十上百 KB 的活，
 * 不该压在一次拖拽松手的帧上）。</p>
 */
final class UndoStore {

    private UndoStore() {
    }

    private static final String PREFS = "undo_stack";
    private static final String KEY = "steps";
    /** 落盘步数上限。
     *
     *  <p>v568：故意比 {@link MainActivity#UNDO_DEPTH} 小 —— 内存里能退 5 步，但写盘的只有
     *  最近 2 步（每步含整表 order，设备多时一个就上百 KB）。启动恢复后再压栈，超出的部分
     *  本来就到不了栈顶，写多了只是白占 prefs。</p>*/
    static final int PERSIST_DEPTH = 2;
    /** 单个快照超过这个体积就不落盘（设备特别多时，宁可不持久化也不写一堆字节）。*/
    private static final int MAX_BYTES = 512 * 1024;

    /** 写盘（含序列化）都在这个线程上做，调用方只负责把最近两步的引用抄过来。*/
    private static final ExecutorService WRITE_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "undo-store");
        t.setDaemon(true);
        return t;
    });

    /**
     * 配置「世代」指纹：设备数 + did 集合的摘要。
     *
     * <p>不看名字/房间/映射 —— 那些改动恰恰是撤销要回填的东西，把它们算进指纹会让
     * 正常的撤销被误判成过期。这里只回答一个问题：还能不能确认「这一串 did 没变过」。</p>
     */
    private static String generationOf(com.mijia.devicesim.core.SimConfig cfg) {
        if (cfg == null || cfg.devices == null) return "";
        List<String> dids = new ArrayList<String>(cfg.devices.size());
        for (com.mijia.devicesim.core.SimDevice d : cfg.devices) {
            if (d != null && d.did != null) dids.add(d.did);
        }
        Collections.sort(dids);
        return dids.size() + ":" + String.valueOf(dids.toString().hashCode());
    }

    /** 一步操作 → JSON。字段名跟 BatchUndo 的字段一一对应。*/
    static JSONObject toJson(MainActivity.BatchUndo u, String gen) throws Exception {
        JSONObject o = new JSONObject();
        o.put("label", u.label);
        // v563：这一条是按哪个「设备集合」拍的快照，读回时用来判断还能不能整表还原
        if (gen != null && !gen.isEmpty()) o.put("gen", gen);
        o.put("renamed", u.renamed);
        putMap(o, "rooms", u.rooms);
        putMap(o, "enabled", u.enabled);
        putMap(o, "models", u.models);
        putMap(o, "devicesBefore", u.devicesBefore);
        JSONArray removed = new JSONArray();
        for (SimDevice d : u.removed) removed.put(d.toJson());
        o.put("removed", removed);
        JSONArray at = new JSONArray();
        for (Integer i : u.removedAt) at.put(i == null ? 0 : i.intValue());
        o.put("removedAt", at);
        if (u.order != null) {
            JSONArray order = new JSONArray();
            for (SimDevice d : u.order) order.put(d.toJson());
            o.put("order", order);
        }
        if (!u.stateBefore.isEmpty()) {
            JSONObject sb = new JSONObject();
            for (Map.Entry<String, Map<String, Object>> e : u.stateBefore.entrySet()) {
                JSONObject one = new JSONObject();
                for (Map.Entry<String, Object> kv : e.getValue().entrySet()) {
                    one.put(kv.getKey(), kv.getValue() == null ? JSONObject.NULL : kv.getValue());
                }
                sb.put(e.getKey(), one);
            }
            o.put("stateBefore", sb);
        }
        if (u.restoreJson != null) o.put("restoreJson", u.restoreJson);
        if (u.restoreExtras != null) o.put("restoreExtras", u.restoreExtras);
        if (u.restoreVoice != null) o.put("restoreVoice", u.restoreVoice);
        o.put("voiceRemoved", u.voiceRemoved);
        return o;
    }

    private static void putMap(JSONObject o, String name, Map<String, ?> src) throws Exception {
        if (src == null || src.isEmpty()) return;
        JSONObject m = new JSONObject();
        for (Map.Entry<String, ?> e : src.entrySet()) {
            m.put(e.getKey(), e.getValue() == null ? JSONObject.NULL : e.getValue());
        }
        o.put(name, m);
    }

    /** JSON → 一步操作；坏数据返回 null，不让一条坏记录把整栈读废。*/
    static MainActivity.BatchUndo fromJson(JSONObject o) {
        if (o == null) return null;
        try {
            MainActivity.BatchUndo u = new MainActivity.BatchUndo(o.optString("label", "上次操作"));
            u.renamed = o.optBoolean("renamed", false);
            readInto(o.optJSONObject("rooms"), u.rooms);
            JSONObject en = o.optJSONObject("enabled");
            if (en != null) {
                java.util.Iterator<String> it = en.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    u.enabled.put(k, en.optBoolean(k, true));
                }
            }
            readInto(o.optJSONObject("models"), u.models);
            readInto(o.optJSONObject("devicesBefore"), u.devicesBefore);
            JSONArray removed = o.optJSONArray("removed");
            JSONArray removedAt = o.optJSONArray("removedAt");
            if (removed != null) {
                for (int i = 0; i < removed.length(); i++) {
                    JSONObject d = removed.optJSONObject(i);
                    if (d == null) continue;
                    u.removed.add(SimDevice.fromJson(d));
                    int at = removedAt != null ? removedAt.optInt(i, 0) : 0;
                    u.removedAt.add(at);
                }
            }
            JSONArray order = o.optJSONArray("order");
            if (order != null) {
                u.order = new ArrayList<SimDevice>();
                for (int i = 0; i < order.length(); i++) {
                    JSONObject d = order.optJSONObject(i);
                    if (d != null) u.order.add(SimDevice.fromJson(d));
                }
            }
            JSONObject sb = o.optJSONObject("stateBefore");
            if (sb != null) {
                java.util.Iterator<String> it = sb.keys();
                while (it.hasNext()) {
                    String did = it.next();
                    JSONObject one = sb.optJSONObject(did);
                    if (one == null) continue;
                    Map<String, Object> vals = new LinkedHashMap<String, Object>();
                    java.util.Iterator<String> k2 = one.keys();
                    while (k2.hasNext()) {
                        String k = k2.next();
                        vals.put(k, one.opt(k));
                    }
                    u.stateBefore.put(did, vals);
                }
            }
            if (o.has("restoreJson")) u.restoreJson = o.optString("restoreJson", null);
            if (o.has("restoreExtras")) u.restoreExtras = o.optString("restoreExtras", null);
            if (o.has("restoreVoice")) u.restoreVoice = o.optString("restoreVoice", null);
            u.voiceRemoved = o.optBoolean("voiceRemoved", false);
            return u;
        } catch (Throwable t) {
            Log.v("撤销快照读回失败: " + t);
            return null;
        }
    }

    private static void readInto(JSONObject src, Map<String, String> dst) {
        if (src == null) return;
        java.util.Iterator<String> it = src.keys();
        while (it.hasNext()) {
            String k = it.next();
            dst.put(k, src.optString(k, null));
        }
    }

    /**
     * 栈（新→旧）写盘；只存前 {@link #PERSIST_DEPTH} 步，超体积就算了。
     *
     * <p>调用方在 UI 线程，但序列化搬到 {@link #WRITE_EXEC}：这里只把最近两步的<b>引用</b>
     * 抄进一个短列表（拷贝的是引用，不是设备 JSON），真正的 toJson 与体积判断都在后台。</p>
     */
    static void save(Context ctx, Iterable<MainActivity.BatchUndo> stack,
                     com.mijia.devicesim.core.SimConfig cfg) {
        if (ctx == null || stack == null) return;
        final Context app = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        final List<MainActivity.BatchUndo> top = new ArrayList<MainActivity.BatchUndo>(PERSIST_DEPTH);
        for (MainActivity.BatchUndo u : stack) {
            if (top.size() >= PERSIST_DEPTH) break;
            top.add(u);
        }
        final String gen = generationOf(cfg);
        WRITE_EXEC.execute(() -> {
            try {
                JSONArray arr = new JSONArray();
                for (MainActivity.BatchUndo u : top) arr.put(toJson(u, gen));
                String json = arr.toString();
                if (json.getBytes("UTF-8").length > MAX_BYTES) {
                    prefs(app).edit().remove(KEY).apply();
                    return;
                }
                prefs(app).edit().putString(KEY, json).apply();
            } catch (Throwable t) {
                Log.v("撤销快照写盘跳过: " + t);
            }
        });
    }

    /**
     * 读回上次进程留下的撤销栈（新→旧）；没有或全坏返回空表。
     *
     * <p>v563：设备集合跟落盘时不一样（中途导过配置、加过设备）就把「整表顺序还原」丢掉 ——
     * 那张表是旧世代的完整切片，照着铺回去会把进程死后新增的设备抹掉。其余按 did 回填的
     * 部分（删了谁、改过谁的房间/开关/型号）仍然安全，保留。</p>
     */
    static List<MainActivity.BatchUndo> load(Context ctx, com.mijia.devicesim.core.SimConfig cfg) {
        List<MainActivity.BatchUndo> out = new ArrayList<MainActivity.BatchUndo>();
        if (ctx == null) return out;
        try {
            String json = prefs(ctx).getString(KEY, null);
            if (json == null || json.trim().isEmpty()) return out;
            JSONArray arr = new JSONArray(json);
            final String now = generationOf(cfg);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                MainActivity.BatchUndo u = fromJson(o);
                if (u == null || u.isEmpty()) continue;
                String gen = o == null ? null : o.optString("gen", null);
                boolean sameGen = gen != null && gen.equals(now);
                if (!sameGen && u.order != null) {
                    // 旧世代的整表顺序不可信：只留它顺带记录的「删除回填」等信息
                    u.order = null;
                    if (u.removed.isEmpty() && u.devicesBefore.isEmpty()
                            && u.rooms.isEmpty() && u.enabled.isEmpty()
                            && u.models.isEmpty() && u.stateBefore.isEmpty()) {
                        continue;
                    }
                }
                out.add(u);
            }
        } catch (Throwable t) {
            Log.v("撤销快照读取失败: " + t);
        }
        return out;
    }

    /* ---------- 跨页面交接（v565） ---------- */

    /**
     * 详情页做的动作（重置状态 / 置顶）也算「一次操作」，但撤销条挂在首页上。
     *
     * <p>以前详情页这两件事直接落库、不留痕迹：首页同一个「重置状态」能撤销，进来点就没有，
     * 确认框里「重置后可以点底部撤销」这句话在详情页是假的。这里把待认领的一步写到
     * SharedPreferences，首页 onResume 时收进撤销栈 —— 用的还是同一条 {@code doUndo()}。</p>
     */
    private static final String KEY_PENDING = "pending";
    /** 最多攒几步：不能超过撤销栈本身的上限，否则交接过来的步骤压栈时会被直接丢弃。*/
    private static final int PENDING_DEPTH = Math.min(3, MainActivity.UNDO_DEPTH);

    static void savePending(Context ctx, MainActivity.BatchUndo u, String gen) {
        if (ctx == null || u == null || u.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray();
            String old = prefs(ctx).getString(KEY_PENDING, null);
            if (old != null && !old.trim().isEmpty()) arr = new JSONArray(old);
            arr.put(toJson(u, gen));
            while (arr.length() > PENDING_DEPTH) arr.remove(0);
            prefs(ctx).edit().putString(KEY_PENDING, arr.toString()).apply();
        } catch (Throwable t) {
            Log.v("交接撤销快照失败: " + t);
        }
    }

    /** 取走全部待认领的步骤（旧→新，调用方按顺序压栈）；取完即清。*/
    static List<MainActivity.BatchUndo> takePending(Context ctx) {
        List<MainActivity.BatchUndo> out = new ArrayList<MainActivity.BatchUndo>();
        if (ctx == null) return out;
        try {
            SharedPreferences p = prefs(ctx);
            String raw = p.getString(KEY_PENDING, null);
            if (raw == null || raw.trim().isEmpty()) return out;
            p.edit().remove(KEY_PENDING).apply();
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                MainActivity.BatchUndo u = fromJson(arr.optJSONObject(i));
                if (u != null && !u.isEmpty()) out.add(u);
            }
        } catch (Throwable t) {
            Log.v("交接撤销快照读回失败: " + t);
        }
        return out;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}