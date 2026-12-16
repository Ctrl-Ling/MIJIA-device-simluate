/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:59:00 +08:00
 */
package com.mijia.devicesim.hook;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 米家账号级「验证安全密码」弹窗绕过（仅模拟设备场景）。
 *
 * <p>真机定位（11.10.701 反编译 + 11-29 两份调试导出坐实）：
 * 门锁详情页弹的密码框、文案「检测到可能存在更换手机/重装APP/安全密码变更」，
 * 是米家账号的支付级安全密码校验：
 * <pre>
 * com.mibi.sdk.basic.auth.PaymentCheckPasswordActivity
 *   → Presenter.OooO00o(activity, userName, password) → RxLoginTask 打账号服务器
 *       → 失败: CheckAuthCallback.onAuthCheckError → View.a(String,Throwable) 显示「无法连接网络」
 *       → 成功: View.a()（handleCheckAuthSuccess）→ setResult(-1,null)+finish()
 * </pre>
 * 模拟设备没有真实账号校验上下文 → 永远走失败分支 → 「无法连接网络」循环。
 *
 * <p>v180 挂蓝牙 verifyLockPassword（错链）、v182 只挂 handleCreate（弹窗创建时就地放行，
 * 但 present 起来后网络校验失败仍会把错误文案刷出来）——两次都「挂上不命中」。
 * v183 改为拦<b>失败回调本身</b>：a(String,Throwable) / a(I,String) / b() / c() 任一触发，
 * 就地走米家自己的成功处理 a()（setResult(-1)+finish），调用方拿到 RESULT_OK 继续进门锁页。
 *
 * <p>可观测：每次命中都写一条 CallLog（note=secpwd-bypass）+ HookReport，
 * 下次真机导出诊断 JSON 就能直接看到「挂上却没命中」还是「命中并放行」。
 *
 * <p>安全边界：这是账号级校验、无设备上下文可判 did。默认放行，留总开关
 * persist.mijia.secpwd=0：真机要正常用支付密码，设 0 重启米家即恢复原校验。
 */
public final class SecurityPasswordBypass {

    private static final String GROUP = "secpwd-bypass";

    /** 账号安全密码校验 Activity（支付级，全局共用）。*/
    private static final String CL_ACTIVITY =
            "com.mibi.sdk.basic.auth.PaymentCheckPasswordActivity";

    private static volatile boolean sInstalled;

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        // 1) 失败回调：a(String,Throwable) 显示「无法连接网络」——用户实际走的就是这条
        int n1 = HookSniper.hook(lpparam.classLoader, GROUP, CL_ACTIVITY,
                new String[]{"a"}, HookSniper.Shape.of("void", "String", "Throwable"), PASS);
        // 2) 失败回调：a(I,String) showLoginAccountError
        int n2 = HookSniper.hook(lpparam.classLoader, GROUP, CL_ACTIVITY,
                new String[]{"a"}, HookSniper.Shape.of("void", "int", "String"), PASS);
        // 3) b()/c() 无参：showProcessExpired / showPasswordError，任一错误态就地转成功
        int n3 = HookSniper.hook(lpparam.classLoader, GROUP + "-err", CL_ACTIVITY,
                new String[]{"b", "c"}, HookSniper.Shape.noArgs("void"), PASS);
        // 4) 成功回调保底：CheckAuthCallback.onSuccess() 触发即记一条命中（它自己会关弹窗）
        int n4 = HookSniper.hook(lpparam.classLoader, GROUP + "-ok",
                "com.mibi.sdk.basic.auth.PaymentCheckPasswordPresenter$CheckAuthCallback",
                new String[]{"onSuccess"}, HookSniper.Shape.noArgs("void"), HIT_ONLY);

        int total = n1 + n2 + n3 + n4;
        Log.d("安全密码绕过安装: 失败回调=" + (n1 + n2 + n3) + " 成功探针=" + n4
                + " 开关=" + (enabled() ? "开" : "关"));
        HookReport.ok(GROUP, CL_ACTIVITY,
                "失败回调 " + (n1 + n2 + n3) + " 处 + 成功探针 " + n4 + " 处，开关=" + enabled());
        if (total == 0) {
            HookReport.fail(GROUP, CL_ACTIVITY, "一个回调都没挂上——类名/方法名可能在 11.10.x 又变了");
        }
    }

    /**
     * 默认关（账号级支付密码不应无条件绕过）。
     * 显式开关：persist.mijia.secpwd=1 强开 / =0 强关；未设置时跟随模块设置里的
     * 「安全密码绕过」开关（config.passwordBypass）。
     */
    private static boolean enabled() {
        try {
            // PrivateApi：persist.* 系统属性只有 SystemProperties 能读，SDK 没有公开替代
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String v = String.valueOf(sp.getMethod("get", String.class)
                    .invoke(null, "persist.mijia.secpwd"));
            if ("1".equals(v)) return true;
            if ("0".equals(v)) return false;
            return ConfigRepository.current().passwordBypass;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 每次命中写 CallLog + HookReport，导出诊断即可看到。*/
    private static void mark(Object act, String where) {
        HookReport.ok(GROUP, "HIT", "命中 " + where + " → 转成功放行");
        try {
            CallLog.record(ConfigRepository.context(), CallLog.OP_EVENT, "", "", "secpwd-bypass",
                    where, "PASS", 0, "安全密码绕过命中");
        } catch (Throwable ignored) {
        }
    }

    /** 失败回调：拦下错误显示，就地走米家成功处理 a()（setResult(-1)+finish）。*/
    private static final XC_MethodHook PASS = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!enabled()) return;
            Object act = param.thisObject;
            try {
                mark(act, param.method.getName() + " 失败回调");
                // 等价于用户输入正确密码：handleCheckAuthSuccess → setResult(-1)+finish()
                XposedHelpers.callMethod(act, "a");
                // 阻止原方法把错误文案 setText 出来
                param.setResult(null);
                Log.d("安全密码绕过: 失败回调已转成功，弹窗关闭");
            } catch (Throwable t) {
                Log.w("安全密码绕过异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 成功回调只记命中，不干扰米家自己的成功链路。*/
    private static final XC_MethodHook HIT_ONLY = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!enabled()) return;
            try {
                mark(param.thisObject, "CheckAuthCallback.onSuccess");
            } catch (Throwable ignored) {
            }
        }
    };
}
