/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-11
 */
package com.mijia.devicesim.voice;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v543：单条口令的改说法 / 删除。
 *
 * <p>以前想改一句口令只能「导出 CSV → 改 → 再导入」，或者整表重新生成（会覆盖手调过的条目）。
 * 这里只动 {@code rules[i].phrase} 和整条移除，其余字段（payload / localForward / 别名 / 默认指令）
 * 原样保留，写回仍走 {@link VoiceRuleStore#write}，因此自动获得「撤销上一次改动」。</p>
 *
 * <p>纯 JSON 操作、不碰 Context，本地单测可以直接跑。</p>
 */
public final class VoiceRuleEdit {

    /** 口令原文最大长度，跟 {@link VoiceRuleStore} 的 maxLen 默认值一致。*/
    public static final int MAX_PHRASE_LEN = 60;

    private VoiceRuleEdit() {
    }

    /**
     * 改一条口令的喊法。定位靠「原文 + service + entityId」三元组，同原文多条时只改第一条。
     *
     * @return 新 JSON；找不到、参数非法或 JSON 坏了都返回 null（调用方据此提示「没找到」）
     */
    public static String rename(String json, String phrase, String service, String entityId,
                                String newPhrase) {
        String np = newPhrase == null ? "" : newPhrase.trim();
        if (np.isEmpty() || np.length() > MAX_PHRASE_LEN) return null;
        if (np.equals(phrase)) return null;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray rules = o.optJSONArray("rules");
            if (rules == null) return null;
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (!same(r, phrase, service, entityId)) continue;
                r.put("phrase", np);
                return o.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 删一条口令（整条移除）。同原文多条时只删第一条，避免一次点掉一片。
     *
     * @return 新 JSON；找不到或 JSON 坏了返回 null
     */
    public static String remove(String json, String phrase, String service, String entityId) {
        try {
            JSONObject o = new JSONObject(json);
            JSONArray rules = o.optJSONArray("rules");
            if (rules == null) return null;
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (!same(r, phrase, service, entityId)) continue;
                JSONArray kept = new JSONArray();
                for (int k = 0; k < rules.length(); k++) {
                    if (k != i) kept.put(rules.opt(k));
                }
                o.put("rules", kept);
                return o.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 新喊法是否已被同一条服务/实体用过（防止两条一模一样的口令，喊了不知道走哪条）。*/
    public static boolean duplicated(String json, String newPhrase, String service, String entityId) {
        String np = newPhrase == null ? "" : newPhrase.trim();
        if (np.isEmpty()) return false;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray rules = o.optJSONArray("rules");
            if (rules == null) return false;
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r == null) continue;
                String p = r.optString("phrase", "");
                String s = r.optString("service", "");
                String e = r.optString("entityId", "");
                if (np.equals(p) && eq(service, s) && eq(entityId, e)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean same(JSONObject r, String phrase, String service, String entityId) {
        if (r == null) return false;
        return eq(phrase, r.optString("phrase", "")) && eq(service, r.optString("service", ""))
                && eq(entityId, r.optString("entityId", ""));
    }

    private static boolean eq(String a, String b) {
        String x = a == null ? "" : a.trim();
        String y = b == null ? "" : b.trim();
        return x.equals(y);
    }
}
