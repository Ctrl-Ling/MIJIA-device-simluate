/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 21:30:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 模拟设备的首页卡片大小三档（v632）。
 *
 * <p>大白话：真机上的卡片大小是宿主自己的状态（{@code Device.comFlag} 的第 6/11 位），
 * 而且「设为大卡片」还要过一串云端能力门。模拟设备是本地造的 did：
 * <ol>
 *   <li>{@code Device.getCardSize()} 只读 {@code comFlag}，模块从来没写过它 ——
 *       所以永远是 0（中卡片）；</li>
 *   <li>就算写成 2（大卡片），{@code CardScale$Companion.OooO00o(Integer, Device, Z)}
 *       里 Max 分支还要过 {@code isTinyMaxScaleAvailable}：黑名单、车机、按 did 取
 *       {@code SpecDevice}、再拿 model + spec + pid 查云端大卡机型配置 —— 假 did 拿不到，
 *       直接退回中卡片；</li>
 *   <li>长按菜单点「設為大卡片」最终调 {@code CardScaleApi} 往
 *       {@code /v2/home/card_scale_set} 发请求，云端不认识假 did，返回的 fail_list
 *       里带着它，宿主的成功分支（改 comFlag）根本不会跑。</li>
 * </ol>
 *
 * <p>所以这一版把三件事都接管，档位本身存进模块配置的 {@link SimDevice#cardSize}：
 * <ul>
 *   <li>{@code Device.getCardSize()} → 直接回模块记住的档位；</li>
 *   <li>{@code CardScale$Companion.OooO00o} → 模拟设备按记忆档位直接给出
 *       Min / Middle / Max(false)，绕开云端大卡配置门（这就是「大卡片」能出来的关键）；</li>
 *   <li>{@code CardScaleApi} 的 set 入口 → 拦下假 did 的写：落模块配置 + 顺手把
 *       这条 Device 的 comFlag 位改好，然后跳过网络（云端必然失败）。全部是假 did 时
 *       直接按成功返回，混了真设备就只处理假的那几台，剩下的交回原逻辑。</li>
 * </ul>
 *
 * <p>档位语义与宿主一致：0 = 中（默认）、1 = 小、2 = 大（对应 comFlag bit11 / 无 / bit6）。
 */
public final class CardSizeHook {

    private static final String GROUP = "card-size";

    private static final String CL_DEVICE = "com.xiaomi.smarthome.device.Device";
    private static final String M_GET_CARD_SIZE = "getCardSize";

    private static final String CL_SCALE_COMPANION = "com.xiaomi.smarthome.newui.v10.CardScale$Companion";
    private static final String M_RESOLVE = "OooO00o";
    private static final String CL_SCALE_MIN = "com.xiaomi.smarthome.newui.v10.CardScale$Min";
    private static final String CL_SCALE_MIDDLE = "com.xiaomi.smarthome.newui.v10.CardScale$Middle";
    private static final String CL_SCALE_MAX = "com.xiaomi.smarthome.newui.v10.CardScale$Max";

    /**
     * 写入口。601 与 623 的形状不一样，而且方法名每版都在换，所以统一按形状扫：
     * <pre>
     * 601: OooO00o(Home, List&lt;String&gt;, int, Continuation) : Object   ← 协程版
     * 623: OooOOo(Home, int, List&lt;String&gt;, List&lt;Device&gt;, params) : Unit
     *      OooOOO0(Home, int, List&lt;String&gt;, params) : Unit
     * </pre>
     * 参数里的 int 就是目标档位（0/1/2），List&lt;String&gt; 是 did 列表。
     */
    private static final String CL_CARD_SCALE_API = "com.xiaomi.smarthome.support.CardScaleApi";

    /**
     * 首页网格真正吃的是 UIModel 里那份 {@code CardScale}（字段 {@code scale}），
     * 由 {@code NormalRoomRepository.getMemoryLatest} 建模型时算好塞进去。
     * 前两处 hook 只保证「算」的时候给对值；这里再在模型构造完兜一次，
     * 不依赖宿主从哪条路算出 CardScale（v634）。
     */
    private static final String CL_UI_DEVICE_MODEL = "com.xiaomi.smarthome.newui.v10.UIModel$DeviceModel";

    /** comFlag 里的两个档位位：bit6 = 大卡片，bit11 = 小卡片（601 字节码实测）。*/
    private static final int FLAG_MAX = 1 << 6;
    private static final int FLAG_MIN = 1 << 11;

    private static volatile Object sMin;
    private static volatile Object sMiddle;
    private static volatile Class<?> sMaxClass;
    private static volatile Object sUnit;
    /** 安装时拿到的宿主 ClassLoader：CardScale / Unit 这些类只在米家的 dex 里。*/
    private static volatile ClassLoader sHost;

    private CardSizeHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;
        sHost = cl;

        int getter = HookSniper.hook(cl, GROUP, CL_DEVICE,
                new String[]{M_GET_CARD_SIZE}, HookSniper.Shape.of("int"), GET_CARD_SIZE);

        // 名字+形状先试；换了名就按「(Integer, Device, Z) → CardScale」的纯形状兜底
        int resolve = HookSniper.hookOptional(cl, GROUP, CL_SCALE_COMPANION,
                new String[]{M_RESOLVE},
                HookSniper.Shape.of("CardScale", "Integer", "Device", "boolean"), RESOLVE);
        if (resolve == 0) {
            resolve = HookSniper.hookOptional(cl, GROUP, CL_SCALE_COMPANION, new String[0],
                    HookSniper.Shape.of("CardScale", "Integer", "Device", "boolean"),
                    "[oO0]{6,9}", RESOLVE);
        }

        int write = 0;
        // 601：协程版（Home, List<did>, int, Continuation）
        write += HookSniper.hookOptional(cl, GROUP, CL_CARD_SCALE_API, new String[0],
                HookSniper.Shape.of("Object", "Home", "List", "int", "Continuation"),
                "[oO0]{4,9}", WRITE);
        // 623：两参版 / 带 Device 列表的版本（Home, int, List<did>, [List<Device>], params）
        write += HookSniper.hookOptional(cl, GROUP, CL_CARD_SCALE_API, new String[0],
                HookSniper.Shape.of("Unit", "Home", "int", "List", null),
                "[oO0]{4,9}", WRITE);
        int writeFull = HookSniper.hookOptional(cl, GROUP, CL_CARD_SCALE_API, new String[0],
                HookSniper.Shape.of("Unit", "Home", "int", "List", "List", null),
                "[oO0]{4,9}", WRITE);

        // UIModel$DeviceModel(MainPageDeviceModel, List, CardScale, boolean[, int, r54])
        int model = HookSniper.hookOptional(cl, GROUP, CL_UI_DEVICE_MODEL, new String[]{"<init>"},
                HookSniper.Shape.of("void", "MainPageDeviceModel", "List", "CardScale", "boolean"),
                null, MODEL);
        model += HookSniper.hookOptional(cl, GROUP, CL_UI_DEVICE_MODEL, new String[]{"<init>"},
                HookSniper.Shape.of("void", "MainPageDeviceModel", "List", "CardScale", "boolean", "int", null),
                null, MODEL);

        if (getter > 0 || resolve > 0 || write > 0 || model > 0) {
            HookReport.ok(GROUP, "install",
                    "卡片大小已接管（模拟 + 真实）：读档位=" + getter + " 解析=" + resolve
                            + " 写入口=" + (write + writeFull) + " 首页模型=" + model
                            + "（大/中/小三档，真机跟随米家的写入自动同步）");
        } else {
            HookReport.skip(GROUP, "install", "这一版没找到卡片大小的读写挂点，档位只能在模块里改");
        }
    }

    /* ---------- 读档位 ---------- */

    private static final XC_MethodHook GET_CARD_SIZE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                String did = (String) HookUtil.readFieldQuiet(param.thisObject, "did");
                int size = cardSizeOverride(did);
                if (Consts.isSimulatedDid(did)) {
                    // v679：模拟设备的档位只听模块的。以前这里是「米家表过态就跟随」，
                    // 而模块自己的写钩子会把档位写进米家那条 Device 的 comFlag ——
                    // 于是模块里改回中/小之后，comFlag 里还留着「大」，米家永远「有话说」，
                    // 模块设置就彻底失效（还被 adoptHostSize 反向覆盖）。假 did 的云端本来
                    // 也不认，宿主那份表态没有权威性。
                    if (size == NO_OVERRIDE) return;
                    param.setResult(size);
                    return;
                }
                // 真实设备：米家已经表态（comFlag 带大/小卡位）时以它为真，并同步进本地档位
                int host = hostVerdict(param.thisObject);
                if (host != NO_OVERRIDE) {
                    adoptHostSize(did, host);
                    return;
                }
                if (size == NO_OVERRIDE) return;
                param.setResult(size);
            } catch (Throwable t) {
                Log.v("读卡片大小异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 解析成 CardScale ---------- */

    private static final XC_MethodHook RESOLVE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length < 2) return;
                Object dev = param.args[1];
                if (dev == null) return;
                String did = (String) HookUtil.readFieldQuiet(dev, "did");
                int size = cardSizeOverride(did);
                if (Consts.isSimulatedDid(did)) {
                    // v679：同上 —— 模拟设备按模块档位直接给 CardScale，不等米家表态
                    if (size == NO_OVERRIDE) return;
                    Object mine = scaleFor(size);
                    if (mine != null) param.setResult(mine);
                    return;
                }
                // 真实设备：米家表过态就以 comFlag 为准（顺手同步本地档位），这里不抢
                int host = hostVerdict(dev);
                if (host != NO_OVERRIDE) {
                    adoptHostSize(did, host);
                    return;
                }
                if (size == NO_OVERRIDE) return;
                Object scale = scaleFor(size);
                if (scale != null) param.setResult(scale);
            } catch (Throwable t) {
                Log.v("解析卡片大小异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 拦截宿主的写 ---------- */

    private static final XC_MethodHook WRITE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null) return;
                int size = -1;
                List<String> dids = new ArrayList<>();
                List<Object> devices = new ArrayList<>();
                for (Object a : param.args) {
                    if (a instanceof Integer && size < 0) {
                        int v = (Integer) a;
                        if (v >= 0 && v <= 2) size = v;
                    } else if (a instanceof List) {
                        for (Object e : (List<?>) a) {
                            if (e instanceof String) dids.add((String) e);
                            else if (e != null && !dids.isEmpty()) devices.add(e);
                        }
                    }
                }
                if (size < 0) return;

                SimConfig cfg = ConfigRepository.current();
                if (cfg == null) return;

                // List<Device> 那份先按对象记住 comFlag，省一次按 did 查设备
                for (Object dev : devices) {
                    String did = (String) HookUtil.readFieldQuiet(dev, "did");
                    SimDevice sim = cfg.findByDid(did);
                    if (sim == null) {
                        if (isRealDid(did)) cfg.putRealCardSize(did, size);
                        continue;
                    }
                    sim.cardSize = size;
                    applyComFlag(dev, size);
                    if (!dids.contains(did)) dids.add(did);
                }

                boolean changed = false;
                int simCount = 0;
                for (String did : dids) {
                    SimDevice sim = cfg.findByDid(did);
                    if (sim == null) {
                        // v663：米家在改真实设备的档位 —— 立刻把同一个值同步进 realCardSizes，
                        // 这样界面读到的就是米家刚设的那个（不回退、不打架）
                        if (isRealDid(did) && cfg.realCardSize(did) != size) {
                            cfg.putRealCardSize(did, size);
                            changed = true;
                        }
                        continue;
                    }
                    simCount++;
                    if (sim.cardSize != size) {
                        sim.cardSize = size;
                        changed = true;
                    }
                }
                if (changed) {
                    boolean ok = ConfigRepository.save(ConfigRepository.context(), cfg);
                    Log.d("卡片大小写入配置 did=" + dids + " size=" + size + " 落库=" + ok);
                }
                if (simCount == 0) return;
                // 全是假 did：云端这一趟注定失败，直接按成功返回，别让菜单弹「设置失败」
                if (simCount == dids.size()) {
                    Object unit = unitOrNull();
                    if (unit != null) param.setResult(unit);
                }
            } catch (Throwable t) {
                Log.e("拦截卡片大小写入异常", t);
            }
        }
    };

    /* ---------- 兜住首页模型里的 CardScale ---------- */

    private static final XC_MethodHook MODEL = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length < 3) return;
                Object data = param.args[0];
                if (data == null) return;
                String did = (String) HookUtil.readFieldQuiet(data, "did");
                int size = cardSizeOverride(did);
                if (size == NO_OVERRIDE) return;
                Object scale = scaleFor(size);
                if (scale == null) return;
                Object model = param.thisObject;
                if (model == null) return;
                Field f = HookUtil.findField(model.getClass(), "scale");
                if (f == null) return;
                f.setAccessible(true);
                f.set(model, scale);
            } catch (Throwable t) {
                Log.v("兜首页卡片模型异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 工具 ---------- */

    /**
     * 档位的统一口径：模拟设备读 {@link SimDevice#cardSize}，真实设备读
     * {@code realCardSizes}（缺键 = 跟随米家）。
     *
     * <p>v661 曾把真实设备整条让路，理由是模块存的档位会把米家的长按「設為大/小/中卡片」
     * 盖掉。v663 改回「两边都能设」，但加了双向同步来消除冲突：
     * <ul>
     *   <li>米家写档位时 {@link #WRITE} 把同一个值落进 {@code realCardSizes}；</li>
     *   <li>读档位时若 {@code Device.comFlag} 上的档位位与本地存的不一致（米家换了写法、
     *       或者这次写没被钩到），以 comFlag 为准并回写本地 —— 见 {@link #adoptHostSize}。</li>
     * </ul>
     * 所以「米家改了，模块跟着变」，而模块自己设的档位在米家没表态时照样生效。
     */
    private static int cardSizeOverride(Object didObj) {
        String did = didObj instanceof String ? (String) didObj : null;
        if (did == null || did.isEmpty()) return NO_OVERRIDE;
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null) return NO_OVERRIDE;
        SimDevice sim = cfg.findByDid(did);
        if (sim != null) return sim.cardSize;
        int real = cfg.realCardSize(did);
        return real < 0 ? NO_OVERRIDE : real;
    }

    /** 这条 did 是真实设备（配置里没有对应的模拟设备记录）。*/
    private static boolean isRealDid(String did) {
        if (did == null || did.isEmpty()) return false;
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null) return false;
        return cfg.findByDid(did) == null;
    }

    /**
     * v663：米家已经把档位写进 {@code Device.comFlag} 时，把本地存的值对齐过去。
     *
     * <p>这就是用户要的「米家改完，模块自动同步」：不靠 WRITE 钩子一定命中，读取路径
     * 每次看到 comFlag 与本地不一致就纠一次。写库只在真变了的时候做，且不阻塞读。
     */
    private static void adoptHostSize(String did, int host) {
        if (!isRealDid(did)) return;
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null) return;
        if (cfg.realCardSize(did) == host) return;
        cfg.putRealCardSize(did, host);
        Log.d("卡片大小跟随米家 did=" + did + " → " + host);
        final SimConfig snapshot = cfg;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Context ctx = ConfigRepository.context();
                    if (ctx != null) ConfigRepository.save(ctx, snapshot);
                } catch (Throwable t) {
                    Log.v("同步米家档位落库失败: " + HookUtil.shortMsg(t));
                }
            }
        }, "card-size-sync").start();
    }

    /**
     * v661：米家自己的动作优先。
     *
     * <p>宿主把档位写进 {@code Device.comFlag}（bit6 = 大、bit11 = 小，两位都清 = 中）。
     * 只要这两个位里有任何一位被置起来，就说明宿主对这台设备<b>已经有明确意见</b>
     * （米家长按设过大/小卡片），这时不再用模块存的档位，直接把读值交还宿主。
     * 模拟设备的云端写必然失败、comFlag 不会被米家置位，所以它们的接管不受影响。
     *
     * @return 2 = 大、1 = 小、{@link #NO_OVERRIDE} = 宿主没表态（默认中卡片）
     */
    private static int hostVerdict(Object device) {
        try {
            Object raw = HookUtil.readFieldQuiet(device, "comFlag");
            int flag = raw instanceof Integer ? (Integer) raw : 0;
            if ((flag & FLAG_MAX) != 0) return 2;
            if ((flag & FLAG_MIN) != 0) return 1;
        } catch (Throwable ignored) {
        }
        return NO_OVERRIDE;
    }

    /** 「没有本地档位」的哨兵：0 是合法档位（中卡片），不能拿它当空值。*/
    private static final int NO_OVERRIDE = Integer.MIN_VALUE;

    private static SimDevice simOf(Object didObj) {
        String did = didObj instanceof String ? (String) didObj : null;
        if (!Consts.isSimulatedDid(did)) return null;
        SimConfig cfg = ConfigRepository.current();
        return cfg == null ? null : cfg.findByDid(did);
    }

    /** 档位 → CardScale 实例；大卡片直接 new Max(false)，不查云端配置。*/
    private static Object scaleFor(int size) {
        try {
            ClassLoader host = sHost;
            if (host == null) return null;
            if (size == 1) {
                Object v = sMin;
                if (v == null) {
                    v = XposedHelpers.getStaticObjectField(XposedHelpers.findClass(CL_SCALE_MIN, host), "INSTANCE");
                    sMin = v;
                }
                return v;
            }
            if (size == 2) {
                Class<?> maxCls = sMaxClass;
                if (maxCls == null) {
                    maxCls = XposedHelpers.findClass(CL_SCALE_MAX, host);
                    sMaxClass = maxCls;
                }
                return XposedHelpers.newInstance(maxCls, Boolean.FALSE);
            }
            Object v = sMiddle;
            if (v == null) {
                v = XposedHelpers.getStaticObjectField(XposedHelpers.findClass(CL_SCALE_MIDDLE, host), "INSTANCE");
                sMiddle = v;
            }
            return v;
        } catch (Throwable t) {
            Log.v("构造 CardScale 失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** kotlin.Unit 的唯一实例；模块自己不依赖 kotlin，只能从宿主 ClassLoader 反射拿。*/
    private static Object unitOrNull() {
        try {
            Object v = sUnit;
            if (v == null) {
                ClassLoader host = sHost;
                if (host == null) return null;
                Class<?> unit = XposedHelpers.findClass("kotlin.Unit", host);
                v = unit.getField("INSTANCE").get(null);
                sUnit = v;
            }
            return v;
        } catch (Throwable t) {
            Log.v("取 kotlin.Unit 失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** 把宿主这条 Device 的 comFlag 位改成对应档位（保持其它位不动）。*/
    private static void applyComFlag(Object device, int size) {
        try {
            Field f = HookUtil.findField(device.getClass(), "comFlag");
            if (f == null) return;
            f.setAccessible(true);
            int cur = f.getInt(device);
            int next = cur & ~(FLAG_MAX | FLAG_MIN);
            if (size == 1) next |= FLAG_MIN;
            if (size == 2) next |= FLAG_MAX;
            if (next != cur) f.setInt(device, next);
        } catch (Throwable t) {
            Log.v("写 comFlag 失败: " + HookUtil.shortMsg(t));
        }
    }
}
