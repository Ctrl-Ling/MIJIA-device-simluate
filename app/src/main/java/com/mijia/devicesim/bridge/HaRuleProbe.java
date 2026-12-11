/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-11 14:40:00 +08:00
 */
package com.mijia.devicesim.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条 haMap 规则的「校验计划」+ 校验结果解析（v533）。
 *
 * <p>以前配完映射只能回米家面板点一下、再切到 HA 看实体有没有动；实体被改名、
 * 服务名拼错时，米家面板照常响应、HA 一动不动，用户根本不知道该改哪儿。
 * 这里把「这条规则该碰哪个实体、哪个服务」算出来，再用两个只读接口核对：
 * {@code GET /api/states} 看实体还在不在，{@code GET /api/services} 看服务名拼没拼错。
 * 只读、不下发，点一次不会把灯打开。
 */
public final class HaRuleProbe {

    private HaRuleProbe() {
    }

    /** 一次校验要核对的东西。service 为空表示这条规则只读，不需要核对服务。*/
    public static final class Plan {
        public final String entity;
        public final String service;
        /** 说明：比如「caseMap 有 3 个开关，核对第一个」。*/
        public final String note;
        /** v537：读哪个属性（规则里的 attr，默认 state）；空/state 表示不额外核对。*/
        public final String attr;

        Plan(String entity, String service, String note) {
            this(entity, service, note, "");
        }

        Plan(String entity, String service, String note, String attr) {
            this.entity = entity == null ? "" : entity.trim();
            this.service = service == null ? "" : service.trim();
            this.note = note == null ? "" : note;
            this.attr = attr == null ? "" : attr.trim();
        }

        /** 需要核对属性名：attr 写了且不是 state。*/
        public boolean checksAttr() {
            return !attr.isEmpty() && !"state".equals(attr);
        }

        public boolean needsService() {
            return !service.isEmpty();
        }
    }

    /** 从一条已写入形态的规则（haMap 数组里的一项）算出校验计划。*/
    public static Plan of(JSONObject rule) {
        if (rule == null) return new Plan("", "", "");
        return decide(rule.optString("entity", "").trim(),
                rule.optString("on", "").trim(),
                rule.optString("numService", "").trim(),
                rule.optString("actionService", "").trim(),
                rule.optString("caseMap", "").trim(),
                rule.optString("attr", "").trim(),
                "false".equalsIgnoreCase(rule.optString("read", "true").trim()));
    }

    /**
     * 从编辑弹窗里的一条候选规则算出校验计划（v533）。
     *
     * <p>按用户此刻在界面上的选择算：档位改挂到别的实体时取 {@link HaAutoMapper.Proposal#caseMapOfSlots()}，
     * 所以「还没写入就能先校验」。
     */
    public static Plan ofProposal(HaAutoMapper.Proposal p) {
        if (p == null) return new Plan("", "", "");
        return decide(p.entity, p.on, p.numService, "", p.caseMapOfSlots(), "", p.readOnly);
    }

    /** 三条分支的公共核心：动作服务 > caseMap > 开关 on > 开关域 > 数值服务 > 只读。*/
    private static Plan decide(String entity, String on, String numService, String actionService,
                              String caseMap, String attr, boolean readOnly) {
        // ① 显式动作服务优先
        if (!actionService.isEmpty()) return new Plan(entity, actionService, "", attr);
        // ② caseMap：米家一个枚举 ↔ HA 多个开关，核对第一个 case 的实体与服务
        if (!caseMap.isEmpty()) {
            List<String[]> cases = parseCases(caseMap);
            if (!cases.isEmpty()) {
                String[] c = cases.get(0);
                String svc = c[1].isEmpty() ? defaultToggleService(c[0]) : c[1];
                return new Plan(c[0].isEmpty() ? entity : c[0], svc,
                        "caseMap 共 " + cases.size() + " 个开关，这里核对第一个「" + c[0] + "」");
            }
        }
        // ③ 开关类：显式 on 或有开关域
        if (!on.isEmpty()) return new Plan(entity, on, "", attr);
        String toggle = defaultToggleService(entity);
        if (!toggle.isEmpty()) return new Plan(entity, toggle, "", attr);
        // ④ 数值下发（climate.set_temperature 这类）：服务名照样要核对，但不试写
        if (!numService.isEmpty()) {
            return new Plan(entity, numService, "数值类规则只核对服务名，不下发（避免改掉 HA 里的设定值）", attr);
        }
        // ⑤ 只读规则：核对实体在不在即可
        return new Plan(entity, "", readOnly ? "只读规则，核对实体是否存在" : "", attr);
    }

    /** 实体域 → 默认开关服务。数值/只读类的域（sensor、binary_sensor、weather…）返回空。*/
    public static String defaultToggleService(String entity) {
        String domain = domainOf(entity);
        if (domain.isEmpty()) return "";
        if ("switch".equals(domain) || "light".equals(domain) || "fan".equals(domain)
                || "input_boolean".equals(domain) || "humidifier".equals(domain)
                || "automation".equals(domain) || "script".equals(domain)
                || "media_player".equals(domain)) {
            return domain + ".turn_on";
        }
        return "";
    }

    public static String domainOf(String entity) {
        if (entity == null) return "";
        int dot = entity.indexOf('.');
        return dot > 0 ? entity.substring(0, dot) : "";
    }

    /** "值=实体[|开服务|关服务|参数],…" → 每项 [实体, 开服务]。*/
    static List<String[]> parseCases(String caseMap) {
        List<String[]> out = new ArrayList<String[]>();
        if (caseMap == null || caseMap.trim().isEmpty()) return out;
        for (String item : caseMap.split(",")) {
            String[] kv = item.split("=", 2);
            if (kv.length != 2) continue;
            String[] parts = kv[1].split("\\|");
            String ent = parts.length > 0 ? parts[0].trim() : "";
            String on = parts.length > 1 ? parts[1].trim() : "";
            if (ent.isEmpty()) continue;
            out.add(new String[]{ent, on});
        }
        return out;
    }

    /* ---------- 结果解析（纯函数，给单测钉住） ---------- */

    /** 在 {@code GET /api/states} 的响应里找这个实体，返回它的 state；找不到返回 null。*/
    public static String stateOf(String statesJson, String entity) {
        if (statesJson == null || entity == null) return null;
        String id = entity.trim();
        if (id.isEmpty()) return null;
        try {
            JSONArray arr = new JSONArray(statesJson);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (id.equals(o.optString("entity_id", ""))) return o.optString("state", "");
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    /** 在 {@code GET /api/services} 的响应里找 domain.service。service 传 "light.turn_on" 形式。*/
    public static boolean hasService(String servicesJson, String service) {
        if (servicesJson == null || service == null) return false;
        int dot = service.indexOf('.');
        if (dot <= 0 || dot + 1 >= service.length()) return false;
        String domain = service.substring(0, dot).trim();
        String name = service.substring(dot + 1).trim();
        try {
            JSONArray arr = new JSONArray(servicesJson);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !domain.equals(o.optString("domain", ""))) continue;
                JSONObject svcs = o.optJSONObject("services");
                return svcs != null && svcs.has(name);
            }
        } catch (Throwable ignored) {
            return false;
        }
        return false;
    }
    /**
     * v537：这个实体带哪些属性（{@code GET /api/states} 清单里对应那一项的 attributes 键）。
     *
     * <p>「实体在、服务在」还不够 —— 规则里的 attr 写了实体上不存在的属性时，
     * 运行期读到 null，面板照常动、HA 一动不动。这里把属性键取出来核对。
     */
    public static java.util.Set<String> attributesOf(String statesJson, String entity) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (statesJson == null || entity == null) return out;
        String id = entity.trim();
        if (id.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(statesJson);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !id.equals(o.optString("entity_id", ""))) continue;
                collectAttrKeys(o, out);
                return out;
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 同上，但输入是单个实体的响应（{@code GET /api/states/<entity>}）。*/
    public static java.util.Set<String> attributesOfState(JSONObject stateObj) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        collectAttrKeys(stateObj, out);
        return out;
    }

    private static void collectAttrKeys(JSONObject stateObj, java.util.Set<String> out) {
        if (stateObj == null) return;
        JSONObject attrs = stateObj.optJSONObject("attributes");
        if (attrs == null) return;
        java.util.Iterator<String> it = attrs.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k != null && !k.isEmpty()) out.add(k);
        }
    }

    /** 把属性键拼成一行「brightness / color_temp / …」，超过 6 个只列前 6 个。*/
    public static String attrKeysText(java.util.Set<String> keys) {
        if (keys == null || keys.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String k : keys) {
            if (n++ >= 6) {
                sb.append(" / …共 ").append(keys.size()).append(" 个");
                break;
            }
            if (sb.length() > 0) sb.append(" / ");
            sb.append(k);
        }
        return sb.toString();
    }

    /**
     * v536：保存前的结构自查 —— 只查「字段缺了/写歪了」这类本地就能判断的问题，
     * 不联网。返回逐条说明（「第 2 条：缺 entity」），空列表表示结构上没问题。
     *
     * <p>以前 JSON 只要是数组就放行，缺 entity 的规则运行期被静默跳过，
     * 面板照常响应、HA 一动不动，用户只能怀疑人生。
     */
    public static List<String> issues(JSONArray rules) {
        List<String> out = new ArrayList<>();
        if (rules == null) return out;
        java.util.Set<String> props = new java.util.LinkedHashSet<>();
        for (int i = 0; i < rules.length(); i++) {
            int no = i + 1;
            JSONObject o = rules.optJSONObject(i);
            if (o == null) {
                out.add("第 " + no + " 条：不是 JSON 对象");
                continue;
            }
            String entity = o.optString("entity", "").trim();
            String prop = o.optString("prop", "").trim();
            if (entity.isEmpty()) {
                out.add("第 " + no + " 条：缺 entity");
            } else if (entity.indexOf('.') <= 0 || entity.startsWith(".") || entity.endsWith(".")) {
                out.add("第 " + no + " 条：entity 不是 domain.object 形态（" + entity + "）");
            }
            if (prop.isEmpty()) {
                out.add("第 " + no + " 条：缺 prop（米家属性 siid:piid）");
            } else if (!props.add(prop)) {
                out.add("第 " + no + " 条：prop " + prop + " 重复映射，只有最后一条会生效");
            }
        }
        return out;
    }

}
