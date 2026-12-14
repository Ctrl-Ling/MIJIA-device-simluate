package com.mijia.devicesim.logic;

/**
 * 值的宽松转换与文本缩短——纯函数，放在 logic 层便于单测。
 *
 * <p>v509 收口：{@code asBoolean} 在 {@code HaBridge}（HA 状态值）与 {@code EchoGate}（回声比对）
 * 里各有一份逐字相同的实现；{@code brief} 在三个面板 hook（卡片属性同步、宿主 API、spec 面板）
 * 里各有一份。口径必须一致：同一个 "on" 不能在一处算真、另一处算假。
 */
public final class Values {

    private Values() {
    }

    /**
     * 布尔 / 数字 / 字符串 → Boolean。
     *
     * <p>认不出来返回 {@code null}，而不是 {@code false}——调用方靠 null 区分「明确为假」和
     * 「这个值压根不是布尔」，比如 HA 里 {@code unknown} 不能被当成关闭。
     */
    public static Boolean asBool(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) {
            double n = ((Number) v).doubleValue();
            if (n == 0d) return Boolean.FALSE;
            if (n == 1d) return Boolean.TRUE;
            return null;
        }
        if (v instanceof String) {
            String s = ((String) v).trim();
            if ("true".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s) || "1".equals(s)) return Boolean.TRUE;
            if ("false".equalsIgnoreCase(s) || "off".equalsIgnoreCase(s) || "0".equals(s)) return Boolean.FALSE;
        }
        return null;
    }

    /**
     * 宽松还原用户输入 / 历史文本的类型：空串、布尔、整数、浮点，认不出就当字符串。
     * null 按空串处理，避免调用方各自再写一份 null/trim/异常兜底。
     */
    public static Object parseLoose(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.isEmpty()) return "";
        if (t.equalsIgnoreCase("true")) return Boolean.TRUE;
        if (t.equalsIgnoreCase("false")) return Boolean.FALSE;
        try {
            if (t.contains(".")) return Double.parseDouble(t);
            return Long.parseLong(t);
        } catch (Throwable ignored) {
            return t;
        }
    }

    /** 日志里用的短值：超过 {@code max} 截断并加省略号，null 显式写成 "null"。*/
    public static String brief(Object v, int max) {
        if (v == null) return "null";
        String s = String.valueOf(v);
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /** 日志里用的短值，默认 40 字符。*/
    public static String brief(Object v) {
        return brief(v, 40);
    }
}
