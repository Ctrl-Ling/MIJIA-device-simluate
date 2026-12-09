/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-04 09:20:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;

/**
 * 「同步 HA 设备状态」跨进程请求的落地端（跑在米家进程）。
 *
 * <p>为什么需要它：HA 轮询必须在米家进程里跑 —— 回写用的是 {@code DeviceStateStore}
 * 的内存状态机，那是每个进程各持一份的；界面进程就算自己拉了 HA，写进 state.json
 * 也只会被米家进程的观察者当成「外部改值」整包替换，链路绕远还会互相覆盖。
 *
 * <p>所以界面只做一件事：在 config.json 里写一个 {@code haSyncReq} 时间戳，
 * Provider notifyChange → 米家进程 {@link ConfigRepository} 重载 → 本类看到请求号变化
 * 就调 {@link HaBridge#refreshNow}，并立刻把该键抹掉（避免下次重载重复触发）。
 *
 * <p>抹键用 {@code saveQuiet}：只写文件不弹提示、不变更 updatedAt 语义。
 */
public final class HaSyncWatchdog {

    private HaSyncWatchdog() {
    }

    private static final String TAG = "HaSyncWatchdog";
    private static volatile long sLastHandled;
    private static volatile boolean sInstalled;

    /** 收到请求后稍等一下：配置刚落盘，状态机可能还在重载，给 300ms 缓冲。*/
    private static final long SETTLE_MS = 300L;

    /** 在 bootstrap 里调用一次（配置已就绪）。*/
    public static void install(Context ctx) {
        if (sInstalled) return;
        sInstalled = true;
        // 记住当前请求号当作「已处理」：冷启动时配置里如果还残留上一次的请求，
        // 不在这里重放（那个请求多半已经过期），等界面下次点按钮。
        sLastHandled = ConfigRepository.current().haSyncReq;
        Log.d(TAG + " 已安装，初始请求号=" + sLastHandled);
    }

    /**
     * 由 {@link XposedEntry} 的配置监听回调过来。请求号比上次大就去同步一次。
     * 注意：本方法在提供者回调线程，网络丢给 HaBridge 的线程池，不阻塞。
     */
    public static void onConfigChanged(final Context ctx) {
        if (ctx == null) return;
        final SimConfig cfg = ConfigRepository.current();
        final long req = cfg.haSyncReq;
        if (req <= 0L || req == sLastHandled) return;
        sLastHandled = req;
        Log.d(TAG + " 收到手动同步请求 #" + req + "，准备拉取 HA");
        Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    HaBridge.refreshNow(ctx, HaBridge.REASON_UI_MANUAL);
                    // 抹掉请求号：写入会再触发一次配置重载，那时 req 已归零不会再进这里
                    ConfigRepository.consumeHaSyncRequest(ctx, req);
                } catch (Throwable t) {
                    Log.v(TAG + " 手动同步失败: " + t);
                }
            }
        }, SETTLE_MS);
    }
}