/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 13:45:00 +08:00
 */
package com.mijia.devicesim.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 设备仓库（{@code device.impl.DeviceManagerImpl}）里哪些「按 did 查设备」的方法该注入假设备。
 *
 * <p>背景：这个仓库上挂着七八个 {@code (String) -> Device} 的方法名，其中一部分是
 * 「隐藏成员表 / 子成员表」的附属查询。往附属表里塞假设备，场景页那层会把假设备当成
 * 「组内隐藏成员」直接丢掉，所以 {@code DeviceListHook} 一直是「这个类里只注
 * {@code getDeviceByDid}，别的全跳过」。
 *
 * <p>v604 补了第二个：米家 11.11.601 的选设备页（{@code specscene.manager.Oooo000#getAllData}
 * 与 {@code specscene.device.EditDurationDeviceList}）走的是接口 {@code _m_j.ri7}，而这个接口的
 * 实现类就是同一个 {@code DeviceManagerImpl}；它调的另一半入口是 {@code o00Oo0(String) -> Device}，
 * 与 {@code getDeviceByDid} 完全同签名。名字不在放行表里 → 模拟 did 查出来是 null → 设备在
 * 「名单里 did 有、按 did 解析 Device 失败」这一步被丢掉，这就是 601 上新建自动化选不到模拟设备
 * 的直接原因。
 *
 * <p>放行依据（601 dex 全量核对，{@code o00Oo0} 共 10 个调用点）：{@code zef}（扬声器组取名）×2、
 * {@code specscene.manager.Oooo000} ×2、{@code specscene.device.EditDurationDeviceList}、
 * {@code _m_j.hia}、{@code _m_j.ifg}、配网页 {@code InitNameBaseActivity} /
 * {@code InitDeviceMoreSettingActivity} / {@code InitLightGroupControlActivity} ——
 * 全部是普通「按 did 取一台设备」，没有一处是隐藏成员语义。
 *
 * <p>注入本身也是窄口的：{@code BY_DID} 只在 did 落在模块保留段（{@link Consts#isSimulatedDid}）
 * 时才 {@code setResult}，真实 did 一律走原逻辑。
 */
public final class DeviceLookupNames {

    /**
     * 可以注入假设备的主查询入口。名字是混淆产物，其它版本没有对应方法时自然不命中，
     * 所以这份表跨版本共用。
     */
    private static final Set<String> MAIN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "getDeviceByDid",
            "o00Oo0"
    )));

    private DeviceLookupNames() {
    }

    /** 这个名字是不是「按 did 查一台设备」的主入口（可以注假设备，而不是附属表）。*/
    public static boolean isMainLookup(String methodName) {
        return methodName != null && MAIN.contains(methodName);
    }

    /** 放行表本身，日志里打出来用。*/
    public static Set<String> mainLookups() {
        return MAIN;
    }
}
