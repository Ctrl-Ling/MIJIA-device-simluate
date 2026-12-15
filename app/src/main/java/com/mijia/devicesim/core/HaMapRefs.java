/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-11 14:10:00 +08:00
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * haMap 里引用到的 HA 实体清单（v532）。
 *
 * <p>给一键体检验「映射指向的实体在 HA 里是否还在」。以前体检只测地址/令牌通不通，
 * 实体被改名、删除或粘贴时写错一个字母，米家侧的操作就被静默丢弃：面板照常响应、
 * HA 一动不动，体检却仍是绿灯。这里把引用点集中解析出来，只做纯字符串/JSON 处理，
 * 不碰网络也不碰配置，方便单测。
 */
public final class HaMapRefs {

    private HaMapRefs() {
    }

    /** 旧版单映射字段：没配 haMap 的老设备可能还留着它。*/
    public static final String K_LEGACY_ENTITY = "haEntityId";

    /** 从 haMap 原文收集实体 ID（去重、保序）。解析失败按「没引用」处理，与模块其它地方口径一致。*/
    public static List<String> of(String haMapRaw) {
        Set<String> out = new LinkedHashSet<String>();
        if (haMapRaw == null || haMapRaw.trim().isEmpty()) return new ArrayList<String>();
        try {
            JSONArray arr = new JSONArray(haMapRaw.trim());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                add(out, o.optString("entity", ""));
                // caseMap：米家一个枚举值 ↔ HA 多个独立开关，每个 case 也是一条实体引用
                String caseMap = o.optString("caseMap", "");
                if (caseMap.isEmpty()) continue;
                for (String item : caseMap.split(",")) {
                    String[] kv = item.split("=", 2);
                    if (kv.length != 2) continue;
                    String[] parts = kv[1].split("\\|");
                    if (parts.length > 0) add(out, parts[0]);
                }
            }
        } catch (Throwable ignored) {
            // 宽 JSON 解析失败就当没引用：体检是提示性检查，不该因为一台脏配置整项报错
        }
        return new ArrayList<String>(out);
    }

    /** 一台设备引用的全部实体：haMap 优先，没有 haMap 时再看旧单映射字段。*/
    public static List<String> ofDevice(SimDevice dev) {
        List<String> out = new ArrayList<String>();
        if (dev == null || dev.extra == null) return out;
        out.addAll(of(dev.extra.get("haMap")));
        String legacy = dev.extra.get(K_LEGACY_ENTITY);
        if (legacy != null) {
            String t = legacy.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    private static void add(Set<String> out, String raw) {
        if (raw == null) return;
        String t = raw.trim();
        if (t.isEmpty()) return;
        // 只收 entity_id 形态（domain.object_id）；空串、服务名、占位符都不算引用
        if (t.indexOf('.') <= 0) return;
        out.add(t);
    }
}
