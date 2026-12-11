/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.core;

import java.util.Collection;

/**
 * v546：整台设备克隆。
 *
 * <p>同型号配十几台时，以前只能一台台新增再对着第一台抄：型号、房间、初始属性、HA 映射、
 * 转发设置各抄一遍。这里按 JSON 往返做深拷贝，再换掉必须唯一的三个字段：</p>
 * <ul>
 *   <li>did：新号，且保证不与现有设备撞；</li>
 *   <li>token / mac：重新生成 —— 两台模拟设备共用一个 miio key 在米家侧会互相顶；</li>
 *   <li>name：原名后加「副本」，新设备仍走 {@link SimDevice#taggedName} 的「#」前缀。</li>
 * </ul>
 *
 * <p>HA 映射会一起带过来（这是「整台」的意思），但两台设备指同一个 HA 实体会互相盖，
 * 克隆后要改实体名 —— 界面在确认框里提示，映射总览页也会列成共用实体。</p>
 */
public final class DeviceClone {

    private DeviceClone() {
    }

    /**
     * 克隆一台设备；源设备没有型号时返回 null（空壳克隆出来也不能用）。
     *
     * @param src     源设备，不会被修改
     * @param taken   现有全部 did，用来避开撞号
     */
    public static SimDevice of(SimDevice src, Collection<String> taken) {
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
        d.name = SimDevice.taggedName(base + " 副本", src.model);
        d.addedAt = System.currentTimeMillis();
        d.sort = 0;
        return d;
    }
}
