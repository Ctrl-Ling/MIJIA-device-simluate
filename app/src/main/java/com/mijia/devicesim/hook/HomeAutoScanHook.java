/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-03 08:40:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 自动抓取「账号里所有家庭」的 did 归属（v349）。
 *
 * <p>问题：真设备的 homeId 归属来自 {@code Home#getAllDids()/getDids()} 的 did 名单，
 * 而米家只会对「当前打开的那个家庭」调用这些方法。所以过去每次模块更新/重启后，
 * did→家庭 的映射表是空的，必须手动把每个家庭切一遍才能把归属采回来。
 *
 * <p>解法：米家启动加载家庭数据时，一定会把账号里每个家庭都经过
 * {@code Home.parse(JSONObject)->Home} 解析，并在 did 就绪后调用
 * {@code Home.mergeDids/mergeDefaultDids/mergeRoomDids(Home)}。这里把经过这两个入口的
 * Home 对象全部缓存下来，然后延迟（等 dids merge 完成）逐个反射调用它的
 * {@code getAllDids()}/{@code getId()}/{@code getRoomList()} —— 这几个方法早已被
 * {@link DeviceListHook} 的 CAPTURE_HOME 挂住，于是每个家庭的 did 名单和房间会被
 * 自动登记进 {@code HomeScope}，真设备清单的归属随之补全。
 *
 * <p>全程只读：不改米家任何对象，反射失败逐台跳过；缓存用 IdentityHashMap 去重，
 * 家庭数量有限，不会随时间增长。两次调度（快扫 1.2s + 兜底 15s）覆盖 DID 从
 * 网络/本地异步 merge 完成的时序差。
 */
public final class HomeAutoScanHook {

    private static final String GROUP = "home-autoscan";
    private static final String CL_HOME = "com.xiaomi.smarthome.homeroom.model.Home";

    private static final Object LOCK = new Object();
    /** 所有见过的 Home 对象（按引用去重，家庭对象常驻内存，引用一次即可）。*/
    private static final Set<Object> sHomeObjects =
            Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    private static volatile Handler sMain;
    private static volatile boolean sInstalled;
    /** v352：install 之前就有重采请求（DeviceListHook.install 早于本类），先记下，install 后补发。*/
    private static volatile boolean sRescanPending;
    /** v352：正在自动扫描——CAPTURE_HOME 据此不覆盖 lastHomeId（那是「用户所在家庭」）。*/
    static volatile boolean sScanning;

    public static boolean isScanning() {
        return sScanning;
    }

    private HomeAutoScanHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;
        try {
            sMain = new Handler(Looper.getMainLooper());
        } catch (Throwable t) {
            sMain = null;
        }
        // v352：补发 install 之前到达的重采请求（DeviceListHook 的重启标记早于本类挂载）。
        if (sRescanPending) {
            sRescanPending = false;
            postFast();
        }
        // 入口①：每个家庭被解析成 Home 对象时
        int parsed = HookSniper.hook(lpparam.classLoader, GROUP, CL_HOME,
                new String[]{"parse"}, HookSniper.Shape.of("Home", "JSONObject"), ON_HOME);
        // 入口②：did/房间名单 merge 进 Home 之后（此时 getAllDids 才有数据）
        int merged = HookSniper.hook(lpparam.classLoader, GROUP, CL_HOME,
                new String[]{"mergeDids", "mergeDefaultDids", "mergeRoomDids"},
                HookSniper.Shape.of(null, "Home"), ON_MERGE);
        HookReport.ok(GROUP, CL_HOME,
                "自动家庭扫描已挂：parse=" + parsed + " merge=" + merged);
        // 兜底：即便 parse/merge 都没触发（版本差异），15s 后再扫一次已缓存的对象
        postLate();
    }

    /**
     * v351：外部（DeviceListHook 的重启重采标记）主动请求一次全家庭扫描。
     *
     * <p>重启后 HomeScope 的 did→家庭映射刚从磁盘恢复，这里再触发一遍米家每个
     * Home 对象的 getAllDids/getRoomList，把在线的最新归属补进来；同时让
     * publishRealDevs 借新映射纠正清单里的归属。延迟 1.2s 等米家家庭数据加载完。
     */
    public static void requestRescan() {
        // v352：Handler 还没建好就先挂起请求，install 里补发，不再静默丢失。
        if (sMain == null) {
            sRescanPending = true;
            return;
        }
        postFast();
    }

    private static void postFast() {
        Handler h = sMain;
        if (h == null) {
            sRescanPending = true;
            return;
        }
        h.removeCallbacks(FAST);
        h.postDelayed(FAST, 1200);
    }

    private static void postLate() {
        Handler h = sMain;
        if (h == null) return;
        h.postDelayed(LATE, 15000);
    }

    private static void remember(Object home) {
        if (home == null) return;
        boolean added;
        synchronized (LOCK) {
            added = sHomeObjects.add(home);
        }
        // v404：新家庭一出现就调度一次扫描，把它的 id/名字/房间补进 homes.json。
        // 家庭名单采集是「设备选择位置」的基础数据，与「转发真设备」开关无关——过去
        // 受 bindingEnabled 限制，开关默认关闭时只有米家当前打开的那个家庭被登记，
        // 其余家庭（尤其共享家庭）永远进不了选择列表。扫描本身是一次性、家庭数量级的
        // 轻量反射，不是米家首页每帧的高频链，不会造成卡顿（卡顿源是那条高频链，已由
        // CAPTURE_HOME 的 sHomeBrief 短路解决）。
        if (added) postFast();
    }

    /** 遍历所有缓存的 Home，触发已挂好的 CAPTURE_HOME 采集链。*/
    private static void rescanNow() {
        // v404：即使「转发真设备」开关关闭，也必须扫一遍家庭名单——编辑页「所属家庭/
        // 所属房间」选择器读的就是 homes.json。只把 did 归属映射和真设备清单重采留给
        // 开关控制（那才是高频重采链的开销来源）。
        boolean binding = DeviceListHook.bindingEnabled();
        try {
            int count;
            synchronized (LOCK) {
                count = sHomeObjects.size();
            }
            if (count == 0) return;
            int touched = 0;
            sScanning = true;
            try {
                synchronized (LOCK) {
                    for (Object home : sHomeObjects) {
                        try {
                            Class<?> c = home.getClass();
                            // 无条件触发：登记家庭 id/名字 + 房间清单（homes.json 的数据源）。
                            // getId/getRoomList 在 CAPTURE_HOME 里走 captureHome()，不受 binding 限制。
                            HookUtil.invokeQuiet(home, c, "getId", new Class<?>[0]);
                            HookUtil.invokeQuiet(home, c, "getRoomList", new Class<?>[0]);
                            // did 名单 → homeId 归属映射只在转发开关打开时才需要（真设备清单用）。
                            // 这两条会触发 rememberDeviceHomes + refreshRealDevsFamily，是重采链开销。
                            if (binding) {
                                HookUtil.invokeQuiet(home, c, "getAllDids", new Class<?>[0]);
                                HookUtil.invokeQuiet(home, c, "getDids", new Class<?>[0]);
                            }
                            touched++;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } finally {
                sScanning = false;
            }
            // v352：扫描走完就标记「全家庭名单已采全」，打开共享判定闸门。
            // 之前缺这道闸：重启瞬间映射为空，captureRealDevices 把查不到归属的设备
            // 全标成 shared，用户要手动点一遍家庭才恢复。
            com.mijia.devicesim.core.HomeScope.setAllHomesScanned(true);
            // v404：真设备清单的归属纠正只在转发开关打开时做（那是高频链）。
            // 家庭名单（homes.json）已在上面无条件刷新，不依赖这条。
            if (binding) DeviceListHook.reseedAndRefresh();
            Log.d("自动家庭扫描: 缓存 " + count + " 个家庭，触发 " + touched + " 次（家庭名单无条件登记，绑定=" + binding + "）");
        } catch (Throwable t) {
            Log.v("自动家庭扫描跳过: " + HookUtil.shortMsg(t));
        }
    }

    private static final Runnable FAST = new Runnable() {
        @Override
        public void run() {
            rescanNow();
        }
    };

    private static final Runnable LATE = new Runnable() {
        @Override
        public void run() {
            rescanNow();
        }
    };

    private static final XC_MethodHook ON_HOME = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            remember(param.getResult());
        }
    };

    private static final XC_MethodHook ON_MERGE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            Object home = param.args == null || param.args.length == 0 ? null : param.args[0];
            remember(home);
        }
    };
}
