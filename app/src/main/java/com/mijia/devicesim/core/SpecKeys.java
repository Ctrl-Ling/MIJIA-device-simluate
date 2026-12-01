/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:43:00 +08:00
 */
package com.mijia.devicesim.core;

/**
 * MIoT Spec 语义键的统一出口。
 *
 * <p>官方功能定义里每个属性/动作都挂在 {@code urn:miot-spec-v2:<kind>:<key>:<uuid>:<model>:<version>}，
 * 例如 {@code ...:property:on:...}、{@code ...:action:open:...}。真假设备对齐、语音口令、
 * 自动化能力、HA 实体映射都应该按这把「语义键」走，而不是按 siid:piid 或设备私有枚举。
 *
 * <p>之前 ForwardAligner 自己解析了一遍 urn，这里收敛成公共实现，后续新增消费者（语音、TCA、转发）
 * 直接调 {@link #of(String)}，语义一旦对齐就不会各写各的。
 */
public final class SpecKeys {

    private SpecKeys() {
    }

    /** 完整语义键，例如 {@code property:on} / {@code action:open} / {@code event:motion}；无法识别返回空串。*/
    public static String of(String type) {
        if (type == null) return "";
        int i = type.indexOf(":spec-v2:");
        if (i < 0) return "";
        String rest = type.substring(i + ":spec-v2:".length());
        String[] parts = rest.split(":");
        if (parts.length < 2) return "";
        String kind = parts[0].trim();
        String key = parts[1].trim();
        if (kind.isEmpty() || key.isEmpty()) return "";
        return kind + ":" + key;
    }

    /** 只取值段（{@code property:on} → {@code on}），兼容既有按 key 比对的消费者。*/
    public static String valueSegment(String type) {
        String full = of(type);
        int c = full.indexOf(':');
        return c < 0 ? "" : full.substring(c + 1);
    }

    /** urn 里的种类段：property / action / event / service。*/
    public static String kind(String type) {
        String full = of(type);
        int c = full.indexOf(':');
        return c < 0 ? "" : full.substring(0, c);
    }

    /**
     * 兼容旧行为：拿值段；不是合法 urn 时退回官方中文名/描述。
     * ForwardAligner 等已上线逻辑走这个入口，保证改实现不改行为。
     */
    public static String legacy(String type, String fallback) {
        String seg = valueSegment(type);
        if (!seg.isEmpty()) return seg.toLowerCase(java.util.Locale.ROOT);
        return fallback == null ? "" : fallback.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
