/*
 * v463：空调「切模式 / 开机 → 风速收回自动」的判定（纯 Java，可 JVM 单测）
 */
package com.mijia.devicesim.logic;


/**
 * 风速自动收回的三个条件：切工作模式、每次开机、以及「只收一次」。
 *
 * <p>为什么不直接把整条规则都放开：电源规则（米家 2:1 那个 switch on/off）
 * 每次开关都会走一遍，如果关机也发 set_fan_mode，HA 对已经 off 的 climate
 * 设置风速常报 400；而如果每次状态回读都重置，用户手动调好的风速会被一直打回自动。
 *
 * <p>所以这里只回答两个问题：这条规则该不该参与联动、这次是不是关机。
 * 「是不是真的变了一次」交给 {@link #changed(Object, Object)} 用上次缓存判。
 */
public final class FanResetRule {

    private FanResetRule() {
    }

    /** enumMap（"米家值:HA值,米家值:HA值"）里某个 HA 值对应的米家整数；没有返回 null。*/
    public static Integer miOf(String enumMap, String haValue) {
        if (enumMap == null || enumMap.isEmpty() || haValue == null) return null;
        for (String pair : enumMap.split(",")) {
            String[] kv = pair.split(":", 2);
            if (kv.length != 2) continue;
            if (!kv[1].trim().equalsIgnoreCase(haValue.trim())) continue;
            try {
                return Integer.valueOf(kv[0].trim());
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * 这条规则是否参与「风速回自动」。
     *
     * <p>两类：climate 的 hvac_mode 规则（切模式），以及同时写了 off 和 on 的电源规则
     * （2:1，开机）。只有 off 没有 on 的怪枚举不当电源，免得别的枚举被误联动。
     */
    public static boolean applies(String attr, String service, String enumMap) {
        String a = attr == null ? "" : attr.trim();
        String s = service == null ? "" : service.trim();
        if ("hvac_mode".equalsIgnoreCase(a)
                || "climate.set_hvac_mode".equalsIgnoreCase(s)
                || s.endsWith("/set_hvac_mode")) {
            return true;
        }
        return miOf(enumMap, "off") != null && miOf(enumMap, "on") != null;
    }

    /** 本次新值是否就是「关机」：等于 enumMap 里 off 对应的米家值。*/
    public static boolean isOff(String enumMap, Object miValue) {
        Integer off = miOf(enumMap, "off");
        if (off == null || miValue == null) return false;
        if (miValue instanceof Number) {
            return ((Number) miValue).doubleValue() == off.intValue();
        }
        try {
            return Double.parseDouble(String.valueOf(miValue).trim()) == off.intValue();
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 与上次记下的米家值不同才算一次新切换；没有上次记录算变了。*/
    public static boolean changed(Object last, Object now) {
        if (last == null) return true;
        return !EchoGate.sameValue(last, now);
    }
}
