/*
 * v422：回写防抖状态机（纯 Java，无 Android 依赖，可 JVM 单测）
 */
package com.mijia.devicesim.logic;


/**
 * 本地写入后的回写闸：HA 回读值是否应当被拦下、防抖牌是否应当撤掉。
 *
 * <p>v419 引入「防抖牌永不撤」、v420 修复时把判定散在 HaBridge 内部；这里把它收成一个
 * 纯函数，输入是牌与 HA 回读、输出只有拦截/放行，十个用例里前六个直接覆盖这段。
 */
public final class EchoGate {

    private EchoGate() {
    }

    public enum Decision {
        /** 挡掉：HA 还是旧值，别写回本地。*/
        BLOCK,
        /** 放行并撤牌：新值已确认、牌超龄，或根本没牌。*/
        RELEASE
    }

    /** 是否立牌：只有配置了 HA 映射且 HA 通道可用时才参与对账拦截。*/
    public static boolean shouldGuard(boolean hasHaMapping, boolean haEnabled) {
        return hasHaMapping && haEnabled;
    }

    /** 一次回读的判定。调用方负责在 RELEASE 时撤牌、BLOCK 时跳过写回。*/
    public static Decision decide(Object guardValue, long guardCreatedAt, Object haValue,
                                  long haChangedMs, long nowMs, long maxAgeMs) {
        // 硬上限最前：无映射 / 下发失败 / 实体永不更新时，牌到点必撤
        if (HaTimestamp.expired(guardCreatedAt, nowMs, maxAgeMs)) return Decision.RELEASE;
        if (haChangedMs > 0L) {
            return HaTimestamp.olderThanWrite(haChangedMs, guardCreatedAt)
                    ? Decision.BLOCK : Decision.RELEASE;
        }
        // 无时间戳：退回值比较
        return sameValue(guardValue, haValue) ? Decision.RELEASE : Decision.BLOCK;
    }

    /** 值相等判定：布尔/数值/字符串按 HA 常见写法归一后比较。*/
    public static boolean sameValue(Object a, Object b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        Boolean ba = asBoolean(a);
        Boolean bb = asBoolean(b);
        if (ba != null && bb != null) return ba.equals(bb);
        try {
            return Math.abs(((Number) a).doubleValue() - ((Number) b).doubleValue()) < 0.0001d;
        } catch (Throwable ignored) {
            return String.valueOf(a).equalsIgnoreCase(String.valueOf(b));
        }
    }

    private static Boolean asBoolean(Object v) {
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
}
