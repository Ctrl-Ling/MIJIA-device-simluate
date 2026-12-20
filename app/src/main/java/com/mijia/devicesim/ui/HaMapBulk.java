/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-15
 */
package com.mijia.devicesim.ui;

import android.app.Activity;

import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HaMapWrites;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import java.util.ArrayList;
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
        /** 真正写进内存并落盘的台数（不含勾选里已不在清单的）。*/
        final int count;
        final Map<String, String> before;
        /** 勾选了、但当前清单里已经没有的台数（第 11 轮：这部分要按原因分开报）。*/
        final int missing;

        Receipt(boolean saved, int count, Map<String, String> before) {
            this(saved, count, before, 0);
        }

        Receipt(boolean saved, int count, Map<String, String> before, int missing) {
            this.saved = saved;
            this.count = count;
            this.before = before;
            this.missing = missing;
        }
    }

    /** v582：落盘结果异步回调（主线程）。*/
    interface ApplyCb {
        void done(Receipt receipt);
    }

    /**
     * 把同一份 haMap 写到若干台设备并落盘。
     *
     * <p>v582：落盘改成后台（{@code saveAsync}）。覆盖十几台设备时整份配置要序列化一遍再跨进程
     * 写，同步做会把「复制」按钮按下去的那一下卡住；这里内存里的 haMap 先改好，结果回主线程给。
     *
     * @param mapJson 已确认非空的 haMap 原文（调用方负责先判空）
     */
    static void applyAsync(Activity act, List<SimDevice> targets, String mapJson, ApplyCb cb) {
        Map<String, String> before = new LinkedHashMap<>();
        if (act == null || targets == null || targets.isEmpty()) {
            cb.done(new Receipt(false, 0, before));
            return;
        }
        String json = mapJson == null ? "" : mapJson.trim();
        // 夜间自查第 15 轮：以前只挡空白串，"[]" 能过关 —— 它是「0 条映射」，整份替换
        // 会把这些设备已有的映射清空，读回核对却会确认成功。闸门统一收到 HaMapWrites.usable。
        if (!HaMapWrites.usable(json)) {
            ConfigRepository.noteUiFailure(HaMapWrites.emptyValueNote(targets.size()));
            cb.done(new Receipt(false, 0, before));
            return;
        }

        SimConfig cfg = UiBackend.config();
        if (cfg == null) {
            cb.done(new Receipt(false, 0, before));
            return;
        }
        // 夜间自查第 6 轮：勾选弹窗里的 targets 可能是重载前的旧实例 —— 直接写它们，
        // save 会把没变的配置原样写回、返回 ok，读回核对却是 0/N。按 did 认当前配置里的对象。
        List<String> raw = new ArrayList<String>();
        for (SimDevice t : targets) {
            if (t == null || t.did == null) continue;
            raw.add(t.did);
        }
        // 夜间自查第 19 轮：先归一化再去数台数 —— live() 内部本来就去重，
        // 这里不去重的话「另 k 台」会凭空多出重复项；顺便把这一轮真写了几台算清楚，
        // 不再让被删掉的那几台在回执里消失（applyManyAsync 第 11 轮已是这个口径）。
        List<String> dids = HaMapWrites.uniqueDids(raw);
        final int missing = HaMapWrites.missedCount(cfg, dids);
        for (SimDevice live : HaMapWrites.live(cfg, dids)) {
            before.put(live.did, HaBridge.haMapOf(live));
            HaBridge.setHaMap(live, json);
        }
        if (before.isEmpty()) {
            // 一台都不在当前清单里：照实说，不要用「配置通道不可用」盖过去
            // 夜间自查第 18 轮：先分清「这一趟读到 0 台配置」与「这几台被删了」——
            // 前者是通道坏了，写成「列表过期、退回重进这一页」会把用户引去反复重进（教训 3、9）。
            ConfigRepository.noteUiFailure(HaMapWrites.allMissingNote(
                    dids.size(), cfg.devices == null ? 0 : cfg.devices.size()));
            cb.done(new Receipt(false, 0, before, missing));
            return;
        }
        final Map<String, String> snapshot = before;
        UiBackend.saveAsync(act, cfg, ok -> {
            if (!ok) {
                // 落盘失败就把内存里的覆盖还原，避免界面显示已覆盖、实际没落库
                UiBackend.revert(act);
                cb.done(new Receipt(false, 0, new LinkedHashMap<String, String>()));
                return;
            }
            ConfigChannel.notifyConfigChanged(act);
            cb.done(new Receipt(true, snapshot.size(), snapshot, missing));
        });
    }


    /**
     * v683：每台写各自的 haMap（同型号「各配各的」用）。
     *
     * <p>和 {@link #applyAsync} 同一套后果：先改内存 → 一次落盘 → 失败整批回滚 → 通知米家重读。
     * 传进来的 json 只对 did 对得上的那台生效，缺配置的设备跳过。</p>
     */
    static void applyManyAsync(Activity act, Map<String, String> byDid, ApplyCb cb) {
        Map<String, String> before = new LinkedHashMap<>();
        if (act == null) {
            cb.done(new Receipt(false, 0, before));
            return;
        }
        SimConfig cfg = UiBackend.config();
        if (cfg == null) {
            cb.done(new Receipt(false, 0, before));
            return;
        }
        // 夜间自查第 2 轮：空 did / 空串 haMap 一律不写 —— haMap 是整份替换，写空等于清空
        // 夜间自查第 11 轮：勾选里已不在当前清单的台数单独带出去，不再一律按「写盘没生效」报
        // 夜间自查第 15 轮：闸门同时挡住 "[]"（0 条映射），理由见 HaMapWrites.usable
        HaMapWrites.Plan plan = HaMapWrites.plan(cfg, byDid);
        final int asked = byDid == null ? 0 : byDid.size();
        if (plan.empty()) {
            if (plan.missingCount() > 0) {
                // 这不是写盘失败，是勾选的设备已经被删了：照实说，别让用户去查通道和磁盘
                ConfigRepository.noteUiFailure(HaMapWrites.allMissingNote(plan));
            } else if (asked > 0) {
                // 有要求写、但每一条的值都是空的：照实说成「没东西可写」，别报成通道故障
                ConfigRepository.noteUiFailure(HaMapWrites.emptyValueNote(asked));
            }
            cb.done(new Receipt(false, 0, before, plan.missingCount()));
            return;
        }
        for (Map.Entry<String, String> e : plan.byDid.entrySet()) {
            SimDevice d = cfg.findByDid(e.getKey());
            if (d == null) continue;
            before.put(d.did, HaBridge.haMapOf(d));
            HaBridge.setHaMap(d, e.getValue());
        }
        if (before.isEmpty()) {
            cb.done(new Receipt(false, 0, before, plan.missingCount()));
            return;
        }
        final Map<String, String> snapshot = before;
        final int skipped = plan.missingCount();
        UiBackend.saveAsync(act, cfg, ok -> {
            if (!ok) {
                UiBackend.revert(act);
                cb.done(new Receipt(false, 0, new LinkedHashMap<String, String>(), skipped));
                return;
            }
            ConfigChannel.notifyConfigChanged(act);
            cb.done(new Receipt(true, snapshot.size(), snapshot, skipped));
        });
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
        // 撤销同样是「结果立刻决定提示与回滚」，且只写一次，保持同步即可
        boolean saved = UiBackend.save(act, cfg);
        if (!saved) {
            UiBackend.revert(act);
            return false;
        }
        // 夜间自查第 4 轮：撤销也必须通知米家重读 —— 覆盖时通知了、撤销时不通知，
        // 米家侧会继续按被撤销掉的那份映射动，用户以为「撤销没生效」。
        ConfigChannel.notifyConfigChanged(act);
        return n > 0;
    }
}
