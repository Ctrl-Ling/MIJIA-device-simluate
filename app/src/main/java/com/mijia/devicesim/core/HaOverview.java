/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-11
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v544：HA 映射总览的数据整理。
 *
 * <p>映射以前只能一台台设备点进编辑页看，想知道「哪台没绑」「哪个实体被两台抢着绑」得翻遍整张设备表。
 * 这里把每台的 haMap 摊平成可渲染的行，顺带算出结构有问题的条目和跨设备共用的实体。</p>
 *
 * <p>纯解析，不碰网络也不写配置，本地单测可直接跑。</p>
 */
public final class HaOverview {

    /** 一条映射：米家属性 → HA 实体。*/
    public static final class Entry {
        public final String key;
        public final String entity;
        /** read=false：只下发不回读。*/
        public final boolean readOnly;
        /** 结构有问题，运行时不生效（缺 key / 格式不对 / 实体不是 domain.object）。*/
        public final boolean broken;

        Entry(String key, String entity, boolean readOnly, boolean broken) {
            this.key = key;
            this.entity = entity;
            this.readOnly = readOnly;
            this.broken = broken;
        }
    }

    /** 一台设备及其映射。没绑过映射的设备 entries 为空（界面上照样列出来，好知道它漏了）。*/
    public static final class DeviceRow {
        public final SimDevice device;
        public final List<Entry> entries;
        public final int broken;

        DeviceRow(SimDevice device, List<Entry> entries, int broken) {
            this.device = device;
            this.entries = entries;
            this.broken = broken;
        }

        public boolean mapped() {
            return !entries.isEmpty();
        }

        public String title() {
            String room = device == null || device.roomName == null ? "" : device.roomName.trim();
            String name = device == null || device.name == null ? "" : device.name.trim();
            return room.isEmpty() ? name : room + " · " + name;
        }
    }

    /** 被两台及以上设备引用的实体。*/
    public static final class SharedEntity {
        public final String entity;
        public final List<String> deviceNames;

        SharedEntity(String entity, List<String> deviceNames) {
            this.entity = entity;
            this.deviceNames = deviceNames;
        }
    }

    public static final class Summary {
        public final List<DeviceRow> devices;
        public final List<SharedEntity> shared;
        /** 有映射的设备台数。*/
        public final int mapped;
        /** 映射条目总数。*/
        public final int entries;
        /** 结构有问题的条目数。*/
        public final int broken;

        Summary(List<DeviceRow> devices, List<SharedEntity> shared, int mapped, int entries,
                int broken) {
            this.devices = devices;
            this.shared = shared;
            this.mapped = mapped;
            this.entries = entries;
            this.broken = broken;
        }
    }

    private HaOverview() {
    }

    public static Summary build(List<SimDevice> devices) {
        List<DeviceRow> rows = new ArrayList<>();
        Map<String, List<String>> owners = new LinkedHashMap<>();
        int mapped = 0;
        int total = 0;
        int brokenAll = 0;
        if (devices != null) {
            for (SimDevice d : devices) {
                if (d == null) continue;
                List<Entry> list = parse(HaBridgeMap.raw(d));
                int broken = 0;
                for (Entry e : list) {
                    if (e.broken) broken++;
                    if (!e.broken) {
                        List<String> names = owners.get(e.entity);
                        if (names == null) {
                            names = new ArrayList<>();
                            owners.put(e.entity, names);
                        }
                        String n = d.name == null ? "" : d.name.trim();
                        if (!n.isEmpty() && !names.contains(n)) names.add(n);
                    }
                }
                rows.add(new DeviceRow(d, list, broken));
                if (!list.isEmpty()) mapped++;
                total += list.size();
                brokenAll += broken;
            }
        }
        List<SharedEntity> shared = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : owners.entrySet()) {
            if (e.getValue().size() >= 2) shared.add(new SharedEntity(e.getKey(), e.getValue()));
        }
        return new Summary(rows, shared, mapped, total, brokenAll);
    }

    /**
     * 解析单台设备的 haMap。
     *
     * <p>兼容 v392 前的旧字段：没有 haMap 但有 {@code haEntityId} 时，按「没写属性名」的一条算 —
     * 这种老配置运行时靠单实体回读，界面上要能看见它在绑着什么。</p>
     */
    public static List<Entry> parse(String raw) {
        List<Entry> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw.trim());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("key", "").trim();
                String entity = o.optString("entity", "").trim();
                boolean readOnly = "false".equalsIgnoreCase(o.optString("read", "true").trim());
                boolean broken = !validKey(key) || !validEntity(entity);
                out.add(new Entry(key, entity, readOnly, broken));
            }
        } catch (Throwable ignored) {
            // 宽 JSON 解析失败当「没配」，跟模块其它地方对 haMap 的宽松口径一致
        }
        return out;
    }

    /** key 必须是 siid:piid 两段数字（动作类走 siid:aiid，也在这套格式里）。*/
    static boolean validKey(String key) {
        if (key == null) return false;
        String[] p = key.split(":");
        if (p.length != 2) return false;
        return digits(p[0]) && digits(p[1]);
    }

    /** 实体必须是 domain.object_id 形态，空串/服务名/占位符都不算。*/
    static boolean validEntity(String entity) {
        if (entity == null) return false;
        String t = entity.trim();
        int dot = t.indexOf('.');
        return dot > 0 && dot < t.length() - 1;
    }

    private static boolean digits(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    /** 取设备的 haMap 原文（不引入 bridge 包依赖的薄封装）。*/
    private static final class HaBridgeMap {
        static String raw(SimDevice d) {
            if (d == null || d.extra == null) return "";
            String raw = d.extra.get("haMap");
            if (raw != null && !raw.trim().isEmpty()) return raw;
            String legacy = d.extra.get(HaMapRefs.K_LEGACY_ENTITY);
            if (legacy == null || legacy.trim().isEmpty()) return "";
            try {
                JSONObject o = new JSONObject();
                o.put("key", "");
                o.put("entity", legacy.trim());
                JSONArray arr = new JSONArray();
                arr.put(o);
                return arr.toString();
            } catch (Throwable ignored) {
                return "";
            }
        }
    }
}
