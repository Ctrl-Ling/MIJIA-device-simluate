/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-03 14:35:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;

/**
 * v361：HA 数据「主动刷新」的页面触发层。
 *
 * <p>原来 HA→米家只有设备列表被读取时的节流轮询；用户在 HA 里改了状态，
 * 回到米家首页/详情页看到的还是旧值。这里用 Android 原生的
 * {@link Application.ActivityLifecycleCallbacks} 盯两个时机：
 * <ol>
 *   <li>设备详情页关掉、回到设备首页（plugin 进程里 onActivityStopped 就能看到）；</li>
 *   <li>米家 App 打开 / 从后台回到前台（进程内所有 Activity 都 pause 过，
 *       再有一个 resume 即认为回前台）。</li>
 * </ol>
 *
 * <p>触发后只调 {@code HaBridge.refreshNow}：网络在 HA 线程池、700ms 合并重复触发、
 * 并发串行化。本类不做任何网络、不改米家页面行为，失败全部吞掉。
 */
public final class HaUiSyncTrigger {

    private HaUiSyncTrigger() {
    }

    private static final String TAG = "HaUiSyncTrigger";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean sInstalled;
    private static volatile int sResumed;
    /** 进程冷启动时按「还没进前台」处理，第一次 resume 就会刷一次。 */
    private static volatile boolean sBackground = true;
    private static volatile boolean sDetailPage;
    private static String sLastDetail = "";
    private static Runnable sBgCheck;

    /** 设备详情页的类名片段；米家版本升级改了混淆名时，其他片段仍能认出来。 */
    private static final String[] DETAIL_MARKERS = {
            "PluginRNActivity",
            "PluginHostActivity",
            "MIUI10CardActivity",
            "DeviceDetailActivity",
            "DevicePanelActivity",
            "SpecPanelActivity",
            "DeviceControlActivity",
            "PluginWebActivity"
    };

    public static void install(Application app) {
        if (app == null || sInstalled) return;
        sInstalled = true;
        try {
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                @Override
                public void onActivityStarted(Activity activity) {
                }

                @Override
                public void onActivityResumed(Activity activity) {
                    try {
                        cancelBgCheck();
                        sResumed++;
                        if (sBackground) {
                            sBackground = false;
                            fire("foreground", app);
                        }
                        String name = nameOf(activity);
                        if (isDetail(name)) {
                            sDetailPage = true;
                            sLastDetail = name;
                        } else if (sDetailPage) {
                            sDetailPage = false;
                            fire("detail-home", app);
                        }
                    } catch (Throwable t) {
                        Log.v(TAG + " onActivityResumed 跳过: " + t);
                    }
                }

                @Override
                public void onActivityPaused(Activity activity) {
                    try {
                        if (sResumed > 0) sResumed--;
                        scheduleBgCheck();
                    } catch (Throwable t) {
                        Log.v(TAG + " onActivityPaused 跳过: " + t);
                    }
                }

                @Override
                public void onActivityStopped(Activity activity) {
                    try {
                        String name = nameOf(activity);
                        // 详情页在 :plugin 进程里关闭、首页在 :main 进程恢复，
                        // 跨进程拿不到对方的 resume，所以在 stop 这一侧也触发一次。
                        if (isDetail(name)) {
                            sDetailPage = false;
                            fire("detail-back", app);
                        }
                    } catch (Throwable t) {
                        Log.v(TAG + " onActivityStopped 跳过: " + t);
                    }
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }
            });
            HookReport.ok("ha-sync", app.getClass().getName(),
                    "前台 / 详情页返回首页触发 HA 刷新已挂载");
            Log.d(TAG + " 生命周期触发已挂载");
        } catch (Throwable t) {
            HookUtil.hookFailed("ha-sync", "Application.ActivityLifecycleCallbacks", t);
        }
    }

    /** 500ms 后如果整个进程没有 resumed Activity，认为退到后台。 */
    private static void scheduleBgCheck() {
        cancelBgCheck();
        sBgCheck = new Runnable() {
            @Override
            public void run() {
                try {
                    if (sResumed <= 0) sBackground = true;
                } finally {
                    sBgCheck = null;
                }
            }
        };
        MAIN.postDelayed(sBgCheck, 500L);
    }

    private static void cancelBgCheck() {
        Runnable r = sBgCheck;
        if (r != null) {
            MAIN.removeCallbacks(r);
            sBgCheck = null;
        }
    }

    private static String nameOf(Activity activity) {
        try {
            return activity == null ? "" : activity.getClass().getName();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean isDetail(String name) {
        if (name == null || name.isEmpty()) return false;
        for (String marker : DETAIL_MARKERS) {
            if (name.contains(marker)) return true;
        }
        return false;
    }

    private static void fire(String reason, Application app) {
        try {
            com.mijia.devicesim.bridge.HaBridge.refreshNow(app, reason);
        } catch (Throwable t) {
            Log.v(TAG + " 触发 HA 刷新失败: " + t);
        }
    }
}
