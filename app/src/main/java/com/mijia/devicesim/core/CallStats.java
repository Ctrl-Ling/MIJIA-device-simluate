package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 按型号统计调用流水 —— 详情页那张「模拟使用情况」用的数。
 *
 * <p>v538 修口径：原来 {@code total} 是把该型号所有 op（米家 GET/SET、EVENT、HA）
 * 一起数，但 {@code failed} 只数 HA 的失败，于是「24 小时 50 次，失败 3」里的 50 次
 * 大头是米家本地读写、3 次却只是 HA 的失败——两个数根本不对应。现在统一按该型号
 * 全部条目算总数，再分桶（米家读 / 米家写 / HA / 事件 / 其它），失败仍然只认 HA
 * （本地 GET 的 out 是属性值、SET 的 out 是校正后的值，没有成败语义）。
 *
 * <p>纯计算，可直接 JVM 单测。
 */
public final class CallStats {

    /** 一次统计的结果：先用 total 报总量，再按桶拆开。 */
    public static final class Tally {
        /** 该型号 24 小时内的全部条目（所有 op）。*/
        public int total;
        /** 米家侧读（GET）。*/
        public int localRead;
        /** 米家侧写（SET）。*/
        public int localWrite;
        /** 模块自身事件（EVENT）。*/
        public int event;
        /** HA 下发（HA）。*/
        public int ha;
        /** 其它 op（ACTION / SUBSCRIBE / ACCEPT / INJECT…）。*/
        public int other;
        /** 仅统计 HA 的失败：out 不以 ok 开头。*/
        public int failed;
        /** 最近一条 HA 失败原因（没有失败为空串）。*/
        public String lastFail = "";
    }

    /** HA 下发的 op 值（写在 {@code HaBridge} 里，core 包不反向依赖 bridge，值复制一份）。*/
    private static final String HA_OP = "HA";

    private CallStats() {
    }

    public static Tally ofModel(String rawLog, String model, long since) {
        return tally(rawLog, since, model, null);
    }

    /** v555：按设备 did 精确统计；详情页从设备列表进来时用这一份，不再混入同型号其它台。*/
    public static Tally ofDevice(String rawLog, String did, long since) {
        return tally(rawLog, since, null, did);
    }

    private static Tally tally(String rawLog, long since, String model, String did) {
        Tally t = new Tally();
        if (rawLog == null || rawLog.trim().isEmpty()) return t;
        if ((model == null || model.isEmpty()) && (did == null || did.isEmpty())) return t;
        long newestFailTs = Long.MIN_VALUE;
        try {
            JSONArray arr = new JSONArray(rawLog);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (model != null && !model.isEmpty() && !model.equals(o.optString("model", ""))) continue;
                if (did != null && !did.isEmpty() && !did.equals(o.optString("did", ""))) continue;
                long ts = o.optLong("ts", 0L);
                if (ts < since) continue;
                t.total++;
                String op = o.optString("op", "").trim();
                if (HA_OP.equals(op)) {
                    t.ha++;
                } else if (CallLog.OP_GET.equals(op)) {
                    t.localRead++;
                } else if (CallLog.OP_SET.equals(op)) {
                    t.localWrite++;
                } else if (CallLog.OP_EVENT.equals(op)) {
                    t.event++;
                } else {
                    t.other++;
                }
                if (!HA_OP.equals(op)) continue;
                String out = o.optString("out", "").trim();
                if (out.startsWith("ok")) continue;
                t.failed++;
                if (ts >= newestFailTs) {
                    newestFailTs = ts;
                    t.lastFail = out;
                }
            }
        } catch (Throwable ignored) {
            // 流水损坏就按「没统计到」处理，详情页照常显示其它行
        }
        return t;
    }

    /**
     * 详情页那一行的文案。
     *
     * <p>只有一种 op 时保持旧样子（「24 小时 12 次」），混着来时才把分项摊开，
     * 否则「50 次」和「失败 3」看起来还是同一个口径。
     */
    public static String describe(Tally t) {
        if (t == null || t.total == 0) return "24 小时 0 次";
        StringBuilder sb = new StringBuilder("24 小时 ").append(t.total).append(" 次");
        StringBuilder parts = new StringBuilder();
        int kinds = 0;
        if (t.localRead > 0) {
            parts.append("米家读 ").append(t.localRead);
            kinds++;
        }
        if (t.localWrite > 0) {
            if (kinds++ > 0) parts.append(" · ");
            parts.append("米家写 ").append(t.localWrite);
        }
        if (t.ha > 0) {
            if (kinds++ > 0) parts.append(" · ");
            parts.append("HA ").append(t.ha);
        }
        if (t.event > 0) {
            if (kinds++ > 0) parts.append(" · ");
            parts.append("事件 ").append(t.event);
        }
        if (t.other > 0) {
            if (kinds++ > 0) parts.append(" · ");
            parts.append("其它 ").append(t.other);
        }
        if (kinds >= 2) sb.append("（").append(parts).append("）");
        if (t.failed > 0) {
            sb.append("，HA 失败 ").append(t.failed);
            if (!t.lastFail.isEmpty()) sb.append("（最近一次 ").append(t.lastFail).append("）");
        }
        return sb.toString();
    }

    /** 流水里的 op 是英文裸词，详情页那列要中文；认不出的原样返回。 */
    public static String opLabel(String op) {
        String o = op == null ? "" : op.trim();
        if (o.isEmpty()) return "-";
        if (CallLog.OP_GET.equals(o)) return "读";
        if (CallLog.OP_SET.equals(o)) return "写";
        if (CallLog.OP_EVENT.equals(o)) return "事件";
        if (HA_OP.equals(o)) return "HA 下发";
        if (CallLog.OP_ACTION.equals(o)) return "动作";
        if (CallLog.OP_SUBSCRIBE.equals(o)) return "订阅";
        if (CallLog.OP_ACCEPT.equals(o)) return "受理";
        if (CallLog.OP_INJECT.equals(o)) return "注入";
        return o;
    }
}
