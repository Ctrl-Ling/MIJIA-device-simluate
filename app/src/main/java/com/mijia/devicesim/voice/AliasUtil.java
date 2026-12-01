/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-01 07:50:00 +08:00
 */
package com.mijia.devicesim.voice;

import com.mijia.devicesim.core.SimDevice;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 设备别名工具：分隔解析 + 冲突检测（v204）。
 *
 * <p>别名挂在 {@code voice.json} 顶层 aliases，键是<b>设备名</b>——口令表的 phrase 也是
 * 拿设备名生成的（见 VoiceAutoGen），所以语音里把别名替换成设备名后就能命中原口令。
 *
 * <p>一个别名只能指向一台设备。若两个设备共用同一别名，或别名撞上别的设备名，
 * 替换阶段会指向错误设备，因此在保存前必须拦下来并告诉用户跟哪台冲突。
 */
public final class AliasUtil {
    private AliasUtil() {
    }

    /** 一条冲突：谁、跟哪台、哪种冲突。detail 直接给用户看。 */
    public static final class Conflict {
        public final String alias;
        public final String withDevice;
        public final String kind;
        public final String detail;

        Conflict(String alias, String withDevice, String kind, String detail) {
            this.alias = alias;
            this.withDevice = withDevice;
            this.kind = kind;
            this.detail = detail;
        }
    }

    /**
     * 把别名输入切成列表：英文/中文逗号、顿号、中英文分号、换行都当分隔符，
     * 去空白、去重、保序。用户敲「除全仪，空气净化器；除醛仪」也能正确拆开。
     */
    public static List<String> splitAliases(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return out;
        String[] parts = text.split("[,，、;；\\r\\n]+");
        Set<String> seen = new LinkedHashSet<String>();
        for (String p : parts) {
            String s = p.trim();
            if (!s.isEmpty() && seen.add(s)) out.add(s);
        }
        return out;
    }

    /** 回显用：英文逗号连接（保存格式与 split 配套）。 */
    public static String joinAliases(List<String> aliases) {
        if (aliases == null || aliases.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String a : aliases) {
            if (sb.length() > 0) sb.append(",");
            sb.append(a);
        }
        return sb.toString();
    }

    /**
     * 冲突检测。三类，从重到轻：
     * <ol>
     *   <li>别名 == 其它设备的名称（替换后会串到那台设备）；</li>
     *   <li>别名 == 其它设备名下已有的别名（两台设备同一叫法，替换结果不确定）；</li>
     *   <li>别名 == 本机名称（无意义，提示但不算硬冲突）。</li>
     * </ol>
     * 同组内的重复已由 {@link #splitAliases} 去重，不再重复报。
     *
     * @param devices      全部模拟设备（含当前）
     * @param selfDid      当前设备 did（跳过自己）
     * @param selfName     当前设备名（作为别名规范词）
     * @param aliases      本次要保存的别名
     * @param allAliases   当前 voice.json 的全部别名表
     */
    public static List<Conflict> findConflicts(List<SimDevice> devices, String selfDid,
                                               String selfName, List<String> aliases,
                                               Map<String, List<String>> allAliases) {
        List<Conflict> out = new ArrayList<Conflict>();
        if (aliases == null || aliases.isEmpty()) return out;
        Set<String> reported = new LinkedHashSet<String>();

        // 1) 撞其它设备的名称
        if (devices != null) {
            for (SimDevice d : devices) {
                if (d == null || (selfDid != null && selfDid.equals(d.did))) continue;
                String name = norm(d.name);
                if (name.isEmpty()) continue;
                for (String a : aliases) {
                    if (name.equals(norm(a))) {
                        add(out, reported, a, d.name, "名称",
                                "别名「" + a + "」与设备「" + d.name + "」的名称冲突");
                    }
                }
            }
        }

        // 2) 撞其它设备的别名
        if (allAliases != null) {
            for (Map.Entry<String, List<String>> e : allAliases.entrySet()) {
                String canon = e.getKey();
                if (canon == null || norm(canon).equals(norm(selfName))) continue; // 自己这组跳过
                if (e.getValue() == null) continue;
                for (String other : e.getValue()) {
                    if (other == null) continue;
                    for (String a : aliases) {
                        if (norm(other).equals(norm(a))) {
                            add(out, reported, a, canon, "别名",
                                    "别名「" + a + "」与设备「" + canon + "」的别名「" + other + "」冲突");
                        }
                    }
                }
            }
        }

        // 3) 与本机同名（提示级）
        String self = norm(selfName);
        if (!self.isEmpty()) {
            for (String a : aliases) {
                if (self.equals(norm(a))) {
                    add(out, reported, a, selfName, "本机同名",
                            "别名「" + a + "」与本机名称相同，喊它等于喊设备名，可不填");
                }
            }
        }
        return out;
    }

    private static void add(List<Conflict> out, Set<String> reported,
                            String alias, String withDevice, String kind, String detail) {
        if (!reported.add(alias + "\u0000" + kind)) return; // 同一别名同一类型只报一次
        out.add(new Conflict(alias, withDevice, kind, detail));
    }

    /** 比较用归一：去首尾空白 + 英文大小写不敏感（中文不受影响）。 */
    private static String norm(String s) {
        if (s == null) return "";
        return s.trim().toLowerCase(Locale.ROOT);
    }
}
