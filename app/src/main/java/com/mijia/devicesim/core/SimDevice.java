/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 14:15:30 +08:00
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 一台模拟设备。配置里的这一条 + MIoT spec + 实时状态 = 米家看到的那个 Device。
 * 只依赖 org.json，米家进程和模块界面进程都能直接用。
 */
public class SimDevice {

    public static final int CURRENT_VERSION = 1;

    /** 新添加的模拟设备名字前缀：清单里一眼认出是假的，又不挤掉型号名。*/
    public static final String NAME_PREFIX = "#";

    /** 保留段 did：9 开头的 10 位数字，见 {@link Consts#SIM_DID_PREFIX}。*/
    private static final AtomicInteger sDidSeq = new AtomicInteger(0);
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    public String did = "";
    public String model = "";
    public String name = "";
    /**
     * 所属房间。新建的一律先落在 {@link Consts#DEFAULT_ROOM}（客厅）：
     * 之前的默认空串会让注入层把它当成「每个房间都算」，首页/自动化页就会在好几个房间里
     * 重复出现同一台假设备。老配置读出来还是空串，注入层用
     * {@link Consts#effectiveRoom(String)} 归一成客厅。
     */
    public String roomName = Consts.DEFAULT_ROOM;
    /**
     * 房间 id（官方 Home#getRoomList 里的稳定 id）。
     *
     * <p>为什么加这个：之前只存房间名，用户在米家里给房间改个名，按名字匹配的注入就全断了。
     * 有 id 时优先按 id 认房间，名字只做兜底（老配置没有 id 也不会丢设备）。
     */
    public String roomId = "";
    /** 多 households 时指定归属；留空 = 当前默认家庭。*/
    public String homeId = "";
    /** {@link Consts} 里的 TYPE_* 之一。*/
    public String type = Consts.TYPE_WIFI;
    /** Zigbee 子设备 / BLE Mesh 子设备挂载的父网关 did；空 = 不挂网关。*/
    public String parentDid = "";
    public String token = "";
    public String mac = "";
    public boolean online = true;
    public boolean enabled = true;
    /** 列表内排序，米家首页按 sort 排。*/
    public int sort = 0;
    /** 加进模块的时间（毫秒）。老配置没有这个字段，读出来是 0，按 sort 兜底排序。*/
    public long addedAt = 0;
    /**
     * v562：置顶标记。
     *
     * <p>只影响列表展示顺序（排序/拖拽之后都仍排最前），不参与配置指纹比较 ——
     * 老配置没有这个键，读出来是 false，行为与以前完全一致。</p>
     */
    public boolean pinned = false;
    /**
     * v632：首页卡片大小。取值与米家 {@code Device.getCardSize()} 一致：
     * 0 = 中卡片（默认，老配置读出来就是它）、1 = 小卡片、2 = 大卡片。
     *
     * <p>米家自己的档位存在 {@code comFlag} 的第 6/11 位里（bit6=大、bit11=小），
     * 那是宿主内存里的临时状态，模拟设备每次重建实例就没了；所以档位存在模块配置里，
     * 由 {@code CardSizeHook} 在 {@code getCardSize()} 上回答。</p>
     */
    public int cardSize = 0;
    /**
     * v642：自定义设备图标 id（{@link IconStore}）。
     *
     * <p>空 = 跟型号走（云端 product-center 的图，见 {@link MijiaIcons}）；
     * 非空 = 用 {@code files/icons/<id>.png}，注入层把它换成 Provider 的 content:// URL。
     * 只作用于这一台设备，同型号的其它模拟设备不受影响。
     */
    public String iconId = "";
    /** 面板初始属性：键 "siid:piid"，值按 spec 的 format 给。*/
    public Map<String, Object> initialProps = new LinkedHashMap<>();
    /** 原样透传给 Device.extra 的字段（icon、partnerId 等）。*/
    public Map<String, String> extra = new LinkedHashMap<>();

    public boolean isValid() {
        return did != null && did.length() > 0 && model != null && model.length() > 0;
    }

    /**
     * 属性 {@code siid:piid} 是否在 extra.haMap 里绑定了 HA 实体（有真实数据源）。
     *
     * <p>v392：连接状态/电量这类属性要靠它判断「能不能伪造默认值」——绑了 HA 就尊重 HA，
     * 没绑才由状态机兜底成「已连接 / 满电」。haMap 可能是 JSON 数组字符串，也可能为空。
     * 解析失败一律当作「没绑」，走安全兜底（和模块其它地方对 haMap 的宽松处理一致）。
     */
    public boolean hasHaMapping(String propKey) {
        if (propKey == null) return false;
        String map = extra == null ? null : extra.get("haMap");
        // v578：原来是 {@code map.trim().isEmpty()} —— 有映射（等于每次都要走下面）+ 每次读属性
        // 都会因为 trim() 新分配一个和原串等长的字符串。只判空串即可：全是空白的串下面
        // 解析失败会被当成「没绑」，结论不变，还省掉每帧一次分配。
        if (map == null || map.isEmpty()) return false;
        // v576：面板每帧每个属性都会问一次「这条属性绑没绑 HA」，旧实现每次都把整串
        // haMap 重新 new JSONArray 再线性扫一遍 —— 8 个属性 × 每秒几十帧全是重复解析。
        // 解析结果按源字符串缓存，源串变了才重解析；配置保存会重建 SimDevice，缓存随对象回收。
        java.util.Set<String> props = haMapProps(map);
        return props != null && props.contains(propKey);
    }

    /** 已解析的 haMap 属性键集合（按源串校验，源串变了自动重解析）。解析失败返回空集。*/
    private transient volatile String sHaMapSrc;
    private transient volatile java.util.Set<String> sHaMapProps;

    private java.util.Set<String> haMapProps(String map) {
        java.util.Set<String> cached = sHaMapProps;
        if (cached != null && map.equals(sHaMapSrc)) return cached;
        java.util.Set<String> props = new java.util.HashSet<>();
        try {
            JSONArray arr = new JSONArray(map);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String p = o.optString("prop");
                if (p != null && !p.isEmpty()) props.add(p);
            }
        } catch (Throwable ignored) {
        }
        java.util.Set<String> frozen = java.util.Collections.unmodifiableSet(props);
        sHaMapProps = frozen;
        sHaMapSrc = map;
        return frozen;
    }

    /**
     * 给模拟设备名字打上 {@link #NAME_PREFIX} 前缀。
     *
     * <p>大白话：新添加的模拟设备名字统一在前面加一个「#」，清单里扫一眼就分得出真假。
     * 只在新设备落库时调用；老设备 / 用户手改过的名字保持原样，不强行补前缀。
     * 已经带前缀的不重复加（编辑页回填、重复添加都安全），名字为空就用 fallback
     * （一般是型号）顶上 —— 返回的永远是能显示的字符串。
     */
    public static String taggedName(String name, String fallback) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) n = fallback == null ? "" : fallback.trim();
        if (n.startsWith(NAME_PREFIX)) return n;
        return NAME_PREFIX + n;
    }

    /**
     * 落库/显示用的名字：只做 trim + 空值兜底，<b>不加任何前缀</b>。
     *
     * <p>用于编辑页回填 / 老配置读取：名字是用户自己的，不能因为读一次就擅自加前缀。
     * 新设备落库请用 {@link #taggedName(String, String)}。
     */
    public static String plainName(String name, String fallback) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) n = fallback == null ? "" : fallback.trim();
        return n;
    }

    /* ---------- 工厂 ---------- */

    /** 生成一个没被占用的保留段 did。*/
    public static String newDid(java.util.Collection<String> taken) {
        for (int attempt = 0; attempt < 4096; attempt++) {
            String candidate = randomDid();
            if (taken == null || !taken.contains(candidate)) return candidate;
        }
        // 4096 次都撞上（几乎不可能），退回顺序段
        int n = sDidSeq.incrementAndGet();
        return Consts.SIM_DID_PREFIX + String.format(Locale.ROOT, "%09d", n % 1_000_000_000);
    }

    private static String randomDid() {
        StringBuilder sb = new StringBuilder(Consts.SIM_DID_LENGTH);
        sb.append(Consts.SIM_DID_PREFIX);
        for (int i = 1; i < Consts.SIM_DID_LENGTH; i++) sb.append(RANDOM.nextInt(10));
        return sb.toString();
    }

    /** miio 设备要求的 32 位大写 hex key。*/
    public static String newToken() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte value : b) sb.append(String.format(Locale.ROOT, "%02X", value));
        return sb.toString();
    }

    /** 本地生成的 MAC：前 3 字节用小米 OUI，后 3 字节随机，冒号分隔。*/
    public static String newMac() {
        byte[] b = new byte[3];
        RANDOM.nextBytes(b);
        return String.format(Locale.ROOT, "28:6C:07:%02X:%02X:%02X", b[0], b[1], b[2]).toUpperCase(Locale.ROOT);
    }

    /* ---------- JSON ---------- */

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("did", did);
        o.put("model", model);
        o.put("name", name);
        o.put("roomName", roomName);
        o.put("roomId", roomId);
        o.put("homeId", homeId);
        o.put("type", type);
        o.put("parentDid", parentDid);
        o.put("token", token);
        o.put("mac", mac);
        o.put("online", online);
        o.put("enabled", enabled);
        o.put("sort", sort);
        o.put("addedAt", addedAt);
        if (pinned) o.put("pinned", true);
        if (cardSize != 0) o.put("cardSize", cardSize);
        if (iconId != null && !iconId.isEmpty()) o.put("iconId", iconId);
        o.put("props", new JSONObject(initialProps));
        o.put("extra", new JSONObject(extra));
        return o;
    }

    public static SimDevice fromJson(JSONObject o) {
        SimDevice d = new SimDevice();
        d.did = o.optString("did");
        d.model = o.optString("model");
        d.name = o.optString("name");
        d.roomName = o.optString("roomName");
        d.roomId = o.optString("roomId");
        d.homeId = o.optString("homeId");
        d.type = o.optString("type", Consts.TYPE_WIFI);
        d.parentDid = o.optString("parentDid");
        d.token = o.optString("token");
        d.mac = o.optString("mac");
        d.online = o.optBoolean("online", true);
        d.enabled = o.optBoolean("enabled", true);
        d.sort = o.optInt("sort");
        d.addedAt = o.optLong("addedAt", 0);
        d.pinned = o.optBoolean("pinned", false);
        d.iconId = o.optString("iconId", "");
        int cs = o.optInt("cardSize", 0);
        d.cardSize = (cs == 1 || cs == 2) ? cs : 0;
        JSONObject props = o.optJSONObject("props");
        if (props != null) {
            JSONArray keys = props.names();
            if (keys != null) {
                for (int i = 0; i < keys.length(); i++) {
                    String k = keys.optString(i);
                    Object v = props.opt(k);
                    if (v != null && v != JSONObject.NULL) d.initialProps.put(k, v);
                }
            }
        }
        JSONObject ex = o.optJSONObject("extra");
        if (ex != null) {
            JSONArray keys = ex.names();
            if (keys != null) {
                for (int i = 0; i < keys.length(); i++) {
                    String k = keys.optString(i);
                    // v376：本地定时功能已下线，丢弃老配置里遗留的 timer.<n> 键，免得死数据一直跟着走
                    if (k != null && k.startsWith("timer.")) continue;
                    d.extra.put(k, ex.optString(k));
                }
            }
        }
        return d;
    }

    public JSONObject toJsonSafe() {
        try {
            return toJson();
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    /**
     * 配置指纹：增量导入时判断同 DID 设备「没变可跳过 / 变了要覆盖」。
     * 只比影响设备行为的字段，忽略 addedAt / sort 这类纯界面元数据；
     * extra.haMap 这种把 JSON 塞进字符串的值会先解析再比，避免键顺序差异造成假变动。
     */
    public String configFingerprint() {
        try {
            JSONObject o = toJson();
            o.remove("addedAt");
            o.remove("sort");
            o.remove("pinned");
            return canonical(o);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 稳定序列化：对象键排序，数组保序；字符串里藏着的 JSON 也递归规范化。*/
    private static String canonical(Object v) {
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            java.util.List<String> ks = new ArrayList<>();
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) ks.add(it.next());
            java.util.Collections.sort(ks);
            StringBuilder sb = new StringBuilder("{");
            for (String k : ks) sb.append(k).append('=').append(canonical(o.opt(k))).append(';');
            return sb.append('}').toString();
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < a.length(); i++) sb.append(canonical(a.opt(i))).append(';');
            return sb.append(']').toString();
        }
        if (v instanceof String) {
            String s = (String) v;
            String t = s.trim();
            if ((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))) {
                try {
                    return canonical(t.startsWith("{") ? new JSONObject(t) : new JSONArray(t));
                } catch (Throwable ignored) {
                    // 不是合法 JSON 就当普通字符串比
                }
            }
            return s;
        }
        return String.valueOf(v);
    }

    /**
     * 反序列化清单。
     *
     * <p>这里**不能**按 {@link #isValid()} 过滤：型号是编辑到一半才填的，
     * 「新增设备」先落一条只有 did 的记录再跳编辑器，编辑器回来后要能在清单里找到它。
     * 一旦在这里把空型号的行丢掉，编辑器就查不到这台设备、直接退出，界面表现就是
     * 「点新增没反应，只弹了一句已保存」。
     *
     * <p>所以只丢「连 did 都没有」的行（那种条目谁寻址不到，留着只会让界面出现空白行），
     * 是否参与注入一律由 {@link SimConfig#enabledDevices()} 按 isValid() 决定。
     */
    public static List<SimDevice> listFromJson(JSONArray arr) {
        List<SimDevice> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            SimDevice d = fromJson(o);
            if (d.did == null || d.did.length() == 0) {
                Log.w("清单里第 " + (i + 1) + " 条没有 did，已忽略");
                continue;
            }
            out.add(d);
        }
        return out;
    }

    public static JSONArray listToJson(List<SimDevice> list) throws JSONException {
        JSONArray a = new JSONArray();
        if (list != null) for (SimDevice d : list) a.put(d.toJson());
        return a;
    }

    @Override
    public String toString() {
        return "SimDevice{" + did + " " + model + " \"" + name + "\" " + type + (online ? " online" : " offline") + "}";
    }
}
