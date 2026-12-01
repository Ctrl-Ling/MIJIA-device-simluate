/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-01 08:20:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;

import com.mijia.devicesim.core.Log;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XposedHelpers;

/**
 * 主动下发：借米家自己的插件 API 把命令发给真设备（v205）。
 *
 * <p>与 {@link ForwardBridge} 原来的「改 did 放行」不同：这里用于<b>异构设备</b>——
 * 假设备的操作和真设备的动作对不上号（比如晾衣机的「上升/下降」是同一个属性的值 1/2，
 * 而真射频控制器是 A/B/C 三个独立 action 且要传「控制器编号」入参）。这类没法靠改编号放行，
 * 只能自己构造米家的参数对象、调用宿主的 doAction / setPropertyValue。
 *
 * <p>用的全是米家<b>公开给第三方插件</b>的 API（{@code com.xiaomi.smarthome.device.api.*}），
 * 按设计不参与 R8 混淆，所以直接用类名/方法名反射是稳的。签名在 11.10.701 实测：
 * <pre>
 *   XmPluginHostApi.instance() : XmPluginHostApi
 *   doAction(Context, ActionParam, Callback) : void
 *   setPropertyValue(Context, PropertyParam, Callback) : void
 *   ActionParam(String did, int siid, int aiid, List&lt;SpecParam&gt; in)
 *   PropertyParam(String did, int siid, int piid) + setValue(Object)
 *   SpecParam(String name, Object value)
 * </pre>
 *
 * <p>所有异常吞掉并记日志，绝不因下发失败影响假设备的本地反馈。
 */
public final class HostApiCaller {

    private static final String API = "com.xiaomi.smarthome.device.api.XmPluginHostApi";
    private static final String ACTION_PARAM =
            "com.xiaomi.smarthome.device.api.spec.operation.ActionParam";
    private static final String PROP_PARAM =
            "com.xiaomi.smarthome.device.api.spec.operation.PropertyParam";
    private static final String SPEC_PARAM =
            "com.xiaomi.smarthome.device.api.spec.operation.SpecParam";
    private static final String TAG = "HostApiCaller";

    /** 一条入参：{名称, 值}。Gra 射频控制器是 {"controller", 1}。 */
    public static final class Arg {
        public final String name;
        public final Object value;

        public Arg(String name, Object value) {
            this.name = name;
            this.value = value;
        }
    }

    private HostApiCaller() {
    }

    /** 调用宿主 doAction 让真设备执行一个动作。成功返回 true。 */
    public static boolean doAction(Context ctx, String did, int siid, int aiid, List<Arg> args) {
        try {
            ClassLoader cl = ctx == null ? HostApiCaller.class.getClassLoader() : ctx.getClassLoader();
            Object api = apiInstance(cl);
            if (api == null) {
                Log.w(TAG + " doAction 失败：拿不到 XmPluginHostApi.instance()");
                return false;
            }
            Object ap = buildActionParam(cl, did, siid, aiid, args);
            if (ap == null) return false;
            // 第三个参数 Callback 传 null：我们不关心回调，命令已经交给米家原生链路
            XposedHelpers.callMethod(api, "doAction", ctx, ap, null);
            Log.d(TAG + " doAction → " + did + " " + siid + ":" + aiid
                    + (args == null || args.isEmpty() ? "" : " args=" + args.size()));
            return true;
        } catch (Throwable t) {
            Log.w(TAG + " doAction 异常: " + HookMsg(t));
            return false;
        }
    }

    /** 调用宿主 setPropertyValue 写真设备一个属性。成功返回 true。 */
    public static boolean setProperty(Context ctx, String did, int siid, int piid, Object value) {
        try {
            ClassLoader cl = ctx == null ? HostApiCaller.class.getClassLoader() : ctx.getClassLoader();
            Object api = apiInstance(cl);
            if (api == null) {
                Log.w(TAG + " setProperty 失败：拿不到 XmPluginHostApi.instance()");
                return false;
            }
            Object pp = XposedHelpers.newInstance(
                    XposedHelpers.findClass(PROP_PARAM, cl), did, siid, piid);
            XposedHelpers.callMethod(pp, "setValue", value);
            XposedHelpers.callMethod(api, "setPropertyValue", ctx, pp, null);
            Log.d(TAG + " setProperty → " + did + " " + siid + ":" + piid + " = " + value);
            return true;
        } catch (Throwable t) {
            Log.w(TAG + " setProperty 异常: " + HookMsg(t));
            return false;
        }
    }

    private static Object apiInstance(ClassLoader cl) {
        try {
            Class<?> c = XposedHelpers.findClass(API, cl);
            return XposedHelpers.callStaticMethod(c, "instance");
        } catch (Throwable t) {
            Log.v(TAG + " instance 失败: " + HookMsg(t));
            return null;
        }
    }

    /** 构造 ActionParam(did, siid, aiid, inList)。in 元素用 SpecParam(name, value)。 */
    private static Object buildActionParam(ClassLoader cl, String did, int siid, int aiid,
                                           List<Arg> args) {
        List<Object> in = new ArrayList<Object>();
        if (args != null) {
            Class<?> specParamCls = XposedHelpers.findClass(SPEC_PARAM, cl);
            for (Arg a : args) {
                if (a == null || a.name == null) continue;
                // SpecParam(String, int) 与 (String, ...) 都在；数值优先按 int 走，稳
                Object sp;
                if (a.value instanceof Number) {
                    sp = XposedHelpers.newInstance(specParamCls, a.name, ((Number) a.value).intValue());
                } else {
                    sp = XposedHelpers.newInstance(specParamCls, a.name, a.value);
                }
                in.add(sp);
            }
        }
        return XposedHelpers.newInstance(
                XposedHelpers.findClass(ACTION_PARAM, cl), did, siid, aiid, in);
    }

    private static String HookMsg(Throwable t) {
        String s = t == null ? "" : String.valueOf(t);
        return s.length() > 140 ? s.substring(0, 140) : s;
    }
}
