/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 12:17:22 +08:00
 */
package com.mijia.devicesim.hook;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimDevice;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 假设备的「本地蓝牙已连接」应答层（门锁这类要直连 BLE 的插件页）。
 *
 * <p>现场日志（模拟门锁 did 9793577555 / mac 28:6C:07:5C:DE:62）：
 * <pre>
 * RN native MIOTServiceModuleCore.addLog(xiaomi.lock.m30fa, connect enter)
 * RN native MIOTServiceModuleCore.addLog(miot.sdk.filelog, plugin invoke isConnected ... false)
 * RN native MIOTServiceModuleCore.addLog(xiaomi.lock.m30fa, 蓝牙开始连接true)
 * RN native MIOTServiceModuleCore.addLog(xiaomi.lock.m30fa, 设置蓝牙状态false)
 * RN native MIOTServiceModuleCore.addLog(xiaomi.lock.m30fa, connect error:{"msg":"CONFIG_UNREADY","code":-12})
 * </pre>
 * 也就是 JS 认真去连 BLE，底层 SDK 因为「世界上没有这把锁」回 -12，JS 把连接状态设回 false，
 * 点「添加用户」就弹「蓝牙未连接」。
 *
 * <p>出口只有两条（classes74 / classes7 反编译坐实）：
 * <ul>
 *   <li>{@code connect(String mac, int type, ReadableMap opts, Callback cb)}：
 *       成功回调 {@code (Boolean.TRUE, WritableMap)}，失败回调 {@code (Boolean.FALSE, {code,msg})}；</li>
 *   <li>{@code checkBleConnectedFromNative(String mac, Callback cb)}：
 *       回调一个整数（底层的 boolean，1 = 已连接，0 = 未连接）；</li>
 *   <li>tiny 插件多一个 {@code connectByDid(String did, int, ReadableMap, Callback, String mac)}。</li>
 * </ul>
 *
 * <p>只认「启用中的模拟设备」：参数里的字符串任意一个是模拟 mac / 模拟 did，或者当前 RN 模块
 * 绑定的设备是模拟 did，才回假成功；真设备一律放行原方法，一个字节都不碰。
 *
 * <p>开关：默认开启；{@code adb shell setprop persist.mijia.bleconn 0} 后重启米家可临时关掉。
 */
public final class BleConnectStub {

    private static final String GROUP = "ble-connect";

    /** 大插件 RN 原生模块。*/
    private static final String CL_CORE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTBluetoothModuleCore";
    /** 轻量插件（tiny）原生模块，接口同款但多了 by-did 版本。*/
    private static final String CL_TINY =
            "com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTBluetoothModuleTiny";

    private static volatile boolean sInstalled;

    /** 同一条「设备+方法」只打一条日志，别把日志刷爆。*/
    private static final Set<String> sLogged = ConcurrentHashMap.newKeySet();
    /** v395：连接态查询方法每种只记一条，用来在诊断里认出页面到底问了哪个接口。*/
    private static final Set<String> sStateProbed = ConcurrentHashMap.newKeySet();

    private BleConnectStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        int n = 0;
        for (String cls : new String[]{CL_CORE, CL_TINY}) {
            // connect(mac, type, options, cb)：回「连上了」
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"connect"},
                    HookSniper.Shape.of(null, "String", "int", "ReadableMap", "Callback"),
                    "connect", CONNECT_OK);
            // checkBleConnectedFromNative(mac, cb)：回整数 1（已连接）
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"checkBleConnectedFromNative"},
                    HookSniper.Shape.of(null, "String", "Callback"),
                    "checkBleConnectedFromNative", CONNECTED_OK);
            // 探针：JS 的 connectLockWithoutScan 第一步就是 isBluetoothOpen(cb)，
            // 它没被调用 = 连接流程根本没开跑；被调用但回调 false = 蓝牙状态判断出错。
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"isBluetoothOpen"},
                    HookSniper.Shape.of(null, "Callback"),
                    "isBluetoothOpen", PROBE_BT_OPEN);
            // 探针：startScan 是 connectLock() 扫描路径的入口（connectLockWithoutScan 不走）。
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"startScan"},
                    HookSniper.Shape.of(null, "int"),
                    "startScan", PROBE_START_SCAN);
        }
        // tiny 版按 did 连接（页面拿不到 mac 时走这里）
        n += HookSniper.hook(lpparam.classLoader, GROUP, CL_TINY,
                new String[]{"connectByDid"},
                HookSniper.Shape.of(null, "String", "int", "ReadableMap", "Callback", "String"),
                "connectByDid", CONNECT_OK);

        // v398：tiny 插件页还有一条独立链路判断
        //   doIsBleOrMeshGatewayConnected(String, boolean, Callback, DeviceStat)
        // 它在 11.11.501 上真实存在，但旧版按形状挂（期待 Callback 在末位且无 DeviceStat）
        // 一直 FAIL，页面就是靠它显示「无法连接、无法控制」。按名字全挂，模拟设备回已连接。
        n += HookSniper.hook(lpparam.classLoader, GROUP, CL_TINY,
                new String[]{"doIsBleOrMeshGatewayConnected"},
                HookSniper.Shape.anyArgs(null),
                "doIsBleOrMeshGatewayConnected", GATEWAY_CONNECTED_OK);

        // v393：蓝牙音箱插件页未必调 connect/checkBleConnectedFromNative，它可能直接问
        // isConnected / getConnectState 这类「当前连接态」接口。按名字全挂（不限形状），
        // 只对启用中的模拟设备回「已连接」，真设备一律放行。
        String[] stateNames = new String[]{
                "isConnected", "isBleConnected", "isDeviceConnected", "checkBleConnected",
                "getConnectState", "getConnectionState", "getBleConnectState",
                "getBluetoothConnectState", "getConnectStatus", "connectionState", "bleState",
                "isBleConnectedByDid", "checkConnect", "getDeviceConnectState",
                "isDeviceOnline", "getDeviceState", "getConnected", "connected"
        };
        // 这批名字是「猜」出来的：不同插件版本只有其中一两个存在，全没有也很正常
        // （页面改问 doIsBleOrMeshGatewayConnected 之类）。所以按可选挂点处理 ——
        // 命中照常 OK，本类一个都没有就记 SKIP，不再把体检刷成失败。
        // 注意 nameRegex 必须保留：名字全不在时形状兜底要靠它把候选限制成空集，
        // 否则 anyArgs 形状会把整个类的方法都挂上 FORCE_CONNECTED。
        for (String cls : new String[]{CL_CORE, CL_TINY}) {
            n += HookSniper.hookOptional(lpparam.classLoader, GROUP, cls, stateNames,
                    HookSniper.Shape.anyArgs(null), "force-connected", FORCE_CONNECTED);
        }

        Log.d("蓝牙直连应答安装: " + n + " 个方法, 开关=" + (enabled() ? "开" : "关"));
        HookReport.ok(GROUP, CL_CORE, "connect / checkBleConnectedFromNative 挂载 " + n + " 处，开关=" + enabled());
    }

    /* ---------- 探针（只记日志，不改行为） ---------- */

    /**
     * {@code isBluetoothOpen(cb)}：connectLockWithoutScan 的第一步。
     * 没日志 = 页面挂载根本没跑连接流程；有日志但回调 false = 蓝牙状态判断出错。
     */
    private static final XC_MethodHook PROBE_BT_OPEN = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                String did = boundDid(param.thisObject);
                logOnce("probe:isBluetoothOpen", did == null ? "module" : did,
                        "蓝牙探针 isBluetoothOpen 调用, 绑定 did=" + did + ", 模拟=" + isSimDid(did));
                probe("probe:isBluetoothOpen", did, "sim=" + isSimDid(did));
            } catch (Throwable t) {
                Log.w("蓝牙探针异常(btOpen): " + HookUtil.shortMsg(t));
            }
        }
    };

    /** {@code startScan(int)}：connectLock() 扫描路径的入口（connectLockWithoutScan 不走）。*/
    private static final XC_MethodHook PROBE_START_SCAN = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                String did = boundDid(param.thisObject);
                Object timeout = param.args != null && param.args.length > 0 ? param.args[0] : null;
                logOnce("probe:startScan", did == null ? "module" : did,
                        "蓝牙探针 startScan 调用, timeout=" + timeout + ", 绑定 did=" + did);
                probe("probe:startScan", did, "timeout=" + timeout);
            } catch (Throwable t) {
                Log.w("蓝牙探针异常(startScan): " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 两个回调 ---------- */

    /** {@code connect(...)} / {@code connectByDid(...)}：回 {@code (TRUE, {})}，JS 认为链路已建立。*/
    private static final XC_MethodHook CONNECT_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                if (param.args == null || param.args.length < 2) return;
                // 探针：任何一个 connect 调用都记一笔（含真设备），用来判断页面挂载有没有发起连接
                logOnce("probe:connect", String.valueOf(param.args[0]),
                        "蓝牙探针 connect 调用, mac=" + param.args[0]
                                + ", 绑定 did=" + boundDid(param.thisObject));
                probe("probe:connect", String.valueOf(param.args[0]),
                        "sim=" + isSimCall(param.args, param.thisObject));
                // v401：把 connect 的完整参数 dump 出来，尤其 ReadableMap options 里
                // 插件要求的 service/characteristic UUID——音响插件不认门锁那组 UUID，
                // 只有看清它要什么才能「按请求回广播」把连接状态机推到已连接。
                probe("connect-args", param.method.getName(), dumpConnectArgs(param.args));
                if (!isSimCall(param.args, param.thisObject)) return;

                Object cb = lastArg(param.args);
                if (cb == null) return;
                Object body = connectResultMap(param);
                if (invoke(cb, Boolean.TRUE, body)) {
                    param.setResult(null);
                    // 连上之后补发服务/特征值发现事件，页面才会走 setNotify（见 LockBleSimStub）
                    LockBleSimStub.onSimConnected(param.thisObject, param.args);
                    logOnce(param.method.getName(), simKey(param.args, param.thisObject),
                            "蓝牙直连应答 " + param.method.getName() + " → 已连接");
                    probe("ble-state", param.method.getName(), "connect-callback=TRUE");
                } else {
                    Log.w("蓝牙直连应答: 回调 invoke 失败，放行原方法");
                }
            } catch (Throwable t) {
                Log.w("蓝牙直连应答异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** {@code checkBleConnectedFromNative(mac, cb)}：回整数 1（底层 boolean 的 int 形态）。*/
    private static final XC_MethodHook CONNECTED_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                if (param.args == null || param.args.length < 2) return;
                if (!isSimCall(param.args, param.thisObject)) return;

                Object cb = lastArg(param.args);
                if (cb == null) return;
                if (invoke(cb, Integer.valueOf(1))) {
                    param.setResult(null);
                    logOnce(param.method.getName(), simKey(param.args, param.thisObject),
                            "蓝牙直连应答 checkBleConnectedFromNative → 1（已连接）");
                    probe("ble-state", param.method.getName(), "forced-connected=1");
                } else {
                    Log.w("蓝牙直连应答: 回调 invoke 失败，放行原方法");
                }
            } catch (Throwable t) {
                Log.w("蓝牙直连应答异常(connected): " + HookUtil.shortMsg(t));
            }
        }
    };

    /**
     * v398：{@code doIsBleOrMeshGatewayConnected(deviceId, forceCheck, cb, DeviceStat)}。
     * 这是 tiny 插件页判断「BLE / 网关链路是否可用」的独立入口，和 connect 回调无关；
     * 旧版按形状挂不上，页面因此一直显示「无法连接、无法控制」。
     * 回调参数位置不固定（有的版本 Callback 不在末位），逐个找 RN Callback。
     */
    private static final XC_MethodHook GATEWAY_CONNECTED_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                Object[] args = param.args == null ? new Object[0] : param.args;
                String name = param.method.getName();
                if (sStateProbed.add(name)) {
                    probe("ble-state-probe", name,
                            "args=" + args.length + ", sim=" + isSimCall(args, param.thisObject));
                }
                if (!isSimCall(args, param.thisObject)) return;
                Object cb = null;
                for (Object a : args) {
                    if (looksCallback(a)) {
                        cb = a;
                        break;
                    }
                }
                if (cb == null) return;
                // 这个方法语义是「是否已连接」，JS 侧通常按 truthy 判断；回 TRUE 也兼容 int 1。
                if (invoke(cb, Boolean.TRUE)) {
                    param.setResult(null);
                    logOnce(name, simKey(args, param.thisObject),
                            "蓝牙网关连接态应答 " + name + " → 已连接");
                    probe("ble-state", name, "gateway-callback=TRUE");
                } else {
                    Log.w("网关连接态应答: 回调 invoke 失败，放行原方法");
                }
            } catch (Throwable t) {
                Log.w("网关连接态应答异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /**
     * v393：连接态查询的通用兜底。按方法返回类型回 true / 2；带 RN Callback 的走回调。
     * 只对模拟设备生效，真设备放行原方法。
     */
    private static final XC_MethodHook FORCE_CONNECTED = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) return;
                Object[] args = param.args == null ? new Object[0] : param.args;
                String name = param.method.getName();
                // 每种接口只记一条（含真设备），下次诊断能看出页面问了什么
                if (sStateProbed.add(name)) {
                    probe("ble-state-probe", name, "args=" + args.length + ", sim="
                            + isSimCall(args, param.thisObject));
                }
                if (!isSimCall(args, param.thisObject)) return;
                Class<?> ret = param.method instanceof Method
                        ? ((Method) param.method).getReturnType() : Object.class;
                boolean boolRet = ret == boolean.class || ret == Boolean.class;
                Object cbValue = boolRet ? Boolean.TRUE : Integer.valueOf(2);
                Object cb = args.length > 0 ? args[args.length - 1] : null;
                if (looksCallback(cb) && invoke(cb, cbValue)) {
                    param.setResult(null);
                } else if (ret != void.class) {
                    param.setResult(boolRet ? Boolean.TRUE : Integer.valueOf(2));
                } else {
                    return;
                }
                logOnce("force:" + name, simKey(args, param.thisObject),
                        "蓝牙连接态应答 " + name + " → 已连接");
                probe("ble-state", name, "forced-connected=" + cbValue);
            } catch (Throwable t) {
                Log.w("蓝牙连接态应答异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** RN 的 Callback 接口：invoke(Object[])。*/
    private static boolean looksCallback(Object o) {
        if (o == null) return false;
        try {
            o.getClass().getMethod("invoke", Object[].class);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把关键蓝牙调用写进 CallLog，诊断导出里能直接看到页面到底有没有发起连接。*/
    /**
     * v401：把 connect 的入参 dump 成可读串（诊断用）。
     * ReadableMap / ReadableArray 走 toHashMap / toArrayList，其余按 toString。
     * 目的是看清插件请求里带了哪些 service/characteristic UUID，好按请求回广播。
     */
    private static String dumpConnectArgs(Object[] args) {
        if (args == null) return "[]";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (i > 0) sb.append(' ');
            sb.append('[').append(i).append("]=");
            if (a == null) {
                sb.append("null");
                continue;
            }
            String val = readable(a);
            if (val.length() > 900) val = val.substring(0, 900) + "…";
            sb.append(val);
        }
        return sb.toString();
    }

    /** RN ReadableMap/ReadableArray → java Map/List，其余 toString。 */
    private static String readable(Object a) {
        if (a instanceof java.util.Map || a instanceof java.util.List
                || a instanceof String || a instanceof Number || a instanceof Boolean) {
            return String.valueOf(a);
        }
        try {
            Method m = a.getClass().getMethod("toHashMap");
            m.setAccessible(true);
            return String.valueOf(m.invoke(a));
        } catch (Throwable ignored) {
        }
        try {
            Method m = a.getClass().getMethod("toArrayList");
            m.setAccessible(true);
            return String.valueOf(m.invoke(a));
        } catch (Throwable ignored) {
        }
        return a.getClass().getSimpleName();
    }

    private static void probe(String key, String input, String output) {
        try {
            CallLog.record(DeviceListHook.context(), CallLog.OP_EVENT, "", "ble", key,
                    input, output, 0L, "ble-connect probe");
        } catch (Throwable ignored) {
        }
    }

    /* ---------- 假设备识别 ---------- */

    /**
     * 参数里任意字符串命中「启用中的模拟 mac / 模拟 did」，或当前 RN 模块绑定的设备是模拟 did。
     */
    private static boolean isSimCall(Object[] args, Object module) {
        for (Object a : args) {
            if (!(a instanceof String)) continue;
            String s = (String) a;
            if (isSimMac(s) || isSimDid(s)) return true;
        }
        return isSimDid(boundDid(module));
    }

    private static Object lastArg(Object[] args) {
        return args[args.length - 1];
    }

    private static String simKey(Object[] args, Object module) {
        for (Object a : args) {
            if (a instanceof String && (isSimMac((String) a) || isSimDid((String) a))) return (String) a;
        }
        String did = boundDid(module);
        return did != null ? did : "sim";
    }

    /** RN 模块实例 → 绑定设备的 did。*/
    private static String boundDid(Object module) {
        if (module == null) return null;
        try {
            Object stat = XposedHelpers.callMethod(module, "getDevice");
            return RnSpecHook.didOf(stat);
        } catch (Throwable ignored) {
            // 有些版本叫别的名字，逐个尝试
        }
        for (String name : new String[]{"getDeviceStat", "getCurrentDevice"}) {
            try {
                Object stat = XposedHelpers.callMethod(module, name);
                String did = RnSpecHook.didOf(stat);
                if (did != null) return did;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean isSimDid(String did) {
        return Consts.isSimulatedDid(did) && ConfigRepository.current().findEnabledByDid(did) != null;
    }

    /** 给其它蓝牙桩用：当前 RN 模块绑定的设备是不是「启用中的模拟设备」。*/
    static boolean isSimModule(Object module) {
        return isSimDid(boundDid(module));
    }

    /** mac 按「只留十六进制、转小写」比对；配置里启用中的设备才算。*/
    private static boolean isSimMac(String mac) {
        String norm = normalizeMac(mac);
        if (norm.isEmpty()) return false;
        for (SimDevice d : ConfigRepository.current().devices) {
            if (d == null || !d.enabled) continue;
            if (norm.equals(normalizeMac(d.mac))) return true;
        }
        return false;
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

    /* ---------- RN 回包 ---------- */

    /**
     * connect 成功回调的第二个参数：带 {@code services} 列表的 WritableMap。
     *
     * <p>为什么要把服务/特征值塞进 connect 回调，而不是只靠广播发现事件：
     * SDK 的 JS 层 {@code _connect} 拿到成功回调后会先置 {@code self.isConnected = true}，
     * 再遍历 {@code data.services} 标好 isDiscovered，然后在 promise resolve 之后
     * 才依次 emit bluetoothSeviceDiscovered / bluetoothCharacteristicDiscovered
     * （sdk_full.bundle 2020400–2021100 的 success 分支）。
     * 也就是说走这条路，事件一定在「已连接」之后到达 JS 线程，页面里
     * BleConnectManager 的 {@code if (ble.isConnected)} 和 service.isDiscovered 检查都能过，
     * 不会出现广播比回调早到、发现事件被丢掉的竞态。
     *
     * <p>map 结构：{@code {services: [{uuid: String, chars: [String...]}, ...]}}。
     * 拼不出来回退空 map（JS 只判第一个参数也能走通连接）。
     */
    private static Object connectResultMap(XC_MethodHook.MethodHookParam param) {
        try {
            ClassLoader loader = param.method.getDeclaringClass().getClassLoader();
            Class<?> argsCls = Class.forName("com.facebook.react.bridge.Arguments", true, loader);
            Class<?> wMap = Class.forName("com.facebook.react.bridge.WritableMap", true, loader);
            Class<?> wArr = Class.forName("com.facebook.react.bridge.WritableArray", true, loader);
            Class<?> rMap = Class.forName("com.facebook.react.bridge.ReadableMap", true, loader);
            Class<?> rArr = Class.forName("com.facebook.react.bridge.ReadableArray", true, loader);

            Method newMap = argsCls.getMethod("createMap");
            Method newArray = argsCls.getMethod("createArray");
            Method putString = wMap.getMethod("putString", String.class, String.class);
            Method putArray = wMap.getMethod("putArray", String.class, rArr);
            Method pushMap = wArr.getMethod("pushMap", rMap);
            Method pushString = wArr.getMethod("pushString", String.class);

            Object result = newMap.invoke(null);
            Object services = newArray.invoke(null);
            for (String[] profile : LockBleSimStub.discoveryProfiles()) {
                Object svc = newMap.invoke(null);
                putString.invoke(svc, "uuid", profile[0]);
                Object chars = newArray.invoke(null);
                for (int i = 1; i < profile.length; i++) pushString.invoke(chars, profile[i]);
                putArray.invoke(svc, "chars", chars);
                pushMap.invoke(services, svc);
            }
            putArray.invoke(result, "services", services);
            return result;
        } catch (Throwable t) {
            Log.w("蓝牙直连应答服务列表拼装失败: " + HookUtil.shortMsg(t));
            return emptyMap(param);
        }
    }

    /** 造一个空 {@code WritableMap}（成功回调第二个参数）；拼不出来就回 null，JS 只判第一个参数也能过。*/
    private static Object emptyMap(XC_MethodHook.MethodHookParam param) {
        try {
            ClassLoader loader = param.method.getDeclaringClass().getClassLoader();
            Class<?> argsCls = Class.forName("com.facebook.react.bridge.Arguments", true, loader);
            return argsCls.getMethod("createMap").invoke(null);
        } catch (Throwable t) {
            Log.w("蓝牙直连应答回包拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** 按 RN 回调约定 {@code invoke(Object[])} 回值；回不去返回 false 让原方法继续跑。*/
    private static boolean invoke(Object callback, Object... values) {
        if (callback == null) return false;
        try {
            Method m = callback.getClass().getMethod("invoke", Object[].class);
            m.setAccessible(true);
            m.invoke(callback, (Object) values);
            return true;
        } catch (Throwable t) {
            Log.w("蓝牙直连应答 invoke 失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    private static void logOnce(String api, String key, String msg) {
        String k = api + "|" + (key == null ? "" : normalizeMac(key));
        if (sLogged.add(k)) Log.d(msg + " (" + key + ")");
    }

    /* ---------- 开关 ---------- */

    private static boolean enabled() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method m = sp.getMethod("get", String.class);
            Object v = m.invoke(null, "persist.mijia.bleconn");
            return !"0".equals(v);
        } catch (Throwable t) {
            return true;
        }
    }
}
