/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-01 08:45:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;

import org.json.JSONObject;

/**
 * 小爱进程侧：语音命中口令后，把 localForward 命令写进跨进程队列（v206）。
 *
 * <p>语音 Hook 跑在小爱进程，米家宿主 API 跑在米家进程，两者不能直接互调。
 * 这里把「要转发哪台假设备的哪个操作」写进 Provider 的 voicecmd.json 并 notifyChange，
 * 米家进程的 {@link VoiceCmdExecutor} 监听到变化后借宿主 API 下发真设备。
 *
 * <p>和 HA 路线并行：一条口令可同时带 HA 实体与 localForward，两者互不干扰。
 */
public final class LocalForwardDispatcher {

    private static final String TAG = "LocalFwd";
    /** root 兜底文件名（小爱进程有 root，Provider 拉起失败时仍能把命令递过去）。*/
    private static final String ROOT_FILE = "voicecmd.json";

    private LocalForwardDispatcher() {
    }

    /**
     * @param lf      voice.json 里的 localForward 对象（did/key/kind/value）
     * @param phrase 用户原话，仅用于流水诊断
     */
    public static void enqueue(Context ctx, JSONObject lf, String phrase) {
        if (lf == null || ctx == null) return;
        try {
            String did = lf.optString("did", "").trim();
            if (did.isEmpty()) return;
            String key = lf.optString("key", "").trim();
            String kind = lf.optString("kind", "property").trim();
            if (kind.isEmpty()) kind = "property";

            JSONObject cmd = new JSONObject();
            cmd.put("seq", System.currentTimeMillis());
            cmd.put("did", did);
            cmd.put("key", key);
            cmd.put("kind", kind);
            if (lf.has("value") && !lf.isNull("value")) {
                cmd.put("value", lf.opt("value"));
            }
            cmd.put("phrase", phrase == null ? "" : phrase);
            String json = cmd.toString();

            // 主通道：Provider（写入自身会 notifyChange，米家侧观察者即时触发）
            boolean ok = ConfigChannel.writeVoiceCmd(ctx, json);
            // 兜底：root 文件（MIUI 拦 Provider 时仍可达，米家侧读优先这个文件）
            boolean rootOk = ConfigChannel.writeRootFile(ROOT_FILE, json);
            ConfigChannel.notifyVoiceCmd(ctx);

            Log.v(TAG + " 语音转发命令已入队 did=" + did + " " + key + "/" + kind
                    + " provider=" + ok + " root=" + rootOk);
            CallLog.record(ctx, CallLog.OP_EVENT, did, "voice", key + "/" + kind,
                    phrase, "local-forward-enqueue", 0L,
                    "voice-local-forward" + (ok || rootOk ? "-ok" : "-fail"));
        } catch (Throwable t) {
            Log.w(TAG + " 命令入队失败: " + t);
        }
    }
}
