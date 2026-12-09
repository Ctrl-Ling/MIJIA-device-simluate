/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 23:05:10 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SwitchPerfProbe;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XposedHelpers;

/**
 * 假设备 → 真米家设备的通用转发（「夺舍」）。
 *
 * <p>用户场景：米家里已经有一台真的通用设备（射频控制器 / 情景 mesh 开关 / 智能插座…），
 * 想再建一台<b>假的</b>设备拿一个更贴切的界面（比如电动窗帘），操作假设备时把命令
 * <b>转发给那台真设备执行</b>。这与 HA 桥接是两条独立通道：HA 桥接把命令 POST 到 HA，
 * 这里直接借米家自己的链路把命令发给真 did。
 *
 * <h3>为什么不用反射调用宿主 API / 不需要反编译签名</h3>
 * 米家插件的参数对象（{@code PropertyParam} / {@code ActionParam}）在 Panel Hook 里已经是
 * 合法的现成对象，里面带着 did/siid/piid/aiid。转发时只要把对象里的 did（以及可选编号）
 * 改成真设备的值，然后<b>放行原方法</b>——米家就会用它自己的原生链路下发到真设备。
 * 此时 did 已是真 did，本模块其余 Hook 的 {@code isOurDevice()} 一律返回 false 并放行，
 * 不会递归、不会被本地状态机吞掉。
 *
 * <h3>配置（写在设备 extra 里，随 config.json 一起保存）</h3>
 * <ul>
 *   <li>{@code forwardDid}：真设备 did（必填）。</li>
 *   <li>{@code forwardMap}：可选 JSON 数组，逐项映射：
 *       {@code {"from":"2:1","toDid":"真did","to":"2:1","kind":"property|action"}}
 *       from/to 均为 "siid:编号"；kind=property 指 piid，kind=action 指 aiid。
 *       toDid 缺省用 forwardDid；to 缺省与 from 相同。</li>
 * </ul>
 * 没有 forwardMap 时整台设备透传：只把 did 换成 forwardDid、编号原样不动。
 *
 * <p>所有异常一律吞掉，绝不因转发失败影响米家或假设备的本地反馈。
 */
public final class ForwardBridge {

    private ForwardBridge() {
    }

    /** extra key：转发目标真设备 did。*/
    public static final String K_FORWARD_DID = "forwardDid";
    /** extra key：逐项映射 JSON 数组。*/
    public static final String K_FORWARD_MAP = "forwardMap";

    public static final String KIND_PROPERTY = "property";
    public static final String KIND_ACTION = "action";

    private static final String TAG = "ForwardBridge";

    /** 一条转发规则。*/
    public static final class Rule {
        public String from = "";      // "siid:subId"（假设备侧）
        public String to = "";        // "siid:subId"（真设备侧）
        public String toDid = "";     // 目标真 did
        public String kind = "";      // property / action
        public String note = "";      // 诊断用

        public boolean valid() {
            return toDid != null && toDid.length() > 0
                    && from != null && from.length() > 0
                    && to != null && to.length() > 0;
        }
    }

    /** extra key：转发开关（"1" 开 / "0" 关）。老配置没有这个键时按「配了 forwardDid 即为开」推断。*/
    public static final String K_FORWARD_ON = "forwardOn";

    /**
     * 这台设备的转发开关是否打开。
     *
     * <p>v382 起「真设备转发」和「HA 映射」是互斥功能：HA 侧开着时转发一律视为关，
     * 免得同一台假设备同时往两个方向下发。UI 在打开一边时会自动关掉另一边，
     * 这里再兜一层，防止手改 config.json 把两边同时打开。
     */
    public static boolean isOn(SimDevice dev) {
        if (dev == null || dev.extra == null) return false;
        if (HaBridge.isDeviceSwitchOn(dev)) return false;
        String flag = dev.extra.get(K_FORWARD_ON);
        if (flag != null && !flag.trim().isEmpty()) {
            return "1".equals(flag.trim()) || "true".equalsIgnoreCase(flag.trim());
        }
        String did = dev.extra.get(K_FORWARD_DID);
        return did != null && !did.trim().isEmpty();
    }

    /** 写转发开关；不动 forwardDid / forwardMap，关掉再打开能接着用原来的配置。*/
    public static void setOn(SimDevice dev, boolean on) {
        if (dev == null) return;
        if (dev.extra == null) dev.extra = new java.util.LinkedHashMap<>();
        dev.extra.put(K_FORWARD_ON, on ? "1" : "0");
    }

    /** 这台设备是否配了转发且开关打开。*/
    public static boolean enabled(SimDevice dev) {
        if (!isOn(dev)) return false;
        String did = dev.extra.get(K_FORWARD_DID);
        return did != null && did.trim().length() > 0;
    }

    /**
     * 查当前操作 (siid, subId, kind) 的转发规则。
     * 优先 forwardMap 里 from 精确匹配的一项；没有则用默认透传规则（编号不变、did=forwardDid）。
     * kind=property 时 subId 是 piid，kind=action 时 subId 是 aiid。
     */
    public static Rule ruleFor(SimDevice dev, int siid, int subId, String kind) {
        if (!enabled(dev)) return null;
        String defaultDid = dev.extra.get(K_FORWARD_DID).trim();
        String key = siid + ":" + subId;
        String raw = dev.extra.get(K_FORWARD_MAP);
        if (raw != null && raw.trim().length() > 0) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String from = o.optString("from", "").trim();
                    if (!from.equals(key)) continue;
                    String ruleKind = o.optString("kind", "").trim();
                    // kind 填了且和当前通道不符就跳过（避免属性规则误匹配动作）
                    if (!ruleKind.isEmpty() && !ruleKind.equalsIgnoreCase(kind)) continue;
                    Rule r = new Rule();
                    r.from = from;
                    r.to = o.optString("to", from).trim();
                    r.toDid = o.optString("toDid", defaultDid).trim();
                    r.kind = ruleKind.isEmpty() ? kind : ruleKind;
                    r.note = "map[" + i + "]";
                    if (r.valid()) return r;
                }
            } catch (Throwable t) {
                Log.v(TAG + " forwardMap 解析失败: " + HookMsg(t));
            }
        }
        // 默认透传：编号不变
        Rule r = new Rule();
        r.from = key;
        r.to = key;
        r.toDid = defaultDid;
        r.kind = kind;
        r.note = "default";
        return r.valid() ? r : null;
    }

    /**
     * 把一个米家参数对象（PropertyParam / ActionParam）改写成指向真设备。
     * 成功返回 true——调用方应<b>放行原方法</b>（不 setResult、不主动回调），
     * 让米家把它下发到真设备；返回 false 表示改写失败，调用方走原来的本地逻辑。
     *
     * @param paramObj 参数对象
     * @param rule     转发规则
     * @param fakeDid  当前假 did（用于在字段里定位 did 值）
     */
    public static boolean rewrite(Object paramObj, Rule rule, String fakeDid) {
        if (paramObj == null || rule == null || !rule.valid()) return false;
        try {
            // 1) did：按「值等于假 did」定位并改写，不依赖字段名（R8 可能改字段名）
            boolean didSet = setStringFieldByValue(paramObj, fakeDid, rule.toDid);
            if (!didSet) {
                // 兜底：常见字段名
                didSet = setFieldQuiet(paramObj, "did", rule.toDid);
            }
            if (!didSet) {
                Log.w(TAG + " 改写 did 失败（未找到 did 字段），参数类=" + paramObj.getClass().getName());
                return false;
            }

            // 2) 编号：from → to。只在两者不同时才改，尽量少碰对象
            int[] from = parseKey(rule.from);
            int[] to = parseKey(rule.to);
            if (from != null && to != null && (from[0] != to[0] || from[1] != to[1])) {
                setIntFieldByName(paramObj, "siid", to[0]);
                if (KIND_ACTION.equalsIgnoreCase(rule.kind)) {
                    setIntFieldByName(paramObj, "aiid", to[1]);
                } else {
                    setIntFieldByName(paramObj, "piid", to[1]);
                }
            }
            Log.d(TAG + " 已改写参数 → 真设备 " + rule.toDid + " " + rule.from + "->" + rule.to
                    + " (" + rule.note + ")");
            return true;
        } catch (Throwable t) {
            Log.w(TAG + " 改写参数异常: " + HookMsg(t));
            return false;
        }
    }

    /** 记录一条转发流水，导出诊断里能看到「假设备哪个操作转发到了哪台真设备」。*/
    public static void record(Context ctx, SimDevice dev, String did, String key, Rule rule) {
        try {
            CallLog.record(ctx, CallLog.OP_EVENT, did, dev == null ? "" : dev.model, key,
                    "forward", "→" + (rule == null ? "?" : rule.toDid + "/" + rule.to), 0L,
                    "forward-bridge" + (rule == null ? "" : "/" + rule.note));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 改写 RN 通道的 params JSON 字符串：把里面每条的 did（值等于 fakeDid）换成真 did，
     * 并按 rule 把 siid/piid（或 siid/aiid）改成目标编号。用于 {@code callMethodFromCloud}
     * 放行给米家原生链路时带着真设备信息。改写失败返回原串。
     */
    public static String rewriteRnParams(String params, Rule rule, String fakeDid) {
        if (params == null || rule == null || !rule.valid()) return params;
        try {
            String text = params.trim();
            int[] from = parseKey(rule.from);
            int[] to = parseKey(rule.to);
            boolean renumber = from != null && to != null
                    && (from[0] != to[0] || from[1] != to[1]);

            // 兼容 "[...]" 与 {"params":[...]} 两种包法
            JSONArray arr;
            JSONObject wrapper = null;
            if (text.startsWith("[")) {
                arr = new JSONArray(text);
            } else {
                wrapper = new JSONObject(text);
                arr = wrapper.optJSONArray("params");
            }
            if (arr == null) return params;

            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (fakeDid != null && fakeDid.equals(o.optString("did", ""))) {
                    o.put("did", rule.toDid);
                }
                if (renumber && o.has("siid") && o.optInt("siid", -1) == from[0]) {
                    o.put("siid", to[0]);
                    String subKey = KIND_ACTION.equalsIgnoreCase(rule.kind)
                            ? (o.has("aiid") ? "aiid" : "actionId") : "piid";
                    if (o.has(subKey) && o.optInt(subKey, -1) == from[1]) {
                        o.put(subKey, to[1]);
                    }
                }
            }
            return wrapper != null ? wrapper.toString() : arr.toString();
        } catch (Throwable t) {
            Log.v(TAG + " RN 参数改写失败，用原串: " + HookMsg(t));
            return params;
        }
    }

    /* ---------- 主动下发（v205）：异构设备，按值分派到真设备动作 ---------- */

    /**
     * 主动下发规则。区别于 {@link Rule}（改 did 放行）：这里把假设备的一次操作翻译成
     * 真设备的一次 doAction / setPropertyValue，可带值条件与入参。
     */
    public static final class ActiveRule {
        public String from = "";          // "siid:subId"（假设备侧）
        public String valueKey = null;    // "null" 表示不限值；否则是写入值的字符串形式
        public String toDid = "";
        public String toAction = "";      // "siid:aiid"，非空则调 doAction
        public String toProperty = "";    // "siid:piid"，非空则调 setPropertyValue
        public String value = null;       // toProperty 时写入真设备的值
        public List<HostApiCaller.Arg> args = new ArrayList<HostApiCaller.Arg>();

        public boolean valid() {
            if (toDid == null || toDid.isEmpty() || from == null || from.isEmpty()) return false;
            return (toAction != null && !toAction.isEmpty())
                    || (toProperty != null && !toProperty.isEmpty());
        }
    }

    /**
     * 查主动下发规则：forwardMap 里带 toAction/toProperty 的项才算。
     *
     * @param kind   "property" / "action"（决定 from 的 subId 是 piid 还是 aiid）
     * @param want   本次写入/动作携带的值；属性规则可用 valueKey 限定只在某些值下命中
     */
    public static ActiveRule activeRuleFor(SimDevice dev, int siid, int subId, String kind,
                                           Object want) {
        if (!enabled(dev)) return null;
        String raw = dev.extra.get(K_FORWARD_MAP);
        if (raw == null || raw.trim().isEmpty()) return null;
        String defaultDid = dev.extra.get(K_FORWARD_DID).trim();
        String key = siid + ":" + subId;
        String wantStr = want == null ? "" : String.valueOf(want);
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String from = o.optString("from", "").trim();
                if (!from.equals(key)) continue;
                String action = o.optString("toAction", "").trim();
                String prop = o.optString("toProperty", "").trim();
                if (action.isEmpty() && prop.isEmpty()) continue; // 不是主动下发规则
                // 属性写入按值分派：value 限定只在写入值相等时命中
                String val = o.optString("value", "").trim();
                if (!val.isEmpty() && !val.equals(wantStr)) continue;
                ActiveRule r = new ActiveRule();
                r.from = from;
                r.valueKey = val.isEmpty() ? null : val;
                r.toDid = o.optString("toDid", defaultDid).trim();
                r.toAction = action;
                r.toProperty = prop;
                r.value = o.optString("value", "").trim();
                JSONArray ja = o.optJSONArray("args");
                if (ja != null) {
                    for (int j = 0; j < ja.length(); j++) {
                        JSONObject a = ja.optJSONObject(j);
                        if (a == null) continue;
                        String an = a.optString("name", "").trim();
                        if (an.isEmpty()) continue;
                        Object av = a.opt("value");
                        if (av instanceof Number) r.args.add(new HostApiCaller.Arg(an, ((Number) av).intValue()));
                        else r.args.add(new HostApiCaller.Arg(an, String.valueOf(av)));
                    }
                }
                if (r.valid()) return r;
            }
        } catch (Throwable t) {
            Log.v(TAG + " activeRule 解析失败: " + HookMsg(t));
        }
        return null;
    }

    /** 执行主动下发规则。成功返回 true（调用方应消费事件、不再走本地逻辑）。 */
    public static boolean fire(Context ctx, ActiveRule r) {
        if (r == null || !r.valid()) return false;
        if (!r.toAction.isEmpty()) {
            int[] a = parseKey(r.toAction);
            if (a == null) return false;
            return HostApiCaller.doAction(ctx, r.toDid, a[0], a[1], r.args);
        }
        int[] p = parseKey(r.toProperty);
        if (p == null) return false;
        Object val = r.value;
        // 值尽量还原成 Number / Boolean，让米家参数类型正确
        if (r.value != null) {
            String v = r.value.trim();
            if ("true".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v)) {
                val = Boolean.parseBoolean(v);
            } else {
                try {
                    if (v.contains(".")) val = Double.parseDouble(v);
                    else val = Integer.parseInt(v);
                } catch (NumberFormatException ignored) {
                    val = v;
                }
            }
        }
        return HostApiCaller.setProperty(ctx, r.toDid, p[0], p[1], val);
    }

    /**
     * 统一主动下发入口（v207）：任何写通道（HostApi / SpecPanel / RN 各条）都能调。
     *
     * <p>历史 bug：v206 只在 HostApi / SpecPanel 两条通道里调了 activeRuleFor+fire，
     * RN 插件设备（如 yeelink.light.lamp22 显示器挂灯）的详情页开关走的是
     * {@code MIOTSpec.setProperty} / {@code /miotspec/prop/set} 等 RN 通道，直接写本地状态，
     * 转发生成规则从未被执行 → 真设备收不到命令。这里把判断封装成一处，供所有通道复用。
     *
     * <p>不消费事件：调用方在转发后仍可写本地状态，让假设备界面立即反馈开关变化。
     *
     * @return 命中并成功下发返回 true；未配置/未命中/下发失败返回 false。
     */
    public static boolean tryActiveForward(Context ctx, SimDevice dev, String did,
                                           int siid, int subId, String kind, Object want) {
        SwitchPerfProbe.onForward();   // v421：切家庭窗口内的实际转发下发次数
        try {
            ActiveRule ar = activeRuleFor(dev, siid, subId, kind, want);
            if (ar == null) return false;
            boolean ok = fire(ctx, ar);
            if (ok) {
                record(ctx, dev, did,
                        siid + ":" + subId + (want == null ? "" : "=" + brief(want)),
                        diagRule(ar));
            }
            return ok;
        } catch (Throwable t) {
            Log.v(TAG + " tryActiveForward 异常: " + HookMsg(t));
            return false;
        }
    }

    private static String brief(Object v) {
        String s = v == null ? "" : String.valueOf(v);
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    /** 把主动下发规则转成一条仅用于流水诊断的 Rule（toDid/to/note 有值）。 */
    public static Rule diagRule(ActiveRule r) {
        Rule d = new Rule();
        if (r == null) return d;
        d.toDid = r.toDid;
        d.to = r.toAction.isEmpty() ? r.toProperty : r.toAction;
        d.note = "active" + (r.valueKey == null ? "" : "/value=" + r.valueKey);
        return d;
    }

    /** 给 UI 显示一行摘要：已配/未配 + 目标 did + 规则数。*/
    public static String describe(SimDevice dev) {
        if (!enabled(dev)) return "未启用（extra.forwardDid 为空）";
        String did = dev.extra.get(K_FORWARD_DID).trim();
        int n = 0;
        String raw = dev.extra.get(K_FORWARD_MAP);
        if (raw != null && raw.trim().length() > 0) {
            try {
                n = new JSONArray(raw).length();
            } catch (Throwable ignored) {
            }
        }
        return "目标真设备 " + did + "（" + (n == 0 ? "整台透传" : n + " 条映射") + "）";
    }

    /* ---------- 反射小工具 ---------- */

    private static int[] parseKey(String key) {
        if (key == null) return null;
        String[] p = key.split(":");
        if (p.length < 2) return null;
        try {
            return new int[]{Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 遍历对象所有（含父类的）String 字段，把值等于 oldVal 的改成 newVal。*/
    private static boolean setStringFieldByValue(Object o, String oldVal, String newVal) {
        if (oldVal == null) return false;
        Class<?> c = o.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() != String.class) continue;
                if (Modifier.isFinal(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    if (oldVal.equals(f.get(o))) {
                        f.set(o, newVal);
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
        return false;
    }

    /** 按字段名设置一个 int 字段（沿继承链，int/Integer 都认）。*/
    private static boolean setIntFieldByName(Object o, String name, int val) {
        Class<?> c = o.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                Class<?> t = f.getType();
                if (t == int.class || t == Integer.class) {
                    f.set(o, val);
                    return true;
                }
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        return false;
    }

    /** 用 XposedHelpers 按字段名设置（字符串），失败返回 false。*/
    private static boolean setFieldQuiet(Object o, String name, Object val) {
        try {
            XposedHelpers.setObjectField(o, name, val);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String HookMsg(Throwable t) {
        String s = t == null ? "" : String.valueOf(t);
        return s.length() > 120 ? s.substring(0, 120) : s;
    }
}
