/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-26 16:02:54 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 自动化选设备页：把启用中的模拟设备真正塞进列表（v148）。
 *
 * <p>623 的选设备页是 {@code EditControllableDeviceList} + {@code SpecSceneDeviceListViewModel}。
 * 数据流（反编译 11.10.623 classes21 确认）：
 * <ol>
 *   <li>{@code SpecSceneDeviceListViewModel#OooOOO()} 遍历 {@code Room#getDids()} 和
 *       {@code Home#getDids()}，逐个调 {@code lhr$OooO0O0#o00Ooo(did)} 解析成 Device，
 *       解析不到就 {@code LogType.SCENE "SceneDeviceList" "findDeviceById null: did=…"} 丢掉。
 *       模拟 did 由 {@link RoomDidsHook} 补进名单、由 {@link SceneDeviceStateHook} 解析出假
 *       Device，所以这一步日志能打出来 —— 但列表里还是看不到，问题在下一道闸。</li>
 *   <li>{@code SpecSceneConfigRepository#Ooooo00(pairs, mode, tcaMode, cont)}（Kotlin 协程
 *       {@code batchCheckTCA}）拿「did+model」去本地 TCA 库
 *       {@code LocalDataResource#OooOoo0(did)} 查「有没有可触发能力」，过期的按型号去云端刷，
 *       最后 {@code queryTCASupportFromDb} 返回一个 <b>Set&lt;did&gt;</b>。</li>
 *   <li>VM 建房间分组时只保留 {@code set.contains(did)} 的设备 —— 模拟 did 不在本地 TCA 库里，
 *       返回的 Set 里没有它，于是被静默过滤，页面只剩真设备。</li>
 * </ol>
 *
 * <p>所以这里补两刀：
 * <ul>
 *   <li>{@code OooOOO()} 返回后，把缺的模拟设备补成该页自己的 {@code DeviceInfo}
 *       （did / model / name / icon 四个字段，构造参数一模一样），保证走到分组那一步时
 *       「名单里找得到」；</li>
 *   <li>{@code batchCheckTCA} 的状态机 {@code SpecSceneConfigRepository$batchCheckTCA$1#invokeSuspend}
 *       返回最终 Set 时，把启用中的模拟 did 直接并进去，保证 {@code set.contains} 放行。
 *       这个挂点选的是协程续体：{@code Ooooo00} 本身会挂起，after 回调只能看到
 *       {@code COROUTINE_SUSPENDED}；续体的 {@code invokeSuspend} 才是真正把 Set 交回去的那一下。</li>
 * </ul>
 *
 * <p>只加启用中的模拟 did，真设备、真过滤逻辑一律不动。
 */
public final class ScenePickerListHook {

    private static final String GROUP = "scene-picker";

    /** 选设备页的 ViewModel（623 实测）。*/
    private static final String CL_LIST_VM = "com.xiaomi.smarthome.specscene.manager.SpecSceneDeviceListViewModel";
    /** {@code () -> List<DeviceInfo>}，页面数据的总出口。*/
    private static final String M_COLLECT = "OooOOO";

    /** 页面自己的小数据类 {@code SpecSceneDeviceListViewModel$OooO00o}(did, model, name, icon)。*/
    private static final String CL_ITEM = CL_LIST_VM + "$OooO00o";
    private static final String F_DID = "OooO00o";
    private static final String F_MODEL = "OooO0O0";

    /** {@code batchCheckTCA} 的续体：最终 Set 从这里返回。*/
    private static final String CL_TCA_FLOW =
            "com.xiaomi.smarthome.specscene.manager.SpecSceneConfigRepository$batchCheckTCA$1";
    private static final String M_RESUME = "invokeSuspend";

    /* ---------- 601 分支（v603） ---------- */

    /**
     * 601 的房间分组模型，对应 623 的「房间 + 设备列表 + 是否默认房间」：
     * {@code (String roomId, String roomName, List<DeviceInfo>, boolean isDefault)}。
     *
     * <p>601 把选设备页的数据出口从同步的 {@code SpecSceneDeviceListViewModel#OooOOO()} 改成了
     * 挂起函数 {@code getAllData}（状态机 {@code SpecSceneDeviceListViewModel$getAllData$1}）：
     * 它遍历 {@code Home#getRoomList()} / {@code Room#getDids()} / {@code Home#getDids()} 解析成
     * {@code Device}，再按房间拼成这个分组，最后 emit 进 {@code MutableSharedFlow}。
     * 也就是说**同步返回列表那个点没了**，但「每个房间一份分组」这个构造点还在 ——
     * 在它构造前把列表补上，效果与 623 上改返回值一致。
     */
    private static final String CL_ROOM_GROUP_601 = "_m_j.fff";

    /**
     * 601 的 DeviceInfo，4 个 String 构造。参数序在字节码里确认过
     * （{@code getAllData} 里 {@code new pcf(Device.did, Device.model, Device.name|扬声器组名, Device.getIcon())}），
     * 与 623 的 {@code SpecSceneDeviceListViewModel$OooO00o} 同形；第一个字段名仍是 {@code OooO00o}，
     * 所以读 did 的老代码不用改。
     */
    private static final String CL_ITEM_601 = "_m_j.pcf";
    private static final String M_GROUP_INIT = "<init>";

    private static final AtomicInteger sCollectHits = new AtomicInteger();
    private static final AtomicInteger sTcaHits = new AtomicInteger();
    /** 601：房间分组元素不是选设备页的 DeviceInfo 时跳过的次数（v605，排查用）。*/
    private static final AtomicInteger sSkip601 = new AtomicInteger();

    private static ClassLoader sLoader;

    private ScenePickerListHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        sLoader = lpparam.classLoader;
        HookSniper.hook(lpparam.classLoader, GROUP, CL_LIST_VM, new String[]{M_COLLECT},
                HookSniper.Shape.noArgs("List"), "[Oo0]{6,9}", AFTER_COLLECT);
        HookSniper.hook(lpparam.classLoader, GROUP, CL_TCA_FLOW, new String[]{M_RESUME},
                HookSniper.Shape.of("Object", "Object"), null, AFTER_TCA_RESUME);
        install601(lpparam.classLoader);
    }

    /**
     * 601 的选设备页没有同步返回值可改，改挂房间分组的构造。
     *
     * <p>只在「列表元素确实是 601 的 DeviceInfo」时才动手：{@code _m_j.fff} 这个名字是混淆产物，
     * 万一宿主把别的「三字段 + 列表」模型摊到了同一个短名上，宁可不动。
     */
    private static void install601(ClassLoader cl) {
        Class<?> group = HookUtil.findClassQuiet(CL_ROOM_GROUP_601, cl);
        if (group == null) {
            HookReport.skip(GROUP, CL_ROOM_GROUP_601, "601 选设备页房间分组类未找到");
            return;
        }
        try {
            XposedHelpers.findAndHookConstructor(group, String.class, String.class, List.class, boolean.class,
                    BEFORE_ROOM_GROUP_601);
            HookReport.ok(GROUP, CL_ROOM_GROUP_601, "601 选设备页房间分组补设备");
        } catch (Throwable t) {
            HookReport.fail(GROUP, CL_ROOM_GROUP_601, HookUtil.shortMsg(t));
        }
    }

    /** 601：房间分组构造前，把该房间缺的模拟设备补进它的 DeviceInfo 列表。*/
    private static final XC_MethodHook BEFORE_ROOM_GROUP_601 = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length < 4 || !(args[2] instanceof List)) return;
                List src = (List) args[2];
                Class<?> itemClass = itemClassOf(src, CL_ITEM_601);
                if (itemClass == null) return;
                if (!CL_ITEM_601.equals(itemClass.getName())) {
                    // v605：同一个房间分组类被两个页面共用 —— 新建自动化选设备页装的是
                    // DeviceInfo（_m_j.pcf），「编辑延时」页装的是 7 参的 _m_j.ocf。
                    // v605 收尾已经把 ocf 也扒清了（OooO00o=did、OooO0O0=model，与 pcf 同构），
                    // 但仍然不能补写 —— 这一页拿到分组后还会再筛一道：
                    //   ocf.OooO00o(did) → o0OOO0o(=Tplv2Provider).OooOO0.get(did)
                    //   → 查空、或列表里没有 r0g.OooOo0O=true 的项，这条就被丢掉。
                    // 而 OooOO0 全应用只有一个写入点 EntranceDisplayDataSource$updateData$1，
                    // 数据来自云端返回的 JSON（JSONObject.optString → put(did, 模板列表)）。
                    // 模拟 did 永远不在云端模板里，补进去也会被筛掉，所以补写等于白做。
                    // 这里留一条日志，真机上「有分组但没写」时能立刻分清是哪一页。
                    int s = sSkip601.incrementAndGet();
                    if (s <= 3) {
                        // 全 12 个 dex 里 new fff 只有两处：Oooo000#OooO0o0（选设备页，
                        // 元素 pcf）和 EditDurationDeviceList（编辑延时页，元素 ocf）。
                        // 所以走到这里基本就是延时页。
                        Log.d("601 房间分组元素是 " + itemClass.getSimpleName()
                                + "（编辑延时页；该页按云端模板缓存筛选，补写会被丢弃），跳过");
                    }
                    return;
                }

                ArrayList<Object> out = new ArrayList<>(src);
                int added = injectSimItems(out, itemClass);
                if (added <= 0) return;
                args[2] = out;
                int n = sCollectHits.incrementAndGet();
                if (n <= 5) {
                    Log.d("选设备名单补 " + added + " 台模拟设备（601 房间分组）");
                }
            } catch (Throwable t) {
                Log.v("601 选设备名单补写异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 1. 选设备名单：缺的模拟设备补进 DeviceInfo 列表 ---------- */

    private static final XC_MethodHook AFTER_COLLECT = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object result = param.getResult();
                if (!(result instanceof List)) return;
                List list = (List) result;
                Class<?> itemClass = itemClassOf(list, CL_ITEM);
                if (itemClass == null) return;

                ArrayList<Object> out = new ArrayList<>(list);
                int added = injectSimItems(out, itemClass);
                if (added <= 0) return;

                param.setResult(out);
                int n = sCollectHits.incrementAndGet();
                if (n <= 5) {
                    Log.d("选设备名单补 " + added + " 台模拟设备（623 返回值）");
                }
            } catch (Throwable t) {
                Log.v("选设备名单补写异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /**
     * 把启用中的模拟设备补进 {@code target}，返回补了几条。623 与 601 共用。
     *
     * <p>{@code itemClass} 是宿主的 DeviceInfo（4 个 String：did / model / name / icon）。
     * 这四个字段的语义不是猜的 —— 601 的 {@code Oooo000} 里宿主自己造同一个类的字节码是：
     * <pre>
     *   v3  = Device.did
     *   v4  = Device.model
     *   v5  = 别名(Device) 兜底 Device.name
     *   v14 = Device.getIcon()
     *   new pcf(v3, v4, v5, v14)
     * </pre>
     * 而 {@code pcf} 的构造器对第 1、2 个参数各有一条 {@code checkNotNull("did")} /
     * {@code checkNotNull("model")}，落在字段 {@code OooO00o}/{@code OooO0O0} 上。
     * 所以下面的 {@code newInstance(did, model, name, icon)} 顺序与宿主完全一致；
     * icon 允许为 null（宿主自己的 {@code getIcon()} 也可能返回 null）。
     *
     * <p>已经是模拟 did 的跳过；列表不可写（{@code Arrays.asList} 之类）时补写会抛，
     * 这里逐条 try，抛了就停，不影响宿主原本的数据。
     */
    private static int injectSimItems(List<Object> target, Class<?> itemClass) {
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null || !cfg.injectEnabled) return 0;
        List<SimDevice> sims = cfg.enabledDevices();
        if (sims.isEmpty()) return 0;

        Constructor<?> ctor = null;
        try {
            ctor = itemClass.getDeclaredConstructor(
                    String.class, String.class, String.class, String.class);
            ctor.setAccessible(true);
        } catch (Throwable t) {
            Log.v("选设备条目没有 4 参构造，跳过补写: " + HookUtil.shortMsg(t));
            return 0;
        }

        Set<String> present = new HashSet<>();
        for (Object o : target) {
            String did = readString(o, F_DID);
            if (did != null) present.add(did);
        }

        Context ctx = DeviceListHook.context();
        int added = 0;
        for (SimDevice d : sims) {
            if (d == null || d.did == null || d.did.isEmpty()) continue;
            if (present.contains(d.did)) continue;
            String model = d.model == null ? "" : d.model;
            String name = d.name == null || d.name.isEmpty() ? model : d.name;
            try {
                target.add(ctor.newInstance(d.did, model, name, iconOf(ctx, d, cfg)));
            } catch (Throwable t) {
                Log.v("补写模拟设备条目失败（列表可能不可写）: " + HookUtil.shortMsg(t));
                break;
            }
            present.add(d.did);
            added++;
        }
        return added;
    }

    /**
     * 从列表元素拿到 {@code DeviceInfo} 的真实类；空列表就按给定的混淆名兜底找。
     *
     * @param fallback 空列表时使用的类名（623 与 601 各一份）
     */
    private static Class<?> itemClassOf(List list, String fallback) {
        for (Object o : list) {
            if (o != null) return o.getClass();
        }
        return HookUtil.findClassQuiet(fallback, sLoader);
    }

    /** 设备图标地址（拿不到就给 null，行里显示默认图标）。*/
    private static String iconOf(Context ctx, SimDevice d, SimConfig cfg) {
        try {
            Object bean = DeviceBeanFactory.deviceFor(ctx, d, DeviceListHook.stamp(cfg));
            if (bean == null) return null;
            Method m = bean.getClass().getMethod("getIcon");
            Object v = m.invoke(bean);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------- 2. TCA 闸门：最终 Set 里并入模拟 did ---------- */

    private static final XC_MethodHook AFTER_TCA_RESUME = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object result = param.getResult();
                if (!(result instanceof Set)) return;
                SimConfig cfg = ConfigRepository.current();
                if (cfg == null || !cfg.injectEnabled) return;

                Set<String> out = new LinkedHashSet<>();
                for (Object o : (Set) result) {
                    if (o instanceof String) out.add((String) o);
                }
                int before = out.size();
                for (SimDevice d : cfg.enabledDevices()) {
                    if (d != null && d.did != null && !d.did.isEmpty()) out.add(d.did);
                }
                if (out.size() == before) return;
                param.setResult(out);
                int n = sTcaHits.incrementAndGet();
                if (n <= 5) {
                    Log.d("TCA 过滤放行 " + (out.size() - before) + " 个模拟 did");
                }
            } catch (Throwable t) {
                Log.v("TCA 放行异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 小工具 ---------- */

    private static String readString(Object target, String field) {
        if (target == null) return null;
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            Object v = f.get(target);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }
}