/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.ui;

import android.app.Activity;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.HaOverview;
import com.mijia.devicesim.core.DeviceClone;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.voice.VoiceRuleStore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * v557：设备级动作的唯一实现。
 *
 * <p>以前「删除」在首页长按和详情页各写一套：首页会清状态机、语音口令并进撤销栈，
 * 详情页只把设备从配置里 remove 掉，删完还会留下指向旧 did 的语音转发和状态文件；
 * 「克隆」也分成首页 1–20 台、可选中是否加实体后缀，详情页只克隆 1 台且强制加后缀。
 * 同一个动作在两处结果不同，用户很难预期。</p>
 *
 * <p>这里只收口「配置 + 状态机 + 语音」三件事；撤销栈仍然留在 {@link MainActivity}，
 * 因为它是界面会话状态。详情页删除后把 {@link DeleteReceipt} 通过 Activity result 带回首页，
 * 首页用同一套 {@code BatchUndo} 接上，这样详情页删除也能撤销。</p>
 */
public final class DeviceActions {

    private DeviceActions() {
    }

    /** 删除回执：撤销需要设备原对象、原位置和删除前的语音表。 */
    public static final class DeleteReceipt {
        public final SimDevice device;
        public final int index;
        public final String voiceSnapshot;
        public final boolean voiceRemoved;

        DeleteReceipt(SimDevice device, int index, String voiceSnapshot, boolean voiceRemoved) {
            this.device = device;
            this.index = index;
            this.voiceSnapshot = voiceSnapshot;
            this.voiceRemoved = voiceRemoved;
        }
    }

    /**
     * 删除一台设备：先从配置移除并落库，落库成功后才清状态机和语音。
     *
     * <p>顺序很重要：如果先清状态/语音再发现配置写不进去，用户会看到「设备还在但状态没了」。
     * 先写配置，失败就把设备插回原位置，状态机和语音保持原样。</p>
     *
     * @return 成功返回回执；配置写不进去返回 null
     */
    public static DeleteReceipt delete(Activity act, SimConfig cfg, SimDevice d) {
        if (act == null || cfg == null || d == null) return null;
        int index = cfg.devices.indexOf(d);
        if (index < 0) return null;
        String voice = VoiceRuleStore.rawSnapshot(act);
        cfg.devices.remove(index);
        resequence(cfg);
        if (!UiBackend.save(act, cfg)) {
            int back = Math.max(0, Math.min(index, cfg.devices.size()));
            cfg.devices.add(back, d);
            resequence(cfg);
            return null;
        }
        StateBridge.resetDevice(act, d.did);
        boolean voiceRemoved = VoiceRuleStore.removeForDevice(act, d.did, d.name);
        ConfigChannel.notifyConfigChanged(act);
        return new DeleteReceipt(d, index, voice, voiceRemoved);
    }

    /**
     * 整台克隆 1–20 台，返回实际创建出来的设备（已追加进 cfg，调用方负责落库）。
     *
     * <p>与旧版首页克隆的区别只有一处：这里把「编号 / 后缀 / 新 did 集合」的循环收在一处，
     * 详情页和首页都走它，避免第二份实现又把「详情页强制加后缀」之类的分叉带回来。</p>
     */
    public static List<SimDevice> createCopies(SimConfig cfg, SimDevice src, int qty, boolean suffix) {
        List<SimDevice> created = new ArrayList<SimDevice>();
        if (cfg == null || src == null) return created;
        Set<String> taken = new HashSet<String>();
        Set<String> names = new HashSet<String>();
        for (SimDevice d : cfg.devices) {
            taken.add(d.did);
            if (d.name != null) names.add(d.name);
        }
        String base = SimDevice.plainName(src.name, src.model);
        boolean hasMap = hasHaMap(src);
        int count = Math.max(1, Math.min(20, qty));
        for (int i = 0; i < count; i++) {
            SimDevice copy = DeviceClone.of(src, taken, names);
            if (copy == null) break;
            int index = DeviceClone.copyIndex(base, names);
            if (hasMap && suffix) DeviceClone.suffixEntities(copy, index);
            cfg.devices.add(copy);
            copy.sort = cfg.size();
            taken.add(copy.did);
            names.add(copy.name);
            created.add(copy);
        }
        resequence(cfg);
        return created;
    }

    /** 是否有 HA 映射；克隆确认框据此决定要不要显示「加实体后缀」。 */
    public static boolean hasHaMap(SimDevice src) {
        return src != null && src.extra != null && !src.extra.isEmpty()
                && src.extra.get("haMap") != null && !src.extra.get("haMap").trim().isEmpty();
    }

    /**
     * 克隆前的共用提醒：源设备引用的实体，现在还有哪几台设备在绑。
     *
     * <p>从 MainActivity 原样搬过来。首页和详情页共用同一个克隆对话框后，
     * 这段提醒不会因为入口不同而消失。</p>
     */
    public static String sharedEntityNote(SimConfig cfg, SimDevice src) {
        if (cfg == null || src == null || src.extra == null) return "";
        String raw = src.extra.get("haMap");
        if (raw == null || raw.trim().isEmpty()) return "";
        List<HaOverview.Entry> mine = HaOverview.parse(raw);
        HaOverview.Summary all = HaOverview.build(cfg.devices);
        StringBuilder sb = new StringBuilder();
        for (HaOverview.SharedEntity se : all.shared) {
            boolean referenced = false;
            for (HaOverview.Entry e : mine) {
                if (!e.broken && e.entity.equals(se.entity)) {
                    referenced = true;
                    break;
                }
            }
            if (!referenced) continue;
            sb.append("\n· ").append(se.entity).append(" 已有 ").append(se.deviceNames.size())
                    .append(" 台在绑：");
            for (int i = 0; i < se.deviceNames.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(se.deviceNames.get(i));
            }
        }
        if (sb.length() == 0) return "";
        return "\n\n提醒：这些 HA 实体已经在用，克隆后会再多一台。" + sb
                + "\n不想让两台抢同一个实体，就勾选上面的「加后缀」。";
    }

    private static void resequence(SimConfig cfg) {
        if (cfg == null) return;
        for (int i = 0; i < cfg.devices.size(); i++) cfg.devices.get(i).sort = i + 1;
    }
}
