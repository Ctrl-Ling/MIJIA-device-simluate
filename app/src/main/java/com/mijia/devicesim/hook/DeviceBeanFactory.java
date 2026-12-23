/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-04 01:09:20 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.os.Bundle;

import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.core.DeviceBeanMirror;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.IconStore;
import com.mijia.devicesim.core.MijiaIcons;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 用反射造米家自己的设备对象。两个产物：
 * <ul>
 *   <li>{@code com.xiaomi.smarthome.device.Device} —— 首页列表/自动化用；</li>
 *   <li>{@code com.xiaomi.smarthome.device.api.DeviceStat} —— 插件（控制面板进程）用。</li>
 * </ul>
 * 这两个类的字段在 11.9.705 里全是 public 且没混淆（见 docs/HOOKS.md 的字段表），
 * 所以直接写字段比调 setter 稳；字段在某版被改名时，{@link #setIfPresent} 会跳过而不是崩。
 *
 * pid（接入类型）是 Device 上的 static int 字段，运行期由米家赋值，绝不硬编码 —— 读不到就留 0，
 * 列表照样显示，只是类型图标不对。
 */
public final class DeviceBeanFactory {

    private DeviceBeanFactory() {
    }

    public static final String CL_DEVICE = "com.xiaomi.smarthome.device.Device";
    public static final String CL_DEVICE_STAT = "com.xiaomi.smarthome.device.api.DeviceStat";
    /** WiFi(miio) 设备走这个子类，isOnlineAdvance 等判断才会走 miio 分支。*/
    public static final String CL_MIIO_DEVICE_V2 = "com.xiaomi.smarthome.device.MiioDeviceV2";
    public static final String CL_BLE_DEVICE = "com.xiaomi.smarthome.device.BleDevice";

    private static Class<?> sDeviceClass;
    private static Class<?> sStatClass;
    private static Class<?> sMiioClass;
    private static Class<?> sBleClass;

    /** did -> 生成时的配置指纹；配置一改就重建，避免界面上改了名米家还显示旧的。*/
    private static final Map<String, Object> sDeviceCache = new LinkedHashMap<>();
    private static final Map<String, Integer> sDeviceStamp = new LinkedHashMap<>();
    private static final Map<String, Object> sStatCache = new LinkedHashMap<>();
    private static final Map<String, Integer> sStatStamp = new LinkedHashMap<>();

    public static void prepare(ClassLoader loader) {
        if (sDeviceClass != null) return;
        sDeviceClass = HookUtil.findClassQuiet(CL_DEVICE, loader);
        sStatClass = HookUtil.findClassQuiet(CL_DEVICE_STAT, loader);
        sMiioClass = HookUtil.findClassQuiet(CL_MIIO_DEVICE_V2, loader);
        sBleClass = HookUtil.findClassQuiet(CL_BLE_DEVICE, loader);
        Log.d("Bean 类就绪: Device=" + (sDeviceClass != null) + " DeviceStat=" + (sStatClass != null)
                + " MiioV2=" + (sMiioClass != null) + " Ble=" + (sBleClass != null));
    }

    public static boolean ready() {
        return sDeviceClass != null;
    }

    public static void clearCache() {
        synchronized (sDeviceCache) {
            sDeviceCache.clear();
            sDeviceStamp.clear();
            sStatCache.clear();
            sStatStamp.clear();
        }
    }

    /**
     * 不带 spec 的重载：spec 只在「缓存未命中、真要造对象」时才去取。
     *
     * <p>以前调用方写的是 {@code deviceFor(ctx, d, specOf(d), stamp)} —— Java 先算实参再进方法，
     * 于是缓存命中也白跑一次 spec 查找：命中时是纯浪费，未命中时是「跨进程查 Provider + 读 asset」，
     * 而设备列表 getter 每帧都会走到这里。
     */
    public static Object deviceFor(Context ctx, SimDevice cfg, int configStamp) {
        return deviceFor(ctx, cfg, null, configStamp);
    }

    public static Object deviceStatFor(Context ctx, SimDevice cfg, int configStamp) {
        return deviceStatFor(ctx, cfg, null, configStamp);
    }

    /** 一个 did 一台假设备对应的 Device 对象（同一次配置里必须复用同一实例，米家按引用比较）。*/
    public static Object deviceFor(Context ctx, SimDevice cfg, MiotSpec spec, int configStamp) {
        if (cfg == null || sDeviceClass == null) return null;
        synchronized (sDeviceCache) {
            Integer stamp = sDeviceStamp.get(cfg.did);
            Object cached = sDeviceCache.get(cfg.did);
            if (cached != null && stamp != null && stamp == configStamp) {
                ensureIcon(cached, ctx, cfg);   // 首轮 assets 没就绪时，这里补上设备图（补过一次就不再进）
                return cached;
            }
            if (spec == null) spec = SpecRepository.forModelOnline(ctx, cfg.model);  // 只在真要造对象时取
            Object built = buildDevice(ctx, cfg, spec);
            if (built != null) {
                sDeviceCache.put(cfg.did, built);
                sDeviceStamp.put(cfg.did, configStamp);
            }
            return built;
        }
    }

    public static Object deviceStatFor(Context ctx, SimDevice cfg, MiotSpec spec, int configStamp) {
        if (cfg == null || sStatClass == null) return null;
        synchronized (sStatCache) {
            Integer stamp = sStatStamp.get(cfg.did);
            Object cached = sStatCache.get(cfg.did);
            if (cached != null && stamp != null && stamp == configStamp) {
                ensureIcon(cached, ctx, cfg);   // 首轮 assets 没就绪时，这里补上设备图（补过一次就不再进）
                return cached;
            }
            if (spec == null) spec = SpecRepository.forModelOnline(ctx, cfg.model);  // 只在真要造对象时取
            Object built = buildDeviceStat(ctx, cfg, spec);
            if (built != null) {
                sStatCache.put(cfg.did, built);
                sStatStamp.put(cfg.did, configStamp);
            }
            return built;
        }
    }

    /* ---------- 构造 ---------- */

    private static Object buildDevice(Context ctx, SimDevice cfg, MiotSpec spec) {
        Class<?> target = pickDeviceClass(cfg.type);
        Object bean = newInstance(target, cfg);
        if (bean == null) return null;
        fillCommonFields(ctx, bean, cfg, spec);
        return bean;
    }

    private static Object buildDeviceStat(Context ctx, SimDevice cfg, MiotSpec spec) {
        Object bean = newInstance(sStatClass, cfg);
        if (bean == null) return null;
        fillCommonFields(ctx, bean, cfg, spec);
        return bean;
    }

    /**
     * WiFi 用 MiioDeviceV2、BLE 用 BleDevice，其余（Zigbee 子设备、网关）用基类 Device：
     * 子类型自带更严格的 isOnline 逻辑，挂错类型会让首页直接判离线。
     */
    private static Class<?> pickDeviceClass(String type) {
        if (Consts.TYPE_WIFI.equals(type) && sMiioClass != null) return sMiioClass;
        if ((Consts.TYPE_BLE.equals(type)) && sBleClass != null) return sBleClass;
        return sDeviceClass;
    }

    private static Object newInstance(Class<?> clazz, SimDevice cfg) {
        if (clazz == null) return null;
        // 优先 (String did, String model) 双参构造，米家两个 bean 都提供了
        try {
            Constructor<?> c = clazz.getConstructor(String.class, String.class);
            Object o = c.newInstance(cfg.did, cfg.model);
            if (o != null) return o;
        } catch (Throwable ignored) {
        }
        try {
            Constructor<?> c = clazz.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        } catch (Throwable t) {
            Log.w("无法实例化 " + clazz.getName() + ": " + HookUtil.shortMsg(t));
            return null;
        }
    }

    private static void fillCommonFields(Context ctx, Object bean, SimDevice cfg, MiotSpec spec) {
        setIfPresent(bean, "did", cfg.did);
        setIfPresent(bean, "model", cfg.model);
        setIfPresent(bean, "name", cfg.name == null || cfg.name.isEmpty() ? cfg.model : cfg.name);
        setIfPresent(bean, "token", cfg.token);
        setIfPresent(bean, "mac", cfg.mac);
        setIfPresent(bean, "isOnline", cfg.online);
        setIfPresent(bean, "isNew", false);
        setIfPresent(bean, "ownerId", currentUid(ctx));
        setIfPresent(bean, "userId", currentUid(ctx));
        setIfPresent(bean, "canAuth", true);
        setIfPresent(bean, "canUseNotBind", true);
        setIfPresent(bean, "isConnected", cfg.online);
        long now = System.currentTimeMillis();
        setIfPresent(bean, "lastOnline", now);
        setIfPresent(bean, "lastModified", now);
        setIfPresent(bean, "sort", cfg.sort);
        setIfPresent(bean, "hideMode", hideModeShow());
        setIfPresent(bean, "permitLevel", permitOwner());
        // v633：把「首页卡片大小」写进 comFlag 的第 6/11 位（与宿主 Device.getCardSize 同口径）。
        // 以前模块只把档位存自己配置、靠 hook 回值，宿主侧 comFlag 永远是 0，
        // 长按菜单的档位门控、以及任何没被 hook 覆盖的旧路径都还会当成中卡片。
        applyCardSizeFlag(bean, cfg.cardSize);

        if (Consts.TYPE_ZIGBEE_SUB.equals(cfg.type) || Consts.TYPE_BLE_MESH.equals(cfg.type)) {
            setIfPresent(bean, "parentId", cfg.parentDid);
            setIfPresent(bean, "parentModel", modelOfParent(ctx, cfg.parentDid));
            setIfPresent(bean, "meshId", cfg.parentDid);
        }
        if (spec != null) {
            setIfPresent(bean, "specUrn", spec.urn);
        }

        int pid = pidFor(bean.getClass(), cfg.type);
        if (pid != 0) setIfPresent(bean, "pid", pid);

        ensureIcon(bean, ctx, cfg);

        JSONObject propInfo = DeviceStateStore.propInfo(ctx, cfg, spec);
        setIfPresent(bean, "propInfo", propInfo);
        setIfPresent(bean, "mPropInfo", propInfo == null ? null : propInfo.toString());
        Bundle bundle = propBundle(ctx, cfg, spec);
        if (bundle != null) setIfPresent(bean, "property", bundle);

        // 标记位：CloudSyncGuard 和自动化侧都靠它认这台是假设备
        try {
            JSONObject extra = new JSONObject();
            extra.put(Consts.EXTRA_SIMULATED, 1);
            for (Map.Entry<String, String> e : cfg.extra.entrySet()) extra.put(e.getKey(), e.getValue());
            setIfPresent(bean, "extra", extra);
        } catch (Throwable t) {
            Log.v("extra 构造失败: " + t);
        }

        // v361：让 HA 回写能就地刷新首页卡片。DeviceBeanMirror 只持有弱引用，
        // 米家释放 Bean 后自动消失；登记失败不影响 Bean 本身。
        DeviceBeanMirror.register(cfg.did, bean);
    }

    private static Bundle propBundle(Context ctx, SimDevice cfg, MiotSpec spec) {
        try {
            Map<String, Object> snap = DeviceStateStore.snapshot(ctx, cfg, spec);
            if (snap.isEmpty()) return null;
            Bundle b = new Bundle();
            for (Map.Entry<String, Object> e : snap.entrySet()) {
                Object v = e.getValue();
                if (v == null) continue;
                if (v instanceof Boolean) b.putBoolean(e.getKey(), (Boolean) v);
                else if (v instanceof Integer) b.putInt(e.getKey(), (Integer) v);
                else if (v instanceof Number) b.putDouble(e.getKey(), ((Number) v).doubleValue());
                else b.putString(e.getKey(), String.valueOf(v));
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** comFlag 里的卡片档位位：bit6 = 大卡片，bit11 = 小卡片（601 字节码实测）。*/
    private static final int FLAG_MAX = 1 << 6;
    private static final int FLAG_MIN = 1 << 11;

    /**
     * v633：按模块配置的档位改写 bean 的 comFlag（0 中 / 1 小 / 2 大），其它位保持不变。
     *
     * <p>宿主 {@code Device.getCardSize()} 只读这两位，模块以前从不写它，所以宿主自己
     * 那条路径（长按菜单门控、旧版首页）一直看到中卡片。写字段失败只记一行，不影响注入。
     */
    private static void applyCardSizeFlag(Object bean, int cardSize) {
        if (bean == null) return;
        java.lang.reflect.Field f = HookUtil.findField(bean.getClass(), "comFlag");
        if (f == null) return;
        try {
            f.setAccessible(true);
            int cur = f.getInt(bean);
            int next = cur & ~(FLAG_MAX | FLAG_MIN);
            if (cardSize == 1) next |= FLAG_MIN;
            if (cardSize == 2) next |= FLAG_MAX;
            if (next != cur) f.setInt(bean, next);
        } catch (Throwable t) {
            Log.v("写 comFlag 跳过: " + HookUtil.shortMsg(t));
        }
    }

    private static void setIfPresent(Object bean, String field, Object value) {
        if (value == null) return;
        if (HookUtil.findField(bean.getClass(), field) == null) return;
        try {
            XposedFieldSetter.set(bean, field, value);
        } catch (Throwable t) {
            // 类型不匹配（比如 sort 换了 long）不影响主流程
            Log.v("字段写入跳过 " + field + ": " + HookUtil.shortMsg(t));
        }
    }

    /** 已经打过图日志的型号：列表滚动会反复取 bean，别每帧刷一行。*/
    private static final java.util.Set<String> sIconLogged = new java.util.HashSet<>();

    /**
     * 设备图：米家所有画设备图的界面（首页卡片、自动化「选择设备」页的网格）都从
     * {@code Device#getIcon()} 取图片 URL —— 内部先看 {@code devPicInfo.logo}，否则读
     * private 字段 {@code icon}（云端 device list 里那串 product-center 图片地址）；
     * 走 DeviceStat 的调用方则读 {@code deviceIconReal}。
     *
     * <p>假设备是我们反射造的 bean，这两个字段一直没人写，所以米家只能画自己的灰色
     * 占位图。这里按型号从米家自带的产品目录里取 {@code icon_real} 填上，形状与真设备
     * 一致（真设备的 devPicInfo 一般是 null，所以这里不写它，免得变成另一条分支）。
     */
    /**
     * 每个 did 只补一次图标：补过之后命中缓存就直接返回，不再做字段反射。
     *
     * <p>v577：原来是「did|型号」拼字符串进 Set —— 这张表在设备列表/卡片每次取 bean 时都要查一次，
     * 等于每次命中缓存都新分配一个字符串。改成 did → 型号 的映射表，查表零分配；
     * 型号变了（编辑页换型号）映射值不等，照样会重新补图。
     */
    private static final java.util.Map<String, String> sIconDone = new java.util.concurrent.ConcurrentHashMap<>();

    static void ensureIcon(Object bean, Context ctx, SimDevice cfg) {
        if (bean == null || cfg == null) return;
        String model = cfg.model == null ? "" : cfg.model;
        // v642：缓存键要多带一个 iconId —— 只比型号的话，同一型号下换了自定义图标不会重写字段，
        // 米家继续显示上一张图（机型没变、只有图变了，正是这一版新加的场景）。
        String iconId = cfg.iconId == null ? "" : cfg.iconId.trim();
        String key = model + "|" + iconId;
        if (cfg.did != null && key.equals(sIconDone.get(cfg.did))) return;
        try {
            // 自定义图标优先：走 Provider 的 content:// URL，由米家自己的图片加载器去取
            // （它带 content:// 处理器，不需要我们挂任何加载代码）。空 = 还是跟型号走。
            String url = iconId.isEmpty() ? MijiaIcons.iconFor(ctx, cfg.model) : IconStore.url(iconId);
            if (url == null) return;   // 目录还没就绪或这个型号没有图：不记标记，下次再试（只是一次查表）
            setIfPresent(bean, "icon", url);
            setIfPresent(bean, "deviceIconReal", url);
            if (cfg.did != null) sIconDone.put(cfg.did, key);
            synchronized (sIconLogged) {
                if (sIconLogged.add(key)) {
                    Log.d("设备图已补: " + model + (iconId.isEmpty() ? "" : "（自定义 " + iconId + "）")
                            + " → " + url);
                }
            }
        } catch (Throwable t) {
            Log.v("设备图字段写入跳过: " + HookUtil.shortMsg(t));
        }
    }

    /* ---------- 运行期常量读取 ---------- */

    /** Device 上的 PID_* 是 static int，米家自己赋值，这里读当前进程里的真值。*/
    static int pidFor(Class<?> deviceClass, String type) {
        String fieldName;
        switch (type) {
            case Consts.TYPE_BLE:
                fieldName = "PID_BLUETOOTH";
                break;
            case Consts.TYPE_BLE_MESH:
                fieldName = "PID_BLE_MESH";
                break;
            case Consts.TYPE_ZIGBEE_SUB:
                fieldName = "PID_SUBDEVICE";
                break;
            case Consts.TYPE_GATEWAY:
                fieldName = "PID_MIIO";
                break;
            case Consts.TYPE_WIFI:
            default:
                fieldName = "PID_MIIO";
                break;
        }
        Class<?> c = deviceClass != null ? deviceClass : sDeviceClass;
        while (c != null && c != Object.class) {
            Integer v = staticInt(c, fieldName);
            if (v != null) return v;
            c = c.getSuperclass();
        }
        // 11.10.623 起 Device 上不再声明 PID_*（实机 dex 里已经没有 PID_BLUETOOTH）。
        // pid 是 RN 插件页 `_miot.Device.type` 的唯一来源（sdk.bundle 里 type 读的就是 pid）：
        // 留 0 会被当成 WIFI_SINGLE_MODEL_DEVICE('0')，灯的 Mesh 面板直接跳过
        // _handleGatewayConnection，取数服务永不启动 → 灯页永远显示 JS 默认的关灯/1% 。
        // 所以读不到静态字段时按米家 DEVICE_TYPE 语义回退（值和 sdk.bundle 对得上）。
        int fallback = defaultPid(type);
        Log.v("读不到 " + fieldName + "，pid 回退 " + fallback);
        return fallback;
    }

    /** 米家 DEVICE_TYPE：0=WiFi 3=Zigbee 6=蓝牙 16=BLE Mesh。*/
    static int defaultPid(String type) {
        if (Consts.TYPE_BLE.equals(type)) return 6;
        if (Consts.TYPE_BLE_MESH.equals(type)) return 16;
        if (Consts.TYPE_ZIGBEE_SUB.equals(type)) return 3;
        return 0;
    }

    private static Integer staticInt(Class<?> c, String name) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(null);
            return v instanceof Number ? ((Number) v).intValue() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** HIDE_MODE_SHOW_MAIN_LIST：不写就是 0，某些版本 0 代表隐藏。*/
    private static int hideModeShow() {
        Integer v = staticInt(sDeviceClass, "HIDE_MODE_SHOW_MAIN_LIST");
        return v == null ? 0 : v;
    }

    /** PERMISSION_OWNER：没有归属权限的话自动化里选不到这台设备。*/
    private static int permitOwner() {
        Integer v = staticInt(sDeviceClass, "PERMISSION_OWNER");
        return v == null ? 1 : v;
    }

    private static String currentUid(Context ctx) {
        try {
            Object accountManager = Class.forName("com.xiaomi.smarthome.account.AccountManager")
                    .getMethod("getInstance")
                    .invoke(null);
            Object miId = accountManager.getClass().getMethod("getMiId").invoke(accountManager);
            if (miId != null) return String.valueOf(miId);
        } catch (Throwable ignored) {
        }
        // 拿不到就不写 ownerId，米家按当前登录用户补齐
        return null;
    }

    private static String modelOfParent(Context ctx, String parentDid) {
        if (parentDid == null || parentDid.isEmpty()) return "";
        SimConfig cfg = com.mijia.devicesim.core.ConfigRepository.current();
        SimDevice parent = cfg.findByDid(parentDid);
        return parent == null ? "" : parent.model;
    }
}
