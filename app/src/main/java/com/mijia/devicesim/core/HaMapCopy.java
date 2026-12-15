package com.mijia.devicesim.core;

import java.util.ArrayList;
import java.util.List;

/**
 * v534：把一台设备的 haMap 复制到「同型号的其它设备」。
 *
 * <p>只做纯计算：从设备清单里挑出同型号、非本机的设备，以及给确认弹窗和 Toast 用的文案。
 * 真正的写入（{@code HaBridge.setHaMap} + 落盘 + 撤销快照）留在 UI 层，
 * 这样这段筛选逻辑可以直接用 JVM 单测覆盖，不需要 Android 运行时。
 */
public final class HaMapCopy {

    private HaMapCopy() {
    }

    /**
     * 同型号的其它设备。
     *
     * <p>型号为空的不算同型号 —— 早期手建的设备可能没填 model，
     * 把它们彼此当成「同款」批量覆盖，比逐台配置更容易出事。
     */
    public static List<SimDevice> sameModelOthers(List<SimDevice> all, String selfDid, String model) {
        List<SimDevice> out = new ArrayList<>();
        String m = model == null ? "" : model.trim();
        if (m.isEmpty() || all == null) return out;
        for (SimDevice d : all) {
            if (d == null) continue;
            if (selfDid != null && selfDid.equals(d.did)) continue;
            String dm = d.model == null ? "" : d.model.trim();
            if (dm.equals(m)) out.add(d);
        }
        return out;
    }

    /** 按钮文案：告诉用户这次能覆盖几台，0 台时按钮本身会隐藏。*/
    public static String buttonLabel(int targets) {
        return "再次应用映射到同型号的 " + targets + " 台";
    }

    /** 覆盖前的确认摘要：几条映射、几台设备。*/
    public static String confirmMessage(int entries, int targets) {
        return "把当前这台设备的 " + entries + " 条映射，覆盖写入同型号的 " + targets + " 台设备。"
                + "\n\n这些设备原有的映射会被替换（可撤销一次）。";
    }

    /** 覆盖后的结果文案。*/
    public static String appliedNote(int targets) {
        return "已覆盖 " + targets + " 台 · 点这里撤销";
    }

    /** 勾选行文案：同名设备很多，带上 did 末 6 位才能分清是哪一台。*/
    public static String rowLabel(String name, String did) {
        String n = name == null ? "" : name.trim();
        String d = did == null ? "" : did.trim();
        String tail = d.length() <= 6 ? d : d.substring(d.length() - 6);
        return (n.isEmpty() ? "未命名设备" : n) + " · " + tail;
    }
}
