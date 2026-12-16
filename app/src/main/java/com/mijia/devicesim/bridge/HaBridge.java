/*
 * HA bridge for MIJIA-device-simluate.
 * Drop-in addition: no changes to SimConfig / SimDevice / UI are required.
 * HA mapping lives in each simulated device's existing "extra" map, and the
 * HA endpoint/token live in /data/local/tmp/mijia_devicesim/ha.json.
 *
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 20:12:11 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.DeviceBeanMirror;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.logic.EnumOnOff;
import com.mijia.devicesim.core.HaHttp;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.core.HaServices;
import com.mijia.devicesim.logic.EchoGate;
import com.mijia.devicesim.logic.HaTimestamp;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;
import com.mijia.devicesim.logic.Values;

/**
 * Two-way sync between simulated Mi Home devices and Home Assistant entities.
 *
 * Direction HA -> Mi Home:
 *   pollThrottled() is called from DeviceListHook whenever Mi Home reads the
 *   device list. It GETs /api/states and pushes values into DeviceStateStore
 *   via applyRemote(), which never calls back into HA (no feedback loop).
 *
 * Direction Mi Home -> HA:
 *   onPropertyWritten() / onAction() are called from HostApiPanelHook after a
 *   panel control is accepted locally, and POST to HA's service API.
 *
 * Failure is always swallowed. This code must never break Mi Home.
 */
public final class HaBridge {

    /**
     * 手动同步在调用流水里留下的键。写入方（{@link #refreshNow}）与读取方
     * （界面等待结果）以前各自硬拼字符串，改名必然漏一处，v508 起只留这一份定义。
     */
    public static final String REASON_UI_MANUAL = "ui-manual";
    public static final String REFRESH_KEY_UI_MANUAL = "REFRESH/" + REASON_UI_MANUAL;

    private HaBridge() {
    }

    private static final String TAG = "HaBridge";
    private static final String OP_HA = "HA";
    private static final String CONFIG_PATH = "/data/local/tmp/mijia_devicesim/ha.json";

    /* extra keys on a SimDevice */
    private static final String K_ENTITY = "haEntityId";
    private static final String K_PROP = "haProp";
    private static final String K_ATTR = "haAttr";
    private static final String K_ON = "haOn";
    private static final String K_OFF = "haOff";
    private static final String K_NUM_SERVICE = "haNumService";
    private static final String K_NUM_ATTR = "haNumAttr";
    private static final String K_ACTION_SERVICE = "haActionService";
    private static final String K_ACTION_PAYLOAD = "haActionPayload";
    /** 一台设备多个 HA 实体的映射表：JSON 数组，每项见 {@link #ruleFor(SimDevice, String)}。*/
    private static final String K_MAP = "haMap";

    /**
     * 一条属性映射规则。haMap 里每项支持的字段：
     *   prop         必填，"siid:piid"，如 "2:1" / "2:4" / "4:7"
     *   entity       必填，HA 实体 ID
     *   attr         可选，从 HA attributes 取值的键（回写米家用）
     *   on / off     可选，布尔服务；留空按 entity 的 domain 自动拼 turn_on/off
     *   numService   可选，数值下发服务，如 climate.set_temperature
     *   numAttr      可选，数值下发参数名，如 temperature
     *   actionService / actionPayload 可选，动作服务与额外参数
     *   read         可选，"false" 表示 HA→米家不回写这条（默认回写）
     *   enumMap      可选，枚举值转换表，格式 "米家整数:HA字符串,..."
     *                如模式 "2:cool,3:dry,4:fan_only,5:heat,6:auto"
     *                米家→HA 把整数转成字符串下发，HA→米家反查回整数
     *   caseMap      可选，按米家枚举整数分发到不同 HA 实体（互斥开关组）。
     *                格式 "米家值=实体[|开服务][|关服务],..."
     *                如 "3=switch.睡眠,5=switch.母婴,0=switch.智能"
     *                米家写入值 v：打开 v 对应实体、关闭其余 case 实体；
     *                HA 回写：哪个 case 实体是 on 就回写它的米家值。
     *                用于"米家一个模式枚举 ↔ HA 多个独立开关"的场景。
     *   numOffset    可选，数值偏移（默认 0）。米家→HA 下发 value+offset，
     *                HA→米家回写 value-offset。用于米家档位 0/1/2 ↔ HA 2/3/4。
     *   numScale     可选，数值缩放（默认 1）。米家→HA 下发 value*scale，
     *                HA→米家回写 value/scale。用于米家 0-100 音量 ↔ HA 0-1，
     *                或米家 -6~6 EQ ↔ HA -12~12。scale 必须 > 0，否则按 1 处理。
     *                与 numOffset 同时存在时，先缩放后偏移：HA=mi*scale+offset。
     *   modeResetFan 可选，默认 true。hvac_mode 规则切模式、电源规则开机时，
     *                把同设备 fan_mode 规则重置为 enumMap 里的 auto（米家自动风）。
     *                只在值真变化的那一刻收一次，之后手动调风速不再被覆盖。
     *                关机不联动。填 "false" 关闭。
     *   modeResetFanValue 可选，指定重置用的米家风速整数；默认从 fan 规则 enumMap
     *                反查 auto（现有配置是 0:auto，不用改配置也能生效）。
     */
    private static final class Rule {
        String prop = "";
        String entity = "";
        String attr = "";
        String on = "";
        String off = "";
        String numService = "";
        String numAttr = "";
        String actionService = "";
        String actionPayload = "";
        String enumMap = "";
        String caseMap = "";
        double numOffset = 0d;
        double numScale = 1d;
        boolean read = true;
        /** 档位 ↔ 百分比这类连续量：精确值对不上时按数值最近的一档取。*/
        boolean enumRound;
        boolean modeResetFan = true;
        String modeResetFanValue = "";

        /**
         * v576：caseMap 的解析结果。
         *
         * <p>轮询回写和首页搜索每隔一会儿就会问一次「这条规则的互斥组有哪些实体」，
         * 旧实现每次都把 "3=switch.a,5=switch.b" 拆两遍（先按逗号再按等号）。
         * Rule 实例现在由 rulesOf 缓存复用，解析一次存下来即可；源串变了照样重解析。</p>
         */
        private transient volatile String sCaseSrc;
        private transient volatile java.util.List<Case> sCases;

        java.util.List<Case> cases() {
            java.util.List<Case> cached = sCases;
            if (cached != null && caseMap.equals(sCaseSrc)) return cached;
            java.util.List<Case> parsed = java.util.Collections.unmodifiableList(casesOf(caseMap));
            sCases = parsed;
            sCaseSrc = caseMap;
            return parsed;
        }
    }

    /** caseMap 里的一项：米家值 → 目标实体与开关服务。*/
    private static final class Case {
        String miValue = "";
        String entity = "";
        String on = "";
        String off = "";
        /** 第 4 段：下发参数（k=v&k2=v2）。select 这类没有 on/off 的实体靠它下发选项。*/
        String params = "";
    }

    /** 解析 caseMap 字符串；格式 "值=实体[|开服务][|关服务],..."。*/
    private static java.util.List<Case> casesOf(String map) {
        java.util.List<Case> out = new java.util.ArrayList<>();
        if (map == null || map.trim().isEmpty()) return out;
        for (String item : map.split(",")) {
            String[] kv = item.split("=", 2);
            if (kv.length != 2) continue;
            String[] parts = kv[1].split("\\|");
            Case c = new Case();
            c.miValue = kv[0].trim();
            c.entity = parts.length > 0 ? parts[0].trim() : "";
            c.on = parts.length > 1 ? parts[1].trim() : "";
            c.off = parts.length > 2 ? parts[2].trim() : "";
            c.params = parts.length > 3 ? parts[3].trim() : "";
            if (!c.miValue.isEmpty() && !c.entity.isEmpty()) out.add(c);
        }
        return out;
    }

    /**
     * 米家整数枚举 → HA 字符串（如 5 → heat）；无映射或找不到返回 null。
     * round=true 时（档位↔百分比）精确值对不上就取米家数字最近的一档。
     */
    private static String haEnum(String map, Object value, boolean round) {
        if (map == null || map.isEmpty() || value == null) return null;
        long n;
        if (value instanceof Number) n = Math.round(((Number) value).doubleValue());
        else {
            try { n = Long.parseLong(String.valueOf(value).trim()); }
            catch (Exception e) { return null; }
        }
        String key = String.valueOf(n);
        String nearest = null;
        double best = Double.MAX_VALUE;
        for (String pair : map.split(",")) {
            String[] kv = pair.split(":", 2);
            if (kv.length != 2) continue;
            if (kv[0].trim().equalsIgnoreCase(key)) return kv[1].trim();
            if (!round) continue;
            try {
                double k = Double.parseDouble(kv[0].trim());
                double d = Math.abs(k - n);
                if (d < best) { best = d; nearest = kv[1].trim(); }
            } catch (Exception ignored) { }
        }
        return round ? nearest : null;
    }

    /**
     * HA 字符串枚举 → 米家整数（如 heat → 5）；无映射或找不到返回 null。
     * round=true 时（档位↔百分比）数值型 HA 值按最近一档取，例如 57% → 50% 对应的档。
     */
    private static Integer miEnum(String map, Object value, boolean round) {
        if (map == null || map.isEmpty() || value == null) return null;
        String s = String.valueOf(value).trim();
        Integer nearest = null;
        double best = Double.MAX_VALUE;
        for (String pair : map.split(",")) {
            String[] kv = pair.split(":", 2);
            if (kv.length != 2) continue;
            if (kv[1].trim().equalsIgnoreCase(s)) {
                try { return Integer.valueOf(kv[0].trim()); }
                catch (Exception ignored) { }
            }
            if (!round) continue;
            try {
                double ha = Double.parseDouble(kv[1].trim());
                double num = Double.parseDouble(s);
                double d = Math.abs(ha - num);
                if (d < best) {
                    best = d;
                    nearest = Integer.valueOf(kv[0].trim());
                }
            } catch (Exception ignored) { }
        }
        return round ? nearest : null;
    }

    /**
     * 空串 / 全是空白的串。v578：{@code raw.trim().isEmpty()} 在「有映射」的最常见情形下
     * 每次调用都会复制一遍整串 haMap（字符串不可变，trim 只能新建），而这里被轮询、列表、
     * 卡片读反复调用；改成逐字符扫描，零分配。
     */
    private static boolean isBlank(String s) {
        if (s == null) return true;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) return false;
        }
        return true;
    }

    /** 解析设备的 haMap；没有 haMap 时返回空列表，调用方回退到旧的单映射字段。*/
    private static java.util.List<Rule> rulesOf(SimDevice dev) {
        if (dev == null || dev.extra == null) return java.util.Collections.emptyList();
        String raw = dev.extra.get(K_MAP);
        if (isBlank(raw)) return java.util.Collections.emptyList();
        // v576：轮询回写 / 首页搜索里一台设备会连着问好几次规则，旧实现每次都把整串
        // haMap 丢给 new JSONArray + 十几个 optString 重新拼一遍 Rule 对象。
        // 按「设备实例 + 源串」缓存解析结果：配置保存会重建 SimDevice，缓存随对象回收，
        // 编辑期同一实例里改了 haMap 源串也会因串不等而立即重解析。
        RulesCache cached = sRulesCache.get(dev);
        if (cached != null && raw.equals(cached.raw)) return cached.rules;
        java.util.List<Rule> rules = parseRules(raw);
        sRulesCache.put(dev, new RulesCache(raw, rules));
        return rules;
    }

    private static final class RulesCache {
        final String raw;
        final java.util.List<Rule> rules;

        RulesCache(String raw, java.util.List<Rule> rules) {
            this.raw = raw;
            this.rules = rules;
        }
    }

    /**
     * 解析结果缓存。设备对象重建后键自然消失（弱引用），模块界面改映射时不会读到旧规则：
     * 源串一变就重解析，命中条件比「按时间过期」严格。
     */
    private static final java.util.Map<SimDevice, RulesCache> sRulesCache =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<SimDevice, RulesCache>());

    private static java.util.List<Rule> parseRules(String raw) {
        java.util.List<Rule> out = new java.util.ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Rule r = new Rule();
                r.prop = o.optString("prop", "").trim();
                r.entity = o.optString("entity", "").trim();
                r.attr = o.optString("attr", "").trim();
                r.on = o.optString("on", "").trim();
                r.off = o.optString("off", "").trim();
                r.numService = o.optString("numService", "").trim();
                r.numAttr = o.optString("numAttr", "").trim();
                r.actionService = o.optString("actionService", "").trim();
                r.actionPayload = o.optString("actionPayload", "").trim();
                r.enumMap = o.optString("enumMap", "").trim();
                r.caseMap = o.optString("caseMap", "").trim();
                try { r.numOffset = o.optDouble("numOffset", 0d); } catch (Throwable ignored) { }
                try {
                    double sc = o.optDouble("numScale", 1d);
                    r.numScale = (sc > 0d && Double.isFinite(sc)) ? sc : 1d;
                } catch (Throwable ignored) { }
                r.read = !"false".equalsIgnoreCase(o.optString("read", "true").trim());
                r.enumRound = "true".equalsIgnoreCase(o.optString("enumRound", "false").trim());
                r.modeResetFan = !"false".equalsIgnoreCase(o.optString("modeResetFan", "true").trim());
                r.modeResetFanValue = o.optString("modeResetFanValue", "").trim();
                if (!r.prop.isEmpty() && !r.entity.isEmpty()) out.add(r);
            }
        } catch (Throwable t) {
            Log.w(TAG + " haMap 解析失败: " + brief(t));
        }
        // 缓存里存的是同一份实例，返回只读视图：调用点全是遍历，
        // 万一以后有人往里 add，也不会把缓存改坏。
        return out.isEmpty() ? java.util.Collections.<Rule>emptyList()
                : java.util.Collections.unmodifiableList(out);
    }

    /**
     * v560：这台设备在 HA 侧关联到的实体 id（含 caseMap 里的互斥实体），给首页搜索用。
     *
     * <p>以前搜「客厅灯」只能搜到米家自己的名字，用户想按 HA 实体找设备（比如
     * {@code light.ke_ting_zhu_deng}）就只能一台台点开看。</p>
     */
    public static java.util.List<String> mappedEntities(SimDevice dev) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (dev == null || dev.extra == null) return out;
        for (Rule r : rulesOf(dev)) {
            if (!r.entity.isEmpty() && !out.contains(r.entity)) out.add(r.entity);
            if (!r.caseMap.isEmpty()) {
                for (Case c : r.cases()) {
                    if (!c.entity.isEmpty() && !out.contains(c.entity)) out.add(c.entity);
                }
            }
        }
        // 老配置的单映射字段也一起算进来，不然只有 haEntityId 的设备搜不到
        String single = dev.extra.get("haEntityId");
        if (single != null && !single.trim().isEmpty() && !out.contains(single.trim())) {
            out.add(single.trim());
        }
        return out;
    }

    /** 找到处理该属性键的规则；没有精确匹配就找默认规则（prop 为空或 "*"）。*/
    private static Rule ruleFor(SimDevice dev, String propKey) {
        java.util.List<Rule> rules = rulesOf(dev);
        Rule fallback = null;
        for (Rule r : rules) {
            if (r.prop.equals(propKey)) return r;
            if ("*".equals(r.prop) || r.prop.isEmpty()) fallback = r;
        }
        return fallback;
    }

    /* ---------- v382：设备级 HA 开关（「编辑模拟设备 → HA 映射」里的那个开关） ---------- */

    /** 显式开关的 extra 键；存在时以它为准，没有时按老配置推断（有 haMap/haEntityId 就算开）。*/
    private static final String K_DEV_ON = "haEnabled";

    /** 这台设备的 HA 映射是否打开。显式开关优先，老配置（只有 haMap/haEntityId）视为打开。
     *  <p>注意：互斥判断放在 {@link ForwardBridge#isOn(SimDevice)} 里做（HA 优先），
     *  这里不反向调用它，避免两个开关互相查询递归。</p>*/
    public static boolean isDeviceSwitchOn(SimDevice dev) {
        if (dev == null || dev.extra == null) return false;
        String flag = dev.extra.get(K_DEV_ON);
        if (flag != null && !flag.trim().isEmpty()) {
            return "1".equals(flag.trim()) || "true".equalsIgnoreCase(flag.trim());
        }
        // 老配置没有开关标记：真设备转发被显式打开过的，让转发优先（互斥），HA 视为关
        String fwd = dev.extra.get(ForwardBridge.K_FORWARD_ON);
        if (fwd != null && ("1".equals(fwd.trim()) || "true".equalsIgnoreCase(fwd.trim()))) return false;
        String map = dev.extra.get(K_MAP);
        if (map != null && !map.trim().isEmpty()) return true;
        String entity = dev.extra.get(K_ENTITY);
        return entity != null && !entity.trim().isEmpty();
    }

    /** 写开关标记；真正是否生效还要看 {@link ForwardBridge#isOn(SimDevice)}（互斥）。*/
    public static void setDeviceSwitch(SimDevice dev, boolean on) {
        if (dev == null) return;
        if (dev.extra == null) dev.extra = new java.util.LinkedHashMap<>();
        dev.extra.put(K_DEV_ON, on ? "1" : "0");
    }

    /** 当前设备的 haMap 原文（JSON 数组），没配返回空串。*/
    public static String haMapOf(SimDevice dev) {
        if (dev == null || dev.extra == null) return "";
        String raw = dev.extra.get(K_MAP);
        return raw == null ? "" : raw;
    }

    /** 写 haMap；传空等于删掉映射。*/
    public static void setHaMap(SimDevice dev, String json) {
        if (dev == null) return;
        if (dev.extra == null) dev.extra = new java.util.LinkedHashMap<>();
        if (json == null || json.trim().isEmpty()) dev.extra.remove(K_MAP);
        else dev.extra.put(K_MAP, json.trim());
    }

    private static final AtomicLong SEQ = new AtomicLong();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "mijia-sim-ha-" + SEQ.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    /**
     * v580：轮询走独立单线程，不再和「用户操作」抢 POOL。
     *
     * <p>以前全量 {@code GET /api/states}（几百 KB）和「开关下发」共用一个 2 线程池：
     * 一次全量拉取要几百毫秒到一两秒，这期间连点第二下开关，命令只能排在后面等 ——
     * 感觉就是「按了没反应，过一会儿才动」。分开之后轮询再慢也挡不住命令。
     */
    private static final ExecutorService POLL_QUEUE = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "mijia-sim-ha-poll");
            t.setDaemon(true);
            return t;
        }
    });

    private static volatile boolean sEnabled;
    private static volatile String sBaseUrl;
    private static volatile String sToken;
    private static volatile long sPollMs = 1500L;
    /**
     * 引用实体不超过这个数就逐个取，超过退回一次全量拉取。
     *
     * <p>v560：v559 定的 40 太松——40 个实体意味着每 1.5 秒 40 个 GET，
     * 最坏约 26 请求/秒，HA 的 access log 直接被刷爆（HA 自己还要落盘 recorder）。
     * 降到 10：10 个实体时逐取仍在 7 请求/秒上下，比整份 states（几百个实体、几百 KB）
     * 省得多；再往上就一次全量更划算。</p>
     */
    private static final int FOCUS_MAX_ENTITIES = 10;
    /** 上一轮没有任何设备在读 HA（空轮）：把间隔拉到 IDLE_GAP_MS，别再空打。*/
    private static volatile boolean sPollIdle;
    private static final long IDLE_GAP_MS = 60000L;
    /** 息屏时的轮询上限：屏幕黑着没人看，没必要维持 1.5 秒。*/
    private static final long SCREEN_OFF_GAP_MS = 10000L;
    /** 配置指纹：app 配置优先，没配时才看 ha.json；变了才重载。*/
    private static volatile String sConfigSig = "";
    private static volatile long sLastPoll;
    /** v414：HA 连续失败次数，用于指数退避（3/10/30/60s）；成功或配置变更即清零。*/
    private static volatile int sFailStreak;
    /** v414：上次失败摘要；相同失败不重复记流水，避免 200 条诊断窗口被同一失败刷满。*/
    private static volatile String sLastFailOutcome;
    private static volatile boolean sInited;
    private static volatile boolean sPollLogged;
    /** v361：同一个 HA 拉取只允许一个在飞，避免前台+返回首页两个触发点并发打 HA。*/
    private static final java.util.concurrent.atomic.AtomicBoolean sPolling =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicBoolean sRefreshQueued =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 两个触发点常常几乎同时到来（关详情页→首页恢复），700ms 内只真正拉一次。 */
    private static final long MANUAL_GAP_MS = 700L;
    private static volatile long sLastManual;

    /**
     * v362：本地刚写过的值，短时间内不许 HA 的旧状态把它盖回去。
     * 典型现象：点开→HA 还没更新→轮询读到旧 off→本地被改回 off→再点又是"开"。
     */
    private static final class EchoGuard {
        final Object value;
        final long createdAt;
        EchoGuard(Object value, long createdAt) {
            this.value = value;
            this.createdAt = createdAt;
        }
    }
    private static final Map<String, EchoGuard> sLocalWrites = new ConcurrentHashMap<>();
    /**
     * 本地写入的回写保护硬上限。v417 及上游固定 4 秒后撤牌——实测「列表点开 →
     * 回前台全量 HA 回写」间隔可达 5.6s（见 13:42 诊断），牌早过期导致旧值刷回。
     * v418 改为「HA 值追上才撤牌」，30s 兜底；v420/P0 进一步收紧到 15s，并让
     * 时间戳分支也受它约束——HA 永久不确认（无映射 / 下发失败）时牌到点必撤。
     */
    private static final long ECHO_GUARD_MAX_MS = 15_000L;

    /** Called once from XposedEntry.bootstrap(). */
    public static void init(Context ctx) {
        if (sInited) return;
        sInited = true;
        reloadConfigIfChanged();
        Log.d(TAG + " init, enabled=" + sEnabled + " base=" + sBaseUrl);
    }

    /**
     * 主通道：模块管理界面写进 config.json，经 Provider notifyChange 热生效（无需 adb/root）。
     * 兜底：老用户手动 push 的 ha.json 仍然认，但 config.json 里一旦填了地址就以 app 为准。
     * 这样从旧配置迁移不用重新 push 文件，界面上改一次就切过去。
     */
    private static void reloadConfigIfChanged() {
        try {
            SimConfig cfg = ConfigRepository.current();
            String appUrl = cfg == null ? null : cfg.haBaseUrl;
            boolean fromApp = cfg != null && cfg.haEnabled && appUrl != null && !appUrl.trim().isEmpty();
            String sig;
            if (fromApp) {
                sig = "app|" + appUrl.trim() + "|" + (cfg.haToken == null ? "" : cfg.haToken)
                        + "|" + cfg.haPollMs;
            } else {
                File f = new File(CONFIG_PATH);
                sig = f.exists() ? "file|" + f.lastModified() : "none";
            }
            if (sig.equals(sConfigSig)) return;
            sConfigSig = sig;

            if (fromApp) {
                sEnabled = true;
                sBaseUrl = trimTrailingSlash(appUrl);
                sToken = cfg.haToken == null ? "" : cfg.haToken;
                sPollMs = Math.max(500L, cfg.haPollMs > 0 ? cfg.haPollMs : 1500L);
                Log.d(TAG + " 已从 app 配置载入 HA base=" + sBaseUrl + " pollMs=" + sPollMs);
            } else {
                File f = new File(CONFIG_PATH);
                if (!f.exists()) {
                    sEnabled = false;
                    Log.w(TAG + " 未配置 HA 连接（app 与 ha.json 均无），同步关闭");
                    return;
                }
                JSONObject o = new JSONObject(readAll(f));
                sEnabled = o.optBoolean("enabled", true);
                sBaseUrl = trimTrailingSlash(o.optString("baseUrl", ""));
                sToken = o.optString("token", "");
                sPollMs = Math.max(500L, o.optLong("pollMs", 1500L));
                Log.d(TAG + " 已从 ha.json 兜底载入 HA base=" + sBaseUrl + " pollMs=" + sPollMs);
            }
            // 只在配置真正重载时记一条（sConfigSig 指纹保证不会刷屏）：
            // 调试导出里直接看得到 HA 桥接读没读到配置、走的是 app 还是 ha.json、
            // ready 是否为 true。之前缺这条，配置死锁时导出一片空白无从判断。
            CallLog.record(ConfigRepository.context(), OP_HA, null, "", "CONFIG",
                    "enabled=" + sEnabled,
                    "base=" + sBaseUrl + " fromApp=" + fromApp + " ready=" + (sEnabled && sBaseUrl != null && sBaseUrl.length() > 0),
                    0L, "ha-config-reload");
            sLastPoll = 0L;
            markHaOk(); // v414：配置重载（含 HA 地址变更）后清零旧退避，避免带着旧失败状态空等
        } catch (Throwable t) {
            sEnabled = false;
            Log.e(TAG + " HA 配置载入失败，同步关闭", t);
        }
    }

    private static String trimTrailingSlash(String s) {
        if (s == null) return "";
        String v = s.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    /**
     * Called from DeviceListHook.appendDevices(): only when Mi Home is actually
     * reading devices, so polling lives in the Mi Home process and survives
     * MIUI killing the module process.
     */
    public static void pollThrottled(final Context ctx) {
        // v414/6.6：节流判断前移到 reload 之前 —— 设备列表 getter 每次都会调这里，
        // 原来的顺序等于每次 getter 都先做一次配置指纹重载判定，1.5s 节流形同虚设。
        long now = System.currentTimeMillis();
        if (now - sLastPoll < effectivePollGap()) return;
        reloadConfigIfChanged();
        if (!ready()) return;
        sLastPoll = now;
        doPoll(ctx, "poll", false);
    }

    /**
     * v414/3.2：HA 离线指数退避。连续失败时把轮询间隔从 1.5s 拉到 3/10/30/60s，
     * 避免 HA 挂掉期间每 1.5s 空打一次、并把诊断流水刷满同一条失败。
     * 成功一次即清零恢复常速；manual 入口（refreshNow）不查这个，仍可立即同步。
     */
    private static long effectivePollGap() {
        long base = sPollMs;
        if (sPollIdle) base = Math.max(base, IDLE_GAP_MS);
        if (base <= SCREEN_OFF_GAP_MS && isScreenOff()) base = SCREEN_OFF_GAP_MS;
        if (sFailStreak <= 0) return base;
        long[] steps = {3000L, 10000L, 30000L, 60000L};
        int i = sFailStreak - 1;
        if (i >= steps.length) i = steps.length - 1;
        return Math.max(base, steps[i]);
    }

    /** 屏幕是否亮着。轮询跑在米家进程里，这里只读电源状态，不需要任何权限。*/
    private static boolean isScreenOff() {
        try {
            Context c = ConfigRepository.context();
            if (c == null) return false;
            android.os.PowerManager pm =
                    (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && !pm.isInteractive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 失败计数 +1；返回 true = 失败摘要变化（调用方此时才记一条流水，同错不刷屏）。*/
    private static boolean markHaFail(String outcome) {
        sFailStreak++;
        if (!outcome.equals(sLastFailOutcome)) {
            sLastFailOutcome = outcome;
            Log.w(TAG + " HA 连续失败 " + sFailStreak + " 次: " + outcome);
            return true;
        }
        return false;
    }

    /** 拉取成功：清零退避与失败摘要，恢复常速。*/
    private static void markHaOk() {
        sFailStreak = 0;
        sLastFailOutcome = null;
    }

    /* v534：同步健康度写进调用流水，管理界面不用点「测试连接」也能看出 HA 掉没掉。*/
    public static final String HEALTH_KEY = "HEALTH";
    private static final String HEALTH_SERVICE = "ha-health";
    private static final long HEALTH_MIN_GAP_MS = 60000L;
    private static long sLastHealthAt;
    private static boolean sLastHealthOk = true;

    /**
     * 只在「状态翻转」或「距上次写入满 60s」时落一条，成功轮询 1.5s 一次也不会刷屏。
     * 写入对象是调用流水（跨进程可读），因为轮询跑在米家进程，界面在模块进程。
     */
    private static void noteHealth(Context ctx, boolean ok, String reason) {
        long now = System.currentTimeMillis();
        if (ok == sLastHealthOk && now - sLastHealthAt < HEALTH_MIN_GAP_MS) return;
        sLastHealthOk = ok;
        sLastHealthAt = now;
        String out = ok ? "ok" : "fail " + sFailStreak + " " + (reason == null ? "" : reason);
        recordHa(null == ctx ? ConfigRepository.context() : ctx, null, "", HEALTH_KEY, out, 0L, HEALTH_SERVICE);
    }

    /**
     * v361：页面生命周期触发的「立即同步 HA」。与轮询不同，这个入口
     * <ol>
     *   <li>无视 sPollMs 节流（用户从详情页回到首页/App 回前台，就是要立刻看到新状态）；</li>
     *   <li>700ms 内合并重复触发，两个触发点不会把 HA 打两遍；</li>
     *   <li>每次都在调用流水里留一行 REFRESH/原因，导出诊断可见同步确实发生过。</li>
     * </ol>
     * 调用方在米家主线程，网络仍在 HA 线程池里跑，不会卡 UI。
     */
    public static void refreshNow(Context ctx, String reason) {
        reloadConfigIfChanged();
        if (!ready()) {
            recordHa(ctx, null, "", "REFRESH/" + reason, "HA 未配置或未启用", 0L, "GET /api/states");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - sLastManual < MANUAL_GAP_MS) return;
        sLastManual = now;
        doPoll(ctx, reason == null ? "manual" : reason, true);
    }

    /** 把真正的 GET 串行化；manual=true 时无论成功失败都留一行诊断。 */
    private static void doPoll(final Context ctx, final String reason, final boolean manual) {
        if (!sPolling.compareAndSet(false, true)) {
            if (manual) sRefreshQueued.set(true); // 上一次还没回来，完了再补一次
            return;
        }
        enqueuePoll(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                int changed = -1;
                try {
                    changed = pollNow(ctx, reason);
                } finally {
                    sPolling.set(false);
                    sLastPollDone = System.currentTimeMillis();   // v580：命令后要不要补拉，看这个
                    if (manual) {
                        recordHa(ctx, null, "", "REFRESH/" + reason,
                                changed < 0 ? "拉取失败" : "changed=" + changed + " 项",
                                System.currentTimeMillis() - t0, "GET /api/states");
                    }
                    if (sRefreshQueued.getAndSet(false)) doPoll(ctx, "queued", true);
                }
            }
        });
    }

    private static boolean ready() {
        return sEnabled && sBaseUrl != null && sBaseUrl.length() > 0;
    }

    private static void execute(Runnable r) {
        try {
            POOL.execute(r);
        } catch (Throwable t) {
            Log.v(TAG + " 线程池拒绝任务: " + t);
        }
    }

    /** 轮询专用队列（单线程、顺序执行，永不与命令抢线程）。*/
    private static void enqueuePoll(Runnable r) {
        try {
            POLL_QUEUE.execute(r);
        } catch (Throwable t) {
            Log.v(TAG + " 轮询队列拒绝任务: " + t);
        }
    }

    /** 上一次轮询真正结束（成功或失败）的时间，用来判断「刚刚同步过没有」。*/
    private static volatile long sLastPollDone;

    /* ---------- v362：本地写入 vs HA 回读的防抖闸 ---------- */

    private static void markLocalWrite(String did, String key, Object value) {
        if (did == null || key == null || value == null) return;
        // v422：立牌条件抽到 logic.EchoGate.shouldGuard（纯函数、有单测）
        if (!EchoGate.shouldGuard(hasHaMapping(did, key), ready())) return;
        try {
            sLocalWrites.put(did + "|" + key,
                    new EchoGuard(value, System.currentTimeMillis()));
        } catch (Throwable ignored) {
        }
    }

    /** v420/P0：早退路径显式撤牌，避免无 HA 规则 / 下发失败时留下永不失效的牌。*/
    private static void clearLocalWrite(String did, String key) {
        if (did == null || key == null) return;
        try {
            sLocalWrites.remove(did + "|" + key);
        } catch (Throwable ignored) {
        }
    }

    /**
     * HA state 的时间戳 → 毫秒。解析不出来返回 0（调用方退回值比较兜底）。
     * v420/P3：HA 输出格式不固定（微秒恰好为 0 时不带小数），按三种格式依次尝试：
     *   带毫秒 .SSSXXX / 不带小数 XXX / 纯秒 XXX（Z 或 +08:00 由 XXX 统一处理）。
     * 解析失败计数每 30s 打一条诊断，便于以后发现 HA 时间格式变化。
     */
    private static long haStampMs(JSONObject state, String field) {
        if (state == null) return 0L;
        String s = state.optString(field, "");
        if (s == null || s.isEmpty()) return 0L;
        // v422：三格式解析抽到 logic.HaTimestamp（纯函数、有单测），行为不变
        long parsed = HaTimestamp.parse(s);
        if (parsed != 0L) return parsed;
        // 三种格式都失败：记一条限流诊断，返回值比较兜底
        long now = System.currentTimeMillis();
        if (now - sLastHaStampWarnMs >= 30_000L) {
            sLastHaStampWarnMs = now;
            sHaStampParseFails++;
            Log.w(TAG + " HA 时间戳解析失败 " + field + "=" + s
                    + "（累计 " + sHaStampParseFails + " 次，退回值比较）");
        }
        return 0L;
    }

    /** v419 旧入口保留：state 规则取 last_changed。*/
    private static long haChangedMs(JSONObject state) {
        return haStampMs(state, "last_changed");
    }

    /** v420/P1：attribute 规则（亮度/温度/风速等读 attributes 的映射）取 last_updated。
     *  last_changed 只在 state 字符串变化时更新，只改属性时它不动，会永久早于本地写入。*/
    private static long haUpdatedMs(JSONObject state) {
        return haStampMs(state, "last_updated");
    }

    private static volatile long sLastHaStampWarnMs;
    private static volatile long sHaStampParseFails;

    /**
     * true = 这次 HA 值先别写回本地：本地刚改过，HA 显然还没追上。
     *
     * v420/P0：15s 硬上限提到最前面，两种时间戳分支都兜底——
     * 只要 HA 一直不确认（无映射 / 下发失败 / 实体不更新），牌到点必撤，
     * 杜绝「牌永挂 → 用户第二次点开关被 4.4 当对账拦掉」。
     */
    private static boolean staleEcho(String did, String key, Object haValue, long haChanged) {
        if (did == null || key == null) return false;
        String slot = did + "|" + key;
        EchoGuard g = sLocalWrites.get(slot);
        if (g == null) return false;
        // v422：判定抽到 logic.EchoGate（纯函数、有单测）；RELEASE 时这里负责撤牌
        EchoGate.Decision d = EchoGate.decide(g.value, g.createdAt, haValue, haChanged,
                System.currentTimeMillis(), ECHO_GUARD_MAX_MS);
        if (d == EchoGate.Decision.RELEASE) {
            sLocalWrites.remove(slot, g);
            return false;
        }
        return true;
    }

    /** v420/P0：只有配置了 HA 映射的设备才立牌/参与对账拦截；纯模拟设备永不拦。*/
    private static boolean hasHaMapping(String did, String key) {
        if (did == null) return false;
        SimDevice dev = device(did);
        if (dev == null || dev.extra == null) return false;
        if (ruleFor(dev, key) != null) return true;
        String eid = dev.extra.get(K_ENTITY);
        return eid != null && !eid.trim().isEmpty();
    }

    /** v419/4.4：当前是否有一个「用户刚写、HA 尚未确认」的意图值；没有牌返回 null。*/
    public static Object pendingLocalValue(String did, String key) {
        if (did == null || key == null) return null;
        if (!hasHaMapping(did, key)) return null;
        EchoGuard g = sLocalWrites.get(did + "|" + key);
        return g == null ? null : g.value;
    }

    /** v422：值相等判定委托给 logic.EchoGate，供非防抖场景（模式切换去重）复用。*/
    private static boolean sameValue(Object a, Object b) {
        return EchoGate.sameValue(a, b);
    }

    /** 回写前过一道防抖闸：本地刚改过而 HA 还是旧值就跳过，避免把用户操作吞掉。 */
    private static boolean applyRemoteSafe(Context ctx, SimDevice dev, String key, Object value, long haChanged) {
        if (staleEcho(dev.did, key, value, haChanged)) return false;
        DeviceStateStore.applyRemote(ctx, dev.did, key, value);
        return true;
    }

    /* ---------- HA -> Mi Home ---------- */

    private static int pollNow(Context ctx, String reason) {
        SimConfig cfg = ConfigRepository.current();
        java.util.Set<String> want = wantedEntities(cfg);
        sPollIdle = want.isEmpty();
        if (sPollIdle) {
            // v559：没有任何「启用 + HA 开关打开」的设备在读 HA，就没必要每 1.5 秒
            // 把 HA 的整份 states 拉回来解析一遍（几百个实体、几百 KB，HA 侧日志也跟着刷）。
            markHaOk();
            return 0;
        }
        final boolean focus = want.size() <= FOCUS_MAX_ENTITIES;
        try {
            java.util.Map<String, JSONObject> byId = focus ? fetchFocus(want) : fetchAll();
            markHaOk(); // v414：成功一次即清零退避，HA 恢复后立刻回到常速
            noteHealth(ctx, true, "");
            if (!sPollLogged) {
                sPollLogged = true;
                recordHa(ctx, null, "", "GET /api/states",
                        "ok " + byId.size() + " entities" + (focus ? "（只取映射用到的）" : ""), 0L);
            }
            int changed = 0;
            java.util.Set<String> changedDids = new java.util.HashSet<>();
            for (SimDevice dev : cfg.enabledDevices()) {
                // v382：设备级 HA 开关关掉后整台设备都不参与轮询（和真设备转发互斥）
                if (!isDeviceSwitchOn(dev)) continue;
                java.util.List<Rule> rules = rulesOf(dev);
                if (!rules.isEmpty()) {
                    // 多实体映射：一台设备的不同属性分别从不同 HA 实体回写
                    for (Rule r : rules) {
                        // 纯动作规则（配了 actionService）不是数据源，禁止参与状态回写。
                        // 否则 media_player 的主状态字符串（如 "paused"）会被灌进 4:aiidN
                        // 这类动作属性，插件读取后认为状态异常，播放卡片直接灰掉。
                        if (!r.read || !r.actionService.isEmpty()) continue;
                        JSONObject state = byId.get(r.entity);
                        if (state == null) continue;
                        Object value = valueFromState(state, r.attr);
                        if (value == null) continue;
                        // caseMap 规则：HA 侧是多实体互斥开关组，回写要遍历所有 case 实体，
                        // 找当前为 on 的那个，取其米家整数值写回状态机。
                        if (!r.caseMap.isEmpty()) {
                            java.util.List<Case> cases = r.cases();
                            Object miVal = null;
                            JSONObject hitState = null;
                            for (Case c : cases) {
                                JSONObject cs = byId.get(c.entity);
                                if (cs == null) continue;
                                // v512：preset_mode / mode / operation_mode / fan_speed 这些值在
                                // attributes 里，不在主状态；按参数名取对应属性才能判出哪个 case 是开的。
                                Object cv = valueFromState(cs,
                                        com.mijia.devicesim.logic.CaseParams.attrOf(c.params));
                                boolean onCase;
                                if (com.mijia.devicesim.logic.CaseParams.has(c.params)) {
                                    // select 这类：状态就是当前选项字符串，和参数段里的选项名比
                                    onCase = com.mijia.devicesim.logic.CaseParams.match(c.params, cv);
                                } else {
                                    Boolean b = asBoolean(cv);
                                    onCase = b != null && b;
                                }
                                if (onCase) {
                                    try { miVal = Integer.valueOf(c.miValue); } catch (Exception ignored) { }
                                    hitState = cs;   // v420/P2：时间戳取命中的 case 实体，不是规则主实体
                                    break;
                                }
                            }
                            if (miVal == null) continue;
                            if (!applyRemoteSafe(ctx, dev, r.prop, miVal, haChangedMs(hitState))) continue;
                            changed++;
                            changedDids.add(dev.did);
                            continue;
                        }
                        // 枚举规则：HA 返回的是字符串（如 heat），反查成米家整数（如 5）再写状态机
                        if (!r.enumMap.isEmpty()) {
                            Integer mi = miEnum(r.enumMap, value, r.enumRound);
                            if (mi == null) continue;
                            value = mi;
                        } else if ((r.numOffset != 0d || r.numScale != 1d) && value instanceof Number) {
                            // 数值换算：HA 值先除 scale 再减 offset 还原成米家值。
                            // 音量 HA 0.31 /0.01 → 米家 31；EQ HA 6 /2 → 米家 3。
                            double n = ((Number) value).doubleValue() / r.numScale - r.numOffset;
                            value = (n == Math.rint(n)) ? (Object) (long) Math.rint(n) : (Object) n;
                        }
                        // v420/P1：读 attributes 的规则看 last_updated，读 state 的看 last_changed
                        long stamp = (!r.attr.isEmpty()) ? haUpdatedMs(state) : haChangedMs(state);
                        if (!applyRemoteSafe(ctx, dev, r.prop, value, stamp)) continue;
                        // v405/v463：HA 侧切模式、开机都重置风速；关机在方法内部跳过
                        if (!r.enumMap.isEmpty()) resetFanOnModeChange(ctx, dev, r, value);
                        changed++;
                        changedDids.add(dev.did);
                    }
                } else {
                    // 兼容旧的单映射配置
                    String eid = dev.extra == null ? null : dev.extra.get(K_ENTITY);
                    if (eid == null || eid.trim().isEmpty()) continue;
                    JSONObject state = byId.get(eid.trim());
                    if (state == null) continue;
                    Object value = valueFromState(state, dev.extra.get(K_ATTR));
                    if (value == null) continue;
                    String key = dev.extra.get(K_PROP);
                    if (key == null || key.trim().isEmpty()) key = "2:1";
                    String oldAttr = dev.extra.get(K_ATTR);
                    // v422：字段选择抽到 logic.HaTimestamp.fieldFor（纯函数、有单测）
                    long oldStamp = haStampMs(state,
                            HaTimestamp.fieldFor(oldAttr != null && !oldAttr.trim().isEmpty()));
                    if (!applyRemoteSafe(ctx, dev, key.trim(), value, oldStamp)) continue;
                    changed++;
                    changedDids.add(dev.did);
                }
            }
            // v361：HA 改了值之后，首页卡片的 Bean 是造列表时一次性填的，
            // 只改状态机米家看不到；把快照就地写回还活着的 Bean，返回首页即可见。
            for (String did : changedDids) {
                SimDevice d = device(did);
                if (d == null) continue;
                DeviceBeanMirror.scheduleRefresh(ctx, did, d, SpecRepository.forModelOnline(ctx, d.model));
            }
            if (changed > 0) Log.v(TAG + " HA 状态回写 " + changed + " 项 (" + reason + ")");
            return changed;
        } catch (Throwable t) {
            Log.e(TAG + " 拉取 HA 状态失败", t);
            String outcome = "异常 " + brief(t);
            if (markHaFail(outcome)) {
                recordHa(ctx, null, "", "GET /api/states", outcome, 0L);
                noteHealth(ctx, false, outcome);
            }
            return -1;
        }
    }

    /**
     * v559：这次轮询真正需要哪些实体。
     *
     * <p>以前是「配置了 HA 地址就每 1.5 秒拉 /api/states 全量」，一台 HA 有几百个实体时，
     * 一次就是几百 KB，回写只用得上其中几个。这里先把「启用 + 设备级 HA 开关打开」的设备
     * 引用到的实体收成一个集合，数量少就逐个按实体取，多才退回全量。</p>
     */
    private static java.util.Set<String> wantedEntities(SimConfig cfg) {
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        if (cfg == null) return out;
        for (SimDevice dev : cfg.enabledDevices()) {
            if (!isDeviceSwitchOn(dev)) continue;
            java.util.List<Rule> rules = rulesOf(dev);
            for (Rule r : rules) {
                if (!r.read || !r.actionService.isEmpty()) continue;   // 纯动作规则不读状态
                if (r.entity != null && !r.entity.isEmpty()) out.add(r.entity);
                if (!r.caseMap.isEmpty()) {
                    for (Case c : r.cases()) {
                        if (c.entity != null && !c.entity.isEmpty()) out.add(c.entity);
                    }
                }
            }
            if (rules.isEmpty() && dev.extra != null) {
                String eid = dev.extra.get(K_ENTITY);
                if (eid != null && !eid.trim().isEmpty()) out.add(eid.trim());
            }
        }
        return out;
    }

    /** 只取映射用到的实体：N 个小请求，响应体通常几百字节。*/
    private static java.util.Map<String, JSONObject> fetchFocus(java.util.Set<String> entities) throws Exception {
        java.util.Map<String, JSONObject> byId = new java.util.HashMap<String, JSONObject>();
        for (String eid : entities) {
            try {
                // v581：单个实体取不到（改名/删掉）只记一次日志，别让整轮轮询失败
                byId.put(eid, new JSONObject(getBody(sBaseUrl, sToken, "/api/states/" + eid)));
            } catch (Throwable t) {
                Log.w(TAG + " GET /api/states/" + eid + " 失败：" + brief(t));
            }
        }
        return byId;
    }

    /** 全量兜底：映射引用到的实体多到逐个取不划算时用。*/
    private static java.util.Map<String, JSONObject> fetchAll() throws Exception {
        JSONArray states = new JSONArray(getBody(sBaseUrl, sToken, "/api/states"));
        java.util.Map<String, JSONObject> byId = new java.util.HashMap<String, JSONObject>();
        for (int i = 0; i < states.length(); i++) {
            JSONObject one = states.optJSONObject(i);
            if (one == null) continue;
            String eid = one.optString("entity_id", "");
            if (!eid.isEmpty()) byId.put(eid, one);
        }
        return byId;
    }

    /**
     * HA state → Mi Home prop value.
     *
     * v396 修正：规则明确指定了 attr 时，**只**认这个属性；取不到就返回 null 让调用方
     * 跳过回写、保留米家本地值。旧版会继续回退到实体主 state，于是 media_player 暂停时
     * media_duration / media_position 被写成字符串 "paused"，插件解析媒体信息失败、
     * 播放卡片整片灰掉。只有没配 attr 的规则才读主 state（枚举/开关映射靠这条）。
     */
    private static Object valueFromState(JSONObject state, String attr) {
        try {
            if (attr != null && !attr.trim().isEmpty()) {
                JSONObject attrs = state.optJSONObject("attributes");
                Object v = attrs == null ? null : attrs.opt(attr.trim());
                if (v == null || v == JSONObject.NULL) return null;
                return coerceScalar(v);
            }
            String raw = state.optString("state", "");
            if ("on".equalsIgnoreCase(raw) || "true".equalsIgnoreCase(raw)) return Boolean.TRUE;
            if ("off".equalsIgnoreCase(raw) || "false".equalsIgnoreCase(raw)) return Boolean.FALSE;
            if ("unavailable".equalsIgnoreCase(raw) || "unknown".equalsIgnoreCase(raw)) return null;
            try {
                return Double.valueOf(raw);
            } catch (NumberFormatException ignored) {
                return raw;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object coerceScalar(Object v) {
        if (v instanceof Number) return v;
        if (v instanceof Boolean) return v;
        String s = String.valueOf(v);
        if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
        try {
            return Double.valueOf(s);
        } catch (NumberFormatException ignored) {
            return s;
        }
    }

    /* ---------- Mi Home -> HA ---------- */

    /**
     * 写属性 → HA 的合并入口（官方「本地节流/去抖」语义）。
     *
     * <p>为什么合并：RGB/色温滑条一次拖动会连发几十条 set，逐条 POST 会把 HA 和米家
     * 主线程一起拖慢，而且中间值没有意义。这里同一 (did, siid:piid) 180ms 内的多次
     * 写入只保留最后一次（后到的 generation 覆盖先到的），再真正发 HTTP。
     *
     * <p>v580：开关类（布尔值）不走这 180ms 窗口 —— 点一下开关本来就没有中间值要合并，
     * 白等 180ms 才是「按了要顿一下才动」的来源。合并逻辑照旧（generation 仍然覆盖），
     * 只是零延迟发出：连点两下时仍然只有最后一个值真正下发。
     */
    public static void onPropertyWritten(final Context ctx, final String did, final int siid, final int piid, final Object value) {
        final String slot = did + "|" + siid + ":" + piid;
        // v420/P0：立牌从这里移到 onPropertyWrittenNow 的真正下发处——
        // 无 HA 规则 / 下发失败 / 设备开关关的早退路径不再留下永不失效的牌。
        Integer prev = sWriteGen.get(slot);
        final int gen = prev == null ? 1 : prev + 1;
        sWriteGen.put(slot, gen);
        // 布尔量（开关 / 模式互斥）没有「中间值」概念，直接下发；数值量（亮度、色温、音量）
        // 仍留在 180ms 窗口里合并。
        final long delay = mergeDelay(ctx, did, siid, piid, value);
        sWriteHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                Integer now = sWriteGen.get(slot);
                if (now == null || now != gen) return; // 已经有更新的值排队，这次丢掉
                // v409：这是甩回宿主主线程的回调，必须第一层兜底——配置被改坏或某条映射
                // 规则字段类型异常时，未捕获异常会直接终止米家进程（全库其余主线程回调同样约定）。
                try {
                    onPropertyWrittenNow(ctx, did, siid, piid, value);
                } catch (Throwable t) {
                    Log.e("HA 写回失败 " + did + " " + siid + ":" + piid, t);
                }
            }
        }, delay);
    }

    /** 连续写入（滑条拖动）的合并窗口；布尔量不走这个窗口。*/
    private static final long WRITE_MERGE_MS = 180L;

    /**
     * v580：这条写入要不要走 180ms 合并窗口。
     *
     * <p>开关类（spec 里 type 是 bool）在米家运行期常常是 {@code Integer 1/0} 而不是
     * Boolean，只看 value 类型会漏判 —— 那就按 spec 查一次属性类型（spec 有索引、按型号缓存，
     * 一次 HashMap 查，比白等 180ms 便宜）。取不到 spec 就按数值量处理，保守合并。
     */
    private static long mergeDelay(Context ctx, String did, int siid, int piid, Object value) {
        if (value instanceof Boolean) return 0L;
        try {
            SimDevice dev = device(did);
            if (dev != null) {
                com.mijia.devicesim.core.MiotSpec spec = SpecRepository.forModelOnline(ctx, dev.model);
                com.mijia.devicesim.core.MiotSpec.Prop p = spec == null ? null : spec.findProp(siid, piid);
                if (p != null && p.isBool()) return 0L;
            }
        } catch (Throwable ignored) {
        }
        return WRITE_MERGE_MS;
    }

    private static final java.util.Map<String, Integer> sWriteGen = new java.util.concurrent.ConcurrentHashMap<>();
    private static final android.os.Handler sWriteHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /** 真正的下发实现（合并窗口结束后调用）。*/
    private static void onPropertyWrittenNow(Context ctx, String did, int siid, int piid, Object value) {
        final String key = siid + ":" + piid;
        // v420/P0：进来先撤旧牌（上次写入可能残留），下面只有真正下发时才重新立牌。
        clearLocalWrite(did, key);
        reloadConfigIfChanged();
        if (!ready()) return;
        SimDevice dev = device(did);
        if (dev == null || dev.extra == null) return;
        // v382：HA 开关关掉 = 这台设备不再往 HA 写
        if (!isDeviceSwitchOn(dev)) return;
        final String model = dev.model;

        // 优先用 haMap 里匹配该属性的规则；没配 haMap 才回退到旧的单映射字段
        Rule rule = ruleFor(dev, key);
        final String eid;
        final String attr;
        final String onService;
        final String offService;
        final String numService;
        final String numAttr;
        final String mappedProp;
        final String enumMap;
        final String caseMap;
        final double numOffset;
        final double numScale;
        final boolean enumRound;
        if (rule != null) {
            eid = rule.entity;
            attr = rule.attr;
            onService = rule.on;
            offService = rule.off;
            numService = rule.numService;
            numAttr = rule.numAttr;
            mappedProp = rule.prop;
            enumMap = rule.enumMap;
            caseMap = rule.caseMap;
            numOffset = rule.numOffset;
            numScale = rule.numScale;
            enumRound = rule.enumRound;
        } else {
            eid = dev.extra.get(K_ENTITY);
            if (eid == null || eid.trim().isEmpty()) return;
            attr = dev.extra.get(K_ATTR);
            onService = dev.extra.get(K_ON);
            offService = dev.extra.get(K_OFF);
            numService = dev.extra.get(K_NUM_SERVICE);
            numAttr = dev.extra.get(K_NUM_ATTR);
            mappedProp = dev.extra.get(K_PROP);
            enumMap = "";
            caseMap = "";
            numOffset = 0d;
            numScale = 1d;
            enumRound = false;
        }

        // v420/P0：确认有映射且实体 ID 有效，才在这里真正立牌——
        // 早退路径（ready 失败 / 无映射 / 设备开关关 / eid 空）都不会留下牌。
        markLocalWrite(did, key, value);

        // 按值分发：米家模式整数 → 打开对应 HA 实体、关闭组内其余实体（互斥）。
        // 必须放在 bool 判断之前，否则米家值 0（自动）会被误判成「关」。
        if (!caseMap.isEmpty() && value instanceof Number) {
            String miVal = String.valueOf(Math.round(((Number) value).doubleValue()));
            java.util.List<Case> cases = casesOf(caseMap);
            if (cases.isEmpty()) {
                clearLocalWrite(did, key);
                return;
            }
            Case hit = null;
            for (Case c : cases) if (c.miValue.equals(miVal)) { hit = c; break; }
            if (hit != null) {
                postCase(hit, true, ctx, did, model, key);
                for (Case c : cases) if (c != hit) postCase(c, false, ctx, did, model, key);
                Log.v("caseMap 分发 " + did + " " + key + " 米家值=" + miVal + " → " + hit.entity);
            } else {
                // 未命中的枚举值（如米家 6=关机）：把组内所有模式实体都关掉
                for (Case c : cases) postCase(c, false, ctx, did, model, key);
                Log.v("caseMap 分发 " + did + " " + key + " 米家值=" + miVal + " → 全关");
            }
            return;
        }

        // RN 插件的 set_properties 常把开关写成 1/0（或 "true"/"false"），
        // 老版本只认 Boolean，导致米家本地开了、HA 一点反应都没有。
        // 只对映射为开关的那个属性（或 on/off 域实体）做 1/0 转换，
        // 温度等数值属性（如 2:4=26）绝不能误判成开关。
        // 配了 enumMap 的规则是枚举（模式/风速），数字交给下面的枚举转换。
        // v404：Boolean 是明确的开关语义（米家点电源写 true/false），必须无条件走 bool 分支。
        // 电源 2:1 为了「HA→米家读电源状态」配了 enumMap（hvac_mode→1/0），
        // 若在 isEnum 时把 Boolean 挡掉，米家点电源就会在枚举分支（只认 Number）被丢弃，
        // HA 收不到任何命令——正是 Haier 空调电源开关无反应的根因。
        // enumMap 的输入语义是「米家整数」，布尔值本就不可能是合法枚举输入，不冲突。
        boolean isEnum = !enumMap.isEmpty();
        Boolean bool = (value instanceof Boolean) ? asBoolean(value) : null;
        if (bool == null && !isEnum && value instanceof String) bool = asBoolean(value);
        if (bool == null && !isEnum && value instanceof Number) {
            double n = ((Number) value).doubleValue();
            boolean isMappedProp = mappedProp != null && key.equals(mappedProp.trim());
            boolean hasOnOffService = (onService != null && !onService.trim().isEmpty())
                    || (offService != null && !offService.trim().isEmpty());
            if ((n == 0d || n == 1d) && (isMappedProp && (hasOnOffService || !isOnOffDomain(domainOf(eid)))
                    || isOnOffDomain(domainOf(eid)) && !hasNumService(numService))) {
                bool = n == 1d;
            }
        }
        if (bool != null) {
            String service = bool ? onService : offService;
            if (service == null || service.trim().isEmpty()) {
                String domain = domainOf(eid);
                service = domain + (bool ? ".turn_on" : ".turn_off");
            }
            JSONObject payload = new JSONObject();
            try {
                payload.put("entity_id", eid.trim());
            } catch (Throwable ignored) {
                clearLocalWrite(did, key);
                return;
            }
            postService(service.trim(), payload, ctx, did, model, key);
            return;
        }

        if (isEnum && value instanceof Number) {
            // 枚举：米家整数 → HA 字符串（如 5 → heat），用 set_hvac_mode 下发字符串
            String haVal = haEnum(enumMap, value, enumRound);
            if (haVal == null) {
                Log.v(TAG + " 枚举值未在 enumMap 中，跳过 " + did + " " + key + " value=" + value);
                clearLocalWrite(did, key);
                return;
            }
            if (numService == null || numService.trim().isEmpty() || numAttr == null || numAttr.trim().isEmpty()) {
                // 枚举 + on/off 组合（门锁这类）：enumMap 第一条是「期望回写值」，
                // 命中它走 on，其余走 off。以前这里直接跳过，「配了 enumMap 就开不了锁」。
                if (onService != null && !onService.trim().isEmpty()) {
                    String svc = EnumOnOff.serviceOf(enumMap, haVal, onService, offService);
                    JSONObject payload = new JSONObject();
                    try {
                        payload.put("entity_id", eid.trim());
                    } catch (Throwable ignored) {
                        clearLocalWrite(did, key);
                        return;
                    }
                    postService(svc.trim(), payload, ctx, did, model, key);
                    Log.v(TAG + " 枚举 on/off 分发 " + did + " " + key + " 米家值=" + value
                            + " → " + haVal + " → " + svc);
                    return;
                }
                Log.v(TAG + " 枚举属性未配置 numService/numAttr，跳过 " + did + " " + key);
                clearLocalWrite(did, key);
                return;
            }
            JSONObject payload = new JSONObject();
            try {
                payload.put("entity_id", eid.trim());
                payload.put(numAttr.trim(), haVal);
            } catch (Throwable ignored) {
                clearLocalWrite(did, key);
                return;
            }
            postService(numService.trim(), payload, ctx, did, model, key);
            // v405：模式真的变了才联动重置风速，避免每次状态同步都把风速打回自动
            resetFanOnModeChange(ctx, dev, rule, value);
            return;
        }

        if (value instanceof Number) {
            if (numService == null || numService.trim().isEmpty() || numAttr == null || numAttr.trim().isEmpty()) {
                Log.v(TAG + " 数值属性未配置 numService/numAttr，跳过 " + did + " " + key);
                clearLocalWrite(did, key);
                return;
            }
            // 数值换算：米家值先乘 scale 再加 offset（音量 31*0.01=0.31；EQ 3*2=6）
            double n = ((Number) value).doubleValue() * numScale + numOffset;
            Object out = (n == Math.rint(n)) ? (Object) (long) Math.rint(n) : (Object) n;
            JSONObject payload = new JSONObject();
            try {
                payload.put("entity_id", eid.trim());
                payload.put(numAttr.trim(), out);
            } catch (Throwable ignored) {
                clearLocalWrite(did, key);
                return;
            }
            postService(numService.trim(), payload, ctx, did, model, key);
        }
    }

    /* ---------- v405：模式切换 → 风速默认自动风 ---------- */

    /** 每台设备每个模式属性记住上一次的值，只有真正切换才联动。*/
    private static final java.util.Map<String, Object> sLastModeValue = new ConcurrentHashMap<>();

    /**
     * 切模式 / 开机之后，把同一台设备的 fan_mode 规则重置成自动风。
     *
     * <p>触发点只有两个：hvac_mode 规则（climate 的 set_hvac_mode）真的换了模式，
     * 或者电源规则（2:1，enumMap 里同时有 off/on）从关机变成开机。关机不联动。
     *
     * <p>只在值真的变化时收一次，靠 DeviceStateStore.write 走标准写链路，
     * 米家状态、HA set_fan_mode 与首页卡片会一起对齐；之后用户手动调风速不会被
     * 再次打回自动。风速目标值默认从 fan 规则的 enumMap 反查 "auto"
     * （现有 Haier 配置是 0:auto），也可以在该规则上写 modeResetFanValue 指定。
     *
     * <p>配置上写 modeResetFan=false 可单独关闭。
     */
    private static void resetFanOnModeChange(Context ctx, SimDevice dev, Rule modeRule, Object newModeValue) {
        if (ctx == null || dev == null || modeRule == null || !modeRule.modeResetFan) return;
        String attr = modeRule.numAttr == null ? "" : modeRule.numAttr.trim();
        String svc = modeRule.numService == null ? "" : modeRule.numService.trim();
        if (!com.mijia.devicesim.logic.FanResetRule.applies(attr, svc, modeRule.enumMap)) return;

        String slot = dev.did + "|" + modeRule.prop;
        Object last = sLastModeValue.get(slot);
        if (!com.mijia.devicesim.logic.FanResetRule.changed(last, newModeValue)) return;
        sLastModeValue.put(slot, newModeValue == null ? "" : newModeValue);
        // 关机不联动：HA 对已经 off 的 climate 设置风速常报 400。
        // 只在「开机」和「切模式」两个瞬间收一次，之后用户手动调的风速不再被覆盖。
        if (com.mijia.devicesim.logic.FanResetRule.isOff(modeRule.enumMap, newModeValue)) return;

        Rule fanRule = null;
        for (Rule r : rulesOf(dev)) {
            String fa = r.numAttr == null ? "" : r.numAttr.trim();
            String fs = r.numService == null ? "" : r.numService.trim();
            String at = r.attr == null ? "" : r.attr.trim();
            if ("fan_mode".equalsIgnoreCase(fa) || "fan_mode".equalsIgnoreCase(at)
                    || "climate.set_fan_mode".equalsIgnoreCase(fs) || fs.endsWith("/set_fan_mode")) {
                fanRule = r;
                break;
            }
        }
        if (fanRule == null || fanRule.enumMap.isEmpty()) return;
        Integer autoMi = null;
        if (!fanRule.modeResetFanValue.isEmpty()) {
            try { autoMi = Integer.valueOf(fanRule.modeResetFanValue); } catch (Exception ignored) { }
        }
        if (autoMi == null) autoMi = miEnum(fanRule.enumMap, "auto", false);
        if (autoMi == null) {
            Log.v(TAG + " 模式联动跳过：风速规则无 auto 枚举 " + dev.did);
            return;
        }
        String[] parts = fanRule.prop.split(":", 2);
        if (parts.length != 2) return;
        try {
            int siid = Integer.parseInt(parts[0].trim());
            int piid = Integer.parseInt(parts[1].trim());
            Object applied = DeviceStateStore.write(ctx, dev,
                    SpecRepository.forModelOnline(ctx, dev.model), siid, piid, autoMi);
            Log.v(TAG + " 模式切换重置自动风 " + dev.did + " " + modeRule.prop + "=" + newModeValue
                    + " -> " + fanRule.prop + "=" + applied);
        } catch (Throwable t) {
            Log.v(TAG + " 模式联动失败: " + brief(t));
        }
    }

    /** caseMap 单项下发：开/关服务缺省时按实体 domain 自动拼。*/
    private static void postCase(Case c, boolean on, Context ctx, String did, String model, String key) {
        // 带参数段的 case 是 select 这类「无开关语义」的实体：别的档位命中时不发关，
        // 否则会对 select 发一条不存在的 select.turn_off，HA 直接报 400。
        if (!on && com.mijia.devicesim.logic.CaseParams.has(c.params)) return;
        String service = on ? c.on : c.off;
        if (service == null || service.trim().isEmpty()) {
            service = domainOf(c.entity) + (on ? ".turn_on" : ".turn_off");
        }
        JSONObject payload = new JSONObject();
        try {
            payload.put("entity_id", c.entity.trim());
            for (java.util.Map.Entry<String, String> e
                    : com.mijia.devicesim.logic.CaseParams.parse(c.params).entrySet()) {
                payload.put(e.getKey(), e.getValue());
            }
        } catch (Throwable ignored) {
            return;
        }
        postService(service.trim(), payload, ctx, did, model, key);
    }

    private static boolean hasNumService(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static Boolean asBoolean(Object v) {
        return Values.asBool(v);
    }

    private static boolean isOnOffDomain(String domain) {
        return "switch".equals(domain) || "light".equals(domain) || "fan".equals(domain)
                || "climate".equals(domain) || "cover".equals(domain) || "humidifier".equals(domain)
                || "media_player".equals(domain) || "vacuum".equals(domain)
                || "input_boolean".equals(domain) || "script".equals(domain);
    }

    /** Called after HostApiPanelHook accepts doAction. */
    public static void onAction(Context ctx, String did, int siid, int aiid) {
        reloadConfigIfChanged();
        if (!ready()) return;
        SimDevice dev = device(did);
        if (dev == null || dev.extra == null) return;
        // v382：HA 开关关掉 = 动作不再打到 HA
        if (!isDeviceSwitchOn(dev)) return;
        // 动作优先取 siid:aiidN 对应的规则，其次取默认规则（prop=*），最后回退旧单映射
        Rule rule = ruleFor(dev, siid + ":aiid" + aiid);
        String eid = rule != null ? rule.entity : dev.extra.get(K_ENTITY);
        if (eid == null || eid.trim().isEmpty()) return;
        String service = rule != null ? rule.actionService : dev.extra.get(K_ACTION_SERVICE);
        if (service == null || service.trim().isEmpty()) service = rule != null ? rule.on : dev.extra.get(K_ON);
        if (service == null || service.trim().isEmpty()) {
            service = domainOf(eid) + ".turn_on";
        }
        JSONObject payload = new JSONObject();
        try {
            payload.put("entity_id", eid.trim());
            String extra = rule != null ? rule.actionPayload : dev.extra.get(K_ACTION_PAYLOAD);
            if (extra != null && !extra.trim().isEmpty()) {
                JSONObject more = new JSONObject(extra);
                java.util.Iterator<String> it = more.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    payload.put(k, more.opt(k));
                }
            }
        } catch (Throwable t) {
            Log.v(TAG + " action payload 构造失败: " + t);
            return;
        }
        postService(service.trim(), payload, ctx, did, dev.model, siid + ":aiid" + aiid);
    }

    private static SimDevice device(String did) {
        if (did == null) return null;
        try {
            return ConfigRepository.current().findEnabledByDid(did);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String domainOf(String entityId) {
        int dot = entityId.indexOf('.');
        return dot > 0 ? entityId.substring(0, dot) : "homeassistant";
    }

    /**
     * HA REST API 的服务端点是 /api/services/domain/service（斜杠分隔），
     * 而配置里填的是 HA 服务 ID "domain.service"（点分隔）。
     * 之前直接把 "switch.turn_on" 拼到 "/api/services/" 后面，得到
     * "/api/services/switch.turn_on"，HA 一律返回 404 —— 命令其实是发出去了，
     * 只是打错了地址。这里统一把第一个点换成斜杠。
     * 若用户已经填了斜杠形式（switch/turn_on），保持原样不重复转换。
     */
    private static void postService(final String service, final JSONObject payload, final Context ctx,
                                    final String did, final String model, final String key) {
        final String path = "/api/services/" + HaServices.path(service);
        execute(new Runnable() {
            @Override
            public void run() {
                long t0 = System.currentTimeMillis();
                String outcome = "未执行";
                // 写命令最多试两次：网络抖动、HA 正在重启这类瞬时失败重试一次就够，
                // 4xx（令牌/服务名错）重试也没意义，直接记账。每次失败都写流水，
                // 诊断里能看到 "HTTP 502 (重试 1)" 这样的痕迹。
                for (int attempt = 0; attempt < 2; attempt++) {
                    HttpURLConnection conn = null;
                    boolean retryable;
                    try {
                        conn = open("POST", path, payload.toString());
                        int code = conn.getResponseCode();
                        outcome = "HTTP " + code;
                        if (code >= 200 && code < 300) {
                            Log.v(TAG + " HA 命令已下发 " + path + " " + payload);
                            sLastPoll = 0L;
                            // v580：一条命令后立刻重拉整份 states，连点几下就是几次全量拉取，
                            // 既占带宽又拖慢后续命令。刚同步过（1 秒内）就交给常规轮询收口。
                            if (System.currentTimeMillis() - sLastPollDone > 1000L) {
                                doPoll(ctx, "cmd", false);
                            }
                            retryable = false;
                        } else {
                            Log.w(TAG + " HA 命令失败 " + path + " -> " + code);
                            retryable = code >= 500;
                        }
                    } catch (Throwable t) {
                        outcome = "异常 " + brief(t);
                        Log.e(TAG + " HA 命令异常 " + path, t);
                        retryable = true;
                    } finally {
                        // v580：2xx 的响应体已经读完，交给 keep-alive 池复用；
                        // 失败/异常的连接继续 disconnect，免得把坏 socket 留在池子里。
                        if (outcome.startsWith("HTTP 2")) {
                            HaHttp.keepAlive(conn);
                        } else {
                            close(conn);
                        }
                        // 诊断里显示实际请求路径，下次导出一眼能看出拼对了没
                        recordHa(ctx, did, model, key,
                                attempt == 0 ? outcome : outcome + "（重试后）",
                                System.currentTimeMillis() - t0, path);
                    }
                    if (!retryable || attempt == 1) break;
                    try {
                        Thread.sleep(400L);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        });
    }

    private static void recordHa(Context ctx, String did, String model, String key,
                                 String outcome, long costMs) {
        recordHa(ctx, did, model, key, outcome, costMs, "GET /api/states");
    }

    /** 把 HA 请求结果写进调用流水，调试导出里直接看得到成没成。 */
    private static void recordHa(Context ctx, String did, String model, String key,
                                 String outcome, long costMs, String service) {
        try {
            CallLog.record(ctx, OP_HA, did, model, key, service, outcome, costMs, "ha-bridge");
        } catch (Throwable ignored) {
        }
    }

    private static String brief(Throwable t) {
        String s = t == null ? "" : String.valueOf(t);
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    /**
     * v536：一次校验整份 haMap —— 以前 v533 的「校验这条」只能逐条点，二十条要点二十次；
     * 这里只拉一次 /api/states、一次 /api/services，再逐条本地比对，网络请求数与规则条数无关。
     *
     * <p>返回逐条结果（「第 3 条：✓ state=on」/「第 4 条：✗ 服务 light.turn_on 不存在」）；
     * 网络级失败时返回单条说明，调用方直接展示。
     */
    public static List<String> probeAll(String baseUrl, String token, List<HaRuleProbe.Plan> plans) {
        List<String> out = new ArrayList<>();
        if (plans == null || plans.isEmpty()) return out;
        final String base = normalizeBase(baseUrl);
        final String tok = token == null ? null : token.trim();
        if (base == null || base.isEmpty()) {
            out.add("还没填 HA 地址。");
            return out;
        }
        if (tok == null || tok.isEmpty()) {
            out.add("还没填长期访问令牌。");
            return out;
        }

        String statesJson;
        try {
            statesJson = getBody(base, tok, "/api/states");
        } catch (Throwable t) {
            int code = httpCode(t);
            if (code == 401 || code == 403) out.add("✗ 令牌无效（HTTP " + code + "）");
            else if (code > 0) out.add("✗ 拉实体清单失败：HTTP " + code);
            else out.add("✗ 连不上：" + brief(t));
            return out;
        }

        boolean needService = false;
        for (HaRuleProbe.Plan p : plans) {
            if (p != null && p.needsService()) needService = true;
        }
        String servicesJson = "";
        if (needService) {
            try {
                servicesJson = getBody(base, tok, "/api/services");
            } catch (Throwable t) {
                int code = httpCode(t);
                if (code > 0) out.add("✗ 读服务列表失败：HTTP " + code);
                else out.add("✗ 读服务列表异常：" + brief(t));
                return out;
            }
        }

        for (int i = 0; i < plans.size(); i++) {
            HaRuleProbe.Plan p = plans.get(i);
            int no = i + 1;
            if (p == null || p.entity.isEmpty()) {
                out.add("第 " + no + " 条：没填实体");
                continue;
            }
            String state = HaRuleProbe.stateOf(statesJson, p.entity);
            if (state == null) {
                out.add("第 " + no + " 条：✗ " + p.entity + " 在 HA 里找不到");
                continue;
            }
            if (p.checksAttr()) {
                java.util.Set<String> keys = HaRuleProbe.attributesOf(statesJson, p.entity);
                if (!keys.contains(p.attr)) {
                    String have = HaRuleProbe.attrKeysText(keys);
                    out.add("第 " + no + " 条：✗ " + p.entity + " 没有属性 " + p.attr
                            + (have.isEmpty() ? "（没有可读属性）" : "（有：" + have + "）"));
                    continue;
                }
            }
            if (p.needsService() && !HaRuleProbe.hasService(servicesJson, p.service)) {
                out.add("第 " + no + " 条：✗ 服务 " + p.service + " 不存在");
                continue;
            }
            out.add("第 " + no + " 条：✓ state=" + state
                    + (p.needsService() ? "，服务 " + p.service + " 在" : ""));
        }
        return out;
    }

    /* ---------- 连接测试（给管理界面「测试连接」按钮用） ---------- */

    /** 测试结果：ok 是否连通并认证通过；code HTTP 码（0=网络层失败）；detail 给用户看的说明。 */
    public static final class TestResult {
        public final boolean ok;
        public final int code;
        public final String detail;
        public TestResult(boolean ok, int code, String detail) {
            this.ok = ok;
            this.code = code;
            this.detail = detail;
        }
    }

    /**
     * 用传入的地址/令牌直接测 HA 连接——刻意不依赖 sBaseUrl/sToken，
     * 因为管理 App 进程里这两个全局量没初始化，且用户可能还没保存输入框里的新值。
     * GET /api/ 是 HA 认证探针：200=通且令牌有效，401=令牌错，404=地址不是 HA。
     * 同步方法，调用方必须在子线程执行。
     */
    public static TestResult testConnection(String baseUrl, String token) {
        if (baseUrl == null || baseUrl.trim().isEmpty())
            return new TestResult(false, 0, "请先填 HA 地址");
        if (token == null || token.trim().isEmpty())
            return new TestResult(false, 0, "请先填长期访问令牌");
        String url = baseUrl.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://" + url;
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        HttpURLConnection c = null;
        try {
            c = HaHttp.open(url, token.trim(), "GET", "/api/", null,
                    HaHttp.TEST_TIMEOUT_MS, HaHttp.TEST_TIMEOUT_MS);
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) {
                return new TestResult(true, code, "连接成功 · 令牌有效（HTTP " + code + "）");
            }
            if (code == 401 || code == 403) {
                return new TestResult(false, code, "令牌无效（HTTP " + code + "）——请重新生成长期访问令牌");
            }
            if (code == 404) {
                return new TestResult(false, code, "地址不是 Home Assistant（HTTP 404）——检查端口是否为 8123");
            }
            return new TestResult(false, code, "HA 返回 HTTP " + code);
        } catch (Throwable t) {
            String m = t.getMessage();
            if (m == null || m.trim().isEmpty()) m = String.valueOf(t);
            String hint = m.length() > 90 ? m.substring(0, 90) : m;
            return new TestResult(false, 0, "连不上：" + hint);
        } finally {
            close(c);
        }
    }

    /** 实体选择器回调：完整实体（带 attributes），error 非空表示拉取失败。 */
    public interface EntityCb {
        void done(java.util.List<HaEntity> list, String error);
    }

    /**
     * 给「HA 映射 → 实体选择」用：后台拉一次 /api/states，回主线程给实体清单。
     * 与轮询共用 sBaseUrl / sToken，调用前先 init(ctx) 保证配置已载入。
     */
    public static void fetchEntities(final Context ctx, final EntityCb cb) {
        init(ctx);
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                deliver(loadEntities(sBaseUrl, sToken), cb);
            }
        });
    }

    /**
     * 用界面上「HA 连接设置」里当前输入的地址/令牌直接拉实体 —— 不看 sEnabled，
     * 也不依赖进程里是否 init 过。用户点「从 HA 选实体」时配置还没保存也能用，
     * 拉失败时错误信息能指到具体原因（令牌错 / 端口错 / 连不上）。
     */
    public static void fetchEntities(final String baseUrl, final String token, final EntityCb cb) {
        final String base = normalizeBase(baseUrl);
        final String tok = token == null ? null : token.trim();
        final String key = entityCacheKey(base, tok);
        // v519：命中缓存就直接回调。映射弹窗、编辑映射、选实体三个入口都要这份 2000 条的
        // 清单，以前每次点都重新拉一遍 /api/states（MB 级响应 + 解析），弹窗就慢半拍。
        java.util.List<HaEntity> hot = hotEntities(key, CACHE_FRESH_MS);
        if (hot != null) {
            deliverList(hot, cb);
            if (hotEntities(key, CACHE_TTL_MS) == null) refreshEntities(base, tok, key);
            return;
        }
        java.util.List<HaEntity> warm = hotEntities(key, CACHE_TTL_MS);
        if (warm != null) {
            deliverList(warm, cb);
            refreshEntities(base, tok, key);
            return;
        }
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                deliver(loadEntities(base, tok), cb);
            }
        });
    }

    /** 提前把实体清单拉进缓存（进编辑页/打开 HA 映射弹窗时调用，用户点按钮就几乎不用等）。*/
    public static void prefetchEntities(final String baseUrl, final String token) {
        final String base = normalizeBase(baseUrl);
        final String tok = token == null ? null : token.trim();
        if (base == null || base.isEmpty() || tok == null || tok.isEmpty()) return;
        final String key = entityCacheKey(base, tok);
        if (hotEntities(key, CACHE_FRESH_MS) != null) return;
        refreshEntities(base, tok, key);
    }

    /**
     * 校验一条 haMap 规则引用的实体与服务（v533，纯只读）。调用方须已在子线程。
     *
     * <p>先 {@code GET /api/states} 找实体（顺带把 state 带回来），再 {@code GET /api/services}
     * 看服务名拼没拼错。不发任何写命令，点一次不会把灯打开。
     */
    public static String probeRule(String baseUrl, String token, HaRuleProbe.Plan plan) {
        if (plan == null || plan.entity.isEmpty()) return "这条规则没有填实体，先选一个实体。";
        final String base = normalizeBase(baseUrl);
        final String tok = token == null ? null : token.trim();
        if (base == null || base.isEmpty()) return "还没填 HA 地址。";
        if (tok == null || tok.isEmpty()) return "还没填长期访问令牌。";

        StringBuilder sb = new StringBuilder();
        JSONObject stateObj = null;   // v537：属性核对要用，作用域提到方法级
        // ① 实体在不在
        try {
            stateObj = new JSONObject(getBody(base, tok, "/api/states/" + plan.entity));
        } catch (Throwable t) {
            int code = httpCode(t);
            if (code == 404) return "✗ 实体 " + plan.entity + " 在 HA 里找不到（改名或已删除）。";
            if (code == 401 || code == 403) return "✗ 令牌无效（HTTP " + code + "）。";
            if (code > 0) return "✗ 读取实体失败：HTTP " + code + "。";
            return "✗ 连不上：" + brief(t);
        }
        sb.append("✓ 实体在，当前 state=").append(stateObj.optString("state", "?"));

        // v537：attr 写了实体上不存在的属性时，运行期读到 null（面板动、HA 不动）
        if (plan.checksAttr()) {
            java.util.Set<String> keys = HaRuleProbe.attributesOfState(stateObj);
            if (!keys.contains(plan.attr)) {
                String have = HaRuleProbe.attrKeysText(keys);
                return "✗ 实体 " + plan.entity + " 没有属性 " + plan.attr
                        + (have.isEmpty() ? "（这个实体没有可读属性）。" : "（它有：" + have + "）。");
            }
            sb.append("，✓ 属性 ").append(plan.attr).append(" 在");
        }

        if (!plan.needsService()) {
            if (!plan.note.isEmpty()) sb.append("（").append(plan.note).append("）");
            return sb.toString();
        }

        // ② 服务名在不在
        try {
            String body = getBody(base, tok, "/api/services");
            if (!HaRuleProbe.hasService(body, plan.service)) {
                return sb + "；✗ 服务 " + plan.service + " 不存在，检查服务名或实体域。";
            }
            sb.append("；✓ 服务 ").append(plan.service).append(" 存在");
        } catch (Throwable t) {
            int code = httpCode(t);
            if (code > 0) return sb + "；✗ 读服务列表失败：HTTP " + code + "。";
            return sb + "；✗ 读服务列表异常：" + brief(t);
        }
        if (!plan.note.isEmpty()) sb.append("（").append(plan.note).append("）");
        return sb.toString();
    }

    /**
     * 同步拿一份实体 ID 集合（v532，体检核 haMap 用）。调用方必须已在子线程。
     *
     * <p>先看 2 分钟内的缓存：体检前脚刚测完连接，这里再拉一遍 MB 级的 /api/states
     * 会让「正在检查」多卡一两秒；缓存没有才走网络。拉失败返回空集合，
     * 体检那边按「本次没拿到清单，跳过映射核对」处理，不影响其它项。
     */
    public static java.util.Set<String> entityIdsNow(String baseUrl, String token) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        final String base = normalizeBase(baseUrl);
        final String tok = token == null ? null : token.trim();
        if (base == null || base.isEmpty() || tok == null || tok.isEmpty()) return out;
        java.util.List<HaEntity> list = hotEntities(entityCacheKey(base, tok), CACHE_TTL_MS);
        if (list == null) {
            EntityResult r = loadEntities(base, tok);
            if (r.error != null) return out;
            list = r.list;
        }
        if (list != null) {
            for (HaEntity e : list) if (e != null && !e.id.isEmpty()) out.add(e.id);
        }
        return out;
    }

    private static void refreshEntities(final String base, final String tok, final String key) {
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                loadEntities(base, tok);
            }
        });
    }

    /* ---------- 实体清单缓存（v519） ---------- */

    /** 20 秒内直接复用（连点两次弹窗、三个入口来回切都在这窗口里）。*/
    private static final long CACHE_FRESH_MS = 20_000L;
    /** 超过 2 分钟就必须重新拉，避免拿旧实体去配映射。*/
    private static final long CACHE_TTL_MS = 120_000L;

    private static volatile String sCacheKey = "";
    private static volatile long sCacheAt = 0L;
    private static volatile java.util.List<HaEntity> sCacheList;

    private static String entityCacheKey(String base, String token) {
        return (base == null ? "" : base) + "|" + (token == null ? "" : token);
    }

    private static java.util.List<HaEntity> hotEntities(String key, long maxAgeMs) {
        java.util.List<HaEntity> list = sCacheList;
        if (list == null || !key.equals(sCacheKey)) return null;
        if (System.currentTimeMillis() - sCacheAt > maxAgeMs) return null;
        return list;
    }

    private static void storeEntities(String key, java.util.List<HaEntity> list) {
        if (list == null || list.isEmpty()) return;
        sCacheList = list;
        sCacheKey = key;
        sCacheAt = System.currentTimeMillis();
    }

    /** 缓存命中时的回调：同样回主线程，调用方不用关心走没走网络。*/
    private static void deliverList(final java.util.List<HaEntity> list, final EntityCb cb) {
        if (cb == null) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                cb.done(list, null);
            }
        });
    }

    private static final class EntityResult {
        final java.util.List<HaEntity> list = new java.util.ArrayList<HaEntity>();
        String error;
    }

    private static EntityResult loadEntities(String baseUrl, String token) {
        EntityResult r = new EntityResult();
        boolean loaded = false;
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            r.error = "还没有填 HA 地址";
            return r;
        }
        if (token == null || token.trim().isEmpty()) {
            r.error = "还没有填长期访问令牌";
            return r;
        }
        HttpURLConnection conn = null;
        try {
            conn = HaHttp.open(normalizeBase(baseUrl), token.trim(), "GET", "/api/states", null,
                    HaHttp.TEST_TIMEOUT_MS, HaHttp.TEST_TIMEOUT_MS);
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) {
                r.error = "令牌无效（HTTP " + code + "），请到 HA「长期访问令牌」重新生成";
                return r;
            }
            if (code == 404) {
                r.error = "地址不是 Home Assistant（HTTP 404），检查端口是否为 8123";
                return r;
            }
            if (code != 200) {
                r.error = "HA 返回 HTTP " + code;
                return r;
            }
            JSONArray arr = new JSONArray(readAll(conn.getInputStream()));
            loaded = true;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("entity_id", "");
                if (id.isEmpty()) continue;
                r.list.add(new HaEntity(id,
                        o.optString("state", ""),
                        o.optJSONObject("attributes")));
            }
        } catch (Throwable t) {
            String m = t.getMessage();
            if (m == null || m.trim().isEmpty()) m = String.valueOf(t);
            r.error = "连不上：" + (m.length() > 120 ? m.substring(0, 120) : m);
        } finally {
            // v580：清单是 MB 级的，成功时把连接还回池子，下一次（换配置/过期重拉）少一次握手
            if (loaded) {
                HaHttp.keepAlive(conn);
            } else {
                close(conn);
            }
        }
        if (r.error == null) storeEntities(entityCacheKey(baseUrl, token), r.list);
        return r;
    }

    private static void deliver(final EntityResult r, final EntityCb cb) {
        if (cb == null) return;
        Handler main = new Handler(Looper.getMainLooper());
        main.post(new Runnable() {
            @Override
            public void run() {
                cb.done(r.list, r.error);
            }
        });
    }

    /** 补 http:// 前缀、去掉结尾斜杠，和 testConnection 的规整保持一致。*/
    public static String normalizeBase(String baseUrl) {
        if (baseUrl == null) return null;
        String url = baseUrl.trim();
        if (url.isEmpty()) return url;
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://" + url;
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    /** 从 {@link #getBody} 抛出的 "HTTP 401" 里取状态码；不是这类异常返回 0。*/
    private static int httpCode(Throwable t) {
        String m = t == null ? null : t.getMessage();
        if (m == null || !m.startsWith("HTTP ")) return 0;
        try {
            return Integer.parseInt(m.substring(5).trim());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /* ---------- tiny HTTP helper ---------- */

    private static HttpURLConnection open(String method, String path, String body) throws Exception {
        return HaHttp.open(sBaseUrl, sToken, method, path, body);
    }

    /**
     * v581：GET 一条路径拿回响应体 —— 「打开 → 判 200 → 读干净 → 还池 / 关门」只写一遍。
     *
     * <p>收敛前 fetchFocus / fetchAll / loadEntities / probeRule / probeAll 各抄一份：
     * 有的成功不还池（probe 三处仍 disconnect），有的判码漏出错流，改一处容易漏另外几处。
     * 非 200 抛 IOException（消息里带状态码），响应体为空也照常返回。
     */
    private static String getBody(String base, String tok, String path) throws Exception {
        HttpURLConnection c = null;
        boolean done = false;
        try {
            c = HaHttp.open(base, tok, "GET", path, null);
            int code = c.getResponseCode();
            if (code != 200) {
                InputStream es = c.getErrorStream();
                if (es != null) readAll(es);
                throw new java.io.IOException("HTTP " + code);
            }
            String body = readAll(c.getInputStream());
            done = true;
            return body;
        } finally {
            if (c != null) {
                if (done) {
                    HaHttp.keepAlive(c);   // v580：读干净了才还池，省掉下一轮 TCP/TLS 握手
                } else {
                    HaHttp.close(c);
                }
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            return readAll((InputStream) in);
        } finally {
            in.close();
        }
    }

    private static void close(HttpURLConnection c) {
        if (c == null) return;
        try {
            c.disconnect();
        } catch (Throwable ignored) {
        }
    }
}
