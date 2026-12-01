/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:37:10 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地版属性历史（对齐官方 SDS 语义：按秒采样、单设备 1000 条 / 185 天上限）。
 *
 * <p>官方的 SDS 是云端服务，假设备云端不存在，所以这里在宿主进程就地采样：
 * 每次 {@link DeviceStateStore#write} / {@link DeviceStateStore#applyRemote} 落值后，
 * 同一 (did, 属性键) 一秒内只留一条，攒成 JSON 数组交给 Provider 追加。
 * Provider 负责按 did 分组、做 185 天与 1000 条裁剪，界面通过 {@link ConfigChannel#readHistory}
 * 回放。
 *
 * <p>为什么按秒而不是逐条记：滑条拖动会瞬间产生几十次写入，逐条记既没有信息量又把
 * Provider 打爆；官方统计类数据本来就是分钟/秒级粒度。
 */
public final class DeviceHistory {

    private DeviceHistory() {
    }

    /** 同一设备同一属性 1 秒内只记一条（按秒采样语义）。*/
    private static final long MIN_INTERVAL_MS = 1000L;

    /** "did|siid:piid" -> 上次采样时间。*/
    private static final Map<String, Long> sLast = new ConcurrentHashMap<>();

    /** 记一条属性变化；失败只打 verbose 日志，绝不影响面板主链路。*/
    public static void record(Context ctx, String did, String key, Object value) {
        if (ctx == null || did == null || did.isEmpty() || key == null || key.isEmpty()) return;
        long now = System.currentTimeMillis();
        String slot = did + "|" + key;
        Long prev = sLast.get(slot);
        if (prev != null && now - prev < MIN_INTERVAL_MS) return;
        sLast.put(slot, now);
        try {
            JSONObject one = new JSONObject();
            one.put("t", now);
            one.put("k", key);
            one.put("v", value == null ? JSONObject.NULL : value);
            JSONArray arr = new JSONArray();
            arr.put(one);
            ConfigChannel.appendHistory(ctx, did, arr.toString());
        } catch (Throwable t) {
            Log.v("属性历史写入跳过: " + t);
        }
    }

    /** 设备被删除/重置时丢掉采样节流表（历史本身保留，官方删除语义里历史是可查的）。*/
    public static void forget(String did) {
        if (did == null || did.isEmpty()) return;
        String prefix = did + "|";
        sLast.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** 一条历史记录。*/
    public static final class Entry {
        public long time;
        public String key = "";
        public Object value;

        public String valueText() {
            return value == null || value == JSONObject.NULL ? "-" : String.valueOf(value);
        }
    }

    /** 读某台设备的历史（按时间升序）；没有就返回空表。*/
    public static List<Entry> load(Context ctx, String did) {
        List<Entry> out = new ArrayList<>();
        if (ctx == null || did == null || did.isEmpty()) return out;
        String json = ConfigChannel.readHistory(ctx, did);
        if (json == null || json.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject one = arr.optJSONObject(i);
                if (one == null) continue;
                Entry e = new Entry();
                e.time = one.optLong("t", 0L);
                e.key = one.optString("k", "");
                e.value = one.opt("v");
                out.add(e);
            }
        } catch (Throwable t) {
            Log.w("属性历史解析失败 did=" + did + ": " + t);
        }
        return out;
    }
}
