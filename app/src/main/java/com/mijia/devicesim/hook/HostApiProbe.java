/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 19:26:20 +08:00
 */
package com.mijia.devicesim.hook;

import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 详情页读属性到底走了哪条 Java 通道？
 *
 * <p>背景：光栅化确认 RN 详情页打开时既不调 {@code MIOTSpecModule#getProperty}，
 * 也不调 {@code MIOTServiceModuleCore#callSmartHomeAPI("/miotspec/prop/get")}，
 * 但页面却能拿着「空数据」正常渲染（开关关、亮度 1%、色温 2700K）。说明首次读值
 * 一定还藏着第四条通道 —— 大概率是 RN SDK 的 C++ 层直接调 {@code XmPluginHostApi}
 * 实现类（{@code PluginHostApiImpl}）上的某个方法。
 *
 * <p>这一层纯观测：把实现类（含父类链）所有 public 方法挂上，只记方法名 + 参数类型，
 * 每个方法最多记 {@link #MAX_PER_METHOD} 次，看页面打开的瞬间到底叫了谁。
 * 抓到目标方法之后，再由 {@link HostApiPanelHook} 那套「按状态机回答」接住。
 */
public final class HostApiProbe {

    private static final String GROUP = "hostapiprobe";
    private static final String CL_IMPL = "com.xiaomi.smarthome.framework.plugin.mpk.PluginHostApiImpl";

    /** 每方法最多打几次，避免高频方法刷爆日志。*/
    private static final int MAX_PER_METHOD = 12;

    private static final Map<String, Integer> sCounts = new ConcurrentHashMap<>();
    private static final Set<String> sHooked = new HashSet<>();

    private HostApiProbe() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        Class<?> cls = HookUtil.findClassQuiet(CL_IMPL, lpparam.classLoader);
        if (cls == null) {
            HookScout.await(CL_IMPL, c -> hookAll(c, CL_IMPL));
            HookReport.skip(GROUP, CL_IMPL, "类尚未加载，已交侦察兵");
            return;
        }
        hookAll(cls, CL_IMPL);
    }

    private static void hookAll(Class<?> top, String label) {
        int n = 0;
        for (Class<?> c = top; c != null && c != Object.class; c = c.getSuperclass()) {
            if (c.getName().startsWith("de.robv")) break;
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
                String name = m.getName();
                if ("equals".equals(name) || "hashCode".equals(name) || "toString".equals(name)
                        || "getClass".equals(name) || "notify".equals(name) || "wait".equals(name)) continue;
                String sig = c.getName() + "#" + name + "/" + m.getParameterCount();
                synchronized (sHooked) {
                    if (!sHooked.add(sig)) continue;
                }
                if (HookSniper.hookResolved(m, new ProbeHook(name, m.getParameterCount()))) n++;
            }
        }
        HookReport.ok(GROUP, label, "铺开 " + n + " 个方法");
    }

    private static final class ProbeHook extends XC_MethodHook {
        private final String name;
        private final int argc;

        ProbeHook(String name, int argc) {
            this.name = name;
            this.argc = argc;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            int n = sCounts.merge(name + "/" + argc, 1, Integer::sum);
            if (n > MAX_PER_METHOD) return;
            StringBuilder sb = new StringBuilder("HostApi调用 ").append(name).append('(');
            Object[] args = param.args == null ? new Object[0] : param.args;
            for (int i = 0; i < args.length; i++) {
                if (i > 0) sb.append(", ");
                Object a = args[i];
                if (a == null) sb.append("null");
                else if (a instanceof String || a instanceof Number || a instanceof Boolean) {
                    String s = String.valueOf(a);
                    sb.append(s.length() > 80 ? s.substring(0, 80) + "…" : s);
                } else sb.append(a.getClass().getSimpleName());
            }
            sb.append(')');
            Log.d(sb.toString());
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            int n = sCounts.getOrDefault(name + "/" + argc, 0);
            if (n > MAX_PER_METHOD) return;
            if (!name.toLowerCase(java.util.Locale.ROOT).contains("prop")) return;
            Object r = param.getResult();
            String text = r == null ? "null" : String.valueOf(r);
            if (text.length() > 200) text = text.substring(0, 200) + "…";
            Log.d("HostApi结果 " + name + " -> " + text);
        }
    }
}
