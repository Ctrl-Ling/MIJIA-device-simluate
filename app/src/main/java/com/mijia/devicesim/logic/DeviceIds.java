/*
 * v616：控制中心卡片 id 的解析规则（纯 Java，无 Android 依赖，可 JVM 单测）
 */
package com.mijia.devicesim.logic;


/**
 * {@code DeviceInfo.getId()} 的返回值怎么还原成 did。
 *
 * <p>601 的建卡字节码里，拿到的 id 先过一次 {@code removePrefix("d:")} 才交给
 * {@code getDeviceByDid}，旁边还有一处 {@code startsWith("c:env")} 的前缀判断 ——
 * 也就是说这个 id 是带类型前缀的复合串，不是裸 did。
 *
 * <p>v609 曾把它直接当 did 交给设备仓库查，结果永远查不到、永远放行：不报错、不崩溃，
 * 只是修复静默失效。所以这段判断单独提出来，配用例。
 */
public final class DeviceIds {

    /** did 的类型前缀。*/
    public static final String DID_PREFIX = "d:";

    private DeviceIds() {
    }

    /**
     * 把 {@code DeviceInfo.getId()} 的结果还原成 did。
     *
     * @param id 原始 id，可能为 null
     * @return 去掉 {@code d:} 前缀后的 did；入参为空或只剩前缀时返回 null（调用方据此放行）
     */
    public static String stripDidPrefix(String id) {
        if (id == null) return null;
        String s = id.startsWith(DID_PREFIX) ? id.substring(DID_PREFIX.length()) : id;
        return s.isEmpty() ? null : s;
    }
}
