package com.mijia.devicesim.bridge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HaHttp;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 把假设备的数值属性「上报」成 HA 实体（{@code POST /api/states/<entity_id>}）。
 *
 * <p>v503 新增。在此之前模块对 HA 是单向的：{@code GET /api/states} 拉状态回写米家、
 * {@code POST /api/services} 把米家动作变成 HA 服务调用，**没有任何回写状态的通道**。
 * 于是米家这边模拟出来的温度、湿度、功率只存在于米家 App，HA 侧完全看不见 ——
 * 假设备只能被控制，不能被统计，也进不了能源面板。
 *
 * <p>几条硬约束：
 * <ul>
 *   <li>只报「有物理单位的数值属性 + 电池电量」，不报开关与枚举档位：
 *       布尔与枚举在 HA 里应当由映射规则（switch/select）表达，混进来只会多出一堆语义不明的实体；</li>
 *   <li>实体名统一 {@code sensor.mijia_sim_<did>_<siid>_<piid>}，前缀可在 HA 里一眼认出、方便清理；</li>
 *   <li>写入路径里只做一次 {@code Map.put} 并入队，HTTP 在单线程 worker 上串行发，
 *       合并窗口 1.2 秒、同实体最小间隔 2 秒 —— 米家主线程绝不能被网络阻塞；</li>
 *   <li>默认关闭。打开等于往用户的 HA 里写实体，必须由用户显式选择。</li>
 * </ul>
 */
public final class HaPublish {

    private static final String TAG = "HaPublish";

    /** 实体名前缀：{@code sensor.mijia_sim_} + did + 属性号。*/
    public static final String ENTITY_PREFIX = "sensor.mijia_sim_";

    /** 同一批写入的合并窗口：连续点按只发最后一次。*/
    private static final long MERGE_MS = 1200L;
    /** 同一实体的最小推送间隔，防止高频属性把 HA 打满。*/
    private static final long MIN_GAP_MS = 2000L;
    /** 失败日志 30 秒一条，够诊断又不刷屏。*/
    private static final long FAIL_LOG_GAP_MS = 30000L;

    private static final Map<String, Object> sPending = new ConcurrentHashMap<>();
    private static final Map<String, Long> sLastPush = new ConcurrentHashMap<>();
    private static final AtomicBoolean sScheduled = new AtomicBoolean(false);
    /**
     * 懒加载：纯 JVM 单测里 {@code Looper.getMainLooper()} 返回 null，
     * 静态初始化直接 new Handler 会让整个类 ExceptionInInitializerError，
     * 连带把只做字符串运算的纯函数也拖下水。
     */
    private static Handler sHandler;

    private static Handler handler() {
        if (sHandler == null) sHandler = new Handler(Looper.getMainLooper());
        return sHandler;
    }
    private static final ExecutorService sPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "HaPublish");
        t.setDaemon(true);
        return t;
    });

    private static final Map<String, Meta> sMeta = new ConcurrentHashMap<>();
    /** 上次成功推送的值：值没变就不重推，免得 HA 历史被同一条平线刷满。*/
    private static final Map<String, Object> sLastValue = new ConcurrentHashMap<>();
    /** 本模块写过哪些实体（进程内 + 文件），删设备后也能清干净。*/
    private static final Map<String, Boolean> sRemembered = new ConcurrentHashMap<>();
    private static final String IDS_FILE = "ha_published.txt";

    /** 全量推送一次最多写多少实体：200 台设备 × 多属性可能几 k 条，串行发要跑好几分钟。*/
    private static final int PUSH_ALL_MAX = 800;

    private static volatile long sLastFailMs;
    private static volatile String sLastFail = "";

    private HaPublish() {
    }

    /** 开关状态：要 HA 已启用、且用户显式打开了上报。 */
    public static boolean enabled() {
        SimConfig cfg = ConfigRepository.current();
        return cfg != null && cfg.haEnabled && cfg.haPublish;
    }

    /**
     * 状态机写入后调用（米家主线程）。
     *
     * <p>这里只判断、只入队，不做任何网络与反射 —— 它挂在每一次属性写入上，
     * 开销必须是常数级的。
     */
    public static void offer(Context ctx, String did, int siid, int piid, Object value) {
        if (did == null || value == null) return;
        if (!(value instanceof Number)) return;      // 只报数值；布尔/枚举交给映射规则
        if (!enabled()) return;
        sPending.put(entityId(did, siid, piid), value);
        scheduleFlush();
    }

    private static void scheduleFlush() {
        if (!sScheduled.compareAndSet(false, true)) return;
        handler().postDelayed(() -> {
            sScheduled.set(false);
            flush();
        }, MERGE_MS);
    }

    /** 后台线程串行推送；HA 没配好、实体对应属性已失效时静默跳过。 */
    private static void flush() {
        if (sPending.isEmpty()) return;
        List<Map.Entry<String, Object>> batch = new ArrayList<>(sPending.entrySet());
        sPending.clear();
        sPool.execute(() -> {
            Context ctx = ConfigRepository.context();
            SimConfig cfg = ConfigRepository.current();
            if (ctx == null || cfg == null || !cfg.haEnabled || !cfg.haPublish) return;
            String base = cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
            String token = cfg.haToken == null ? "" : cfg.haToken.trim();
            if (base.isEmpty() || token.isEmpty()) return;

            long now = System.currentTimeMillis();
            for (Map.Entry<String, Object> en : batch) {
                String entityId = en.getKey();
                Object value = en.getValue();
                Long last = sLastPush.get(entityId);
                if (last != null && now - last < MIN_GAP_MS) continue;
                Object prev = sLastValue.get(entityId);
                if (prev != null && prev.equals(value)) continue;   // 值没变，HA 那边不变
                sLastPush.put(entityId, now);
                push(ctx, base, token, entityId, value);
            }
        });
    }

    private static void push(Context ctx, String base, String token, String entityId, Object value) {
        JSONObject body = new JSONObject();
        try {
            body.put("state", String.valueOf(value));
            JSONObject attrs = new JSONObject();
            Meta meta = metaOf(ctx, entityId);
            attrs.put("friendly_name", meta.name);
            if (!meta.unit.isEmpty()) attrs.put("unit_of_measurement", meta.unit);
            if (!meta.deviceClass.isEmpty()) {
                attrs.put("device_class", meta.deviceClass);
                attrs.put("state_class", stateClassOf(meta.deviceClass));
            }
            body.put("attributes", attrs);
        } catch (Throwable t) {
            return;
        }
        HttpURLConnection c = null;
        try {
            c = HaHttp.open(base, token, "POST", "/api/states/" + entityId, body.toString());
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                fail("上报 " + entityId + " HTTP " + code);
                return;
            }
            sLastValue.put(entityId, value);
            remember(ctx, entityId);
        } catch (Throwable t) {
            fail("上报 " + entityId + " 失败: " + t.getClass().getSimpleName());
        } finally {
            HaHttp.close(c);
        }
    }

    private static void fail(String msg) {
        long now = System.currentTimeMillis();
        if (now - sLastFailMs < FAIL_LOG_GAP_MS && msg.equals(sLastFail)) return;
        sLastFailMs = now;
        sLastFail = msg;
        Log.w(TAG + " " + msg);
    }

    /**
     * 把所有启用设备的可上报属性当前值推一遍。
     *
     * <p>为什么需要：打开开关那一刻 HA 里还是空的，而不少属性（温度、湿度、功率）只在变化时才写，
     * 用户会以为功能没生效。另外 {@code ConfigRepository} 在米家进程里是「读一次不再重读」，
     * 开关改完米家那边要重启作用域才看到——这里在主进程直接推，绕开这段延迟。
     *
     * <p>强制推送：不受 2 秒最小间隔与「值没变」限制（首次本来就没有历史值）。
     */
    public static void pushAll(Context ctx) {
        SimConfig cfg = ConfigRepository.current();
        if (ctx == null || cfg == null) return;
        if (!cfg.haEnabled || !cfg.haPublish) return;
        String base = cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
        String token = cfg.haToken == null ? "" : cfg.haToken.trim();
        if (base.isEmpty() || token.isEmpty()) return;
        sPool.execute(() -> {
            int sent = 0;
            int skipped = 0;
            long now = System.currentTimeMillis();
            for (SimDevice d : cfg.enabledDevices()) {
                MiotSpec spec = SpecRepository.forModelOnline(ctx, d.model);
                if (spec == null) continue;
                Map<String, Object> snap;
                try {
                    snap = DeviceStateStore.snapshot(ctx, d, spec);
                } catch (Throwable t) {
                    continue;
                }
                for (MiotSpec.Prop p : spec.allProps()) {
                    if (!publishable(p)) continue;
                    Object v = snap.get(p.key());
                    if (!(v instanceof Number)) continue;
                    if (sent >= PUSH_ALL_MAX) {
                        skipped++;
                        continue;
                    }
                    String id = entityId(d.did, p.siid, p.iid);
                    sLastPush.put(id, now);
                    push(ctx, base, token, id, v);
                    sent++;
                }
            }
            Log.d(TAG + " 全量推送 " + sent + " 个实体"
                    + (skipped > 0 ? "，超上限跳过 " + skipped + " 个" : ""));
        });
    }

    /** 记下「这个实体是我写的」，清理时连配置里已删掉的设备也能一并删。*/
    private static void remember(Context ctx, String entityId) {
        // 本进程已记过就不再写盘；put 返回旧值即「首次」
        if (sRemembered.put(entityId, Boolean.TRUE) != null) return;
        try {
            File f = new File(ctx.getFilesDir(), IDS_FILE);
            if (f.length() > 512L * 1024) return;   // 极端膨胀就不再追加
            FileOutputStream out = new FileOutputStream(f, true);
            out.write((entityId + "\n").getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Throwable ignored) {
        }
    }

    /** 读回历史清单：一行一个 id，非法行与重复行丢掉。*/
    private static List<String> rememberedIds(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            File f = new File(ctx.getFilesDir(), IDS_FILE);
            if (!f.isFile()) return out;
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
            String line;
            HashSet<String> seen = new HashSet<>();
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (!line.startsWith(ENTITY_PREFIX)) continue;
                if (seen.add(line)) out.add(line);
            }
            r.close();
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 删除本模块创建过的实体：按当前配置里每台启用设备的数值属性反推实体名。*/
    public static void clearAll(Context ctx) {
        SimConfig cfg = ConfigRepository.current();
        if (ctx == null || cfg == null) return;
        String base = cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
        String token = cfg.haToken == null ? "" : cfg.haToken.trim();
        if (base.isEmpty() || token.isEmpty()) return;
        List<String> ids = new ArrayList<>();
        for (String id : rememberedIds(ctx)) ids.add(id);   // 已删设备留下的实体
        HashSet<String> seen = new HashSet<>(ids);
        for (SimDevice d : cfg.enabledDevices()) {
            MiotSpec spec = SpecRepository.forModelOnline(ctx, d.model);
            if (spec == null) continue;
            for (MiotSpec.Prop p : spec.allProps()) {
                if (!publishable(p)) continue;
                String id = entityId(d.did, p.siid, p.iid);
                if (seen.add(id)) ids.add(id);
            }
        }
        sMeta.clear();
        sLastValue.clear();
        sLastPush.clear();
        sPool.execute(() -> {
            int gone = 0;
            for (String id : ids) {
                if (delete(base, token, id)) gone++;
            }
            Log.d(TAG + " 已清除 " + gone + "/" + ids.size() + " 个上报实体");
            sRemembered.clear();
            try {
                File f = new File(ctx.getFilesDir(), IDS_FILE);
                if (f.isFile() && !f.delete()) f.deleteOnExit();
            } catch (Throwable ignored) {
            }
        });
    }

    private static boolean delete(String base, String token, String entityId) {
        HttpURLConnection c = null;
        try {
            c = HaHttp.open(base, token, "DELETE", "/api/states/" + entityId, null);
            int code = c.getResponseCode();
            return code == 200 || code == 204 || code == 404;   // 404 = 本来就没有，也算清掉
        } catch (Throwable t) {
            return false;
        } finally {
            HaHttp.close(c);
        }
    }

    /* ---------- 纯函数（可测试） ---------- */

    /** 实体 id：{@code sensor.mijia_sim_<did>_<siid>_<piid>}，did 里的非常规字符折成下划线。*/
    public static String entityId(String did, int siid, int piid) {
        String safe = did == null ? "" : did.replaceAll("[^A-Za-z0-9_]", "_");
        if (safe.length() > 40) safe = safe.substring(0, 40);
        return ENTITY_PREFIX + safe + "_" + siid + "_" + piid;
    }

    /** 只报有物理单位的数值属性与电池电量；开关、模式、档位一律不上报。*/
    static boolean publishable(MiotSpec.Prop p) {
        if (p == null) return false;
        String unit = p.unit == null ? "" : p.unit.trim();
        if (!unit.isEmpty()) return !p.hasValueList();   // 带单位但值是枚举（如风速 0-7 档）不报
        return slugOf(p).contains("battery");
    }

    static String deviceClassOf(String unit, String slug) {
        String u = unit == null ? "" : unit.trim().toLowerCase(Locale.ROOT);
        String s = slug == null ? "" : slug.toLowerCase(Locale.ROOT);
        if (s.contains("battery")) return "battery";
        if (u.contains("celsius") || u.equals("℃") || u.equals("°c")) return "temperature";
        if (u.equals("%")) return s.contains("humidity") ? "humidity" : "";
        if (u.equals("w") || u.equals("watt") || u.equals("kw") || u.contains("watt")) return "power";
        if (u.equals("kwh") || u.contains("kw·h") || u.equals("wh")) return "energy";
        if (u.equals("v") || u.equals("volt")) return "voltage";
        if (u.contains("μg/m3") || u.contains("ug/m3") || u.contains("µg/m³")) return "pm25";
        if (s.contains("co2") || s.contains("carbon-dioxide")) return "carbon_dioxide";
        return "";
    }

    static String stateClassOf(String deviceClass) {
        return "energy".equals(deviceClass) ? "total_increasing" : "measurement";
    }

    private static String slugOf(MiotSpec.Prop p) {
        String t = p.type == null ? "" : p.type;
        String[] parts = t.split(":");
        return parts.length >= 4 ? parts[3].toLowerCase(Locale.ROOT) : "";
    }

    /** 一次推送需要的三个展示字段：实体名、单位、device_class。*/
    private static final class Meta {
        String name = "";
        String unit = "";
        String deviceClass = "";
    }

    /**
     * 从实体 id 反查设备与属性，拼出 friendly_name / 单位 / device_class。
     *
     * <p>entity id 里带了 siid/piid，但设备 did 可能被截断过，所以这里按「同一台设备」
     * 的全量属性重新枚举一遍来对齐，找不到就退回不带单位的裸实体（仍然能看状态值）。
     */
    private static Meta metaOf(Context ctx, String entityId) {
        Meta cached = sMeta.get(entityId);
        if (cached != null) return cached;
        Meta m = new Meta();
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null) return m;
        for (SimDevice d : cfg.enabledDevices()) {
            MiotSpec spec = SpecRepository.forModelOnline(ctx, d.model);
            if (spec == null) continue;
            for (MiotSpec.Prop p : spec.allProps()) {
                if (!publishable(p)) continue;
                if (!entityId.equals(entityId(d.did, p.siid, p.iid))) continue;
                String title = p.comment == null || p.comment.trim().isEmpty()
                        ? (p.description == null ? p.key() : p.description.trim()) : p.comment.trim();
                String dev = d.name == null || d.name.trim().isEmpty() ? d.did : d.name.trim();
                m.name = dev + " " + title;
                m.unit = p.unit == null ? "" : p.unit.trim();
                m.deviceClass = deviceClassOf(m.unit, slugOf(p));
                if (m.name.isEmpty()) m.name = entityId;
                if (sMeta.size() < 4096) sMeta.put(entityId, m);   // 防极端情况下无限增长
                return m;
            }
        }
        return m;
    }
}
