/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-15
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.voice.VoiceRuleStore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * v572：口令表的「短缓存 + 后台读」。
 *
 * <p>语音页每次重画都要一份口令表：以前 {@code render()} 先 {@link VoiceRuleStore#read}
 * 读一遍（root 文件 → Provider → 镜像），状态卡再 {@code rawSnapshot()} 读一遍算健康度 ——
 * 一次重画两遍整表，而 {@code render()} 在页面上有 15 个调用点（改一条、停用、导入、切回来……），
 * 全落在主线程。</p>
 *
 * <p>现在只有一次读：后台读一份 {@link VoiceRuleStore.Snapshot}（解析结果 + 原文），
 * 2 秒内复用；同一时刻多个界面一起要只真读一次。命中缓存时同步回调，页面不会闪骨架。</p>
 */
final class VoiceTableCache {

    /** 缓存有效期：口令表只在界面里改，2 秒足够挡住「一次重画后的连锁重建」。*/
    private static final long TTL_MS = 2000L;

    private static final Object LOCK = new Object();
    private static VoiceRuleStore.Snapshot sSnap;
    private static long sAt;
    /** 缓存里那份表是第几代：和 {@link VoiceRuleStore#writeGen()} 不一致即视为过期。*/
    private static long sGen;
    /** 正在读的等待者；非 null 表示后台读在飞。*/
    private static List<Consumer<VoiceRuleStore.Snapshot>> sWaiting;

    private VoiceTableCache() {
    }

    /** 缓存里的快照；没有或已过期返回 null。*/
    static VoiceRuleStore.Snapshot peek() {
        synchronized (LOCK) {
            if (sSnap == null) return null;
            if (System.currentTimeMillis() - sAt > TTL_MS) return null;
            // 刚写过表（改一条 / 停用 / 导入 / 生成）：手里的就是旧表，别再拿去画
            if (sGen != VoiceRuleStore.writeGen()) return null;
            return sSnap;
        }
    }

    /**
     * 取口令表：命中缓存立刻回调，否则后台读、回主线程回调。
     *
     * @param cb 回调恒在主线程；调用方自己判 isFinishing
     */
    static void load(Context ctx, Consumer<VoiceRuleStore.Snapshot> cb) {
        if (cb == null) return;
        VoiceRuleStore.Snapshot hit = peek();
        if (hit != null) {
            cb.accept(hit);
            return;
        }
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        synchronized (LOCK) {
            if (sWaiting != null) {
                sWaiting.add(cb);
                return;
            }
            sWaiting = new ArrayList<>(2);
            sWaiting.add(cb);
        }
        Bg.io("voice-table-read", () -> {
            VoiceRuleStore.Snapshot snap;
            long gen;
            try {
                // 先记代数再读：读到一半又有写入时，这份数据不会被当成最新
                gen = VoiceRuleStore.writeGen();
                snap = VoiceRuleStore.readSnapshot(app);
            } catch (Throwable t) {
                snap = null;
                gen = 0L;
            }
            List<Consumer<VoiceRuleStore.Snapshot>> waiters;
            synchronized (LOCK) {
                if (snap != null) {
                    sSnap = snap;
                    sAt = System.currentTimeMillis();
                    sGen = gen;
                }
                waiters = sWaiting;
                sWaiting = null;
            }
            final VoiceRuleStore.Snapshot out = snap;
            final List<Consumer<VoiceRuleStore.Snapshot>> list = waiters == null
                    ? new ArrayList<Consumer<VoiceRuleStore.Snapshot>>(1) : waiters;
            if (out == null) return;
            new Handler(Looper.getMainLooper()).post(() -> {
                for (Consumer<VoiceRuleStore.Snapshot> c : list) {
                    try {
                        c.accept(out);
                    } catch (Throwable ignored) {
                    }
                }
            });
        });
    }

    /** 主动作废：刚写过口令表（生成 / 改单条 / 停用 / 导入 / 回退）之后必须调。*/
    static void invalidate() {
        synchronized (LOCK) {
            sSnap = null;
            sAt = 0L;
        }
    }

    /** 作废并重读：「刷新」按钮用。*/
    static void reload(Context ctx, Consumer<VoiceRuleStore.Snapshot> cb) {
        invalidate();
        load(ctx, cb);
    }
}