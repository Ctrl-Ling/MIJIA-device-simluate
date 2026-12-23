/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-21 00:30:00 +08:00
 */
package com.mijia.devicesim.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 整份配置 = 设备清单 + 全局开关。界面和 Hook 层读写的是同一份 JSON，
 * 这是 plan 里「一份 JSON 作为唯一配置源」的落地。
 */
public class SimConfig {

    /**
     * 配置结构版本。v1 = 最初的格式；v2（v302 起）= 增加 schemaVersion、
     * 并把「老配置缺字段」的兜底固化为一次显式迁移，避免每个读取点各补各的。
     * 数值仍写进原来的 "version" 键，老配置读到 1 会自动升到 2。
     */
    public static final int CURRENT_VERSION = 2;

    public int version = CURRENT_VERSION;
    /** 与 version 同步的结构版本，导出/体检能看到，给人看的语义更清楚。*/
    public int schemaVersion = CURRENT_VERSION;
    public List<SimDevice> devices = new ArrayList<>();

    /** 已废弃的顶层键：老版本留下的残留会在读取时清掉，不再往 Hook 层传。*/
    private static final String[] DEPRECATED_KEYS = {
            "tencentAccessToken", "tencentEventsPath", "voiceScreenEnabled"
    };

    /** 总开关：关掉以后所有钩子直接放行真实逻辑，用来做 A/B 回归。*/
    public boolean injectEnabled = true;
    /**
     * v353：绑定真实设备总开关（更多 → 更多开关）。
     *
     * <p>默认关闭。这不只是 UI 显示开关——真设备清单采集（captureRealDevices / CAPTURE_HOME 的
     * did 登记 / HomeAutoScanHook 全家庭重扫 / 磁盘恢复与种子补全）是一组高频旁路逻辑，
     * 挂在 getDeviceByDid / getAllDids / getId 这些米家首页每帧调用的方法上。用户既然暂时
     * 不用转发，就整条链路停掉，卡顿随之消失；打开后才恢复采集与设备详情页的转发卡片。
     */
    public boolean realDeviceBinding = false;
    /** Phase 6：云端设备列表下发时不覆盖/清掉保留段 did。*/
    public boolean cloudGuard = true;
    /**
     * 实验项：在米家「添加设备 → 扫描」结果里也塞一条假记录。
     * v485 起默认开——要在米家「添加设备」里直接看到模拟设备，靠的就是这个开关；
     * 关掉时添加走模块界面写配置这条路，一样能出现在首页列表。
     */
    public boolean scanInjection = true;
    /**
     * 「完成添加」短路：点开模拟条目时不进入米家的真实配网（热点检查 + smartconfig + 云端绑定），
     * 而是就地把它落进本模块清单，由首页列表注入显示。
     * 假设备永远配不完网，所以这个默认开 —— 关掉只是用来复现米家原本的报错行为做对比。
     */
    public boolean acceptShortCircuit = true;
    /** 面板控制调用是否回写状态并持久化。*/
    public boolean persistState = true;
    /** 详细日志（定位新版米家钩子失效时打开）。*/
    public boolean verboseLog = false;
    /**
     * v411：诊断探针总开关（更多 → 更多开关）。v485 起默认关——
     * 三个探针要反射铺开几百个方法，首帧后还要再扫一遍，平时用不上；
     * 只有要导出诊断包、查 hook 铺开情况时才在「更多开关」里打开，重启米家生效。
     */
    public boolean probesEnabled = false;
    /**
     * 门锁/账号安全密码绕过。官方语义：这是账号级支付密码校验，不是设备能力，
     * 默认关闭；只有明确要在模拟门锁场景里跳过的用户才打开（米家开关里也有同一个闸）。
     */
    public boolean passwordBypass = false;
    /**
     * v463：控制命令到达时，如果米家进程没在跑就自动拉起（root 下 {@code am start}）。
     *
     * <p>命令的执行者只能是米家进程（宿主 API / 卡片副作用），米家被 MIUI 杀掉后命令只能躺在
     * cmd.json 里等。默认关——它需要 root（走 su）且会把米家带到前台；打开后由 Provider 收单时
     * 先探活再决定是否拉起，米家在跑时什么也不做，不会抢屏幕。
     */
    public boolean autoLaunchHome = false;
    /**
     * v653：真实设备的「本地改写」，按 did 存，不写米家账号与云端 ——
     *
     * <p>did → 图标 id（{@link IconStore} 的 id，内置型号名或 {@code custom_} 前缀）。
     * 空/缺键 = 跟随米家原图。注入层在 {@code Device.getIcon()} 处换成本模块的假 https 地址，
     * 再由 {@code IconDrawHook} 落地成本地 content://，与模拟设备走同一条渲染链。
     */
    public Map<String, String> realIcons = new HashMap<>();
    /**
     * v653：did → 卡片大小档位，口径与宿主一致（0 中 / 1 小 / 2 大；<b>缺键 = 跟随米家</b>）。
     * 与 {@link SimDevice#cardSize} 同义，只是键落在真实设备上 —— 真实设备没有 SimDevice 记录。
     * 注意 0 是合法档位（中卡片），所以「没设过」只能靠缺键表达，不能用 0 当哨兵。
     */
    public Map<String, Integer> realCardSizes = new HashMap<>();
    /**
     * v656：真实设备清单的本地显示顺序（did 列表，按用户拖出来的先后）。
     *
     * <p>只影响本模块「设备列表 → 真实设备」那一段的排列，<b>不改米家里的顺序</b>：
     * 米家的设备顺序由账号侧决定，模块没有任何合法入口去改它（附一百一十八 已确认
     * 真实设备 bean 上的归属字段都读不到，写入更无从谈起）。空列表 = 按清单原顺序。
     */
    public List<String> realOrder = new ArrayList<>();
    /**
     * v656：真实设备在<b>本模块内</b>的显示名（did → 别名）。空/缺键 = 用米家给的名字。
     * 同样不写米家账号 —— 米家里的名字只有它自己能改，这里只是让列表好认一点。
     */
    public Map<String, String> realNames = new HashMap<>();
    /**
     * v663：真实设备的父子关系（子 did → 父 did），只在米家没给 parentId 时用。
     *
     * <p>米家的按键/情景开关在上游都被当成独立 did，宿主 bean 的 {@code parentId}、
     * {@code getParentId()}、{@code isSubDevice()} 三级都可能读不到，did 也不一定带
     * 「父 did + .序号」的形状 —— 三条兜底全落空时，只能让用户在界面里指定一次。
     * 这里存的就是那次指定；读侧优先级排在宿主 parentId 之后、did 形状兜底之前。
     */
    public Map<String, String> realParents = new HashMap<>();
    /**
     * v658：真实设备列表里要不要把「按键」摊开显示。
     *
     * <p>多键开关的每个按键、情境面板的每个情景开关在米家里都是独立 did 的虚拟设备，
     * 采集时它们和主设备平铺在一份清单里 —— 105 台里有一半是按键。默认收起
     * （只列主设备，主设备行第二行标「含 N 键」），需要逐键改图标时再展开。
     */
    public boolean realShowSubKeys = false;
    /**
     * v665：这些真实设备 did <b>不参与自动合并</b>（用户从父设备行里拆出来过一次）。
     *
     * <p>为什么要单独记一份：折叠规则有三条自动来源 —— 宿主 {@code parentId}、
     * 手动 {@code realParents}、did 形状（父 did + .序号）。只清 {@code realParents}
     * 挡不住另外两条，拆开的按键下一次刷新又被吸回父设备行，用户看到的还是「撤回无效」。
     * 拆开 = 往这里记一笔，折叠时三条来源全部让路，直到用户重新「归到父设备」或自己再收起。
     */
    public Set<String> realSplit = new java.util.LinkedHashSet<>();
    /** 保存时间戳，界面上显示「上次生效」。*/
    public long updatedAt = 0L;

    /* ---------- HA 桥接（随 config.json 走 Provider 通道，界面改完即热生效） ---------- */
    /** HA 同步总开关。关掉后 HaBridge 完全静默。*/
    public boolean haEnabled = false;
    /** HA 地址，如 http://192.168.1.10:8123。空串表示未配置。*/
    public String haBaseUrl = "";
    /** HA 长期访问令牌。*/
    public String haToken = "";
    /** 状态轮询间隔，毫秒，最小 500。*/
    public long haPollMs = 1500L;
    /**
     * v374：界面「同步 HA 设备状态」的跨进程请求号（毫秒时间戳）。
     *
     * <p>界面进程自己不拉 HA —— 回写要落 {@code DeviceStateStore} 的内存状态机，
     * 那份只在米家进程里权威。界面把请求号写进 config.json，米家进程的
     * {@code HaSyncWatchdog} 看到变化就执行一次立即同步，随后把本字段清零。
     */
    public long haSyncReq = 0L;

    public static SimConfig empty() {
        return new SimConfig();
    }

    /**
     * v484：{@link #enabledDevices()} 的结果缓存。
     *
     * <p>设备列表出口、房间 did 名单、场景 TCA 补数据都会在热路径上反复要这份「排序后的启用设备」。
     * 2000 台规模下，一次调用就是一次全表遍历 + 一次排序 + 一次 ArrayList 分配；
     * 切家庭/切房间时 getDids 会被连调上千次，这份重复劳动占了大头。
     *
     * <p>失效口径：{@code devices.size()} + {@code updatedAt} + {@code injectEnabled} 任一变化即失效；
     * 界面保存配置走 {@link ConfigRepository#save} 会刷新 {@code updatedAt} 并显式
     * {@link #invalidateEnabledCache()}，Hook 侧增删设备会让 size 变化，两条路径都覆盖到。
     */
    private transient volatile List<SimDevice> sEnabledCache;
    private transient volatile long sEnabledStamp;

    /**
     * v497：did → SimDevice 的索引缓存。
     *
     * <p>{@link #findByDid} 原本是 O(n) 线性扫描，而它是 hook 侧最热的查找之一：
     * 卡片读/写属性、RPC 本地应答、状态推送、场景条件、语音执行、设备列表判定，
     * 每台设备每次操作都会调一次。2000 台规模下，一次属性读取要白跑 2000 次字符串比较。
     *
     * <p>失效口径与 {@link #enabledDevices()} 共用 {@code enabledStamp()}：设备数或
     * 保存时间一变就重建（增删设备、导入、恢复都会动它们）；原地改 enabled 不影响
     * did → 设备 的映射，所以不需要额外失效。
     */
    private transient volatile Map<String, SimDevice> sByDid;
    private transient volatile long sByDidStamp;

    private Map<String, SimDevice> byDidIndex() {
        long stamp = enabledStamp();
        Map<String, SimDevice> cached = sByDid;
        if (cached != null && sByDidStamp == stamp) return cached;
        Map<String, SimDevice> fresh = new HashMap<>(devices.size() * 2 + 1);
        for (SimDevice d : devices) {
            if (d != null && d.did != null) fresh.put(d.did, d);
        }
        // v687：兜底索引 —— 原文命不中时，再用 trim 后的 did 找一次。
        // did 是从 config.json 原样读进来的（{@link SimDevice#fromJson} 不归一），手改或导入的
        // 配置可能带首尾空白；而米家侧墓碑、HA 映射写入、hook 读属性全拿<b>真实 did</b> 来查。
        // 两边只差空白就等于「这台设备在米家里根本不存在」：注入不出去、墓碑同步删不掉
        // （墓碑清空后不再提醒），属回溯红线里「只在重启 / 重进后才好」那一类。
        // 只补缺：原文键永远优先，别让带空白的条目顶掉干净的那台（两台只差空白时原文更可信）。
        // 空白 did 不参与兜底 —— 那本来就是「认不出是哪一台」，不能让它去接别人的查询。
        for (SimDevice d : devices) {
            if (d == null || d.did == null) continue;
            String k = d.did.trim();
            if (k.isEmpty() || fresh.containsKey(k)) continue;
            fresh.put(k, d);
        }
        sByDid = fresh;
        sByDidStamp = stamp;
        return fresh;
    }

    public List<SimDevice> enabledDevices() {
        long stamp = enabledStamp();
        List<SimDevice> cached = sEnabledCache;
        if (cached != null && sEnabledStamp == stamp) return cached;
        List<SimDevice> out = new ArrayList<>();
        if (injectEnabled) {
            for (SimDevice d : devices) if (d.enabled && d.isValid()) out.add(d);
            out.sort((a, b) -> a.sort != b.sort ? Integer.compare(a.sort, b.sort) : a.did.compareTo(b.did));
        }
        // 缓存对外只读：调用方只有 for-each / size() 两种用法，冻结后误改会立刻暴露而不是悄悄污染缓存
        List<SimDevice> frozen = Collections.unmodifiableList(out);
        sEnabledCache = frozen;
        sEnabledStamp = stamp;
        return frozen;
    }

    /** 显式失效（配置保存、批量操作、导入等结构化修改后调用）。*/
    public void invalidateEnabledCache() {
        sEnabledCache = null;
        sByDid = null;
    }

    private long enabledStamp() {
        return devices.size() * 1315423911L + updatedAt * 31L + (injectEnabled ? 7L : 0L);
    }

    public SimDevice findByDid(String did) {
        if (did == null) return null;
        return byDidIndex().get(did);
    }

    public SimDevice findEnabledByDid(String did) {
        SimDevice d = findByDid(did);
        return (d != null && d.enabled && injectEnabled) ? d : null;
    }

    /** 真实设备的自定义图标 id；没设过返回空串（= 跟随米家原图）。*/
    public String realIcon(String did) {
        if (did == null || did.isEmpty() || realIcons == null) return "";
        String id = realIcons.get(did);
        return id == null ? "" : id.trim();
    }

    /** 写入/清除真实设备图标。id 为空即删除该条（恢复跟随原图）。*/
    public void putRealIcon(String did, String iconId) {
        if (did == null || did.isEmpty()) return;
        if (realIcons == null) realIcons = new HashMap<>();
        String id = iconId == null ? "" : iconId.trim();
        if (id.isEmpty()) realIcons.remove(did);
        else realIcons.put(did, id);
    }

    /**
     * 真实设备卡片大小档位；<b>没设过返回 -1</b>（= 跟随米家）。
     * 0/1/2 分别对应 中/小/大，与 {@link com.mijia.devicesim.hook.CardSizeHook} 的档位语义一致。
     */
    public int realCardSize(String did) {
        if (did == null || did.isEmpty() || realCardSizes == null) return -1;
        Integer v = realCardSizes.get(did);
        return v == null ? -1 : v.intValue();
    }

    /** 写入档位（0/1/2）；传负数即删除该条（恢复跟随米家）。*/
    public void putRealCardSize(String did, int size) {
        if (did == null || did.isEmpty()) return;
        if (realCardSizes == null) realCardSizes = new HashMap<>();
        if (size < 0) realCardSizes.remove(did);
        else realCardSizes.put(did, Integer.valueOf(size));
    }

    /** 真实设备在本地顺序里的位次；没排过返回 {@link Integer#MAX_VALUE}（排在后面）。*/
    public int realRank(String did) {
        if (did == null || did.isEmpty() || realOrder == null) return Integer.MAX_VALUE;
        int i = realOrder.indexOf(did);
        return i < 0 ? Integer.MAX_VALUE : i;
    }

    /** 真实设备的本地显示名；没改过返回空串（= 用米家原名）。*/
    public String realName(String did) {
        if (did == null || did.isEmpty() || realNames == null) return "";
        String n = realNames.get(did);
        return n == null ? "" : n.trim();
    }

    /** 写入/清除真实设备别名。空串即恢复米家原名。*/
    public void putRealName(String did, String name) {
        if (did == null || did.isEmpty()) return;
        if (realNames == null) realNames = new HashMap<>();
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) realNames.remove(did);
        else realNames.put(did, n);
    }

    /** v663：这台真实设备在本地指定的父设备 did；没指定返回空串。*/
    public String realParent(String did) {
        if (did == null || did.isEmpty() || realParents == null) return "";
        String p = realParents.get(did);
        return p == null ? "" : p.trim();
    }

    /** v663：写入/清除父子关系。父 did 为空即删除该条。*/
    public void putRealParent(String did, String parentDid) {
        if (did == null || did.isEmpty()) return;
        if (realParents == null) realParents = new HashMap<>();
        String p = parentDid == null ? "" : parentDid.trim();
        if (p.isEmpty() || p.equals(did)) realParents.remove(did);
        else realParents.put(did, p);
    }

    /** v665：这台真实设备是否被用户拆成了独立一行（不参与自动合并）。*/
    public boolean isRealSplit(String did) {
        return did != null && !did.isEmpty() && realSplit != null && realSplit.contains(did);
    }

    /** v665：记/取消「拆成独立一行」。*/
    public void putRealSplit(String did, boolean split) {
        if (did == null || did.isEmpty()) return;
        if (realSplit == null) realSplit = new java.util.LinkedHashSet<>();
        if (split) realSplit.add(did);
        else realSplit.remove(did);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("version", CURRENT_VERSION);
        o.put("schemaVersion", CURRENT_VERSION);
        o.put("devices", SimDevice.listToJson(devices));
        o.put("injectEnabled", injectEnabled);
        o.put("realDeviceBinding", realDeviceBinding);
        o.put("cloudGuard", cloudGuard);
        o.put("scanInjection", scanInjection);
        o.put("acceptShortCircuit", acceptShortCircuit);
        o.put("persistState", persistState);
        o.put("verboseLog", verboseLog);
        o.put("probesEnabled", probesEnabled);
        o.put("passwordBypass", passwordBypass);
        o.put("autoLaunchHome", autoLaunchHome);
        o.put("updatedAt", updatedAt);
        o.put("haEnabled", haEnabled);
        o.put("haBaseUrl", haBaseUrl == null ? "" : haBaseUrl);
        o.put("haToken", haToken == null ? "" : haToken);
        o.put("haPollMs", haPollMs);
        // 只在有请求时才写，平时保持配置干净（避免每次保存都多一行 diff 噪音）
        if (haSyncReq > 0L) o.put("haSyncReq", haSyncReq);
        // v653：真实设备改写按 did 存，空表不写，保持配置干净
        if (realIcons != null && !realIcons.isEmpty()) {
            JSONObject icons = new JSONObject();
            for (Map.Entry<String, String> e : realIcons.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                    icons.put(e.getKey(), e.getValue());
                }
            }
            if (icons.length() > 0) o.put("realIcons", icons);
        }
        if (realCardSizes != null && !realCardSizes.isEmpty()) {
            JSONObject sizes = new JSONObject();
            for (Map.Entry<String, Integer> e : realCardSizes.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() >= 0) {
                    sizes.put(e.getKey(), e.getValue().intValue());
                }
            }
            if (sizes.length() > 0) o.put("realCardSizes", sizes);
        }
        // v656：本地顺序与别名，同样空表不写
        if (realOrder != null && !realOrder.isEmpty()) {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String did : realOrder) if (did != null && !did.isEmpty()) arr.put(did);
            if (arr.length() > 0) o.put("realOrder", arr);
        }
        if (realNames != null && !realNames.isEmpty()) {
            JSONObject names = new JSONObject();
            for (Map.Entry<String, String> e : realNames.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().trim().isEmpty()) {
                    names.put(e.getKey(), e.getValue().trim());
                }
            }
            if (names.length() > 0) o.put("realNames", names);
        }
        if (realParents != null && !realParents.isEmpty()) {
            JSONObject parents = new JSONObject();
            for (Map.Entry<String, String> e : realParents.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().trim().isEmpty()) {
                    parents.put(e.getKey(), e.getValue().trim());
                }
            }
            if (parents.length() > 0) o.put("realParents", parents);
        }
        // v665：拆开过的设备 did 清单（不参与自动合并）
        if (realSplit != null && !realSplit.isEmpty()) {
            org.json.JSONArray split = new org.json.JSONArray();
            for (String did : realSplit) {
                if (did != null && !did.trim().isEmpty()) split.put(did.trim());
            }
            if (split.length() > 0) o.put("realSplit", split);
        }
        // v658：默认 false 不写，保持 config.json 干净
        if (realShowSubKeys) o.put("realShowSubKeys", true);
        return o;
    }

    public static SimConfig fromJson(JSONObject o) {
        SimConfig c = new SimConfig();
        if (o == null) return c;
        // 迁移必须在读具体字段之前做：先把老配置的结构补齐/清干净，后面的读取就都是同一套假设。
        int readVersion = migrate(o);
        c.version = CURRENT_VERSION;
        c.schemaVersion = CURRENT_VERSION;
        c.migratedFrom = readVersion;
        c.devices = SimDevice.listFromJson(o.optJSONArray("devices"));
        c.injectEnabled = o.optBoolean("injectEnabled", true);
        // v353：新增开关默认关——老配置没有这个键时不会突然开始高频采集真设备
        c.realDeviceBinding = o.optBoolean("realDeviceBinding", false);
        c.cloudGuard = o.optBoolean("cloudGuard", true);
        c.scanInjection = o.optBoolean("scanInjection", true);
        c.acceptShortCircuit = o.optBoolean("acceptShortCircuit", true);
        c.persistState = o.optBoolean("persistState", true);
        c.verboseLog = o.optBoolean("verboseLog", false);
        // v485：老配置没有这个键时默认关——探针只排障时用，平时不挂
        c.probesEnabled = o.optBoolean("probesEnabled", false);
        c.passwordBypass = o.optBoolean("passwordBypass", false);
        c.autoLaunchHome = o.optBoolean("autoLaunchHome", false);
        c.updatedAt = o.optLong("updatedAt");
        c.haEnabled = o.optBoolean("haEnabled", false);
        c.haBaseUrl = o.optString("haBaseUrl", "");
        c.haToken = o.optString("haToken", "");
        c.haPollMs = o.optLong("haPollMs", 1500L);
        c.haSyncReq = o.optLong("haSyncReq", 0L);
        // v653：真实设备改写（缺键即空表，老配置照常可读）
        JSONObject icons = o.optJSONObject("realIcons");
        if (icons != null) {
            java.util.Iterator<String> it = icons.keys();
            while (it.hasNext()) {
                String did = it.next();
                String id = icons.optString(did, "").trim();
                if (!did.isEmpty() && !id.isEmpty()) c.realIcons.put(did, id);
            }
        }
        JSONObject sizes = o.optJSONObject("realCardSizes");
        if (sizes != null) {
            java.util.Iterator<String> it = sizes.keys();
            while (it.hasNext()) {
                String did = it.next();
                int v = sizes.optInt(did, -1);
                if (!did.isEmpty() && v >= 0) c.realCardSizes.put(did, Integer.valueOf(v));
            }
        }
        // v656：真实设备本地顺序与别名（缺键即空，老配置照常可读）
        org.json.JSONArray order = o.optJSONArray("realOrder");
        if (order != null) {
            for (int i = 0; i < order.length(); i++) {
                String did = order.optString(i, "").trim();
                if (!did.isEmpty() && !c.realOrder.contains(did)) c.realOrder.add(did);
            }
        }
        JSONObject names = o.optJSONObject("realNames");
        if (names != null) {
            java.util.Iterator<String> it = names.keys();
            while (it.hasNext()) {
                String did = it.next();
                String n = names.optString(did, "").trim();
                if (!did.isEmpty() && !n.isEmpty()) c.realNames.put(did, n);
            }
        }
        JSONObject parents = o.optJSONObject("realParents");
        if (parents != null) {
            java.util.Iterator<String> it = parents.keys();
            while (it.hasNext()) {
                String did = it.next();
                String p = parents.optString(did, "").trim();
                if (!did.isEmpty() && !p.isEmpty() && !p.equals(did)) c.realParents.put(did, p);
            }
        }
        org.json.JSONArray split = o.optJSONArray("realSplit");
        if (split != null) {
            for (int i = 0; i < split.length(); i++) {
                String did = split.optString(i, "").trim();
                if (!did.isEmpty()) c.realSplit.add(did);
            }
        }
        c.realShowSubKeys = o.optBoolean("realShowSubKeys", false);
        for (int i = 0; i < c.devices.size(); i++) {
            SimDevice d = c.devices.get(i);
            if (d.sort == 0) d.sort = i + 1;
        }
        return c;
    }

    /** 读到老版本配置时的来源版本，仅用于界面显示「已从 vN 迁移」，不写回。*/
    public transient int migratedFrom = 0;

    /**
     * 就地迁移 JSON 到 CURRENT_VERSION，返回读到的旧版本号。
     *
     * <p>只做两件事：删已知废弃键、给老版本确实没有的键补默认值。
     * 不重写已有值 —— 用户数据永远比迁移规则权威；不确定的字段一律保留原样。
     */
    private static int migrate(JSONObject o) {
        int from = o.optInt("version", 1);
        if (o.has("schemaVersion")) from = o.optInt("schemaVersion", from);
        for (String k : DEPRECATED_KEYS) if (o.has(k)) o.remove(k);
        // v1 -> v2：结构没变，只是把「缺省即默认」的字段显式补齐，
        // 让 Provider / 镜像 / 导出三份拿到完全一样的形状。
        if (from < 2) {
            if (!o.has("haEnabled")) putQuiet(o, "haEnabled", false);
            if (!o.has("haBaseUrl")) putQuiet(o, "haBaseUrl", "");
            if (!o.has("haToken")) putQuiet(o, "haToken", "");
            if (!o.has("haPollMs")) putQuiet(o, "haPollMs", 1500L);
            if (!o.has("updatedAt")) putQuiet(o, "updatedAt", 0L);
        }
        // v485：诊断探针缺省即关，无条件补齐让 Provider/镜像/导出三份形状一致
        if (!o.has("probesEnabled")) putQuiet(o, "probesEnabled", false);
        // v485：扫描结果注入缺省即开（老配置里没有这个键说明从没手动关过）
        if (!o.has("scanInjection")) putQuiet(o, "scanInjection", true);
        putQuiet(o, "version", CURRENT_VERSION);
        putQuiet(o, "schemaVersion", CURRENT_VERSION);
        return from;
    }

    private static void putQuiet(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Throwable ignored) {
        }
    }

    public String toJsonString() {
        try {
            return toJson().toString(2);
        } catch (JSONException e) {
            return "{}";
        }
    }

    /** 解析失败必须返回空配置而不是抛异常：Hook 层拿到异常会让米家直接崩。*/
    public static SimConfig parse(String json) {
        if (json == null || json.trim().isEmpty()) return empty();
        try {
            return fromJson(new JSONObject(json));
        } catch (Throwable t) {
            Log.e("配置解析失败，按空配置继续: " + t);
            return empty();
        }
    }

    public int size() {
        return devices.size();
    }
}
