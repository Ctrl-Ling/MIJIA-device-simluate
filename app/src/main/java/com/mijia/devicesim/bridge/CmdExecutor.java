/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 16:30:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;
import android.annotation.SuppressLint;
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

import org.json.JSONObject;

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
    @SuppressLint("StaticFieldLeak")   // 进程级常驻，存的是 Application Context，与应用同寿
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
        String op = cmd.optString("op", "set").trim().toLowerCase(java.util.Locale.ROOT);
        String key = cmd.optString("key", "").trim();
        String mode = cmd.optString("mode", "local").trim().toLowerCase(java.util.Locale.ROOT);

        // v663：moveRoom 要等宿主回调（转发 plugin service + 云端同步，可能几秒），
        // 而 once() 是在 ContentObserver 的回调里跑的 —— 一直占着这条线程会把界面上的
        // 后续命令全堵在 LOCK 后面。挪到工作线程执行，回执由那边写。
        // v665：op 已经是小写，比 camelCase 永远不会成立（v663 就是这么写的，两条分支都是死码）
        if ("moveroom".equals(op)) {
            if (!inHostMainProcess()) {
                // v667：子进程里搬房间必失败（homeroom 缓存与插件单例都在主进程），
                // 不写回执、不置位 sLastSeq 的持久痕迹 —— 这条命令留给主进程执行。
                Log.w(TAG + " moveRoom 命令落到子进程，留给米家主进程执行 seq=" + seq);
                return;
            }
            sLastSeq = seq;
            final Context workCtx = ctx;
            final JSONObject workCmd = cmd;
            final String workDid = did;
            final String workKey = key;
            final long workSeq = seq;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    runMoveRoom(workCtx, workCmd, workDid, workKey, workSeq);
                }
            }, "mijia-move-room").start();
            return;
        }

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

    /**
     * v667：这条命令只能在米家<b>主进程</b>里执行。
     *
     * <p>为什么不加这道门就一定失败：{@code homeroom} 的房间缓存、{@code XmPluginHostApi}
     * 的单例都只在主进程（{@code com.xiaomi.smarthome}）里有货。模块被 LSPosed 装进
     * {@code :plugin0} 这类子进程时，两条通道各自报的错正是用户截图里的那两句 ——
     * 插件: {@code no-host-api}（instance() 为空）、直连: {@code no such room}（缓存是空的）。
     * 命令本身没错，执行的地方错了。
     *
     * <p>做法：子进程直接跳过、<b>不写回执</b>，把 cmd.json 留给主进程
     * （它 bootstrap 时 {@link #install} 会先跑一次 onCmd）。界面那边看到的是
     * 「还没回执」，等主进程起来执行完再拿到 ack —— 比报一条假失败诚实。
     *
     * <p>判断不出来时返回 true（照旧执行）：宁可维持现状，也不要因为读不到进程名把功能锁死。
     */
    private static boolean inHostMainProcess() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method m = at.getDeclaredMethod("currentProcessName");
            m.setAccessible(true);
            Object name = m.invoke(null);
            if (name instanceof String) {
                String p = (String) name;
                return p.indexOf(':') < 0;
            }
        } catch (Throwable ignored) {
        }
        return true;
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
        // v665：同上，比小写；这一支是 once() 之外的兜底（脚本直发 exec 时）
        if ("moveroom".equals(op)) {
            moveRoom(ctx, cmd, ack);
            return;
        }
        // v661：模块界面打开「真实设备」页时 ping 一次，让清单采集无视转发开关跑一遍，
        // 把后来才加的 parentId / isSub 补进 realdevs.json（否则旧清单永远认不出按键）
        if ("pingreallist".equals(op)) {
            // v667：采集标记是进程内的静态位，落在子进程等于没设；交给主进程去采。
            if (!inHostMainProcess()) {
                putAck(ack, false, "defer-main");
                return;
            }
            com.mijia.devicesim.hook.DeviceListHook.forceCaptureOnce();
            putAck(ack, true, "");
            return;
        }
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
        if (sim == null && !ConfigRepository.loaded()) {
            // 冷启动竞态：命令可能比配置先到（MIUI 自启动拦截会让 Provider 首读失败），
            // 这时把模拟 did 当成真设备去借宿主 API 必然 host-api-failed。先重读一次再判断。
            ConfigRepository.reload();
            sim = ConfigRepository.current().findEnabledByDid(did);
        }
        if (sim != null) {
            execSim(ctx, cmd, sim, op, k, mode, ack);
            return;
        }
        if (ConfigRepository.current().findByDid(did) != null) {
            putAck(ack, false, "sim-disabled");
            return;
        }
        if (!ConfigRepository.loaded()) {
            // 冷启动时命令可能比配置先到（MIUI 自启动会拦掉首读 Provider），这个 did 到底
            // 是模拟还是真机还判断不了：宁可明确报「配置未就绪」让脚本重试，
            // 也不要把它当真人设备去借宿主 API，回一个假的 host-api-failed。
            putAck(ack, false, "config-not-ready");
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
            boolean forwarded = ForwardTargets.action(ctx, dev, k[0], k[1], cmd.opt("value"));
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
            boolean ok = ForwardTargets.property(ctx, dev, k[0], k[1], value);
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
            boolean ok = ForwardTargets.property(ctx, dev, k[0], k[1], applied);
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

    /**
     * v663：工作线程里的 moveRoom —— 自己组回执、自己落盘，不回到 once() 的统一出口。
     *
     * <p>为什么要绕开统一出口：那条出口要求 exec() 同步返回，而这里要等宿主回调（最长
     * 十几秒）。分开写还有一个好处：等待期间 cmdack.json 不会因为别的命令先执行而被覆盖
     * 掉目标 seq 的回执。
     */
    private static void runMoveRoom(Context ctx, JSONObject cmd, String did, String key, long seq) {
        JSONObject ack = new JSONObject();
        try {
            ack.put("seq", seq);
            ack.put("did", did);
            ack.put("op", "moveRoom");
            ack.put("key", key);
            ack.put("ts", System.currentTimeMillis());
            moveRoom(ctx, cmd, ack);
        } catch (Throwable t) {
            Log.w(TAG + " moveRoom 执行异常: " + t);
            putAck(ack, false, "exception");
        }
        boolean ok = ack.optBoolean("ok", false);
        if (!ConfigChannel.writeCmdAck(ctx, ack.toString())) {
            Log.w(TAG + " moveRoom 回执写入失败 seq=" + seq);
        }
        record(ctx, did, "moveRoom", key, cmd.opt("roomId"),
                ok ? "ok" : ack.optString("error", "fail"));
    }

    /**
     * v658：把真实设备挪到另一个房间（同家庭）。
     *
     * <p>命令形状：{@code {"op":"moveRoom","roomId":"<米家房间 id>","dids":["...","..."]}}。
     * 走 {@link RoomMover} 反射宿主 {@code XmPluginHostApi.moveDevicesToRoom}，
     * 全程只用米家公开给插件的 API，不写库、不造记录。
     */
    private static void moveRoom(Context ctx, JSONObject cmd, JSONObject ack) throws Exception {
        String roomId = cmd.optString("roomId", "").trim();
        org.json.JSONArray arr = cmd.optJSONArray("dids");
        if (roomId.isEmpty()) {
            putAck(ack, false, "no-room");
            return;
        }
        java.util.List<String> dids = new java.util.ArrayList<String>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String d = arr.optString(i, "").trim();
                if (!d.isEmpty() && !dids.contains(d)) dids.add(d);
            }
        }
        if (dids.isEmpty()) {
            putAck(ack, false, "no-did");
            return;
        }
        String err = RoomMover.move(ctx, roomId, dids);
        ack.put("roomId", roomId);
        putAck(ack, err == null, err);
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
            boolean ok = HostApiCaller.doAction(ctx, did, k[0], k[1],
                    ForwardTargets.parseArgs(cmd.optJSONArray("args")));
            putAck(ack, ok, ok ? null : "host-api-failed");
        } else {
            // toggle 需要读真机当前值，宿主插件 API 没有稳定的读取面；reset 只对模拟设备有意义
            putAck(ack, false, "unsupported-for-real");
        }
    }

    /* ---------- 小工具 ---------- */

    private static int[] parseKey(String key) {
        return ForwardTargets.parseKey(key);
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
