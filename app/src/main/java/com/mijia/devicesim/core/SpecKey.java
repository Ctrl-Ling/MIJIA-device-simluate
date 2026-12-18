/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 09:12:00 +08:00
 */
package com.mijia.devicesim.core;

/**
 * {@code prop.siid.piid} 这类 spec 属性 key 的解析（v590）。
 *
 * <p>为什么单独拆出来：米家 11.11.601 的 {@code SpecStateUpdater#updateState} 收到的
 * value 集合里**不只有属性 key** —— 它自己还会塞一条 specUrn
 * （{@code urn:miot-spec-v2:device:xxx:...}）。之前把「解析不出 siid」当成
 * 「整批不可接管」直接放行，结果每次读都带着 specUrn，新挂点等于没装。
 * 这段判断是纯字符串逻辑，没有 Android 依赖，放到这里就能被 JVM 单测盖住。
 */
public final class SpecKey {

    /** 属性 key 前缀。*/
    public static final String PREFIX = "prop.";
    /** 解析不出来时的返回值。*/
    public static final int SEG_INVALID = -1;

    private SpecKey() {
    }

    /**
     * 是否是标准的三段式 {@code prop.<siid>.<piid>}。
     *
     * <p>specUrn、{@code action.*}、{@code event.*}、段数不对、出现非数字，一律不算。
     */
    public static boolean isProp(String key) {
        if (key == null || !key.startsWith(PREFIX)) return false;
        if (segCount(key) != 3) return false;
        return seg(key, 1) >= 0 && seg(key, 2) >= 0;
    }

    /** 取第 {@code idx} 段整数，取不到返回 {@link #SEG_INVALID}（{@code prop.3.1} 的 siid 是第 1 段）。*/
    public static int seg(String key, int idx) {
        if (key == null || idx < 0) return SEG_INVALID;
        int seg = 0;
        int start = 0;
        int len = key.length();
        for (int i = 0; i <= len; i++) {
            if (i != len && key.charAt(i) != '.') continue;
            if (seg == idx) {
                if (i == start) return SEG_INVALID;
                return parse(key, start, i);
            }
            seg++;
            start = i + 1;
        }
        return SEG_INVALID;
    }

    public static int siid(String key) {
        return seg(key, 1);
    }

    public static int piid(String key) {
        return seg(key, 2);
    }

    private static int segCount(String key) {
        if (key == null || key.isEmpty()) return 0;
        int n = 1;
        for (int i = 0; i < key.length(); i++) {
            if (key.charAt(i) == '.') n++;
        }
        return n;
    }

    private static int parse(String s, int from, int to) {
        long v = 0;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return SEG_INVALID;
            v = v * 10 + (c - '0');
            if (v > Integer.MAX_VALUE) return SEG_INVALID;
        }
        return (int) v;
    }
}
