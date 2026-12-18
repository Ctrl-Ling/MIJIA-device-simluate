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
 * <p>v605 又补两个，依据是「场景卡片 / 定时器页显示设备缺失」这条路：
 *
 * <ul>
 *   <li>{@code OooOoo(String) -> Device}：三段回落 —— 先查
 *       {@code com.xiaomi.smarthome.device.module.OooO.OooO0o0(did)}（一个内存索引
 *       {@code Map.get(did)}），再查 {@code OooO.OooO(did)}（另两个 ConcurrentHashMap 兜底），
 *       最后才 {@code DeviceRouterFactory.getBleManager().getDeviceByDid(did)}。假设备不在这些
 *       内存索引里，BleManager 也没有，于是整条返回 null。601 上有 45 处调用它，包含
 *       {@code scene.ui.list.OooO0OO}（场景卡片列表）、{@code scene.activity.SmarthomeCreateAutoSceneActivity}
 *       （创建自动化）、{@code specscene.OooOO0O} —— 这正是「场景卡片显示设备缺失」的来源。</li>
 *   <li>{@code Ooooo00(String) -> Device}：字节码里只有一句
 *       {@code OooO.OooO(did)} 然后 return，是同一套内存查询的别名；25 处调用里有
 *       {@code scene.timer.*}（定时器列表/编辑）、{@code scene.activity.*}、
 *       {@code EditDurationDeviceList}。</li>
 * </ul>
 *
 * <p>没放行的两个同签名方法，理由记在这里免得以后重复挖：
 * {@code OooO0o0(String)} 遍历 {@code OooO.OooO0oO()} 的 values 比对 {@code Device.mac}，
 * **参数是 mac 不是 did**，放行也不会命中保留段（{@code isSimulatedDid} 为 false），属于
 * 无意义；{@code o0ooOoO(String)} 从 {@code OooO.OooO0O0[...]} 与 {@code sd3.OooO00o}
 * 拿到的 map 里 {@code get(key)}，key 的语义没确认，调用点只有 5 个，暂不动。
 *
 * <p>注入本身也是窄口的：{@code BY_DID} 只在 did 落在模块保留段（{@link Consts#isSimulatedDid}）
 * 时才 {@code setResult}，真实 did 一律走原逻辑。所以放行一个「参数其实是 mac」的方法也只是
 * 白挂一次 hook，不会改变任何真实行为。
 *
 * <p><b>这张表是全版本共用的</b>，所以核对过 501 上的情况：501 的
 * {@code device.impl.DeviceManagerImpl} 上 {@code (String) -> Device} 一共 7 个，是
 * {@code getDeviceByDid}、{@code o00000oo}、{@code o0000o0O}、{@code o0000OO0}、
 * {@code o0000oOo}、{@code o0000OoO}、{@code OooOO0} —— <b>{@code OooOoo} 与 {@code Ooooo00}
 * 在 501 上不存在</b>，所以这两项对 501 是空转（它们只对 601 有意义）。
 * 623 没有安装包可核对，但挂载侧还有两道保险：{@code isDeviceLookup} 要求
 * 「一个 String 参数 + 返回 Device」，{@code isSimulatedDid} 只认保留段 did，
 * 即便将来某个版本撞上同名，也不会被误改。
 */
public final class DeviceLookupNames {

    /**
     * 可以注入假设备的主查询入口。名字是混淆产物，其它版本没有对应方法时自然不命中，
     * 所以这份表跨版本共用。
     */
    private static final Set<String> MAIN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "getDeviceByDid",
            "o00Oo0",
            "OooOoo",
            "Ooooo00"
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
