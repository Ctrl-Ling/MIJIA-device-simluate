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
        /** 米家属性 siid:piid，对应 haMap 条目里的 prop 字段。*/
        public final String prop;
        public final String entity;
        /** read=false：只下发不回读。*/
        public final boolean readOnly;
        /** 结构有问题，运行时不生效（缺 prop / 格式不对 / 实体不是 domain.object / prop 重复）。*/
        public final boolean broken;
        /** 具体原因（与编辑页保存前自查同一套文案），没问题时为空串。*/
        public final String issue;

        Entry(String prop, String entity, boolean readOnly, boolean broken, String issue) {
            this.prop = prop;
            this.entity = entity;
            this.readOnly = readOnly;
            this.broken = broken;
            this.issue = issue;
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
     * v546：按关键词过滤设备行 —— 设备名 / 房间 / 实体 / 属性都参与匹配。
     *
     * <p>纯函数，方便单测；空关键词（含 null）原样返回。</p>
     */
    public static List<DeviceRow> filter(List<DeviceRow> rows, String keyword) {
        return filter(rows, keyword, MODE_ALL, null);
    }

    public static final int MODE_ALL = 0;
    /** 只看结构有问题（运行时不生效）的设备。*/
    public static final int MODE_BROKEN = 1;
    /** 只看映射里有「被多台设备共用实体」的设备。*/
    public static final int MODE_SHARED = 2;
    /** 只看还没绑任何 HA 实体的设备（v548）。*/
    public static final int MODE_UNMAPPED = 3;

    /**
     * v547：关键词 + 筛选胶囊组合过滤。
     *
     * @param shared {@link Summary#shared}，MODE_SHARED 时用来判断设备是否命中共用实体
     */
    public static List<DeviceRow> filter(List<DeviceRow> rows, String keyword, int mode,
                                         List<SharedEntity> shared) {
        List<DeviceRow> out = new ArrayList<>();
        if (rows == null) return out;
        String q = keyword == null ? "" : keyword.trim().toLowerCase(java.util.Locale.ROOT);
        java.util.Set<String> sharedEntities = new java.util.HashSet<>();
        if (mode == MODE_SHARED && shared != null) {
            for (SharedEntity se : shared) {
                if (se != null && se.entity != null) sharedEntities.add(se.entity);
            }
        }
        for (DeviceRow r : rows) {
            if (r == null) continue;
            if (!q.isEmpty() && !matches(r, q)) continue;
            if (mode == MODE_BROKEN && r.broken <= 0) continue;
            if (mode == MODE_SHARED && !touches(r, sharedEntities)) continue;
            if (mode == MODE_UNMAPPED && r.mapped()) continue;
            out.add(r);
        }
        return out;
    }

    /** 一条映射都没绑的设备台数。*/
    public static int unmappedDevices(List<DeviceRow> rows) {
        int n = 0;
        if (rows == null) return 0;
        for (DeviceRow r : rows) if (r != null && !r.mapped()) n++;
        return n;
    }

    /** 至少有一条结构问题的设备台数（胶囊上的计数用这个，不用条目数）。*/
    public static int brokenDevices(List<DeviceRow> rows) {
        int n = 0;
        if (rows == null) return 0;
        for (DeviceRow r : rows) if (r != null && r.broken > 0) n++;
        return n;
    }

    private static boolean touches(DeviceRow r, java.util.Set<String> sharedEntities) {
        for (Entry e : r.entries) {
            if (!e.broken && sharedEntities.contains(e.entity)) return true;
        }
        return false;
    }

    private static boolean matches(DeviceRow r, String q) {
        if (r == null) return false;
        if (r.title().toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
        for (Entry e : r.entries) {
            if (e.entity.toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
            if (e.prop.toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
            if (!e.issue.isEmpty() && e.issue.toLowerCase(java.util.Locale.ROOT).contains(q)) return true;
        }
        return false;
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
            java.util.Set<String> props = new java.util.HashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                // v546：字段名以 HaAutoMapper 实际写入的为准 —— prop，不是 key。
                // 之前读 key，导致每条映射都被判成结构有问题，和编辑页口径也对不上。
                String prop = o.optString("prop", "").trim();
                String entity = o.optString("entity", "").trim();
                boolean readOnly = "false".equalsIgnoreCase(o.optString("read", "true").trim());
                List<String> issues = HaMapRule.issuesOf(o);
                String issue = issues.isEmpty() ? "" : issues.get(0);
                if (issue.isEmpty() && !prop.isEmpty() && props.contains(prop)) {
                    issue = "prop " + prop + " 重复映射，只有最后一条会生效";
                }
                if (!prop.isEmpty()) props.add(prop);
                out.add(new Entry(prop, entity, readOnly, !issue.isEmpty(), issue));
            }
        } catch (Throwable ignored) {
            // 宽 JSON 解析失败当「没配」，跟模块其它地方对 haMap 的宽松口径一致
        }
        return out;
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
                o.put("prop", "");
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
