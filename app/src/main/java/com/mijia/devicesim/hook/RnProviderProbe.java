/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 19:42:21 +08:00
 */
package com.mijia.devicesim.hook;

import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * RN 插件的「Provider」层打点：JS 通过 {@code MIOTBaseJavaModule.getProvider(Class)}
 * 拿到 Java 对象后，直接在 JSI 上按方法名调 —— 这些方法不在任何 NativeModule 上，
 * 所以 v379 铺满 MIOT*. 模块也没看到属性读。
 *
 * <p>v379 实测：详情页打开后只出现 {@code callSmartHomeAPI(/miotspec/prop/set)} 两条写，
 * 一条属性读都没有；而页面代码明确是 {@code fetchMain → fetchProps →
 * _miot.Service.spec.getPropertiesValue(specs)}。说明读一定走了 Provider 对象上的某个方法
 * （写走 NativeModule，读走 Provider，两条路不一样）。
 *
 * <p>纯观测：把 provider 实现类的 public 方法全挂上，打出方法名 + 参数，
 * 顺带把非 void 返回值也打出来。在页面打开的那几秒里，谁被叫、参数里有没有
 * {@code /miotspec/prop/get}，一眼就知道该在哪接住假设备。
 *
 * <p>真设备、真数据一律放行，不拦不改。
 */
public final class RnProviderProbe {

    private static final String GROUP = "rnprovider";
    private static final String PKG = "com.xiaomi.smarthome.framework.api.provider.core.";
    /** 已知在 RN 插件进程里注册的 provider 实现（generated 壳里写的就是这个包）。*/
    private static final String[] IMPLS = {
            PKG + "RnPluginHostApiProviderImpl",
            PKG + "RnRuntimeProviderImpl",
            PKG + "RnCommonProviderImpl",
            PKG + "RnEventProviderImpl",
            PKG + "RnConnectionProviderImpl",
            PKG + "RnApplicationProviderImpl",
            PKG + "RnBluetoothProviderImpl",
            PKG + "RnSceneProviderImpl",
            PKG + "RnScreenProviderImpl",
            PKG + "RnPermissionProviderImpl",
            PKG + "RnReportProviderImpl",
            PKG + "StandPluginProviderImpl",
    };

    /** 每个方法最多打多少条，页面轮询也不会把日志刷爆。*/
    private static final int MAX_PER_METHOD = 10;
    private static final int MAX_LEN = 220;

    private static final Map<String, Integer> sCount = new ConcurrentHashMap<>();
    private static volatile boolean sInstalled;

    private RnProviderProbe() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;
        int total = 0;
        for (String name : IMPLS) {
            Class<?> cls = HookUtil.findClassQuiet(name, lpparam.classLoader);
            if (cls == null) {
                HookReport.skip(GROUP, name, "类未加载");
                continue;
            }
            total += hookAll(cls, name);
        }
        Log.d("RN Provider 打点安装完成: " + total + " 个方法");
    }

    private static int hookAll(Class<?> top, String label) {
        int n = 0;
        for (Class<?> c = top; c != null && c != Object.class; c = c.getSuperclass()) {
            Method[] methods;
            try {
                methods = c.getDeclaredMethods();
            } catch (Throwable t) {
                break;
            }
            for (Method m : methods) {
                if (!Modifier.isPublic(m.getModifiers())) continue;
                if (Modifier.isAbstract(m.getModifiers())) continue;
                if (m.isSynthetic()) continue;
                if ("getName".equals(m.getName())) continue;
                if (c.getName().startsWith("java.") || c.getName().startsWith("com.facebook.react")) continue;
                if (HookSniper.hookResolved(m, PROBE)) n++;
            }
        }
        HookReport.ok(GROUP, label, "铺开 " + n + " 个方法");
        return n;
    }

    private static final XC_MethodHook PROBE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            String key = param.method.getDeclaringClass().getSimpleName() + "#" + param.method.getName();
            Integer c = sCount.get(key);
            int now = c == null ? 1 : c + 1;
            sCount.put(key, now);
            if (now > MAX_PER_METHOD) return;
            StringBuilder sb = new StringBuilder("RN Provider ").append(key).append('(');
            int n = param.args == null ? 0 : param.args.length;
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(", ");
                sb.append(brief(param.args[i]));
            }
            sb.append(')');
            Log.d(sb.toString());
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (param.getResult() == null) return;
            java.lang.reflect.Member m = param.method;
            if (m instanceof Method && ((Method) m).getReturnType() == void.class) return;
            String key = param.method.getDeclaringClass().getSimpleName() + "#" + param.method.getName();
            Integer c = sCount.get(key);
            if (c != null && c > MAX_PER_METHOD) return;
            Log.d("RN Provider " + key + " -> " + brief(param.getResult()));
        }
    };

    private static String brief(Object o) {
        if (o == null) return "null";
        if (o instanceof String || o instanceof Number || o instanceof Boolean) {
            String s = String.valueOf(o);
            return s.length() > MAX_LEN ? s.substring(0, MAX_LEN) + "…" : s;
        }
        try {
            Object list = XposedHelpers.callMethod(o, "toArrayList");
            if (list instanceof ArrayList) {
                String s = String.valueOf(list);
                return s.length() > MAX_LEN ? s.substring(0, MAX_LEN) + "…" : s;
            }
        } catch (Throwable ignored) {
        }
        try {
            String s = String.valueOf(o);
            return s.length() > MAX_LEN ? s.substring(0, MAX_LEN) + "…" : s;
        } catch (Throwable t) {
            return o.getClass().getSimpleName();
        }
    }
}
