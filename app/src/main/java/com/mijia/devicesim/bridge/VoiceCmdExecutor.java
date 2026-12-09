/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 11:10:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;
import android.annotation.SuppressLint;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONObject;

/**
 * 米家进程侧：监听语音转发命令队列，借宿主 API 把假设备操作发给真设备（v206）。
 *
 * <p>小爱进程命中口令后由 {@link LocalForwardDispatcher} 写 voicecmd.json；本类在米家进程
 * 用 ContentObserver 监听 PATH_VOICECMD，收到新命令（按 seq 去抖）后：
 * <ol>
 *   <li>按 did 找到启用中的假设备；</li>
 *   <li>按 key（siid:编号）+ kind 查 forwardMap 的主动下发规则（toAction/toProperty）；</li>
 *   <li>调 {@link ForwardBridge#fire} → {@link HostApiCaller} 借米家原生链路驱动真设备。</li>
 * </ol>
 *
 * <p>与面板通道共用同一套 forwardMap/主动下发规则——语音和点界面走的是同一条转发逻辑，
 * 只是触发入口不同。走主动下发而不是「改 did 放行」：语音命令没有面板的参数对象可改。
 */
public final class VoiceCmdExecutor {

    private static final String TAG = "VoiceCmdExec";
    private static final String ROOT_FILE = "voicecmd.json";
    private static volatile boolean sObserving;
    private static volatile long sLastSeq;
    @SuppressLint("StaticFieldLeak")   // 进程级常驻，存的是 Application Context，与应用同寿
    private static volatile Context sCtx;

    private VoiceCmdExecutor() {
    }

    /** 在米家进程 bootstrap 里调一次。*/
    public static void install(Context ctx) {
        if (ctx == null || sObserving) return;
        sCtx = ctx;
        sObserving = true;
        try {
            Handler handler = Looper.myLooper() != null
                    ? new Handler(Looper.myLooper()) : new Handler(Looper.getMainLooper());
            ctx.getContentResolver().registerContentObserver(
                    ConfigChannel.uri(Consts.PATH_VOICECMD), false,
                    new ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            onCommand();
                        }
                    });
            Log.v(TAG + " 已监听语音转发命令");
            // 启动时先读一次：小爱可能在米家进程起来前就写了命令
            onCommand();
        } catch (Throwable t) {
            sObserving = false;
            Log.w(TAG + " 注册监听失败: " + t);
        }
    }

    private static void onCommand() {
        Context ctx = sCtx;
        if (ctx == null) return;
        try {
            // root 文件优先（小爱进程 root 写入，Provider 被 MIUI 拦时的兜底）
            String json = ConfigChannel.rootFile(ROOT_FILE);
            if (json == null) json = ConfigChannel.readVoiceCmd(ctx);
            if (json == null || json.trim().isEmpty()) return;

            JSONObject cmd = new JSONObject(json);
            long seq = cmd.optLong("seq", 0L);
            if (seq <= 0 || seq == sLastSeq) return;   // 去抖：同一条命令只执行一次
            sLastSeq = seq;

            String did = cmd.optString("did", "").trim();
            String key = cmd.optString("key", "").trim();
            String kind = cmd.optString("kind", "property").trim();
            String phrase = cmd.optString("phrase", "");

            SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
            if (dev == null) {
                Log.w(TAG + " 找不到假设备 did=" + did + "，忽略");
                record(ctx, did, key, phrase, "no-device");
                return;
            }
            if (!ForwardBridge.enabled(dev)) {
                Log.w(TAG + " 假设备 " + did + " 未配 forwardDid，忽略");
                record(ctx, did, key, phrase, "no-forward");
                return;
            }

            int[] kk = ForwardTargets.parseKey(key);
            if (kk == null) {
                Log.w(TAG + " key 格式错误: " + key);
                record(ctx, did, key, phrase, "bad-key");
                return;
            }

            // 属性写入值来自命令；动作按值分派也用它
            Object want = cmd.has("value") && !cmd.isNull("value") ? cmd.opt("value") : null;

            // v458：转发实现统一到 ForwardTargets（与 shell/广播通道同一套规则、同一套兜底映射）
            boolean ok = ForwardBridge.KIND_ACTION.equalsIgnoreCase(kind)
                    ? ForwardTargets.action(ctx, dev, kk[0], kk[1], want)
                    : ForwardTargets.property(ctx, dev, kk[0], kk[1], want);
            if (ok) {
                Log.v(TAG + " 已转发 " + phrase + " " + key + "/" + kind);
                record(ctx, did, key + "/" + kind, phrase, "forwarded");
            } else {
                Log.w(TAG + " 转发失败：无匹配规则且兜底下发失败");
                record(ctx, did, key + "/" + kind, phrase, "FAIL");
            }
        } catch (Throwable t) {
            Log.w(TAG + " 处理命令异常: " + t);
        }
    }

    private static void record(Context ctx, String did, String key, String phrase, String outcome) {
        try {
            CallLog.record(ctx, CallLog.OP_EVENT, did, "voice", key,
                    phrase, outcome, 0L, "voice-local-forward");
        } catch (Throwable ignored) {
        }
    }
}
