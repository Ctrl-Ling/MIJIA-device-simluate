/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 10:34:01 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 米家进程侧：执行 shell / 脚本下发的统一控制命令（v457）。
 *
 * <p>为什么执行器必须常驻米家进程：真机控制只能用 {@code XmPluginHostApi}（只有宿主进程的
 * ClassLoader 里有），模拟设备的统一写通道 {@link DeviceStateStore#write} 又带着卡片刷新、
 * HA 回推、历史采样等副作用。模块进程只负责「收单」，本类负责「干活」。
 *
 * <p>链路：{@code content call control} → Provider 补 seq 落 cmd.json + notify(PATH_CMD)
 * → 本类读到命令 → 按 op 分派 → 结果写 cmdack.json（模块侧 getCmdAck 可读）。
 *
 * <p>命令格式见 {@link Consts#CALL_CONTROL} 的注释。{@code mode} 只对模拟设备有意义：
 * local（默认）只改本地状态；forward 只下发真机；both 两边都做。
 *
 * <p>幂等：seq 单调递增，执行过（cmdack 里 seq 已不小于当前）的命令不再重复执行。
 * 米家进程重启不会把「开门锁」这类一次性命令再放一遍。
 */
public final class CmdExecutor {

    private static final String TAG = "CmdExec";
    /** root 兜底文件名：Provider 被 MIUI 拦住时，adb 仍可直接把这个文件写进 ROOT_DIR。*/
    private static final String ROOT_FILE = "cmd.json";

    private static final Object LOCK = new Object();
    private static volatile boolean sObserving;
    private static volatile long sLastSeq;
    private static volatile Context sCtx;

    private CmdExecutor() {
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
                    ConfigChannel.uri(Consts.PATH_CMD), false,
                    new ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            onCmd();
                        }
                    });
            Log.v(TAG + " 已监听控制命令通道");
            // 启动时先跑一次：命令可能在米家进程起来之前就写好了
            onCmd();
        } catch (Throwable t) {
            sObserving = false;
            Log.w(TAG + " 注册监听失败: " + t);
        }
    }

    private static void onCmd() {
        synchronized (LOCK) {
            try {
                once();
            } catch (Throwable t) {
                Log.w(TAG + " 处理命令异常: " + t);
            }
        }
    }

    private static void once() {
        Context ctx = sCtx;
        if (ctx == null) return;

        // Provider 优先；被拦时回落到 root 目录的兜底文件（adb push 场景）
        String json = ConfigChannel.readCmd(ctx);
        if (json == null || json.trim().isEmpty()) json = ConfigChannel.rootFile(ROOT_FILE);
        if (json == null || json.trim().isEmpty()) return;

        JSONObject cmd;
        try {
            cmd = new JSONObject(json);
        } catch (Throwable t) {
            Log.w(TAG + " 命令不是合法 JSON: " + t);
            return;
        }
        long seq = cmd.optLong("seq", 0L);
        if (seq <= 0 || seq == sLastSeq) return;

        // 跨重启幂等：cmdack 里已经记过这条就别再执行
        long acked = ackedSeq(ctx);
        if (acked >= seq) {
            sLastSeq = seq;
            return;
        }

        String did = cmd.optString("did", "").trim();
        String op = cmd.optString("op", "set").trim().toLowerCase();
        String key = cmd.optString("key", "").trim();
        String mode = cmd.optString("mode", "local").trim().toLowerCase();

        JSONObject ack = new JSONObject();
        try {
            ack.put("seq", seq);
            ack.put("did", did);
            ack.put("op", op);
            ack.put("key", key);
            ack.put("mode", mode);
            ack.put("ts", System.currentTimeMillis());
            exec(ctx, cmd, did, op, key, mode, ack);
        } catch (Throwable t) {
            Log.w(TAG + " 执行异常: " + t);
            putAck(ack, false, "exception");
        }

        sLastSeq = seq;
        boolean ok = ack.optBoolean("ok", false);
        if (!ConfigChannel.writeCmdAck(ctx, ack.toString())) {
            Log.w(TAG + " 回执写入失败，重启后可能重复执行 seq=" + seq);
        }
        record(ctx, did, op, key, cmd.opt("value"),
                ok ? "ok" : ack.optString("error", "fail"));
    }

    private static long ackedSeq(Context ctx) {
        String raw = ConfigChannel.readCmdAck(ctx);
        if (raw == null || raw.trim().isEmpty()) return 0L;
        try {
            return new JSONObject(raw).optLong("seq", 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void exec(Context ctx, JSONObject cmd, String did, String op,
                             String key, String mode, JSONObject ack) throws Exception {
        if (did.isEmpty()) {
            putAck(ack, false, "no-did");
            return;
        }
        int[] k = parseKey(key);
        if (!"reset".equals(op) && k == null) {
            putAck(ack, false, "bad-key");
            return;
        }

        SimDevice sim = ConfigRepository.current().findEnabledByDid(did);
        if (sim != null) {
            execSim(ctx, cmd, sim, op, k, mode, ack);
            return;
        }
        if (ConfigRepository.current().findByDid(did) != null) {
            putAck(ack, false, "sim-disabled");
            return;
        }
        execReal(ctx, cmd, did, op, k, ack);
    }

    /* ---------- 模拟设备：走 DeviceStateStore 的统一写通道 ---------- */

    private static void execSim(Context ctx, JSONObject cmd, SimDevice dev, String op,
                                int[] k, String mode, JSONObject ack) throws Exception {
        MiotSpec spec = SpecRepository.forModelOnline(ctx, dev.model);
        String did = dev.did;

        if ("reset".equals(op)) {
            DeviceStateStore.resetDevice(ctx, did);
            putAck(ack, true, null);
            return;
        }
        if ("call".equals(op)) {
            // 动作没有可落的本地状态：有转发规则就下发真机，没有就算本地空操作
            boolean forwarded = forwardAction(ctx, dev, k[0], k[1], cmd.opt("value"));
            if (forwarded) {
                putAck(ack, true, null);
            } else {
                putAck(ack, true, "no-forward");
            }
            return;
        }

        Object value;
        if ("toggle".equals(op)) {
            Object cur = DeviceStateStore.peek(ctx, did, Consts.propKey(k[0], k[1]));
            value = toggleValue(spec, k[0], k[1], cur);
            if (value == null) {
                putAck(ack, false, "cannot-toggle");
                return;
            }
        } else {
            value = cmd.opt("value");
            if (value == null || value == JSONObject.NULL) {
                putAck(ack, false, "no-value");
                return;
            }
        }
        // forward-only：不动本地值，直接发给真机
        if ("forward".equals(mode)) {
            boolean ok = forwardProperty(ctx, dev, k[0], k[1], value);
            ack.put("value", value);
            putAck(ack, ok, ok ? null : "no-forward");
            return;
        }

        Object applied = DeviceStateStore.write(ctx, dev, spec, k[0], k[1], value);
        if (applied == null) {
            putAck(ack, false, "coerce-failed");
            return;
        }
        ack.put("value", applied);
        if ("both".equals(mode)) {
            boolean ok = forwardProperty(ctx, dev, k[0], k[1], applied);
            ack.put("forwarded", ok);
        }
        putAck(ack, true, null);
    }

    /** 按 spec 判定「翻一下」的目标值；判不出来返回 null。*/
    private static Object toggleValue(MiotSpec spec, int siid, int piid, Object cur) {
        if (cur instanceof Boolean) return !((Boolean) cur);
        if (cur instanceof Number) return ((Number) cur).doubleValue() != 0 ? 0 : 1;
        if (cur instanceof String) {
            String s = ((String) cur).trim();
            if ("true".equalsIgnoreCase(s) || "on".equalsIgnoreCase(s)) return "off";
            if ("false".equalsIgnoreCase(s) || "off".equalsIgnoreCase(s)) return "on";
            try {
                return Double.parseDouble(s) != 0 ? 0 : 1;
            } catch (NumberFormatException ignored) {
            }
        }
        // 没有现值：只有 bool 属性才敢默认开
        MiotSpec.Prop p = spec == null ? null : spec.findProp(siid, piid);
        return p != null && p.isBool() ? Boolean.TRUE : null;
    }

    /* ---------- 真设备：借宿主 API 下发 ---------- */

    private static void execReal(Context ctx, JSONObject cmd, String did, String op,
                                 int[] k, JSONObject ack) throws Exception {
        if ("set".equals(op)) {
            Object value = cmd.opt("value");
            if (value == null || value == JSONObject.NULL) {
                putAck(ack, false, "no-value");
                return;
            }
            boolean ok = HostApiCaller.setProperty(ctx, did, k[0], k[1], value);
            ack.put("value", value);
            putAck(ack, ok, ok ? null : "host-api-failed");
        } else if ("call".equals(op)) {
            boolean ok = HostApiCaller.doAction(ctx, did, k[0], k[1], parseArgs(cmd.optJSONArray("args")));
            putAck(ack, ok, ok ? null : "host-api-failed");
        } else {
            // toggle 需要读真机当前值，宿主插件 API 没有稳定的读取面；reset 只对模拟设备有意义
            putAck(ack, false, "unsupported-for-real");
        }
    }

    /* ---------- 转发（模拟设备 → 真设备） ---------- */

    private static boolean forwardProperty(Context ctx, SimDevice dev, int siid, int piid, Object value) {
        ForwardBridge.ActiveRule ar = ForwardBridge.activeRuleFor(
                dev, siid, piid, ForwardBridge.KIND_PROPERTY, value);
        if (ar != null) return ForwardBridge.fire(ctx, ar);
        if (dev.extra == null) return false;
        String fwdDid = dev.extra.get(ForwardBridge.K_FORWARD_DID);
        if (fwdDid == null || fwdDid.trim().isEmpty()) return false;
        int[] to = mapTarget(dev, siid + ":" + piid, false);
        return to != null && HostApiCaller.setProperty(ctx, fwdDid.trim(), to[0], to[1], value);
    }

    private static boolean forwardAction(Context ctx, SimDevice dev, int siid, int aiid, Object want) {
        ForwardBridge.ActiveRule ar = ForwardBridge.activeRuleFor(
                dev, siid, aiid, ForwardBridge.KIND_ACTION, want);
        if (ar != null) return ForwardBridge.fire(ctx, ar);
        if (dev.extra == null) return false;
        String fwdDid = dev.extra.get(ForwardBridge.K_FORWARD_DID);
        if (fwdDid == null || fwdDid.trim().isEmpty()) return false;
        int[] to = mapTarget(dev, siid + ":" + aiid, true);
        return to != null && HostApiCaller.doAction(ctx, fwdDid.trim(), to[0], to[1], null);
    }

    /**
     * forwardMap 里 from 精确匹配那一项的 to（action 优先 toAction）。
     * 没有规则时返回原编号（整台透传语义）。
     */
    private static int[] mapTarget(SimDevice dev, String fromKey, boolean action) {
        String raw = dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_MAP);
        String toKey = fromKey;
        if (raw != null && !raw.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null || !fromKey.equals(o.optString("from", "").trim())) continue;
                    String act = o.optString("toAction", "").trim();
                    String to = o.optString("to", "").trim();
                    if (action && !act.isEmpty()) toKey = act;
                    else if (!to.isEmpty()) toKey = to;
                    break;
                }
            } catch (Throwable t) {
                Log.v(TAG + " forwardMap 解析失败: " + t);
            }
        }
        return parseKey(toKey);
    }

    /* ---------- 小工具 ---------- */

    private static List<HostApiCaller.Arg> parseArgs(JSONArray ja) {
        if (ja == null) return null;
        List<HostApiCaller.Arg> out = new ArrayList<>();
        for (int i = 0; i < ja.length(); i++) {
            JSONObject o = ja.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name", "").trim();
            if (name.isEmpty()) continue;
            out.add(new HostApiCaller.Arg(name, o.opt("value")));
        }
        return out;
    }

    private static int[] parseKey(String key) {
        if (key == null) return null;
        String[] p = key.split(":");
        if (p.length != 2) return null;
        try {
            return new int[]{Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void putAck(JSONObject ack, boolean ok, String error) {
        try {
            ack.put("ok", ok);
            if (error != null) ack.put("error", error);
        } catch (Throwable ignored) {
        }
    }

    private static void record(Context ctx, String did, String op, String key,
                               Object value, String outcome) {
        try {
            CallLog.record(ctx, "set".equals(op) ? CallLog.OP_SET : CallLog.OP_EVENT,
                    did, "", key, String.valueOf(value), outcome, 0L, "shell-control");
        } catch (Throwable ignored) {
        }
    }
}
