/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:59:00 +08:00
 */
package com.mijia.devicesim.hook;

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
 * 门锁「验证安全密码」UI 层绕过（仅模拟设备）。
 *
 * <p>为什么能绕：反编译 11.10.701 坐实，门锁插件点「解锁」时先弹安全密码框，
 * 用户输入后走 RN 桥
 * <pre>
 * MIOTBluetoothModuleCore.verifyLockPassword(String password, Callback cb)
 *   → RnBluetoothProviderImpl.o00O0oo(DeviceStat, PluginInfo, password, cb)
 *   → 云端 /v2/device/askbluetoothkey 换蓝牙 LTMK 密钥
 *   → 成功时 callback.invoke(Boolean.TRUE, Integer.valueOf(-1))
 * </pre>
 * JS 拿到 TRUE 就认为「密码正确」，继续发起 unlock action。
 * 而 unlock action（本例 siid.aiid = 2:aiid1）走的是另一条桥
 * {@link RnDeviceCallStub#actionBody} → {@code HaBridge.onAction} → HA 的 button.press，
 * 根本不需要真蓝牙。所以只要让这段「密码验证」回 TRUE，解锁动作就能落到 HA。
 *
 * <p>真设备的密码验证一个字节都不碰：只在 {@link #isSim()} 命中当前 RN 模块
 * 绑定的设备是「启用中的模拟 did」时才回包；其余一律放行原方法。
 *
 * <p>可控开关：默认开启；真机上如果需要临时关掉（排查问题），在菜单栏「诊断」里
 * 没有开关时，可 adb 设 {@code setprop persist.mijia.lockpw 0} 后重启米家。
 * 属性缺失或非 "0" 一律视为开启。
 */
public final class LockPasswordBypass {

    private static final String GROUP = "lock-password";

    /** 大插件 RN 原生模块（verifyLockPassword 就在这里）。*/
    private static final String CL_CORE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTBluetoothModuleCore";

    private static volatile boolean sInstalled;

    /** 同一条 did 只打一条「已放行」日志，别刷屏。*/
    private static final Set<String> sLogged = ConcurrentHashMap.newKeySet();

    private LockPasswordBypass() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        // 形状：verifyLockPassword(String, Callback) —— 名字稳、参数稳，优先名字命中；
        // 万一米家改名，退化到 nameRegex 在类里按 (String, Callback) 形状扫。
        int n = HookSniper.hook(lpparam.classLoader, GROUP, CL_CORE,
                new String[]{"verifyLockPassword"},
                HookSniper.Shape.of(null, "String", "Callback"),
                "verifyLockPassword", VERIFY);

        Log.d("门锁密码绕过安装: " + n + " 个方法, 开关=" + (enabled() ? "开" : "关"));
        HookReport.ok(GROUP, CL_CORE, "verifyLockPassword 挂载 " + n + " 处，开关=" + enabled());
    }

    /**
     * 是否启用绕过：默认关（官方语义里这是账号安全密码，不是设备能力）。
     * 显式开关优先级：系统属性 persist.mijia.lockpw=1 强开、=0 强关，
     * 都没设时读模块设置里的「安全密码绕过」开关。
     */
    private static boolean enabled() {
        try {
            String v = System.getProperty("persist.mijia.lockpw");
            if (v == null) {
                // System.getProperty 读不到 android 属性，用反射兜底
                v = androidProp("persist.mijia.lockpw");
            }
            if ("1".equals(v)) return true;
            if ("0".equals(v)) return false;
            return ConfigRepository.current().passwordBypass;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String androidProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method m = sp.getMethod("get", String.class);
            return (String) m.invoke(null, key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final XC_MethodHook VERIFY = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (!enabled()) {
                    logOnce("off", "开关关闭，放行原验证");
                    return;
                }
                if (param.args == null || param.args.length < 2) return;

                Object cb = param.args[param.args.length - 1];
                // 当前 RN 模块绑定的是谁：thisObject 就是 MIOTBluetoothModuleCore，
                // 沿它的 getDevice() 拿 DeviceStat，再提 did。
                String did = boundDid(param.thisObject);
                if (!isSim(did)) {
                    logOnce("real:" + did, "真设备/未知设备，放行原验证");
                    return;
                }

                // 复刻米家成功回调：invoke(Boolean.TRUE, Integer.valueOf(-1))
                if (invoke(cb, Boolean.TRUE, Integer.valueOf(-1))) {
                    param.setResult(null);
                    logOnce(did, "已放行密码验证 → TRUE,-1（解锁动作仍走 HA）");
                } else {
                    Log.w("门锁密码绕过: 回调 invoke 失败，放行原方法 did=" + did);
                }
            } catch (Throwable t) {
                Log.w("门锁密码绕过异常: " + HookUtil.shortMsg(t));
            }
        }
    };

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

    private static boolean isSim(String did) {
        return Consts.isSimulatedDid(did)
                && ConfigRepository.current().findEnabledByDid(did) != null;
    }

    /** RN 回调约定 {@code invoke(Object[])}。*/
    private static boolean invoke(Object callback, Object... values) {
        if (callback == null) return false;
        try {
            Method m = callback.getClass().getMethod("invoke", Object[].class);
            m.setAccessible(true);
            m.invoke(callback, (Object) values);
            return true;
        } catch (Throwable t) {
            Log.w("门锁密码回调 invoke 失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    private static void logOnce(String key, String msg) {
        if (sLogged.add(key)) Log.d("门锁密码绕过 " + msg);
    }
}
