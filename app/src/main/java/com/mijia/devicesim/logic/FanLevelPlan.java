/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 21:50:00 +08:00
 */
package com.mijia.devicesim.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 风速挡位分配：米家 1..N 个固定挡位 ↔ HA 的 low / medium / high 几档。
 *
 * <p>属于「纯函数、不依赖 Android 与 org.json」的一层，放在 logic 包里由 CI 直接跑，
 * 因为挡位分桶是这套映射里最容易算错、又最容易被肉眼忽略的一段：
 * 8 挡空调 + HA 三档，错一档人耳听不出来，但米家切到「中风」时 HA 收到的是 high。
 *
 * <p>规则（与人工手写的 haMap 对齐）：把「非自动/非关闭」的米家挡位按顺序排队，
 * 用 {@code floor(N * 档 / 总档)} 作分界切成 HA 的档位段。8 挡 + 3 档 →
 * 1-2 → low、3-5 → medium、6-8 → high。
 */
public final class FanLevelPlan {

    private FanLevelPlan() {
    }

    /** 自动/关闭/开这类不是「挡位」的值：HA 侧不参与名次均分。*/
    public static boolean isAutoOrOff(String value) {
        if (value == null) return true;
        String c = value.trim().toLowerCase(Locale.ROOT)
                .replace("_", "").replace("-", "").replace(" ", "");
        return c.isEmpty()
                || c.equals("auto") || c.equals("automatic")
                || c.equals("off") || c.equals("on")
                || c.equals("auto.") || c.equals("自动") || c.equals("关")
                || c.equals("关闭") || c.equals("关机");
    }

    /**
     * 米家挡位是不是「自动/关闭」档。
     *
     * <p>只认标签（自动/关/空/停），不硬认 {@code mi == 0}：中央空调的 0 挡常是最低风，
     * 一律当自动档会让 8 档只剩 7 个点参与均分，档位整体偏一档。
     * 只有标签为空且值确实是 0 时，才按惯例当成自动/关。
     */
    public static boolean isAutoSlot(int mi, String label) {
        if (label != null && !label.trim().isEmpty()) return isAutoOrOff(label);
        return mi == 0;
    }

    /** HA 侧真正可均分的挡位（去掉自动/关闭/开）。*/
    public static String[] levels(String[] ha) {
        if (ha == null) return new String[0];
        List<String> out = new ArrayList<String>();
        for (String v : ha) {
            if (!isAutoOrOff(v)) out.add(v);
        }
        return out.toArray(new String[0]);
    }

    /**
     * 第 {@code index} 个（共 {@code count} 个，已排除自动档）米家挡位落到 HA 的第几档。
     *
     * @return 0..levelCount-1；参数不合法时返回 -1
     */
    public static int bucket(int index, int count, int levelCount) {
        if (count <= 0 || levelCount <= 0) return -1;
        // 统一交给 GearMap：最低档对最低档、最高档对最高档，中间按数量均分。
        // 这里不再自己按区间切段 —— 同样 8 档对 3 档，切段法是 2/3/3，
        // 端对齐+均分是 2/4/2，后者才是「首尾对齐、中间平均」的直译。
        return GearMap.toDiscrete(index, count, levelCount);
    }
}
