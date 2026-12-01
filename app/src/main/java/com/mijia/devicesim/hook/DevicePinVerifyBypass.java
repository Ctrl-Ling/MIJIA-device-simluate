/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 14:54:51 +08:00
 */
package com.mijia.devicesim.hook;

import android.app.Activity;
import android.os.Bundle;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 门锁模拟设备「验证安全密码」<b>判断层</b>绕过（只碰模拟 did）。
 *
 * <p>为什么之前两条绕过不够：11.10.623 里从首页卡片进门锁操作页，走的是插件宿主
 * {@code PluginHostActivity.doCreate} 自带的一道「设备 PIN」判断，既不经过 RN 的
 * {@code verifyLockPassword}，也不经过账号支付密码 {@code PaymentCheckPasswordActivity}。
 * dexdump 坐实的决策链（classes7.dex）：
 * <pre>
 * PluginHostActivity.doCreate
 *   → mEnableVerifyPincode && mDevice != null
 *   → SpecialPinDeviceUtil.isSecurityPinNativePlugin(model)
 *   → LockSecurePinUtil.getPropLtmk(mac) / getPropPincode(mac) / getPropShowPincode(mac)
 *   → PluginActivityHostApi.openVerfyPincode(activity, bundle{did}, 9999)
 *       → PluginActivityHostApiImpl.openVerfyPincode
 *           → new oah(ctx, "DevicePinVerifyEnterActivity").OooOo00(bundle)...lah.OooO0o()
 *           → DevicePinVerifyEnterActivity（标题「验证安全密码」，6 位数字键盘）
 * </pre>
 * 模拟设备的 mac/did 是占位值，本地 LTMK/PIN 属性永远读空 → 每次进门锁页都会被拉去验证。
 *
 * <p>绕过策略两层，都只看 {@code Consts.isSimulatedDid} + 配置里真实存在的模拟设备：
 * <ol>
 *   <li><b>判断层</b>：拦 {@code PluginActivityHostApiImpl.openVerfyPincode}，
 *       bundle 里的 {@code extra_device_did} 是模拟 did 就直接吞掉调用，验证页根本不启动。
 *       这就是「绕过这个安全密码判断」本身，宿主后续照常把插件页显示出来。</li>
 *   <li><b>兜底层</b>：万一某个版本/某条入口换成别的路径把验证页拉起来了，
 *       {@code DevicePinVerifyEnterActivity.onCreate} 之后直接走米家自己的成功回调
 *       {@code onVerifySuccess("")}（等价于密码正确：setResult(RESULT_OK)+finish），
 *       调用方拿到成功结果继续进门锁页。</li>
 * </ol>
 *
 * <p>安全边界：两层都只在 did 命中「已启用的模拟设备」时生效，真设备的密码验证一个字节不碰。
 * 临时关掉排查：{@code setprop persist.mijia.devpin 0} 后重启米家；属性缺失视为开启。
 */
public final class DevicePinVerifyBypass {

    private static final String GROUP = "devpin-bypass";

    /** 宿主 API 实现类（dexdump: classes7.dex）。*/
    private static final String CL_HOST_API =
            "com.xiaomi.smarthome.framework.plugin.mpk.PluginActivityHostApiImpl";

    /** 「验证安全密码」输入页。*/
    private static final String CL_ENTER =
            "com.xiaomi.smarthome.framework.page.verify.DevicePinVerifyEnterActivity";

    /** 宿主塞进 bundle / intent 的设备标识键（dexdump 字符串常量）。*/
    private static final String EXTRA_DID = "extra_device_did";

    private static volatile boolean sInstalled;

    /** 同一个 Activity 只自动通过一次（onCreate 沿继承链有多个重写，会命中多次）。*/
    private static final java.util.Map<Object, Boolean> sPassed =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Boolean>());

    private DevicePinVerifyBypass() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        // 1) 判断层：宿主决定「要验证」后唯一的出口调用，吞掉即不启动验证页
        int gate = HookSniper.hook(lpparam.classLoader, GROUP, CL_HOST_API,
                new String[]{"openVerfyPincode"},
                HookSniper.Shape.of("void", "Activity", "Bundle", "int"),
                "openVerfyPincode", SKIP_LAUNCH);

        // 2) 兜底层：任何路径真的把验证页拉起来了，就按「密码正确」收尾
        int ui = HookSniper.hook(lpparam.classLoader, GROUP + "-ui", CL_ENTER,
                new String[]{"onCreate"},
                HookSniper.Shape.of("void", "Bundle"),
                "onCreate", AUTO_PASS);

        int total = gate + ui;
        Log.d("门锁验证判断绕过安装: 判断层=" + gate + " 兜底层=" + ui + " 开关=" + (enabled() ? "开" : "关"));
        HookReport.ok(GROUP, CL_HOST_API + " / " + CL_ENTER,
                "openVerfyPincode 判断点 " + gate + " 处 + 验证页兜底 " + ui + " 处，开关=" + enabled());
        if (total == 0) {
            HookReport.fail(GROUP, CL_HOST_API,
                    "两个挂点都没挂上——类名/方法名可能在 11.10.x 又变了");
        }
    }

    /** 默认开（只对模拟设备生效）；persist.mijia.devpin=0 可临时关掉。*/
    private static boolean enabled() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String v = String.valueOf(sp.getMethod("get", String.class).invoke(null, "persist.mijia.devpin"));
            if ("0".equals(v)) return false;
        } catch (Throwable ignored) {
        }
        return true;
    }

    /** 判断层：宿主 openVerfyPincode(activity, bundle{did}, requestCode) 直接不执行。*/
    private static final XC_MethodHook SKIP_LAUNCH = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!enabled()) return;
            try {
                Object arg = param.args != null && param.args.length > 1 ? param.args[1] : null;
                String did = didFromBundle(arg);
                if (!isSim(did)) return;

                mark("openVerfyPincode 判断点跳过", did);
                param.setResult(null);
            } catch (Throwable t) {
                Log.w("门锁验证判断绕过异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 兜底层：验证页一旦起来，按米家自己的成功回调收尾。*/
    private static final XC_MethodHook AUTO_PASS = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (!enabled()) return;
            try {
                Object act = param.thisObject;
                if (!(act instanceof Activity)) return;
                Activity a = (Activity) act;
                if (a.isFinishing() || sPassed.put(act, Boolean.TRUE) != null) return;
                android.content.Intent it = a.getIntent();
                String did = it == null ? null : it.getStringExtra(EXTRA_DID);
                if (!isSim(did)) {
                    sPassed.remove(act);
                    return;
                }

                mark("验证页 onCreate 自动通过", did);
                // 等价用户输入正确密码：setResult(RESULT_OK, intent{pincode, did}) + finish()
                XposedHelpers.callMethod(act, "onVerifySuccess", "");
            } catch (Throwable t) {
                Log.w("门锁验证页兜底异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    private static String didFromBundle(Object b) {
        if (!(b instanceof Bundle)) return null;
        try {
            return ((Bundle) b).getString(EXTRA_DID);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isSim(String did) {
        return Consts.isSimulatedDid(did)
                && ConfigRepository.current().findEnabledByDid(did) != null;
    }

    private static void mark(String where, String did) {
        HookReport.ok(GROUP, "HIT", "命中 " + where + " did=" + did + " → 放行");
        Log.d("门锁验证判断绕过: " + where + " did=" + did);
        try {
            CallLog.record(ConfigRepository.context(), CallLog.OP_EVENT, "", "", "devpin-bypass",
                    where, "PASS", 0, "门锁验证安全密码判断绕过命中");
        } catch (Throwable ignored) {
        }
    }
}
