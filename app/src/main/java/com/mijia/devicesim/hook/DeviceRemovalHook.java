/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 14:17:10 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.Tombstones;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 米家侧删除/解绑反向同步（官方语义：删除 = 云端解绑，关联自动化失效）。
 *
 * <p>问题：假设备只存在于模块配置里，米家界面删除它时，米家自己会把行从内存列表抹掉，
 * 但 config.json 里那条还在 —— 下次注入又会冒出来，用户以为「删了又活了」。
 *
 * <p>做法：在米家「本地设备数据删除出口」挂观测点（{@code DeviceApi.delDeviceNativeData /
 * delDeviceListNativeData}，删除成功后米家一定会走这里清本地缓存），参数里出现我们的
 * 9 段 did（且该 did 确实在模块配置里）就写一条「墓碑」到 Provider；模块界面下次 onResume
 * 读到墓碑，弹一次确认框把本地配置同步删掉。只观测、不改米家返回值；真设备 did 不进墓碑。
 *
 * <p>为什么不用 Home/HomeManager 的 remove/delete 方法名兜底：11.10.623 里 Home 没有删除
 * 方法，按「全名正则 + 任意参数」扫形状会把 159 个普通方法全挂上，启动时任何拿 did 做查询的
 * 方法都会误报墓碑（v303 实测一次启动给 12 台假设备全写了墓碑）。这里只认真实的本地删除出口，
 * 宁可漏报也不误删。
 *
 * <p>为什么用确认框而不是自动删：删除走的是云端异步链路，方法返回不代表云端已经删成功；
 * 自动删一旦误判，用户会丢一台自己还在用的模拟设备。确认框把决定权留在用户手里。
 */
public final class DeviceRemovalHook {

    private DeviceRemovalHook() {
    }

    private static final String GROUP = "device-removed";

    /** 删除成功后米家清本地数据的出口（11.10.623 实测存在）。*/
    private static final String[] CANDIDATES = {
            "com.xiaomi.smarthome.device.api.DeviceApi",
    };

    private static final String[] METHOD_NAMES = {
            "delDeviceNativeData", "delDeviceListNativeData"
    };

    private static volatile boolean sInstalled;

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;
        int n = HookSniper.hook(lpparam.classLoader, GROUP, CANDIDATES, METHOD_NAMES,
                HookSniper.Shape.anyArgs(null), (String) null, AFTER_DELETE);
        Log.d("米家删除反向同步挂点: " + n);
        HookReport.ok(GROUP, "install", "删除出口观测 " + n + " 处（命中后写墓碑，界面确认同步）");
    }

    private static final XC_MethodHook AFTER_DELETE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Set<String> hits = new LinkedHashSet<>();
                collectSimDids(param.args, hits);
                if (hits.isEmpty()) return;
                final Context ctx = ConfigRepository.context();
                if (ctx == null) return;
                final Set<String> batch = hits;
                // 一次删除调用里带了几台，就一次写完：读 → 合并 → 写只做一遍。
                // 以前是每台各起一条后台任务（Bg 是 cached 池），两条任务同时读、同时写，
                // 后写的那条把先写的整段覆盖 —— 丢掉的墓碑对应的设备下次注入又冒出来。
                // Provider 调用可能跨进程，仍然别堵米家的删除调用线程。
                Bg.io("devicesim-removed", () -> recordTombstones(ctx, batch));
            } catch (Throwable t) {
                Log.v("删除墓碑观测跳过: " + t);
            }
        }
    };

    /** 参数里收集「9 段 did 且在配置里」的字符串；真设备/别的字符串一律不认。*/
    private static void collectSimDids(Object[] args, Set<String> out) {
        if (args == null) return;
        for (Object a : args) collectFrom(a, out, 0);
    }

    private static void collectFrom(Object a, Set<String> out, int depth) {
        if (a == null || depth > 2) return;
        if (a instanceof String) {
            String s = (String) a;
            if (Consts.isSimulatedDid(s) && ConfigRepository.current().findByDid(s) != null) {
                out.add(s);
            }
            return;
        }
        if (a instanceof Collection) {
            for (Object o : (Collection<?>) a) collectFrom(o, out, depth + 1);
            return;
        }
        if (a instanceof Object[]) {
            for (Object o : (Object[]) a) collectFrom(o, out, depth + 1);
        }
    }

    /**
     * 记下一批墓碑。整批一次「读 → 合并 → 写」，写没成就别报成功 ——
     * 墓碑丢了等于那台设备「删了又活了」，而 CallLog 里还写着「等待界面确认同步」。
     */
    private static void recordTombstones(Context ctx, Collection<String> dids) {
        if (ctx == null || dids == null || dids.isEmpty()) return;
        try {
            Tombstones.Outcome out = Tombstones.record(new Tombstones.Store() {
                @Override
                public String read() {
                    return ConfigChannel.readRemoved(ctx);
                }

                @Override
                public String write(String json) {
                    return ConfigChannel.providerPutError(
                            ctx, Consts.CALL_PUT_REMOVED, null, json);
                }
            }, dids);
            if (out.brokenOld) {
                Log.w("原删除墓碑解不开，按空表重建（原文已不入库，界面这次会看不到旧的那几条）");
            }
            if (out.nothing()) return;
            if (!out.written()) {
                Log.w("写删除墓碑失败: " + out.error + "，本该记下 " + out.added
                        + "，要写的原文=" + out.json);
                return;
            }
            for (String did : out.added) {
                CallLog.record(ctx, CallLog.OP_EVENT, did, "", "removed",
                        "mijia-delete", "tombstone", 0L, "米家侧删除，等待界面确认同步");
            }
            Log.d("记录删除墓碑: " + out.added);
        } catch (Throwable t) {
            Log.w("写删除墓碑失败: " + t);
        }
    }
}
