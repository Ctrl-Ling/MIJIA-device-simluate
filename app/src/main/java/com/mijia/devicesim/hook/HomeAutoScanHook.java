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
        // v353：绑定关闭时只缓存 Home 引用（极轻），不调度重扫；等用户打开开关时
        // 由配置监听触发一次 requestRescan()，届时这批对象仍在缓存里，能立即采到。
        if (added && DeviceListHook.bindingEnabled()) postFast();
    }

    /** 遍历所有缓存的 Home，触发已挂好的 CAPTURE_HOME 采集链。*/
    private static void rescanNow() {
        // v353：绑定真实设备关闭时不做全家庭重扫（这是米家启动后持续卡顿的来源之一）。
        // 缓存 Home 对象本身很轻，重扫时的反射 + 采集链才是开销。
        if (!DeviceListHook.bindingEnabled()) return;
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
                            // 触发 CAPTURE_HOME：它 hook 了这三类方法，会登记家庭 + did 名单 + 房间
                            HookUtil.invokeQuiet(home, c, "getAllDids", new Class<?>[0]);
                            HookUtil.invokeQuiet(home, c, "getDids", new Class<?>[0]);
                            HookUtil.invokeQuiet(home, c, "getId", new Class<?>[0]);
                            HookUtil.invokeQuiet(home, c, "getRoomList", new Class<?>[0]);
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
            // 必须用刚刷新的 did→家庭映射纠正归属；摊薄到 DeviceListHook 里统一做。
            DeviceListHook.reseedAndRefresh();
            Log.d("自动家庭扫描: 缓存 " + count + " 个家庭，触发 " + touched + " 次");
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
