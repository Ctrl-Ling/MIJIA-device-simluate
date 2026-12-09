/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-04 16:00:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;
import android.annotation.SuppressLint;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.voice.DelayedVoiceTasks;
import com.mijia.devicesim.voice.VoiceBridge;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 米家进程侧：执行小爱语音登记的一次性延时任务。
 *
 * <p>任务文件由小爱进程写入 root 目录，本执行器跟米家进程一起常驻，
 * 每 10 秒检查一次；到点的任务交给 {@link VoiceBridge#fireRaw} 下发 HA，
 * 然后从队列里移除。杀掉小爱、米家重启都不丢（文件持久化）。
 */
public final class DelayedVoiceRunner {

    private static final String TAG = "VoiceDelayRun";
    private static final long TICK_MS = 10000L;

    @SuppressLint("StaticFieldLeak")   // 进程级常驻，存的是 Application Context，与应用同寿
    private static volatile Context sCtx;
    private static volatile Handler sHandler;
    private static volatile boolean sObserving;

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (Throwable t) {
                Log.w(TAG + " tick 异常: " + t);
            }
            Handler h = sHandler;
            if (h != null) h.postDelayed(this, TICK_MS);
        }
    };

    private DelayedVoiceRunner() {
    }

    public static void install(Context ctx) {
        if (ctx == null || sCtx != null) return;
        Context app = ctx.getApplicationContext();
        sCtx = app == null ? ctx : app;
        sHandler = new Handler(Looper.getMainLooper());
        sHandler.postDelayed(TICK, 3000L);
        // v407：Provider 写入会 notify PATH_DELAYTASKS，收到立刻检查一次，
        // 不必等 10 秒轮询；到点判定仍在 tick() 里。
        if (!sObserving) {
            try {
                sCtx.getContentResolver().registerContentObserver(
                        ConfigChannel.uri(Consts.PATH_DELAYTASKS), false,
                        new ContentObserver(sHandler) {
                            @Override
                            public void onChange(boolean selfChange) {
                                tick();
                            }
                        });
                sObserving = true;
                Log.v(TAG + " 已监听延时任务队列");
            } catch (Throwable t) {
                Log.w(TAG + " 监听延时任务失败: " + t);
            }
        }
        Log.v(TAG + " 延时语音任务执行器已安装");
    }

    private static void tick() {
        Context ctx = sCtx;
        if (ctx == null) return;
        JSONArray arr = DelayedVoiceTasks.read(ctx);
        if (arr.length() == 0) return;
        long now = System.currentTimeMillis();
        boolean changed = false;
        // 倒序遍历，删除元素不影响后续下标
        for (int i = arr.length() - 1; i >= 0; i--) {
            JSONObject task = arr.optJSONObject(i);
            if (task == null) continue;
            long executeAt = task.optLong("executeAt", 0L);
            if (executeAt <= 0L || executeAt > now) continue;
            String service = task.optString("service", "").trim();
            String entity = task.optString("entityId", "").trim();
            String phrase = task.optString("phrase", "");
            String action = task.optString("actionPhrase", "");
            JSONObject payload = task.optJSONObject("payload");
            boolean ok = VoiceBridge.fireRaw(ctx, service, entity, payload, "延时执行 " + action);
            arr.remove(i);
            changed = true;
            Log.v(TAG + " 执行延时任务 " + ok + ": " + phrase + " -> " + service + " " + entity);
            record(ctx, phrase, ok ? "已下发 HA" : "下发失败", action);
        }
        if (changed) DelayedVoiceTasks.write(ctx, arr);
    }

    private static void record(Context ctx, String phrase, String outcome, String note) {
        try {
            CallLog.record(ctx, CallLog.OP_EVENT, null, "voice",
                    "delayed-voice", phrase, outcome, 0L, note);
        } catch (Throwable ignored) {
        }
    }
}
