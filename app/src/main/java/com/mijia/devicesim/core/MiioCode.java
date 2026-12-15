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

    /** siid / piid / aiid 合法区间：官方是数字 id，不允许负数，也不应该长到越界。*/
    public static boolean validId(int id) {
        return id >= 0 && id <= 1_000_000;
    }

    /** 属性键合法性：两个 id 都必须是数字 id。*/
    public static boolean validProp(int siid, int piid) {
        return validId(siid) && validId(piid);
    }

}
