package com.mijia.devicesim.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 米家版本能力判定：哪些版本的场景/自动化编辑还能被模块接管。
 *
 * <p>背景（v593–v596 的静态排查结论）：11.11.601 做了一轮很激进的 R8 合并，场景系的类大面积被
 * 并进别的宿主，而且取数入口从「同步方法 + 单例」整体迁到「Flow + suspend」。把
 * {@code SpecSceneConfigRepository}（601 里是 {@code specscene.manager.OooOOOO}）与
 * {@code TcaDetailSelectViewModel}（{@code specscene.manager.o00oO0o}）的方法表扫完之后，
 * 确认**没有任何同步的注入点**：
 *
 * <ul>
 *   <li>{@code OooOOOO} 的取数出口全是 {@code (…, ContinuationImpl)} 的 suspend 方法；</li>
 *   <li>唯一的同步方法 {@code OooOo0o(Home, Set)} 是把 did 集合按类型分类计数；</li>
 *   <li>{@code o00oO0o} 的 {@code OooOO0o(List, je6)} 是把已有列表按分组 key 映射成选项，
 *       上游列表里没有模拟设备就补不进去；</li>
 *   <li>场景桥接层 {@code scene.bridge.OooO00o} 里那两个 {@code (String)->Device} 只是转发，
 *       {@code o0000O0O(String)} 又是「按 did 反查引用它的场景」，方向相反。</li>
 * </ul>
 *
 * <p>所以这一档版本上「给模拟设备建自动化时选不到设备」是**结构性限制**，不是没找对挂点。
 * 与其让用户在场景页里反复试，不如在体检页直接说清楚。设备控制主路径（首页卡片、详情页、
 * 融合面板、房间视图）不受影响，这条判定只管场景/自动化编辑。
 *
 * <p>阈值取 {@code 11.11.600}：501（{@code 11.11.501}）实测可用，601（{@code 11.11.601}）
 * 起是新的合并形态；更早的 {@code 11.10.7xx} 按字典序也在阈值之下，判为可用。
 *
 * <p>v605 对 501 补了一轮静态核对：{@code SpecSceneDeviceListViewModel#OooOOo0()}（无参返回
 * List）、仓库的 {@code o0000o0}/{@code o000000}/{@code o0ooOO0} 与 {@code o0000oO0}/
 * {@code o00000O0}/{@code o0Oo0oo}、{@code LocalDataResource#OooOoo0}、ViewModel 的
 * {@code o0OOo0OO}(did) / {@code o0OOoO0}(model) 字段全部在位，所以这一档「能选设备、能建场景、
 * 能回看」的判定成立。但它有一条和 601 相同的限制：能力列表要有内容，型号得是米家本地已配过
 * TCA 的 —— 501 上没法按 spec 现造（623 那套构造链用的是 {@code _m_j.aps$OooO00o} /
 * {@code _m_j.u2$OooO00o} 两个工厂，501 里这两个类不存在）。
 */
public final class MijiaCompat {

    /** 场景/自动化编辑开始无法接管的首个版本号。*/
    private static final int SCENE_BREAK_MAJOR = 11;
    private static final int SCENE_BREAK_MINOR = 11;
    private static final int SCENE_BREAK_PATCH = 600;

    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)");

    private MijiaCompat() {
    }

    /**
     * 场景/自动化编辑页能不能认出模拟设备。
     *
     * @param mijiaVersion 米家 {@code versionName}，允许带后缀（如 {@code 11.11.601}、
     *                     {@code 11.11.501(111115011)}）
     * @return {@code false} 表示当前版本不属于「已验证可用」；版本串认不出时返回 {@code true}
     *         —— 未知就按可用处理，不拿一个猜出来的结论去吓用户
     */
    public static boolean sceneEditorSupported(String mijiaVersion) {
        int[] v = parse(mijiaVersion);
        if (v == null) return true;
        if (v[0] != SCENE_BREAK_MAJOR) return v[0] < SCENE_BREAK_MAJOR;
        if (v[1] != SCENE_BREAK_MINOR) return v[1] < SCENE_BREAK_MINOR;
        return v[2] < SCENE_BREAK_PATCH;
    }

    /**
     * 601 及以后是否属于「挂点已找到、但还没真机验证」的一档（v603）。
     *
     * <p>v597–v602 一直把 601 记成「结构性无解」，v603 静态复查推翻了它：601 只是把选设备页的
     * 数据出口从同步列表换成了挂起函数链，**每个房间分组还在原来那个构造点拼出来**，
     * 模块改在那里补写模拟设备即可。因此 601 不该再显示「接不上」，但也不能声称实测通过。
     */
    public static boolean sceneEditorExperimental(String mijiaVersion) {
        int[] v = parse(mijiaVersion);
        if (v == null) return false;
        return v[0] == SCENE_BREAK_MAJOR && v[1] == SCENE_BREAK_MINOR && v[2] >= 601;
    }

    /**
     * 给体检页用的一句话结论；{@code null} 表示不用提示（版本可用或认不出）。
     */
    public static String sceneEditorNote(String mijiaVersion) {
        if (sceneEditorExperimental(mijiaVersion)) {
            // 601 是唯一拿到安装包、逐字节码核对过的那一版。11.11.700 / 703 这类同属「601 之后」
            // 的版本走同一个分支，但手上没有包，挂点是不是还在原处没法验证 —— 所以文案要分开，
            // 别让 700 的用户读到「601 把选设备页换成了挂起函数」还以为在说别人的事。
            int[] p = parse(mijiaVersion);
            int patch = p == null ? 601 : p[2];
            String head = patch == 601
                    ? "米家 11.11.601 把选设备页的取数换成了挂起函数，模块 v603 起改在房间分组拼装处补写模拟设备，"
                    + "v604/v605 又补上场景卡片回看与「触发/条件/动作」能力列表。"
                    : "你装的是米家 " + (mijiaVersion == null ? "" : mijiaVersion.trim())
                    + "，和 11.11.601 属于同一档（同一批 R8 重构），模块按在 601 上核出来的挂点处理，"
                    + "但这一版没有单独的安装包可核对，下面的边界按 601 的情况写，仅供参考。";
            return head
                    + "能力列表有一条硬限制：601 把仓库返回值从 gxo 包装换成了裸 ArrayList，"
                    + "模块没法给「米家本地没有该型号 TCA 配置」的型号现造条目 ——"
                    + "这类型号的能力页会是空的，换一个米家里已有配置的常见型号即可。"
                    + "还有一条是模块改不了的：米家场景的执行走云端 API"
                    + "（「执行场景」最终调 scene.api 的服务端接口），模拟设备云端并不存在，"
                    + "所以点执行不会真的下发到它 —— 能建、能存、能看，但动作要靠 HA 侧自动化。"
                    + "另外「编辑延时」那一页不会列出模拟设备：它只显示米家从云端模板里拿到的、"
                    + "确认有可用动作模板的设备，模拟设备不在云端模板里。要在延时里加动作，"
                    + "把动作挂在已选模拟设备的那一步上，别去延时页挑设备。"
                    + "这一档也还没在真机上跑通全流程，如果列表里仍然看不到模拟设备，"
                    + "把体检页「钩子命中」那几条发给作者；期间可以先在 HA 侧建自动化"
                    + "（模拟设备已经映射成 HA 实体），或走模块里的语音指令表。";
        }
        if (sceneEditorSupported(mijiaVersion)) return null;
        String v = mijiaVersion == null ? "" : mijiaVersion.trim();
        return "米家 " + v + " 起，场景/自动化编辑页的取数入口整体改成了挂起函数链，模块没有可靠的注入点，"
                + "给模拟设备建自动化时可能选不到它。设备控制不受影响 —— 首页卡片、详情页、融合面板、"
                + "房间视图都正常。想在这一版上做「某条件触发某动作」，改在 HA 侧建自动化"
                + "（模拟设备已经映射成 HA 实体），或走模块里的语音指令表。";
    }

    private static int[] parse(String versionName) {
        if (versionName == null) return null;
        Matcher m = VERSION.matcher(versionName);
        if (!m.find()) return null;
        try {
            return new int[]{
                    Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)),
            };
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
