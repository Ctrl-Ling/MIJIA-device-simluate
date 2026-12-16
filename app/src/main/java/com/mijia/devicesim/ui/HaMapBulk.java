/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-15
 */
package com.mijia.devicesim.ui;

import android.app.Activity;

import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v570：把「HA 映射覆盖到同型号多台」的写入与撤销收成一份。
 *
 * <p>以前两个入口各写一套：设备编辑页（{@link HaCopySection}）覆盖完只弹一句
 * 「已覆盖 N 台，保存失败」，既不回滚内存也不喊米家重读；HA 总览页
 * （{@code HaOverviewActivity}）那套会 revert、会 notify。同一件事两种后果，
 * 用户在编辑页里遇到保存失败时，界面显示已覆盖、实际没落库。</p>
 *
 * <p>这里只做三件事：写内存 → 落盘（失败回滚 + 清撤销快照）→ 通知米家进程重读。</p>
 */
final class HaMapBulk {

    private HaMapBulk() {
    }

    /** 写入结果：成功与否、写成几台、以及覆盖前的快照（失败时为空）。*/
    static final class Receipt {
        final boolean saved;
        final int count;
        final Map<String, String> before;

        Receipt(boolean saved, int count, Map<String, String> before) {
            this.saved = saved;
            this.count = count;
            this.before = before;
        }
    }

    /**
     * 把同一份 haMap 写到若干台设备并落盘。
     *
     * @param mapJson 已确认非空的 haMap 原文（调用方负责先判空）
     */
    static Receipt apply(Activity act, List<SimDevice> targets, String mapJson) {
        Map<String, String> before = new LinkedHashMap<>();
        if (act == null || targets == null || targets.isEmpty()) {
            return new Receipt(false, 0, before);
        }
        String json = mapJson == null ? "" : mapJson.trim();
        if (json.isEmpty()) return new Receipt(false, 0, before);

        for (SimDevice t : targets) {
            if (t == null || t.did == null) continue;
            before.put(t.did, HaBridge.haMapOf(t));
            HaBridge.setHaMap(t, json);
        }
        SimConfig cfg = UiBackend.config();
        boolean saved = cfg != null && UiBackend.save(act, cfg);
        if (!saved) {
            // 落盘失败就把内存里的覆盖还原，避免界面显示已覆盖、实际没落库
            UiBackend.revert(act);
            before.clear();
            return new Receipt(false, 0, before);
        }
        ConfigChannel.notifyConfigChanged(act);
        return new Receipt(true, before.size(), before);
    }

    /** 用上一次的覆盖结果回滚（只做一次，调用方用完清空自己的快照）。*/
    static boolean undo(Activity act, Map<String, String> before) {
        if (act == null || before == null || before.isEmpty()) return false;
        SimConfig cfg = UiBackend.config();
        if (cfg == null) return false;
        int n = 0;
        for (Map.Entry<String, String> e : before.entrySet()) {
            SimDevice d = cfg.findByDid(e.getKey());
            if (d == null) continue;
            HaBridge.setHaMap(d, e.getValue());
            n++;
        }
        boolean saved = UiBackend.save(act, cfg);
        if (!saved) UiBackend.revert(act);
        return saved && n > 0;
    }
}
