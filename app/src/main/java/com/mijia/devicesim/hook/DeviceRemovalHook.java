/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:53:40 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 米家侧删除/解绑反向同步（官方语义：删除 = 云端解绑，关联自动化失效）。
 *
 * <p>问题：假设备只存在于模块配置里，米家界面删除它时，米家自己会把行从内存列表抹掉，
 * 但 config.json 里那条还在 —— 下次注入又会冒出来，用户以为「删了又活了」。
 *
 * <p>做法：在米家的家庭/设备管理器删除入口挂观测点，参数里出现我们的 9 段 did（且该 did
 * 确实在模块配置里）就写一条「墓碑」到 Provider；模块界面下次 onResume 读到墓碑，
 * 弹一次确认框把本地配置同步删掉。只观测、不改米家返回值；真设备 did 不进墓碑。
 *
 * <p>为什么用确认框而不是自动删：删除走的是云端异步链路，方法返回不代表云端已经删成功；
 * 自动删一旦误判，用户会丢一台自己还在用的模拟设备。确认框把决定权留在用户手里。
 */
public final class DeviceRemovalHook {

    private DeviceRemovalHook() {
    }

    private static final String GROUP = "device-removed";

    /** 版本间删除入口换过类，逐个试；最后一个兜底是家庭模型。*/
    private static final String[] CANDIDATES = {
            "com.xiaomi.smarthome.homeroom.model.Home",
            "com.xiaomi.smarthome.device.DeviceManager",
            "com.xiaomi.smarthome.homeroom.HomeManager",
            "com.xiaomi.smarthome.device.DeviceManagerInner",
    };

    private static final String[] METHOD_NAMES = {
            "removeDevice", "deleteDevice", "delDevice", "remove", "delete"
    };

    private static volatile boolean sInstalled;

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;
        int n = HookSniper.hook(lpparam.classLoader, GROUP, CANDIDATES, METHOD_NAMES,
                HookSniper.Shape.anyArgs(null), "[a-zA-Z][a-zA-Z0-9_$]*", AFTER_DELETE);
        Log.d("米家删除反向同步挂点: " + n);
        HookReport.ok(GROUP, "install", "删除入口观测 " + n + " 处（命中后写墓碑，界面确认同步）");
    }

    private static final XC_MethodHook AFTER_DELETE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                String did = findSimDid(param.args);
                if (did == null) return;
                final Context ctx = ConfigRepository.context();
                if (ctx == null) return;
                final String hit = did;
                // Provider 调用可能跨进程，别堵米家的删除调用线程
                new Thread(() -> recordTombstone(ctx, hit), "devicesim-removed").start();
            } catch (Throwable t) {
                Log.v("删除墓碑观测跳过: " + t);
            }
        }
    };

    /** 参数里找第一个「9 段 did 且在配置里」的字符串；真设备/别的字符串一律不认。*/
    private static String findSimDid(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (!(a instanceof String)) continue;
            String s = (String) a;
            if (!Consts.isSimulatedDid(s)) continue;
            SimDevice dev = ConfigRepository.current().findByDid(s);
            if (dev != null) return s;
        }
        return null;
    }

    private static void recordTombstone(Context ctx, String did) {
        try {
            String old = ConfigChannel.readRemoved(ctx);
            JSONArray arr = old == null ? new JSONArray() : new JSONArray(old);
            for (int i = 0; i < arr.length(); i++) {
                if (did.equals(arr.optString(i))) return;
            }
            arr.put(did);
            ConfigChannel.writeRemoved(ctx, arr.toString());
            CallLog.record(ctx, CallLog.OP_EVENT, did, "", "removed",
                    "mijia-delete", "tombstone", 0L, "米家侧删除，等待界面确认同步");
            Log.d("记录删除墓碑: " + did);
        } catch (Throwable t) {
            Log.w("写删除墓碑失败: " + t);
        }
    }
}
