package com.mijia.devicesim.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * v683 补（夜间自查第 1 轮）：haMap 的**语义相等**判断。
 *
 * <p>批量写入之后要「读回来核对台数」，以前是拿期望的 JSON 原文和读回的原文做
 * {@code String.equals}。这条判据在真实链路上不成立：整份配置要经过
 * 「SimDevice 序列化 → Provider 存盘 → 读回 → 解析」，任何一层只要重新序列化一次，
 * 键顺序、数字写法（`1` / `1.0`）、空白就会变。原文不等、语义相同 —— 用户看到的是
 * 「只写入 0/8 台，剩下的写盘没生效」，实际上早就写成功了。</p>
 *
 * <p>所以核对改成按语义比：把两份 haMap 解析成规则集合，逐条规则按键名排序拼成规范串，
 * 再整体排序后比较。规则顺序不影响语义（Hook 侧按 prop 取用），所以顺序也不参与比较。</p>
 *
 * <p>纯逻辑，不碰 Android，见 {@code HaMapCompareTest}。</p>
 */
public final class HaMapCompare {

    private HaMapCompare() {
    }

    /**
     * 两份 haMap 是否表达同一件事。
     *
     * <p>任一份解析不出来时退回「去空白后的原文相等」，不把坏数据当相同，
     * 也不因为坏数据直接判失败（可能只是空串）。</p>
     */
    public static boolean same(String expected, String actual) {
        String a = expected == null ? "" : expected.trim();
        String b = actual == null ? "" : actual.trim();
        if (a.equals(b)) return true;
        if (a.isEmpty() || b.isEmpty()) return false;
        try {
            List<String> ca = canon(a);
            List<String> cb = canon(b);
            return ca.equals(cb);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 夜间自查第 10 轮：一批写入之后，逐台核对「想要的那份」有没有真的落到读回来的配置里。
     *
     * <p>批量写入的返回值只说明落盘这一步没报错，不说明配置里真是这份（教训 1）。所以台数
     * 一律由读回来的配置数出来：读不到那台（被删了 / 清单过期）按「没落地」计，值不同也按
     * 「没落地」计。调用方只报这个数，不拿请求条数当结果。</p>
     *
     * @param want     期望写入的内容：did → haMap 原文
     * @param readBack 重新读回来的内容：did → haMap 原文（读不到的设备不放进来）
     * @return 真正落地的台数，0 到 want.size()
     */
    public static int count(Map<String, String> want, Map<String, String> readBack) {
        if (want == null || want.isEmpty()) return 0;
        int ok = 0;
        for (Map.Entry<String, String> e : want.entrySet()) {
            if (e.getKey() == null) continue;
            String actual = readBack == null ? null : readBack.get(e.getKey());
            if (actual == null) continue;
            if (same(e.getValue(), actual)) ok++;
        }
        return ok;
    }

    /** 把 haMap 原文规范化成「已排序的规则规范串」列表。*/
    static List<String> canon(String raw) throws Exception {
        JSONArray arr = new JSONArray(raw);
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            out.add(rule(o));
        }
        Collections.sort(out);
        return out;
    }

    /** 单条规则：键名排序后拼串，嵌套值递归规范化。*/
    private static String rule(JSONObject o) throws Exception {
        List<String> keys = new ArrayList<String>();
        Iterator<String> it = o.keys();
        while (it.hasNext()) keys.add(it.next());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder("{");
        for (String k : keys) {
            sb.append(k).append('=').append(value(o.opt(k))).append(';');
        }
        return sb.append('}').toString();
    }

    private static String value(Object v) throws Exception {
        if (v == null || v == JSONObject.NULL) return "null";
        if (v instanceof JSONObject) return rule((JSONObject) v);
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            // 数组顺序在 haMap 里有意义（caseMap 的档位顺序、access 列表），不做排序
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < a.length(); i++) {
                sb.append(value(a.opt(i))).append(',');
            }
            return sb.append(']').toString();
        }
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            // 1 与 1.0 视为同一个数；其余按原样，避免把 "1" 字符串当数字
            if (d == Math.rint(d) && !Double.isInfinite(d)) {
                return String.valueOf((long) d);
            }
            return String.valueOf(d);
        }
        return String.valueOf(v);
    }
}
