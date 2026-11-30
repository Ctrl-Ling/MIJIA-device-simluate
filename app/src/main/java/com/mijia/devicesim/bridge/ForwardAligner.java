/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-01 08:00:00 +08:00
 */
package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 假设备 → 真设备的动作/属性自动对齐引擎。
 *
 * <p>为什么能自动对齐：MIoT spec 里每个属性/动作的 {@code type} 是标准 urn，形如
 * {@code urn:miot-spec-v2:property:on:00000006:xxx:1}，其中 {@code property:on} 的
 * {@code on} 是全行业统一的功能语义键。两台不同型号的设备只要都遵循标准，
 * 「开关」都叫 on、「打开」动作都叫 open，就能按语义键把编号一一对应，
 * 免去用户手填 siid:piid。
 *
 * <p>对不齐的情况（非标设备 / 射频控制器 / 私有 spec）如实返回未匹配项，
 * UI 逐条提示；绝不猜编号——猜错会把命令发到真设备的错误功能上。
 *
 * <p>产出的 mapJson 直接写进 {@code dev.extra.forwardMap}（见 {@link ForwardBridge}）：
 * {@code [{"from":"siid:piid","to":"siid:piid","kind":"property"}]}。
 */
public final class ForwardAligner {

    private ForwardAligner() {
    }

    public static final String KIND_PROPERTY = "property";
    public static final String KIND_ACTION = "action";

    /** 一条对齐结果。*/
    public static final class Line {
        public final String kind;
        public final String from;        // 假设备 "siid:编号"
        public final String to;          // 真设备 "siid:编号"，未匹配为 null
        public final String fakeLabel;   // 假设备侧人类可读标签
        public final String realLabel;   // 真设备侧标签，未匹配为 null
        public final String note;        // 取值格式差异等提示

        Line(String kind, String from, String to, String fakeLabel, String realLabel, String note) {
            this.kind = kind;
            this.from = from;
            this.to = to;
            this.fakeLabel = fakeLabel;
            this.realLabel = realLabel;
            this.note = note;
        }

        public boolean matched() {
            return to != null;
        }

        public String display() {
            StringBuilder sb = new StringBuilder();
            sb.append(KIND_PROPERTY.equals(kind) ? "属性 " : "动作 ")
                    .append(fakeLabel).append(" ").append(from)
                    .append(" → ");
            if (matched()) sb.append(realLabel).append(" ").append(to);
            else sb.append("（未匹配）");
            if (note != null && !note.isEmpty()) sb.append(" · ").append(note);
            return sb.toString();
        }
    }

    /** 对齐结果：mapJson 可直接落库，lines 供 UI 逐条展示。*/
    public static final class Result {
        public final List<Line> lines = new ArrayList<>();
        public final String mapJson;
        public final int matched;
        public final int total;

        Result(String mapJson, int matched, int total) {
            this.mapJson = mapJson;
            this.matched = matched;
            this.total = total;
        }

        public String summary() {
            if (total == 0) return "假设备没有可转发的属性/动作";
            return "自动对齐 " + matched + "/" + total + " 项";
        }
    }

    /** 真设备侧的一个候选（属性或动作）。*/
    private static final class Candidate {
        final String key;
        final String service;
        final String keyId;       // "siid:piid" 或 "siid:aiid"
        final String label;
        final String format;

        Candidate(String key, String service, String keyId, String label, String format) {
            this.key = key;
            this.service = service;
            this.keyId = keyId;
            this.label = label;
            this.format = format;
        }
    }

    /**
     * 对齐主入口。
     *
     * @param fake 假设备的 spec（从型号库读）
     * @param real 真设备的 spec（按真设备型号读）
     * @return 结果；任一 spec 为空时返回 total=0 的空结果
     */
    public static Result align(MiotSpec fake, MiotSpec real) {
        if (fake == null || real == null) return new Result("[]", 0, 0);

        Map<String, List<Candidate>> realProps = new LinkedHashMap<>();
        Map<String, List<Candidate>> realActions = new LinkedHashMap<>();
        for (MiotSpec.Service s : real.services) {
            String svc = s.name();
            for (MiotSpec.Prop p : s.properties) {
                if (!p.writable()) continue;   // 只读属性（状态/故障码）不能当控制目标
                String k = semanticKey(p.type, p.comment, p.description);
                if (k.isEmpty()) continue;
                Candidate c = new Candidate(k, svc, p.key(), label(p.comment, p.name()), p.format);
                realProps.computeIfAbsent(k, x -> new ArrayList<>()).add(c);
            }
            for (MiotSpec.Action a : s.actions) {
                String k = semanticKey(a.type, "", a.description);
                if (k.isEmpty()) continue;
                Candidate c = new Candidate(k, svc, a.key(), a.name(), "");
                realActions.computeIfAbsent(k, x -> new ArrayList<>()).add(c);
            }
        }

        JSONArray map = new JSONArray();
        int matched = 0;
        int total = 0;
        List<Line> lines = new ArrayList<>();

        // 假设备的可写属性 → 真设备同名属性
        for (MiotSpec.Service s : fake.services) {
            for (MiotSpec.Prop p : s.properties) {
                if (!p.writable()) continue;
                total++;
                String k = semanticKey(p.type, p.comment, p.description);
                Candidate best = pick(realProps.get(k), s.name());
                String fakeLabel = label(p.comment, p.name());
                if (best == null) {
                    lines.add(new Line(KIND_PROPERTY, p.key(), null, fakeLabel, null, ""));
                    continue;
                }
                JSONObject rule = new JSONObject();
                putQuiet(rule, "from", p.key());
                putQuiet(rule, "to", best.keyId);
                putQuiet(rule, "kind", KIND_PROPERTY);
                map.put(rule);
                String note = sameFormat(p.format, best.format) ? "" : "取值格式不同，请核对";
                lines.add(new Line(KIND_PROPERTY, p.key(), best.keyId, fakeLabel, best.label, note));
                matched++;
            }
            // 假设备动作 → 真设备同名动作
            for (MiotSpec.Action a : s.actions) {
                total++;
                String k = semanticKey(a.type, "", a.description);
                Candidate best = pick(realActions.get(k), s.name());
                if (best == null) {
                    lines.add(new Line(KIND_ACTION, a.key(), null, a.name(), null, ""));
                    continue;
                }
                JSONObject rule = new JSONObject();
                putQuiet(rule, "from", a.key());
                putQuiet(rule, "to", best.keyId);
                putQuiet(rule, "kind", KIND_ACTION);
                map.put(rule);
                lines.add(new Line(KIND_ACTION, a.key(), best.keyId, a.name(), best.label, ""));
                matched++;
            }
        }

        return new Result(map.toString(), matched, total);
    }

    /**
     * 多个同名候选时优先选服务名一致的（如都叫「开关」服务），否则取第一个。
     * 这能显著减少「同一台设备里两个 on 分属不同 service」时的错配。
     */
    private static Candidate pick(List<Candidate> cands, String fakeService) {
        if (cands == null || cands.isEmpty()) return null;
        if (fakeService != null && !fakeService.isEmpty()) {
            for (Candidate c : cands) {
                if (fakeService.equalsIgnoreCase(c.service)) return c;
            }
        }
        return cands.get(0);
    }

    /** 从 type urn 取语义键；不是 urn 时退回官方中文名/描述。*/
    private static String semanticKey(String type, String comment, String description) {
        String seg = MiotSpec.typeSegment(type);
        if (!seg.isEmpty() && !"property".equals(seg) && !"action".equals(seg) && !"service".equals(seg)) {
            return seg.toLowerCase(Locale.ROOT);
        }
        String fallback = comment != null && !comment.isEmpty() ? comment : description;
        return fallback == null ? "" : fallback.trim().toLowerCase(Locale.ROOT);
    }

    /** 展示标签：官方中文名优先，其次英文 name。*/
    private static String label(String comment, String name) {
        if (comment != null && !comment.isEmpty()) return comment;
        return name == null ? "" : name;
    }

    /** org.json 的 put 抛受检异常，这里的值都是简单字符串，失败可安全忽略。*/
    private static void putQuiet(JSONObject o, String key, String value) {
        try {
            o.put(key, value);
        } catch (Throwable ignored) {
        }
    }

    private static boolean sameFormat(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return true;
        if (a.equals(b)) return true;
        // bool 与 int 的 0/1 通常能互通，不算格式冲突
        boolean aBool = MiotSpec.FORMAT_BOOL.equals(a);
        boolean bBool = MiotSpec.FORMAT_BOOL.equals(b);
        boolean aInt = a.startsWith("int") || a.startsWith("uint");
        boolean bInt = b.startsWith("int") || b.startsWith("uint");
        return (aBool && bInt) || (bBool && aInt);
    }
}
