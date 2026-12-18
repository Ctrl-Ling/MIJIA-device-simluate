/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 12:12:31 +08:00
 */
package com.mijia.devicesim.hook;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HomeScope;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 「全屋」首页（{@code CommonRoomFragment}）设备卡片的注入点。
 *
 * <p>11.10.623 的默认首页是「全屋」tab：{@code CommonRoomViewModel} → {@code CommonRoomRepository}
 * → {@code getMemoryLatest(Home)}。它的设备列表<b>不</b>经过
 * {@code NormalRoomRepository} 那条 {@code _m_j.ixn}（那条只服务房间 tab 和排序/角标），
 * 而是：
 * <pre>
 * CommonRoomRepository.OooO0oO   ← 频次设备仓库（com.xiaomi.smarthome.homeroom.OooO0o）
 *   .Oooo00o(homeId)            ← getFreqDevice：LiveData 频次表里的 did → getDeviceByDid 逐台解析
 *     → ArrayList 副本（解析不到就丢，假 did 永远不会出现在这里）
 * → 调用方再过滤 did 不在 long-offline 集合且 isOnline 的设备
 * → 打包成 $filterDevices 扔进 getMemoryLatest$4 协程
 * </pre>
 *
 * <p>所以这里挂在频次仓库的出口 {@code Oooo00o(String)->List} 上：after 里追加启用中的
 * 模拟设备（{@link DeviceBeanFactory} 造的 Device bean，在线、可见），按 did 去重后
 * 复制列表再返回，不动米家自己那份活数据。后续协程里的卡片过滤（spec 查表、
 * {@code aag.OooO0o} 造卡片模型）对真型号的假设备是通的；万一某版把它们丢掉，
 * {@link #installCardProbe(ClassLoader)} 会针对假 did 打一行「卡片模型为空」的日志。
 *
 * <p>11.10.703 变更：{@code CommonRoomRepository} 整个类没了，频次出口搬到
 * {@code _m_j.tv6#OooO00o(String)->ArrayList}（源码里打的就是 “getFreqDevice devices null”），
 * 它从静态 LiveData 的 homeId→List 频次表里按 did 逐台 {@code getDeviceByDid} 解析，
 * 解析不到的照旧丢弃 —— 所以注入仍然必须放在这个出口的 after 里。
 *
 * <p>类名/方法名都是混淆名：优先从 {@code CommonRoomRepository} 的字段类型发现仓库类
 * （字段名 {@code OooO0oO}），字段改名时退回按类名加载。方法只认 {@code Oooo00o}
 * —— 同类里另外几个 {@code (String)->List} 是别的列表来源，挂错会串数据。
 */
public final class FreqDeviceHook {

    private static final String GROUP = "home-freq-list";
    private static final String CL_REPO = "com.xiaomi.smarthome.feature.vm.repository.CommonRoomRepository";
    /** CommonRoomRepository 里持有频次设备仓库的字段（旧版 11.10.623）。*/
    private static final String F_STORE = "OooO0oO";
    /** 旧版（11.10.623）：频次设备仓库 + 出口 {@code (String homeId) -> List}。*/
    private static final String CL_FREQ = "com.xiaomi.smarthome.homeroom.OooO0o";
    private static final String M_FREQ = "Oooo00o";
    /**
     * 11.10.703：全屋频次出口搬到了这里。
     * <p>{@code _m_j.tv6#OooO00o(String)->ArrayList} 就是 {@code getFreqDevice}：
     * 先读静态 LiveData（homeId → List<Device> 频次表），再逐台 {@code getDeviceByDid} 解析，
     * 解析不到的直接丢弃 —— 假 did 只有在出口 after 里追加才进得来。
     */
    private static final String CL_FREQ_703 = "_m_j.tv6";
    private static final String M_FREQ_703 = "OooO00o";
    /** 兜底候选：11.10.703 的每家庭设备表 {@code o00Ooo#OooO0Oo(String)->List}。*/
    private static final String CL_FREQ_703B = "com.xiaomi.smarthome.homeroom.o00Ooo";
    private static final String M_FREQ_703B = "OooO0Oo";
    /**
     * 11.11.601 现状（实测反编译，别再凭类名猜）：
     * <ul>
     *   <li>{@code CommonRoomRepository} 主类被合并成 {@code feature.vm.repository.OooO0o}，
     *       但那个类整身都是 suspend 方法，已经没有 {@code (String)->List} 的同步出口；</li>
     *   <li>{@code _m_j.tv6} 还在，但变成了一个 lambda（只有 {@code invoke()}），不是仓库；</li>
     *   <li>{@code homeroom.o00Ooo} 还在，{@code OooO0Oo(String):List} 是它内部
     *       {@code HashMap<String,List>} 按 homeId 取「家庭设备表」的缓存读，被分享页 /
     *       消息中心等处调用 —— 不是原频次表，但仍是本模块唯一还能拿到的
     *       「一整个家庭的设备列表」出口，注入进去至少让这些页面看得到模拟设备。</li>
     * </ul>
     * 注意这个类的 {@code OooO00o(o00Ooo)V} 是名字相同、形状不同的静态方法：
     * 601 上若只按名字选出口会误挂到它身上，所以 {@link #hookStore} 现在做
     * 「名字 + 形状」双重校验。
     */

    /** 卡片模型工厂（混淆名），只用来做诊断，挂不上不影响注入。*/
    private static final String CL_CARD_FACTORY = "_m_j.aag";
    private static final String GROUP_CARD = "home-card-probe";

    private FreqDeviceHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader loader = lpparam.classLoader;
        Class<?> store = resolveStore(loader);
        if (store == null) {
            // 仓库实现类晚加载：侦察兵盯住候选类，类到了重新解析再挂
            HookScout.await(CL_FREQ_703, FreqDeviceHook::hookStore);
            HookScout.await(CL_FREQ_703B, FreqDeviceHook::hookStore);
            HookScout.await(CL_FREQ, FreqDeviceHook::hookStore);
            HookReport.skip(GROUP, CL_FREQ_703, "频次设备仓库尚未加载，已交侦察兵");
            return;
        }
        hookStore(store);
        installCardProbe(loader);
    }

    /** 优先认 11.10.703 的出口，旧版本的仓库类保留兜底。*/
    private static Class<?> resolveStore(ClassLoader loader) {
        Class<?> repo = HookUtil.findClassQuiet(CL_REPO, loader);
        if (repo != null) {
            Field f = HookUtil.findField(repo, F_STORE);
            if (f != null && f.getType() != null && hasExport(f.getType(), M_FREQ)) {
                return f.getType();
            }
        }
        Class<?> c = HookUtil.findClassQuiet(CL_FREQ_703, loader);
        if (c != null && hasExport(c, M_FREQ_703)) return c;
        c = HookUtil.findClassQuiet(CL_FREQ_703B, loader);
        if (c != null && hasExport(c, M_FREQ_703B)) return c;
        c = HookUtil.findClassQuiet(CL_FREQ, loader);
        if (c != null && hasExport(c, M_FREQ)) return c;
        return null;
    }

    private static void hookStore(Class<?> store) {
        if (store == null) return;
        // 出口名按版本/交付来源选；正则锁死同名，避免形状兜底误挂同类的另一个 (String)->ArrayList。
        // 601 的 homeroom.o00Ooo 上有一个同名但形状不同的静态方法 OooO00o(o00Ooo)V，
        // 只按名字选会选中它 —— 所以每个候选名都要求「类里真有 (String)->List」才认。
        String method = null;
        for (String m : new String[]{M_FREQ_703, M_FREQ_703B, M_FREQ}) {
            if (hasExport(store, m)) {
                method = m;
                break;
            }
        }
        if (method == null) {
            HookReport.skip(GROUP, "hookStore", store.getSimpleName()
                    + " 上没有 (String)->List 形状的出口");
            return;
        }
        HookSniper.hookOnClass(store, GROUP, new String[]{method},
                HookSniper.Shape.of(null, "String"), "^" + method + "$", APPEND_FREQ);
    }

    /** 类里（含继承链）有没有 {@code name(String) -> List/ArrayList} 这个出口。*/
    private static boolean hasExport(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                for (Method m : k.getDeclaredMethods()) {
                    if (!m.getName().equals(name)) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length != 1 || pts[0] != String.class) continue;
                    if (List.class.isAssignableFrom(m.getReturnType())) return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }


    /**
     * 诊断探针：首页协程给每台设备造 MainPageDeviceModel 时（{@code aag.OooO0o}），
     * 如果假 did 得到 null，说明卡片层把它丢了 —— 只打日志，不改结果。
     */
    private static void installCardProbe(ClassLoader loader) {
        // 诊断探针：类/方法改名时按 (Device,boolean,int,Object) 形状兜底。
        // 11.10.703 里 aag 只剩空壳，真正造卡的点换了地方 —— 探针挂不上只记 SKIP，不影响注入。
        HookSniper.hookOptional(loader, GROUP_CARD, CL_CARD_FACTORY, new String[]{"OooO0o"},
                HookSniper.Shape.of(null, "Device", "boolean", "int", "Object"),
                "[oO0]{6,9}", CARD_PROBE);
    }

    private static final XC_MethodHook CARD_PROBE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length == 0) return;
                Object device = param.args[0];
                String did = DeviceListHook.didOfBean(device);
                if (!Consts.isSimulatedDid(did)) return;
                Object model = param.getResult();
                // v579：造卡是首页渲染热路径（每台每帧一次），探针默认不出日志，免得刷 Xposed 日志文件
                if (Log.verboseEnabled()) {
                    Log.v("全屋卡片模型: did=" + did + (model == null ? " 造卡失败(null，卡片会被丢)" : " 正常"));
                }
            } catch (Throwable t) {
                Log.v("全屋卡片探针跳过: " + HookUtil.shortMsg(t));
            }
        }
    };

    private static final XC_MethodHook APPEND_FREQ = new XC_MethodHook() {
        @Override
        @SuppressWarnings("unchecked")
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object homeObj = param.args == null || param.args.length == 0 ? null : param.args[0];
                String homeId = homeObj == null ? "" : String.valueOf(homeObj);
                if (homeId.isEmpty()) return;

                Object result = param.getResult();
                if (result != null && !(result instanceof List)) return;

                // v349：这条「全屋 tab」频次出口是很多真设备（射频控制器 / 晾衣架 /
                // 门锁 / 中央空调等）唯一会出现的地方，设备管理器集合里读不到它们。
                // 只读旁路、不依赖注入开关：先把这批真设备采进 realdevs.json，
                // 否则绑定转发时选不到。放在 injectEnabled 判断之前。
                if (result instanceof Collection) {
                    DeviceListHook.captureRealDevices((Collection<?>) result);
                }

                SimConfig cfg = ConfigRepository.current();
                if (!cfg.injectEnabled) return;

                List<Object> list = result == null ? new ArrayList<>() : (List<Object>) result;
                Set<String> present = new HashSet<>();
                for (Object o : list) {
                    String did = DeviceListHook.didOfBean(o);
                    if (did != null) present.add(did);
                }

                // v500：先判后造。米家自己有频次缓存时，列表里可能已经带着上一轮注入的假设备，
                // 这时连工厂都不必进（工厂命中缓存也要加锁 + 两次 map 查 + 图标补检查）。
                // did 直接用配置里的值，不再为取 did 反射一遍刚造好的 bean（每台省一次反射）。
                final android.content.Context ctx = DeviceListHook.context();
                final int stamp = DeviceListHook.stamp(cfg);
                List<Object> extra = new ArrayList<>();
                for (SimDevice d : cfg.enabledDevices()) {
                    if (!HomeScope.deviceMatchesHome(d, homeId)) continue;
                    if (present.contains(d.did)) continue;
                    Object bean = DeviceBeanFactory.deviceFor(ctx, d, stamp);
                    if (bean == null) continue;
                    present.add(d.did);
                    extra.add(bean);
                }
                if (extra.isEmpty()) return;

                int before = list.size();
                // 复制返回：米家自己那份频次列表可能被 LiveData 缓存/复用，不往里塞假对象
                ArrayList<Object> merged = new ArrayList<>(list);
                merged.addAll(extra);
                param.setResult(merged);
                Log.d("全屋频次设备注入: home=" + homeId + " 列表 " + before + "→" + merged.size());
                try {
                    CallLog.record(DeviceListHook.context(), CallLog.OP_INJECT, "freq", homeId,
                            "home-freq-list", before, merged.size(), 0, DeviceListHook.methodName(param));
                } catch (Throwable ignored) {
                }
            } catch (Throwable t) {
                Log.v("全屋频次设备注入跳过: " + HookUtil.shortMsg(t));
            }
        }
    };
}