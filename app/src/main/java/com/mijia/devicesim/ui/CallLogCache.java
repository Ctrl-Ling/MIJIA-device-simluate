/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-15
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.function.Consumer;

/**
 * v570：调用流水的「短缓存 + 后台读」。
 *
 * <p>流水是米家进程落在 Provider 里的一份 JSON，最多能到 1MB。原来三个界面
 * （设备详情页、语音页诊断区、调试页）各自在主线程 {@code readCallLog} + 全量解析：
 * 详情页一次要解析三遍（两次统计 + 一次取明细），语音页每点一次「停用/改/删」重画都要再读一趟。
 * 日志一多，开页面就能看出卡。</p>
 *
 * <p>这里只做两件事：2 秒内的重复请求直接吃缓存；过期了就在后台线程读，
 * 读完回主线程交给调用方。命中缓存时同步回调，界面不会闪「读取中」。</p>
 */
final class CallLogCache {

    /** 缓存有效期：流水是按操作实时追加的，2 秒足够挡住「同一屏里连着读几次」。*/
    private static final long TTL_MS = 2000L;

    private static final Object LOCK = new Object();
    private static String sJson;
    private static long sAt;

    private CallLogCache() {
    }

    /** 缓存里的原文；没有缓存或已过期返回 null。*/
    static String peek() {
        synchronized (LOCK) {
            if (sJson == null) return null;
            if (System.currentTimeMillis() - sAt > TTL_MS) return null;
            return sJson;
        }
    }

    /**
     * 取流水：命中缓存立刻回调，否则后台读、回主线程回调。
     *
     * @param cb 回调恒在主线程；Activity 已销毁时调用方自己判 isFinishing
     */
    static void load(Context ctx, Consumer<String> cb) {
        if (cb == null) return;
        String hit = peek();
        if (hit != null) {
            cb.accept(hit);
            return;
        }
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String json = UiBackend.readCallLog(app);
            synchronized (LOCK) {
                sJson = json;
                sAt = System.currentTimeMillis();
            }
            main.post(() -> cb.accept(json));
        }, "call-log-read").start();
    }

    /** 主动作废缓存：刚做过会写流水的操作（重启作用域、同步 HA）之后用。*/
    static void invalidate() {
        synchronized (LOCK) {
            sJson = null;
            sAt = 0L;
        }
    }
}
