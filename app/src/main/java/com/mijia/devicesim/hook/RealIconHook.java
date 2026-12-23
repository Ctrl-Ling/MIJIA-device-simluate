/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 21:20:00 +08:00
 */
package com.mijia.devicesim.hook;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.IconStore;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;

import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 真实设备换图标（v653）。
 *
 * <p>模拟设备的图标是 {@code DeviceBeanFactory} 造 bean 时直接写字段；真实设备的 bean 是米家自己从库里读的，
 * 模块不该往宿主库写东西，所以改成在<b>取值处</b>回答：挂 {@code com.xiaomi.smarthome.device.Device} 的
 * {@code getIcon()} / {@code getLogo()}（601 反汇编：两方法都在该类里，原型 {@code ()Ljava/lang/String;}，
 * 见 docs/HOOKS.md 附一百一十七），命中本模块的 did → 图标映射就返回 {@link IconStore#url} 那串假 https。
 *
 * <p>为什么返回值是假 https 而不是 content:// ：宿主两处门只放 http/https 前缀（v643 已结案，附一百零六），
 * 真图由 {@link IconDrawHook} 在 {@code SimpleDraweeView.setImageURI} 处换成本地 content://。
 * 也就是说真实设备与模拟设备共用同一条渲染链，这里只负责把 URL 交出去。
 *
 * <p>映射存在 {@code config.json} 的 {@code realIcons}（did → 图标 id），界面写、这里读；
 * 没设过就原样放行，米家行为一点不变。
 */
public final class RealIconHook {

    private static final String GROUP = "real-icon";
    private static final String CL_DEVICE = "com.xiaomi.smarthome.device.Device";

    /** 命中次数：只在前若干次打日志（列表滚动会反复取图）。*/
    private static final AtomicInteger sHits = new AtomicInteger();

    private RealIconHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        Class<?> clazz = HookUtil.findClassQuiet(CL_DEVICE, lpparam.classLoader);
        if (clazz == null) {
            // 设备类还没进内存：交给侦察兵等它加载后再挂（首页冷启动时常见）
            HookScout.await(CL_DEVICE, RealIconHook::hook);
            return;
        }
        hook(clazz);
    }

    private static void hook(Class<?> clazz) {
        int n = HookUtil.hookAllByName(GROUP, clazz, "getIcon", CALLBACK);
        n += HookUtil.hookAllByName(GROUP, clazz, "getLogo", CALLBACK);
        if (n > 0) {
            HookReport.ok(GROUP, CL_DEVICE + "#getIcon/getLogo", "按名全挂 " + n + " 个重载");
        } else {
            HookReport.fail(GROUP, CL_DEVICE + "#getIcon/getLogo", "一个重载都没挂上");
        }
    }

    private static final XC_MethodHook CALLBACK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                // Device.getIcon() / getLogo() 都是无参返回 String；带参重载（若有）不碰
                if (param.args != null && param.args.length > 0) return;
                Object dev = param.thisObject;
                if (dev == null) return;
                String did = (String) HookUtil.readFieldQuiet(dev, "did");
                if (did == null || did.isEmpty()) return;
                // 模拟设备的图标在造 bean 时已写进字段，这里再改会绕开 DeviceBeanFactory 的缓存口径
                if (Consts.isSimulatedDid(did)) return;
                SimConfig cfg = ConfigRepository.current();
                if (cfg == null) return;
                String iconId = cfg.realIcon(did);
                if (iconId.isEmpty()) return;
                String url = IconStore.url(iconId);
                if (url == null) return;
                param.setResult(url);
                int n = sHits.incrementAndGet();
                if (n == 1) {
                    // v660：挂上 ≠ 命中。首次真覆盖上报一条，体检页才能区分「没挂」和「挂了没命中」
                    HookReport.once(GROUP, CL_DEVICE + "#getIcon#hit",
                            "首次命中 did=" + did + " icon=" + iconId + "（宿主确实来取图了）");
                    HookReport.publish(ConfigRepository.context());
                }
                if (n <= 8) Log.d("真实设备图标覆盖 did=" + did + " icon=" + iconId + "（第 " + n + " 次）");
            } catch (Throwable t) {
                Log.v("真实设备图标覆盖失败: " + HookUtil.shortMsg(t));
            }
        }
    };
}
