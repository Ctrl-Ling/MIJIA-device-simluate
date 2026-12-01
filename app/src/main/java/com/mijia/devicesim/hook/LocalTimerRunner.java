/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:49:10 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.LocalTimers;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 本地定时执行器：跑在米家进程里，每分钟检查一次 {@link LocalTimers}。
 *
 * <p>官方 on_time 语义：按设备本地时间（国内即北京时间）精确到分钟，到点触发一次。
 * 假设备没有云端任务，这里就自己算时间、自己写状态机，不依赖任何网络。
 *
 * <p>防重复：用 "yyyyMMddHHmm" 作为分钟槽，触发过的槽记在内存里；同一分钟内即使
 * 轮询跑了两次也只会写一次。进程重启后内存槽清空，但时间已经过去，不会补触发。
 *
 * <p>失败一律吞掉：定时是锦上添花，不能让米家主进程崩。
 */
public final class LocalTimerRunner {

    private LocalTimerRunner() {
    }

    private static volatile boolean sInstalled;
    private static volatile String sLastSlot = "";
    private static final SimpleDateFormat MINUTE_FMT =
            new SimpleDateFormat("yyyyMMddHHmm", Locale.ROOT);
    private static final SimpleDateFormat HHMM_FMT =
            new SimpleDateFormat("HH:mm", Locale.ROOT);

    /** 20 秒看一次：分钟精度足够，又不会因为 Handler 延迟错过整分钟。*/
    private static final long TICK_MS = 20_000L;

    public static void install(final Context ctx) {
        if (sInstalled || ctx == null) return;
        sInstalled = true;
        Handler h = new Handler(Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    tick(ctx);
                } catch (Throwable t) {
                    Log.v("本地定时 tick 失败: " + t);
                } finally {
                    h.postDelayed(this, TICK_MS);
                }
            }
        }, 5_000L);
        Log.d("本地定时执行器已安装（20s 轮询，分钟精度）");
    }

    private static void tick(Context ctx) {
        long now = System.currentTimeMillis();
        String slot = MINUTE_FMT.format(new Date(now));
        if (slot.equals(sLastSlot)) return;
        sLastSlot = slot;
        String hhmm = HHMM_FMT.format(new Date(now));

        SimConfig cfg = ConfigRepository.current();
        List<SimDevice> devs = cfg.enabledDevices();
        for (SimDevice dev : devs) {
            List<LocalTimers.Timer> timers = LocalTimers.list(dev);
            if (timers.isEmpty()) continue;
            for (LocalTimers.Timer t : timers) {
                if (!t.time.equals(hhmm)) continue;
                if (t.once && alreadyFiredOnce(ctx, dev, t, slot)) continue;
                fire(ctx, dev, t);
            }
        }
    }

    private static void fire(Context ctx, SimDevice dev, LocalTimers.Timer t) {
        MiotSpec spec = SpecRepository.forModelOnline(ctx, dev.model);
        Object applied = DeviceStateStore.write(ctx, dev, spec, t.siid, t.piid, t.value);
        try {
            CallLog.record(ctx, CallLog.OP_SET, dev.did, dev.model,
                    t.siid + ":" + t.piid, String.valueOf(t.value), String.valueOf(applied),
                    0L, "local-timer " + t.time);
        } catch (Throwable ignored) {
        }
        Log.d("本地定时触发: " + dev.name + " " + t.time + " -> " + applied);
        if (t.once) {
            // 单次任务：米家进程只改内存副本，不覆盖 config.json，用宿主 SharedPreferences
            // 记「今天已经触发过」，保证同一天不会重复执行。
            markFiredOnce(ctx, dev, t);
        }
    }

    private static android.content.SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("mijia_devicesim_timers", Context.MODE_PRIVATE);
    }

    private static String onceKey(SimDevice dev, LocalTimers.Timer t) {
        String day = new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(new Date());
        return dev.did + "|" + t.extraKey + "|" + day;
    }

    private static boolean alreadyFiredOnce(Context ctx, SimDevice dev, LocalTimers.Timer t, String slot) {
        try {
            return prefs(ctx).getBoolean(onceKey(dev, t), false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void markFiredOnce(Context ctx, SimDevice dev, LocalTimers.Timer t) {
        try {
            prefs(ctx).edit().putBoolean(onceKey(dev, t), true).apply();
        } catch (Throwable ignored) {
        }
    }
}
