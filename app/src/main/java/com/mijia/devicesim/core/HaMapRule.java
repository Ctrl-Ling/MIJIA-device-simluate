/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * v546：haMap 规则的结构自查（纯解析，不联网）。
 *
 * <p>以前这套判定写在 {@code bridge.HaRuleProbe} 里，只有编辑页保存前用；
 * 「HA 映射总览」又自己写了一份，字段名写成 key（真实字段是 prop），
 * 结果总览页把每条映射都标成结构有问题，两边文案也对不上。
 * 现在判定收在这里：编辑页、总览页都调它，bridge 包只做委托。</p>
 *
 * <p>真实字段名以 {@code HaAutoMapper} 写入的为准：prop（米家属性 siid:piid）
 * + entity（HA 实体 domain.object），可选 read=false 表示只下发不回读。</p>
 */
public final class HaMapRule {

    private HaMapRule() {
    }

    /**
     * 一次自查：逐条返回说明（「第 2 条：缺 entity」），空列表表示结构上没问题。
     *
     * <p>跨条重复也算问题：同一个 prop 映射两次，运行期只有最后一条生效。</p>
     */
    public static List<String> issues(JSONArray rules) {
        List<String> out = new ArrayList<>();
        if (rules == null) return out;
        Set<String> props = new LinkedHashSet<>();
        for (int i = 0; i < rules.length(); i++) {
            int no = i + 1;
            JSONObject o = rules.optJSONObject(i);
            for (String s : issuesOf(o)) {
                out.add("第 " + no + " 条：" + s);
            }
            if (o == null) continue;
            String prop = o.optString("prop", "").trim();
            if (!prop.isEmpty() && !props.add(prop)) {
                out.add("第 " + no + " 条：prop " + prop + " 重复映射，只有最后一条会生效");
            }
        }
        return out;
    }

    /** 单条规则的问题（不含跨条重复检测），空列表表示这条没问题。*/
    public static List<String> issuesOf(JSONObject o) {
        List<String> out = new ArrayList<>(2);
        if (o == null) {
            out.add("不是 JSON 对象");
            return out;
        }
        String entity = o.optString("entity", "").trim();
        String prop = o.optString("prop", "").trim();
        if (entity.isEmpty()) {
            out.add("缺 entity");
        } else if (entity.indexOf('.') <= 0 || entity.startsWith(".") || entity.endsWith(".")) {
            out.add("entity 不是 domain.object 形态（" + entity + "）");
        }
        if (prop.isEmpty()) {
            out.add("缺 prop（米家属性 siid:piid）");
        }
        return out;
    }
}
