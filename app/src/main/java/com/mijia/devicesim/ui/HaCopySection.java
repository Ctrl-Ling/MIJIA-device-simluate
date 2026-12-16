/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.ui;

import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.HaEntityOwners;
import com.mijia.devicesim.core.HaMapCopy;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.Toasts;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v546：设备编辑页的「HA 映射复制到同型号」一族（从 3400 行的 DeviceEditActivity 拆出）。
 *
 * <p>这一段自带完整状态：按钮什么时候露出、勾选弹窗、整份覆盖、一次性撤销、共用实体提醒。
 * 之前埋在编辑页里跟设备身份、属性行、转发卡片混在一起，改复制逻辑要在三千行里找。
 * 现在独立成对象，编辑页只负责建按钮、把「刷新」回调传进来。</p>
 */
final class HaCopySection {

    private final AppCompatActivity act;
    private final SimDevice dev;
    private final Button copyButton;
    private final TextView copyNote;
    /** 覆盖/撤销之后通知页面重算摘要与按钮。*/
    private final Runnable onChanged;
    /** 上一次覆盖前的快照，只留一次，撤销完即清。*/
    private final Map<String, String> undo = new LinkedHashMap<>();

    HaCopySection(AppCompatActivity act, SimDevice dev, Button copyButton, TextView copyNote,
                  Runnable onChanged) {
        this.act = act;
        this.dev = dev;
        this.copyButton = copyButton;
        this.copyNote = copyNote;
        this.onChanged = onChanged;
    }

    /** 只在「已有映射 + 存在同型号的其它设备」时露出批量复制入口。*/
    void sync(SimConfig cfgNow, int entries) {
        if (copyButton == null) return;
        List<SimDevice> others = cfgNow == null ? new ArrayList<SimDevice>()
                : HaMapCopy.sameModelOthers(cfgNow.devices, dev.did, dev.model);
        boolean show = entries > 0 && !others.isEmpty();
        copyButton.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) copyButton.setText(HaMapCopy.buttonLabel(others.size()));
    }

    /** v548：供首页「复制到…」入口远程触发（从编辑页打开时自动弹这个框）。*/
    void open() {
        showCopyToSameModel();
    }

    /** 勾选同型号的其它设备，确认后整份覆盖。*/
    void showCopyToSameModel() {
        SimConfig cfgNow = UiBackend.config();
        String raw = HaBridge.haMapOf(dev);
        int n = 0;
        try {
            n = new JSONArray(raw).length();
        } catch (Throwable ignored) {
        }
        final List<SimDevice> others = HaMapCopy.sameModelOthers(
                cfgNow == null ? null : cfgNow.devices, dev.did, dev.model);
        if (n == 0 || others.isEmpty()) {
            Toasts.show(act, "这台还没有映射，或没有同型号的其它设备");
            return;
        }

        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(act, 18);
        wrap.setPadding(p, Ui.dp(act, Ui.SPACE_S), p, Ui.dp(act, Ui.SPACE_S));
        final List<CheckBox> boxes = new ArrayList<>();
        for (SimDevice d : others) {
            CheckBox cb = new CheckBox(act);
            cb.setText(HaMapCopy.rowLabel(d.name, d.did));
            Ui.textSize(cb, 14f);
            cb.setTextColor(Ui.ink(act));
            cb.setChecked(true);
            cb.setPadding(0, Ui.dp(act, Ui.SPACE_SM), 0, Ui.dp(act, Ui.SPACE_SM));
            wrap.addView(cb);
            boxes.add(cb);
        }
        ScrollView sv = new ScrollView(act);
        sv.addView(wrap);

        Map<String, List<String>> owners = HaEntityOwners.index(
                cfgNow == null ? null : cfgNow.devices, dev.did);
        String sharedHint = HaEntityOwners.hint(owners, HaEntityOwners.shared(raw, owners));
        String msg = HaMapCopy.confirmMessage(n, others.size())
                + (sharedHint.isEmpty() ? "" : "\n\n" + sharedHint);

        new AlertDialog.Builder(act)
                .setTitle(com.mijia.devicesim.R.string.dlg_copy_hama_title)
                .setMessage(msg)
                .setView(sv)
                .setPositiveButton(com.mijia.devicesim.R.string.action_copy, (d, w) -> {
                    List<SimDevice> picked = new ArrayList<>();
                    for (int i = 0; i < boxes.size(); i++) {
                        if (boxes.get(i).isChecked()) picked.add(others.get(i));
                    }
                    apply(picked);
                })
                .setNegativeButton(Ui.cancelText(act), null)
                .show();
    }

    /**
     * 写入 + 立即落盘（页面里未保存的文本框不受影响，只有映射会写出去）。
     *
     * <p>v570：写内存 / 落盘 / 失败回滚 / 通知米家重读统一走 {@link HaMapBulk}，
     * 和 HA 总览页那条路径共用同一套后果；以前这里保存失败只弹一句提示，
     * 内存里的覆盖既不回滚，也不通知米家进程重读。</p>
     */
    private void apply(List<SimDevice> targets) {
        if (targets == null || targets.isEmpty()) {
            Toasts.show(act, "没有勾选设备");
            return;
        }
        String json = HaBridge.haMapOf(dev).trim();
        if (json.isEmpty()) {
            Toasts.show(act, "当前设备没有可复制的映射");
            return;
        }
        undo.clear();
        HaMapBulk.applyAsync(act, targets, json, receipt -> {
            if (!receipt.saved) {
                if (onChanged != null) onChanged.run();
                Toasts.show(act, Ui.saveFail(act, com.mijia.devicesim.R.string.what_copy));
                return;
            }
            undo.putAll(receipt.before);
            if (onChanged != null) onChanged.run();
            if (copyNote != null) {
                copyNote.setText(HaMapCopy.appliedNote(receipt.count));
                copyNote.setVisibility(View.VISIBLE);
            }
            Toasts.show(act, "已复制到 " + receipt.count + " 台，可撤销一次");
        });
    }

    /** 撤销上一次批量覆盖（只保留一次，快照用完即清）。*/
    void undoLast() {
        if (undo.isEmpty()) return;
        boolean ok = HaMapBulk.undo(act, undo);
        int n = undo.size();
        undo.clear();
        if (copyNote != null) copyNote.setVisibility(View.GONE);
        if (onChanged != null) onChanged.run();
        Toasts.show(act, ok ? "已撤销 " + n + " 台"
                : Ui.fail(act, com.mijia.devicesim.R.string.what_undo,
                        com.mijia.devicesim.R.string.fail_channel));
    }

    /** 算「当前 haMap 里哪些实体已被别的设备映射」，写进提醒行；没有就隐藏。*/
    static void ownerHint(AppCompatActivity act, SimDevice dev, TextView out, String haMapRaw) {
        if (out == null) return;
        SimConfig cfgNow = UiBackend.config();
        Map<String, List<String>> idx = HaEntityOwners.index(
                cfgNow == null ? null : cfgNow.devices, dev.did);
        String text = HaEntityOwners.hint(idx, HaEntityOwners.shared(haMapRaw, idx));
        out.setText(text);
        out.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }
}
