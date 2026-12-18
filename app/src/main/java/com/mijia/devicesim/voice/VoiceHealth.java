/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-15 19:40:00 +08:00
 */
package com.mijia.devicesim.voice;

import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 口令表与设备配置的一致性体检。
 *
 * <p>只做纯计算，不读文件、不碰 Android，方便 JVM 单测。输入是当前生效的 voice.json
 * 原文、设备列表和配置最后保存时间；输出的主体是「清单比对」，回答：</p>
 * <ul>
 *   <li>启用中的设备有没有被口令覆盖（按设备名 / 别名 / localForward.did 三种口径认）；</li>
 *   <li>表里有没有指向「已删除设备」的失效口令，或指向「已停用设备」的休眠口令；</li>
 *   <li>旧版 voice.json 没有 generatedAt 时，明确说「无法判断」，不假装同步。</li>
 * </ul>
 *
 * <p>v572 两处口径修正：</p>
 * <ol>
 *   <li>新鲜度不再只看时间戳。{@code writeRaw()} 不写 generatedAt，所以「改名后同步口令」
 *   「停用一台设备」这类只改配置不动表的操作会把 configUpdatedAt 顶新，以前一律报
 *   「配置改过，口令表还没重新生成」并弹出「一键补齐」，用户点一下真的会重生成整表。
 *   现在以清单比对为准，时间戳只作提示。</li>
 *   <li>覆盖判定认别名。运行时 {@code VoiceMatcher.resolve()} 会连 aliases 一起匹配，
 *   而这里只认设备名，导致「用别名喊得动、体检却说这台没口令」，补齐后又多出一套设备名口令。</li>
 * </ol>
 */
public final class VoiceHealth {

    public static final class Report {
        public int deviceTotal;
        public int covered;
        public int missing;
        public final List<String> missingNames = new ArrayList<>();
        public int ruleCount;
        /** 其中被单条停用的条数（不参与覆盖统计，也不进「有效口令」）。*/
        public int disabledCount;
        /**
         * 指向已删除设备的口令条数（含被单条停用的）：喊了永远不会有反应。
         *
         * <p>v573：口径与 {@code VoiceRuleStore.cleanDead} 对齐 —— 那边清理时不看 enabled，
         * 这里如果只看启用，就会出现「体检说 3 条、语音页说 0 条」。</p>
         */
        public int orphanDeleted;
        /** 既没有 HA 目标、也没有本地转发的口令条数（含停用）：喊了同样不会有动作。*/
        public int dangling;
        /** 指向「还在配置里、但已停用」的设备的启用口令条数：设备重新启用即恢复。*/
        public int orphanDisabled;
        /** 配置在表生成之后改过（仅提示，不据此要求重生成）。*/
        public boolean stale;
        public boolean unknownTime;
        public boolean emptyTable;

        /** 可以被「清理失效口令」一次摘掉的条数：与 cleanDead 的返回值同口径。*/
        public int cleanable() {
            return orphanDeleted + dangling;
        }

        /**
         * 是否「需要用户动手」。只在真的缺点令 / 有空表 / 有可清理的失效口令时为真：
         * 时间戳变新、设备停用都不算问题 —— 那两种情况下按钮什么也补不了。
         */
        public boolean hasIssue() {
            return missing > 0 || emptyTable || cleanable() > 0;
        }

        /** 一句话结论，给状态卡直接用。*/
        public String verdict() {
            if (emptyTable) return "还没有口令表";
            if (missing > 0) return "有 " + missing + " 台启用设备没有口令";
            if (cleanable() > 0) {
                String detail = "";
                if (orphanDeleted > 0) detail += orphanDeleted + " 条指向已删除设备";
                if (dangling > 0) {
                    detail += (detail.isEmpty() ? "" : "、") + dangling + " 条没有可用目标";
                }
                return "表里有 " + cleanable() + " 条失效口令（" + detail + "，清理后即可）";
            }
            if (stale) return "配置改过，但启用设备都有口令（不必重生成）";
            if (unknownTime) return "旧版口令表，无法判断是否过期";
            return "与配置同步";
        }
    }

    private VoiceHealth() {
    }

    public static Report check(List<SimDevice> devices, String voiceJson, long configUpdatedAt) {
        Report r = new Report();
        List<SimDevice> enabled = new ArrayList<>();
        Set<String> allDids = new HashSet<>();
        Set<String> enabledDids = new HashSet<>();
        if (devices != null) {
            for (SimDevice d : devices) {
                if (d == null || !d.isValid()) continue;
                if (d.did != null && !d.did.isEmpty()) allDids.add(d.did);
                if (!d.enabled) continue;
                enabled.add(d);
                if (d.did != null && !d.did.isEmpty()) enabledDids.add(d.did);
            }
        }
        r.deviceTotal = enabled.size();

        JSONArray rules = null;
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        long generatedAt = 0L;
        try {
            if (voiceJson != null && !voiceJson.trim().isEmpty()) {
                JSONObject root = new JSONObject(voiceJson);
                rules = root.optJSONArray("rules");
                generatedAt = root.optLong("generatedAt", 0L);
                aliases = readAliases(root.optJSONObject("aliases"));
            }
        } catch (Throwable ignored) {
        }
        r.ruleCount = rules == null ? 0 : rules.length();
        r.emptyTable = r.ruleCount == 0;

        List<String> phrases = new ArrayList<>();
        List<String> forwardDids = new ArrayList<>();
        List<String> liveDids = new ArrayList<>();
        if (rules != null) {
            for (int i = 0; i < rules.length(); i++) {
                JSONObject o = rules.optJSONObject(i);
                if (o == null) continue;
                String phrase = o.optString("phrase", "");
                JSONObject lf = o.optJSONObject("localForward");
                String did = lf == null ? "" : lf.optString("did", "");
                boolean hasHa = !o.optString("service", "").trim().isEmpty()
                        && !o.optString("entityId", "").trim().isEmpty();
                boolean enabledRule = o.optBoolean("enabled", true);
                if (!enabledRule) r.disabledCount++;
                // 「喊了不会有动作」的两类，口径与 cleanDead 一致（不看 enabled）：
                // ① 既没有 HA 目标也没有本地转发；② 本地转发指向配置里已经没有的设备。
                if (!hasHa && did.isEmpty()) r.dangling++;
                if (!did.isEmpty() && !allDids.contains(did)) r.orphanDeleted++;
                // 覆盖统计只认启用规则：停用的口令喊不响，不能算「这台设备已有口令」，
                // 否则一台设备的几条口令全被停用，健康度还报「已覆盖」。
                if (!enabledRule) continue;
                if (!phrase.isEmpty()) phrases.add(phrase);
                if (!did.isEmpty()) {
                    forwardDids.add(did);
                    liveDids.add(did);
                }
            }
        }

        for (SimDevice d : enabled) {
            if (covered(d, aliases, phrases, forwardDids)) r.covered++;
            else {
                r.missing++;
                r.missingNames.add(d.name == null || d.name.isEmpty() ? d.model : d.name);
            }
        }

        // 反向查：指向「还在配置里、但已停用」的设备的启用口令 = 休眠口令。
        // 指向已删设备的在上面按条统计（同一个 did 可能有多条口令，逐条数才是用户要清的条数）。
        Set<String> dormant = new HashSet<>();
        for (String did : liveDids) {
            if (allDids.contains(did) && !enabledDids.contains(did) && dormant.add(did)) {
                r.orphanDisabled++;
            }
        }

        if (generatedAt > 0 && configUpdatedAt > 0) {
            r.stale = configUpdatedAt > generatedAt + 1000L;
        } else if (r.ruleCount > 0 && configUpdatedAt > 0) {
            r.unknownTime = true;
        }
        return r;
    }

    /** aliases 段解析：规范词 -> 其它叫法；脏数据一律跳过，不让体检自己崩。*/
    private static Map<String, List<String>> readAliases(JSONObject o) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (o == null) return out;
        JSONArray keys = o.names();
        if (keys == null) return out;
        for (int i = 0; i < keys.length(); i++) {
            String key = keys.optString(i, "").trim();
            if (key.isEmpty()) continue;
            Object v = o.opt(key);
            List<String> list = new ArrayList<>();
            if (v instanceof JSONArray) {
                JSONArray arr = (JSONArray) v;
                for (int j = 0; j < arr.length(); j++) {
                    String a = arr.optString(j, "").trim();
                    if (!a.isEmpty()) list.add(a);
                }
            } else if (v instanceof String) {
                String a = ((String) v).trim();
                if (!a.isEmpty()) list.add(a);
            }
            if (!list.isEmpty()) out.put(key, list);
        }
        return out;
    }

    /**
     * 这台设备是否已有口令。
     *
     * <p>三种口径，与运行时 {@code VoiceMatcher.resolve()} 对齐：</p>
     * <ol>
     *   <li>有口令的 localForward.did 就是它（本地模拟直连）；</li>
     *   <li>某条口令里含设备名；</li>
     *   <li>某条口令里含它的某个别名（v572 新增，以前只认名字）。</li>
     * </ol>
     */
    private static boolean covered(SimDevice d, Map<String, List<String>> aliases,
                                   List<String> phrases, List<String> forwardDids) {
        if (d.did != null && forwardDids.contains(d.did)) return true;
        List<String> terms = new ArrayList<>();
        String name = d.name == null ? "" : d.name.trim();
        if (!name.isEmpty()) terms.add(name);
        List<String> alts = aliases.get(name);
        if (alts != null) {
            for (String a : alts) {
                if (!a.isEmpty() && !terms.contains(a)) terms.add(a);
            }
        }
        if (terms.isEmpty()) return false;
        for (String p : phrases) {
            for (String t : terms) {
                if (p.contains(t)) return true;
            }
        }
        return false;
    }
}