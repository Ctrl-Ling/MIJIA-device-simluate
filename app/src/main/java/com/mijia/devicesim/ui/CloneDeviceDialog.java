/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.content.DialogInterface;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.appcompat.app.AlertDialog;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.DeviceClone;
import com.mijia.devicesim.core.ModelFavStore;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v557：整台克隆的唯一确认框。
 *
 * <p>首页长按「复制到…」和详情页「克隆」原来各弹一套：首页能选 1–20 台、
 * 实体后缀默认不加、还会提醒哪些实体已被其它设备占用；详情页只克隆 1 台并且强制加后缀。
 * 这个类把确认框、数量、后缀、共用实体提醒和落库顺序全部收在一处。</p>
 */
public final class CloneDeviceDialog {

    public interface Callback {
        /** 已落库；created 按创建顺序排列，空列表表示没有可克隆的型号。 */
        void onCloned(List<SimDevice> created);
    }

    private CloneDeviceDialog() {
    }

    public static void show(Activity act, SimConfig cfg, SimDevice src, Callback callback) {
        if (act == null || cfg == null || src == null) return;
        if (src.model == null || src.model.trim().isEmpty()) {
            Toasts.show(act, R.string.msg_clone_no_model);
            return;
        }

        Set<String> taken = new HashSet<String>();
        Set<String> names = new HashSet<String>();
        for (SimDevice d : cfg.devices) {
            taken.add(d.did);
            if (d.name != null) names.add(d.name);
        }
        SimDevice preview = DeviceClone.of(src, taken, names);
        if (preview == null) {
            Toasts.show(act, R.string.msg_clone_no_model);
            return;
        }

        String base = SimDevice.plainName(src.name, src.model);
        final int nextIndex = DeviceClone.copyIndex(base, names);
        final boolean hasMap = DeviceActions.hasHaMap(src);

        final CheckBox suffixBox = new CheckBox(act);
        suffixBox.setText(act.getString(R.string.clone_entity_suffix,
                DeviceClone.entitySuffix(nextIndex)));
        Ui.textSize(suffixBox, 13);
        // 默认不加：一个实体映射到多台虚拟设备是允许的，但两台同时回读会互相盖。
        suffixBox.setChecked(false);

        final EditText qty = new EditText(act);
        qty.setInputType(InputType.TYPE_CLASS_NUMBER);
        qty.setText("1");
        qty.setHint("克隆数量 1–20");
        Ui.textSize(qty, 14);

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(act, 16);
        box.setPadding(pad, Ui.dp(act, Ui.SPACE_S), pad, 0);
        box.addView(qty);
        if (hasMap) box.addView(suffixBox);

        String sharedNote = hasMap ? DeviceActions.sharedEntityNote(cfg, src) : "";
        new AlertDialog.Builder(act)
                .setTitle("克隆「" + src.name + "」")
                .setMessage("会复制型号、房间、初始属性和 HA 映射；DID、令牌、MAC 重新生成，原设备不受影响。\n\n"
                        + "第一台新设备名：" + preview.name + sharedNote)
                .setView(box)
                .setPositiveButton("克隆", (DialogInterface d, int w) -> {
                    int n;
                    try {
                        n = Integer.parseInt(qty.getText().toString().trim());
                    } catch (Throwable t) {
                        n = 1;
                    }
                    n = Math.max(1, Math.min(20, n));
                    List<SimDevice> created = DeviceActions.createCopies(
                            cfg, src, n, hasMap && suffixBox.isChecked());
                    if (created.isEmpty()) {
                        Toasts.show(act, R.string.msg_clone_bad_model);
                        return;
                    }
                    // v582：一次克隆最多 20 台，整份配置序列化 + 跨进程落盘不再压在主线程上
                    UiBackend.saveAsync(act, cfg, ok -> {
                        if (!ok) {
                            for (SimDevice c : created) cfg.devices.remove(c);
                            UiBackend.revert(act);
                            Toasts.show(act, Ui.saveFail(act, R.string.what_clone));
                            return;
                        }
                        ConfigChannel.notifyConfigChanged(act);
                        // v562：「最近」不只记型号库页里点过的型号。克隆/新建同样是用过这个型号，
                        // 以前只有 DeviceLibraryPage 记，从首页克隆永远进不了最近列表。
                        for (SimDevice c : created) {
                            if (c.model != null && !c.model.trim().isEmpty()) {
                                ModelFavStore.touchRecent(act, c.model.trim());
                            }
                        }
                        if (callback != null) callback.onCloned(created);
                    });
                })
                .setNegativeButton(Ui.cancelText(act), null)
                .show();
    }
}
