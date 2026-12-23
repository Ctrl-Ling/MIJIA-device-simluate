/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 21:16:00 +08:00
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * 属性历史在「备份还原」这一侧的纯逻辑（v685）。
 *
 * <p>历史在 Provider 里是 append-only 行日志，还原只能走「按台追加」。追加前必须先把
 * 备份里<b>已经有</b>的采样点剔掉：同一份备份导两次，曲线上的点会翻倍、时间轴出现重叠，
 * 看起来像「历史乱了」。判重键是 {@code t + k}（同一台设备同一时刻同一属性只该有一个值）。
 *
 * <p>本类不碰文件也不碰 Binder，方便 JVM 单测。
 */
public final class HistoryLog {

    private HistoryLog() {
    }

    /**
     * 从 {@code incoming} 里挑出 {@code existing} 没有的采样点。
     *
     * @param existingJson 设备现有的历史（{@code [{"t","k","v"}]}），null/空按「一条都没有」
     * @param incomingJson 备份里的同一台设备历史，null/空返回空数组串
     * @return 可以直接 append 的 JSON 数组串；解析失败按「都算新的」返回空串，让调用方跳过
     */
    public static String filterNew(String existingJson, String incomingJson) {
        JSONArray in = parse(incomingJson);
        if (in == null) return "";
        Set<String> seen = keys(parse(existingJson));
        JSONArray out = new JSONArray();
        for (int i = 0; i < in.length(); i++) {
            JSONObject o = in.optJSONObject(i);
            if (o == null) continue;
            String k = key(o);
            if (k.isEmpty()) continue;
            if (!seen.add(k)) continue;
            out.put(o);
        }
        return out.toString();
    }

    /** 数组里有效采样点的条数（给备份种子数报数用）。*/
    public static int count(String json) {
        JSONArray arr = parse(json);
        return arr == null ? 0 : arr.length();
    }

    private static JSONArray parse(String json) {
        if (json == null) return null;
        String s = json.trim();
        if (s.isEmpty()) return null;
        if (s.charAt(0) != '[') return null;
        try {
            return new JSONArray(s);
        } catch (Throwable bad) {
            return null;
        }
    }

    private static Set<String> keys(JSONArray arr) {
        Set<String> set = new HashSet<>();
        if (arr == null) return set;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String k = key(o);
            if (!k.isEmpty()) set.add(k);
        }
        return set;
    }

    /** 判重键：时刻 + 属性名。时刻缺失的点一律不参与（宁可重复也不能丢不掉的点）。*/
    private static String key(JSONObject o) {
        long t = o.optLong("t", -1L);
        if (t < 0L) return "";
        String k = o.optString("k", "");
        if (k == null || k.isEmpty()) return "";
        return t + "|" + k;
    }
}
