/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-15 20:02:37 +08:00
 */
package com.mijia.devicesim.hook;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.mijia.devicesim.core.Mac;
import com.mijia.devicesim.core.ModuleFlags;
import com.mijia.devicesim.core.Reflect;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 *
 * <p><b>音箱类（BLE 插件）共通方案</b>——不是逐型号打补丁，而是四个统一出口：
 * <ol>
 *   <li>服务族统一：{@link #profilesFor(String)} 按 mac 选表，型号带 {@code wifispeaker}
 *       就走 {@link #SPEAKER_PROFILES}（FE95 + 001A/001B），门锁仍走 0100/FF60；</li>
 *   <li>connect 应答与发现事件统一：{@link BleConnectStub} 用同一张表生成
 *       {@code data.services}，本类用同一张表播 discoverservices / discovercharacteristics，
 *       两条路径口径永远一致；</li>
 *   <li>连接状态统一：{@link #needsConnectStatus(String)} 只看服务族里有没有 FE95，
 *       有则 {@link #sendConnectStatus} 先 false 再 true 补发 connect_status_changed
 *       （绕开 RNEventReceiver 的同状态去重），并「全局广播 + RNEventReceiver 直投」双发
 *       —— 实测同插件不同版本对隐式广播的接收行为不一致，双通道才不会复现「连接中…」；</li>
 *   <li>发现事件统一四通道：广播之外，{@link #emitConnectStatusToJs} 把
 *       {@code bluetoothConnectionStatusChanged} emit 给 JS，绕开广播栈与 receiver 门控；</li>
 *   <li>页面级事件兜底（关键）：插件自己的 {@code BLEManager} 是 JS 单例，
 *       {@code componentWillUnmount} 里会把 L1-L7 原生监听全 remove 掉，而
 *       {@code getInstance()} 不再走构造函数、也就不会重新 {@code _addListeners()}
 *       —— 同一个插件进程里第二次打开面板，原生事件全部无人接收，面板永远停在
 *       「连接中…」。因此 {@link #emitPageConnectEvents} 按插件页面订阅的事件名
 *       （{@code _out_bleManagerConnectStatusChange / _out_BLESpecReadyEvent /
 *       _out_bluetoothStatusChanged}）把状态补发给当前页，不依赖插件内部监听链；
 *   <li>payload 必须与插件枚举同型：{@code CONNECT_STATUS = {DISCONNECTED:0,
 *       CONNECTING:1, CONNECTED:2}}（bundle:104179），{@code ConnectCard.propTypes}
 *       是 {@code number}，所以 {@code connectState} 发 <b>2</b>，不是 {@code "CONNECTED"}；</li>
 *   <li>补发时机两条，都不靠延时：a) {@code RNEventReceiver} 每次收到本插件 BLE 事件后
 *       （此刻它刚把事件投进当前页 JS，页面订阅必然在）；b) RN 原生
 *       {@code Timing.deleteTimer} —— {@code BlePage} 的 500ms 定时器回调里
 *       {@code initBLEEvent()} 挂完订阅紧接 {@code clearTimeout}，这是页面订阅完成的
 *       确定性信号（{@link #installPageEventReplay}）。connect 时那一次直发只作幂等兜底，
 *       它一定早于页面订阅；</li>
 *   <li>投递上下文必须是当前页那一份：米家每开一次面板就新建 runtime /
 *       ReactContext / RNEventReceiver，模块手里那份 RAC 是旧的，直发会静默落进死上下文。
 *       这里照抄 {@code RNEventReceiver.onReceive} 的取法
 *       （{@code runtime.OooOoo.getCurrentReactContext()}，runtime 优先取 receiver 的
 *       weak ref、其次 {@code OooOo00.OooO0OO().OooO0O0()}，见
 *       {@link #currentReactContext}）；Timing 那条直接用 Timing 自己的 RAC，
 *       并用面板 intent 的 did 把事件限定在当前真正打开的音箱面板上；</li>
 *   <li>新增型号零改动：型号/插件包路径里带 {@code wifispeaker} 的模拟设备自动命中以上全部，
 *       不需要再加 if。</li>
 * </ol>
 */
public final class LockBleSimStub {

    private static final String GROUP = "lock-ble-sim";

    /** 大插件 RN 原生模块（门锁 :plugin0 走这条）。*/
    private static final String CL_CORE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTBluetoothModuleCore";
    /** 轻量插件（tiny）原生模块，接口同款。*/
    private static final String CL_TINY =
            "com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTBluetoothModuleTiny";

    /** RN 服务桥（云端 RPC 的总出口）：门锁验收页挂载时先问 getsettingv2 拿 SN。*/
    private static final String CL_SVC_CORE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTServiceModuleCore";
    private static final String CL_SVC_TINY =
            "com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTServiceModuleTiny";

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

    /**
     * 音箱插件（BlePage 的 BLEManager）的 spec 服务族：
     * {@code BLE_SPEC_SERVICE='0000FE95-...'}、{@code BLE_SPEC_CHARACTERS=['001A','001B']}
     * 写死在插件 bundle（main.bundle:104484 一带）里，{@code _checkBleSpec} 只认这一组：
     * 服务对上且两个特征值都发现，才把 {@code observable.bleSpecReady} 置 true
     * （否则播放器等控件一直禁用）。门锁的 0100 / FF60 两族对音箱没有任何意义。
     */
    private static final String UUID_SPEAKER_SERVICE = "0000FE95-0000-1000-8000-00805F9B34FB";
    private static final String UUID_SPEAKER_NOTIFY = "0000001A-0000-1000-8000-00805F9B34FB";
    private static final String UUID_SPEAKER_WRITE = "0000001B-0000-1000-8000-00805F9B34FB";

    /** 音箱只播这一族；用 128 位标准基址写全，isSameUUID 对 '001A' 缩写同样能对上。*/
    private static final String[][] SPEAKER_PROFILES = {
            {UUID_SPEAKER_SERVICE, UUID_SPEAKER_NOTIFY, UUID_SPEAKER_WRITE},
    };

    /**
     * 本进程内「假连接成功」过的音箱类 mac。页面级事件补发只看这张表：
     * 只有这批设备连着时才动 JS，真设备、门锁等其它类型永远不在表里。
     */
    private static final java.util.Set<String> sSpeakerConnected =
            java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /**
     * 音箱插件「页面级」事件名 —— 这不是原生事件，是插件 JS 里
     * {@code BleManager.EVENTS} 的字面值（main.bundle 里带 {@code _out_} 前缀），
     * 由 {@code BLEManager.observable} 的 setter 在 JS 内 emit，{@code BlePage.initBLEEvent}
     * 每次挂载都重新订阅。原生直发这几个名字，等于替插件把 setter 的活干了，
     * 因此不依赖插件内部 L1-L7 原生监听是否还活着。
     */
    private static final String EVT_PAGE_CONNECT_STATUS = "_out_bleManagerConnectStatusChange";
    private static final String EVT_PAGE_SPEC_READY = "_out_BLESpecReadyEvent";
    /** 页面 {@code subBleStatus} 订阅的开关事件；不发它，首帧会弹「手机蓝牙断开」对话框。*/
    private static final String EVT_PAGE_BLUETOOTH_STATUS = "_out_bluetoothStatusChanged";
    /**
     * v560：BLE-Spec 音箱页（随身蓝牙音箱 oh3s 这一族）的 Wi-Fi 连接态事件。
     *
     * <p>bundle 里 {@code BLE_EVENTS.BLESpecWiFiConnectStateChanged} 的字面值特意<b>不</b>带
     * {@code _out_} 下划线前缀（原样 {@code _outBLESpecWiFiConnectStateChanged}），照抄即可。
     * 页面 {@code BlePage} 只靠这条事件给 {@code wifiConnectState} 赋值，
     * 顶部 Wi-Fi 图标（{@code _renderIcon}）与 Wi-Fi 卡片标题都做
     * {@code wifiConnectState === WIFI_CONNECT_STATUS.CONNECTED} 严格比较 —— 不主动发这条，
     * 图标永远是「Wifi未连接」。payload 是数字枚举，不是字符串。
     */
    private static final String EVT_PAGE_WIFI_CONNECT_STATE = "_outBLESpecWiFiConnectStateChanged";
    /** {@code WIFI_CONNECT_STATUS = { DISCONNECTED: 1, CONNECTING: 2, CONNECTED: 3 }}。*/
    private static final int WIFI_STATE_CONNECTED = 3;
    /**
     * 页面 {@code connectState} 的取值 —— 是<b>数字</b>枚举，不是字符串。
     *
     * <p>bundle 里 BLEManager 模块（main.bundle:104179）原样写着：
     * <pre>
     * var CONNECT_STATUS = { DISCONNECTED: 0, CONNECTING: 1, CONNECTED: 2 };
     * exports.CONNECT_STATUS = CONNECT_STATUS;
     * </pre>
     * {@code BlePage} 初始 state 是 {@code CONNECT_STATUS.CONNECTING(=1)}，订阅回调直接
     * {@code setState({connectState: status})}；{@code ConnectCard.propTypes.connectState}
     * 是 {@code number.isRequired}，文案取自
     * {@code CONNECT_STATUS_STRINGS[CONNECT_STATUS.X]} 数组下标。
     * v533/v534 发的是字符串 {@code "CONNECTED"}，和任何数字都不相等，ConnectCard
     * 走进「非 CONNECTING」分支，永远显示「未连接 + 重试」—— 这就是面板一直不亮的原因。
     */
    private static final int CONNECT_STATE_DISCONNECTED = 0;
    private static final int CONNECT_STATE_CONNECTING = 1;
    private static final int CONNECT_STATE_CONNECTED = 2;

    /**
     * 给 {@link BleConnectStub} 用：connect 成功回调的 {@code data.services} 里要填的
     * 服务/特征值列表，和广播发现事件用同一张表，保证两条投递路径口径一致。
     * 按 mac 认设备型号：音箱走 FE95 族，门锁走 0100 / FF60。
     */
    static String[][] discoveryProfiles(String mac) {
        return profilesFor(mac);
    }

    private static String[][] profilesFor(String mac) {
        return isSpeaker(mac) ? SPEAKER_PROFILES : DISCOVERY_PROFILES;
    }

    private static SimDevice simDeviceForMac(String mac) {
        String norm = normalizeMac(mac);
        if (norm.isEmpty()) return null;
        for (SimDevice d : ConfigRepository.current().devices) {
            if (d != null && d.enabled && norm.equals(normalizeMac(d.mac))) return d;
        }
        return null;
    }

    /**
     * 音箱类判定（型号库新增音箱不用再改代码）：
     * <ol>
     *   <li>型号里带 {@code wifispeaker} —— m01a / m02a / lx06 / qh2p 等现有全部命中；</li>
     *   <li>型号没登记的新设备，只要 extra 里任何值写着 {@code wifispeaker}
     *       （插件包路径/备注之类）也算，判定只看<b>启用中的模拟设备</b>，不碰真实设备。</li>
     * </ol>
     */
    private static boolean isSpeaker(String mac) {
        SimDevice d = simDeviceForMac(mac);
        if (d == null) return false;
        if (d.model != null && d.model.toLowerCase(Locale.ROOT).contains("wifispeaker")) return true;
        if (d.extra != null) {
            for (String v : d.extra.values()) {
                if (v != null && v.toLowerCase(Locale.ROOT).contains("wifispeaker")) return true;
            }
        }
        return false;
    }

    /**
     * 是否要补发 {@code connect_status_changed}：判据只有一条 ——
     * 这个 mac 的发现服务族里有没有音箱族（FE95）。
     *
     * <p>之所以按服务族而不是再写一条型号判断：服务族决定插件走哪套 spec 通道，
     * 凡是吃 FE95 的插件，其「已连接」状态都只由那条原生广播驱动；以后新增音箱
     * 只要落进 {@link #SPEAKER_PROFILES}，连接状态就自动补上，不会漏。
     */
    private static boolean needsConnectStatus(String mac) {
        for (String[] p : profilesFor(mac)) {
            if (UUID_SPEAKER_SERVICE.equalsIgnoreCase(p[0])) return true;
        }
        return false;
    }

    /** 本地广播 action（RNEventReceiver 转成 bluetooth.* 事件）。*/
    private static final String ACTION_SERVICE_DISCOVERED = "discoverservices_callback";
    private static final String ACTION_CHARACTERISTIC_DISCOVERED = "discovercharacteristics_callback";
    private static final String ACTION_CHARACTER_CHANGED = "com.xiaomi.smarthome.bluetooth.character_changed";
    /**
     * 连接状态广播 action。RNEventReceiver 的第二个 filter（Activity.registerReceiver，
     * 全局广播）监听它，extras 只认 {@code key_device_address}(String mac) 与
     * {@code key_connect_status}(int，0x10=已连接)，转成 RN 事件
     * {@code bluetoothConnectionStatusChanged_36621}（payload: mac / isConnected）。
     * 插件 BLEManager 只有收到这条 true 才把 observable.connectStatus 置 CONNECTED ——
     * 面板上的「连接中…」横幅（ConnectCard）就是看这个值。
     */
    private static final String ACTION_CONNECT_STATUS_CHANGED =
            "com.xiaomi.smarthome.bluetooth.connect_status_changed";
    private static final int CONNECT_STATUS_CONNECTED = 0x10;

    /** 门锁插件 CRC16 查表（与 JS crctab16 完全一致）。*/
    private static final int[] CRC_TAB = {
            0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
            0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400
    };

    private static volatile boolean sInstalled;

    /** 应答里回给 JS 的 uid 计数（两位数起步，和真锁差不多）。*/
    private static final AtomicInteger sUidSeq = new AtomicInteger(1);

    /* ---------- 「门锁验收 (n/7)」舌位上报驱动 ---------- */

    /** 挂载时 08 应答里的初始舌位：jiao=1、xie=1（0x44）。
     *  页面 start(-1) 要求「斜舌+方舌都伸出」才允许进入第 1 步。*/
    private static final String GUIDE_INITIAL_STATUS = "44";

    /** 读设备信息回的 1 字节内容（hex）：SN 解析拿不到 SN 就返回空，正好。*/
    private static final String DEVICE_INFO_HEX = "00";

    /**
     * 7 步验收的舌位字节序列（每两个 hex = 一个 bit 域：jiao/fang/xie/reverse）。
     * 与 FastGuidePage 的状态机一一对应：
     * <pre>
     * 0x04 xie          → 第 1 步（斜舌伸出）自动过
     * 0x05 xie+reverse  → 第 2 步「下一步」的点按闸门（checkLocked 要 reverse）
     * 0x40 jiao         → 第 3 步（方舌缩回）自动过
     * 0x10 fang         → 第 4 步（方舌伸出）自动过
     * 0x04 / 0x40       → 第 5 步（斜舌再伸出 + 缩回）两段闸门
     * 0x04 / 0x44       → 第 6 步（关门后才认钥匙插入，触发 2A 检测）
     * </pre>
     */
    private static final String[] GUIDE_STATUS_SEQ = {"04", "05", "40", "10", "04", "40", "04", "44"};
    /** 序列里需要「用户点下一步」之后才能推的那一步（0x40，第 3 步入口）。*/
    private static final int GUIDE_NEXT_TAP_INDEX = 2;
    /** 两次上报的最小间隔：页面每个定时器 tick（1s）推进一格。*/
    private static final long GUIDE_EMIT_GAP_MS = 1000L;

    private static final int PHASE_OFF = 0;
    private static final int PHASE_AWAIT_START = 1;
    private static final int PHASE_RUN = 2;
    private static final int PHASE_DONE = 3;

    private static final Object GUIDE_LOCK = new Object();
    private static volatile int sGuidePhase = PHASE_OFF;
    private static int sGuideCursor;
    private static boolean sNextTapSeen;
    /** 本次挂载后是否点过「已开门」勾选：勾选和主按钮同屏，错误页的「重试」也落在主按钮带里，
     *  所以主按钮带必须先见到勾选才认，避免把错误页重试误当「开始」。*/
    private static boolean sCheckboxSeen;
    private static long sLastEmitAt;
    private static volatile Object sGuideModule;
    private static volatile String sGuideMac;

    /** 每个 mac 最近一次「加密前的明文帧」：JS 的 encryptMessage(frame) → writeWithoutResponse(hex)
     *  之间帧在 native 入参里可能被挪位，用它兜底找 cmd。*/
    private static final ConcurrentHashMap<String, String> sLastFrame = new ConcurrentHashMap<>();

    private static final Set<String> sLogged = ConcurrentHashMap.newKeySet();

    /** 当前插件页的 RNEventReceiver（mm8 不通时的直接投递目标），字段按类型在 Activity 上找。*/
    private static volatile BroadcastReceiver sRnReceiver;
    /**
     * v502：找 RNEventReceiver 时命中的 Activity 只留弱引用。
     * 原来直接存 Activity，页面销毁后整棵 View 树还挂在静态字段上，要等下一次
     * currentRnReceiver() 才被清掉 —— 中间这段时间就是一次真实的 Activity 泄漏。
     */
    private static volatile java.lang.ref.WeakReference<Activity> sRnReceiverCtx;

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
            // discoverServices(mac, uuids)：SDK 去「找服务」。假设备没有射频，直接按请求
            // 回服务发现广播，并掐掉真 native 调用（真调用只会等蓝牙栈超时）。
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"discoverServices"},
                    HookSniper.Shape.of(null, "String", "ReadableArray"),
                    "discoverServices", DISCOVER_SERVICES_STUB);
            // discoverCharacteristics(mac, uuids, serviceUUID)：SDK 去「找特征值」。
            // 这是页面 BleConnectManager 收齐 4 个特征值的唯一入口：它收到服务发现后
            // 调 startDiscoverCharacteristics(FF62,FF61,FF64,FF63)，native 必须把
            // 「特征值已发现」按广播回给 JS，否则 bluetoothDiscoverSucceededCount
            // 永远到不了 4，页面一直停在「未连接 / 请尽量靠近门锁」。
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"discoverCharacteristics"},
                    HookSniper.Shape.of(null, "String", "ReadableArray", "String"),
                    "discoverCharacteristics", DISCOVER_CHAR_STUB);
            // toggleLockXiaoMiBLE(uuid, cmd, timeout, cb)：长按开锁走安全芯片指令，
            // 假锁没有芯片，native 一定超时 → JS Promise reject → 页面弹「解锁失败」。
            // 直接回 cb(true, true)，让 Promise resolve。
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"toggleLockXiaoMiBLE"},
                    HookSniper.Shape.of(null, "String", "int", "int", "Callback"),
                    "toggleLockXiaoMiBLE", TOGGLE_LOCK_OK);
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

        // 「门锁验收」页挂载第一句就是 getLockSN → 云端 getsettingv2；
        // 假设备云端查无此锁，这个 RPC 会一直不回调，await 永远停在原地，
        // 后面的 setLockWorkMode / 订阅一个都发不出来（v325 现场：整段挂载零写入）。
        // 只拦「settings 里要 sn」的那一条，其余 RPC 原样放行。
        for (String cls : new String[]{CL_SVC_CORE, CL_SVC_TINY}) {
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"callSmartHomeAPI"},
                    HookSniper.Shape.of(null, "String", "String", "Callback"),
                    "callSmartHomeAPI", RPC_SN_STUB);
        }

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
                if (Reflect.invoke(cb, Boolean.TRUE, Integer.valueOf(0))) {
                    param.setResult(null);
                    // 参数顺序 (mac, enable, serviceId, charId, cb)：把 charId 打出来。
                    // BleConnectManager 只有在「特征值收齐 > 3 个」后才会对 FF64（OTA notify）
                    // 也开 notify；SDK 自己的握手只开 FF62。日志里出现 FF64 就说明管理器确实
                    // 走到了 discoverSucceeded，红口白牙，不用再猜。
                    String svcId = param.args.length > 2 ? String.valueOf(param.args[2]) : "?";
                    String charId = param.args.length > 3 ? String.valueOf(param.args[3]) : "?";
                    // key 必须同时带 service 和 characteristic，否则 FF62/FF61/FF64/FF63
                    // 四条 setNotify 都会折叠成同一行，看不出管理器到底开没开 FF64。
                    logOnce("setNotify:" + svcId + ":" + charId, simKey(param.args, param.thisObject),
                            "假外设 setNotify char=" + charId + " svc=" + svcId
                                    + " enable=" + param.args[1] + " → 成功");
                }
            } catch (Throwable t) {
                Log.w("假外设 setNotify 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 假设备「服务发现」：不碰蓝牙栈，直接按 SDK 请求的 uuid 回服务发现广播。*/
    private static final XC_MethodHook DISCOVER_SERVICES_STUB = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                Object[] args = param.args;
                if (args == null || args.length < 2) return;
                if (!(args[0] instanceof String) || !isSimMac((String) args[0])) return;
                String mac = (String) args[0];
                String[] services = strings(args[1]);
                Context ctx = reactContext(param.thisObject);
                if (ctx == null) return;
                ClassLoader loader = param.method.getDeclaringClass().getClassLoader();
                for (String service : services) {
                    sendDiscovery(ctx, loader, serviceIntent(mac, service));
                }
                param.setResult(null);
                logOnce("discoverServices", mac,
                        "假外设 discoverServices mac=" + mac + " 服务=" + join(services) + " → 已回广播");
            } catch (Throwable t) {
                Log.w("假外设 discoverServices 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 假设备「特征值发现」：把请求的特征值原样回广播，BleConnectManager 才会累计到 4。*/
    private static final XC_MethodHook DISCOVER_CHAR_STUB = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                Object[] args = param.args;
                if (args == null || args.length < 3) return;
                if (!(args[0] instanceof String) || !isSimMac((String) args[0])) return;
                String mac = (String) args[0];
                String[] chars = strings(args[1]);
                String service = args[2] instanceof String ? (String) args[2] : "";
                Context ctx = reactContext(param.thisObject);
                if (ctx == null) return;
                ClassLoader loader = param.method.getDeclaringClass().getClassLoader();
                sendDiscovery(ctx, loader, characteristicIntent(mac, service, chars));
                param.setResult(null);
                logOnce("discoverCharacteristics:" + service, mac,
                        "假外设 discoverCharacteristics mac=" + mac + " svc=" + service
                                + " 特征值=" + join(chars) + " → 已回广播");
            } catch (Throwable t) {
                Log.w("假外设 discoverCharacteristics 异常: " + HookUtil.shortMsg(t));
            }
        }
    };


    /**
     * 长按开锁：{@code toggleLockXiaoMiBLE(uuid, cmd, timeout, cb)} 走安全芯片，
     * 假锁没芯片，原方法只会等到超时 → JS reject → 「解锁失败」。
     * 直接回 {@code cb(true, true)}，Promise resolve 后页面正常弹「解锁成功」。
     * <p>成功后按 cmd 主动推 0115 锁状态：0 开锁 → 06（verificationPassed，
     * 页面显示「已开锁 / 请下压把手开门」），1 关锁 → 05（doorLocked，
     * 「已关门 / 安全守护中」）。这是设备侧状态上报，和真锁开门后上报一致，
     * 不依赖任何定时器；页面下次重读 0107 时仍会回到 05，保持「关门」的现实语义。</p>
     */
    private static final XC_MethodHook TOGGLE_LOCK_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                if (!isSimCall(param.args, param.thisObject)) return;
                Object cb = lastArg(param.args);
                if (cb == null || !Reflect.invoke(cb, Boolean.TRUE, Boolean.TRUE)) {
                    Log.w("假外设 toggleLock: 回调 invoke 失败，放行原方法");
                    return;
                }
                param.setResult(null);
                String mac = findMac(param.thisObject, param.args);
                boolean unlock = !(param.args[1] instanceof Integer)
                        || ((Integer) param.args[1]).intValue() == 0;
                logOnce("toggleLock", simKey(param.args, param.thisObject),
                        "假外设 toggleLock mac=" + mac + " cmd=" + param.args[1]
                                + " timeout=" + param.args[2] + " → 成功");
                if (mac != null) {
                    // 06 = verificationPassed（已开锁）；05 = doorLocked（已关门）
                    postReply(param.thisObject, mac, unlock ? "811506" : "811505");
                }
            } catch (Throwable t) {
                Log.w("假外设 toggleLock 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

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

                if (cb == null || !Reflect.invoke(cb, Boolean.TRUE, codeOk(param.method.getDeclaringClass().getClassLoader()))) {
                    Log.w("假外设 write: 回调 invoke 失败，放行原方法");
                    return;
                }
                param.setResult(null);
                logOnce("write:" + cmdOf(hex), simKey(args, param.thisObject),
                        "假外设 write 成功 cmd=" + cmdOf(hex) + " hex=" + hex);

                if (mac != null) {
                    for (String reply : replies) postReply(param.thisObject, mac, reply);
                    noteWrite(param.thisObject, mac, hex);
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
                if (!Reflect.invoke(cb, Integer.valueOf(0))) {
                    Log.w("假外设 writeBlock: 回调 invoke 失败，放行原方法");
                    return;
                }
                param.setResult(null);
                if (mac != null) {
                    for (String reply : buildReplies(hex)) postReply(param.thisObject, mac, reply);
                    noteWrite(param.thisObject, mac, hex);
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

                if (Reflect.invoke(cb, Boolean.TRUE, payload)) {
                    param.setResult(null);
                }
            } catch (Throwable t) {
                Log.w("假外设加解密异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 云端 RPC：getsettingv2(sn) 本地应答 ---------- */

    /**
     * {@code MIOTService.callSmartHomeAPI("/v2/device/getsettingv2", {"did":…,"settings":["sn"]}, cb)}：
     * 模拟设备在云端不存在，真实 RPC 会挂着不回调；这里直接回「成功、设置是空对象」，
     * 让 {@code getLockSN} 走「云端没 SN → 继续读设备信息」的分支。
     * 其余 path / 真实设备一律放行。
     */
    private static final XC_MethodHook RPC_SN_STUB = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                Object[] args = param.args;
                if (args == null || args.length < 3) return;
                String path = args[0] instanceof String ? (String) args[0] : "";
                String params = args[1] instanceof String ? (String) args[1] : "";
                Object cb = args[2];
                if (cb == null || !path.contains("getsettingv2")) return;
                if (!params.contains("\"sn\"")) return;
                if (!BleConnectStub.isSimModule(param.thisObject) && !isSimCall(args, param.thisObject)) return;
                if (!Reflect.invoke(cb, Boolean.TRUE, "{\"code\":0,\"result\":{\"settings\":{}}}")) {
                    Log.w("假设备 RPC: 回调 invoke 失败，放行原方法");
                    return;
                }
                param.setResult(null);
                logOnce("rpc:getsettingv2", simKey(args, param.thisObject),
                        "假设备 getsettingv2(sn) → 本地空设置");
            } catch (Throwable t) {
                Log.w("假设备 RPC 异常: " + HookUtil.shortMsg(t));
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
            installRnDiagnostics(loader, ctx);
            Handler main = new Handler(Looper.getMainLooper());
            main.post(() -> {
                // 记下这台音箱已假连接：页面级事件补发（Timing.deleteTimer 回调）只在
                // 这张表非空时才动 JS，避免发到无关面板。
                if (needsConnectStatus(mac)) sSpeakerConnected.add(normalizeMac(mac));
                // 逐族广播：按型号挑服务族 —— 音箱走 FE95/001A/001B，
                // 门锁走 0100（小米锁）/ FF60（Lumi 锁）。
                // 每族都先发服务、再发特征值，特征值发两遍（SDK 建表前的那一遍插件可能收不到）。
                String[][] profiles = profilesFor(mac);
                for (String[] profile : profiles) {
                    String service = profile[0];
                    String[] chars = new String[profile.length - 1];
                    System.arraycopy(profile, 1, chars, 0, chars.length);

                    // 发现事件必须走 mm8（LocalBroadcastManager）：PluginRNActivity 注册
                    // RNEventReceiver 时是 mm8.OooO0O0(ctx).OooO0OO(receiver, filter)，
                    // filter 里才有 discoverservices_callback / discovercharacteristics_callback
                    // 这两个 action；rcf 那条总线上没有接收者，发过去等于扔进黑洞。
                    // 且必须用 CommonApplication 这个 Context 去取 mm8（和系统自己
                    // 在 PluginRNActivity.OooOOo 里发发现事件的方式一致），否则拿到的是
                    // 另一份实例，广播没有接收者。见 sendDiscovery。
                    Intent svcIntent = serviceIntent(mac, service);
                    boolean ok1 = sendDiscovery(ctx, loader, svcIntent);

                    Intent chrIntent = characteristicIntent(mac, service, chars);
                    boolean ok2 = sendDiscovery(ctx, loader, chrIntent);
                    // 再发一遍特征值：SDK 和插件各自订阅同一个事件，若插件监听先跑，
                    // 第一遍时 SDK 还没建好 service/characteristic 表，_notify() 会失败；
                    // 第二遍时 SDK 已经处理过同一个事件，_notify() 就能成功（已成功则 JS 自己跳过）。
                    sendDiscovery(ctx, loader, characteristicIntent(mac, service, chars));

                    logOnce("discovery-sent", mac + ":" + service,
                            "假外设发现事件 " + mac + " " + service
                                    + " service=" + ok1 + " characteristic=" + ok2);
                }

                // 「连接中…」横幅只认 connectStatus，而 connectStatus 只由 RN 事件
                // bluetoothConnectionStatusChanged(true) 驱动；该事件来自原生广播
                // connect_status_changed —— 本层 connect 是假应答，真外设那条广播
                // 永远不会来，必须替它补上。
                // 先 false 再 true：RNEventReceiver 对「同一 mac + 同一状态」的去重
                // （isInvalidConnectStatusChanged）会吞掉重复的 true，页面重进/
                // 重复 connect 时只发 true 就会一直停在「连接中…」。
                // v526：要不要补由服务族决定（needsConnectStatus），不写死型号，
                // 音箱类（FE95）自动获得这条修复。
                if (needsConnectStatus(mac)) {
                    boolean okf = sendConnectStatus(ctx, mac, false);
                    boolean okt = sendConnectStatus(ctx, mac, true);
                    // v527：第三条通道 —— 直接按 RNEventReceiver 的 emit 契约把事件塞给
                    // RCTDeviceEventEmitter。原生广播和 receiver 直投都被插件版本挑三拣四
                    // （v96 面板在冷启动后仍然「连接中…」，同代码的 v98 却正常），
                    // 只有这条完全绕开广播栈与 receiver 门控（OooOo0o() / 去重），
                    // 事件名从 RNEventReceiver.BLUETOOTHCONNECTIONSTATUSCHANGED 反射取，
                    // 插件升级换了后缀也跟得上。
                    boolean jsf = emitConnectStatusToJs(module, mac, false);
                    boolean jst = emitConnectStatusToJs(module, mac, true);
                    // v533 第五条通道：插件页面自己的订阅名直发，且必须发到「当前页」的
                    // ReactContext。v530 用本模块自己的 RAC 发过，emit 不报错但面板毫无反应
                    // —— 米家每次打开插件面板会新建 ReactContext / RNEventReceiver
                    // （日志里 recv=@xxx 每次都换），模块手上那份 RAC 是旧的，事件落在死上下文里。
                    // 这里走 RNEventReceiver.onReceive 同一条链路取当前页上下文
                    // （OooOo00.OooO0OO() → ReactInstanceManager.getCurrentReactContext()），
                    // 插件自己的监听链健在时只是同值重复 setState（幂等），链断了这是唯一活路。
                    int pcs = emitPageConnectEvents(module, mac, "connect");
                    logOnce("connect-status", mac, "假外设连接状态 " + mac
                            + " → 已连接 广播=" + okt + "（前置断开=" + okf + "）"
                            + " JS事件=" + jst + "（前置断开=" + jsf + "）"
                            + " 页面事件=" + pcs + "条");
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
                if (ok || okSys) {
                    // 每条应答都拼一次字符串 + 写一次 LSPosed 日志（带锁写文件）太贵；
                    // 同一台锁同一服务族只留首条，链路断了（两条广播都没发出去）照常每次都报。
                    logOnce("reply:" + pair[0], mac, "假外设应答 " + mac + " frame=" + replyHex
                            + " service=" + pair[0] + " 广播=" + ok + " 全局=" + okSys);
                } else {
                    Log.w("假外设应答全丢 " + mac + " frame=" + replyHex + " service=" + pair[0]);
                }
            }
        });
    }

    /* ---------- 「门锁验收」舌位上报驱动 ---------- */

    /**
     * RN 桥上的两条现成脉搏（由 {@link RnBridgeProbe} 转发，不额外加任何定时器）：
     * <ul>
     *   <li>{@code JSTimers.callTimers}：JS 运行时每个定时器/动画帧都会走到这里，
     *       验收页倒计时就是 1Hz 的 setTimeout，天然一拍一格；</li>
     *   <li>{@code RCTEventEmitter.receiveTouches}：用户每次触摸都会经过这里，
     *       用 pageY 分辨底部大按钮（开始 / 下一步）和勾选框。</li>
     * </ul>
     * 只驱动「验收页自己发了 setLockWorkMode(true)」之后的状态，其它页面一律不碰。
     */
    static void onBridgeEvent(String module, String method, Object payload) {
        if (sGuidePhase == PHASE_OFF) return;
        try {
            if ("JSTimers".equals(module)) {
                onGuideHeartbeat();
                return;
            }
            if ("RCTEventEmitter".equals(module) && "receiveTouches".equals(method)) {
                onGuideTouches(payload);
            }
        } catch (Throwable t) {
            Log.w("门锁验收事件异常: " + HookUtil.shortMsg(t));
        }
    }

    /** 模块每次写帧都过一眼：0129 01 = 验收页进入安装模式，0129 00 = 退出。*/
    private static void noteWrite(Object module, String mac, String hex) {
        if (hex == null) return;
        String h = hex.toLowerCase(Locale.US);
        if (!h.startsWith("0129") || h.length() < 6) return;
        boolean install = "01".equals(h.substring(4, 6));
        synchronized (GUIDE_LOCK) {
            if (install) {
                sGuideModule = module;
                sGuideMac = mac;
                sGuidePhase = PHASE_AWAIT_START;
                sGuideCursor = 0;
                sNextTapSeen = false;
                sCheckboxSeen = false;
                sLastEmitAt = 0;
                Log.d("门锁验收: 挂载完成（0129 01），等待「开始」");
            } else if (sGuidePhase != PHASE_OFF) {
                sGuidePhase = PHASE_OFF;
                Log.d("门锁验收: 已退出安装模式（0129 00）");
            }
        }
    }

    /** 定时器脉搏：按节拍把下一条舌位上报推给页面，一次一格。*/
    private static void onGuideHeartbeat() {
        if (sGuidePhase != PHASE_RUN) return;
        long now = SystemClock.uptimeMillis();
        if (now - sLastEmitAt < GUIDE_EMIT_GAP_MS) return;

        Object module;
        String mac;
        String status;
        synchronized (GUIDE_LOCK) {
            if (sGuidePhase != PHASE_RUN) return;
            if (sGuideCursor >= GUIDE_STATUS_SEQ.length) {
                sGuidePhase = PHASE_DONE;
                return;
            }
            if (now - sLastEmitAt < GUIDE_EMIT_GAP_MS) return;
            // 第 3 步要先等用户点「下一步」，否则页面还在第 2 步的检查点。
            if (sGuideCursor == GUIDE_NEXT_TAP_INDEX && !sNextTapSeen) return;
            status = GUIDE_STATUS_SEQ[sGuideCursor];
            sGuideCursor++;
            sLastEmitAt = now;
            module = sGuideModule;
            mac = sGuideMac;
        }
        if (module == null || mac == null) return;
        postReply(module, mac, "0109" + status + "00");
        Log.d("门锁验收: 注入舌位上报 0109" + status + "（第 " + sGuideCursor + "/" + GUIDE_STATUS_SEQ.length + " 拍）");
    }

    /** 触摸：勾选带只记「已开门」，主按钮带必须在勾选之后才认（开始 / 下一步）。*/
    private static void onGuideTouches(Object payload) {
        int phase = sGuidePhase;
        if (phase != PHASE_AWAIT_START && phase != PHASE_RUN) return;
        if (payload == null) return;
        try {
            // 两种形态都兜：NativeArray 的官方读口（getString/getArray）优先，
            // toArrayList 在部分 RN 版本上不可用，只做后备。
            String ev = null;
            Object touches = null;
            try {
                ev = (String) XposedHelpers.callMethod(payload, "getString", 0);
                touches = XposedHelpers.callMethod(payload, "getArray", 1);
            } catch (Throwable ignored) {
            }
            if (touches == null) {
                Object raw = XposedHelpers.callMethod(payload, "toArrayList");
                if (raw instanceof List) {
                    List<?> list = (List<?>) raw;
                    if (list.size() >= 2) {
                        if (ev == null) ev = String.valueOf(list.get(0));
                        touches = list.get(1);
                    }
                }
            }
            if (!"topTouchEnd".equals(ev)) return;
            if (touches == null) {
                Log.d("门锁验收: 触摸负载取不到触点列表");
                return;
            }

            double maxY = -1;
            if (touches instanceof List) {
                for (Object o : (List<?>) touches) {
                    if (!(o instanceof Map)) continue;
                    Object y = ((Map<?, ?>) o).get("pageY");
                    if (y instanceof Number) maxY = Math.max(maxY, ((Number) y).doubleValue());
                }
            } else {
                // NativeArray：size() + getMap(i)
                int n = ((Number) XposedHelpers.callMethod(touches, "size")).intValue();
                for (int i = 0; i < n; i++) {
                    Object m;
                    try {
                        m = XposedHelpers.callMethod(touches, "getMap", i);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (m == null) continue;
                    try {
                        if (Boolean.FALSE.equals(XposedHelpers.callMethod(m, "hasKey", "pageY"))) continue;
                        Object y = XposedHelpers.callMethod(m, "getDouble", "pageY");
                        if (y instanceof Number) maxY = Math.max(maxY, ((Number) y).doubleValue());
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (maxY < 0) {
                Log.d("门锁验收: 触摸负载里没有 pageY");
                return;
            }
            // pageY 单位是 dp。竖屏 817dp 上分三段：
            // 「已开门」勾选约 0.86H；「开始 / 下一步」按钮中心约 0.93H；
            // 错误页「重试」也在约 0.93H（和主按钮同高，光看坐标分不开）。
            // 所以主按钮带必须「先见到勾选」才认，否则就是错误页重试或误触。
            double checkLow = 0.82 * screenHeightDp();
            double checkHigh = 0.90 * screenHeightDp();
            double low = 0.915 * screenHeightDp();
            double high = 0.955 * screenHeightDp();
            Log.d(String.format(Locale.US,
                    "门锁验收: 触摸 pageY=%.1f 勾选带=[%.1f,%.1f] 主按钮带=[%.1f,%.1f] 阶段=%d 勾选=%b",
                    maxY, checkLow, checkHigh, low, high, sGuidePhase, sCheckboxSeen));
            if (maxY >= checkLow && maxY <= checkHigh) {
                synchronized (GUIDE_LOCK) {
                    sCheckboxSeen = true;
                }
                Log.d("门锁验收: 勾选「已开门」已记录");
                return;
            }
            if (maxY < low || maxY > high) return;
            if (!sCheckboxSeen) {
                Log.d("门锁验收: 主按钮带未勾选先到，按错误页「重试」/误触处理，不启动");
                return;
            }

            synchronized (GUIDE_LOCK) {
                if (sGuidePhase == PHASE_AWAIT_START) {
                    sGuidePhase = PHASE_RUN;
                    sGuideCursor = 0;
                    sNextTapSeen = false;
                    sLastEmitAt = SystemClock.uptimeMillis();
                    Log.d("门锁验收: 收到「开始」，开始推进 7 步");
                } else if (sGuidePhase == PHASE_RUN
                        && sGuideCursor >= GUIDE_NEXT_TAP_INDEX && !sNextTapSeen) {
                    sNextTapSeen = true;
                    sLastEmitAt = SystemClock.uptimeMillis();
                    Log.d("门锁验收: 收到「下一步」");
                }
            }
        } catch (Throwable t) {
            Log.w("门锁验收触摸解析异常: " + HookUtil.shortMsg(t));
        }
    }

    private static double screenHeightDp() {
        try {
            android.util.DisplayMetrics dm = Resources.getSystem().getDisplayMetrics();
            if (dm.density > 0) return dm.heightPixels / (double) dm.density;
        } catch (Throwable ignored) {
        }
        return 800d;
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
     * 系统域只回三条「门锁验收」挂载链必需的：08（读舌位）、29（工作模式）、2A（钥匙插入检测）。
     * 其余系统命令维持不回，交给页面自己的超时兜底，不改变其它页面的既有行为。
     * 日志域只回 0A（读设备信息），按长包协议：先回长度通告 83，再回单包数据 3F。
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

        if ("01".equals(mainCmd)) {
            // 系统域：验收页 componentDidMount 里 await 的三条，缺一条挂载链就断。
            if ("08".equals(subCmd)) {
                // 读锁舌状态：状态 00 + 舌位字节（见 GUIDE_STATUS_*）。
                out.add("8108" + "00" + GUIDE_INITIAL_STATUS);
            } else if ("07".equals(subCmd)) {
                // 读锁信息（首页 onBleConnected 第一条就是它）：parseLockInfo 从第 4 个字节
                // 起按 7 个两位十六进制读 lockStatus/battery/doubleVerification/alertStatus/
                // unassignedUserNum/triangleTongueEnable/handleDirection。
                // lockStatus=05 → doorLocked_longPressOpen；没有这条应答，页面状态区会一直停在
                // lockStatus='bluetoothConnecting'，被 matchStatu 映射成「未连接 / 请尽量靠近门锁」。
                // battery=64 即 100%，避免首页弹低电量卡片。
                out.add("8107" + "00" + "05" + "64" + "00" + "00" + "00" + "00" + "00");
                // 真锁在状态变化后会主动推 8115 锁状态上报；订阅回调
                // （subscribeLockStatusChange）按 msgReply.substring(4,6) 取锁状态位，
                // 所以这里紧跟一条 8115 05，让 SUBSCRIBE_LOCK_STATUS 和 READ_LOCK_INFO 一致。
                out.add("8115" + "05");
            } else if ("15".equals(subCmd)) {
                // 若哪天 SDK 真的写出 0115 订阅请求，也按同一格式回状态。
                out.add("8115" + "05");
            } else if ("29".equals(subCmd)) {
                // setLockWorkMode(true/false)：页面只判状态位。
                out.add("8129" + "00");
            } else if ("2a".equals(subCmd)) {
                // getKeyInsert：状态 00 + 「钥匙已插入/已上提」01，第 5 步靠它对下一关。
                out.add("812a" + "00" + "01");
            }
            return out;
        }

        if ("03".equals(mainCmd) && "0a".equals(subCmd)) {
            // 读设备信息（READ_DEVICE_INFO）走长包：先回长度通告，再回一个末包。
            // 长度字段按字节倒序解析再 ×2，回 "0100" 即 1 字节 → 2 个 hex 字符。
            out.add("830a" + "00" + "0100");
            out.add("3f" + "0a" + "ff" + DEVICE_INFO_HEX);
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
     * 米家自带的另一条本地总线：{@code _m_j.rcf.OooO0O0(Context)} 取单例，
     * {@code OooO0Oo(Intent)} 发事件。只作 {@link #sendLocal} 失败时的兜底——
     * RNEventReceiver 的 filter 是注册在 mm8 上的，这条线上没有它的接收者。
     */
    private static volatile ClassLoader sRcfLoader;
    private static volatile Class<?> sRcfCls;
    private static volatile Method sRcfGet;
    private static volatile Method sRcfSend;

    private static boolean sendRcf(Context ctx, ClassLoader loader, Intent intent) {
        try {
            // 混淆名每帧都在用：Class.forName + getDeclaredMethod 只该做一次，别每条应答都扫一遍。
            if (sRcfCls == null || sRcfLoader != loader) {
                Class<?> cls = Class.forName("_m_j.rcf", false, loader);
                Method get = cls.getDeclaredMethod("OooO0O0", Context.class);
                Method send = cls.getDeclaredMethod("OooO0Oo", Intent.class);
                get.setAccessible(true);
                send.setAccessible(true);
                sRcfGet = get;
                sRcfSend = send;
                sRcfCls = cls;
                sRcfLoader = loader;
            }
            Object mgr = sRcfGet.invoke(null, ctx);
            sRcfSend.invoke(mgr, intent);
            return true;
        } catch (Throwable t) {
            Log.w("假外设 rcf 广播失败: " + HookUtil.shortMsg(t));
            return sendLocal(ctx, loader, intent);
        }
    }

    /**
     * 和米家 native 模块同一路：{@code <本地总线>.OooO0O0(Context).OooO0Oo(Intent)}。
     * 总线混淆名随版本变（623 叫 mm8、703 叫 bp8），由 {@link #resolveMm8} 按方法签名挑；
     * 这条线上才有 RNEventReceiver 的发现事件 filter，androidx LBM 兜底等于扔进黑洞。
     */
    private static volatile ClassLoader sMm8Loader;
    private static volatile boolean sMm8Checked;
    private static volatile Method sMm8Get;
    private static volatile Method sMm8Send;

    /**
     * 解析一次 {@code _m_j.mm8} 的入口。以前每条广播都 Class.forName + 扫两遍 getDeclaredMethods，
     * 而 sendLocal 是每条假外设应答的必经之路。
     */
    private static boolean resolveMm8(ClassLoader loader) {
        if (sMm8Checked && sMm8Loader == loader) return sMm8Get != null && sMm8Send != null;
        synchronized (LockBleSimStub.class) {
            if (sMm8Checked && sMm8Loader == loader) return sMm8Get != null && sMm8Send != null;
            try {
                // 本进程内「本地广播总线」的混淆名每个版本都会变：
                // 11.10.623 叫 _m_j.mm8，11.10.703 改成了 _m_j.bp8（内部包的是
                // androidx LocalBroadcastManager，按 Application Context 取单例）。
                // PluginRNActivity 注册 RNEventReceiver 的发现事件 filter 就挂在这条总线上，
                // 名字对不上时广播直接进黑洞（日志只有「已发出」，JS 一条都收不到）。
                // v522：不能「类名撞上就收」。11.10.703 的 dex 里 _m_j.mm8 这个类壳还在，
                // 但方法全被抽走（apkanalyzer 只有类名没有方法体），Class.forName 成功、
                // findMethod 全空，结果整条链降级成 RNEventReceiver 直投，真正的
                // LocalBroadcastManager 单例 _m_j.bp8 一次都没被试过。
                // 改成逐个候选「先验方法签名，验不过就继续下一个」。
                Class<?> cls = null;
                Method get = null;
                Method send = null;
                for (String name : new String[]{"_m_j.mm8", "_m_j.bp8"}) {
                    Class<?> cand;
                    try {
                        cand = Class.forName(name, false, loader);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    // 混淆名在个别版本/不同 dex 里撞名，getDeclaredMethod 会直接 NoSuchMethod。
                    // 改成按「方法名 + 参数个数」扫；取单例必须是静态的，
                    // 发事件（OooO0Oo）是实例方法 —— 早先这里按 static 过滤，
                    // 导致 send 永远找不到、整条总线形同虚设，只能降级直投。
                    Method g = findStaticMethod(cand, "OooO0O0", 1);
                    Method s = findMethod(cand, "OooO0Oo", 1);
                    if (g == null || s == null || java.lang.reflect.Modifier.isStatic(s.getModifiers())) {
                        logOnce("mm8-skip:" + name, "x",
                                "事件总线候选无 OooO0O0(Context)/OooO0Oo(Intent)，跳过: " + name);
                        continue;
                    }
                    cls = cand;
                    get = g;
                    send = s;
                    break;
                }
                if (cls == null) throw new ClassNotFoundException("无可用本地广播总线");
                logOnce("mm8-class", cls.getName(), "发现事件总线: " + cls.getName());
                get.setAccessible(true);
                send.setAccessible(true);
                sMm8Get = get;
                sMm8Send = send;
            } catch (Throwable t) {
                sMm8Get = null;
                sMm8Send = null;
                logOnce("mm8-resolve:" + HookUtil.shortMsg(t), "x", "mm8 解析失败 " + HookUtil.shortMsg(t));
            }
            sMm8Loader = loader;
            sMm8Checked = true;   // 失败也记住：别每帧重扫一遍方法表
            return sMm8Get != null && sMm8Send != null;
        }
    }

    private static boolean tryMm8(Context ctx, ClassLoader loader, Intent intent) {
        try {
            if (!resolveMm8(loader)) {
                logOnce("sendLocal:mm8-nomethod:" + intent.getAction(), "x",
                        "sendLocal mm8 无 OooO0O0/OooO0Oo ctx=" + shortCtx(ctx));
                return false;
            }
            Method get = sMm8Get;
            Method send = sMm8Send;
            Object mgr = get.invoke(null, ctx);
            Object ret = send.invoke(mgr, intent);
            // 米家这份是 androidx LocalBroadcastManager 的拷贝，sendBroadcast 返回
            // 「本次有没有接收者命中」。返回 false 说明这条 intent 在这条总线上没人要，
            // 不能再当作发送成功把后续兜底通道堵死（v521 前就是这么静默丢事件的）。
            if (ret instanceof Boolean && !((Boolean) ret)) {
                logOnce("sendLocal:mm8-nomatch:" + intent.getAction(), "x",
                        "sendLocal 本地总线无接收者 action=" + intent.getAction()
                                + " mgr@" + System.identityHashCode(mgr) + " ctx=" + shortCtx(ctx));
                return false;
            }
            logOnce("sendLocal:mm8:" + intent.getAction(), "x",
                    "sendLocal 走本地总线 mgr@" + System.identityHashCode(mgr)
                            + " ctx=" + shortCtx(ctx) + " action=" + intent.getAction());
            return true;
        } catch (Throwable t) {
            // 混淆名变了就退到标准 LocalBroadcastManager；把原因打出来，别再无声降级
            logOnce("sendLocal:mm8-fail:" + intent.getAction(), "x",
                    "sendLocal mm8 失败 " + HookUtil.shortMsg(t) + " ctx=" + shortCtx(ctx));
        }
        return false;
    }

    /**
     * 直接投递给当前插件页的 {@code RNEventReceiver}（mm8 混淆名不可用时唯一确定性的通道）：
     * 从 ActivityThread 顶层 Activity 的字段里找到 RNEventReceiver，按真实 receiver 的
     * onReceive(context, intent) 调用 —— 和 mm8 内部派发做的事完全一样，只是绕开混淆总线。
     */
    private static boolean sendViaReceiver(Context appCtx, Intent intent) {
        BroadcastReceiver receiver = currentRnReceiver();
        if (receiver == null) {
            logOnce("direct:none:" + intent.getAction(), "x",
                    "sendViaReceiver 没找到 RNEventReceiver action=" + intent.getAction());
            return false;
        }
        final BroadcastReceiver r = receiver;
        final Context ctx = appCtx;
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                r.onReceive(ctx, new Intent(intent));
                logOnce("direct:" + intent.getAction(), "x",
                        "sendViaReceiver 直接投递 action=" + intent.getAction()
                                + " receiver=" + r.getClass().getName());
            } catch (Throwable t) {
                Log.w("假外设直接投递失败: " + HookUtil.shortMsg(t));
            }
        });
        return true;
    }

    /** 顶层 Activity 字段里的 RNEventReceiver（字段名混淆，按类型找）。*/
    private static BroadcastReceiver currentRnReceiver() {
        java.lang.ref.WeakReference<Activity> ctxRef = sRnReceiverCtx;
        Activity cachedCtx = ctxRef == null ? null : ctxRef.get();
        if (sRnReceiver != null && cachedCtx != null && !cachedCtx.isFinishing()
                && !cachedCtx.isDestroyed()) {
            return sRnReceiver;
        }
        sRnReceiver = null;
        sRnReceiverCtx = null;
        try {
            // PrivateApi：要枚举当前进程里还活着的页面，只能读 ActivityThread.mActivities；
            // 模块是 Xposed 环境，本来就在用非公开接口，这里是「拿宿主页面」的最小代价。
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            java.lang.reflect.Field f = at.getDeclaredField("mActivities");
            f.setAccessible(true);
            Object map = f.get(thread);
            if (!(map instanceof Map)) return null;
            for (Object rec : ((Map<?, ?>) map).values()) {
                if (rec == null) continue;
                Object act;
                try {
                    java.lang.reflect.Field af = rec.getClass().getDeclaredField("activity");
                    af.setAccessible(true);
                    act = af.get(rec);
                } catch (Throwable t) {
                    continue;
                }
                if (!(act instanceof Activity)) continue;
                Activity a = (Activity) act;
                if (a.isFinishing()) continue;
                for (java.lang.reflect.Field rf : a.getClass().getDeclaredFields()) {
                    if (!rf.getType().getName().endsWith("RNEventReceiver")) continue;
                    rf.setAccessible(true);
                    Object rr = rf.get(a);
                    if (rr instanceof BroadcastReceiver) {
                        sRnReceiver = (BroadcastReceiver) rr;
                        sRnReceiverCtx = new java.lang.ref.WeakReference<Activity>(a);
                        return sRnReceiver;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 和米家 native 模块同一路：{@code _m_j.mm8.OooO0O0(Context).OooO0Oo(Intent)}。
     * RNEventReceiver 的服务/特征值发现 filter 就注册在这条总线上，发现事件必须走这里。
     * 反射失败时退化成普通 sendBroadcast。
     */
    private static boolean sendLocal(Context ctx, ClassLoader loader, Intent intent) {
        if (tryMm8(ctx, loader, intent)) return true;
        for (String cl : new String[]{
                "androidx.localbroadcastmanager.content.LocalBroadcastManager",
                "android.support.v4.content.LocalBroadcastManager"}) {
            try {
                Class<?> cls = Class.forName(cl, false, loader);
                Object mgr = cls.getMethod("getInstance", Context.class).invoke(null, ctx);
                cls.getMethod("sendBroadcast", Intent.class).invoke(mgr, intent);
                logOnce("sendLocal:lbm:" + intent.getAction(), "x",
                        "sendLocal 走 " + cl + " mgr@" + System.identityHashCode(mgr)
                                + " ctx=" + shortCtx(ctx) + " action=" + intent.getAction());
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

    /** 按名字+参数个数找方法（无视具体混淆签名）；只有一个候选才用，避免误伤重载。*/
    private static Method findMethod(Class<?> cls, String name, int argc) {
        Method hit = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != argc) continue;
            if (hit != null) return null; // 有重载就不猜
            hit = m;
        }
        return hit;
    }

    /** 只认静态方法：取单例入口必须 static（{@code OooO0O0(Context)}），否则不能 null 接收者调用。*/
    private static Method findStaticMethod(Class<?> cls, String name, int argc) {
        Method hit = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != argc) continue;
            if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
            if (hit != null) return null;
            hit = m;
        }
        return hit;
    }


    /** 服务发现广播：{@code emit_mac + emit_uuid=[service]}。*/
    private static Intent serviceIntent(String mac, String service) {
        Intent it = new Intent(ACTION_SERVICE_DISCOVERED);
        it.putExtra("emit_mac", mac);
        it.putExtra("emit_uuid", new String[]{service});
        return it;
    }

    /** 特征值发现广播：{@code emit_mac + emit_serviceid + emit_uuid=chars}。*/
    private static Intent characteristicIntent(String mac, String service, String[] chars) {
        Intent it = new Intent(ACTION_CHARACTERISTIC_DISCOVERED);
        it.putExtra("emit_mac", mac);
        it.putExtra("emit_serviceid", service);
        it.putExtra("emit_uuid", chars);
        return it;
    }

    /** RN 的 ReadableArray（String 数组）→ String[]；拿不到就回空数组。*/
    private static String[] strings(Object arr) {
        if (arr == null) return new String[0];
        try {
            int n = (Integer) XposedHelpers.callMethod(arr, "size");
            String[] out = new String[n];
            for (int i = 0; i < n; i++) {
                Object v = XposedHelpers.callMethod(arr, "getString", i);
                out[i] = v == null ? "" : String.valueOf(v);
            }
            return out;
        } catch (Throwable t) {
            Log.w("假外设读 ReadableArray 失败: " + HookUtil.shortMsg(t));
            return new String[0];
        }
    }

    private static String join(String[] arr) {
        if (arr == null || arr.length == 0) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(arr[i]);
        }
        return sb.append(']').toString();
    }

    /** 日志用的 Context 简写：类名 + hash，够分清「Application / plugin0 / 别的包装」。*/
    private static String shortCtx(Context ctx) {
        if (ctx == null) return "null";
        String n = ctx.getClass().getName();
        int dot = n.lastIndexOf('.');
        return (dot < 0 ? n : n.substring(dot + 1)) + "@" + System.identityHashCode(ctx);
    }

    /**
     * 发服务/特征值发现事件：必须用「CommonApplication」这个 Context 去取 mm8。
     *
     * <p>现场坐实（c11.txt 43de3c 的 PluginRNActivity.OooOOo）：
     * 系统自己发发现事件时是
     * {@code mm8.OooO0O0(CommonApplication).OooO0Oo(intent)}，
     * 用的是 Application 级 Context；用 ReactApplicationContext（插件进程自己的
     * ContextWrapper）去取 mm8，拿到的是另一份实例/另一份 LocalBroadcastManager，
     * 广播发出去没有任何接收者 —— logcat 里只有我们「已发出」的日志，
     * RNEventReceiver 一条 discoverservices_callback 都收不到。
     *
     * <p>所以顺序：Application 级 mm8 → 当前 Context 的 mm8 → rcf。
     */
    private static boolean sendDiscovery(Context ctx, ClassLoader loader, Intent intent) {
        // 1) 进程级 Application（CommonApplication）——RNEventReceiver 就是挂在它那份
        //    LocalBroadcastManager 上。plugin0 进程里 ymh 不一定会被插件 loader 看到，
        //    所以先从 ReactContext.getApplicationContext() 拿，失败再反射 ymh。
        Context app = null;
        try {
            app = ctx != null ? ctx.getApplicationContext() : null;
        } catch (Throwable ignored) {
        }
        if (app == null) app = appContext(loader);

        // 2) 严格走本地总线（发现事件只在这条总线上有接收者）
        if (app != null && app != ctx && tryMm8(app, loader, intent)) {
            logOnce("discovery:route", "mm8-app", "发现事件出口: 本地总线（Application Context）");
            return true;
        }
        if (ctx != null && tryMm8(ctx, loader, intent)) {
            logOnce("discovery:route", "mm8-ctx", "发现事件出口: 本地总线（当前 Context）");
            return true;
        }

        // 3) mm8 混淆名拿不到（v355 现场：NoSuchMethod）：直接把 intent 交给插件页的
        //    RNEventReceiver.onReceive，等效于 mm8 内部派发，但不受混淆名影响。
        if (sendViaReceiver(app != null ? app : ctx, intent)) {
            logOnce("discovery:route", "direct", "发现事件出口: RNEventReceiver 直投");
            return true;
        }

        // 4) 老兜底：rcf / LBM / 系统广播
        boolean ok = sendRcf(ctx, loader, intent);
        logOnce("discovery:route", "rcf", "发现事件出口: rcf=" + ok);
        return ok;
    }

    /**
     * 第三条通道：直接给 JS 发 {@code bluetoothConnectionStatusChanged}。
     *
     * <p>RNEventReceiver 的 emit 契约（plugin0 字节码 line 1492-1558）：
     * <pre>
     * map = Arguments.createMap()
     * map.putString("eventName", &lt;BLUETOOTHCONNECTIONSTATUSCHANGED&gt;)
     * map.putString("mac", mac)          // 先 putString 再判去重，去重前已写好
     * map.putBoolean("isConnected", z)
     * reactContext.getJSModule(RCTDeviceEventEmitter.class).emit(&lt;event&gt;, map)
     * </pre>
     * 中间隔着一道门控（{@code OooOOOO.OooOo0o()} 或全局 {@code OooOo00.OooO0oO()}，
     * 为 false 直接 return）和一层同状态去重（{@code isInvalidConnectStatusChanged}）。
     * 这里照抄最终 emit，不经过 receiver，插件任何版本都能收到。
     *
     * <p>事件名反射 {@code RNEventReceiver.BLUETOOTHCONNECTIONSTATUSCHANGED} 静态常量，
     * 插件换版本改了后缀也跟着走；反射不到才退回 703 的实测值。
     */
    private static boolean emitConnectStatusToJs(Object module, String mac, boolean connected) {
        try {
            ClassLoader loader = module.getClass().getClassLoader();
            @SuppressWarnings("unchecked")
            Class<? extends Object> emitterCls = (Class<? extends Object>) Class.forName(
                    "com.facebook.react.modules.core.DeviceEventManagerModule$RCTDeviceEventEmitter",
                    false, loader);
            Object rac = currentReactContext(loader, module);
            if (rac == null) {
                logOnce("jsemit:no-rac", mac, "JS 事件直发跳过: 当前 ReactContext 为 null");
                return false;
            }
            Object emitter = XposedHelpers.callMethod(rac, "getJSModule", emitterCls);
            if (emitter == null) return false;
            Class<?> argsCls = Class.forName("com.facebook.react.bridge.Arguments", false, loader);
            Object map = XposedHelpers.callStaticMethod(argsCls, "createMap");
            String event = connectStatusEventName(loader);
            XposedHelpers.callMethod(map, "putString", "eventName", event);
            XposedHelpers.callMethod(map, "putString", "mac", mac);
            XposedHelpers.callMethod(map, "putBoolean", "isConnected", connected);
            XposedHelpers.callMethod(emitter, "emit", event, map);
            logOnce("jsemit:" + (connected ? "on" : "off"), mac + (connected ? "on" : "off"),
                    "JS 事件直发 " + mac + " → " + (connected ? "已连接" : "断开")
                            + " event=" + event + " ctx=@" + Integer.toHexString(System.identityHashCode(rac))
                            + " thread=" + Thread.currentThread().getName());
            return true;
        } catch (Throwable t) {
            Log.w("JS 事件直发失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    /** 插件版本对应的连接状态事件名：优先读 RNEventReceiver 的静态常量。*/
    private static String connectStatusEventName(ClassLoader loader) {
        try {
            Class<?> c = Class.forName(
                    "com.xiaomi.smarthome.framework.plugin.rn.RNEventReceiver", false, loader);
            java.lang.reflect.Field f = c.getField("BLUETOOTHCONNECTIONSTATUSCHANGED");
            Object v = f.get(null);
            if (v instanceof String && !((String) v).isEmpty()) return (String) v;
        } catch (Throwable ignored) {
        }
        return "bluetoothConnectionStatusChanged_36621";
    }

    /**
     * 取「当前页」的 ReactContext —— 米家自己发 RN 事件用的就是这一份。
     *
     * <p>{@code RNEventReceiver.onReceive} 字节码（classes11.dex @0x000a-0x0036）：
     * <pre>
     * OooOOOO runtime = this.OooO0OO(WeakReference).get();
     * if (runtime == null) runtime = OooOo00.OooO0OO().OooO0O0();   // 单例 → 当前 runtime
     * ReactInstanceManager rim = runtime.OooOoo;                     // 字段，不是方法
     * ReactContext rac = rim.getCurrentReactContext();
     * </pre>
     * 注意 {@code getCurrentReactContext()} 在 <b>ReactInstanceManager</b> 上，
     * {@code OooOOOO} 只是持有它的 runtime 包装（老代码直接在 OooOOOO 上调，直接
     * NoSuchMethodError）。米家每次打开插件面板都会新建 runtime / ReactContext /
     * RNEventReceiver（现场日志 recv=@xxx 每次都换），模块实例手上那份 RAC 是旧的，
     * 用它 emit 不抛错但 JS 侧一个人也收不到（v530/v532 直发无效就是这么来的）。
     *
     * <p>传入 receiver 时优先用 receiver 自己的 weak ref（它就是当前页那份）；
     * 传入原生模块时走 OooOo00 单例拿当前 runtime。都拿不到才退回模块 RAC。
     */
    private static Object currentReactContext(ClassLoader loader, Object moduleOrReceiver) {
        Class<?> runtimeCls;
        try {
            runtimeCls = Class.forName(
                    "com.xiaomi.smarthome.framework.plugin.rn.OooOOOO", false, loader);
        } catch (Throwable t) {
            runtimeCls = null;
        }
        if (runtimeCls != null) {
            Object runtime = null;
            if (runtimeCls.isInstance(moduleOrReceiver)) {
                runtime = moduleOrReceiver;
            } else {
                // 只有 RNEventReceiver 才带 OooO0OO(WeakReference<runtime>)；原生模块没有这个字段。
                // 每步单独 try —— v534 就是在这里抛 NoSuchFieldError 被整段 catch 吞掉，
                // 直接退回了模块自己的旧 RAC，单例那条路根本没走到。
                try {
                    Object ref = XposedHelpers.getObjectField(moduleOrReceiver, "OooO0OO");
                    if (ref instanceof java.lang.ref.Reference) {
                        Object r = ((java.lang.ref.Reference<?>) ref).get();
                        if (runtimeCls.isInstance(r)) runtime = r;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (runtime == null) {
                try {
                    Class<?> mgrCls = Class.forName(
                            "com.xiaomi.smarthome.framework.plugin.rn.OooOo00", false, loader);
                    Object mgr = XposedHelpers.callStaticMethod(mgrCls, "OooO0OO");
                    if (mgr != null) {
                        Object r = XposedHelpers.callMethod(mgr, "OooO0O0");
                        if (runtimeCls.isInstance(r)) runtime = r;
                    }
                } catch (Throwable t) {
                    logOnce("rac:cur", "-", "取当前 runtime 失败，退回模块 RAC: " + HookUtil.shortMsg(t));
                }
            }
            if (runtime != null) {
                try {
                    Object rim = XposedHelpers.getObjectField(runtime, "OooOoo");
                    if (rim != null) {
                        Object rac = XposedHelpers.callMethod(rim, "getCurrentReactContext");
                        if (rac != null) return rac;
                    }
                } catch (Throwable t) {
                    logOnce("rac:cur", "-", "取当前 ReactContext 失败，退回模块 RAC: " + HookUtil.shortMsg(t));
                }
            }
        }
        if (moduleOrReceiver == null) return null;
        try {
            return XposedHelpers.callMethod(moduleOrReceiver, "getReactApplicationContext");
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 页面级事件兜底：按插件页面订阅的事件名，把「已连接 + spec 就绪 + 蓝牙开启」
     * 直接发到<b>当前页</b>的 ReactContext。
     *
     * <p>为什么需要：音箱插件（m01a 1599222 / m02a 1609886 同一套代码）里
     * {@code BLEManager} 是 JS 模块级单例（{@code getInstance()} 只在
     * {@code INSTANCE === null} 时 new），{@code BlePage.componentWillUnmount} 会调
     * {@code destroy()} → {@code _removeListeners()} 把 L1-L7（原生蓝牙事件 → 页面事件的
     * 翻译层）全部 remove，并把 {@code BLE_EVENTS} 下所有名字 {@code removeAllListeners}；
     * 同进程第二次打开面板，{@code getInstance()} 直接返回旧实例、构造函数不再跑，
     * {@code _addListeners()} 不重挂。于是 connect 成功、原生事件也发了，页面上却没有
     * 监听者，{@code connectState} 永远停在初始值 {@code CONNECTING} → 「连接中…」。
     *
     * <p>页面自己的订阅（{@code BlePage.initBLEEvent} 里的 {@code BLEManager.sub()}）
     * 每次挂载都新建，一定在。所以这里直接按它们订阅的名字发：
     * {@code _out_bleManagerConnectStatusChange=2}（数字枚举 CONNECTED，见
     * {@link #CONNECT_STATE_CONNECTED}）、
     * {@code _out_BLESpecReadyEvent=true}（页面收到后才会 {@code subProps}）、
     * {@code _out_bluetoothStatusChanged=true}（否则首帧弹蓝牙断开对话框）。
     * 插件内部链路健在时只是同值重复 setState（幂等）。
     *
     * @return 成功发出的条数
     */
    private static int emitPageConnectEvents(Object moduleOrReceiver, String mac, String reason) {
        if (moduleOrReceiver == null) return 0;
        ClassLoader loader = moduleOrReceiver.getClass().getClassLoader();
        Object rac = currentReactContext(loader, moduleOrReceiver);
        int ok = emitPageConnectEventsTo(loader, rac, mac, reason);
        return ok;
    }

    /** 已经拿到 ReactContext（Timing 回调、receiver 直投）时直接往这份上下文发。*/
    private static int emitPageConnectEventsTo(Object rac, String mac, String reason) {
        if (rac == null) return 0;
        return emitPageConnectEventsTo(rac.getClass().getClassLoader(), rac, mac, reason);
    }

    private static int emitPageConnectEventsTo(ClassLoader loader, Object rac, String mac, String reason) {
        if (rac == null) return 0;
        int ok = 0;
        if (emitPageEvent(loader, rac, EVT_PAGE_CONNECT_STATUS, Integer.valueOf(CONNECT_STATE_CONNECTED))) ok++;
        if (emitPageEvent(loader, rac, EVT_PAGE_SPEC_READY, Boolean.TRUE)) ok++;
        if (emitPageEvent(loader, rac, EVT_PAGE_BLUETOOTH_STATUS, Boolean.TRUE)) ok++;
        logOnce("pageevt:" + reason, mac + ":" + reason,
                "JS 页面事件直发(" + reason + ") " + mac + " → " + ok + "/3"
                        + " ctx=@" + Integer.toHexString(System.identityHashCode(rac))
                        + " thread=" + Thread.currentThread().getName());
        return ok;
    }

    private static boolean emitPageEvent(ClassLoader loader, Object rac, String event, Object payload) {
        if (rac == null) return false;
        try {
            @SuppressWarnings("unchecked")
            Class<? extends Object> emitterCls = (Class<? extends Object>) Class.forName(
                    "com.facebook.react.modules.core.DeviceEventManagerModule$RCTDeviceEventEmitter",
                    false, loader);
            Object emitter = XposedHelpers.callMethod(rac, "getJSModule", emitterCls);
            if (emitter == null) return false;
            XposedHelpers.callMethod(emitter, "emit", event, payload);
            return true;
        } catch (Throwable t) {
            Log.w("JS 页面事件直发失败 [" + event + "]: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    /**
     * 音箱连接状态广播：RNEventReceiver 的 connect_status_changed 注册在
     * Activity 的全局 receiver 上（第二个 filter），不走本地总线。
     * 米家自己派发时是 {@code of1.o00O0O(intent)} → Application.sendBroadcast，
     * 这里照抄同一条路；extras 见 {@link #ACTION_CONNECT_STATUS_CHANGED}。
     *
     * <p>v525：全局广播这一路并不可靠 —— 只发 sendBroadcast 时音箱 mini 能好，
     * 同插件的 1.0.98（m02a）面板却一直「连接中…」，说明这条隐式广播不一定送到
     * 运行期注册的 receiver。改成「全局广播 + RNEventReceiver 直投」双发：
     * 两条都带同样的 extras，RNEventReceiver 内部对同一 mac 同一状态会去重，
     * 先到的那条生效、后到的直接返回，不会重复 emit。
     */
    private static boolean sendConnectStatus(Context ctx, String mac, boolean connected) {
        try {
            Intent it = new Intent(ACTION_CONNECT_STATUS_CHANGED);
            it.putExtra("key_device_address", mac);
            it.putExtra("key_connect_status", connected ? CONNECT_STATUS_CONNECTED : 0);
            Context app = ctx != null ? ctx.getApplicationContext() : null;
            Context target = app != null ? app : ctx;
            boolean broadcast = false;
            try {
                target.sendBroadcast(it);
                broadcast = true;
            } catch (Throwable t) {
                Log.w("假外设连接状态广播失败: " + HookUtil.shortMsg(t));
            }
            boolean direct = sendViaReceiver(target, it);
            logOnce("connect-status-route:" + (connected ? "on" : "off"),
                    mac + (connected ? "on" : "off"),
                    "连接状态投递 " + mac + " → " + (connected ? "已连接" : "断开")
                            + " 广播=" + broadcast + " 直投=" + direct);
            return broadcast || direct;
        } catch (Throwable t) {
            Log.w("假外设连接状态广播异常: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    /**
     * 取米家的 Application 单例：{@code L_m_j/ymh;.OooO0o0:Lcom/xiaomi/smarthome/application/CommonApplication;}。
     * 混淆名变了就按类型扫 CommonApplication 的静态字段兜底。
     */
    private static Context appContext(ClassLoader loader) {
        try {
            Class<?> holder = Class.forName("_m_j.ymh", false, loader);
            java.lang.reflect.Field f = holder.getDeclaredField("OooO0o0");
            f.setAccessible(true);
            Object v = f.get(null);
            if (v instanceof Context) return (Context) v;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> app = Class.forName("com.xiaomi.smarthome.application.CommonApplication", false, loader);
            for (java.lang.reflect.Field f : app.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                if (!app.isAssignableFrom(f.getType())) continue;
                f.setAccessible(true);
                Object v = f.get(null);
                if (v instanceof Context) return (Context) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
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
        return Mac.isSimulated(mac);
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
        return Mac.normalize(mac);
    }

    /* ---------- RN 回调 ---------- */

    private static Object lastArg(Object[] args) {
        return args == null || args.length == 0 ? null : args[args.length - 1];
    }

    /**
     * v528 诊断：给 RNEventReceiver 与事件 emit 门控装日志探针（只记，不改行为）。
     *
     * <p>用来回答「连接状态事件到底死在哪一环」：receiver 有没有被调到（广播/直投各自几次）、
     * 去重函数返回什么、emit 前置门控 {@code OooOOOO.OooOo0o() / OooOo00.OooO0oO()} 是真是假。
     * 每个进程只装一次；hook 失败只记一笔，不影响功能。
     */
    private static volatile boolean sRnDiag;

    private static void installRnDiagnostics(ClassLoader loader, Object rac) {
        if (sRnDiag) return;
        synchronized (LockBleSimStub.class) {
            if (sRnDiag) return;
            sRnDiag = true;
        }
        try {
            Class<?> rc = Class.forName(
                    "com.xiaomi.smarthome.framework.plugin.rn.RNEventReceiver", false, loader);
            de.robv.android.xposed.XposedBridge.hookAllMethods(rc, "onReceive", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length < 2 || !(param.args[1] instanceof Intent)) return;
                        Intent it = (Intent) param.args[1];
                        String mac = it.getStringExtra("key_device_address");
                        if (mac == null) mac = it.getStringExtra("emit_mac");
                        if (mac == null || simDeviceForMac(mac) == null) return;
                        String status = it.hasExtra("key_connect_status")
                                ? String.valueOf(it.getIntExtra("key_connect_status", -1)) : "-";
                        Log.d("RNEventReceiver.onReceive action=" + it.getAction()
                                + " mac=" + mac + " status=" + status
                                + " recv=@" + Integer.toHexString(System.identityHashCode(param.thisObject))
                                + " thread=" + Thread.currentThread().getName());
                        // v533：receiver 刚把这条事件发进当前页的 JS 上下文，此刻页面订阅
                        // 一定已经挂上（连接事件由 receiver 送到 JS 才会被页面消费），
                        // 顺手把页面级事件（连接态/spec 就绪/蓝牙开关）再直发一次。
                        // 插件自己的监听链健在时幂等；被 destroy() 拔掉后这是唯一活路。
                        // 只处理本插件类设备（FE95 服务族）的 BLE 事件，不碰真实设备。
                        if (!needsConnectStatus(mac)) return;
                        String action = it.getAction();
                        boolean bleAction = ACTION_SERVICE_DISCOVERED.equals(action)
                                || ACTION_CHARACTERISTIC_DISCOVERED.equals(action)
                                || (ACTION_CONNECT_STATUS_CHANGED.equals(action)
                                && it.getIntExtra("key_connect_status", -1) == CONNECT_STATUS_CONNECTED);
                        if (bleAction) {
                            emitPageConnectEvents(param.thisObject, mac, "recv");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            de.robv.android.xposed.XposedBridge.hookAllMethods(rc, "isInvalidConnectStatusChanged",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (param.args.length < 2) return;
                                String mac = String.valueOf(param.args[0]);
                                if (simDeviceForMac(mac) == null) return;
                                Log.d("isInvalidConnectStatusChanged mac=" + mac
                                        + " z=" + param.args[1] + " → " + param.getResult());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            Log.d("RN 事件接收探针已安装");
        } catch (Throwable t) {
            Log.w("RN 事件接收探针安装失败: " + HookUtil.shortMsg(t));
        }
        String[][] gates = {
                {"com.xiaomi.smarthome.framework.plugin.rn.OooOOOO", "OooOo0o"},
                {"com.xiaomi.smarthome.framework.plugin.rn.OooOo00", "OooO0oO"},
        };
        for (String[] g : gates) {
            try {
                Class<?> c = Class.forName(g[0], false, loader);
                de.robv.android.xposed.XposedBridge.hookAllMethods(c, g[1], new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            logOnce("gate:" + param.method.getDeclaringClass().getSimpleName()
                                            + "." + param.method.getName() + "=" + param.getResult(),
                                    "x", "事件门控 " + param.method.getDeclaringClass().getSimpleName()
                                            + "." + param.method.getName() + " = " + param.getResult());
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable t) {
                Log.w("事件门控探针安装失败 " + g[0] + ": " + HookUtil.shortMsg(t));
            }
        }
        // 页面订阅完成后的确定性补发（BlePage 的 setTimeout 收尾会调 Timing.deleteTimer）。
        installPageEventReplay(rac, loader);
    }

    private static volatile boolean sPageReplay;

    /** 已经挂过 deleteTimer 的 Timing 类（按 Class 身份去重，多份 classloader 各挂一次）。*/
    private static final java.util.Set<Class<?>> sTimingHooked =
            java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<Class<?>, Boolean>());

    /**
     * v536：页面订阅真正确立后的补发入口。
     *
     * <p>为什么还要这一条：{@code connect} 时直发和 {@code Timing.deleteTimer} 都可能比页面
     * 订阅早（BlePage 的 500ms timer 在 connect 前后几十毫秒内创建，钩子装上的瞬间它可能
     * 已经跑完），而 {@code subscribeMessages} 只会在「页面已挂好 _out_* 监听、且收到
     * BLESpecReadyEvent」之后发生 —— 这一刻页面订阅<b>必然</b>生效。由
     * {@link SpecSubscribeStub} 在本地应答模拟设备订阅后调用。
     */
    static void onSimPanelSubscribed(Object module, String did) {
        try {
            if (!enabled() || did == null || module == null) return;
            for (String mac : sSpeakerConnected) {
                SimDevice d = simDeviceForMac(mac);
                if (d != null && did.equals(d.did)) {
                    emitPageConnectEvents(module, mac, "subscribe");
                    return;
                }
            }
            // v560：Wi-Fi 直连的 BLE-Spec 音箱（type=wifi，spec 带 wifi-state，
            // 例：xiaomi.btspker.oh3s 随身蓝牙音箱）。它不走 BLE 假连接，sSpeakerConnected
            // 里没有；但页面顶部 Wi-Fi 图标只认 _outBLESpecWiFiConnectStateChanged 事件。
            // 判据取 spec 的 wifi-state 属性，新增同族型号零改动。
            SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
            if (dev == null) return;
            MiotSpec spec = DeviceListHook.specOf(dev);
            if (spec == null || !spec.hasWifiState()) return;
            ClassLoader loader = module.getClass().getClassLoader();
            Object rac = currentReactContext(loader, module);
            if (rac == null) return;
            int ok = emitPageConnectEventsTo(loader, rac, did, "subscribe-wifi");
            if (emitPageEvent(loader, rac, EVT_PAGE_WIFI_CONNECT_STATE,
                    Integer.valueOf(WIFI_STATE_CONNECTED))) {
                ok++;
            }
            logOnce("pageevt:wifi:" + did, did,
                    "JS Wi-Fi 连接态直发(subscribe) " + did + " → " + ok + "/4 wifi=已连接");
        } catch (Throwable t) {
            Log.w("页面订阅补发异常: " + HookUtil.shortMsg(t));
        }
    }

    /**
     * 页面订阅完成的确定性信号（v535，v536 修正挂点）：     * <pre>
     * initEventTimer = setTimeout(function () {
     *   _this.initBLEEvent();          // 挂 6 个 _out_* 订阅
     *   clearTimeout(_this.initEventTimer);   // ← 同步调到原生 Timing.deleteTimer(int)
     * }, 500);
     * </pre>
     *
     * <p>v535 用 {@code Class.forName("...Timing", loader)} 拿类后挂 deleteTimer，
     * 整轮日志一次都没命中（连 createTimer 也没有）。两种可能：拿到的 Class 与运行期实例
     * 不是同一份（插件 RN 有独立 classloader），或者命中了但 {@link #panelDid} 取不到 did。
     * v536 改成：
     * <ol>
     *   <li>先从<b>活的 ReactContext</b> 里取真实模块实例
     *       （{@code CatalystInstance.getNativeModule("Timing")}），挂它自己的 {@code getClass()}，
     *       类身份天然是运行期那份，不再猜 classloader；取不到才退回按名字找；</li>
     *   <li>同时挂 {@code createTimer} 只打点，用来证明这套 Timing 类真的在被 JS 用；</li>
     *   <li>面板 did 取不到时，从当前 ReactContext 的蓝牙原生模块反查绑定 did
     *       （{@link #didFromModules}），别因为 Activity 没有 did extra 就静默放弃。</li>
     * </ol>
     *
     * <p>作用域只有「当前上下文 did 命中某台已假连接音箱」时才发；其它面板、真设备、
     * 没面板时直接返回，不发任何事件。
     */
    private static void installPageEventReplay(Object rac, ClassLoader loader) {
        Class<?> timing = timingClass(rac, loader);
        if (timing == null) {
            Log.w("页面事件补发钩子：拿不到 Timing 类");
            return;
        }
        if (!sTimingHooked.add(timing)) return;
        int n = 0;
        try {
            de.robv.android.xposed.XposedBridge.hookAllMethods(timing, "createTimer",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object dur = param.args != null && param.args.length > 1
                                        ? param.args[1] : null;
                                logOnce("pageevt:timer-create", String.valueOf(dur),
                                        "Timing.createTimer 命中 duration=" + dur
                                                + " class=" + param.thisObject.getClass().getName());
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            n++;
        } catch (Throwable t) {
            Log.w("页面事件补发钩子 createTimer 挂载失败: " + HookUtil.shortMsg(t));
        }
        try {
            de.robv.android.xposed.XposedBridge.hookAllMethods(timing, "deleteTimer",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            onTimingDelete(param);
                        }
                    });
            n++;
        } catch (Throwable t) {
            Log.w("页面事件补发钩子 deleteTimer 挂载失败: " + HookUtil.shortMsg(t));
        }
        sPageReplay = true;
        Log.d("页面事件补发钩子 class=" + timing.getName()
                + " loader=@" + Integer.toHexString(System.identityHashCode(timing.getClassLoader()))
                + " 挂点=" + n);
    }

    /**
     * 真实的 Timing 类：优先取活的 native module 实例类（运行期那份），
     * 取不到才按名字从插件 loader / 模块 loader 找。
     */
    private static Class<?> timingClass(Object rac, ClassLoader loader) {
        try {
            Object catalyst = XposedHelpers.callMethod(rac, "getCatalystInstance");
            Object module = XposedHelpers.callMethod(catalyst, "getNativeModule", "Timing");
            if (module != null) return module.getClass();
        } catch (Throwable ignored) {
        }
        for (ClassLoader cl : new ClassLoader[]{
                loader, LockBleSimStub.class.getClassLoader(), ClassLoader.getSystemClassLoader()}) {
            if (cl == null) continue;
            try {
                return Class.forName("com.facebook.react.modules.core.Timing", false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** deleteTimer 回调：页面订阅一定已完成，往这份 ReactContext 补发页面事件。*/
    private static void onTimingDelete(XC_MethodHook.MethodHookParam param) {
        try {
            Object rac = XposedHelpers.callMethod(param.thisObject, "getReactApplicationContext");
            if (rac == null) {
                logOnce("pageevt:timer-norac", "-", "deleteTimer 命中但拿不到 ReactContext");
                return;
            }
            if (sSpeakerConnected.isEmpty()) return;
            String mac = speakerMacForPanel(rac);
            if (mac == null) {
                logOnce("pageevt:timer-nomac", "-",
                        "deleteTimer 命中但认不出发音音箱: 面板did=" + panelDid(rac)
                                + " 模块did=" + didFromModules(rac)
                                + " 已连=" + sSpeakerConnected);
                return;
            }
            emitPageConnectEventsTo(rac, mac, "timer");
        } catch (Throwable t) {
            Log.w("页面事件补发(deleteTimer)异常: " + HookUtil.shortMsg(t));
        }
    }

    /** 当前面板 did 对应的已假连接音箱 mac；did 拿不到或对不上就返回 null（不发）。*/
    private static String speakerMacForPanel(Object rac) {
        String did = panelDid(rac);
        if (did == null) did = didFromModules(rac);
        if (did == null) return null;
        for (String mac : sSpeakerConnected) {
            SimDevice d = simDeviceForMac(mac);
            if (d != null && did.equals(d.did)) return mac;
        }
        return null;
    }

    /**
     * 从当前 ReactContext 的原生模块表里反查绑定的设备 did：
     * 插件页每个 JS 上下文都有一份 {@code MIOTBluetoothModuleCore}，模块自己记着
     * 当前设备（{@code getDevice()/getDeviceStat()}）。Activity intent 里没有 did extra
     * （米家的插件宿主页经常这样）时靠这条兜底。
     */
    private static String didFromModules(Object rac) {
        try {
            Object catalyst = XposedHelpers.callMethod(rac, "getCatalystInstance");
            Object mods = XposedHelpers.callMethod(catalyst, "getNativeModules");
            if (!(mods instanceof java.util.Collection)) return null;
            for (Object m : (java.util.Collection<?>) mods) {
                if (m == null) continue;
                String cn = m.getClass().getName();
                if (!cn.contains("BluetoothModule") && !cn.contains("MIOTBluetooth")) continue;
                String did = RnSpecHook.boundDid(m);
                if (did != null) return did;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 插件面板 Activity 的 did：米家详情/插件页把设备 did 放在 intent 的
     * {@code extra_device_did}（字符串），个别版本用 {@code did} / {@code device_id}，
     * 也兼容被存成 long 的情况。
     */
    private static String panelDid(Object rac) {
        try {
            Object act = XposedHelpers.callMethod(rac, "getCurrentActivity");
            if (!(act instanceof android.app.Activity)) {
                logOnce("panel-noact", "-", "面板 getCurrentActivity=" + act);
                return null;
            }
            Intent it = ((android.app.Activity) act).getIntent();
            if (it == null) return null;
            String[] keys = {"extra_device_did", "did", "device_id"};
            for (String k : keys) {
                try {
                    String v = it.getStringExtra(k);
                    if (v != null && !v.isEmpty()) return v;
                } catch (Throwable ignored) {
                }
                try {
                    long l = it.getLongExtra(k, Long.MIN_VALUE);
                    if (l != Long.MIN_VALUE) return String.valueOf(l);
                } catch (Throwable ignored) {
                }
            }
            android.os.Bundle ex = it.getExtras();
            if (ex != null) {
                logOnce("panel-did-keys", "-", "面板 intent extras 键=" + ex.keySet());
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void logOnce(String api, String key, String msg) {
        String k = api + "|" + (key == null ? "" : normalizeMac(key));
        if (sLogged.add(k)) Log.d(msg);
    }

    /* ---------- 开关 ---------- */

    private static boolean enabled() {
        return ModuleFlags.lockBle();
    }
}
