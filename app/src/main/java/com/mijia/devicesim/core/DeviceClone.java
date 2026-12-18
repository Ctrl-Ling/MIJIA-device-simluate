/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collection;
import java.util.HashSet;

/**
 * v546：整台设备克隆。
 *
 * <p>同型号配十几台时，以前只能一台台新增再对着第一台抄：型号、房间、初始属性、HA 映射、
 * 转发设置各抄一遍。这里按 JSON 往返做深拷贝，再换掉必须唯一的三个字段：</p>
 * <ul>
 *   <li>did：新号，且保证不与现有设备撞；</li>
 *   <li>token / mac：重新生成 —— 两台模拟设备共用一个 miio key 在米家侧会互相顶；</li>
 *   <li>name：原名后加「副本」，重名时自动编号（副本 2、副本 3…），仍走
 *       {@link SimDevice#taggedName} 的「#」前缀。</li>
 * </ul>
 *
 * <p>v547：名字自动编号，连续克隆不会再出现两台都叫「客厅灯 副本」。HA 映射默认原样带过来
 * （「整台」的意思），因为一个实体映射到多台虚拟设备是允许的；但两台同时回读会互相盖，
 * 所以克隆确认框给了「给实体加 _copy 后缀」的选项，由 {@link #suffixEntities} 执行。</p>
 */
public final class DeviceClone {

    private DeviceClone() {
    }

    /** 兼容 v546 的调用：不传现有名字时，名字固定「副本」。*/
    public static SimDevice of(SimDevice src, Collection<String> taken) {
        return of(src, taken, null);
    }

    /**
     * 克隆一台设备；源设备没有型号时返回 null（空壳克隆出来也不能用）。
     *
     * @param src    源设备，不会被修改
     * @param taken  现有全部 did，用来避开撞号
     * @param names  现有全部设备名；非空时按「副本 / 副本 2 / 副本 3…」自动编号
     */
    public static SimDevice of(SimDevice src, Collection<String> taken, Collection<String> names) {
        if (src == null) return null;
        if (src.model == null || src.model.trim().isEmpty()) return null;
        SimDevice d;
        try {
            // 走 JSON 往返：initialProps（含数组）与 extra 都拿到独立副本，
            // 改新设备的属性/映射不会反向影响原设备
            d = SimDevice.fromJson(src.toJson());
        } catch (Throwable t) {
            return null;
        }
        d.did = SimDevice.newDid(taken);
        d.token = SimDevice.newToken();
        d.mac = SimDevice.newMac();
        String base = SimDevice.plainName(src.name, src.model);
        int index = copyIndex(base, names);
        d.name = SimDevice.taggedName(copyName(base, index), src.model);
        d.addedAt = System.currentTimeMillis();
        d.sort = 0;
        // v564：置顶是「这台设备」的属性，不该跟着 JSON 往返落到副本上。
        // 不重置的话，克隆一台钉住的设备会凭空多出一台同样钉在最前的新设备。
        d.pinned = false;
        return d;
    }

    /** 第 index 份副本的名字：1 → 「副本」，2 → 「副本 2」。*/
    static String copyName(String base, int index) {
        return base + " 副本" + (index <= 1 ? "" : " " + index);
    }

    /** 从 1 开始找第一个没被占用的副本编号；names 为空时恒为 1。*/
    public static int copyIndex(String base, Collection<String> names) {
        if (names == null || names.isEmpty()) return 1;
        HashSet<String> takenNames = new HashSet<>();
        for (String n : names) {
            String plain = SimDevice.plainName(n, "");
            if (!plain.isEmpty()) takenNames.add(plain);
        }
        for (int i = 1; i < 999; i++) {
            if (!takenNames.contains(copyName(base, i))) return i;
        }
        return 999;
    }

    /** 副本实体的后缀：第 1 份 {@code _copy}，第 2 份 {@code _copy2}。*/
    public static String entitySuffix(int index) {
        return index <= 1 ? "_copy" : "_copy" + index;
    }

    /**
     * 给克隆设备的 HA 实体统一加后缀，避免与原机指同一个实体。
     *
     * <p>只改 entity 的 object_id 部分（{@code light.kitchen → light.kitchen_copy}），
     * 域名保持不变；同时处理旧版 {@code haEntityId} 字段。返回改了几条。</p>
     */
    public static int suffixEntities(SimDevice d, int index) {
        if (d == null || d.extra == null) return 0;
        String suffix = entitySuffix(index);
        int changed = 0;
        String raw = d.extra.get("haMap");
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw.trim());
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String entity = o.optString("entity", "").trim();
                    if (entity.isEmpty() || entity.endsWith(suffix)) continue;
                    o.put("entity", entity + suffix);
                    changed++;
                }
                if (changed > 0) d.extra.put("haMap", arr.toString());
            } catch (Throwable ignored) {
                // 宽解析失败就当没配，跟模块其它地方对 haMap 的口径一致
            }
        }
        String legacy = d.extra.get(HaMapRefs.K_LEGACY_ENTITY);
        if (legacy != null && !legacy.trim().isEmpty() && !legacy.trim().endsWith(suffix)) {
            d.extra.put(HaMapRefs.K_LEGACY_ENTITY, legacy.trim() + suffix);
            changed++;
        }
        return changed;
    }
}
