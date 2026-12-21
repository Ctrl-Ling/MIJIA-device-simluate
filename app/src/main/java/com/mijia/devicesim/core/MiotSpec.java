/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-15 20:09:50 +08:00
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MIoT Spec 的只读模型（官方 JSON 结构：services -> properties / actions / events）。
 *
 * 为什么要在模块里自己解析一遍：假设备的属性初值编辑器、状态机的取值校验、
 * 以及喂给米家 spec 面板的 propInfo，全部要以 spec 为唯一依据（plan Phase 2 状态机的根据）。
 * 米家自己的 spec 解析类是混淆+版本相关的，不能依赖。
 */
public class MiotSpec {

    public static final String FORMAT_BOOL = "bool";
    public static final String FORMAT_INT32 = "int32";
    public static final String FORMAT_FLOAT = "float";
    public static final String FORMAT_STRING = "string";

    public final String urn;
    public final String model;
    public final String description;
    public final String nameCn;
    public final List<Service> services = new ArrayList<>();

    private final JSONObject raw;

    public MiotSpec(JSONObject raw) {
        this.raw = raw;
        this.urn = raw.optString("type");
        this.model = raw.optString("model");
        this.description = raw.optString("description");
        this.nameCn = raw.optString("nameCn", raw.optString("title", ""));
        JSONArray svcs = raw.optJSONArray("services");
        if (svcs != null) {
            for (int i = 0; i < svcs.length(); i++) {
                JSONObject s = svcs.optJSONObject(i);
                if (s != null) services.add(new Service(s));
            }
        }
    }

    public JSONObject raw() {
        return raw;
    }

    /**
     * 夜间自查第 29 轮：导出 spec 时把「这份 spec 属于哪个型号」写进内容。
     *
     * <p>官方 instance 只有 {@code type/description/services}，<b>没有 {@code model} 字段</b>，
     * 所以型号库导出的每一份都不带身份。换机 / 重装后「导入 spec」只能靠 urn 反推型号，
     * 而 urn 里只有「品牌-产品」（{@code xiaomi.airp.ua3} → {@code xiaomi-ua3}），
     * 三段型号根本还原不回来 —— 结果每份都落到同一个错键上互相覆盖，界面还说「已导入 N 个」。
     *
     * <p>只补缺、不改原文：已有非空 {@code model} 的原样返回同一个对象（用户手改过的不顶掉）；
     * 补的时候返回<b>副本</b>，不污染型号库缓存里那份 raw。
     */
    public static JSONObject withModel(JSONObject raw, String model) {
        if (raw == null || model == null) return raw;
        String want = model.trim();
        if (want.isEmpty()) return raw;
        String has = raw.optString("model", "");
        if (has != null && !has.trim().isEmpty()) return raw;
        try {
            JSONObject copy = new JSONObject(raw.toString());
            copy.put("model", want);
            return copy;
        } catch (Throwable t) {
            return raw;
        }
    }

    public boolean isValid() {
        return !services.isEmpty();
    }

    /**
     * 夜间自查第 32 轮：一份 spec 为什么<b>读不回来</b>；能用就返回空串。
     *
     * <p>读侧（{@code SpecRepository.lookup}）判一份 spec 能不能用只有一条规矩：
     * {@link #isValid()}，即 services 非空。写侧（{@code SpecRepository.importSpec}）以前
     * 只验「是不是合法 JSON」—— 于是 {@code {"type":…,"services":[]}} 这种壳子能写进盘、
     * 回执报「入库 1 个型号」，型号库那行也确实出现了，可米家每次读都被判无效，
     * 面板永远空白，用户还以为已经补全了（教训 1、6）。</p>
     *
     * <p>这里把读侧那条规矩原样暴露给写侧用，不给第二把尺子：判据仍是 {@link #isValid()}，
     * 构造一份 {@link MiotSpec} 再看它 —— 与读侧解析的是同一个构造函数，连
     * 「services 里全是 null」这种脏数据也判得一样。</p>
     */
    public static String whyUnusable(JSONObject raw) {
        if (raw == null) return "不是合法的 spec 对象（内容为空）";
        if (new MiotSpec(raw).isValid()) return "";
        return "spec 里没有可用的 services（0 个服务），米家按「没有规格」处理 —— 这份写进去也读不到";
    }

    /** 从 URN 里取人类可读的类型名，例如 urn:miot-spec-v2:device:light:0000A001:xxx:1 -> light。*/
    public String deviceType() {
        return typeSegment(urn);
    }

    public String category() {
        String t = deviceType();
        return t.isEmpty() ? "设备" : t;
    }

    public static String typeSegment(String urn) {
        if (urn == null) return "";
        String[] parts = urn.split(":");
        // urn:miot-spec-v2:device:light:0000A001:model:1
        // [0]=urn [1]=miot-spec-v2 [2]=device/service/property [3]=light ← 这一段才是人类可读的类型
        return parts.length >= 4 ? parts[3] : "";
    }

    /* ---------- 查询 ---------- */

    /**
     * 取「遥控」那一条属性的 key，形如 {@code prop.2.1}；没有则返回空串。
     *
     * <p>这是复刻米家 {@code nff.OooO0o(String)} 的行为 —— 11.11.601 的
     * {@code SpecStateUpdater.updateState} 会对每台设备算出这个 key 并**追加**进订阅表，
     * 逻辑是「在 {@code recommended-standard} 服务里找 {@code remote-controllable} 属性」。
     * 那个静态工具的名字极具误导性：它的入参是设备的 {@code specUrn}，但返回值是一条
     * **属性 key**、不是 urn（异常分支的日志就是 {@code getRemoteControlPropKey specInstance is null}）。
     *
     * <p>为什么值得单独补：{@code updateState} 被跳过时这一步也一起没了，订阅表里少了这条
     * 遥控属性，远程控制的回执就走不到卡片。原先的实现把它当「specUrn 噪音」剔掉，方向正好相反。
     */
    public String remoteControlPropKey() {
        for (Service s : services) {
            if (!"recommended-standard".equals(typeSegment(s.type))) continue;
            for (Prop p : s.properties) {
                if (!"remote-controllable".equals(typeSegment(p.type))) continue;
                return "prop." + s.iid + "." + p.iid;
            }
        }
        return "";
    }

    public Prop findProp(int siid, int piid) {
        Prop p = propIndex().get(indexKey(siid, piid));
        if (p != null) return p;
        // 索引建好之后仍是空 = 真没有这条属性；保留线性兜底只为应对 iid 超界的极端 spec。
        if (siid >= 0 && siid < INDEX_SERVICE_MAX && piid >= 0 && piid < INDEX_PROP_MAX) return null;
        for (Service s : services) {
            if (s.iid != siid) continue;
            for (Prop p2 : s.properties) if (p2.iid == piid) return p2;
        }
        return null;
    }

    public Action findAction(int siid, int aiid) {
        Action a = actionIndex().get(indexKey(siid, aiid));
        if (a != null) return a;
        if (siid >= 0 && siid < INDEX_SERVICE_MAX && aiid >= 0 && aiid < INDEX_PROP_MAX) return null;
        for (Service s : services) {
            if (s.iid != siid) continue;
            for (Action a2 : s.actions) if (a2.iid == aiid) return a2;
        }
        return null;
    }

    /* ---------- v576：属性/动作索引 ---------- */

    /**
     * 面板每读一个属性都要 {@code findProp(siid, piid)}，旧实现是两层线性遍历
     * （services × properties）。spec 解析完不再变化，按 {@code siid,piid} 建一次索引，
     * 之后都是 O(1) 查表 —— 一台空调 5 个 service、30 条属性时省下的不止是循环，
     * 还有每帧重复扫同一个列表的 CPU 缓存抖动。
     */
    private static final int INDEX_SERVICE_MAX = 256;
    private static final int INDEX_PROP_MAX = 256;

    private static int indexKey(int siid, int piid) {
        return (siid << 8) | (piid & 0xFF);
    }

    private transient volatile Map<Integer, Prop> sPropIndex;
    private transient volatile Map<Integer, Action> sActionIndex;

    private Map<Integer, Prop> propIndex() {
        Map<Integer, Prop> idx = sPropIndex;
        if (idx != null) return idx;
        Map<Integer, Prop> built = new HashMap<>();
        for (Service s : services) {
            if (s.iid < 0 || s.iid >= INDEX_SERVICE_MAX) continue;
            for (Prop p : s.properties) {
                if (p.iid < 0 || p.iid >= INDEX_PROP_MAX) continue;
                Integer k = indexKey(s.iid, p.iid);
                if (!built.containsKey(k)) built.put(k, p);
            }
        }
        sPropIndex = built;
        return built;
    }

    private Map<Integer, Action> actionIndex() {
        Map<Integer, Action> idx = sActionIndex;
        if (idx != null) return idx;
        Map<Integer, Action> built = new HashMap<>();
        for (Service s : services) {
            if (s.iid < 0 || s.iid >= INDEX_SERVICE_MAX) continue;
            for (Action a : s.actions) {
                if (a.iid < 0 || a.iid >= INDEX_PROP_MAX) continue;
                Integer k = indexKey(s.iid, a.iid);
                if (!built.containsKey(k)) built.put(k, a);
            }
        }
        sActionIndex = built;
        return built;
    }

    /**
     * v497：摊平后的属性列表缓存。
     *
     * <p>状态机写属性、卡片批量读、面板构建都会遍历全量属性；spec 解析完就不再变，
     * 没必要每次调用都新建一个 ArrayList 再把各 service 的属性 addAll 一遍。
     * 返回只读视图，调用方只遍历（已核实全部调用点都不修改返回值）。
     */
    private transient volatile List<Prop> sAllProps;

    public List<Prop> allProps() {
        List<Prop> cached = sAllProps;
        if (cached != null) return cached;
        List<Prop> out = new ArrayList<>();
        for (Service s : services) out.addAll(s.properties);
        List<Prop> frozen = Collections.unmodifiableList(out);
        sAllProps = frozen;
        return frozen;
    }

    /**
     * 面板上值得露出来的属性：可写 + 可通知的只读量。
     * 纯只读且没通知能力的（manufacturer/model/serial-number 这类）过滤掉，
     * 不然属性编辑器第一屏全是无意义的字符串。
     */
    public List<Prop> editableProps() {
        List<Prop> out = new ArrayList<>();
        for (Service s : services) {
            for (Prop p : s.properties) {
                if (p.writable() || p.notifiable()) out.add(p);
            }
        }
        return out;
    }

    /**
     * v560：spec 里是否带 Wi-Fi 连接状态属性（{@code wifi-state}）。
     *
     * <p>随身蓝牙音箱 {@code xiaomi.btspker.oh3s} 是 type=wifi 的 BLE-Spec 页：顶部 Wi-Fi 图标
     * 只认页面事件 {@code _outBLESpecWiFiConnectStateChanged}，属性本身则用于状态机镜像与
     * 面板读值。插件页订阅应答（{@code SpecSubscribeStub}）用这个判据决定要不要替页面补发
     * Wi-Fi 已连接事件，新增同族型号零改动。
     */
    public boolean hasWifiState() {
        // v576：订阅应答、面板构建都会问一次，扫全量属性 + 每条小写化的结论按 spec 缓存。
        Boolean cached = sHasWifiState;
        if (cached != null) return cached;
        boolean found = false;
        for (Prop p : allProps()) {
            if (p.type == null) continue;
            String t = p.type.toLowerCase(Locale.ROOT);
            if (t.contains(":wifi-state") || t.contains(":wifi_state")) {
                found = true;
                break;
            }
        }
        sHasWifiState = found;
        return found;
    }

    private transient volatile Boolean sHasWifiState;

    /* ---------- 取值处理 ---------- */

    /** 把任意输入按 spec 归一到合法值；不合法时就近取值而不是抛错。*/
    public Object coerce(Prop p, Object input) {
        if (p == null || input == null) return p == null ? null : defaultValue(p);
        try {
            if (p.hasValueList()) {
                Double numeric = asDoubleOrNull(input);
                if (numeric != null) {
                    // 枚举：命中就用，没命中用第一个合法值
                    for (ValueUnit v : p.valueList) {
                        Double candidate = asDoubleOrNull(v.value);
                        if (candidate != null && Math.abs(candidate - numeric) < 1e-9) return v.value;
                    }
                }
                String text = String.valueOf(input);
                for (ValueUnit v : p.valueList) if (String.valueOf(v.value).equals(text)) return v.value;
                return p.valueList.get(0).value;
            }
            switch (p.format) {
                case FORMAT_BOOL: {
                    if (input instanceof Boolean) return input;
                    Double d = asDoubleOrNull(input);
                    if (d != null) return d != 0.0;
                    String s = String.valueOf(input).trim().toLowerCase(Locale.ROOT);
                    return s.equals("true") || s.equals("on") || s.equals("开") || s.equals("1");
                }
                case FORMAT_FLOAT: {
                    Double d = asDoubleOrNull(input);
                    if (d == null) return defaultValue(p);
                    return clampFloat(p, d);
                }
                case FORMAT_STRING:
                    return String.valueOf(input);
                default: {
                    Double d = asDoubleOrNull(input);
                    if (d == null) return defaultValue(p);
                    return clampInt(p, d);
                }
            }
        } catch (Throwable t) {
            Log.v("coerce 失败 " + p.key() + ": " + t);
            return defaultValue(p);
        }
    }

    public double clampFloat(Prop p, double v) {
        if (p.range != null) {
            if (p.range.length > 0) v = Math.max(p.range[0], v);
            if (p.range.length > 1) v = Math.min(p.range[1], v);
            if (p.range.length > 2 && p.range[2] > 0) {
                double min = p.range.length > 0 ? p.range[0] : 0;
                v = min + Math.round((v - min) / p.range[2]) * p.range[2];
            }
        }
        return roundDisplay(v);
    }

    public long clampInt(Prop p, double v) {
        return Math.round(clampFloat(p, v));
    }

    private static double roundDisplay(double v) {
        // 浮点步进容易出现 25.400000000000002，面板显示和回写都不好看
        return Math.round(v * 1e6) / 1e6;
    }

    /** spec 里第一个合法值：可写属性给中位/最小，只读属性给最小。*/
    public Object defaultValue(Prop p) {
        if (p == null) return null;
        if (p.hasValueList()) return p.valueList.get(0).value;
        switch (p.format) {
            case FORMAT_BOOL:
                // 远程控制开关要默认「允许」：热水器面板读 prop.8.1（type 里带 remote-control），
                // 读到 false 就判定「因故障远程锁定」，整页顶一条黄条、开机按钮也点不动
                if (p.type != null && p.type.contains("remote-control")) return Boolean.TRUE;
                return Boolean.FALSE;
            case FORMAT_STRING:
                return "";
            case FORMAT_FLOAT: {
                double base = p.range != null && p.range.length > 0 ? p.range[0] : 0;
                double cap = p.range != null && p.range.length > 1 ? p.range[1] : 100;
                // 只读数值给最小值：中位是给人调的数（目标温度），只读的多半是状态位/故障码，
                // 比如热水器 prop.2.1 Device Fault 的范围是 0..999999999，中位 5e8 会被
                // 插件按位拆成「6 个故障」，面板直接顶着一条红黄条
                return roundDisplay(p.writable() ? base + (cap - base) / 2 : base);
            }
            default: {
                double base = p.range != null && p.range.length > 0 ? p.range[0] : 0;
                double cap = p.range != null && p.range.length > 1 ? p.range[1] : 100;
                return Math.round(p.writable() ? base + (cap - base) / 2 : base);
            }
        }
    }

    private static Double asDoubleOrNull(Object o) {
        if (o == null) return null;
        if (o instanceof Number) return ((Number) o).doubleValue();
        if (o instanceof Boolean) return ((Boolean) o) ? 1.0 : 0.0;
        try {
            return Double.parseDouble(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /* ---------- 结构体 ---------- */

    public static class Service {
        public final int iid;
        public final String type;
        public final String description;
        public final List<Prop> properties = new ArrayList<>();
        public final List<Action> actions = new ArrayList<>();
        public final List<Event> events = new ArrayList<>();

        Service(JSONObject o) {
            iid = o.optInt("iid");
            type = o.optString("type");
            description = o.optString("description");
            JSONArray ps = o.optJSONArray("properties");
            if (ps != null) for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.optJSONObject(i);
                if (p != null) properties.add(new Prop(iid, p));
            }
            JSONArray as = o.optJSONArray("actions");
            if (as != null) for (int i = 0; i < as.length(); i++) {
                JSONObject a = as.optJSONObject(i);
                if (a != null) actions.add(new Action(iid, a));
            }
            JSONArray es = o.optJSONArray("events");
            if (es != null) for (int i = 0; i < es.length(); i++) {
                JSONObject e = es.optJSONObject(i);
                if (e != null) events.add(new Event(iid, e));
            }
        }

        public String name() {
            String seg = typeSegment(type);
            return seg.isEmpty() ? "service" + iid : seg;
        }
    }

    public static class Prop {
        public final int siid;
        public final int iid;
        public final String type;
        public final String description;
        /** 官方 spec 自带的中文名（{@code comment}），有就直接用，比词表翻得准。*/
        public final String comment;
        public final String format;
        public final List<String> access = new ArrayList<>();
        public final List<ValueUnit> valueList = new ArrayList<>();
        public final double[] range;
        public final String unit;

        /* ---------- v576：按需计算的判定结果缓存 ---------- */

        /**
         * type 的小写形式。面板每帧每条属性都会问 {@code isConnectState / isSyncState /
         * isBatteryLevel}，旧实现每次都 {@code type.toLowerCase()} 新分配一个字符串，
         * 一台设备几十条属性、面板刷新几十帧，等于每秒上千次无意义的小对象分配。
         * type 在解析完就固定，算一次存下来。
         */
        private transient volatile String sTypeLower;

        private String lowerType() {
            String t = sTypeLower;
            if (t == null) {
                t = type == null ? "" : type.toLowerCase(Locale.ROOT);
                sTypeLower = t;
            }
            return t;
        }

        /**
         * v578：三个「按 type 判断是什么属性」的结论缓存。
         *
         * <p>面板每读一条属性都会问一遍「是不是电量 / 连接态 / 同步态」，每个判断是 2~6 次
         * {@code String.contains}；一台设备几十条属性、每帧一轮，等于每秒几千次字符串扫描。
         * type 在解析后不再变，结论算一次存下来。
         */
        private transient volatile Boolean sBatteryLevel;
        private transient volatile Boolean sConnectState;
        private transient volatile Boolean sSyncState;

        /** connectedValue() 的结果：枚举名匹配要遍历 value-list 并拼字符串，算一次即可。*/
        private transient volatile Object sConnectedValue;
        private transient volatile boolean sConnectedResolved;

        /** idleSyncValue() 的结果，同上。*/
        private transient volatile Object sIdleValue;
        private transient volatile boolean sIdleResolved;

        Prop(int siid, JSONObject o) {
            this.siid = siid;
            iid = o.optInt("iid");
            type = o.optString("type");
            description = o.optString("description");
            comment = o.optString("comment", "");
            format = o.optString("format", FORMAT_INT32);
            JSONArray acc = o.optJSONArray("access");
            if (acc != null) for (int i = 0; i < acc.length(); i++) access.add(acc.optString(i));
            unit = o.optString("unit", "");
            // 官方 spec 用 value-range；老的自制样例可能写 range，两种都认
            JSONArray vr = o.optJSONArray("value-range");
            if (vr == null) vr = o.optJSONArray("range");
            if (vr != null && vr.length() >= 2) {
                range = new double[Math.min(vr.length(), 3)];
                for (int i = 0; i < range.length; i++) range[i] = vr.optDouble(i);
            } else {
                range = null;
            }
            JSONArray vl = o.optJSONArray("value-list");
            if (vl != null) for (int i = 0; i < vl.length(); i++) {
                JSONObject v = vl.optJSONObject(i);
                if (v != null) valueList.add(new ValueUnit(v.opt("value"), v.optString("description"),
                        v.optString("comment", "")));
            }
        }

        public String key() {
            return Consts.propKey(siid, iid);
        }

        /**
         * 米家共享属性服务用的键：{@code prop.<siid>.<piid>}。
         *
         * <p>v577：首页卡片每次刷新都会对整台设备的每条属性拼一次这个键
         * （{@code CardPropSyncHook} 的 getPropsMap 覆盖），旧实现每条每帧新分配一个字符串。
         * 内容只跟 siid/iid 有关，算一次存下来。
         */
        private transient volatile String sStateKey;

        public String stateKey() {
            String k = sStateKey;
            if (k != null) return k;
            k = "prop." + siid + '.' + iid;
            sStateKey = k;
            return k;
        }

        public boolean readable() {
            return access.contains("read");
        }

        public boolean writable() {
            return access.contains("write");
        }

        public boolean notifiable() {
            return access.contains("notify");
        }

        public boolean hasValueList() {
            return !valueList.isEmpty();
        }

        public boolean isBool() {
            return FORMAT_BOOL.equals(format);
        }

        public boolean isFloat() {
            return FORMAT_FLOAT.equals(format);
        }

        public boolean isString() {
            return FORMAT_STRING.equals(format);
        }

        /**
         * 电量类属性：battery-level / lithium-battery-level / dry-battery-level。
         * 独立电源的模拟设备没有真电池，读数一律按满电（100）处理，
         * 否则页面会顶一条「门锁电量不足」，添加用户/录入凭据整条链路直接被拦。
         */
        public boolean isBatteryLevel() {
            Boolean cached = sBatteryLevel;
            if (cached != null) return cached;
            boolean v = type != null && (
                    lowerType().contains(":battery-level")
                    || lowerType().contains(":lithium-battery")
                    || lowerType().contains(":dry-battery"));
            sBatteryLevel = v;
            return v;
        }

        /**
         * 蓝牙/连接状态属性：麦克风、蓝牙音箱、门锁这类设备 spec 里普遍带一个
         * {@code connect-state}（小米私有 {@code urn:xiaomi-spec:property:connect-state:...}），
         * 枚举 {@code 1=NotConnected / 2=Connected}。虚拟设备没有真实链路，若按 spec 默认值
         * （第一个枚举 = 未连接）回给米家，页面会顶「蓝牙未连接」并让所有控件灰掉、无法操控。
         * 用语义识别而不是写死 oh3s 的 10:1，任何带这类属性的型号都能统一受益。
         *
         * <p>v538：Wi-Fi 连接状态（{@code wifi-state}，枚举 1=NotConnected / 2=Connecting /
         * 3=Connected）同属这个语义。随身蓝牙音箱 oh3s 的面板顶部 Wi-Fi 图标
         * （{@code _renderIcon} → {@code wifiConnectState === WIFI_CONNECT_STATUS.CONNECTED}）
         * 与 {@code BLESpecReadyEvent} 后的 {@code getProperty($WiFi连接状态)} 都读它；
         * 模拟设备本来就是"在线"的，按 spec 默认值回 1 会让图标显示「Wifi未连接」、
         * 本地音乐/同步卡片一起灰。并入同一判定，任何带 wifi-state 的在线模拟设备都受益。
         */
        public boolean isConnectState() {
            Boolean cached = sConnectState;
            if (cached != null) return cached;
            boolean v = false;
            if (type != null) {
                String t = lowerType();
                v = t.contains(":connect-state")
                        || t.contains(":connect_state")
                        || t.contains(":bluetooth-connected")
                        || t.contains(":ble-connected")
                        || t.contains(":wifi-state")
                        || t.contains(":wifi_state");
            }
            sConnectState = v;
            return v;
        }

        /**
         * 连接状态属性里代表「已连接」的枚举值。
         * 优先取 description/comment 含 connected / 已连接 的那一项（oh3s 是 2）；
         * 官方 spec 没给枚举名时退回最大值（连接态通常排在未连接之后）。找不到返回 null。
         */
        public Object connectedValue() {
            if (sConnectedResolved) return sConnectedValue;
            Object value = computeConnectedValue();
            sConnectedValue = value;
            sConnectedResolved = true;
            return value;
        }

        private Object computeConnectedValue() {
            if (!hasValueList()) return null;
            ValueUnit fallback = null;
            for (ValueUnit v : valueList) {
                String label = ((v.description == null ? "" : v.description) + " "
                        + (v.comment == null ? "" : v.comment)).toLowerCase(Locale.ROOT);
                // v394：先排掉否定态。oh3s 的第一项是 NotConnected，字符串里也含 "connected"，
                // v392/v393 用 contains("connected") 会把它当成「已连接」回填 1，
                // 页面自然还是显示未连接——诊断里 out=1 就是这么来的。
                if (label.contains("notconnected") || label.contains("not connected")
                        || label.contains("unconnected") || label.contains("disconnected")
                        || label.contains("未连接") || label.contains("断开")) {
                    continue;
                }
                if (label.contains("connected") || label.contains("已连接")) return v.value;
                if (fallback == null || (v.value instanceof Number && fallback.value instanceof Number
                        && ((Number) v.value).doubleValue() > ((Number) fallback.value).doubleValue())) {
                    fallback = v;
                }
            }
            return fallback == null ? null : fallback.value;
        }

        /**
         * v560：本地音乐同步状态（{@code sync-state}，oh3s 枚举
         * 1=Synchronizing / 2=Idle / 3=Finish / 4=Error）。
         *
         * <p>spec 的默认值取枚举第一项（Synchronizing），状态机快照照发之后，面板会一直挂着
         * 「音乐下载中 0/0 + 取消」横幅——模拟设备并没有任何同步任务。这个属性按语义识别，
         * 未配 HA 映射时由 {@link DeviceStateStore#read} 强制回 Idle。
         */
        public boolean isSyncState() {
            Boolean cached = sSyncState;
            if (cached != null) return cached;
            boolean v = type != null && lowerType().contains(":sync-state");
            sSyncState = v;
            return v;
        }

        /**
         * 同步状态属性里代表「空闲」的枚举值：优先取 description/comment 含 idle 的项
         * （oh3s 是 2）；没有枚举名时退回 null（由调用方决定不覆盖）。
         */
        public Object idleSyncValue() {
            if (sIdleResolved) return sIdleValue;
            Object value = computeIdleSyncValue();
            sIdleValue = value;
            sIdleResolved = true;
            return value;
        }

        private Object computeIdleSyncValue() {
            if (!hasValueList()) return null;
            for (ValueUnit v : valueList) {
                String label = ((v.description == null ? "" : v.description) + " "
                        + (v.comment == null ? "" : v.comment)).toLowerCase(Locale.ROOT);
                if (label.contains("idle")) return v.value;
            }
            return null;
        }

        public String name() {
            String seg = typeSegment(type);
            if (!seg.isEmpty()) return seg;
            return description.isEmpty() ? "prop" + iid : description;
        }

        /** 面板上给人看的一行：开关 1:2 [bool][rw-]。*/
        public String label() {
            StringBuilder sb = new StringBuilder(name()).append(' ').append(key()).append(" [").append(format).append('[');
            sb.append(readable() ? "r" : "-").append(writable() ? "w" : "-").append(notifiable() ? "n" : "-").append(']');
            if (range != null) {
                sb.append(" ").append(trim(range[0])).append("~")
                        .append(trim(range.length > 1 ? range[1] : range[0]));
                if (range.length > 2) sb.append("/").append(trim(range[2]));
            }
            if (!unit.isEmpty()) sb.append(' ').append(unit);
            return sb.toString();
        }

        private static String trim(double d) {
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
    }

    public static class ValueUnit {
        public final Object value;
        public final String description;
        /** 枚举值的中文说法（官方 spec 的 {@code comment}），没有就是空串。*/
        public final String comment;

        ValueUnit(Object value, String description, String comment) {
            this.value = value;
            this.description = description;
            this.comment = comment;
        }
    }

    public static class Action {
        public final int siid;
        public final int iid;
        public final String type;
        public final String description;
        public final List<Prop> in = new ArrayList<>();
        public final List<Prop> out = new ArrayList<>();

        Action(int siid, JSONObject o) {
            this.siid = siid;
            iid = o.optInt("iid");
            type = o.optString("type");
            description = o.optString("description");
            JSONArray ins = o.optJSONArray("in");
            if (ins != null) for (int i = 0; i < ins.length(); i++) in.add(inlineProp(siid, ins.optJSONObject(i)));
            JSONArray outs = o.optJSONArray("out");
            if (outs != null) for (int i = 0; i < outs.length(); i++) out.add(inlineProp(siid, outs.optJSONObject(i)));
        }

        private static Prop inlineProp(int siid, JSONObject o) {
            return o == null ? new Prop(siid, new JSONObject()) : new Prop(siid, o);
        }

        public String key() {
            return Consts.actionKey(siid, iid);
        }

        public String name() {
            String seg = typeSegment(type);
            return seg.isEmpty() ? (description.isEmpty() ? "action" + iid : description) : seg;
        }
    }

    public static class Event {
        public final int siid;
        public final int iid;
        public final String type;
        public final String description;
        /** 官方 spec 自带的中文名（{@code comment}），没有就是空串。*/
        public final String comment;

        Event(int siid, JSONObject o) {
            this.siid = siid;
            iid = o.optInt("iid");
            type = o.optString("type");
            description = o.optString("description");
            comment = o.optString("comment", "");
        }

        public String key() {
            return siid + Consts.KEY_SEPARATOR + iid;
        }

        public String name() {
            String seg = typeSegment(type);
            return seg.isEmpty() ? description : seg;
        }
    }
}
