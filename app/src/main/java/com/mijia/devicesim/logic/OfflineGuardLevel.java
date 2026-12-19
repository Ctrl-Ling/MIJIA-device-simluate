package com.mijia.devicesim.logic;

/**
 * 离线防线的健康档位。
 *
 * <p>体检页那一行「离线防线」原来把两个形状的命中数加在一起判（v623），
 * 结果 501 上明明挡住了却报「核心 1/2」—— 因为 501 的卡片侧靠
 * {@code (DeviceInfo, View)} 入口直挡，而 601 的卡片侧两个形状都没有、
 * 只能靠「建卡标记 + 纯函数改参」兜底。两条路是**互斥的两种实现**，
 * 不是同一条路上的两道工序，不能合并计数（v626）。
 *
 * <pre>
 *   ① 融合面板   subtitleDev &gt; 0
 *   ② 卡片侧     cardEntry &gt; 0  或  (cardMark &gt; 0 &amp;&amp; cardPure &gt; 0)
 * </pre>
 *
 * <p>纯函数、零依赖，方便直接跑单测。
 */
public final class OfflineGuardLevel {

    private OfflineGuardLevel() {
    }

    /** 融合面板那条挡住了没有。 */
    public static boolean fusion(boolean subtitleDev) {
        return subtitleDev;
    }

    /** 卡片侧挡住了没有：入口直挡，或建卡 + 纯函数兜底。 */
    public static boolean card(int cardEntry, int cardMark, int cardPure) {
        return cardEntry > 0 || (cardMark > 0 && cardPure > 0);
    }

    /** 卡片侧走的是哪条路，用于体检页文案。 */
    public static String cardRoute(int cardEntry, int cardMark, int cardPure) {
        if (cardEntry > 0) return "入口直挡";
        if (cardMark > 0 && cardPure > 0) return "建卡 + 改参兜底";
        return "两条都不通";
    }

    /** 核心层 0/1/2。 */
    public static int core(boolean subtitleDev, int cardEntry, int cardMark, int cardPure) {
        return (fusion(subtitleDev) ? 1 : 0) + (card(cardEntry, cardMark, cardPure) ? 1 : 0);
    }

    /** 缺了哪几条，逗号分隔；全都没缺返回空串。 */
    public static String missing(boolean subtitleDev, int cardEntry, int cardMark, int cardPure) {
        StringBuilder sb = new StringBuilder();
        if (!fusion(subtitleDev)) sb.append("融合面板副标题刷新");
        if (!card(cardEntry, cardMark, cardPure)) {
            if (sb.length() > 0) sb.append("、");
            sb.append("卡片副标题");
        }
        return sb.toString();
    }
}
