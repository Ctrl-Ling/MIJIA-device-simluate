/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 18:24:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.os.Bundle;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.logic.BuildMarkStack;
import com.mijia.devicesim.logic.DeviceIds;
import com.mijia.devicesim.logic.OfflineGuardLevel;
import com.mijia.devicesim.logic.PropOnlineFill;
import com.mijia.devicesim.logic.PropStoreLocator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 系统「控制中心 → 融合设备中心」里的在线态修正（v585）。
 *
 * <p>大白话：模拟设备在米家 App 里在线可用，但下拉控制中心点开「融合设备中心」，
 * 那几张卡片仍显示<b>离线</b>。原因是融合设备中心根本不看我们在米家主进程里造的
 * {@code DeviceBean.isOnline} —— 它走的是米家另一条链路：
 * <pre>
 * 控制中心（com.miui.home 的融合面板）
 *   → ContentProvider 调用 content://com.xiaomi.smarthome.control_state
 *     （{@code MijiaStateProvider}，跑在米家的独立进程 ":widgetControl"）
 *   → {@code MijiaStateRequest#call(method, extras)}
 *       · 先用 HomeManager/DeviceManager 拼出 DeviceInfo 列表（假 did 这一层能进，
 *         因为本模块的设备列表钩子在每个米家进程里都会挂）；
 *       · 再联网调「设备在线态」接口，拿回 list[{did, is_online, name}]；
 *       · 最后 {@code ControlDataUtils#OoooOOo(Context, List, Map, Map)} 把
 *         在线表 / 名字表刷进卡片模型。
 * </pre>
 * 假设备是本地造的 did，云端当然不认，在线表里没有它 → 卡片一律按离线渲染。
 *
 * <p>所以修法不用碰系统控制中心，也不用新增进程作用域：在米家进程里把这两张表的
 * 假 did 补齐就行 —— 开启且「在线」的模拟设备写 {@code 1}，关掉在线的写 {@code 0}
 * （这样「设备设为离线」这个开关在融合设备中心里同样生效，语义和米家 App 一致）。
 *
 * <p>只改入参里的两份 Map，不动列表、不动返回值；撞不上类名/方法名时静默降级，
 * 离线显示退化成今天的样子，不会让真实设备出问题。
 */
public final class ControlCenterStateHook {

    private static final String GROUP = "control-center";

    /**
     * 控制中心/融合面板的卡片模型工具类（Os4 也在这个类里）。
     *
     * <p>v629 勘误：这里原来写的是「名字未混淆」，只对 501 成立。601 上整个类被 R8 改了名 ——
     * 反编译 601 的 classes10 里找不到 {@code ControlDataUtils} 这个 descriptor，只剩
     * {@code ControlDataUtils$updateChangeDevice$1$1} 这类内部类还带着原前缀（内部类名没跟着改）。
     * 所以这一层在 601 上从来没挂上过，是 {@link #CL_DEVICE_API 云端批量查在线} 那条在兜。
     *
     * <p>处理办法：先探类在不在，不在就记一条 SKIP 说明原因，别再报 FAIL ——
     * 一条永远红的「钩子命中」只会教人忽略红点。
     */
    private static final String CL_DATA_UTILS = "com.xiaomi.smarthome.control.ControlDataUtils";
    /**
     * 在线态刷新口：{@code updateChangeDevice(Context, List<DeviceInfo>, Map<did,Integer>, Map<did,String>)}。
     * 混淆名 {@code OoooOOo}；同名还有一个 {@code (Context, DeviceInfo, Map, Map, rx5)} 的 5 参数重载，
     * 这里靠 4 参数形状区分。
     */
    private static final String M_UPDATE_DEVICE = "OoooOOo";

    /** 控制中心取数入口，只用来打点诊断（不动返回值）。*/
    private static final String CL_STATE_REQUEST = "com.xiaomi.smarthome.control.MijiaStateRequest";
    private static final String M_CALL = "call";

    /**
     * 在线态的真正上游：云端「批量查在线」接口 {@code DeviceApi.getDeviceOnline(Context, Collection, cb)}。
     * 控制中心、桌面卡片、米家的控制中心页都从这一个响应里读 is_online，所以在这里补假 did
     * 比只补下游那张表更稳（OS4 卡片模型、SpecStateUpdater 都会跟着拿到在线）。
     */
    private static final String CL_DEVICE_API = "com.xiaomi.smarthome.device.api.DeviceApi";
    private static final String M_GET_ONLINE = "getDeviceOnline";

    /**
     * 展开卡片那一层：{@code MiJiaControlViewHostService#onCreateViewByDeviceInfo} 拿到
     * 单台设备的在线结果后，会直接 {@code Device#toggleOnline(is_online != 0)} 把本地
     * DeviceBean 的在线标记改掉 —— 云端不认识假 did，于是一展开就变成「设备离线」。
     * 这里对模拟设备的 did 一律保持模块里的在线开关，别让展开动作把状态改回去。
     */
    private static final String CL_DEVICE = "com.xiaomi.smarthome.device.Device";
    private static final String M_TOGGLE_ONLINE = "toggleOnline";

    /**
     * 展开卡片的副标题（v606）：{@code updateSubTitle(DeviceInfo, Device, View)}。
     *
     * <p>601 的字节码把这条链读透了，结论和 v585 猜的不一样 —— <b>不是</b> toggleOnline
     * 把在线标记改了，而是副标题自己算了一遍：
     * <pre>
     * p0 = DeviceInfo.getPrivateData() → "mijiaParams" → {h, o} 是否非空
     * p0 == true  → 直接返回空副标题，什么都不显示
     * p0 == false → 按 isOnlineAdvance() / pid==6 / spec / model 判，最后拼 " | 离线"
     * </pre>
     * {@code p0} 就是「这个设备的 DeviceInfo 带不带云端下发的 mijiaParams」。真机都有，
     * 所以副标题一进方法就短路返回空 —— 不是判断对了才不显示，是压根没走到判断。
     * 模拟设备的 DeviceInfo 是米家本地按假 did 拼的，没有云端 privateData，短路失效，
     * 下面那串判定就裸奔出来：{@code pid != 6}（6 = PID_BLUETOOTH）直接判离线，
     * 于是<b>非蓝牙类模拟设备一展开就写「设备离线」</b>，与在线开关无关。
     *
     * <p>所以不去动那些判定（它们对真机是有意义的），只在模拟设备「模块里是在线」时
     * 提前结束这次副标题刷新，让卡片保留空白副标题。设备被设成离线时照常显示。
     */
    private static final String[] CL_SUBTITLE_HOSTS = {
            "com.xiaomi.smarthome.fusion.MiJiaControlViewHostService",
            "com.xiaomi.smarthome.control.card.ControlViewHostService",
    };
    private static final String M_UPDATE_SUBTITLE = "updateSubTitle";
    /** 601 的混淆名。*/
    private static final String M_UPDATE_SUBTITLE_601 = "OooOOo0";
    /** 501 融合面板的混淆名 —— 同一个 (DeviceInfo, Device, View) 形状，名字换了。*/
    private static final String M_UPDATE_SUBTITLE_501 = "o0000OOo";
    /** 501 控制中心卡片的混淆名 —— 只有 (DeviceInfo, View)，不带 Device。*/
    private static final String M_UPDATE_SUBTITLE_501_CARD = "o00000oO";

    /**
     * 601 控制中心卡片<b>另一条</b>副标题路径（v615）：{@code createCardRoot} 系列的
     * {@code OooO0o0(DeviceInfo, int, boolean, boolean)View}。
     *
     * <p>v610 曾判定「601 的卡片 host 没有副标题刷新路径」，依据是
     * {@code computeSubtitleOutcome$control_cards_release} 零调用点。那个方法确实是死代码，
     * 但教训是<b>只查了一个名字</b>：编译器把它的逻辑内联进了 {@code OooO0o0}，
     * 方法体里直接 {@code invoke-static _m_j.np3.OooO00o(...)} 拼副标题。
     * {@code OooO0o0} 在 classes10 有 2 处调用，是活的，所以 601 的卡片照样会写「设备离线」。
     *
     * <p>它返回 View（卡片根视图），不能 {@code setResult(null)}。所以分两步：
     * 入口 hook 记下「这次是不是模拟设备」，拼接纯函数那一层把离线参数按下去。
     */
    private static final String CL_CARD_HOST_601 = "com.xiaomi.smarthome.control.card.ControlViewHostService";
    private static final String M_CARD_ROOT_601 = "OooO0o0";
    /**
     * 601 的副标题拼接纯函数（host 的 Companion）：{@code (boolean hide, boolean useFirst,
     * String a, String b, Object offline, String suffix) -> qp3}。字节码与 {@code _m_j.s1a.OooO00o}
     * 逐条同构：{@code areEqual(offline, Boolean.FALSE)} 才不拼 {@code " " + suffix}。
     */
    /** 融合面板 host：它有第三条副标题路径（JSON 渲染），不走 updateSubTitle 也不走纯函数（v627）。 */
    private static final String CL_FUSION_HOST_601 = "com.xiaomi.smarthome.fusion.MiJiaControlViewHostService";
    /** 融合面板的 JSON 建卡入口：{@code (DeviceInfo, JSONObject, int, boolean, boolean)View}。 */
    private static final String M_CARD_ROOT_JSON_601 = "OooO0OO";
    /** 融合面板的 JSON 副标题刷新：{@code (View, JSONObject)void}，体内自己拼「 | 设备离线」。 */
    private static final String M_FUSION_SUBTITLE_JSON = "OooOOo";
    /**
     * 501 的同一对方法（v630 补）：{@code OoooOoO(DeviceInfo, JSONObject, int, boolean, boolean)View}
     * 是建卡入口，副标题刷写叫 {@code o0000Oo0(JSONObject, View)} —— <b>参数顺序和 601 正好相反</b>
     * （601 是 {@code (View, JSONObject)}），所以 v627/v628 那条形状在 501 上一个都不命中。
     *
     * <p>为什么非补不可：501 的 JSON 建卡不走 {@code o00000oO(DeviceInfo, View)} 那个入口，
     * 而是 {@code OoooOoO → o0000OOO(图) / o0000Oo(标题) / o0000Oo0(副标题)} 自己刷，
     * 所以「入口直挡」在这一支上救不了它。
     *
     * <p>501 的 {@code o0000Oo} 是标题（读 {@code title.value}），{@code o0000Oo0} 才是副标题
     * （读 {@code subTitle} 数组、" | " 串起来，再读 {@code commonInfo.isOnline}）—— 由
     * classes20 的字节码逐条核过，不是按名字猜的。
     */
    private static final String M_CARD_ROOT_JSON_501 = "OoooOoO";
    private static final String M_FUSION_SUBTITLE_JSON_501 = "o0000Oo0";
    /**
     * 623 的同一对方法（v631 补，拿到 11.10.623 的包之后核的）：建卡入口
     * {@code OoooOOo(DeviceInfo, JSONObject, int, boolean, boolean)View}，副标题刷写
     * {@code o0000OO0(JSONObject, View)} —— <b>参数顺序跟 501 一样，名字全换了</b>。
     *
     * <p>为什么单独列名字：这一版名字既不是 601 的 {@code OooO0OO / OooOOo}，也不是 501 的
     * {@code OoooOoO / o0000Oo0}，按名一个都不中，只能落到空名形状兜底；而兜底会把
     * {@code o0000OO}（标题，读 {@code title.value}）一起挂上。挂标题无害（只改
     * {@code commonInfo.isOnline}，且栈判空），但按名先挂上更准，也不用整类扫一遍。
     *
     * <p>取证：{@code tools/mijia_string_refs.py hookapk/mijia-11.10.623.apk 0x7f0c051d} 只报两处
     * —— {@code o0000O(DeviceInfo, Device, View)}（融合面板副标题）与 {@code o0000OO0}（JSON 副标题），
     * 标题那支不写这句文案。
     */
    private static final String M_CARD_ROOT_JSON_623 = "OoooOOo";
    private static final String M_FUSION_SUBTITLE_JSON_623 = "o0000OO0";
    private static final String CL_SUBTITLE_PURE_601 = "_m_j.np3";
    /** 副标题纯函数的所有已知落点，按版本从新到旧。 */
    private static final String[] CL_SUBTITLE_PURE_CANDIDATES = {
            CL_SUBTITLE_PURE_601,
            // 501：卡片侧与融合侧各有一个内部类实现同一段拼接
            "com.xiaomi.smarthome.control.card.ControlViewHostService$OooO00o",
            "com.xiaomi.smarthome.fusion.MiJiaControlViewHostService$OooO0O0",
    };
    /** 601 上属性仓库被 R8 改成的名字。{@code OooOO0(did, key)} 就是「读一条属性」。 */
    private static final String CL_PROP_STORE_601 = "_m_j.y4f";
    /** 501 上同一个类的真名（没混淆）。 */
    private static final String CL_PROP_STORE_501 = "com.xiaomi.smarthome.state.SmartHomePropManager";
    private static final String M_PROP_GET = "OooOO0";
    /** 同上的「按 Device 读一条属性」重载：{@code OooO(Device, key)}，实现与 OooOO0 同构。 */
    private static final String M_PROP_GET_DEVICE = "OooO";
    private static final String M_SUBTITLE_PURE = "OooO00o";

    private static final AtomicBoolean sLogged = new AtomicBoolean();
    private static final AtomicBoolean sSubtitleLogged = new AtomicBoolean();
    private static final AtomicBoolean sCardSubtitleLogged = new AtomicBoolean();
    /** 已经包过的回调类，防止同一次会话里反复挂 onSuccess。*/
    private static final Set<String> sWrapped = ConcurrentHashMap.newKeySet();
    /**
     * 「当前这次建卡是不是模拟设备」。建卡入口有 {@code DeviceInfo}、纯函数没有 did，
     * 两者同线程同步调用，所以用 ThreadLocal 把判定递进去。
     */
    /**
     * 601 卡片建卡入口的标记栈（v618）。
     *
     * <p>v615 起这里是个单值 ThreadLocal：before 里 set(TRUE)、after 里无条件 remove。
     * 问题在嵌套 —— 外层正在建一台在线模拟设备的卡（TRUE），过程中又调一次同一个入口
     * 去建别的卡，内层的 after 会把外层的 TRUE 一起清掉，回到外层后
     * {@link #FORCE_CARD_ONLINE} 就不再把离线参数按成 FALSE，副标题照样写「设备离线」。
     * 601 上 {@code createCardRoot$default} 与 {@code OooO0o} 各调一次 {@code OooO0o0}，
     * 嵌套不是假想。
     *
     * <p>换成栈：每层入栈本层判定，出栈只恢复上一层；栈空就把整个 ThreadLocal remove，
     * 不把值留给线程池里的下一次调用。
     */
    private static final ThreadLocal<BuildMarkStack> sCardBuildStack = new ThreadLocal<>();
    /** 「prop.online 已接管」只打一次，避免每台设备每次读属性都刷一行。 */
    private static final java.util.concurrent.atomic.AtomicBoolean sPropOnlineLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 同上，Device 重载那一侧单独记一次。 */
    private static final java.util.concurrent.atomic.AtomicBoolean sPropOnlineDevLogged =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private ControlCenterStateHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;
        // 本版离线防线有几个点靠「宽松形状」活下来的（v628）——
        // 换版本时这一行是唯一能看出「签名漂移了但还挂着」的地方
        int looseBefore = HookSniper.looseHits();

        // 601 上这个类被整体改过名（见 CL_DATA_UTILS 的注释），先探一下再挂：
        // 不在就明说原因，别让体检页常年挂一条无法处理的 FAIL。
        int patched = 0;
        if (HookUtil.findClassQuiet(CL_DATA_UTILS, cl) == null) {
            HookReport.skip(GROUP, "ctrlOnlineTable",
                    "这一版没有 " + CL_DATA_UTILS + "（601 起被 R8 改名，只剩内部类带原前缀），"
                            + "控制中心在线表这一层不参与，在线态由云端批量查在线接口接管");
        } else {
            patched = HookSniper.hook(cl, GROUP, CL_DATA_UTILS, new String[]{M_UPDATE_DEVICE},
                    HookSniper.Shape.of(null, "Context", "List", "Map", "Map"), PATCH);
        }
        int upstream = HookSniper.hook(cl, GROUP, CL_DEVICE_API, new String[]{M_GET_ONLINE},
                HookSniper.Shape.of(null, "Context", "Collection", null), CLOUD_ONLINE);
        int guard = HookSniper.hook(cl, GROUP, CL_DEVICE, new String[]{M_TOGGLE_ONLINE},
                HookSniper.Shape.of(null, "boolean"), GUARD_ONLINE);
        int probed = HookSniper.hookOptional(cl, GROUP, CL_STATE_REQUEST, new String[]{M_CALL},
                HookSniper.Shape.of("Bundle", "String", "Bundle"), PROBE);

        // 两个形状分开计：它们覆盖的是两条不同的路径，健康判定也不一样（v626）
        //   (DeviceInfo, Device, View) → 融合面板的副标题刷新
        //   (DeviceInfo, View)         → 501 控制中心卡片的副标题刷新
        int subtitleDev = 0;
        int subtitleCard = 0;
        for (String host : CL_SUBTITLE_HOSTS) {
            // 全部用 hookOptional：四个组合本来就是「有的有、有的没有」，
            // 缺一个属于版本差异而不是故障，不该在体检页刷 FAIL：
            //   601 融合面板有 (DeviceInfo, Device, View)
            //   601 卡片两个形状都没有（它走 OooO0o0 那条，见下面 v615 段）
            //   501 融合面板有 (DeviceInfo, Device, View)，卡片 host 有 (DeviceInfo, View)
            // 必须 strictOf：OooOOo0 / o0000OOo / o00000oO 都是被反复复用的短混淆名，
            // 别的类上同名的有 (AtomicBoolean,bxa,View)Unit / (I,View)V / (Throwable)V 之类，
            // 宽松兜底会按名硬挂上去，然后对 Unit 返回值 setResult(null)
            int byName = HookSniper.hookOptional(cl, GROUP, host,
                    new String[]{M_UPDATE_SUBTITLE, M_UPDATE_SUBTITLE_601, M_UPDATE_SUBTITLE_501},
                    HookSniper.Shape.looseOf("void", "DeviceInfo", "Device", "View"), SKIP_SUBTITLE);
            // 名字挂上了就不再补形状扫描 —— hookOnce 虽然会去重，但每次仍会记一条
            // 「命中 N 个但都已经挂过」的 SKIP，体检页上白白多出一行。
            // 只有按名一个都没中时，才用「空名字 + 纯形状」兜底（resolve() 会扫全类）。
            if (byName == 0) {
                byName = HookSniper.hookOptional(cl, GROUP, host, new String[0],
                        HookSniper.Shape.looseOf("void", "DeviceInfo", "Device", "View"), SKIP_SUBTITLE);
            }
            subtitleDev += byName;

            // 501 的控制中心卡片是另一个形状：(DeviceInfo, View)，没有 Device
            int byNameCard = HookSniper.hookOptional(cl, GROUP, host,
                    new String[]{M_UPDATE_SUBTITLE, M_UPDATE_SUBTITLE_501_CARD},
                    HookSniper.Shape.looseOf("void", "DeviceInfo", "View"), SKIP_SUBTITLE);
            if (byNameCard == 0) {
                byNameCard = HookSniper.hookOptional(cl, GROUP, host, new String[0],
                        HookSniper.Shape.looseOf("void", "DeviceInfo", "View"), SKIP_SUBTITLE);
            }
            subtitleCard += byNameCard;
        }
        int subtitle = subtitleDev + subtitleCard;

        if (subtitle > 0) {
            HookReport.ok(GROUP, "subtitle", "展开卡片不再给在线模拟设备写「设备离线」（副标题刷新已跳过 "
                    + subtitle + " 处：融合面板 " + subtitleDev + " / 卡片 " + subtitleCard + "）");
        }

        // 601 卡片的第二条路径（v615）：入口标记 + 纯函数改参数，两个都挂上才有意义。
        // 只挂到一个就是半套，宁可记 SKIP 也不要在体检页报 OK 骗人。
        int cardMark = HookSniper.hookOptional(cl, GROUP, CL_CARD_HOST_601,
                new String[]{M_CARD_ROOT_601},
                HookSniper.Shape.looseOf("View", "DeviceInfo", "int", "boolean", "boolean"),
                MARK_CARD_BUILDING);
        // 名字换了也还能命中：601 的 card host 上 (DeviceInfo, int, boolean, boolean)View 只此一个，
        // 空名字 = 纯形状扫描（resolve() 在名字一个都不中时才会走这条路）
        if (cardMark == 0) {
            cardMark = HookSniper.hookOptional(cl, GROUP, CL_CARD_HOST_601, new String[0],
                    HookSniper.Shape.looseOf("View", "DeviceInfo", "int", "boolean", "boolean"),
                    MARK_CARD_BUILDING);
        }
        //
        // 纯函数的位置每个版本都不一样，501 和 601 就完全不是一回事（v626 才发现）：
        //   601 → 独立的 _m_j.np3（返回 _m_j.qp3）
        //   501 → 卡片 host 的内部类 ControlViewHostService$OooO00o（返回 OooO0O0）
        //   501 → 融合 host 的内部类 MiJiaControlViewHostService$OooO0O0（返回 OooO0OO）
        // 501 上这条其实不是必需的（subtitleCard 已经把 o00000oO 挡住了，纯函数不会被调到），
        // 但挂上不多余 —— FORCE_CARD_ONLINE 的 before 第一步是栈判空，不在建卡栈里直接返回。
        int cardPure = 0;
        for (String pure : CL_SUBTITLE_PURE_CANDIDATES) {
            Class<?> pureCls = HookUtil.findClassQuiet(pure, cl);
            if (pureCls == null) continue;
            int hit = HookSniper.hookOnClassOptional(pureCls, GROUP, new String[]{M_SUBTITLE_PURE},
                    HookSniper.Shape.looseOf(null, "boolean", "boolean", "String", "String", "Object", "String"),
                    FORCE_CARD_ONLINE);
            if (hit == 0) {
                hit = HookSniper.hookOnClassOptional(pureCls, GROUP, new String[0],
                        HookSniper.Shape.looseOf(null, "boolean", "boolean", "String", "String", "Object", "String"),
                        FORCE_CARD_ONLINE);
            }
            cardPure += hit;
        }
        //
        // 第三条路径（v627）：融合面板的 JSON 渲染。
        // updateSubTitle 那条被 SKIP 挡住、纯函数那条被改参挡住，但融合面板还有一支
        // 「云端下发 JSON → 自己拼副标题」的建卡路径：
        //   createCardRootFromJson$default ─┐
        //                                    ├→ OooO0OO(DeviceInfo, JSONObject, I, Z, Z)
        //   OooO0o0(DeviceInfo, JSONObject, Device, I, Z) ─┘        │
        //                                    └→ OooOOo(View, JSONObject) → setText(value + " | 设备离线")
        // 这里判离线的条件是 `!Objects.equals(commonInfo.isOnline, FALSE)`：比 s1a 那套宽松
        // （null 也不拼），所以只要 JSON 里 isOnline 是 false 就照样写离线。
        // 副标题那层没有 did 参数，只能靠外层建卡入口在栈上打标记，两层配对才有意义。
        int cardJson = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
                new String[]{M_CARD_ROOT_JSON_601},
                HookSniper.Shape.looseOf("View", "DeviceInfo", "JSONObject", "int", "boolean", "boolean"),
                MARK_CARD_BUILDING);
        if (cardJson == 0) {
            cardJson = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601, new String[0],
                    HookSniper.Shape.looseOf("View", "DeviceInfo", "JSONObject", "int", "boolean", "boolean"),
                    MARK_CARD_BUILDING);
        }
        // 501 的入口名字不同（OoooOoO），形状与 601 完全一致（DeviceInfo, JSONObject, int, boolean, boolean）
        if (cardJson == 0) {
            cardJson = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
                    new String[]{M_CARD_ROOT_JSON_501},
                    HookSniper.Shape.looseOf("View", "DeviceInfo", "JSONObject", "int", "boolean", "boolean"),
                    MARK_CARD_BUILDING);
        }
        // 623：入口叫 OoooOOo，与 601/501 都不同（v631）
        if (cardJson == 0) {
            cardJson = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
                    new String[]{M_CARD_ROOT_JSON_623},
                    HookSniper.Shape.looseOf("View", "DeviceInfo", "JSONObject", "int", "boolean", "boolean"),
                    MARK_CARD_BUILDING);
        }
        int jsonOnline = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
                new String[]{M_FUSION_SUBTITLE_JSON},
                HookSniper.Shape.looseOf("void", "View", "JSONObject"),
                FORCE_JSON_ONLINE);
        if (jsonOnline == 0) {
            jsonOnline = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601, new String[0],
                    HookSniper.Shape.looseOf("void", "View", "JSONObject"),
                    FORCE_JSON_ONLINE);
        }
        // v630：501 这一对方法参数顺序相反（(JSONObject, View)），上面的形状一个都不命中。
        // 601 的 host 里没有 (JSONObject, View)V（classes11 核过），所以不会重复挂。
        if (jsonOnline == 0) {
            jsonOnline = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
                    new String[]{M_FUSION_SUBTITLE_JSON_501},
                    HookSniper.Shape.looseOf("void", "JSONObject", "View"),
                    FORCE_JSON_ONLINE);
        }
        // 623：副标题叫 o0000OO0（501 是 o0000Oo0，差一个大小写），按名先挂，避免兜底连标题一起扫
        if (jsonOnline == 0) {
            jsonOnline = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
                    new String[]{M_FUSION_SUBTITLE_JSON_623},
                    HookSniper.Shape.looseOf("void", "JSONObject", "View"),
                    FORCE_JSON_ONLINE);
        }
        if (jsonOnline == 0) {
            jsonOnline = HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601, new String[0],
                    HookSniper.Shape.looseOf("void", "JSONObject", "View"),
                    FORCE_JSON_ONLINE);
        }
        if (cardJson > 0 && jsonOnline > 0) {
            HookReport.ok(GROUP, "cardJson",
                    "融合面板 JSON 渲染的副标题已接管（在线模拟设备不再拼「设备离线」，"
                            + "建卡入口 " + cardJson + " 处 / 副标题刷新 " + jsonOnline + " 处）");
        } else if (cardJson > 0 || jsonOnline > 0) {
            HookReport.skip(GROUP, "cardJson",
                    "JSON 渲染路径只挂到一半（建卡入口 " + cardJson + " 处 / 副标题刷新 " + jsonOnline + " 处），本版不生效");
        }

        if (cardMark > 0 && cardPure > 0) {
            HookReport.ok(GROUP, "cardSubtitle", "控制中心卡片副标题已接管（在线模拟设备不再拼「设备离线」）");
        } else if (cardMark > 0 || cardPure > 0) {
            HookReport.skip(GROUP, "cardSubtitle",
                    "卡片副标题只挂到一半（建卡入口 " + cardMark + " 处 / 拼接函数 " + cardPure + " 处），本版不生效");
        }
        // 最根本的一层（v619）：模拟设备的 prop.online 直接由模块回答「在线」。
        // 上面那两条（副标题刷新跳过 / 卡片纯函数改参）都是按入口逐个堵，改名就失效；
        // 这里是所有属性读取的总闸，23 处 const-string "prop.online" 全走它。
        //
        // 但这个总闸的类名每个版本都不一样（v621 才发现）：
        //   501 → com.xiaomi.smarthome.state.SmartHomePropManager#Oooo00O(did,key)，106 处调用
        //   601 → 同一个类被 R8 改名成 _m_j.y4f#OooOO0(did,key)，97 处调用
        // 硬编码任何一个名字都只能在那一版生效，所以这里改成「按候选类名逐个试、存在才挂」。
        int propOnline = 0;
        int propOnlineDev = 0;
        StringBuilder propWhere = new StringBuilder();
        for (String store : propStoreCandidates(cl)) {
            Class<?> storeCls = HookUtil.findClassQuiet(store, cl);
            // 类不存在就别挂 —— hookOptional 会记一条「类尚未加载」的 SKIP，纯属噪音
            if (storeCls == null) continue;
            int hit = HookSniper.hookOnClassOptional(storeCls, GROUP,
                    new String[]{M_PROP_GET},
                    HookSniper.Shape.strictOf("Object", "String", "String"), FILL_PROP_ONLINE);
            if (hit == 0) {
                // 名字换了也还能命中：这个类上 (String,String)Object 只有「读一条属性」这一个
                hit = HookSniper.hookOnClassOptional(storeCls, GROUP, new String[0],
                        HookSniper.Shape.strictOf("Object", "String", "String"), FILL_PROP_ONLINE);
            }
            // 同一个入口还有「按 Device 读」的重载（501 是 OooOooo、601 是 OooO），
            // 卡片属性解析与 spec 属性读取都走它，只补前面那个会漏掉一半
            int hitDev = HookSniper.hookOnClassOptional(storeCls, GROUP,
                    new String[]{M_PROP_GET_DEVICE},
                    HookSniper.Shape.strictOf("Object", "Device", "String"), FILL_PROP_ONLINE_DEVICE);
            if (hitDev == 0) {
                hitDev = HookSniper.hookOnClassOptional(storeCls, GROUP, new String[0],
                        HookSniper.Shape.strictOf("Object", "Device", "String"), FILL_PROP_ONLINE_DEVICE);
            }
            if (hit > 0 || hitDev > 0) {
                propOnline += hit;
                propOnlineDev += hitDev;
                if (propWhere.length() > 0) propWhere.append("、");
                propWhere.append(store);
            }
        }
        if (propOnline > 0 && propOnlineDev > 0) {
            HookReport.ok(GROUP, "propOnline", "模拟设备的在线属性由模块直接回答（两个读取入口都已接管：" + propWhere + "）");
        } else if (propOnline > 0 || propOnlineDev > 0) {
            HookReport.ok(GROUP, "propOnline", "在线属性已接管 "
                    + (propOnline + propOnlineDev) + " 个读取入口（另一个形状本版没找到：" + propWhere + "）");
        } else {
            HookReport.skip(GROUP, "propOnline", "属性仓库里没找到读一条属性的入口，这一层本版不生效");
        }

        // 四道防线分两层看，别把「加强层没中」当成「没修好」：
        //
        //   核心层 —— 直接决定用户看到的「设备离线」会不会消失
        //     ① 副标题刷新跳过（SKIP_SUBTITLE）：融合面板 / 卡片 host 的 updateSubTitle 整个不跑
        //     ② 卡片纯函数改参（MARK_CARD_BUILDING + FORCE_CARD_ONLINE）：601 卡片的第二条路径，
        //        在 _m_j.np3.OooO00o 里把离线参数按成 Boolean.FALSE
        //   这两条都在 UI 入口处，**不经过属性仓库**，所以就算 v619–v621 那层完全没挂上，
        //   只要 ①② 在，卡片也不会写「设备离线」。
        //
        //   加强层 —— 覆盖其它读 prop.online 的地方（详情页状态、首页卡片在线点等）
        //     ③ 属性读取 (did, key)
        //     ④ 属性读取 (Device, key)
        //   这层依赖属性仓库的类名，换版本最容易失效；失效的后果是「别处不同步」，
        //   不是「卡片显示离线」。
        // ① 融合面板的副标题刷新（(DeviceInfo, Device, View)）
        // ② 卡片侧：要么它的刷新入口本来就认得到（501 的 (DeviceInfo, View)），
        //    要么走「建卡标记 + 纯函数改参」这条兜底（601 卡片 host 两个形状都没有）。
        //    v623 只认后者，导致 501 上明明挡住了却报「核心 1/2」（v626 修）。
        // 判定口径抽到 logic/OfflineGuardLevel，第 16 组单测盯着它。
        int looseUsed = HookSniper.looseHits() - looseBefore;
        String looseNote = looseUsed > 0
                ? "；其中 " + looseUsed + " 处靠宽松形状兜底（方法名在、签名与 601 不一致，已按插参数规则挂上）"
                : "";
        int core = OfflineGuardLevel.core(subtitleDev > 0, subtitleCard, cardMark, cardPure);
        Log.d("离线防线卡片侧：" + OfflineGuardLevel.cardRoute(subtitleCard, cardMark, cardPure)
                + "（入口 " + subtitleCard + " / 建卡 " + cardMark + " / 改参 " + cardPure + "）");
        int extra = (propOnline > 0 ? 1 : 0) + (propOnlineDev > 0 ? 1 : 0);
        if (core == 2 && extra == 2) {
            HookReport.ok(GROUP, "offlineGuard",
                    "离线防线已完整就位（核心 2/2 · 加强 2/2）" + looseNote);
        } else if (core == 2) {
            StringBuilder miss = new StringBuilder();
            if (propOnline <= 0) miss.append("属性读取 (did,key)");
            if (propOnlineDev <= 0) {
                if (miss.length() > 0) miss.append("、");
                miss.append("属性读取 (Device,key)");
            }
            // 核心两条都在 —— 用户报的「点开卡片写设备离线」已经修好，加强层缺了只影响别处
            HookReport.ok(GROUP, "offlineGuard",
                    "卡片副标题防线已就位（核心 2/2）；加强层 " + extra + "/2 未命中（缺 " + miss
                            + "），详情页等处的在线状态可能不同步");
        } else {
            String miss = OfflineGuardLevel.missing(subtitleDev > 0, subtitleCard, cardMark, cardPure);
            HookReport.skip(GROUP, "offlineGuard",
                    "核心防线 " + core + "/2（缺 " + miss + "）—— 卡片仍可能写「设备离线」，"
                            + "说明这一版把这几处方法的形状改了");
        }

        if (guard > 0) {
            HookReport.ok(GROUP, "online", "展开卡片不再把模拟设备改成离线（toggleOnline 已守住）");
        } else if (upstream > 0) {
            HookReport.ok(GROUP, "online", "云端在线表已接管（假 did 一律按模块里的在线开关回填）");
        } else if (patched > 0) {
            HookReport.ok(GROUP, "online", "融合面板在线态已接管（补 online 表 " + patched + " 处）");
        } else {
            HookReport.skip(GROUP, "online", "没找到在线态挂点，融合面板仍按云端状态显示");
        }
        if (probed > 0) {
            HookReport.ok(GROUP, "probe", "控制中心取数入口已打点");
        }
    }

    /**
     * 云端在线查询的入参回调：在它的 onSuccess 前把假 did 并进 {@code list}。
     * 响应结构 {@code {"list":[{"did":..,"is_online":1,"name":..}]}}，下游按 did 建表。
     */
    private static final XC_MethodHook CLOUD_ONLINE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args.length < 3 || param.args[2] == null) return;
                wrapCallback(param.args[2]);
            } catch (Throwable t) {
                Log.d(GROUP + " 包在线回调失败（已忽略）：" + t);
            }
        }
    };

    private static void wrapCallback(Object cb) {
        Class<?> c = cb.getClass();
        if (!sWrapped.add(c.getName())) return;
        for (Method m : c.getDeclaredMethods()) {
            if (!"onSuccess".equals(m.getName()) || m.getParameterCount() != 1) continue;
            try {
                XposedBridge.hookMethod(m, MERGE_ONLINE);
            } catch (Throwable t) {
                Log.d(GROUP + " 挂 onSuccess 失败：" + m + " " + t);
            }
        }
    }

    private static final XC_MethodHook MERGE_ONLINE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object arg = param.args.length > 0 ? param.args[0] : null;
                if (!(arg instanceof JSONObject)) return;
                JSONObject resp = (JSONObject) arg;
                JSONArray list = resp.optJSONArray("list");
                if (list == null) {
                    list = new JSONArray();
                    resp.put("list", list);
                }
                Set<String> known = new HashSet<>();
                for (int i = 0; i < list.length(); i++) {
                    JSONObject o = list.optJSONObject(i);
                    if (o != null) known.add(o.optString("did"));
                }
                SimConfig cfg = ConfigRepository.current();
                if (cfg == null || cfg.devices == null) return;
                int added = 0;
                int fixed = 0;
                for (SimDevice d : cfg.devices) {
                    if (d == null || !d.enabled || d.did == null || d.did.isEmpty()) continue;
                    int want = d.online ? 1 : 0;
                    if (known.contains(d.did)) {
                        // 云端有时会回一条 is_online=0 的占位（设备不存在/不在线），
                        // 展开卡片只读 list[0]，所以这里必须就地改掉，不能只追加
                        for (int i = 0; i < list.length(); i++) {
                            JSONObject o = list.optJSONObject(i);
                            if (o == null || !d.did.equals(o.optString("did"))) continue;
                            if (o.optInt("is_online") != want) {
                                o.put("is_online", want);
                                fixed++;
                            }
                        }
                        continue;
                    }
                    JSONObject o = new JSONObject();
                    o.put("did", d.did);
                    o.put("is_online", want);
                    o.put("name", SimDevice.plainName(d.name, d.model));
                    list.put(o);
                    added++;
                }
                if ((added > 0 || fixed > 0) && sLogged.compareAndSet(false, true)) {
                    Log.d(GROUP + " 云端在线表补 " + added + " 台 / 纠正 " + fixed + " 台假设备");
                }
            } catch (Throwable t) {
                Log.d(GROUP + " 合并在线表失败（已忽略）：" + t);
            }
        }
    };

    /**
     * 展开卡片副标题：模拟设备在线时把这次刷新整个跳过。
     *
     * <p>方法体里只有一句 {@code TextView.setText(...)}，after 改文本要再摸一遍 View 树，
     * 反而不如 before 里 {@code setResult(null)} 干净 —— 副标题保持空白，卡片照样能点能控。
     * 只认「did 在模块配置里查得到、设备启用、且在线」这一种；真机、已删掉的模拟设备、
     * 用户主动设成离线的模拟设备，一律放行让米家自己写。
     */
    private static final XC_MethodHook SKIP_SUBTITLE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args.length < 1 || param.args[0] == null) return;
                String did = subtitleDid(param.args);
                if (did == null) return;
                SimDevice d = findDevice(did);
                if (d == null || !d.enabled || !d.online) return;
                param.setResult(null);
                if (sSubtitleLogged.compareAndSet(false, true)) {
                    Log.d(GROUP + " 展开卡片副标题已跳过（模拟设备在线）：" + did);
                }
            } catch (Throwable ignored) {
                // 读不到 id 就放行，别影响真机
            }
        }
    };

    /**
     * 同上的「按 Device 读一条属性」重载：{@code _m_j.y4f#OooO(Device, key)}。
     *
     * <p>方法体和 {@code OooOO0} 逐条同构，只是入参从 did 换成 {@code Device}：
     * {@code did = v6.Oooo0(device)} → 查同一张表 → 查到返回条目的值 / 查不到返回 null。
     * 601 上 4 处调用全是「按设备 + 属性键读当前值」的通用读取（卡片属性解析、
     * spec 属性读取），key 由调用方决定，完全可能就是 {@code prop.online}。
     *
     * <p>did 从 {@link #readDid} 取（先读 {@code did} 字段，再退回 {@code getDid()}），
     * 和这个重载里 {@code v6.Oooo0} 拿到的是同一个值。
     */
    /**
     * 属性仓库的候选类名，按「确定性从高到低」排，逐个试。
     *
     * <ol>
     *   <li>601 的混淆名 {@code _m_j.y4f} 与 501 的真名 {@code SmartHomePropManager} —— 已知的两版</li>
     *   <li>从保留下来的内部类构造参数推 —— {@code SmartHomePropManager$onChanged$1} 和 {@code $1$1}
     *       这两个内部类名在 601 上都没被改，而它们的构造函数第一个参数就是改名后的属性仓库类。
     *       这一条是给 623 及以后留的：不管外部类被改成什么，只要内部类名还在就能推出来。</li>
     * </ol>
     * 注意候选里可能有「类存在但没有读属性方法」的（501 上 {@code _m_j.y4f} 其实是个 JSON 解析器），
     * 那种挂不上就不算命中，不会误挂 —— 两条形状都要求精确的 {@code (String,String)Object}
     * 或 {@code (Device,String)Object}。
     */
    private static java.util.List<String> propStoreCandidates(ClassLoader cl) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        out.add(CL_PROP_STORE_601);
        out.add(CL_PROP_STORE_501);
        for (String inner : new String[]{
                CL_PROP_STORE_501 + "$onChanged$1",
                CL_PROP_STORE_501 + "$1$1"}) {
            Class<?> c = HookUtil.findClassQuiet(inner, cl);
            if (c == null) continue;
            try {
                for (java.lang.reflect.Constructor<?> ctor : c.getDeclaredConstructors()) {
                    Class<?>[] ps = ctor.getParameterTypes();
                    String[] names = new String[ps.length];
                    for (int i = 0; i < ps.length; i++) names[i] = ps[i].getName();
                    String picked = PropStoreLocator.pickFromCtorParams(names);
                    if (picked != null) out.add(picked);
                }
            } catch (Throwable ignored) {
                // 反射拿不到就跳过，还有前面两个硬编码候选顶着
            }
        }
        return new java.util.ArrayList<>(out);
    }

    private static final XC_MethodHook FILL_PROP_ONLINE_DEVICE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args.length < 2) return;
                Object key = param.args[1];
                if (!PropOnlineFill.KEY_ONLINE.equals(key)) return;
                Object didObj = readDid(param.args[0]);
                if (!(didObj instanceof String)) return;
                String did = (String) didObj;
                SimDevice d = findDevice(did);
                if (!PropOnlineFill.shouldClaim(d != null && d.enabled && d.online, key)) return;
                param.setResult(Boolean.TRUE);
                if (sPropOnlineDevLogged.compareAndSet(false, true)) {
                    Log.d(GROUP + " 属性 prop.online 已接管（Device 重载，模拟设备按在线回答）：" + did);
                }
            } catch (Throwable ignored) {
                // 任何异常都放行
            }
        }
    };

    /**
     * 601 的属性读取总闸：{@code _m_j.y4f#OooOO0(did, key)}。
     *
     * <p>原方法体只有 11 条指令：查 {@code ValueEntry}，查到返回它的 {@code OooOo} 字段，
     * 查不到返回 null。模拟设备的 did 米家从没跟云端同步过、仓库里永远没有条目，
     * 所以读 {@code prop.online} 永远是 null，卡片副标题就照拼「设备离线」。
     *
     * <p>命中条件（{@link PropOnlineFill#shouldClaim}）：did 是「配置里启用且在线的模拟设备」
     * 且 key 严格等于 {@code "prop.online"}。命中就跳过原查询直接返回 {@code Boolean.TRUE} ——
     * 等价于原方法返回 null 之后再填值，只是省掉一次必然失败的查表。
     * 填 {@code TRUE} 不是猜的：真机在同一位置拿到的就是 {@code Boolean.TRUE}，
     * 这条路径真机天天跑，所以 {@code TRUE} 是安全上界。别的 key、别的设备一律原样放行。
     */
    private static final XC_MethodHook FILL_PROP_ONLINE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args.length < 2) return;
                Object key = param.args[1];
                if (!PropOnlineFill.KEY_ONLINE.equals(key)) return;
                Object didArg = param.args[0];
                if (!(didArg instanceof String)) return;
                SimDevice d = findDevice((String) didArg);
                if (!PropOnlineFill.shouldClaim(d != null && d.enabled && d.online, key)) return;
                param.setResult(Boolean.TRUE);
                if (sPropOnlineLogged.compareAndSet(false, true)) {
                    Log.d(GROUP + " 属性 prop.online 已接管（模拟设备按在线回答）：" + didArg);
                }
            } catch (Throwable ignored) {
                // 任何异常都放行，宁可少补一处也不影响真机
            }
        }
    };

    /**
     * 601 卡片的建卡入口：只做「这次是不是模拟设备」的标记，不拦执行。
     *
     * <p>区分不了就用 {@link #didOfInfo} 取 did 去配置里查；查不到（真机、已删掉的、
     * 用户关掉在线的）就不标记，纯函数那层自然不改，保持米家原样。
     */
    private static final XC_MethodHook MARK_CARD_BUILDING = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            // 本层判定一定入栈（不是模拟设备也入 FALSE），出栈才不会被错位
            boolean sim = false;
            try {
                String did = didOfInfo(param.args.length > 0 ? param.args[0] : null);
                if (did != null) {
                    SimDevice d = findDevice(did);
                    sim = d != null && d.enabled && d.online;
                    if (sim && sCardSubtitleLogged.compareAndSet(false, true)) {
                        Log.d(GROUP + " 卡片副标题已接管（模拟设备在线）：" + did);
                    }
                }
            } catch (Throwable ignored) {
                // 读不到 id 就当不是模拟设备
            }
            BuildMarkStack st = sCardBuildStack.get();
            if (st == null) {
                st = new BuildMarkStack();
                sCardBuildStack.set(st);
            }
            st.push(sim);
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            BuildMarkStack st = sCardBuildStack.get();
            if (st == null) return;
            st.pop();
            if (st.isEmpty()) sCardBuildStack.remove();
        }
    };

    /**
     * 601 的副标题拼接纯函数：模拟设备建卡时把离线参数按成 {@link Boolean#FALSE}。
     *
     * <p>纯函数只认「第 5 个参数严格等于 FALSE 才不加后缀」，所以这一下等于让它拼出
     * 不带「设备离线」的文本，而不必去改卡片 View 树。非模拟设备原样放行。
     */
    /**
     * 融合面板 JSON 渲染路径的副标题刷写：把 {@code commonInfo.isOnline} 按成 true。
     *
     * <p>不带 did，只能靠外层建卡入口在栈上打的标记判「这是模拟设备」；
     * 不在建卡栈里（真设备卡片、或别的调用方）直接返回，不动别人的 JSON。
     */
    private static final XC_MethodHook FORCE_JSON_ONLINE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            BuildMarkStack st = sCardBuildStack.get();
            if (st == null || !st.topIsSimDevice()) return;
            // 601 是 (View, JSONObject)、501 是 (JSONObject, View)，参数顺序相反，
            // 所以按「哪个参数是带 commonInfo 的 JSONObject」找，不写死下标。
            for (Object raw : param.args) {
                if (!(raw instanceof JSONObject)) continue;
                JSONObject common = ((JSONObject) raw).optJSONObject("commonInfo");
                // 没有 commonInfo 时 online 取出来就是 null，而这里判离线用的是
                // `!Objects.equals(online, FALSE)` —— null 本来就不拼「设备离线」，不用管。
                if (common == null) continue;
                try {
                    common.put("isOnline", true);
                } catch (Throwable ignored) {
                    // put 失败就当没改，退回那一版本来的行为
                }
            }
        }
    };

    private static final XC_MethodHook FORCE_CARD_ONLINE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            BuildMarkStack st = sCardBuildStack.get();
            if (st == null || !st.topIsSimDevice()) return;
            if (param.args.length > 4) param.args[4] = Boolean.FALSE;
        }
    };

    /**
     * 从副标题入口的入参里取 did，两路兜底。
     *
     * <p>融合面板的签名是 {@code (DeviceInfo, Device, View)}（601 与 501 都是），
     * {@link com.xiaomi.smarthome.device.Device} 上的 {@code did} 字段最可信，优先用它 ——
     * {@code readDid} 本来就是给这个 bean 写的。
     *
     * <p>控制中心卡片只有 {@code (DeviceInfo, View)}，没有 Device，退回 {@code DeviceInfo.getId()}。
     * 这个方法体只有 {@code return this.id}，而 {@code DeviceInfo} 是云端下发的卡片数据
     * （Parcelable，{@code createFromParcel} 逐字段 readString），{@code id} 就是设备 did。
     *
     * <p>两路都取不到就返回 null 直接放行 —— 宁可不动，也不拿错 id 去误伤真机。
     */
    private static String subtitleDid(Object[] args) {
        for (int i = 1; i < args.length; i++) {
            Object a = args[i];
            if (a == null || !"Device".equals(a.getClass().getSimpleName())) continue;
            Object d = readDid(a);
            if (d instanceof String && !((String) d).isEmpty()) return (String) d;
        }
        return didOfInfo(args[0]);
    }

    /**
     * 取 {@code DeviceInfo} 的 did。
     *
     * <p>{@code getId()} 返回的是 {@code d:<did>}，601 的建卡字节码自己也要
     * {@code removePrefix("d:")} 才拿去 {@code getDeviceByDid}。v609 直接把它当 did 用，
     * 结果是「查不到 → 放行」——不报错、不崩溃，但修复整体失效（所有没有 {@code Device}
     * 入参的入口都走这条）。这里补上剥前缀。
     *
     * <p>剥完还是查不到（真机、{@code c:env} 这类非 did 值）就返回 null，调用方放行。
     */
    private static String didOfInfo(Object info) {
        if (info == null) return null;
        try {
            Object id = XposedHelpers.callMethod(info, "getId");
            if (!(id instanceof String)) return null;
            return DeviceIds.stripDidPrefix((String) id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 守住 DeviceBean 的在线标记：模拟设备一律保持模块里的在线开关。*/
    private static final XC_MethodHook GUARD_ONLINE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.thisObject == null || param.args.length < 1) return;
                Object didObj = readDid(param.thisObject);
                if (!(didObj instanceof String)) return;
                String did = (String) didObj;
                if (did.isEmpty()) return;
                SimDevice d = findDevice(did);
                if (d == null) return;
                if (Boolean.TRUE.equals(param.args[0]) != d.online) {
                    Log.d(GROUP + " toggleOnline(" + param.args[0] + ") 被拦下，按模块设置保持 "
                            + (d.online ? "在线" : "离线") + "：" + did);
                }
                param.args[0] = d.online;
            } catch (Throwable ignored) {
                // 读不到 did 就放行，别影响真设备
            }
        }
    };

    private static Object readDid(Object bean) {
        try {
            return XposedHelpers.getObjectField(bean, "did");
        } catch (Throwable ignored) {
            // 字段名换过，退回 getter
        }
        try {
            Method m = bean.getClass().getMethod("getDid");
            return m.invoke(bean);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SimDevice findDevice(String did) {
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null || cfg.devices == null) return null;
        for (SimDevice d : cfg.devices) {
            if (d != null && did.equals(d.did)) return d;
        }
        return null;
    }

    private static final XC_MethodHook PATCH = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object listObj = param.args.length > 1 ? param.args[1] : null;
                if (!(listObj instanceof List)) return;
                if (((List<?>) listObj).isEmpty()) return;

                SimConfig cfg = ConfigRepository.current();
                if (cfg == null || cfg.devices == null || cfg.devices.isEmpty()) return;

                Map<Object, Object> online = asMap(param.args[2]);
                Map<Object, Object> names = asMap(param.args[3]);
                if (online == null) return;

                int added = 0;
                StringBuilder namesJoined = new StringBuilder();
                for (SimDevice d : cfg.devices) {
                    if (d == null || !d.enabled || d.did == null || d.did.isEmpty()) continue;
                    online.put(d.did, d.online ? 1 : 0);
                    if (names != null) {
                        String label = SimDevice.plainName(d.name, d.model);
                        names.put(d.did, label);
                        if (namesJoined.length() < 120) {
                            namesJoined.append(label).append(' ');
                        }
                    }
                    added++;
                }
                if (added == 0) return;
                // 入参可能是 null（调用方按默认空表走），补回新 Map 才算真的生效
                if (param.args[2] == null) param.args[2] = online;
                if (param.args[3] == null && names != null) param.args[3] = names;

                if (sLogged.compareAndSet(false, true)) {
                    Log.d(GROUP + " 融合面板补在线态 " + added + " 台：" + namesJoined.toString().trim());
                }
            } catch (Throwable t) {
                Log.d(GROUP + " 补在线态失败（已忽略）：" + t);
            }
        }
    };

    private static final XC_MethodHook PROBE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                if (!sLogged.get()) return;
                Object method = param.args.length > 0 ? param.args[0] : null;
                Object ret = param.getResult();
                String keys = ret instanceof Bundle ? ((Bundle) ret).keySet().toString() : "-";
                Log.d(GROUP + " 控制中心取数 method=" + method + " 返回键=" + keys);
            } catch (Throwable ignored) {
                // 纯诊断，出错不打扰业务
            }
        }
    };

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> asMap(Object o) {
        if (o instanceof Map) return (Map<Object, Object>) o;
        return new HashMap<>();
    }
}