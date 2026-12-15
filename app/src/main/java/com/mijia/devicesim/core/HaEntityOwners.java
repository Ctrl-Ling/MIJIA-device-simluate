package com.mijia.devicesim.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * v535：一个 HA 实体可以被多台假设备同时映射（房间温湿度、总开关这类天然共享），
 * 但「第 2、3 台再挂同一个实体」时界面要提醒已经被谁占用过，否则两台设备一起动会被当成设备联动。
 *
 * <p>纯计算：建立 实体 → 设备名 的索引，再给映射弹窗、实体选择列表、同型号复制确认框提供文案。
 * 真正的展示留在 UI 层，这段逻辑用 JVM 单测覆盖。
 */
public final class HaEntityOwners {

    /** 提示里最多列几个实体，其余折成「等 N 个」——弹窗一行放不下太多。*/
    private static final int MAX_ITEMS = 3;

    private HaEntityOwners() {
    }

    /** 实体 → 已映射它的设备显示名（排除自己，按设备顺序）。*/
    public static Map<String, List<String>> index(List<SimDevice> devices, String excludeDid) {
        Map<String, List<String>> out = new HashMap<>();
        if (devices == null) return out;
        for (SimDevice d : devices) {
            if (d == null) continue;
            if (excludeDid != null && excludeDid.equals(d.did)) continue;
            List<String> refs = HaMapRefs.ofDevice(d);
            if (refs.isEmpty()) continue;
            String label = label(d);
            for (String e : refs) {
                if (e == null || e.trim().isEmpty()) continue;
                List<String> owners = out.get(e);
                if (owners == null) {
                    owners = new ArrayList<>();
                    out.put(e, owners);
                }
                if (!owners.contains(label)) owners.add(label);
            }
        }
        return out;
    }

    /** 当前 haMap 里被其它设备也映射了的实体（按 haMap 里的出现顺序）。*/
    public static List<String> shared(String haMapRaw, Map<String, List<String>> idx) {
        List<String> out = new ArrayList<>();
        if (idx == null || idx.isEmpty()) return out;
        for (String e : HaMapRefs.of(haMapRaw)) {
            if (idx.containsKey(e) && !out.contains(e)) out.add(e);
        }
        return out;
    }

    /** 一行提醒；没有共享返回空串，调用方据此隐藏这一行。*/
    public static String hint(Map<String, List<String>> idx, Collection<String> entities) {
        if (idx == null || entities == null || entities.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        int total = 0;
        for (String e : entities) {
            List<String> owners = idx.get(e);
            if (owners == null || owners.isEmpty()) continue;
            total++;
            if (parts.size() < MAX_ITEMS) parts.add(e + " 已被" + ownersText(owners));
        }
        if (total == 0) return "";
        StringBuilder sb = new StringBuilder("提醒：");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append("；");
            sb.append(parts.get(i));
        }
        if (total > parts.size()) sb.append("；等 ").append(total).append(" 个实体");
        sb.append("。两台设备动同一个实体会互相带动，确认这是你要的联动。");
        return sb.toString();
    }

    /** 「「客厅除湿机」「阳台除湿机」映射」——列表里也用这半句。*/
    public static String ownersText(List<String> owners) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < owners.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append("「").append(owners.get(i)).append("」");
        }
        sb.append("映射");
        return sb.toString();
    }

    private static String label(SimDevice d) {
        String n = d.name == null ? "" : d.name.trim();
        if (!n.isEmpty()) return n;
        String did = d.did == null ? "" : d.did.trim();
        return did.length() <= 6 ? did : did.substring(did.length() - 6);
    }
}
