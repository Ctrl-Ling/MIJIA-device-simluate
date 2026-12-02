/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-02 01:19:24 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimDevice;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 假门锁的「虚拟蓝牙外设」应答层（只对启用中的模拟设备生效）。
 *
 * <p>现场日志（模拟门锁 did 9793577555 / mac 28:6C:07:5C:DE:62，v312 之后）：
 * <pre>
 * addUserWithPw enter params ...
 * isEnabled enter: false
 * isConnected ... true
 * writeDataToBle notify error
 * batteryAndDoorStatus error:{"code":"0b00","msg":"手机蓝牙连接异常，请关闭蓝牙后重新开启"} result:false
 * </pre>
 * 第三步「添加密码」点「下一步」没反应，是因为 JS 侧 BleManager 的 {@code _notifyState}
 * 一直是 {@code notifyError}：世界上没有这把锁，特征值 setNotify 永远失败，于是
 * {@code writeDataToBle} 一进门就 return，getBattery 的 promise 直接 reject，
 * addUserWithPw 静默失败，页面自然纹丝不动。
 *
 * <p>本层补的是「虚拟外设」这一整条链路，全部在 native 模块出口完成，不碰 JS、
 * 不加任何延迟/定时器：
 * <ol>
 *   <li>{@code setNotifyWithCallback} → 直接回 {@code (TRUE, 0)}，JS 认为 setNotify 成功
 *       （_notifyState = notifyOk）；</li>
 *   <li>{@code writeHexStringWithCallback} → 回 {@code (TRUE, 0)}，并按帧里的 cmd
 *       造一条 {@code f1 + cmd + args + crc16} 的应答，通过
 *       {@code com.xiaomi.smarthome.bluetooth.character_changed} 本地广播送回 JS；</li>
 *   <li>{@code encryptLockMessage / encryptMessageXiaoMiBLE / decryptMessageXiaoMiBLE /
 *       miotBleEncrypt / miotBleDecrypt} → 数据参数原样透传（假设备没有安全芯片，也不该去连）；
 *       注意 native 签名是 {@code (mac, data, cb)}，必须回 {@code data}，回第一个参数会把
 *       mac 当成帧写出去，JS 侧就永远等不到应答；</li>
 *   <li>连上之后由 {@link BleConnectStub} 通知 {@link #onSimConnected}，按 SDK 的发现事件
 *       广播服务/特征值，页面的 {@code _notify()} 才有机会执行。</li>
 * </ol>
 *
 * <p>发现事件按「服务族」广播（见 {@link #DISCOVERY_PROFILES}）：小米锁认
 * {@code 00000100-...}（特征值 0102 notify / 0101 write），Lumi 锁（lumi.lock.mcn01 等）
 * 认 {@code 0000FF60-...}（特征值 FF62/FF61/FF64/FF63）。Lumi 的 BleConnectManager 只有收齐
 * 四个特征值事件、{@code bluetoothDiscoverSucceededCount > 3} 才置
 * {@code PlugGlobalDefined.directConnectFlag = true}；这个标志不置位，所有页面点「添加密码」
 * 一律 toast「蓝牙未连接」。两套一起播，插件各认各的，互不影响；真设备不进这里。
 *
 * <p>应答帧格式来自门锁插件 bundle（Protocol.codeBleData/encodeBleData）：
 * 头 {@code f0}=发送 / {@code f1}=应答，cmd 两位，args 若干，末 4 位 CRC16
 * （多项式表与 JS 的 {@code getCrc16} 逐位一致）。本次用到：
 * <ul>
 *   <li>batteryInfo {@code 0b}：state(00) + doorState(00) + battery(64=100%) +
 *       workDays(012c) + lockState(00) + usbState(40=锂电池在位) +
 *       lithiumBattery(64) + lithiumDay(0064)；</li>
 *   <li>addPassword {@code 03}：state(00) + uid(4 位十六进制，自增)。</li>
 * </ul>
 *
 * <p>开关：默认开启；{@code adb shell setprop persist.mijia.lockble 0} 后重启米家可关。
 */
public final class LockBleSimStub {

    private static final String GROUP = "lock-ble-sim";

    /** 大插件 RN 原生模块（门锁 :plugin0 走这条）。*/
    private static final String CL_CORE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTBluetoothModuleCore";
    /** 轻量插件（tiny）原生模块，接口同款。*/
    private static final String CL_TINY =
            "com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTBluetoothModuleTiny";

    /** 小米锁 0100 家族（lock bundle / lumi bundle 的 LUMI_* 配置都是这一套）。*/
    private static final String UUID_SERVICE = "00000100-0065-6C62-2E74-6F696D2E696D";
    private static final String UUID_LED = "00000101-0065-6C62-2E74-6F696D2E696D";
    private static final String UUID_NOTIFY = "00000102-0065-6C62-2E74-6F696D2E696D";

    /** Lumi 直连家族（lumi.lock.mcn01 的 BleConnectManager 只认这一套：FF60+FF62/61/64/63）。*/
    private static final String UUID_LUMI_SERVICE = "0000FF60-2333-5B1E-9D7C-C687FD2F04F2";
    private static final String UUID_LUMI_WRITE = "0000FF61-2333-5B1E-9D7C-C687FD2F04F2";
    private static final String UUID_LUMI_NOTIFY = "0000FF62-2333-5B1E-9D7C-C687FD2F04F2";
    private static final String UUID_LUMI_OTA_WRITE = "0000FF63-2333-5B1E-9D7C-C687FD2F04F2";
    private static final String UUID_LUMI_OTA_NOTIFY = "0000FF64-2333-5B1E-9D7C-C687FD2F04F2";

    /**
     * 发现事件要广播的服务族：第一个元素是服务 UUID，其余是该服务下的特征值。
     * 一家门锁插件只挑自己认识的那套（小米锁认 0100，Lumi 认 FF60），多播不冲突；
     * 新增门锁品牌时往这张表里加一行就行，不用再改连接逻辑。
     */
    private static final String[][] DISCOVERY_PROFILES = {
            {UUID_SERVICE, UUID_NOTIFY, UUID_LED},
            {UUID_LUMI_SERVICE, UUID_LUMI_NOTIFY, UUID_LUMI_WRITE, UUID_LUMI_OTA_NOTIFY, UUID_LUMI_OTA_WRITE},
    };

    /** 本地广播 action（RNEventReceiver 转成 bluetooth.* 事件）。*/
    private static final String ACTION_SERVICE_DISCOVERED = "discoverservices_callback";
    private static final String ACTION_CHARACTERISTIC_DISCOVERED = "discovercharacteristics_callback";
    private static final String ACTION_CHARACTER_CHANGED = "com.xiaomi.smarthome.bluetooth.character_changed";

    /** 门锁插件 CRC16 查表（与 JS crctab16 完全一致）。*/
    private static final int[] CRC_TAB = {
            0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
            0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400
    };

    private static volatile boolean sInstalled;

    /** 应答里回给 JS 的 uid 计数（两位数起步，和真锁差不多）。*/
    private static final AtomicInteger sUidSeq = new AtomicInteger(1);

    /** 每个 mac 最近一次「加密前的明文帧」：JS 的 encryptMessage(frame) → writeWithoutResponse(hex)
     *  之间帧在 native 入参里可能被挪位，用它兜底找 cmd。*/
    private static final ConcurrentHashMap<String, String> sLastFrame = new ConcurrentHashMap<>();

    private static final Set<String> sLogged = ConcurrentHashMap.newKeySet();

    private LockBleSimStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        int n = 0;
        for (String cls : new String[]{CL_CORE, CL_TINY}) {
            // setNotifyWithCallback(mac, enable, serviceId, charId, cb)：直接回成功
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"setNotifyWithCallback"},
                    HookSniper.Shape.of(null, "String", "boolean", "String", "String", "Callback"),
                    "setNotifyWithCallback", SET_NOTIFY_OK);
            // writeBlock(mac, hex, cb)：SDK 真正写数据帧走这里，回成功 + 造应答帧
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"writeBlock"},
                    HookSniper.Shape.of(null, "String", "String", "Callback"),
                    "writeBlock", WRITE_BLOCK_OK);
            // writeHexStringWithCallback(mac, serviceId, charId, hex, type, cb)：回成功 + 造应答帧
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"writeHexStringWithCallback"},
                    HookSniper.Shape.of(null, "String", "String", "String", "String", "int", "Callback"),
                    "writeHexStringWithCallback", WRITE_OK);
            // 加解密：原样透传（假设备没有安全芯片）
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"encryptMessageXiaoMiBLE"},
                    HookSniper.Shape.of(null, "String", "String", "Callback"),
                    "encryptMessageXiaoMiBLE", PASS_THROUGH_HEX);
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"decryptMessageXiaoMiBLE"},
                    HookSniper.Shape.of(null, "String", "String", "Callback"),
                    "decryptMessageXiaoMiBLE", PASS_THROUGH_HEX);
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"miotBleEncrypt"},
                    HookSniper.Shape.of(null, "String", "String", "Callback"),
                    "miotBleEncrypt", PASS_THROUGH_HEX);
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"miotBleDecrypt"},
                    HookSniper.Shape.of(null, "String", "String", "Callback"),
                    "miotBleDecrypt", PASS_THROUGH_HEX);
        }
        // 门锁专用的加密封装（只有大插件模块有）
        n += HookSniper.hook(lpparam.classLoader, GROUP, CL_CORE,
                new String[]{"encryptLockMessage"},
                HookSniper.Shape.of(null, "String", "Callback"),
                "encryptLockMessage", PASS_THROUGH_HEX);

        Log.d("门锁虚拟外设安装: " + n + " 个方法, 开关=" + (enabled() ? "开" : "关"));
        HookReport.ok(GROUP, CL_CORE, "虚拟外设应答挂载 " + n + " 处，开关=" + enabled());
    }

    /* ---------- 虚拟外设回调 ---------- */

    /** setNotify 一律成功：JS 的 _notifyState 只有 notifyOk 才允许写数据。*/
    private static final XC_MethodHook SET_NOTIFY_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                if (!isSimCall(param.args, param.thisObject)) return;
                Object cb = lastArg(param.args);
                if (cb == null) return;
                if (invoke(cb, Boolean.TRUE, Integer.valueOf(0))) {
                    param.setResult(null);
                    logOnce("setNotify", simKey(param.args, param.thisObject),
                            "假外设 setNotify → 成功");
                }
            } catch (Throwable t) {
                Log.w("假外设 setNotify 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 写入一律成功，并按 cmd 造一条应答帧广播回 JS。*/
    private static final XC_MethodHook WRITE_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                Object[] args = param.args;
                if (args == null || args.length < 6) return;
                if (!isSimCall(args, param.thisObject)) return;

                StringBuilder dump = new StringBuilder("假外设 write 入参");
                for (int i = 0; i < args.length; i++) {
                    dump.append(' ').append(i).append('=').append(args[i]);
                }
                logOnce("wargs", simKey(args, param.thisObject), dump.toString());

                String mac = macArg(args);
                if (mac == null && args[0] instanceof String) mac = (String) args[0];
                // 参数顺序各版本 SDK 有出入：直接扫全参数里的数据帧（纯 hex、长度偶数）。
                // 注意 Lumi 帧是 02xx… 开头，不是老米家锁的 f0，不能只看 f 打头。
                String hex = findFrameArg(args);
                if (hex == null && mac != null) hex = sLastFrame.get(normalizeMac(mac));
                Object cb = lastArg(args);
                List<String> replies = buildReplies(hex);

                if (cb == null || !invoke(cb, Boolean.TRUE, codeOk(param.method.getDeclaringClass().getClassLoader()))) {
                    Log.w("假外设 write: 回调 invoke 失败，放行原方法");
                    return;
                }
                param.setResult(null);
                logOnce("write:" + cmdOf(hex), simKey(args, param.thisObject),
                        "假外设 write 成功 cmd=" + cmdOf(hex) + " hex=" + hex);

                if (mac != null) {
                    for (String reply : replies) postReply(param.thisObject, mac, reply);
                }
            } catch (Throwable t) {
                Log.w("假外设 write 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** writeBlock(mac, hex, cb)：成功回调只有一个 int code，成功后广播协议应答。*/
    private static final XC_MethodHook WRITE_BLOCK_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                Object[] args = param.args;
                if (args == null || args.length < 3) return;
                if (!isSimCall(args, param.thisObject)) return;
                String mac = macArg(args);
                if (mac == null && args[0] instanceof String) mac = (String) args[0];
                String hex = findFrameArg(args);
                if (hex == null && mac != null) hex = sLastFrame.get(normalizeMac(mac));
                Object cb = lastArg(args);
                if (cb == null) return;
                logOnce("wblock:" + cmdOf(hex), simKey(args, param.thisObject),
                        "假外设 writeBlock 入参 mac=" + mac + " hex=" + hex);
                if (!invoke(cb, Integer.valueOf(0))) {
                    Log.w("假外设 writeBlock: 回调 invoke 失败，放行原方法");
                    return;
                }
                param.setResult(null);
                if (mac != null) {
                    for (String reply : buildReplies(hex)) postReply(param.thisObject, mac, reply);
                }
            } catch (Throwable t) {
                Log.w("假外设 writeBlock 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 加解密原样透传：把「数据参数」原样回给 JS（不是第一个 String，那个是 mac）。*/
    private static final XC_MethodHook PASS_THROUGH_HEX = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                if (!isSimCall(param.args, param.thisObject)) return;
                Object cb = lastArg(param.args);
                String payload = pickPayload(param.args);
                if (cb == null || payload == null) return;

                StringBuilder dump = new StringBuilder("假外设加解密 ")
                        .append(param.method.getName()).append(" 入参");
                for (int i = 0; i < param.args.length; i++) {
                    dump.append(' ').append(i).append('=').append(param.args[i]);
                }
                logOnce("crypt:" + param.method.getName(),
                        simKey(param.args, param.thisObject), dump.toString());

                String mac = macArg(param.args);
                if (mac != null) sLastFrame.put(normalizeMac(mac), payload);

                if (invoke(cb, Boolean.TRUE, payload)) {
                    param.setResult(null);
                }
            } catch (Throwable t) {
                Log.w("假外设加解密异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 连接成功 → 广播服务/特征值 ---------- */

    /**
     * 由 {@link BleConnectStub} 在「模拟设备假连接成功」后调用：
     * 广播服务与特征值发现事件，JS 的 BleManager 收到后才会执行 _notify()。
     */
    static void onSimConnected(Object module, Object[] args) {
        if (!enabled()) return;
        try {
            String mac = findMac(module, args);
            if (mac == null) {
                Log.w("假外设发现事件: 找不到模拟 mac，跳过");
                return;
            }
            Context ctx = reactContext(module);
            if (ctx == null) {
                Log.w("假外设发现事件: 拿不到 Context，跳过");
                return;
            }
            ClassLoader loader = module.getClass().getClassLoader();
            Handler main = new Handler(Looper.getMainLooper());
            main.post(() -> {
                // 逐族广播：0100 给小米锁，FF60 给 Lumi 锁（mcn01 等）。
                // 每族都先发服务、再发特征值，特征值发两遍（SDK 建表前的那一遍插件可能收不到）。
                for (String[] profile : DISCOVERY_PROFILES) {
                    String service = profile[0];
                    String[] chars = new String[profile.length - 1];
                    System.arraycopy(profile, 1, chars, 0, chars.length);

                    Intent svc = new Intent(ACTION_SERVICE_DISCOVERED);
                    svc.putExtra("emit_mac", mac);
                    svc.putExtra("emit_uuid", new String[]{service});
                    // 发现事件只走米家自己的本地总线（_m_j.rcf），RNEventReceiver 的第一个
                    // filter 就是注册在这条总线上的；mm8/androidx LBM 那条它根本没收。
                    boolean ok1 = sendRcf(ctx, loader, svc);

                    Intent chr = new Intent(ACTION_CHARACTERISTIC_DISCOVERED);
                    chr.putExtra("emit_mac", mac);
                    chr.putExtra("emit_serviceid", service);
                    chr.putExtra("emit_uuid", chars);
                    boolean ok2 = sendRcf(ctx, loader, chr);
                    // 再发一遍特征值：SDK 和插件各自订阅同一个事件，若插件监听先跑，
                    // 第一遍时 SDK 还没建好 service/characteristic 表，_notify() 会失败；
                    // 第二遍时 SDK 已经处理过同一个事件，_notify() 就能成功（已成功则 JS 自己跳过）。
                    sendRcf(ctx, loader, new Intent(chr));

                    Log.d("假外设发现事件 " + mac + " " + service
                            + " service=" + ok1 + " characteristic=" + ok2);
                }
            });
        } catch (Throwable t) {
            Log.w("假外设发现事件异常: " + HookUtil.shortMsg(t));
        }
    }

    /**
     * 把一条应答帧按「两个服务族」各广播一次：0100/0102 给小米锁，FF60/FF62 给 Lumi 锁。
     * 真外设的 notify 必须同时命中 (service, characteristic) 注册表
     * （BleCharacterChangedManager.CharacterChangedReceiver 按这两元组找监听者），
     * 发错族就等于没发，插件只会等到 5 秒超时（错误码 -2）。
     */
    private static void postReply(Object module, String mac, String replyHex) {
        Context ctx = reactContext(module);
        if (ctx == null) {
            Log.w("假外设应答: 拿不到 Context");
            return;
        }
        ClassLoader loader = module.getClass().getClassLoader();
        Handler main = new Handler(Looper.getMainLooper());
        main.post(() -> {
            for (String[] pair : new String[][]{
                    {UUID_SERVICE, UUID_NOTIFY},
                    {UUID_LUMI_SERVICE, UUID_LUMI_NOTIFY}}) {
                Intent it = new Intent(ACTION_CHARACTER_CHANGED);
                it.putExtra("emit_mac", mac);
                // 真外设的 character_changed 广播用 key_device_address 携带 mac，
                // RNEventReceiver 只认这个 key（取不到就一定丢事件），必须在网关层带上。
                it.putExtra("key_device_address", mac);
                it.putExtra("key_service_uuid", (java.io.Serializable) UUID.fromString(pair[0]));
                it.putExtra("key_character_uuid", (java.io.Serializable) UUID.fromString(pair[1]));
                it.putExtra("key_character_value", hexToBytes(replyHex));
                boolean ok = sendLocal(ctx, loader, it);
                // 真外设（wz0.onCharacteristicChanged）是「全局广播 + 本地广播」双发：
                // RNEventReceiver 的 character_changed 只走 Activity.registerReceiver 的全局广播，
                // 只发本地广播它一条都收不到（发现事件能成是因为 SDK JS 自己在 connect 后回填了）。
                boolean okSys = false;
                try {
                    ctx.sendBroadcast(new Intent(it));
                    okSys = true;
                } catch (Throwable t) {
                    Log.w("假外设应答 全局广播异常: " + HookUtil.shortMsg(t));
                }
                Log.d("假外设应答 " + mac + " frame=" + replyHex + " service=" + pair[0]
                        + " 广播=" + ok + " 全局=" + okSys);
            }
        });
    }

    /* ---------- 应答帧 ---------- */

    /**
     * 按发出的明文帧造应答（可以多条）。两条协议并存：
     * <ul>
     *   <li>老米家锁：{@code f0 cmd …} → {@code f1 cmd … + crc}；</li>
     *   <li>Lumi 锁（lumi.lock.mcn01 等）：主命令 01=系统 / 02=用户 / 03=日志 / 04=告警，
     *       应答主命令加 0x80（81/82/83/84），内容 = 子命令 + 状态码 00 + 数据。
     *       用户添加（子命令 01/13）还要补一条「用户 ID 变更上报」，页面靠它跳到
     *       「添加成功」——只回应答不推上报，页面会一直停在密码页。</li>
     * </ul>
     * 系统域命令故意不回应：页面读电量/锁状态的解析都对固定长度有依赖，
     * 拿空包体去解会算出 NaN；保持「不回」让它走原来的超时兜底，行为与 v323 之前一致。
     */
    private static List<String> buildReplies(String sendHex) {
        List<String> out = new java.util.ArrayList<>();
        if (sendHex == null) return out;
        String h = sendHex.trim();
        if (h.length() < 4 || (h.length() & 1) != 0 || !h.matches("[0-9A-Fa-f]+")) return out;
        h = h.toLowerCase(Locale.US);
        String mainCmd = h.substring(0, 2);
        String subCmd = h.substring(2, 4);

        if ("02".equals(mainCmd)) {
            // 用户域：子命令原样回显 + 状态 00（addPassword 的 send() 靠它 resolve）。
            out.add("82" + subCmd + "00");
            if ("01".equals(subCmd)) {
                // ADD_USER（老架构）：补推 0206「用户ID变更上报」，凭证类型照抄请求帧，
                // 指纹帧（typeByte 41）就报指纹、密码帧（42）就报密码。
                out.add(buildUserIdReportOld(h));
            } else if ("13".equals(subCmd)) {
                // ADD_USER_DM5（新架构）：补推 0215，凭证位与权限同样照抄请求帧。
                out.add(buildUserIdReportDm5(h));
            }
            return out;
        }
        String m30 = replyFor(h);
        if (m30 != null) out.add(m30);
        return out;
    }

    /**
     * Lumi「用户 ID 变更上报」（新增凭证后必须推，页面靠它跳成功页）。
     * 凭证类型不再写死成密码，而是照抄请求帧：
     * <ul>
     *   <li>老架构 {@code 02 01 组号 类型字节 …}（mcn01 等，键 {@code 0206}）：
     *       状态(2) 类型字节(2) 组(2) 凭证id(4,小端) + 时间(8,小端) + 编号(2,小端)；
     *       类型字节高 2 位=权限、低 3 位=凭证类型（41=指纹、42=密码）；</li>
     *   <li>新架构 {@code 02 13 组号 权限 凭证位 …}（BMCN05 等，键 {@code 0215}）：
     *       状态(2) 权限(2) 凭证位(2) 操作(2) 组(2) 凭证id(4,小端) + 时间(8) + 编号(2)。</li>
     * </ul>
     * 为什么必须照抄类型：{@code addCredentialToServer} 按 type 分桶把凭证塞进
     * passwordList / fingerprintList，指纹页的 {@code AddFingerprintSuccPage} 又只会在
     * fingerprintList 里按 id 找当前用户。类型报错会塞进密码桶，最后一页拿不到 this.user，
     * 点「完成」直接崩掉（页面纹丝不动）。
     */
    private static String buildUserIdReportOld(String sendHex) {
        int id = nextCredId();
        // 请求帧：02 01 组号 类型字节 …；照抄组号与类型字节。
        String group = hexAt(sendHex, 4, "01");
        String typeByte = hexAt(sendHex, 6, "42");
        return "02" + "06"
                + "00"          // status：成功
                + typeByte      // 高2位权限 + 低3位凭证类型（41 指纹 / 42 密码）
                + group         // groupId
                + swapBytes(fmt4(id)) // 凭证 id（小端 2 字节）
                + "00000000"    // timeInternal
                + fmt2(id & 0xff); // 凭证编号（小端 1 字节）
    }

    private static String buildUserIdReportDm5(String sendHex) {
        int id = nextCredId();
        // 请求帧：02 13 组号 权限 凭证位 …；照抄三项，插件解析出来就和真锁一致。
        String group = hexAt(sendHex, 4, "01");
        String userGroupType = hexAt(sendHex, 6, "01");
        String credentialBits = hexAt(sendHex, 8, "01");
        return "02" + "15"
                + "00"                    // status：成功
                + userGroupType           // userGroupType
                + credentialBits          // 凭证类型位（01 指纹 / 02 密码）
                + "00"                    // operateType：新增
                + group                   // groupId
                + swapBytes(fmt4(id))     // 凭证 id（小端）
                + "00000000"              // timeInternal
                + fmt2(id & 0xff);        // credentialNumber（小端）
    }

    /** 取 sendHex 里第 pos 个字节（两位 hex），取不到或不是 hex 就用兜底值。*/
    private static String hexAt(String hex, int pos, String fallback) {
        if (hex == null || hex.length() < pos + 2) return fallback;
        String s = hex.substring(pos, pos + 2);
        return s.matches("[0-9a-f]{2}") ? s : fallback;
    }

    private static int nextCredId() {
        return sUidSeq.getAndIncrement() & 0xffff;
    }

    private static String fmt4(int v) {
        return String.format(Locale.US, "%04x", v & 0xffff);
    }

    private static String fmt2(int v) {
        return String.format(Locale.US, "%02x", v & 0xff);
    }

    /** 4/8 位十六进制按字节倒序（大端 ↔ 小端）。*/
    private static String swapBytes(String hex) {
        StringBuilder sb = new StringBuilder(hex.length());
        for (int i = hex.length() - 2; i >= 0; i -= 2) sb.append(hex, i, i + 2);
        return sb.toString();
    }

    /** 发出去的帧是 {@code f0 + cmd + args + crc}；按 cmd 造 {@code f1 + cmd + args + crc}。*/
    private static String replyFor(String sendHex) {
        if (sendHex == null) return null;
        String h = sendHex.trim().toLowerCase(Locale.US);
        if (h.length() < 8 || !h.startsWith("f0")) return null;
        String cmd = h.substring(2, 4);
        String body;
        switch (cmd) {
            case "0b":
                // state 00 + doorState 00 + battery 64(100%) + workDays 012c + lockState 00
                // + usbState 40(锂电池在位) + lithiumBattery 64(100%) + lithiumDay 0064
                body = "00" + "00" + "64" + "012c" + "00" + "40" + "64" + "0064";
                break;
            case "03":
                // state 00 + uid(4 hex)
                body = "00" + String.format(Locale.US, "%04x", sUidSeq.getAndIncrement() & 0xffff);
                break;
            case "02":
                // 对时：只回成功状态
                body = "00";
                break;
            case "21": {
                // 自动升级：回 状态00 + 原样回显 method/status（getSendTxt 传的就是这两个字段）
                String args = h.substring(4, h.length() - 4);
                body = "00" + args;
                break;
            }
            default:
                return null;
        }
        String frame = "f1" + cmd + body;
        return frame + crc16(frame);
    }

    private static String cmdOf(String hex) {
        if (hex == null || hex.length() < 4) return "?";
        return hex.substring(2, 4).toLowerCase(Locale.US);
    }

    /** 从入参里找出 mac（XX:XX:XX:XX:XX:XX）。*/
    private static String macArg(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a instanceof String && ((String) a).matches("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")) {
                return (String) a;
            }
        }
        return null;
    }

    /** 从入参里找出数据帧：纯 hex、偶数长度、至少 3 字节（f0… 老协议、02… Lumi 协议都算）。*/
    private static String findFrameArg(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (!(a instanceof String)) continue;
            String s = ((String) a).trim();
            if (s.length() >= 6 && (s.length() & 1) == 0 && s.matches("[0-9A-Fa-f]+")) {
                return s;
            }
        }
        return null;
    }

    /**
     * 加解密方法的「数据参数」：native 签名是 {@code (mac, data, cb)} 或 {@code (data, cb)}，
     * 第一个 String 永远是 mac，不能当数据回给 JS（v316 的坑就在这里，JS 把 mac 当帧写出去）。
     */
    private static String pickPayload(Object[] args) {
        String frame = findFrameArg(args);
        if (frame != null) return frame;
        if (args == null || args.length == 0) return null;
        if (args.length >= 3 && args[args.length - 2] instanceof String) {
            return (String) args[args.length - 2];
        }
        if (args[0] instanceof String) return (String) args[0];
        return null;
    }

    /** 和 JS getCrc16 逐位一致的 CRC16。*/
    private static String crc16(String hex) {
        int res = 0xffff;
        for (int i = 0; i + 1 < hex.length(); i += 2) {
            int b;
            try {
                b = Integer.parseInt(hex.substring(i, i + 2), 16);
            } catch (NumberFormatException e) {
                return "0000";
            }
            res = CRC_TAB[(b ^ res) & 15] ^ (res >>> 4);
            res = CRC_TAB[((b >>> 4) ^ res) & 15] ^ (res >>> 4);
        }
        return String.format(Locale.US, "%04x", res & 0xffff);
    }

    private static byte[] hexToBytes(String hex) {
        if (hex == null) return new byte[0];
        String h = hex.trim();
        if ((h.length() & 1) != 0) h = h.substring(0, h.length() - 1);
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            try {
                out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
            } catch (NumberFormatException ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    /* ---------- 本地广播 ---------- */

    /**
     * 米家自带的本地广播总线：{@code _m_j.rcf.OooO0O0(Context)} 取单例，
     * {@code OooO0Oo(Intent)} 发事件。PluginRNActivity 的 RNEventReceiver 第一批 filter
     * （startscan / discoverservices / discovercharacteristics / devicestatuschanged ...）
     * 就是注册在这条总线上的，和 {@link #sendLocal} 用的 mm8（androidx LBM）不是同一条。
     */
    private static boolean sendRcf(Context ctx, ClassLoader loader, Intent intent) {
        try {
            Class<?> cls = Class.forName("_m_j.rcf", false, loader);
            Method get = cls.getDeclaredMethod("OooO0O0", Context.class);
            get.setAccessible(true);
            Object mgr = get.invoke(null, ctx);
            Method send = cls.getDeclaredMethod("OooO0Oo", Intent.class);
            send.setAccessible(true);
            send.invoke(mgr, intent);
            return true;
        } catch (Throwable t) {
            Log.w("假外设 rcf 广播失败: " + HookUtil.shortMsg(t));
            return sendLocal(ctx, loader, intent);
        }
    }

    /**
     * 和米家 native 模块同一路：{@code _m_j.mm8.OooO0O0(Context).OooO0Oo(Intent)}。
     * 反射失败时退化成普通 sendBroadcast（RNEventReceiver 若是全局注册也能收到）。
     */
    private static boolean sendLocal(Context ctx, ClassLoader loader, Intent intent) {
        try {
            Class<?> cls = Class.forName("_m_j.mm8", false, loader);
            Method get = cls.getDeclaredMethod("OooO0O0", Context.class);
            get.setAccessible(true);
            Object mgr = get.invoke(null, ctx);
            Method send = cls.getDeclaredMethod("OooO0Oo", Intent.class);
            send.setAccessible(true);
            send.invoke(mgr, intent);
            return true;
        } catch (Throwable ignored) {
            // 混淆名变了就退到标准 LocalBroadcastManager
        }
        for (String cl : new String[]{
                "androidx.localbroadcastmanager.content.LocalBroadcastManager",
                "android.support.v4.content.LocalBroadcastManager"}) {
            try {
                Class<?> cls = Class.forName(cl, false, loader);
                Object mgr = cls.getMethod("getInstance", Context.class).invoke(null, ctx);
                cls.getMethod("sendBroadcast", Intent.class).invoke(mgr, intent);
                return true;
            } catch (Throwable ignored) {
            }
        }
        try {
            ctx.sendBroadcast(intent);
            return true;
        } catch (Throwable t2) {
            Log.w("假外设广播失败: " + HookUtil.shortMsg(t2));
            return false;
        }
    }

    /**
     * native 成功回调的第二个参数：和 provider 一样用
     * {@code XmBluetoothManager$Code.toString(0)}，取不到就退回整数 0。
     */
    private static Object codeOk(ClassLoader loader) {
        try {
            Class<?> c = Class.forName("com.xiaomi.smarthome.bluetooth.XmBluetoothManager$Code", false, loader);
            Method m = c.getMethod("toString", int.class);
            Object v = m.invoke(null, 0);
            if (v != null) return v;
        } catch (Throwable ignored) {
        }
        return Integer.valueOf(0);
    }

    /* ---------- 识别模拟设备 ---------- */

    private static boolean isSimCall(Object[] args, Object module) {
        if (args != null) {
            for (Object a : args) {
                if (a instanceof String && isSimMac((String) a)) return true;
            }
        }
        return BleConnectStub.isSimModule(module);
    }

    private static String findMac(Object module, Object[] args) {
        if (args != null) {
            for (Object a : args) {
                if (a instanceof String && isSimMac((String) a)) return (String) a;
            }
        }
        String did = boundDid(module);
        if (did == null) return null;
        for (SimDevice d : ConfigRepository.current().devices) {
            if (d != null && d.enabled && did.equals(d.did) && d.mac != null && !d.mac.isEmpty()) {
                return d.mac;
            }
        }
        return null;
    }

    private static boolean isSimMac(String mac) {
        String norm = normalizeMac(mac);
        if (norm.isEmpty()) return false;
        for (SimDevice d : ConfigRepository.current().devices) {
            if (d == null || !d.enabled) continue;
            if (norm.equals(normalizeMac(d.mac))) return true;
        }
        return false;
    }

    private static String boundDid(Object module) {
        if (module == null) return null;
        try {
            String did = RnSpecHook.didOf(XposedHelpers.callMethod(module, "getDevice"));
            if (did != null) return did;
        } catch (Throwable ignored) {
        }
        for (String name : new String[]{"getDeviceStat", "getCurrentDevice"}) {
            try {
                String did = RnSpecHook.didOf(XposedHelpers.callMethod(module, name));
                if (did != null) return did;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Context reactContext(Object module) {
        try {
            Object ctx = XposedHelpers.callMethod(module, "getReactApplicationContext");
            if (ctx instanceof Context) return (Context) ctx;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String simKey(Object[] args, Object module) {
        if (args != null) {
            for (Object a : args) {
                if (a instanceof String && isSimMac((String) a)) return (String) a;
            }
        }
        String did = boundDid(module);
        return did != null ? did : "sim";
    }

    private static String normalizeMac(String mac) {
        if (mac == null) return "";
        StringBuilder sb = new StringBuilder(mac.length());
        for (int i = 0; i < mac.length(); i++) {
            char c = mac.charAt(i);
            if (c >= '0' && c <= '9') sb.append(c);
            else if (c >= 'a' && c <= 'f') sb.append(c);
            else if (c >= 'A' && c <= 'F') sb.append((char) (c + 32));
        }
        return sb.toString();
    }

    /* ---------- RN 回调 ---------- */

    private static Object lastArg(Object[] args) {
        return args == null || args.length == 0 ? null : args[args.length - 1];
    }

    private static boolean invoke(Object callback, Object... values) {
        if (callback == null) return false;
        try {
            Method m = callback.getClass().getMethod("invoke", Object[].class);
            m.setAccessible(true);
            m.invoke(callback, (Object) values);
            return true;
        } catch (Throwable t) {
            Log.w("假外设 invoke 失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    private static void logOnce(String api, String key, String msg) {
        String k = api + "|" + (key == null ? "" : normalizeMac(key));
        if (sLogged.add(k)) Log.d(msg);
    }

    /* ---------- 开关 ---------- */

    private static boolean enabled() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method m = sp.getMethod("get", String.class);
            Object v = m.invoke(null, "persist.mijia.lockble");
            return !"0".equals(v);
        } catch (Throwable t) {
            return true;
        }
    }
}
