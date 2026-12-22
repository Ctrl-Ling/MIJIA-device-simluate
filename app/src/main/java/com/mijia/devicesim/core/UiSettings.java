/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 17:17:00 +08:00
 */
package com.mijia.devicesim.core;

/**
 * 界面与手势设置的纯逻辑（v686）。
 *
 * <p>六项能力全部照「节点 / Mishka」设置页的效果重写，但那边是 Kotlin + Compose，
 * 这边是 Java + 传统 View，只能按行为对齐、不能拷代码。参数取自 Mishka 的
 * {@code ThemeConfig}：缩放区间 0.8–1.1、页面切换手势 Default / CrossAxis、
 * 底栏样式 Glass / IosLike，预测性返回只在 API 34+ 有进度回调。
 *
 * <p>这个类不碰 Android 框架，所有判定都能在 JVM 单测里跑：
 * <ul>
 *   <li>缩放百分比 → density 系数；</li>
 *   <li>页面切换手势的「跨轴拦截」判定（起手方向一旦判定为纵向，整段不接管）；</li>
 *   <li>横移返回的松手判定（位移比例或速度任一达标即返回）；</li>
 *   <li>预测性返回动画的缩放 / 位移曲线；</li>
 *   <li>底栏模糊的采样与模糊半径换算。</li>
 * </ul>
 */
public final class UiSettings {

    /* ---------- 界面缩放 ---------- */

    /** 缩放下限 80%（与 Mishka 的 MinDensityScale = 0.8f 对齐）。*/
    public static final int SCALE_MIN = 80;
    /** 缩放上限 110%。*/
    public static final int SCALE_MAX = 110;
    /** 默认 100%：装了新版但没动过设置，界面和以前一模一样。*/
    public static final int SCALE_DEFAULT = 100;

    /* ---------- 页面切换手势 ---------- */

    /** 默认：横向明显大于纵向就接管（本模块 v652 起的老行为）。*/
    public static final int PAGER_NATIVE = 0;
    /** 跨轴拦截：先判方向、只认起手就横向的手势，纵向起手整段不接管。*/
    public static final int PAGER_CROSS_AXIS = 1;

    /* ---------- 悬浮底栏样式 ---------- */

    /** 玻璃：一层半透白 + 细描边，没有镜面高光。*/
    public static final int BAR_GLASS = 0;
    /** iOS 风格（液态玻璃）：渐变 + 顶部镜面 + 底部内阴影，本模块一直用的那套。*/
    public static final int BAR_IOS_LIQUID = 1;

    /* ---------- 方向锁 ---------- */

    public static final int AXIS_NONE = 0;
    public static final int AXIS_HORIZONTAL = 1;
    public static final int AXIS_VERTICAL = -1;

    private UiSettings() {
    }

    /* ================= 界面缩放 ================= */

    /** 百分比收敛到 80–110；越界或脏数据一律回 100%。*/
    public static int clampScale(int percent) {
        if (percent <= 0) return SCALE_DEFAULT;
        if (percent < SCALE_MIN) return SCALE_MIN;
        if (percent > SCALE_MAX) return SCALE_MAX;
        return percent;
    }

    /** density 系数：100 → 1.0，80 → 0.8，110 → 1.1。*/
    public static float densityFactor(int percent) {
        return clampScale(percent) / 100f;
    }

    /** 按基准 densityDpi 算缩放后的 dpi；结果至少 72，避免极端值被系统拒掉。*/
    public static int scaledDensityDpi(int baseDpi, int percent) {
        int base = baseDpi <= 0 ? 160 : baseDpi;
        int scaled = Math.round(base * densityFactor(percent));
        return Math.max(72, scaled);
    }

    public static String scaleLabel(int percent) {
        return clampScale(percent) + "%";
    }

    /* ================= 页面切换手势 ================= */

    public static int parsePagerMode(String raw) {
        return "cross_axis".equals(raw) ? PAGER_CROSS_AXIS : PAGER_NATIVE;
    }

    public static String pagerModeKey(int mode) {
        return mode == PAGER_CROSS_AXIS ? "cross_axis" : "native";
    }

    public static String pagerModeLabel(int mode) {
        return mode == PAGER_CROSS_AXIS ? "跨轴拦截" : "默认";
    }

    public static int nextPagerMode(int mode) {
        return mode == PAGER_CROSS_AXIS ? PAGER_NATIVE : PAGER_CROSS_AXIS;
    }

    /**
     * 起手方向判定：返回本条手势锁定的轴。
     *
     * <p>默认模式只在「横向明显大于纵向 1.6 倍」时给横向锁，从不给纵向锁 ——
     * 于是纵向滑到一半再往斜着走，仍可能被切页抢走。
     * 跨轴拦截模式把纵向也锁死：纵向位移先过 touchSlop 且大于横向，整段手势就归子 View，
     * 这正是「跨轴拦截」与「默认」的差别。
     */
    public static int lockAxis(int mode, float dx, float dy, int slop) {
        float ax = Math.abs(dx);
        float ay = Math.abs(dy);
        if (mode == PAGER_CROSS_AXIS) {
            if (ay > slop && ay >= ax) return AXIS_VERTICAL;
            if (ax > slop * 1.5f && ax > ay * 2.4f) return AXIS_HORIZONTAL;
            return AXIS_NONE;
        }
        if (ax > slop && ax > ay * 1.6f) return AXIS_HORIZONTAL;
        return AXIS_NONE;
    }

    /* ================= 横移返回 ================= */

    /** 位移比例门槛：拖过屏宽 32% 松手就返回（与 iOS 侧滑返回手感接近）。*/
    public static final float SWIPE_BACK_RATIO = 0.32f;
    /** 速度门槛（dp/s）：快速一划即使位移不够也返回。*/
    public static final float SWIPE_BACK_VELOCITY_DP = 900f;

    /** 松手是否算「返回上一页」。travelled 为已拖动的像素，velocityPx 为横向速度 px/s。*/
    public static boolean swipeBackRelease(float travelled, int widthPx, float velocityPx, float density) {
        if (widthPx <= 0) return false;
        if (travelled >= widthPx * SWIPE_BACK_RATIO) return true;
        float denom = density <= 0f ? 1f : density;
        return velocityPx / denom >= SWIPE_BACK_VELOCITY_DP;
    }

    /** 跟手阻尼：0.62，拖到底也不会整页飞出屏幕。*/
    public static float swipeBackFollow(float dx) {
        return dx * 0.62f;
    }

    /** 返回蒙层不透明度：0 → 0.38。*/
    public static float swipeBackScrim(float progress) {
        float p = progress < 0f ? 0f : (progress > 1f ? 1f : progress);
        return 0.38f * p;
    }

    /* ================= 预测性返回 ================= */

    /** API 33 起才有 OnBackInvokedDispatcher 的进度回调入口；34 起才有 onBackProgressed。*/
    public static boolean predictiveBackSupported(int sdk) {
        return sdk >= 33;
    }

    public static boolean predictiveBackProgressSupported(int sdk) {
        return sdk >= 34;
    }

    /** 页面跟着手指缩到 92%。*/
    public static float predictiveScale(float progress) {
        float p = clamp01(progress);
        return 1f - 0.08f * p;
    }

    /** 同时整体右移 12% 屏宽，形成「被推走」的观感。*/
    public static float predictiveTranslation(float progress, int widthPx) {
        return clamp01(progress) * 0.12f * Math.max(0, widthPx);
    }

    /** 角落收圆跟着进度走：0 → 0，1 → 24dp。*/
    public static float predictiveRadiusDp(float progress) {
        return clamp01(progress) * 24f;
    }

    /* ================= 底栏模糊 ================= */

    /** 抓背景时先缩到 1/8 再模糊，成本与效果都合适。*/
    public static int blurSample(int widthPx) {
        return widthPx > 0 && widthPx < 240 ? 4 : 8;
    }

    /**
     * 盒式模糊半径（采样图坐标系）。
     *
     * <p>v688 上调：v686 用的 {@code /90} 在实际浮条上只能取到 2，三遍下来等同十几个
     * 实际像素的糊，字还看得清，看上去更像「脏」而不是「磨砂」。改成 {@code /22}（下限 3、
     * 上限 12），1080 宽屏上取 6，才是 Mishka 那种把文字彻底化开的观感。
     */
    public static int blurRadius(int sampledWidth) {
        int r = sampledWidth / 22;
        if (r < 3) return 3;
        if (r > 12) return 12;
        return r;
    }

    /** 模糊背面是否需要刷新：滚动停下、切页、布局变化时各来一次就够。*/
    public static long blurRefreshDelayMs() {
        return 120L;
    }

    public static boolean blurSupported(int sdk) {
        return sdk >= 23;
    }

    /* ================= 底栏切页过渡 ================= */

    /** 切一页的基准时长：Mishka 的 pager 弹簧收干净大约就是 0.3s。*/
    public static final int TAB_SWITCH_MS = 300;
    /** 跨多页每多一页加一点时长，免得从首页直接点到「更多」快得像瞬移。*/
    public static final int TAB_SWITCH_STEP_MS = 70;
    /** 时长上限，跨三页也还在一口气能看完的范围内。*/
    public static final int TAB_SWITCH_MAX_MS = 520;

    /** 距离 → 时长：1 页 300ms，每多 1 页 +70ms，封顶 520ms。*/
    public static int tabSwitchDurationMs(int pages) {
        int n = pages < 1 ? 1 : pages;
        long ms = TAB_SWITCH_MS + (long) TAB_SWITCH_STEP_MS * (n - 1);
        return (int) Math.min(ms, TAB_SWITCH_MAX_MS);
    }

    /** 弹簧阻尼比：0.78 对应约 1% 的过冲（1200 宽屏约 12px），看得出弹一下又不露背景。*/
    private static final float SPRING_ZETA = 0.78f;
    /** 归一化角频率（时间轴按 0–1 折算），6.5 大约 300ms 收干净。*/
    private static final float SPRING_OMEGA = 6.5f;
    /** {@link #springRaw(float)} 在 t=1 的值，用来把落点归一到正好 1，否则收尾会跳一两个像素。*/
    private static final float SPRING_END = 1.0100344f;

    /**
     * 弹簧位移曲线（t ∈ [0,1]）：二阶欠阻尼阶跃响应，过冲后回收，收尾正好落在 1。
     *
     * <p>Mishka 那边是 Compose 的 {@code spring}（取的是 miuix 里随 pager 走的那套 spec），
     * 具体 stiffness / dampingRatio 在依赖库里拿不到；这里按「约 1% 过冲、0.3s 收干净」
     * 的观感重建同样的手感，参数要调就改上面三个常量。
     */
    public static float springProgress(float t) {
        return springRaw(clamp01(t)) / SPRING_END;
    }

    private static float springRaw(float t) {
        float wd = SPRING_OMEGA * (float) Math.sqrt(1f - SPRING_ZETA * SPRING_ZETA);
        float decay = (float) Math.exp(-SPRING_ZETA * SPRING_OMEGA * t);
        float phase = (float) Math.cos(wd * t)
                + SPRING_ZETA * SPRING_OMEGA / wd * (float) Math.sin(wd * t);
        return 1f - decay * phase;
    }

    /* ================= 底栏选中胶囊 ================= */

    /** 胶囊滑动时的最大拉伸：再长就盖到隔壁 tab 上了。*/
    public static final float PILL_MAX_STRETCH = 0.10f;
    /** 拉伸系数：一帧走过约 1/6 个格子宽就到顶，慢速滑过去几乎看不出。*/
    public static final float PILL_STRETCH_GAIN = 0.6f;

    /**
     * 胶囊跟随滑动时的横向拉伸（Mishka 那边是按速度把 scaleX 除以 {@code 1 - v*0.75}，
     * 也就是「越快的瞬间拉得越长」）。这里换成按每帧位移算，等价但不依赖动画内部速度。
     *
     * @param deltaPx     这一帧在横向上走了多少像素（正负都算）
     * @param cellWidthPx 单个 tab 的宽度，用来把像素归一
     * @return scaleX：1 = 原宽，最大 1 + {@link #PILL_MAX_STRETCH}
     */
    public static float pillStretch(float deltaPx, int cellWidthPx) {
        if (cellWidthPx <= 0) return 1f;
        float v = Math.abs(deltaPx) / cellWidthPx * PILL_STRETCH_GAIN;
        if (v > PILL_MAX_STRETCH) v = PILL_MAX_STRETCH;
        return 1f + v;
    }

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }
}
