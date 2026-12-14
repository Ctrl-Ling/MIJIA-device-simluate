package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Set;

/**
 * v555：清理 haMap 里运行时不生效的条目。
 *
 * <p>两类：结构问题（缺 prop / entity 格式不对 / prop 重复），以及 HA 里已经找不到的实体。
 * 只删坏条目，不动同一条设备上的其它映射；调用方负责在删除前确认、删除后保存配置。
 */
public final class HaMapCleanup {

    private HaMapCleanup() {
    }

    /**
     * @param haIds  HA 当前实体 id 清单；null 表示这次没连上 HA，只清结构问题
     * @param dryRun 只统计不修改
     * @return 会被清掉的条数
     */
    public static int cleanDead(List<SimDevice> devices, Set<String> haIds, boolean dryRun) {
        if (devices == null) return 0;
        int removed = 0;
        for (SimDevice d : devices) {
            if (d == null || d.extra == null) continue;
            String raw = d.extra.get("haMap");
            if (raw == null || raw.trim().isEmpty()) continue;
            try {
                JSONArray arr = new JSONArray(raw.trim());
                JSONArray kept = new JSONArray();
                int deviceRemoved = 0;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String entity = o.optString("entity", "").trim();
                    boolean structural = !HaMapRule.issuesOf(o).isEmpty();
                    boolean missing = haIds != null && !entity.isEmpty() && !haIds.contains(entity);
                    if (structural || missing) {
                        removed++;
                        deviceRemoved++;
                    } else {
                        kept.put(o);
                    }
                }
                if (!dryRun && deviceRemoved > 0) {
                    d.extra.put("haMap", kept.toString());
                }
            } catch (Throwable ignored) {
                // 整段 JSON 坏掉时保留原样，交给编辑页/体检提示，不在清理里静默吞掉
            }
        }
        return removed;
    }
}
