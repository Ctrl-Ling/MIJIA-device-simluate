/*
 * HA bridge for MIJIA-device-simluate.
 * Drop-in addition: no changes to SimConfig / SimDevice / UI are required.
 * HA mapping lives in each simulated device's existing "extra" map, and the
 * HA endpoint/token live in /data/local/tmp/mijia_devicesim/ha.json.
 */
package com.mijia.devicesim.bridge;

import android.content.Context;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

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

    private HaBridge() {
    }

    private static final String TAG = "HaBridge";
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

    private static final AtomicLong SEQ = new AtomicLong();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "mijia-sim-ha-" + SEQ.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    private static volatile boolean sEnabled;
    private static volatile String sBaseUrl;
    private static volatile String sToken;
    private static volatile long sPollMs = 1500L;
    /** 配置指纹：app 配置优先，没配时才看 ha.json；变了才重载。*/
    private static volatile String sConfigSig = "";
    private static volatile long sLastPoll;
    private static volatile boolean sInited;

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
            sLastPoll = 0L;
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
        if (!ready()) return;
        reloadConfigIfChanged();
        if (!ready()) return;
        long now = System.currentTimeMillis();
        if (now - sLastPoll < sPollMs) return;
        sLastPoll = now;
        execute(new Runnable() {
            @Override
            public void run() {
                pollNow(ctx);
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

    /* ---------- HA -> Mi Home ---------- */

    private static void pollNow(Context ctx) {
        HttpURLConnection conn = null;
        try {
            conn = open("GET", "/api/states", null);
            int code = conn.getResponseCode();
            if (code != 200) {
                Log.w(TAG + " GET /api/states -> " + code);
                return;
            }
            String body = readAll(conn.getInputStream());
            JSONArray states = new JSONArray(body);
            java.util.Map<String, JSONObject> byId = new java.util.HashMap<>();
            for (int i = 0; i < states.length(); i++) {
                JSONObject one = states.optJSONObject(i);
                if (one == null) continue;
                String eid = one.optString("entity_id", "");
                if (!eid.isEmpty()) byId.put(eid, one);
            }
            SimConfig cfg = ConfigRepository.current();
            int changed = 0;
            for (SimDevice dev : cfg.enabledDevices()) {
                String eid = dev.extra == null ? null : dev.extra.get(K_ENTITY);
                if (eid == null || eid.trim().isEmpty()) continue;
                JSONObject state = byId.get(eid.trim());
                if (state == null) continue;
                Object value = valueFromState(state, dev.extra.get(K_ATTR));
                if (value == null) continue;
                String key = dev.extra.get(K_PROP);
                if (key == null || key.trim().isEmpty()) key = "2:1";
                DeviceStateStore.applyRemote(ctx, dev.did, key.trim(), value);
                changed++;
            }
            if (changed > 0) Log.v(TAG + " HA 状态回写 " + changed + " 项");
        } catch (Throwable t) {
            Log.e(TAG + " 拉取 HA 状态失败", t);
        } finally {
            close(conn);
        }
    }

    /** HA state → Mi Home prop value. Attribute override first, then state. */
    private static Object valueFromState(JSONObject state, String attr) {
        try {
            if (attr != null && !attr.trim().isEmpty()) {
                JSONObject attrs = state.optJSONObject("attributes");
                Object v = attrs == null ? null : attrs.opt(attr.trim());
                if (v != null && v != JSONObject.NULL) return coerceScalar(v);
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

    /** Called after HostApiPanelHook accepts setPropertyValue. */
    public static void onPropertyWritten(Context ctx, String did, int siid, int piid, Object value) {
        if (!ready()) return;
        reloadConfigIfChanged();
        if (!ready()) return;
        SimDevice dev = device(did);
        if (dev == null || dev.extra == null) return;
        final String eid = dev.extra.get(K_ENTITY);
        if (eid == null || eid.trim().isEmpty()) return;

        if (value instanceof Boolean) {
            String service = ((Boolean) value) ? dev.extra.get(K_ON) : dev.extra.get(K_OFF);
            if (service == null || service.trim().isEmpty()) {
                String domain = domainOf(eid);
                service = domain + (((Boolean) value) ? ".turn_on" : ".turn_off");
            }
            JSONObject payload = new JSONObject();
            try {
                payload.put("entity_id", eid.trim());
            } catch (Throwable ignored) {
                return;
            }
            postService(service.trim(), payload, ctx);
            return;
        }

        if (value instanceof Number) {
            String service = dev.extra.get(K_NUM_SERVICE);
            String attr = dev.extra.get(K_NUM_ATTR);
            if (service == null || service.trim().isEmpty() || attr == null || attr.trim().isEmpty()) {
                Log.v(TAG + " 数值属性未配置 haNumService/haNumAttr，跳过 " + did);
                return;
            }
            JSONObject payload = new JSONObject();
            try {
                payload.put("entity_id", eid.trim());
                payload.put(attr.trim(), value);
            } catch (Throwable ignored) {
                return;
            }
            postService(service.trim(), payload, ctx);
        }
    }

    /** Called after HostApiPanelHook accepts doAction. */
    public static void onAction(Context ctx, String did, int siid, int aiid) {
        if (!ready()) return;
        reloadConfigIfChanged();
        if (!ready()) return;
        SimDevice dev = device(did);
        if (dev == null || dev.extra == null) return;
        String eid = dev.extra.get(K_ENTITY);
        if (eid == null || eid.trim().isEmpty()) return;
        String service = dev.extra.get(K_ACTION_SERVICE);
        if (service == null || service.trim().isEmpty()) service = dev.extra.get(K_ON);
        if (service == null || service.trim().isEmpty()) {
            service = domainOf(eid) + ".turn_on";
        }
        JSONObject payload = new JSONObject();
        try {
            payload.put("entity_id", eid.trim());
            String extra = dev.extra.get(K_ACTION_PAYLOAD);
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
        postService(service.trim(), payload, ctx);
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

    private static void postService(final String service, final JSONObject payload, final Context ctx) {
        execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    conn = open("POST", "/api/services/" + service, payload.toString());
                    int code = conn.getResponseCode();
                    if (code >= 200 && code < 300) {
                        Log.v(TAG + " HA 命令已下发 " + service + " " + payload);
                        sLastPoll = 0L;
                        pollNow(ctx);
                    } else {
                        Log.w(TAG + " HA 命令失败 " + service + " -> " + code);
                    }
                } catch (Throwable t) {
                    Log.e(TAG + " HA 命令异常 " + service, t);
                } finally {
                    close(conn);
                }
            }
        });
    }

    /* ---------- tiny HTTP helper ---------- */

    private static HttpURLConnection open(String method, String path, String body) throws Exception {
        URL url = new URL(sBaseUrl + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(2000);
        c.setReadTimeout(2500);
        c.setUseCaches(false);
        c.setDoInput(true);
        c.setRequestProperty("Authorization", "Bearer " + sToken);
        c.setRequestProperty("Accept", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream os = c.getOutputStream();
            try {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            } finally {
                os.close();
            }
        }
        return c;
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
