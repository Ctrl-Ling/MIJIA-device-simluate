/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 14:12:03 +08:00
 */
package com.mijia.devicesim.bridge;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v458：广播控制入口。给 shell / 脚本提供比 {@code content call --arg <base64>} 更顺手的一行式：
 *
 * <pre>
 * adb shell am broadcast -a com.mijia.devicesim.CONTROL \
 *     -n com.mijia.devicesim/.bridge.ControlReceiver \
 *     --es did 9816517057 --es op set --es key 2:6 --es value true
 * </pre>
 *
 * <p>为什么不直接复用 Provider：{@code content call} 的 {@code --extra} 会按冒号切三段，
 * JSON 里只要出现 "siid:piid" 就报 Binding not well formed；广播的每个 extra 是独立字符串，
 * 天然没有这个问题。两条入口最终都汇到 Provider 的 {@code control}，执行仍然只发生在米家进程。
 *
 * <p>权限：manifest 里 exported=true 且声明 {@code android.permission.DUMP}（shell/system 持有，
 * 普通 App 拿不到，否则 adb 也发不进来），入口再按发送者 uid 过滤——
 * 只认 root(0)、shell(2000)、system(1000)、本模块自身，以及 adb 广播特有的「-1 未知发送者」。
 * 普通 App 发同样的广播会在系统侧就被 DUMP 权限挡住。
 */
public class ControlReceiver extends BroadcastReceiver {

    private static final String TAG = "CtrlRx";

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (intent == null || !Consts.ACTION_CONTROL.equals(intent.getAction())) return;
            int uid = senderUid();
            if (!trusted(uid)) {
                Log.w(TAG + " 拒绝未授权广播 uid=" + uid);
                return;
            }
            JSONObject cmd = build(intent.getExtras());
            if (cmd == null) return;
            boolean accepted = ConfigChannel.control(context, cmd.toString());
            Log.v(TAG + " 广播命令 " + cmd.optString("op") + " " + cmd.optString("key")
                    + " 收单=" + accepted);
        } catch (Throwable t) {
            Log.w(TAG + " 处理广播异常: " + t);
        }
    }

    /**
     * 发送者 uid 的取值在 API 34 换了方法名：{@code getSentFromUid} 是 34 才有的，
     * 直接调在 Android 9-13 上会 NoSuchMethodError（被外层 catch 吞掉，广播命令整条失效）。
     */
    private int senderUid() {
        if (Build.VERSION.SDK_INT >= 34) return getSentFromUid();
        // getSendingUid 是 @hide（编译期看不到），只能反射；拿不到就按「未知发送者」处理，
        // 实际拦截仍由 manifest 里的 DUMP 权限兜着（普通 App 根本发不进这条广播）
        try {
            Object r = BroadcastReceiver.class.getMethod("getSendingUid").invoke(this);
            if (r instanceof Integer) return (Integer) r;
        } catch (Throwable ignored) {
        }
        return UNKNOWN_SENDER;
    }

    /**
     * ROOT_UID / SHELL_UID / SYSTEM_UID 是 API 29 才公开的常量，但都是 {@code static final int}
     * 编译期内联，运行时不会去查字段，所以 minSdk 28 上照用安全（lint 的 InlinedApi 只是提示）。
     * 这里显式抑制，避免每次 lint 都要重新判断一遍是不是真问题。
     */
    @SuppressLint("InlinedApi")
    private static boolean trusted(int uid) {
        return uid == UNKNOWN_SENDER        // -1：adb shell / root 发的广播系统记不到发送者（权限已由 DUMP 兜底）
                || uid == Process.ROOT_UID          // 0：su / root shell
                || uid == Process.SHELL_UID     // 2000：adb shell
                || uid == Process.SYSTEM_UID    // 1000：系统（与 Provider 白名单一致）
                || uid == Process.myUid();      // 本模块自身（界面「发送」按钮）
    }

    /** adb 通过 shell 发的广播，BroadcastRecord.sentFromUid 为 -1（caller=null）。*/
    private static final int UNKNOWN_SENDER = -1;

    /**
     * extras → 命令 JSON。字段与 {@link Consts#CALL_CONTROL} 一致：
     * did / op / key / mode / value / args / seq，多一个 valueJson 用于传对象/数组值。
     * value 会自动认形：true/false 转布尔、纯数字转数值，其余按字符串。
     */
    private static JSONObject build(Bundle ex) {
        if (ex == null) return null;
        String did = str(ex, "did");
        if (did.isEmpty()) {
            Log.w(TAG + " 广播缺 did，忽略");
            return null;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("did", did);
            o.put("op", str(ex, "op").isEmpty() ? "set" : str(ex, "op"));
            String key = str(ex, "key");
            if (!key.isEmpty()) o.put("key", key);
            String mode = str(ex, "mode");
            if (!mode.isEmpty()) o.put("mode", mode);
            long seq = ex.getLong("seq", 0L);
            if (seq > 0) o.put("seq", seq);

            String vj = str(ex, "valueJson");
            if (!vj.isEmpty()) {
                o.put("value", new JSONObject("{\"v\":" + vj + "}").opt("v"));
            } else if (ex.containsKey("value")) {
                Object raw = ex.get("value");
                o.put("value", coerce(raw));
            }

            String args = str(ex, "args");
            if (!args.isEmpty() && args.trim().startsWith("[")) {
                o.put("args", new JSONArray(args));
            }
            return o;
        } catch (Throwable t) {
            Log.w(TAG + " 广播参数解析失败: " + t);
            return null;
        }
    }

    private static String str(Bundle ex, String key) {
        String s = ex.getString(key);
        return s == null ? "" : s.trim();
    }

    /** 字符串值认形：布尔、整数、小数；认不出来就当字符串（枚举/文本值）。*/
    private static Object coerce(Object raw) {
        if (!(raw instanceof String)) return raw;
        String s = ((String) raw).trim();
        if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
        try {
            if (s.matches("-?\\d+")) return Long.parseLong(s);
            if (s.matches("-?\\d+\\.\\d+")) return Double.parseDouble(s);
        } catch (Throwable ignored) {
        }
        return s;
    }
}
