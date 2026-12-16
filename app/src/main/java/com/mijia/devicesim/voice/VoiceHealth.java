/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-12 10:00:00 +08:00
 */
package com.mijia.devicesim.voice;

import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * v557：口令表与设备配置的「新鲜度」体检。
 *
 * <p>只做纯计算，不读文件、不碰 Android，方便 JVM 单测。输入是当前生效的 voice.json
 * 原文、设备列表和配置最后保存时间；输出只回答三件事：</p>
 * <ul>
 *   <li>启用中的设备有没有被口令覆盖（按设备名 / 别名 / localForward.did 认）；</li>
 *   <li>配置是不是在口令表生成之后又改过；</li>
 *   <li>旧版 voice.json 没有 generatedAt 时，明确说「无法判断」，不假装同步。</li>
 * </ul>
 */
public final class VoiceHealth {

    public static final class Report {
        public int deviceTotal;
        public int covered;
        public int missing;
        public final List<String> missingNames = new ArrayList<>();
        public int ruleCount;
        /** v570：其中被单条停用的条数（不参与覆盖统计，也不进「有效口令」）。*/
        public int disabledCount;
        public boolean stale;
        public boolean unknownTime;
        public boolean emptyTable;

        public boolean hasIssue() {
            return missing > 0 || stale || unknownTime || emptyTable;
        }

        /** 一句话结论，给状态卡直接用。*/
        public String verdict() {
            if (emptyTable) return "还没有口令表";
            if (missing > 0) return "有 " + missing + " 台启用设备没有口令";
            if (stale) return "配置改过，口令表还没重新生成";
            if (unknownTime) return "旧版口令表，无法判断是否过期";
            return "与配置同步";
        }
    }

    private VoiceHealth() {
    }

    public static Report check(List<SimDevice> devices, String voiceJson, long configUpdatedAt) {
        Report r = new Report();
        List<SimDevice> enabled = new ArrayList<>();
        if (devices != null) {
            for (SimDevice d : devices) {
                if (d != null && d.enabled && d.isValid()) enabled.add(d);
            }
        }
        r.deviceTotal = enabled.size();

        JSONArray rules = null;
        long generatedAt = 0L;
        try {
            if (voiceJson != null && !voiceJson.trim().isEmpty()) {
                JSONObject root = new JSONObject(voiceJson);
                rules = root.optJSONArray("rules");
                generatedAt = root.optLong("generatedAt", 0L);
            }
        } catch (Throwable ignored) {
        }
        r.ruleCount = rules == null ? 0 : rules.length();
        r.emptyTable = r.ruleCount == 0;

        List<String> phrases = new ArrayList<>();
        List<String> forwardDids = new ArrayList<>();
        if (rules != null) {
            for (int i = 0; i < rules.length(); i++) {
                JSONObject o = rules.optJSONObject(i);
                if (o == null) continue;
                // v570：停用的口令喊不响，不能算进「这台设备已有口令」；
                // 否则一台设备的几条口令全被停用，健康度还报「已覆盖」。
                if (!o.optBoolean("enabled", true)) {
                    r.disabledCount++;
                    continue;
                }
                String phrase = o.optString("phrase", "");
                if (!phrase.isEmpty()) phrases.add(phrase);
                JSONObject lf = o.optJSONObject("localForward");
                String did = lf == null ? "" : lf.optString("did", "");
                if (!did.isEmpty()) forwardDids.add(did);
            }
        }

        for (SimDevice d : enabled) {
            if (covered(d, phrases, forwardDids)) r.covered++;
            else {
                r.missing++;
                r.missingNames.add(d.name == null || d.name.isEmpty() ? d.model : d.name);
            }
        }

        if (generatedAt > 0 && configUpdatedAt > 0) {
            r.stale = configUpdatedAt > generatedAt + 1000L;
        } else if (r.ruleCount > 0 && configUpdatedAt > 0) {
            r.unknownTime = true;
        }
        return r;
    }

    private static boolean covered(SimDevice d, List<String> phrases, List<String> forwardDids) {
        if (forwardDids.contains(d.did)) return true;
        String name = d.name == null ? "" : d.name.trim();
        if (name.isEmpty()) return false;
        for (String p : phrases) {
            if (p.contains(name)) return true;
        }
        return false;
    }
}
