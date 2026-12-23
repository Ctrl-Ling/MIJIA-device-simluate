/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 16:55:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceLookupNames;
import com.mijia.devicesim.core.Devices;
import com.mijia.devicesim.core.HomeScope;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.core.SwitchPerfProbe;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.json.JSONArray;
import org.json.JSONObject;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 设备列表注入（plan Phase 3）。两条路一起走，缺一条首页就不显示：
 *
 * <ol>
 *   <li><b>对象列表</b>：所有「返回 Collection&lt;Device&gt; 的设备管理器」—— 米家这块被 R8 改名成
 *       {@code _m_j.c67} 之类，但 {@code getDeviceList()} / {@code getDeviceByDid(String)} 这两个方法名
 *       是保留的（11.9.705 实测，见 docs/HOOKS.md），所以按【结构特征】在类加载时现场挂，
 *       不写死混淆类名，米家升级改名不会整体失效。</li>
 *   <li><b>did 列表</b>：首页真正遍历的是 {@code Home.getDids()} 里的字符串，再逐个
 *       {@code getDeviceByDid}。假 did 不在这个名单里，对象造得再对也不会被请求 ——
 *       所以 {@code Home} 的四个 did getter 也要追加。</li>
 * </ol>
 */
public final class DeviceListHook {

    private DeviceListHook() {
    }

    private static final String GROUP = "device-list";
    private static final String GROUP_HOME = "home-dids";
    private static final String GROUP_PLUGIN = "plugin-api";

    private static final Set<String> COLLECTION_GETTERS = new HashSet<>(java.util.Arrays.asList(
            "getDeviceList", "getAllDevices", "getDevices", "getDeviceListV2", "getSmartHomeDevices"));
    private static final Set<String> HOME_DID_GETTERS = new HashSet<>(java.util.Arrays.asList(
            "getDids", "getAllDids", "getDidsExcludeStatus", "getDefDids"));

    private static XC_LoadPackage.LoadPackageParam sLpparam;

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        sLpparam = lpparam;
        DeviceBeanFactory.prepare(lpparam.classLoader);
        // v351：先恢复持久化的 did→家庭映射，再恢复真设备清单。顺序很关键——
        // 过去映射表是纯内存、重启即空，导致恢复出来的设备带着旧的 shared 标记一直显示
        // 到用户手动点开某个家庭才纠正；先把映射灌回来，恢复时即可当场纠正。
        HomeScope.restoreDeviceHomesFromDisk();
        // v352：真设备清单恢复与转发种子都依赖 Provider/配置，而 install 早于 bootstrap
        // （那时 Context/配置都还没就绪），两者一并移到 reseedAndRefresh() 里在配置就绪后做。
        hookHomeDidLists(lpparam);
        hookPluginApi(lpparam);
        // v424：真设备的「恢复 / 归属纠正 / 重采」全部推迟到米家自己冷启动完成之后。
        // 起因：诊断包里切家庭 getDids 累计 3418ms、逐台归属判定 21555 次，其中大头就是
        // 每次 did 名单变化都同步重算并回写 106 台真设备清单。现在改为：首帧后 3 秒再跑，
        // 且只在后台线程跑一次；米家开屏期间这条链路根本不参与。
        scheduleStartupRealDevsWork();
    }

    /* ---------- v424：真设备链路的延迟/防抖执行 ---------- */

    /** 单线程后台执行器：真设备链路的恢复、重算、回写都在这条线程上串行。*/
    private static final java.util.concurrent.ScheduledExecutorService sRealDevWorker =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "mijia-realdev");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
    private static volatile java.util.concurrent.ScheduledFuture<?> sRefreshFuture;
    /** 切家庭时的重算防抖：米家一次切换会连发几十次 did 名单变化。*/
    private static final long REALDEV_REFRESH_DEBOUNCE_MS = 1500L;
    /** 冷启动推迟：等米家首页出首帧、自己的加载高峰过去。*/
    private static final long REALDEV_STARTUP_DELAY_MS = 3000L;

    /**
     * v424：把 install 期同步跑的三件事（恢复清单 / 纠正归属 / 重启重采标记）挪到首帧之后。
     * 这三件事都要跨进程读写 106 台真设备，压在米家冷启动的主线程上必然掉帧。
     */
    private static void scheduleStartupRealDevsWork() {
        sRealDevWorker.schedule(() -> {
            try {
                if (!bindingEnabled()) return;
                restoreRealDevsFromDisk();
                seedForwardDidFromConfig();
                refreshRealDevsFamily();
                maybeRescanAfterRestart();
            } catch (Throwable t) {
                Log.v("启动期真设备恢复跳过: " + HookUtil.shortMsg(t));
            }
        }, REALDEV_STARTUP_DELAY_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    /**
     * v424：归属纠正改成「防抖 + 后台」。原来每次 did 名单变化都同步 refreshRealDevsFamily()，
     * 一次切家庭能触发几十次整表重算与 Provider 回写。
     */
    private static void refreshRealDevsFamilyDebounced() {
        synchronized (DeviceListHook.class) {
            if (sRefreshFuture != null) sRefreshFuture.cancel(false);
            sRefreshFuture = sRealDevWorker.schedule(() -> {
                try {
                    if (!bindingEnabled()) return;
                    refreshRealDevsFamily();
                } catch (Throwable t) {
                    Log.v("归属纠正跳过: " + HookUtil.shortMsg(t));
                }
            }, REALDEV_REFRESH_DEBOUNCE_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        }
    }

    /**
     * v352：配置就绪 / 变更后补跑「转发目标种子 + 归属纠正」。
     * 由 XposedEntry.bootstrap 注册为 ConfigRepository 监听者调用，幂等。
     */
    public static void reseedAndRefresh() {
        // v353：绑定开关关闭时真设备整条链路不跑（含 config listener / 重采触发）。
        if (!bindingEnabled()) return;
        // v424：配置就绪通常在米家冷启动过程中，这里也走后台 + 防抖，别和开屏抢主线程。
        refreshRealDevsFamilyDebounced();
    }

    /**
     * v350：进程启动时把上次持久化的真设备清单读回累积表。
     *
     * <p>过去 sRealDevsByDid 是纯内存表，米家/模块一重启就清空；只有那些恰好在某个
     * 设备集合出口出现过的设备才会被重新采到。像 Gra 射频控制器（giot.etool.*）这种
     * 只在特定页面出现的设备，一旦那次没采到就永久从清单消失。启动时先恢复上一份
     * 清单，之后的新采集只是增量补充/纠正，设备不再凭空丢失。
     */
    private static void restoreRealDevsFromDisk() {
        try {
            // v352：传真正的应用 Context——null 时 readRealDevs 只能读 root 文件，
            // 读不到米家进程写进 Provider 的清单，重启后恢复整段失效。
            String json = ConfigChannel.readRealDevs(context());
            if (json == null || json.trim().isEmpty()) return;
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject row = arr.optJSONObject(i);
                if (row == null) continue;
                String did = row.optString("did", "");
                if (did.isEmpty() || Consts.isSimulatedDid(did)) continue;
                if (isPersonalDevice(did, row.optString("model", ""))) continue;
                // v352：配置每次 reload 都会触发恢复，别用磁盘旧行覆盖内存里已采到的
                // 真实型号/名称；只有这台还没在表里、或内存里是「种子行」时才用磁盘行补。
                JSONObject inMem = sRealDevsByDid.get(did);
                if (inMem != null && !inMem.optBoolean("seed")
                        && !inMem.optString("model", "").isEmpty()) continue;
                sRealDevsByDid.put(did, row);
            }
            sRealDevsJson = json;
            Log.d("真设备清单已从磁盘恢复: " + sRealDevsByDid.size() + " 台");
        } catch (Throwable t) {
            Log.v("真设备清单恢复跳过: " + HookUtil.shortMsg(t));
        }
    }

    /**
     * v351：把配置里「已绑定的转发目标」当成真设备种子补进清单。
     *
     * <p>有些真设备（如 Gra 射频控制器 giot.etool.v1rfc，did=2032872011）只在极少数
     * 出口出现，采集不一定命中，但它已经被某台虚拟设备绑定为转发目标——用户既然
     * 绑定过，就必须在选择器里始终可见，否则转发配置「失联」。这里遍历 config 的
     * devices[].extra.forwardDid 和 forwardMap[].toDid，凡真 did 且清单里没有的，
     * 建一行种子（型号/名称后续由 BY_DID 出口采到时补全）。
     */
    private static void seedForwardDidFromConfig() {
        try {
            // v352：改为从 ConfigRepository 内存配置直接读——v351 用 readConfig(null)，
            // Context 为 null 时只能读 root 文件，读不到 Provider 里的配置（真机上配置
            // 就在 Provider），种子补全等于没跑，射频控制器 2032872011 依旧选不到。
            // bootstrap() 里 ConfigRepository.init() 已经把配置加载进内存，这里直接用。
            SimConfig cfg = ConfigRepository.current();
            if (cfg == null || cfg.devices.isEmpty()) return;
            int added = 0;
            for (SimDevice d : cfg.devices) {
                if (d.extra == null || d.extra.isEmpty()) continue;
                Set<String> fwds = new HashSet<>();
                String did0 = d.extra.get("forwardDid");
                if (did0 != null && !did0.trim().isEmpty()) fwds.add(did0.trim());
                String mapJson = d.extra.get("forwardMap");
                if (mapJson != null && !mapJson.isEmpty()) {
                    try {
                        JSONArray map = new JSONArray(mapJson);
                        for (int j = 0; j < map.length(); j++) {
                            JSONObject it = map.optJSONObject(j);
                            if (it == null) continue;
                            String to = it.optString("toDid", "").trim();
                            if (!to.isEmpty()) fwds.add(to);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (String did : fwds) {
                    if (did.isEmpty() || Consts.isSimulatedDid(did) || sRealDevsByDid.containsKey(did)) continue;
                    if (isPersonalDevice(did, "")) continue;
                    JSONObject row = new JSONObject();
                    row.put("did", did);
                    row.put("model", "");
                    row.put("name", did);   // 型号/名称未知时先用 did 兜底，保证可选
                    String home = HomeScope.homeIdOfDevice(did);
                    row.put("homeId", home == null ? "" : home);
                    row.put("seed", true);  // 标记是种子行，采到真实信息后会覆盖
                    sRealDevsByDid.put(did, row);
                    added++;
                }
            }
            if (added > 0) {
                publishRealDevs(true);
                Log.d("配置转发目标种子补全: " + added + " 台");
            }
        } catch (Throwable t) {
            Log.v("配置转发种子跳过: " + HookUtil.shortMsg(t));
        }
    }

    /**
     * v351：模块热重启 / 手动重启米家小爱后，米家进程重新加载 Hook 时主动重采一遍。
     *
     * <p>ProcessRestarter 在 force-stop 前写一个「待重采」标记文件，这里检测到后：
     * 触发家庭自动扫描（补齐 did→家庭映射），并让下一次设备列表出口出现时无条件重采。
     * 标记随即删除，避免每次启动都重扫。
     */
    private static void maybeRescanAfterRestart() {
        // v353：绑定关闭时不重采真设备（连标记都删掉，避免打开开关后被陈旧标记误导）
        if (!bindingEnabled()) {
            try {
                new java.io.File(ConfigChannel.rootDir(), Consts.FLAG_RESCAN_REALDEVS).delete();
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            java.io.File flag = new java.io.File(ConfigChannel.rootDir(), Consts.FLAG_RESCAN_REALDEVS);
            if (!flag.isFile()) return;
            long age = System.currentTimeMillis() - flag.lastModified();
            // 只认 10 分钟内的标记，过期直接清理，避免陈旧标记误导
            if (age >= 0 && age < 10 * 60 * 1000L) {
                Log.d("检测到重启重采标记，主动刷新真设备清单");
                HomeAutoScanHook.requestRescan();
            }
            try {
                flag.delete();
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.v("重启重采标记处理跳过: " + HookUtil.shortMsg(t));
        }
    }

    /* ---------- 1. 结构指纹：设备管理器 ---------- */

    /**
     * HookRegistry 在类加载时把可疑类丢进来。判定标准（11.9.705 实测）：
     *
     * <p>必备那一半：类里有 {@code (String) -> Device/DeviceStat} 的查询方法（名字不一定是
     * {@code getDeviceByDid}，所以先认名字、再认形状）。
     *
     * <p>另一半（11-11 放宽）：**任意**无参、返回 {@code Collection} 或 {@code Map} 的方法都算
     * 「能吐出设备集合」。原因是自动化那套走的是 Kotlin 版设备仓库
     * {@code com.xiaomi.smarthome.device.impl.OooO0O0}（实现 {@code _m_j.k87}），它的列表 getter
     * 全被 R8 改名成 {@code Oooo0oO()} / {@code OoooO00()} / {@code o000000O()}，映射表
     * {@code OooOOO()} / {@code Oooo0()} / {@code Oooo00o()} / {@code Ooooooo()} 同理 ——
     * 老白名单一个都匹配不上，于是这台「真设备仓库」从来没被挂过，自动化选设备自然看不到假设备。
     *
     * <p>放宽不会误伤：这些没名字的 getter 走 {@link #APPEND_IF_DEVICE_LIST} /
     * {@link #APPEND_IF_DEVICE_MAP}，运行时先看元素/值是不是设备对象，不是就原样放行。
     */
    public static boolean looksLikeDeviceManager(Class<?> clazz) {
        Method[] methods;
        try {
            methods = clazz.getDeclaredMethods();
        } catch (Throwable t) {
            return false;
        }
        boolean hasByDid = false;
        boolean hasList = false;
        for (Method m : methods) {
            if (Modifier.isStatic(m.getModifiers())) continue;
            Class<?>[] pts = m.getParameterTypes();
            Class<?> rt = m.getReturnType();
            if (pts.length == 1 && pts[0] == String.class && isDeviceLike(rt)) {
                hasByDid = true;
            } else if (pts.length == 2 && pts[0] == String.class && isDeviceLike(rt)) {
                // 门面版：OooO0o(String, cl3)，第二个参数只是个包装器，did 仍是第一个
                hasByDid = true;
            } else if (m.getName().equals("getSubDeviceByParentDid") && pts.length == 1 && pts[0] == String.class
                    && Collection.class.isAssignableFrom(rt)) {
                // Zigbee 子设备挂在网关下面时，网关页走的是这个方法而不是 getDeviceList
                hasList = true;
            } else if (pts.length == 0 && (Collection.class.isAssignableFrom(rt)
                    || java.util.Map.class.isAssignableFrom(rt))) {
                hasList = true;
            }
        }
        return hasByDid && hasList;
    }

    private static boolean isDeviceLike(Class<?> rt) {
        String n = rt == null ? "" : rt.getName();
        return n.equals(DeviceBeanFactory.CL_DEVICE) || n.equals(DeviceBeanFactory.CL_DEVICE_STAT)
                || n.equals("com.xiaomi.smarthome.device.BleDevice")
                || n.equals("com.xiaomi.smarthome.device.MiioDeviceV2");
    }

    /** 命中特征的设备管理器：挂它的集合 getter 和 by-did getter。*/
    public static int hookDeviceManager(Class<?> clazz) {
        int hooked = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())) continue;
            if (isAuxTableLookup(clazz, m)) {
                // 11-12 现场实测 + 11-25 复核：这台设备仓库除了主表 getDeviceByDid，还挂着一张
                // 「隐藏成员表」（o00Ooo / OooooO0 / OoooOoO 这些）。隐藏表要是也塞假设备，场景页那层
                // dxe.OooOO0 会把它当成「组内隐藏成员」，非音箱组直接 return null ——
                // 结果就是假 did 明明进了遍历名单，设备却当场被丢掉。所以只给主查询注入。
                Log.v("跳过仓库附属查询: " + clazz.getSimpleName() + "#" + m.getName());
                continue;
            }
            Class<?>[] pts = m.getParameterTypes();
            Class<?> rt = m.getReturnType();
            // 形状已由上面的分支判定，挂载统一走狙击手（去重 + 失败可见）
            if (COLLECTION_GETTERS.contains(m.getName()) && pts.length == 0 && Collection.class.isAssignableFrom(rt)) {
                if (HookSniper.hookResolved(m, APPEND_COLLECTION)) hooked++;
            } else if (m.getName().equals("getSubDeviceByParentDid") && pts.length == 1 && pts[0] == String.class
                    && Collection.class.isAssignableFrom(rt)) {
                if (HookSniper.hookResolved(m, APPEND_SUB_DEVICES)) hooked++;
            } else if (isDeviceLookup(m)) {
                // 按 did 查设备的方法在混淆版里可能不叫 getDeviceByDid，
                // 但 (String)->Device 这个形状是唯一的；BY_DID 只在参数命中保留段时才动手，安全。
                if (HookSniper.hookResolved(m, BY_DID)) hooked++;
            } else if (pts.length == 2 && pts[0] == String.class && isDeviceLike(rt)) {
                // (String, 包装器) -> Device：门面那一层，did 永远在第一个参数
                if (HookSniper.hookResolved(m, BY_DID)) hooked++;
            } else if (pts.length == 0 && java.util.Map.class.isAssignableFrom(rt)) {
                // did -> Device 的映射表：自动化「家居设备」页是按 Map 遍历的
                if (HookSniper.hookResolved(m, APPEND_IF_DEVICE_MAP)) hooked++;
            } else if (pts.length == 0 && Collection.class.isAssignableFrom(rt)) {
                if (HookSniper.hookResolved(m, APPEND_IF_DEVICE_LIST)) hooked++;
            }
        }
        if (hooked > 0) Log.d("设备管理器指纹命中: " + clazz.getName() + "，挂上 " + hooked + " 个方法");
        return hooked;
    }

    private static boolean isDeviceLookup(Method m) {
        Class<?>[] pts = m.getParameterTypes();
        return pts.length == 1 && pts[0] == String.class && isDeviceLike(m.getReturnType());
    }

    /**
     * 设备仓库实现里的「附属表」查询（隐藏成员/子成员/虚拟组那几张）。
     *
     * <p>类名换成 11.10.623 实测认定过的 {@code impl.DeviceManagerImpl}
     * （和 {@link HookRegistry} 的直挂名单同源；11.9 的 {@code impl.OooO0O0} 已不在包里）。
     * 混淆后的方法名不稳定，所以按「这个类里只注主查询、别的全跳过」来收窄，
     * 而不是猜名字 —— 连集合 getter 也一起跳过：首页列表本来由
     * {@code SmartHomeDeviceManager} 那条链负责，这台实现类只需要补上「按 did 查设备」。
     *
     * <p>v604：主查询从「只有字面名 {@code getDeviceByDid}」放宽到
     * {@link com.mijia.devicesim.core.DeviceLookupNames#isMainLookup} 那张表，多放一个
     * {@code o00Oo0}。依据是 601 的选设备页走接口 {@code _m_j.ri7}，而这个接口的实现类就是
     * 这台 {@code DeviceManagerImpl}；它调的另一半入口正是 {@code o00Oo0(String) -> Device}，
     * 与 {@code getDeviceByDid} 同签名。不放行的话模拟 did 在这半边查出来是 null，
     * 设备在「did 在名单里、按 did 解析 Device 失败」这一步就被丢了 —— 601 上新建自动化
     * 选不到模拟设备的直接原因。
     */
    private static boolean isAuxTableLookup(Class<?> clazz, Method m) {
        return DeviceLookupNames.isDeviceManagerClass(clazz.getName())
                && !DeviceLookupNames.isMainLookup(m.getName());
    }

    /** 返回集合但不敢确定元素是设备：运行时看一眼真实元素再决定补不补。*/
    private static final XC_MethodHook APPEND_IF_DEVICE_LIST = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object result = param.getResult();
                if (!(result instanceof Collection)) return;
                Collection<?> list = (Collection<?>) result;
                if (!allLooksLikeDevice(list)) {
                    // 空表也别急着放弃：泛型签名写着 List<Device> 的，语义已经明确
                    if (!list.isEmpty() || !declaresDeviceType(param)) return;
                }
                appendDevices(param);
            } catch (Throwable t) {
                Log.e("设备集合注入异常", t);
            }
        }
    };

    /**
     * 返回 {@code Map<did, Device>} 的方法：复制一份再补假设备。
     *
     * <p>为什么不改原表：这张表多半是设备仓库自己的活缓存，往里塞假 did 会跟着被持久化/上报。
     * 复制后 {@code setResult}，调用方（自动化选设备页）看到的是「本次读取」的增强视图。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final XC_MethodHook APPEND_IF_DEVICE_MAP = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object result = param.getResult();
                if (!(result instanceof java.util.Map)) return;
                java.util.Map map = (java.util.Map) result;
                captureRealDevices(map.values());

                SimConfig cfg = ConfigRepository.current();
                if (!cfg.injectEnabled || cfg.devices.isEmpty()) return;
                List<SimDevice> targets = cfg.enabledDevices();
                if (targets.isEmpty()) return;

                // 值类型决定该造 Device 还是 DeviceStat
                Class<?> want = null;
                if (map.isEmpty()) {
                    if (!declaresDeviceType(param)) return;
                } else {
                    int seen = 0;
                    for (Object v : map.values()) {
                        if (v == null) continue;
                        if (!looksLikeDeviceBean(v)) return;
                        want = v.getClass();
                        if (++seen >= 5) break;
                    }
                }

                Set<String> present = new java.util.HashSet<>();
                for (Object k : map.keySet()) if (k instanceof String) present.add((String) k);
                for (Object v : map.values()) {
                    String did = v == null ? null : strField(v, "did");
                    if (did != null) present.add(did);
                }

                java.util.LinkedHashMap<Object, Object> merged = new java.util.LinkedHashMap<>(map);
                int before = map.size();
                for (SimDevice d : targets) {
                    if (present.contains(d.did)) continue;
                    Object bean = beanFor(want, d, cfg);
                    if (bean != null) merged.put(d.did, bean);
                }
                if (merged.size() == before) return;

                Class<?> rt = returnType(param);
                if (rt != null && !rt.isAssignableFrom(java.util.LinkedHashMap.class)) {
                    // 返回具体实现（ConcurrentHashMap 之类）装不下副本 → 宁可不动，也不改活缓存
                    Log.v("映射表返回类型 " + rt.getSimpleName() + " 装不下副本，跳过注入");
                    return;
                }
                param.setResult(merged);
                CallLog.record(context(), CallLog.OP_INJECT, "map", declaringClass(param).getSimpleName(),
                        "", before, merged.size(), 0, methodName(param));
            } catch (Throwable t) {
                Log.e("设备映射注入异常", t);
            }
        }
    };

    private static boolean looksLikeDeviceBean(Object o) {
        if (o == null) return false;
        String n = o.getClass().getName();
        if (n.equals(DeviceBeanFactory.CL_DEVICE)
                || n.equals(DeviceBeanFactory.CL_DEVICE_STAT)
                || n.equals(DeviceBeanFactory.CL_BLE_DEVICE)
                || n.equals(DeviceBeanFactory.CL_MIIO_DEVICE_V2)) return true;
        // v350：米家新设备（如 giot.etool.* 射频控制器 / 万能红外）用的 bean 类不在这四个
        // 精确名里，导致真实设备采集时整台被跳过（Gra 射频控制器曾能选、v329 同步后消失）。
        // 放宽为：类名在 com.xiaomi.smarthome.device 包下，且确实带 did 字段的对象。
        if (n.startsWith("com.xiaomi.smarthome.device.")) {
            try {
                return HookUtil.readFieldQuiet(o, "did") != null;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 泛型签名里出现设备类型（{@code List<Device>} / {@code Map<String, ? extends Device>}）。*/
    private static boolean declaresDeviceType(XC_MethodHook.MethodHookParam param) {
        Method m = methodOf(param);
        return m != null && mentionsDevice(m.getGenericReturnType(), 0);
    }

    private static boolean mentionsDevice(java.lang.reflect.Type t, int depth) {
        if (t == null || depth > 4) return false;
        if (t instanceof Class) return looksLikeDeviceBeanType((Class<?>) t);
        if (t instanceof java.lang.reflect.ParameterizedType) {
            for (java.lang.reflect.Type a : ((java.lang.reflect.ParameterizedType) t).getActualTypeArguments()) {
                if (mentionsDevice(a, depth + 1)) return true;
            }
            return false;
        }
        if (t instanceof java.lang.reflect.WildcardType) {
            for (java.lang.reflect.Type b : ((java.lang.reflect.WildcardType) t).getUpperBounds()) {
                if (mentionsDevice(b, depth + 1)) return true;
            }
            return false;
        }
        if (t instanceof java.lang.reflect.GenericArrayType) {
            return mentionsDevice(((java.lang.reflect.GenericArrayType) t).getGenericComponentType(), depth + 1);
        }
        return false;
    }

    /**
     * 空表时只能看泛型签名，所以只认基类 {@code Device} 和 {@code DeviceStat}。
     * 不认 {@code MiioDeviceV2}/{@code BleDevice}：假对象的具体子类由配置的接入类型决定，
     * 声明成更窄的类型时可能造出另一个子类，塞进去就是 ClassCastException —— 宁可不动。
     */
    private static boolean looksLikeDeviceBeanType(Class<?> c) {
        String n = c == null ? "" : c.getName();
        return n.equals(DeviceBeanFactory.CL_DEVICE) || n.equals(DeviceBeanFactory.CL_DEVICE_STAT);
    }

    /**
     * 非空且全部是 Device/DeviceStat 才算设备列表；空表返回 false，
     * 由调用方（{@link #APPEND_IF_DEVICE_LIST}）再看泛型签名决定。
     */
    private static boolean allLooksLikeDevice(Collection<?> list) {
        if (list == null || list.isEmpty()) return false;
        int seen = 0;
        for (Object o : list) {
            if (o == null) continue;
            String n = o.getClass().getName();
            boolean ok = n.equals(DeviceBeanFactory.CL_DEVICE)
                    || n.equals(DeviceBeanFactory.CL_DEVICE_STAT)
                    || n.equals("com.xiaomi.smarthome.device.BleDevice")
                    || n.equals("com.xiaomi.smarthome.device.MiioDeviceV2");
            if (!ok) return false;
            if (++seen >= 5) return true;
        }
        return seen > 0;
    }

    /** 返回 Collection 的方法：往结果里补假设备。*/
    private static final XC_MethodHook APPEND_COLLECTION = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            appendDevices(param);
        }
    };

    @SuppressWarnings("unchecked")
    private static void appendDevices(XC_MethodHook.MethodHookParam param) {
        try {
            // 旁路采集真实设备清单（在塞假设备之前，param.getResult() 还是纯真机列表）
            Object rawResult = param.getResult();
            if (rawResult instanceof Collection) captureRealDevices((Collection<?>) rawResult);
            SimConfig cfg = ConfigRepository.current();
            com.mijia.devicesim.bridge.HaBridge.pollThrottled(context());
            if (!cfg.injectEnabled || cfg.devices.isEmpty()) return;
            List<SimDevice> targets = cfg.enabledDevices();
            Object result = param.getResult();
            if (result != null && !(result instanceof Collection)) return;
            // v484：先算「返回集合里已经有哪些 did」，再只为缺的那几台造 bean。
            // 设备多了以后 beanFor 是一次反射 new + 十几个字段写入，比读一个 did 贵得多；
            // 米家自己的列表通常已经包含上一轮注入的假设备，原来那部分构造纯属白做。
            Set<String> present = result == null
                    ? java.util.Collections.<String>emptySet()
                    : didsIn((Collection<?>) result);
            List<Object> fakes = new ArrayList<>();
            for (SimDevice d : targets) {
                if (present.contains(d.did)) continue;
                Object bean = beanFor(returnType(param), d, cfg);
                if (bean != null) fakes.add(bean);
            }
            if (fakes.isEmpty()) return;
            if (result == null) {
                param.setResult(new ArrayList<>(fakes));
                return;
            }
            Collection<Object> list = (Collection<Object>) result;
            int before = list.size();
            List<Object> missing = fakes;
            Class<?> rt = returnType(param);
            if (rt == Collection.class || rt == Iterable.class || List.class.isAssignableFrom(rt)) {
                // 复制返回，不把假对象塞进米家自己的缓存列表：
                // 那份列表一旦被写回本地 DB，云同步就可能把假 did 当真实成员上报。
                ArrayList<Object> merged = new ArrayList<>(list);
                merged.addAll(missing);
                param.setResult(merged);
            } else if (java.util.Set.class.isAssignableFrom(rt)) {
                java.util.LinkedHashSet<Object> merged = new java.util.LinkedHashSet<>(list);
                merged.addAll(missing);
                param.setResult(merged);
            } else {
                try {
                    list.addAll(missing);
                } catch (Throwable readOnly) {
                    Log.v("集合只读且类型未知，放弃注入: " + rt.getSimpleName());
                    return;
                }
            }
            CallLog.record(context(), CallLog.OP_INJECT, "list", declaringClass(param).getSimpleName(),
                    "", before, before + missing.size(), 0, methodName(param));
        } catch (Throwable t) {
            // 注入失败绝不能冒到米家
            Log.e("列表注入异常", t);
        }
    }

    /* ---------- MethodHookParam.method 是 Member，取方法信息要绕一下 ---------- */

    static java.lang.reflect.Method methodOf(XC_MethodHook.MethodHookParam param) {
        Object m = param.method;
        return m instanceof java.lang.reflect.Method ? (java.lang.reflect.Method) m : null;
    }

    static Class<?> returnType(XC_MethodHook.MethodHookParam param) {
        java.lang.reflect.Method m = methodOf(param);
        return m == null ? null : m.getReturnType();
    }

    static Class<?> declaringClass(XC_MethodHook.MethodHookParam param) {
        java.lang.reflect.Member m = param.method;
        return m == null ? DeviceListHook.class : m.getDeclaringClass();
    }

    static String methodName(XC_MethodHook.MethodHookParam param) {
        java.lang.reflect.Member m = param.method;
        return m == null ? "?" : m.getName();
    }

    /** 按调用方声明的返回类型决定造 Device 还是 DeviceStat。*/
    static Object beanFor(Class<?> want, SimDevice d, SimConfig cfg) {
        if (want != null && want.getName().equals(DeviceBeanFactory.CL_DEVICE_STAT)) {
            return DeviceBeanFactory.deviceStatFor(context(), d, stamp(cfg));
        }
        return DeviceBeanFactory.deviceFor(context(), d, stamp(cfg));
    }

    /** 按 did 取设备：假 did 直接给假对象，真 did 原样放行。*/
    private static final XC_MethodHook BY_DID = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                String did = (String) param.args[0];
                if (!Consts.isSimulatedDid(did)) return;
                SimConfig cfg = ConfigRepository.current();
                SimDevice dev = cfg.findEnabledByDid(did);
                if (dev == null) return;
                Class<?> want = returnType(param);
                Object bean = beanFor(want, dev, cfg);
                if (bean != null && (want == null || want.isInstance(bean))) {
                    param.setResult(bean);
                } else if (bean != null) {
                    Log.v("did " + did + " 的返回类型 " + (want == null ? "?" : want.getSimpleName()) + " 与假对象不匹配，放行");
                }
            } catch (Throwable t) {
                Log.e("by-did 注入异常", t);
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            // v351：真设备（非假 did）被按 did 查到 bean 时，顺手采进清单补全型号/名称。
            // Gra 射频控制器这类设备正是通过点卡详情的 getDeviceByDid 出口露面的——
            // 之前只在这个出口做假设备注入，真 bean 白白放过，导致种子行一直是 did 兜底。
            try {
                Object[] args = param.args;
                if (args == null || args.length == 0 || !(args[0] instanceof String)) return;
                String did = (String) args[0];
                if (did.isEmpty() || Consts.isSimulatedDid(did)) return;
                Object bean = param.getResult();
                if (bean == null || !looksLikeDeviceBean(bean)) return;
                List<Object> one = new ArrayList<>(1);
                one.add(bean);
                captureRealDevices(one);
            } catch (Throwable ignored) {
            }
        }
    };

    /** 网关详情页的子设备名单：只补 parentDid 对得上的假设备。*/
    @SuppressWarnings("unchecked")
    private static final XC_MethodHook APPEND_SUB_DEVICES = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                String parentDid = (String) param.args[0];
                SimConfig cfg = ConfigRepository.current();
                if (!cfg.injectEnabled || parentDid == null) return;
                List<Object> kids = new ArrayList<>();
                for (SimDevice d : cfg.enabledDevices()) {
                    if (!parentDid.equals(d.parentDid)) continue;
                    Object bean = DeviceBeanFactory.deviceFor(context(), d, stamp(cfg));
                    if (bean != null) kids.add(bean);
                }
                if (kids.isEmpty()) return;
                Object result = param.getResult();
                if (result == null) {
                    param.setResult(kids);
                    return;
                }
                if (result instanceof Collection) {
                    Collection<Object> list = (Collection<Object>) result;
                    Set<String> present = didsIn(list);
                    for (Object o : kids) {
                        String did = strField(o, "did");
                        if (did != null && !present.contains(did)) list.add(o);
                    }
                }
            } catch (Throwable t) {
                Log.e("子设备注入异常", t);
            }
        }
    };

    /* ---------- 2. Home 的 did 名单 ---------- */

    private static void hookHomeDidLists(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader loader = lpparam.classLoader;
        HookSniper.hook(loader, GROUP_HOME, "com.xiaomi.smarthome.homeroom.model.Home",
                HOME_DID_GETTERS.toArray(new String[0]),
                HookSniper.Shape.noArgs(null), APPEND_HOME_DIDS);
        // 房间里的 did 名单：Room.getDids()，假设备要能落到指定房间
        HookSniper.hook(loader, GROUP_HOME, "com.xiaomi.smarthome.homeroom.model.Room",
                new String[]{"getDids"}, HookSniper.Shape.noArgs(null), APPEND_ROOM_DIDS);
        // 顺路把米家的真实房间清单推给模块界面：编辑页的「所属房间」直接从这里选，
        // 不用再手打房间名（方向是米家写、模块读，见 ConfigChannel#writeRooms）
        HookSniper.hook(loader, GROUP_HOME, "com.xiaomi.smarthome.homeroom.model.Home",
                new String[]{"getRoomList"}, HookSniper.Shape.noArgs(null), PUSH_ROOM_LIST);
        // 多家庭：Home 对象被访问时把 id/名字登记进家庭表，界面才知道有哪些家庭可选。
        HookSniper.hook(loader, GROUP_HOME, "com.xiaomi.smarthome.homeroom.model.Home",
                new String[]{"getId", "getRoomList", "getAllDids", "getDids", "getDidsExcludeStatus"},
                HookSniper.Shape.anyArgs(null), CAPTURE_HOME);
    }

    /**
     * v353 卡顿根治：Home 对象 → {id, name} 的轻量缓存（按引用去重，家庭对象常驻、数量有限）。
     *
     * <p>{@code getId()} 是米家首页每帧都调的超高频方法。过去每次触发 CAPTURE_HOME 都要
     * 反射读 id + 最多 4 次反射读 name + roomsJson 序列化 + 构造 JSONObject 做两次
     * toString 比较——即使家庭信息根本没变。现在：一个 Home 只要登记过一次，后续 getId/
     * getDids 这类「不携带新信息」的触发直接走缓存返回，连反射都不做；只有 getRoomList
     * （房间可能变了）才重新走完整登记。
     */
    private static final java.util.Map<Object, String[]> sHomeBrief =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, String[]>());

    private static boolean isDidGetter(String hm) {
        return "getAllDids".equals(hm) || "getDids".equals(hm) || "getDidsExcludeStatus".equals(hm);
    }

    /** Home 对象一露面就登记 id/名字（不去写米家的字段，纯读）。*/
    private static final XC_MethodHook CAPTURE_HOME = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object home = param.thisObject;
                if (home == null) return;
                String hm = methodName(param);
                boolean isRoom = "getRoomList".equals(hm);
                boolean didGetter = isDidGetter(hm);
                String[] brief = sHomeBrief.get(home);

                // v353：高频短路——已登记过的 Home，非房间触发不再读字段/序列化。
                // did 名单分支单独处理（归属映射只在绑定开关打开时才有意义）。
                if (brief != null && !isRoom) {
                    if (didGetter && bindingEnabled()) {
                        Object dids = param.getResult();
                        if (dids instanceof Collection) {
                            boolean updateLast = !HomeAutoScanHook.isScanning();
                            HomeScope.rememberDeviceHomes(brief[0], (Collection<?>) dids, updateLast);
                            if (HomeScope.consumeDeviceHomesChanged()) refreshRealDevsFamilyDebounced();   // v424：防抖+后台
                        }
                    }
                    return;
                }

                String id = brief != null ? brief[0] : strField(home, "id");
                if (id == null || id.trim().isEmpty()) return;
                String name = brief != null ? brief[1] : firstNonEmpty(home, "name", "homeName", "title", "desc");

                // 顺手记下 did 名单 → homeId（真设备 bean 大多不带 homeId，只能从名单反查）。
                // v353：绑定关闭时这条映射和真设备清单都没人用，整段跳过。
                if (didGetter && bindingEnabled()) {
                    Object dids = param.getResult();
                    if (dids instanceof Collection) {
                        boolean updateLast = !HomeAutoScanHook.isScanning();
                        HomeScope.rememberDeviceHomes(id, (Collection<?>) dids, updateLast);
                        if (HomeScope.consumeDeviceHomesChanged()) refreshRealDevsFamilyDebounced();   // v424：防抖+后台
                    }
                }

                // 只有 getRoomList 触发时才带房间清单；getId/dids 触发传 null（HomeScope 保留旧房间）
                // v577：原来先把房间列表序列化成 JSON 字符串再 new JSONArray 解回来，
                // 每次家庭登记白跑一次「序列化 + 解析」；现在直接构造数组，两种输出共用同一个清洗函数。
                Object rooms = isRoom ? param.getResult() : null;
                JSONArray arr = rooms instanceof List ? roomsArray((List<?>) rooms) : null;
                HomeScope.captureHome(context(), id, name, arr);
                sHomeBrief.put(home, new String[]{id, name == null ? "" : name});
            } catch (Throwable t) {
                Log.v("家庭登记跳过: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 上一次成功推给模块界面的房间清单，内容没变就不重复写。*/
    private static volatile String sRoomsJson;

    /** roomId → 房间名。首页新版房间 tab 只给 roomId，注入时要按名字对设备房间。*/
    private static final java.util.Map<String, String> sRoomNamesById = new java.util.concurrent.ConcurrentHashMap<>();

    /** 按 roomId 查房间名；没缓存到返回 null（列表注入方自己决定跳不跳）。*/
    static String roomNameOf(String roomId) {
        return roomId == null ? null : sRoomNamesById.get(roomId);
    }

    private static final XC_MethodHook PUSH_ROOM_LIST = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object result = param.getResult();
                if (!(result instanceof List)) return;
                String json = roomsJson((List<?>) result);
                cacheRoomNames((List<?>) result);
                if (json == null || json.equals(sRoomsJson)) return;
                if (ConfigChannel.writeRooms(context(), json)) {
                    sRoomsJson = json;
                    Log.d("房间清单已推给模块界面: " + json);
                }
            } catch (Throwable t) {
                Log.v("房间清单推送跳过: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 顺手把 id→名字 存进内存表：首页房间 tab 只有 roomId，注入时要按名字匹配设备房间。*/
    private static void cacheRoomNames(List<?> rooms) {
        try {
            for (Object r : rooms) {
                if (r == null) continue;
                String id = strField(r, "id");
                String name = strField(r, "name");
                if (id == null || id.isEmpty() || name == null || name.trim().isEmpty()) continue;
                sRoomNamesById.put(id, name.trim());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 米家房间对象 → {id,name} 数组（同名房间只留第一个）。
     *
     * <p>v577：抽出来给两个用途共用 —— 推给模块界面要字符串（{@link #roomsJson}），
     * 登记家庭归属要 JSONArray 本身。原来后一条路是「先序列化再解析」，纯白跑。
     */
    /**
     * 房间 → {id, name, dids}。
     *
     * <p>v648：把房间里的 did 名单一并写出去。原因是设备 bean 上根本没有家庭/房间字段
     * （601 的 {@code com.xiaomi.smarthome.device.Device} 直接继承 Object，字段表里
     * 既无 homeId 也无 roomId，见 HOOKS 附一百一十一），唯一可靠的归属就在
     * {@code Room.dids} 上 —— 这也是米家自己「按房间看设备」用的那份数据。
     * 没带 dids 的房间照常只写 id/name，界面侧按「无房间归属」处理。
     */
    private static JSONArray roomsArray(List<?> rooms) {
        JSONArray arr = new JSONArray();
        try {
            Set<String> seen = new HashSet<>();
            for (Object r : rooms) {
                if (r == null) continue;
                String name = strField(r, "name");
                if (name == null || name.trim().isEmpty()) continue;
                name = name.trim();
                if (!seen.add(name.toLowerCase(Locale.ROOT))) continue;
                JSONObject o = new JSONObject();
                String id = strField(r, "id");
                o.put("id", id == null ? "" : id);
                o.put("name", name);
                JSONArray dids = didsOf(r);
                if (dids.length() > 0) o.put("dids", dids);
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        return arr;
    }

    /** 读一个房间对象里的 did 名单（字段 dids，可能是 List / 数组 / 单个 bean 列表）。*/
    private static JSONArray didsOf(Object room) {
        JSONArray out = new JSONArray();
        try {
            Object raw = HookUtil.readFieldQuiet(room, "dids");
            if (!(raw instanceof Collection)) return out;
            Set<String> seen = new HashSet<>();
            for (Object d : (Collection<?>) raw) {
                String did = d instanceof String ? ((String) d).trim()
                        : (d == null ? null : strField(d, "did"));
                if (did == null || did.isEmpty() || Consts.isSimulatedDid(did)) continue;
                if (seen.add(did)) out.put(did);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String roomsJson(List<?> rooms) {
        return roomsArray(rooms).toString();
    }

    /**
     * Home 的 did 名单。
     *
     * <p>这组 getter 语义不一样，不能一视同仁：
     * <ul>
     *   <li>{@code getAllDids()} = 未分配 + 所有房间，本来就该是「全部设备」，全补；</li>
     *   <li>{@code getDids()/getDidsExcludeStatus()/getDefDids()} 是**没进房间**的那一份，
     *       首页「未分配」分组就是遍历它。以前把所有假 did 都塞这里，结果同一台设备既在客厅
     *       又在未分配里各出现一次 —— 现在只有当配置里的房间在这个家庭里根本不存在时
     *       才落到这里，保证设备至少有一个地方能看见。</li>
     * </ul>
     */
    @SuppressWarnings("unchecked")
    private static final XC_MethodHook APPEND_HOME_DIDS = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                String homeId = strField(param.thisObject, "id");
                SimConfig cfg = ConfigRepository.current();
                if (!cfg.injectEnabled) return;
                String method = methodName(param);
                boolean all = "getAllDids".equals(method);
                Set<String> rooms = all ? null : homeRoomNamesCached(param.thisObject, cfg);
                // v424：这里原来每次都反射 getRoomList + 遍历全部模拟设备逐台判定，
                // 而米家切家庭期间 getDids 会被连调上千次（诊断包 matches=21555）。
                // 现在整份结果按 (cfg, homeId, method, 房间集合) 缓存，配置没换就直接复用。
                List<String> want = cachedHomeDids(cfg, homeId, method, all, rooms);
                appendStrings(param, want, "home:" + method);
            } catch (Throwable t) {
                Log.v("家庭 did 名单注入跳过: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- v424：家庭 did 名单的短期缓存 ---------- */

    /** 一份「这个家庭要补哪些假 did」的计算结果；cfg 换了引用即视为失效。*/
    private static final class HomeWant {
        /** v425：按 stagger 指纹比较，不按对象引用——每次配置 reload 都会新建 SimConfig，
         * 用引用比较等于缓存永远失效（诊断包里 matches 仍有 1 万+ 就是这个原因）。*/
        final int stamp;
        final Set<String> rooms;
        final List<String> dids;

        HomeWant(int stamp, Set<String> rooms, List<String> dids) {
            this.stamp = stamp;
            this.rooms = rooms;
            this.dids = dids;
        }
    }

    private static final java.util.Map<String, HomeWant> sHomeWant =
            new java.util.LinkedHashMap<String, HomeWant>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, HomeWant> eldest) {
                    return size() > 8;
                }
            };

    private static List<String> cachedHomeDids(SimConfig cfg, String homeId, String method,
                                               boolean all, Set<String> rooms) {
        String key = (homeId == null ? "" : homeId) + "|" + method + "|"
                + (rooms == null ? "-" : Integer.toHexString(rooms.hashCode()));
        int stamp = stamp(cfg);
        synchronized (sHomeWant) {
            HomeWant hit = sHomeWant.get(key);
            if (hit != null && hit.stamp == stamp && (rooms == null || rooms.equals(hit.rooms))) return hit.dids;
        }
        List<String> want = new ArrayList<>();
        for (SimDevice d : cfg.enabledDevices()) {
            if (!HomeScope.deviceMatchesHome(d, homeId)) continue;
            if (!all && rooms != null && rooms.contains(normalizeRoom(Consts.effectiveRoom(d.roomName)))) {
                // 有对应房间的设备由 Room#getDids 负责，不再进「未分配」
                continue;
            }
            want.add(d.did);
        }
        synchronized (sHomeWant) {
            sHomeWant.put(key, new HomeWant(stamp, rooms, want));
        }
        return want;
    }

    /** Home 对象的房间名缓存：[cfg, 时间戳, 房间集合]，2 秒内不重复反射 getRoomList。*/
    private static final java.util.Map<Object, Object[]> sRoomCache =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object[]>());
    private static final long ROOM_CACHE_MS = 2000L;

    private static Set<String> homeRoomNamesCached(Object home, SimConfig cfg) {
        long now = System.currentTimeMillis();
        int stamp = stamp(cfg);
        Object[] hit = sRoomCache.get(home);
        if (hit != null && ((Integer) hit[0]) == stamp && now - (Long) hit[1] < ROOM_CACHE_MS) {
            //noinspection unchecked
            return (Set<String>) hit[2];
        }
        Set<String> rooms = homeRoomNames(home);
        sRoomCache.put(home, new Object[]{stamp, now, rooms});
        return rooms;
    }

    /** 当前家庭已有的房间名（归一化后）。读不到返回 null，调用方按「都算未分配」处理。*/
    private static Set<String> homeRoomNames(Object home) {
        try {
            Object list = HookUtil.invokeQuiet(home, home.getClass(), "getRoomList", new Class<?>[0]);
            if (!(list instanceof List)) return null;
            Set<String> names = new HashSet<>();
            for (Object r : (List<?>) list) {
                String n = r == null ? null : strField(r, "name");
                if (n != null && !n.trim().isEmpty()) names.add(normalizeRoom(n));
            }
            return names;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String normalizeRoom(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 房间维度的 did 名单：只补「归属房间就是这个房间」的假设备。
     *
     * <p>空 roomName 不再算「每个房间都匹配」—— 那是同一台设备在客厅/卧室/书房重复出现的
     * 根源。空值统一当客厅（{@link Consts#effectiveRoom(String)}），新建设备也默认客厅。
     */
    @SuppressWarnings("unchecked")
    private static final XC_MethodHook APPEND_ROOM_DIDS = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                SimConfig cfg = ConfigRepository.current();
                if (!cfg.injectEnabled) return;
                Object room = param.thisObject;
                String roomName = firstNonEmpty(room, "name", "roomName", "desc");
                if (roomName == null) return;
                String wantRoom = normalizeRoom(roomName);
                String roomId = strField(room, "id");
                String homeId = HomeScope.homeIdOfRoom(room, roomId);
                // v484：切房间/切家庭时 Room#getDids 会被连调，整份 did 名单按
                // (家庭, 房间, cfg 指纹) 缓存 2 秒，避免每次都全量扫 + 每台做字符串归一化
                List<String> want = cachedRoomDids(cfg, homeId, wantRoom);
                appendStrings(param, want, "room:" + roomName);
            } catch (Throwable t) {
                Log.v("房间 did 名单注入跳过: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- v484：房间 did 名单的短期缓存 ---------- */

    /** 一份「这个房间要补哪些假 did」的结果：cfg 指纹 + 生成时间 + 名单。*/
    private static final class RoomWant {
        final int stamp;
        final long ts;
        final List<String> dids;

        RoomWant(int stamp, long ts, List<String> dids) {
            this.stamp = stamp;
            this.ts = ts;
            this.dids = dids;
        }
    }

    /** LRU 16 个键（家庭 × 房间），够覆盖来回切的场景又不常驻内存。*/
    private static final java.util.Map<String, RoomWant> sRoomWant =
            new java.util.LinkedHashMap<String, RoomWant>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, RoomWant> eldest) {
                    return size() > 16;
                }
            };
    /** 与房间名缓存同档：归属映射晚到的情况靠 2 秒 TTL 自然纠正，不用事件驱动。*/
    private static final long ROOM_WANT_TTL_MS = 2000L;

    private static List<String> cachedRoomDids(SimConfig cfg, String homeId, String wantRoom) {
        String key = (homeId == null ? "" : homeId) + "|" + wantRoom;
        int stamp = stamp(cfg);
        long now = System.currentTimeMillis();
        synchronized (sRoomWant) {
            RoomWant hit = sRoomWant.get(key);
            if (hit != null && hit.stamp == stamp && now - hit.ts < ROOM_WANT_TTL_MS) return hit.dids;
        }
        List<String> want = new ArrayList<>();
        for (SimDevice d : cfg.enabledDevices()) {
            if (!HomeScope.deviceMatchesHome(d, homeId)) continue;
            if (wantRoom.equals(normalizeRoom(Consts.effectiveRoom(d.roomName)))) want.add(d.did);
        }
        synchronized (sRoomWant) {
            sRoomWant.put(key, new RoomWant(stamp, now, want));
        }
        return want;
    }

    @SuppressWarnings("unchecked")
    private static void appendStrings(XC_MethodHook.MethodHookParam param, List<String> want, String where) {
        if (want.isEmpty()) return;
        List<Object> result = (List<Object>) param.getResult();
        if (result == null) {
            param.setResult(new ArrayList<Object>(want));
            CallLog.record(context(), CallLog.OP_INJECT, "dids", where, "", 0, want.size(), 0, methodName(param));
            if (where != null && where.startsWith("home:")) SwitchPerfProbe.onListFilled(where, want.size());
            return;
        }
        Set<Object> present = new HashSet<>(result);
        List<String> missing = new ArrayList<>();
        for (String did : want) if (!present.contains(did)) missing.add(did);
        if (missing.isEmpty()) {
            if (where != null && where.startsWith("home:")) SwitchPerfProbe.onListFilled(where, result.size());
            return;
        }
        int before = result.size();
        // 不直接改 Home 里那份活列表：Home.dids 是会被序列化/上报云端的字段，
        // 往里塞假 did 等于把假设备写进家庭数据，云端一合并就可能被当成真实成员。
        // 复制一份返回，注入只存在于本次读取。
        ArrayList<Object> merged = new ArrayList<>(result);
        merged.addAll(missing);
        param.setResult(merged);
        CallLog.record(context(), CallLog.OP_INJECT, "dids", where, "", before, merged.size(), 0, methodName(param));
        if (where != null && where.startsWith("home:")) SwitchPerfProbe.onListFilled(where, merged.size());
    }

    private static String firstNonEmpty(Object target, String... names) {
        for (String n : names) {
            String v = strField(target, n);
            if (v != null && !v.isEmpty()) return v;
        }
        return null;
    }

    /* ---------- 3. 插件进程用的 DeviceStat ---------- */

    /** 11.9.705 实测：这些是插件宿主 API 的实现类（接口 XmPluginHostApi 是抽象的，挂不住）。*/
    private static final String[] PLUGIN_IMPLS = {
            "com.xiaomi.smarthome.framework.plugin.mpk.PluginHostApiImpl",
            "com.xiaomi.smarthome.frame.plugin.host.IPluginHostApiImpl",
            "com.xiaomi.smarthome.framework.api.provider.core.RnPluginHostApiProviderImpl",
            "com.miot.provider.internal.impl.TinyPluginHostApiProviderImpl",
            "com.xiaomi.smarthome.plugin.DefaultPluginHostApi",
            "com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTBaseJavaModuleTiny",
    };

    private static void hookPluginApi(XC_LoadPackage.LoadPackageParam lpparam) {
        for (String impl : PLUGIN_IMPLS) {
            Class<?> clazz = HookUtil.findClassQuiet(impl, lpparam.classLoader);
            if (clazz == null) {
                HookReport.skip(GROUP_PLUGIN, impl, "类不存在");
                continue;
            }
            for (Method m : clazz.getDeclaredMethods()) {
                Class<?>[] pts = m.getParameterTypes();
                if (m.getName().equals("getDeviceList") && pts.length == 0 && Collection.class.isAssignableFrom(m.getReturnType())) {
                    HookSniper.hookResolved(m, APPEND_PLUGIN_LIST);
                } else if (m.getName().equals("getDeviceListV2") && pts.length == 1 && pts[0] == List.class) {
                    HookSniper.hookResolved(m, APPEND_PLUGIN_LIST_V2);
                } else if (isDeviceLookup(m)) {
                    // 按形状挂：getDeviceByDid / getDevice2ByDid 都是 (String)->Device[Stat]，
                    // 以前只认 getDeviceByDid 这个名字，getDevice2ByDid 一直是漏的
                    HookSniper.hookResolved(m, APPEND_PLUGIN_BY_DID);
                }
            }
        }
    }

    private static final XC_MethodHook APPEND_PLUGIN_LIST = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                SimConfig cfg = ConfigRepository.current();
                Object result = param.getResult();
                if (result instanceof Collection) captureRealDevices((Collection<?>) result);
                if (!cfg.injectEnabled) return;
                if (result != null && !(result instanceof Collection)) return;
                // v484：同 appendDevices —— 已经在返回集合里的假设备不再重复造 DeviceStat
                Set<String> present = result == null
                        ? java.util.Collections.<String>emptySet()
                        : didsIn((Collection<?>) result);
                List<Object> stats = new ArrayList<>();
                for (SimDevice d : cfg.enabledDevices()) {
                    if (present.contains(d.did)) continue;
                    Object s = DeviceBeanFactory.deviceStatFor(context(), d, stamp(cfg));
                    if (s != null) stats.add(s);
                }
                if (stats.isEmpty()) return;
                if (result == null) param.setResult(stats);
                else ((Collection<Object>) result).addAll(stats);
            } catch (Throwable t) {
                Log.e("插件列表注入异常", t);
            }
        }
    };

    /**
     * {@code getDeviceListV2(List<String> modelNames)}：插件按型号要设备。
     * 只有假设备的 model 在请求名单里才补，避免把无关型号塞进去。
     */
    private static final XC_MethodHook APPEND_PLUGIN_LIST_V2 = new XC_MethodHook() {
        @Override
        @SuppressWarnings("unchecked")
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                SimConfig cfg = ConfigRepository.current();
                if (!cfg.injectEnabled) return;
                List<String> models = (List<String>) param.args[0];
                if (models == null || models.isEmpty()) return;
                List<Object> stats = new ArrayList<>();
                for (SimDevice d : cfg.enabledDevices()) {
                    if (!models.contains(d.model)) continue;
                    Object s = DeviceBeanFactory.deviceStatFor(context(), d, stamp(cfg));
                    if (s != null) stats.add(s);
                }
                if (stats.isEmpty()) return;
                Object result = param.getResult();
                if (result == null) param.setResult(stats);
                else if (result instanceof Collection) ((Collection<Object>) result).addAll(stats);
            } catch (Throwable t) {
                Log.e("插件列表 V2 注入异常", t);
            }
        }
    };

    private static final XC_MethodHook APPEND_PLUGIN_BY_DID = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                String did = (String) param.args[0];
                SimConfig cfg = ConfigRepository.current();
                SimDevice dev;
                if (did == null || did.isEmpty()) {
                    // 11.10.623 实测：首页点开卡片后，卡片页的 RN 卡片先问
                    // PluginHostApiImpl.getDeviceByDid(null)。真设备页面这里不是 null，
                    // 所以米家对 null 只会回「没有这台设备」——卡片就停在「模式 --」，底部
                    // 「更多操作」点了也没反应。这里从页面现场把 did 认回来再答；
                    // 认不出（真设备页面）就照旧放行返回 null，行为不变。
                    dev = PageDevice.resolve(cfg);
                    if (dev == null) return;
                    Log.d("插件 by-did(null)：按页面现场认出 " + dev.model + " did=" + dev.did);
                } else {
                    if (!Consts.isSimulatedDid(did)) return;
                    dev = cfg.findEnabledByDid(did);
                    if (dev == null) return;
                }
                // 返回类型可能是 DeviceStat，也可能是 Device —— 按调用方声明来造
                Class<?> want = returnType(param);
                Object s = beanFor(want, dev, cfg);
                if (s != null && (want == null || want.isInstance(s))) {
                    param.setResult(s);
                }
            } catch (Throwable t) {
                Log.e("插件 by-did 异常", t);
            }
        }
    };

    /* ---------- 公共小工具 ---------- */

    private static Set<String> didsIn(Collection<?> list) {
        Set<String> out = new HashSet<>();
        if (list == null) return out;
        for (Object o : list) {
            String did = didOfBean(o);
            if (did != null) out.add(did);
        }
        return out;
    }

    /**
     * 读一个米家设备 bean 的 did，并按对象身份缓存结论。
     *
     * <p>v579：首页列表/房间 tab 每次重建都要对返回列表里每台设备读一次 did
     * （{@code didsIn}、频次/房间注入的 present 集合）。这些 bean 是米家自己缓存的对象，
     * did 一辈子不变，但每次都要一次反射 + JNI。按身份缓存之后，滑动时同一批卡片
     * 只在新 bean 第一次出现时读一次；用弱引用表，bean 被米家回收后条目自动消失。
     */
    private static final java.util.Map<Object, String> sDidOfBean =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, String>());

    static String didOfBean(Object bean) {
        if (bean == null) return null;
        String cached = sDidOfBean.get(bean);
        if (cached != null) return cached;
        String did = strField(bean, "did");
        if (did != null && !did.isEmpty()) sDidOfBean.put(bean, did);
        return did;
    }

    /* ---------- 真实设备清单推送（米家写、模块界面读，供「真设备转发映射」选择） ---------- */

    /** 上一次成功推给界面的真实设备清单 JSON，内容没变就不重复写 Provider。*/
    private static volatile String sRealDevsJson;

    /**
     * 跨家庭累积的真设备表：did → row（did/model/name/homeId）。
     *
     * <p>为什么必须累积而不是每次覆盖：米家切家庭后设备集合只含当前家庭，
     * 上一次直接覆盖 realdevs.json 会把另一个家庭的真设备冲掉，那个家庭里配的
     * 转发目标就"失联"了（体检报「转发目标 did 不在真设备清单」）。现在跨调用
     * 累积所有见过的 did，切家庭来回也不丢；内容变了才写一次 Provider。
     */
    private static final java.util.Map<String, JSONObject> sRealDevsByDid =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 从设备集合里采出账号真实已配设备（did/model/name/homeId），累积推给模块界面。
     *
     * <p>纯旁路只读：不改集合、不碰米家对象，只在设备列表/映射被读取时顺手扫一遍。
     * 自动过滤掉本模块造的假 did（9 开头 10 位）；名字缺省用 did 兜底。
     * homeId 从设备 bean 的常见字段读，读不到时用 roomId 经 HomeScope 反查；
     * 都拿不到就留空（老配置/老清单兼容，界面会把它们归到「未分组」）。
     */
    /** v576：真设备清单采集的最小间隔。*/
    private static final long CAPTURE_GAP_MS = 800L;
    private static volatile long sLastCaptureAt;

    /**
     * v661：模块界面「真实设备」页打开时，通过 {@code op=pingRealList} 置一次这个标记，
     * 让下一轮采集无视「绑定真实设备」开关跑一遍（只跑一次）。
     *
     * <p>为什么需要：整条采集链由 {@link #bindingEnabled()} 门控，而那是「真设备转发」
     * 业务开关（默认关）。用户不开转发时清单永远停在第一次采到的那份老数据，
     * 后来才加的列（v658 的 {@code parentId}/{@code isSub}）永远补不进去 ——
     * 于是多键开关的按键在界面上依然是「每台一行」，折叠逻辑形同不存在。
     * 采集是只读旁路，跟转发业务无关，界面要看新数据时就该允许它跑一次。
     */
    private static volatile boolean sForceCapture;

    /** v661：界面请求「下次采集跑一遍」。由桥接层的 {@code op=pingRealList} 调用。*/
    public static void forceCaptureOnce() {
        sForceCapture = true;
    }

    static void captureRealDevices(Collection<?> devices) {
        if (devices == null || devices.isEmpty()) return;
        // v353：绑定真实设备关闭时整条采集链空转（getDeviceByDid 每次调用都会进来，
        // 这是米家卡顿的最大热点）。开关关闭 = 不做任何反射/JSON/写盘。
        // v661：界面显式 ping 过的话放行一次 —— 只补一次清单，不会变成常开。
        if (!bindingEnabled() && !sForceCapture) return;
        // v576：开关打开时这条链仍会被首页下拉刷新、房间切换、插件页取设备连着触发，
        // 每次都是「逐台反射读 did/model/name/homeId + 比对旧清单」。真设备清单不会
        // 在半秒内变两次，按 800ms 节流；被跳过的那些 getter 本来也不改结果。
        long capNow = System.currentTimeMillis();
        if (capNow - sLastCaptureAt < CAPTURE_GAP_MS) return;
        sLastCaptureAt = capNow;
        sForceCapture = false;
        try {
            boolean changed = false;
            for (Object o : devices) {
                if (o == null || !looksLikeDeviceBean(o)) continue;
                String did = strField(o, "did");
                if (did == null || did.isEmpty() || Consts.isSimulatedDid(did)) continue;
                String model = firstNonEmpty(o, "model", "deviceModel", "productModel");
                String name = firstNonEmpty(o, "name", "deviceName", "alias", "title");
                if (name == null || name.isEmpty()) name = callString(o, "getName");
                if (model == null || model.isEmpty()) model = callString(o, "getModel");
                if (name == null || name.isEmpty()) name = did;

                // 手机 / 平板 / 手环手表是账号里的「个人设备」，不会作为可控转发目标，
                // 列进选择器只会干扰（v346）。特征：did 以 phone. 开头，或型号属于
                // mphone / miwear / huami / amazfit 等个人穿戴域。
                if (isPersonalDevice(did, model)) continue;

                // v658：子设备识别。米家里多键开关的每个按键、情境面板的每个情景开关都是
                // 独立 did 的虚拟设备（Device 类自带 parentId 字段与 isSubDevice()），
                // 于是它们会作为「一台设备」出现在房间 did 名单里，模块列表照着摊就成了
                // 一大堆同名同型号的行。这里把归属记下来，界面按需折叠，不改宿主任何东西。
                String parentId = firstNonEmpty(o, "parentId", "parentID", "parentDid");
                if (parentId == null || parentId.isEmpty()) {
                    String viaGetter = callString(o, "getParentId");
                    if (viaGetter != null && !viaGetter.isEmpty() && !"null".equals(viaGetter)) {
                        parentId = viaGetter;
                    }
                }
                boolean subDevice = parentId != null && !parentId.isEmpty();
                if (!subDevice) {
                    Object flag = HookUtil.invokeQuiet(o, o.getClass(), "isSubDevice", new Class<?>[0]);
                    subDevice = flag instanceof Boolean && (Boolean) flag;
                }
                if (parentId == null) parentId = "";

                // homeId：设备 bean 直读 → roomId 反查 → did 名单反查 → 保留旧值（不覆盖成空）
                String homeId = firstNonEmpty(o, "homeId", "homeID", "houseId");
                // v646：roomId 单独留存 —— 模块「真实设备」页要按家庭/房间切，而房间归属只有宿主知道
                String roomId = firstNonEmpty(o, "roomId", "roomID");
                if (homeId == null || homeId.isEmpty()) {
                    if (roomId != null && !roomId.isEmpty()) homeId = HomeScope.homeIdOfRoomId(roomId);
                }
                if (homeId == null || homeId.isEmpty()) homeId = HomeScope.homeIdOfDevice(did);
                JSONObject old = sRealDevsByDid.get(did);
                // v350：归属判定收紧。设备 bean / roomId / did 名单（含 .sN 回退）
                // 三层都拿不到，才算「不在任何家庭名单」的真共享设备。
                // old 里的历史 shared 标记不能直接沿用——v348/349 把大量子设备误标了，
                // 现在每次以当前三层判定为准，避免误标被永久锁死。
                // v352：共享判定加闸门。只有「全家庭 did 名单已采全」之后仍查不到归属，
                // 才算真共享设备。模块更新/米家重启瞬间映射表是空的，过去这里一律
                // shared=true，把全部真设备塞进「共享设备」分组，必须手动点一遍家庭才恢复。
                // 扫描完成前查不到归属就让 homeId 留空——界面归「全部家庭」，照常可见。
                boolean shared = false;
                if (homeId == null || homeId.isEmpty()) {
                    String last = HomeScope.lastHomeId();
                    if (last != null && !last.isEmpty() && HomeScope.isAllHomesScanned()) {
                        homeId = last;
                        shared = true;
                    }
                }
                JSONObject row = new JSONObject();
                row.put("did", did);
                row.put("model", model == null ? "" : model);
                row.put("name", name);
                row.put("homeId", homeId == null ? "" : homeId);
                row.put("roomId", roomId == null ? "" : roomId);
                if (shared) row.put("shared", true);
                if (!parentId.isEmpty()) row.put("parentId", parentId);
                if (subDevice) row.put("isSub", true);

                // 已有且信息没变化就跳过；homeId 从空补成非空算变化（后来才读到家庭）
                if (old != null) {
                    String oldHome = old.optString("homeId", "");
                    String oldName = old.optString("name", "");
                    String oldModel = old.optString("model", "");
                    boolean homeFilled = (oldHome == null || oldHome.isEmpty())
                            && homeId != null && !homeId.isEmpty();
                    // v658：parentId / isSub 也要参与「有没有变化」的判定，否则旧清单里
                    // 没有这两列的行永远不补，界面就一直认不出子设备
                    boolean subChanged = !old.optString("parentId", "").equals(parentId)
                            || old.optBoolean("isSub", false) != subDevice;
                    if (!homeFilled && !subChanged && oldName.equals(name)
                            && oldModel.equals(model == null ? "" : model)
                            && oldHome.equals(homeId == null ? "" : homeId)) {
                        continue;
                    }
                }
                sRealDevsByDid.put(did, row);
                changed = true;
            }
            publishRealDevs(changed);
        } catch (Throwable t) {
            Log.v("真实设备清单采集跳过: " + HookUtil.shortMsg(t));
        }
    }

    /** 手机 / 平板 / 手环手表等个人设备：不是可控转发目标，不进真设备清单。*/
    private static boolean isPersonalDevice(String did, String model) {
        return Devices.isPersonal(did, model);
    }

    /**
     * 把累积表写成 realdevs.json。contentChanged=false 时仍会尝试给缺 homeId 的行
     * 从新建立的 did→家庭映射补归属（切家庭后名单晚于设备列表到达的情形）。
     */
    /** v352：无内容变化时的归属纠正节流（毫秒）——避免首页每次刷新都全表遍历+序列化。*/
    private static volatile long sLastCorrectMs;

    private static void publishRealDevs(boolean contentChanged) {
        // v353：绑定开关关闭时真设备清单无人消费，不写盘、不序列化（卡顿治理）
        if (!bindingEnabled()) return;
        try {
            // v352：没有新设备、也没有「归属映射刚变化」时，2 秒内不重复做全表纠正；
            // 真正的内容变更（新采到设备/种子/扫描完成）仍立即写盘，不受此限。
            if (!contentChanged && sRealDevsJson != null
                    && System.currentTimeMillis() - sLastCorrectMs < 2000) return;
            sLastCorrectMs = System.currentTimeMillis();
            boolean changed = contentChanged;
            for (java.util.Map.Entry<String, JSONObject> e : sRealDevsByDid.entrySet()) {
                JSONObject row = e.getValue();
                String did = e.getKey();
                String home = row.optString("homeId", "");
                // v350：did 名单（含 .sN 子设备回退主 did）现在能查到归属了。
                // 之前被 lastHomeId 误标成「共享」的子设备在这里纠正回来：
                // 用真实归属替换，并清掉 shared 标记，避免继续出现在「共享设备」分组。
                String viaDid = HomeScope.homeIdOfDevice(did);
                if (viaDid != null && !viaDid.isEmpty()) {
                    if (!viaDid.equals(home) || row.optBoolean("shared")) {
                        row.put("homeId", viaDid);
                        row.remove("shared");
                        changed = true;
                    }
                } else if (home == null || home.isEmpty()) {
                    // 仍无归属：稍后由 lastHomeId 兜底（真·共享设备）
                }
            }
            if (!changed && sRealDevsJson != null) return;
            JSONArray arr = new JSONArray();
            // 写盘时再过滤一遍：老清单里已采集到的 phone./miwear. 设备会被写掉。
            for (JSONObject row : sRealDevsByDid.values()) {
                if (isPersonalDevice(row.optString("did"), row.optString("model"))) continue;
                arr.put(row);
            }
            if (arr.length() == 0) return;
            String json = arr.toString();
            if (json.equals(sRealDevsJson)) return;
            if (ConfigChannel.writeRealDevs(context(), json)) {
                sRealDevsJson = json;
                Log.d("真实设备清单(跨家庭累积)已推给模块界面: " + arr.length() + " 台");
            }
        } catch (Throwable t) {
            Log.v("真实设备清单推送跳过: " + HookUtil.shortMsg(t));
        }
    }

    /** did→家庭 映射建立后调用：把已有真设备清单里缺 homeId 的补上。
     *  v349 起公开给 HomeAutoScanHook：自动扫全家庭后触发一次归属补全。*/
    static void refreshRealDevsFamily() {
        publishRealDevs(false);
    }

    /** 反射调无参 String 方法（如 getName/getModel），失败返回 null；不触发本模块的钩子。*/
    private static String callString(Object target, String method) {
        Object v = HookUtil.invokeQuiet(target, target.getClass(), method, new Class<?>[0]);
        return v == null ? null : String.valueOf(v);
    }

    static String strField(Object target, String name) {
        Object v = HookUtil.readFieldQuiet(target, name);
        return v == null ? null : String.valueOf(v);
    }

    public static MiotSpec specOf(SimDevice d) {
        // 运行期走 online 变体：本地没有就按型号去官方库取真的；绝不借用别的型号
        return SpecRepository.forModelOnline(context(), d.model);
    }

    /** 配置指纹：内容变了缓存就失效。*/
    public static int stamp(SimConfig cfg) {
        return (int) (cfg.updatedAt * 31 + cfg.devices.size() * 7 + (cfg.injectEnabled ? 1 : 0));
    }

    public static Context context() {
        return SimContextHolder.get();
    }

    /**
     * v353：绑定真实设备总开关（全局开关，默认关）。
     *
     * <p>真设备清单采集是一组高频旁路逻辑，挂在 {@code getDeviceByDid} / {@code getAllDids} /
     * {@code getId} 这些米家首页每帧都会调到的方法上。用户既然暂时不用转发，整条链路
     * 直接空转——这是「hook 米家后明显卡顿」的根治：不是把每条链优化得更快，而是
     * 在功能关闭时根本不进这些链。打开开关后行为与 v352 完全一致。
     */
    public static boolean bindingEnabled() {
        try {
            SimConfig cfg = ConfigRepository.current();
            return cfg != null && cfg.realDeviceBinding;
        } catch (Throwable t) {
            return false;
        }
    }
}
