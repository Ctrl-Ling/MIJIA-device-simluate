package com.mijia.devicesim.logic;

/**
 * TCA 条目的 sc_id 号段分配。
 *
 * <p>触发项与条件项在同一个场景里共存，sc_id 必须互不相同，否则保存后回显会串行。
 * 两段各自按型号 hash 取偏移（{@link #SPAN} 一档），区间不重叠；起点都远离 0
 * —— 库里 0 号会被判过期。
 *
 * <p>抽成纯函数是为了单测：号段越界、hash 为负这类错误在真机上只会表现为「条目点不进去」，
 * 很难查。
 */
public final class TcaSeq {

    /** 触发项号段起点：900000~939999。*/
    public static final int TRIGGER_BASE = 900000;
    /** 条件项号段起点：1000000~1039999，和触发项那段隔开 6 万。*/
    public static final int CONDITION_BASE = 1000000;
    /** 单段跨度：同一号段内按型号 hash 分 4 万个位。*/
    public static final int SPAN = 40000;

    private TcaSeq() {
    }

    /** 触发项的 sc_id：{@code TRIGGER_BASE} 起。*/
    public static int trigger(String model) {
        return of(TRIGGER_BASE, model);
    }

    /** 条件项的 sc_id：{@code CONDITION_BASE} 起。*/
    public static int condition(String model) {
        return of(CONDITION_BASE, model);
    }

    /** 在 {@code base} 起的号段里按型号 hash 取一个位：结果恒在 {@code [base, base + SPAN)}。*/
    public static int of(int base, String model) {
        if (model == null || model.isEmpty()) return base;
        // 不能直接 Math.abs：Integer.MIN_VALUE 取绝对值还是负数，会把号段拉成负号
        return base + ((model.hashCode() & 0x7fffffff) % SPAN);
    }
}
