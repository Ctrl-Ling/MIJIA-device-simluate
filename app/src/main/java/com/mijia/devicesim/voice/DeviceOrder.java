/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-02 19:30:00 +08:00
 */
package com.mijia.devicesim.voice;

import com.mijia.devicesim.core.SimDevice;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * v332：把「默认指令」「口令卡」按设备表顺序归属到具体设备。
 *
 * <p>设备简称（次卧除醛仪→除醛仪）口径跟 {@link VoiceAutoGen} 完全一致，
 * 别名也认（喊「空气净化器」也能归到除醛仪那台）。这样设备编辑页、指令总表
 * 用同一套规则，改一处两边显示一致。</p>
 */
public final class DeviceOrder {

    private DeviceOrder() {
    }

    /** 一段文字是否提到这台设备（原名 / 简称 / 别名任一命中）。 */
    public static boolean mentions(String text, SimDevice d, Map<String, List<String>> aliases) {
        if (text == null) return false;
        for (String n : names(d, aliases)) {
            if (!n.isEmpty() && text.contains(n)) return true;
        }
        return false;
    }

    /**
     * 一段文字归属哪台设备，返回设备表里的下标；认不出来返回 -1（历史遗留 / 自定义口令，
     * 排序时统一排到末尾）。取最长匹配，避免「空调」被更短的名字抢先命中。
     */
    public static int indexOf(String text, List<SimDevice> devices, Map<String, List<String>> aliases) {
        if (text == null || devices == null) return -1;
        int best = -1;
        int bestLen = 0;
        for (int i = 0; i < devices.size(); i++) {
            SimDevice d = devices.get(i);
            if (d == null) continue;
            for (String n : names(d, aliases)) {
                if (n.length() > bestLen && text.contains(n)) {
                    bestLen = n.length();
                    best = i;
                }
            }
        }
        return best;
    }

    /** 设备所有可识别叫法：原名、去 # 名、简称、用户别名（去重保序）。 */
    public static List<String> names(SimDevice d, Map<String, List<String>> aliases) {
        List<String> out = new ArrayList<String>();
        if (d == null) return out;
        String raw = d.name == null ? "" : d.name.trim();
        String plain = SimDevice.plainName(raw, "");
        String nick = VoiceAutoGen.nickOf(raw);
        add(out, raw);
        add(out, plain);
        add(out, nick);
        if (aliases != null) {
            String[] keys = {raw, plain, nick};
            for (String key : keys) {
                List<String> vs = aliases.get(key);
                if (vs != null) for (String v : vs) add(out, v);
            }
        }
        return out;
    }

    private static void add(List<String> out, String s) {
        if (s == null) return;
        String t = s.trim();
        if (!t.isEmpty() && !out.contains(t)) out.add(t);
    }
}
