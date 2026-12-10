package com.mijia.devicesim.logic;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * caseMap 单项的「参数段」：格式 {@code k=v&k2=v2}。
 *
 * <p>给"米家一个枚举 ↔ HA 若干实体"里那些没有 on/off 的实体用：select 只有
 * {@code select.select_option(option=...)}，对它发 turn_off 是错的。所以带参数段的
 * case 在别的档位命中时直接跳过（不发关），读回时拿实体状态字符串与参数值比。
 *
 * <p>纯函数、无 Android 依赖，便于 JVM 单测。
 */
public final class CaseParams {

    private CaseParams() {
    }

    public static boolean has(String raw) {
        return raw != null && !raw.trim().isEmpty();
    }

    /** 解析成键值对（保序）。值一律保持字符串：选项名可能是 "false" / "0" 这类字面值。 */
    public static Map<String, String> parse(String raw) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (!has(raw)) return out;
        for (String kv : raw.split("&")) {
            int eq = kv.indexOf('=');
            if (eq <= 0 || eq >= kv.length() - 1) continue;
            String k = kv.substring(0, eq).trim();
            String v = kv.substring(eq + 1).trim();
            if (k.isEmpty() || v.isEmpty()) continue;
            out.put(k, v);
        }
        return out;
    }

    /**
     * 参数段里哪个键代表「可读到的当前值」（v512）。
     *
     * <p>select 的 option、climate 的 hvac_mode 是实体主状态，读 state 就够了，返回空串；
     * fan 的 preset_mode、humidifier 的 mode、热水器的 operation_mode 这些是 attributes，
     * 回读时必须按同名属性取，否则拿到的是 "on"，永远对不上。
     */
    public static String attrOf(String raw) {
        Map<String, String> m = parse(raw);
        if (m.isEmpty()) return "";
        String k = m.keySet().iterator().next();
        if ("option".equals(k) || "hvac_mode".equals(k)) return "";
        return k;
    }

    /**
     * 实体当前状态是否等于某个参数值。
     *
     * <p>只比字符串/数字的字面值，布尔状态（switch 的 on/off）一律不命中——
     * 带参数段的 case 本来就是「无开关语义」的实体，不该由 on/off 触发。
     */
    public static boolean match(String raw, Object state) {
        if (!has(raw) || state == null) return false;
        if (state instanceof Boolean) return false;
        String s = String.valueOf(state).trim();
        if (s.isEmpty()) return false;
        for (String v : parse(raw).values()) {
            if (v.equalsIgnoreCase(s)) return true;
        }
        return false;
    }
}
