/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 09:53:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.app.AlertDialog;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.Toasts;

/**
 * 「更多开关」：8 个全局开关，一年改不了两次。
 *
 * <p>v475 起入口固定在底部「更多」tab 的逐行菜单里（体检与调试页也留了一份），
 * 这一组本来就是排障/实验用的，和诊断探针、详细日志、导出诊断包是同一批人同一时刻才会动的东西。
 * 逻辑只留这一份，各页面都从这里进。
 */
public final class GlobalSwitches {

    private GlobalSwitches() {
    }

    /**
     * @param act     宿主 Activity（弹窗与 Toast 都挂在它上面）
     * @param onSaved 保存成功后的收尾（主界面刷新状态栏、体检页重跑检查）
     */
    public static void show(final Activity act, final Runnable onSaved) {
        final SimConfig cfg = UiBackend.config();
        if (cfg == null) {
            Toasts.show(act, "配置还没加载完，稍后再试");
            return;
        }
        String[] titles = {
                act.getString(R.string.label_real_device_binding),
                act.getString(R.string.label_cloud_guard),
                act.getString(R.string.label_scan_injection),
                act.getString(R.string.label_persist_state),
                act.getString(R.string.label_verbose),
                "诊断探针（排障用，默认关）",
                "安全密码绕过（账号级，默认关）",
                "米家未运行时自动拉起（收到控制命令）",
        };
        final boolean oldProbes = cfg.probesEnabled;
        boolean[] state = {cfg.realDeviceBinding, cfg.cloudGuard, cfg.scanInjection,
                cfg.persistState, cfg.verboseLog, cfg.probesEnabled, cfg.passwordBypass,
                cfg.autoLaunchHome};
        new AlertDialog.Builder(act)
                .setTitle(R.string.title_more_switches)
                .setMultiChoiceItems(titles, state, (d, which, checked) -> state[which] = checked)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    cfg.realDeviceBinding = state[0];
                    cfg.cloudGuard = state[1];
                    cfg.scanInjection = state[2];
                    cfg.persistState = state[3];
                    cfg.verboseLog = state[4];
                    cfg.probesEnabled = state[5];
                    cfg.passwordBypass = state[6];
                    cfg.autoLaunchHome = state[7];
                    Log.setVerbose(state[4]);
                    boolean ok = UiBackend.save(act, cfg);
                    Toasts.show(act, act.getString(ok ? R.string.msg_saved : R.string.msg_save_failed));
                    // 探针只在米家进程启动时装配，改开关需重启才生效，明确提示避免误以为没生效
                    if (cfg.probesEnabled != oldProbes) {
                        Toasts.show(act, "诊断探针已" + (cfg.probesEnabled ? "开启" : "关闭")
                                + "，去底部「更多」重启小爱 / 米家后生效");
                    }
                    if (ok && onSaved != null) onSaved.run();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }
}
