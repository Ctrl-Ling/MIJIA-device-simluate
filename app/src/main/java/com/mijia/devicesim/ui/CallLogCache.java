/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-15
 */
package com.mijia.devicesim.ui;


import com.mijia.devicesim.core.Bg;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * v570：调用流水的「短缓存 + 后台读」。
 *
 * <p>流水是米家进程落在 Provider 里的一份 JSON（最多 200 条）。原来三个界面
 * （设备详情页、语音页诊断区、调试页）各自在主线程 {@code readCallLog} + 全量解析：
 * 详情页一次要解析三遍（两次统计 + 一次取明细），语音页每点一次「停用/改/删」重画都要再读一趟。
 * 日志一多，开页面就能看出卡。</p>
 *
 * <p>这里只做三件事：2 秒内的重复请求直接吃缓存；过期了就在后台线程读，
 * 读完回主线程交给调用方（命中缓存时同步回调，界面不会闪「读取中」）；
 * 同一时刻多个界面一起要，只真读一次，结果分发给所有等待者 ——
 * v571 之前每个 miss 各起一条线程，切页时三处同时读同一份文件。</p>
 */
final class CallLogCache {

    /** 缓存有效期：流水是按操作实时追加的，2 秒足够挡住「同一屏里连着读几次」。*/
    private static final long TTL_MS = 2000L;

    private static final Object LOCK = new Object();
    private static String sJson;
    private static long sAt;
    /** 正在读的等待者；非 null 表示后台读在飞，后来的请求只排队不再起线程。*/
    private static List<Consumer<String>> sWaiting;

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
        synchronized (LOCK) {
            // 已经在读了：挂到等待队列，读完后一起回，别为一个界面再起一条线程
            if (sWaiting != null) {
                sWaiting.add(cb);
                return;
            }
            sWaiting = new ArrayList<>(2);
            sWaiting.add(cb);
        }
        Bg.io("call-log-read", () -> {
            String json = UiBackend.readCallLog(app);
            List<Consumer<String>> waiters;
            synchronized (LOCK) {
                sJson = json;
                sAt = System.currentTimeMillis();
                waiters = sWaiting;
                sWaiting = null;
            }
            Handler main = new Handler(Looper.getMainLooper());
            final List<Consumer<String>> list = waiters == null
                    ? new ArrayList<Consumer<String>>(1) : waiters;
            main.post(() -> {
                for (Consumer<String> c : list) {
                    try {
                        c.accept(json);
                    } catch (Throwable ignored) {
                    }
                }
            });
        });
    }

    /** 主动作废缓存：刚做过会写流水的操作（重启作用域、同步 HA）之后用。*/
    static void invalidate() {
        synchronized (LOCK) {
            sJson = null;
            sAt = 0L;
        }
    }

    /**
     * 作废并重读：用户手点「刷新」时用。
     *
     * <p>{@link #invalidate()} 之后再 {@link #load} 即可，单独开一个方法只是为了让
     * 「我要最新的一份」这件事在调用点一眼看得懂。</p>
     */
    static void reload(Context ctx, Consumer<String> cb) {
        invalidate();
        load(ctx, cb);
    }
}