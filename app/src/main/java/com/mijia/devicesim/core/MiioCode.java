/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:39:00 +08:00
 */
package com.mijia.devicesim.core;

/**
 * 本地应答统一使用的 miIO 错误码常量（官方规则，不是自创）。
 *
 * <p>要点：
 * <ul>
 *   <li>{@code 0} = 成功；{@code 1} = 网关已接收（异步指令语义）；</li>
 *   <li>失败码是负数，官方形状 {@code -70xxxyzzz}：70 + siid(3) + piid(2) + code(2)，</li>
 *   <li>siid / piid / aiid 必须是数字且非负，字符串形式的 id 一律视为非法；</li>
 *   <li>应答里的 did 必须和请求里的 did 一字不差地回显。</li>
 * </ul>
 *
 * <p>这个类的目的不是「自己造错误码」，而是把散落在各 Hook 里的字面量 0 / 手写负数
 * 收敛成一处，以后对着官方表补码时只改这里。
 */
public final class MiioCode {

    private MiioCode() {
    }

    /** 成功。*/
    public static final int OK = 0;
    /** 网关已接收（异步执行，结果稍后由属性变化体现）。*/
    public static final int ACCEPTED = 1;

    /** siid / piid / aiid 合法区间：官方是数字 id，不允许负数，也不应该长到越界。*/
    public static boolean validId(int id) {
        return id >= 0 && id <= 1_000_000;
    }

    /** 属性键合法性：两个 id 都必须是数字 id。*/
    public static boolean validProp(int siid, int piid) {
        return validId(siid) && validId(piid);
    }

    /** 动作/事件键合法性。*/
    public static boolean validAction(int siid, int aiid) {
        return validId(siid) && validId(aiid);
    }

    /**
     * 按官方 {@code -70xxxyzzz} 位段拼一个失败码。
     *
     * <p>例：siid=2、piid=1、code=1 → {@code -700020101}。
     * 只用于我们主动回失败（比如属性不存在）；正常控制一律先落本地状态机、回 0。
     */
    public static int failure(int siid, int piid, int code) {
        long body = 70_000_000L
                + (long) (Math.abs(siid) % 1000) * 10_000L
                + (long) (Math.abs(piid) % 100) * 100L
                + (Math.abs(code) % 100);
        return (int) -body;
    }

    /** 是不是失败码。*/
    public static boolean isFailure(int code) {
        return code < 0;
    }

    /**
     * 应答 did 回显校验：请求 did 和应答 did 必须一致。
     * 不一致时返回请求 did（宁可回显请求值，也不要把别的设备的 did 带出去）。
     */
    public static String echoDid(String requestDid, String responseDid) {
        if (requestDid == null) return responseDid;
        if (responseDid == null || !requestDid.equals(responseDid)) return requestDid;
        return responseDid;
    }
}
