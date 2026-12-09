/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 10:20:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;
import androidx.core.widget.NestedScrollView;

import com.mijia.devicesim.bridge.HaPublish;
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
 *
 * <p>v486：从系统 MultiChoice 列表换成自定义玻璃卡弹窗——每个开关一行，
 * 名字不再带括号，功能说明放到下一行的浅灰小字（前缀写明默认开/默认关），
 * 右侧直接一颗 SwitchCompat；排版和「关于 / 导出配置」弹窗同一套白卡皮肤。
 */
public final class GlobalSwitches {

    private GlobalSwitches() {
    }

    /**
     * @param act     宿主 Activity（弹窗与 Toast 都挂在它上面）
     * @param onSaved 保存成功后的收尾（主界面刷新状态栏、体检页重跑检查）
     */
    public static void show(final Activity act, final Runnable onSaved) {
        // 打开前先按数据源重新读一遍：进程里缓存的旧值会把开关显示歪，
        // 用户照着歪的界面点保存就会把错值写回去
        UiBackend.revert(act);
        final SimConfig cfg = UiBackend.config();
        if (cfg == null) {
            Toasts.show(act, "配置还没加载完，稍后再试");
            return;
        }

        final int[] names = {
                R.string.label_real_device_binding,
                R.string.label_cloud_guard,
                R.string.label_scan_injection,
                R.string.label_persist_state,
                R.string.label_verbose,
                R.string.label_probes,
                R.string.label_password_bypass,
                R.string.label_auto_launch,
                R.string.label_ha_publish,
        };
        final int[] descs = {
                R.string.desc_real_device_binding,
                R.string.desc_cloud_guard,
                R.string.desc_scan_injection,
                R.string.desc_persist_state,
                R.string.desc_verbose,
                R.string.desc_probes,
                R.string.desc_password_bypass,
                R.string.desc_auto_launch,
                R.string.desc_ha_publish,
        };
        final boolean oldProbes = cfg.probesEnabled;
        final boolean[] state = {cfg.realDeviceBinding, cfg.cloudGuard, cfg.scanInjection,
                cfg.persistState, cfg.verboseLog, cfg.probesEnabled, cfg.passwordBypass,
                cfg.autoLaunchHome, cfg.haPublish};

        final View view = LayoutInflater.from(act)
                .inflate(R.layout.dialog_switches, null, false);
        final LinearLayout list = view.findViewById(R.id.switch_list);
        final NestedScrollView scroll = view.findViewById(R.id.switch_scroll);
        LayoutInflater inflater = LayoutInflater.from(act);
        for (int i = 0; i < names.length; i++) {
            View row = inflater.inflate(R.layout.item_switch_row, list, false);
            ((TextView) row.findViewById(R.id.switch_name)).setText(names[i]);
            ((TextView) row.findViewById(R.id.switch_desc)).setText(descs[i]);
            final SwitchCompat sw = row.findViewById(R.id.switch_toggle);
            final int index = i;
            sw.setChecked(state[i]);
            sw.setOnCheckedChangeListener((b, checked) -> state[index] = checked);
            // 整行都可点：点到文字/空白也切换，命中区域比一颗小开关大得多
            row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
            list.addView(row);
        }

        final AlertDialog dlg = new AlertDialog.Builder(act).setView(view).create();
        view.findViewById(R.id.switch_cancel).setOnClickListener(v -> dlg.dismiss());
        view.findViewById(R.id.switch_save).setOnClickListener(v -> {
            cfg.realDeviceBinding = state[0];
            cfg.cloudGuard = state[1];
            cfg.scanInjection = state[2];
            cfg.persistState = state[3];
            cfg.verboseLog = state[4];
            cfg.probesEnabled = state[5];
            cfg.passwordBypass = state[6];
            cfg.autoLaunchHome = state[7];
            boolean publishWasOn = cfg.haPublish;
            cfg.haPublish = state[8];
            Log.setVerbose(state[4]);
            boolean ok = UiBackend.save(act, cfg);
            Toasts.show(act, act.getString(ok ? R.string.msg_saved : R.string.msg_save_failed));
            // 探针只在米家进程启动时装配，改开关需重启才生效，明确提示避免误以为没生效
            if (cfg.haPublish && !cfg.haEnabled) {
                Toasts.show(act, "先把「HA 连接」配好并启用，状态才上报得出去");
            } else if (ok && cfg.haPublish && !publishWasOn) {
                // 刚打开：当场把现有值灌一次，HA 里马上能看到实体，不用等属性再变
                HaPublish.pushAll(act);
                Toasts.show(act, "正在把现有状态推到 HA，稍等几秒去 HA 里看 sensor.mijia_sim_*");
            }
            if (cfg.probesEnabled != oldProbes) {
                Toasts.show(act, "诊断探针已" + (cfg.probesEnabled ? "开启" : "关闭")
                        + "，去底部「更多」重启作用域后生效");
            }
            dlg.dismiss();
            if (ok && onSaved != null) onSaved.run();
        });
        dlg.setOnShowListener(d -> {
            Window w = dlg.getWindow();
            if (w == null) return;
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
            // 8 行全展开会顶出屏幕：内容不超过屏幕高 55% 就原样铺开，超了只让列表内部滚
            DisplayMetrics dm = act.getResources().getDisplayMetrics();
            int maxH = Math.round(dm.heightPixels * 0.55f);
            int width = dm.widthPixels - dp(act, 40);
            list.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            ViewGroup.LayoutParams slp = scroll.getLayoutParams();
            slp.height = Math.min(list.getMeasuredHeight(), maxH);
            scroll.setLayoutParams(slp);
            // 首帧后把列表钉回顶部：设高度会触发重新布局，个别机器上会带着滚动位置跑偏
            scroll.post(() -> scroll.scrollTo(0, 0));
        });
        view.findViewById(R.id.switch_clear_publish).setOnClickListener(v ->
                new AlertDialog.Builder(act)
                        .setTitle(R.string.action_clear_publish)
                        .setMessage("会删掉当前配置里每台设备对应的 sensor.mijia_sim_xxx 实体，"
                                + "删除后重开上报开关会重新写回来。继续？")
                        .setPositiveButton("清除", (d2, w2) -> {
                            HaPublish.clearAll(act);
                            Toasts.show(act, "已在后台清除，几秒后到 HA 里刷新看结果");
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show());
        dlg.show();
    }

    private static int dp(Activity act, int value) {
        return Math.round(value * act.getResources().getDisplayMetrics().density);
    }
}
