/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-29 10:22:00 +08:00
 */
package com.mijia.devicesim.voice;

import android.content.Context;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 语音文本 -> HA REST。完全独立于 HaBridge（后者绑在米家进程的 config 上），
 * 自己读 HA 连接配置（同样兼容 app 配置与 ha.json 兜底），自己发 POST。
 *
 * 路径规则复用踩过坑的结论：/api/services/&lt;domain&gt;/&lt;service&gt;，点号要换斜杠。
 */
public final class VoiceBridge {

    private VoiceBridge() {
    }

    private static final String TAG = "VoiceBridge";
    private static final String OP_VOICE = "VOICE";
    private static final String HA_FILE = "/data/local/tmp/mijia_devicesim/ha.json";

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(new ThreadFactory() {
        private final AtomicLong n = new AtomicLong();
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "voice-ha-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    private static volatile String sConfigSig = "";
    private static volatile String sBaseUrl = "";
    private static volatile String sToken = "";

    /**
     * 读 HA 配置。关键修复：小爱进程里 root 的 config.json 往往不存在
     * （HA 地址是在模块界面里配的、只写进了 Provider），旧版只读 root+ha.json
     * 导致明明界面显示「已配置」、语音却报「未配置 HA」。
     * 这里改用和 VoiceRuleStore 一致的三级兜底：root → Provider → 本进程镜像，
     * 再退到手动 push 的 ha.json。任何一级读到就落到镜像，冷启动也能用。
     */
    private static void reloadIfChanged(Context ctx) {
        try {
            String sig = "none";
            String url = null;
            String token = "";
            boolean enabled = false;

            ConfigChannel.Payload p = ctx == null ? null : ConfigChannel.readConfigWithSource(ctx);
            if (p != null && p.json != null) {
                JSONObject c = new JSONObject(p.json);
                url = c.optString("haBaseUrl", "");
                token = c.optString("haToken", "");
                enabled = c.optBoolean("haEnabled", false)
                        && url != null && !url.trim().isEmpty();
                sig = "cfg|" + p.source + "|" + url + "|" + token;
                // 小爱进程的 config 镜像从没被写过（旧版不读 config）。
                // 这次从 Provider/root 读到就落一份到本进程镜像，冷启动 Provider
                // 被 MIUI 摁住时也能读到 HA 配置，和 VoiceRuleStore 的策略一致。
                if (!Consts.SOURCE_MIRROR.equals(p.source)) {
                    ConfigChannel.mirrorWrite(ctx, Consts.MIRROR_CONFIG, p.json);
                }
            }
            if (!enabled) {
                File f = new File(HA_FILE);
                if (f.exists()) {
                    JSONObject o = new JSONObject(readAll(f));
                    url = o.optString("baseUrl", "");
                    token = o.optString("token", "");
                    enabled = url != null && !url.trim().isEmpty();
                    sig = "file|" + url + "|" + token;
                }
            }
            if (!sig.equals(sConfigSig)) {
                sConfigSig = sig;
                sBaseUrl = enabled ? trim(url) : "";
                sToken = token == null ? "" : token;
                Log.v(TAG + " HA 配置载入 base=" + sBaseUrl + " enabled=" + enabled);
            }
        } catch (Throwable t) {
            Log.w(TAG + " HA 配置载入失败: " + t);
            sBaseUrl = "";
        }
    }

    private static String trim(String s) {
        String v = s == null ? "" : s.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private static String servicePath(String service) {
        String s = service == null ? "" : service.trim();
        if (s.contains("/")) return s;
        int dot = s.indexOf('.');
        if (dot > 0) s = s.substring(0, dot) + "/" + s.substring(dot + 1);
        return s;
    }

    /** 命中口令后调用；同步返回是否成功发起（真正的 HTTP 在线程池里）。*/
    public static boolean fire(final Context ctx, final VoiceRuleStore.Rule rule, final String phrase) {
        if (rule == null || !rule.valid()) return false;
        reloadIfChanged(ctx);
        if (sBaseUrl.isEmpty()) {
            Log.w(TAG + " 未配置 HA 连接，忽略语音指令");
            record(ctx, phrase, "未配置 HA", "voice-no-ha");
            return false;
        }
        final JSONObject payload = new JSONObject();
        try {
            payload.put("entity_id", rule.entityId.trim());
            if (rule.payload != null) {
                Iterator<String> it = rule.payload.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    payload.put(k, rule.payload.opt(k));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG + " payload 组装失败: " + t);
        }
        return fireRaw(ctx, rule.service, rule.entityId, payload, phrase);
    }

    /**
     * 不依赖语音规则对象的下发入口（延时任务到点执行用）。
     * 与 {@link #fire} 走同一套 HA 配置、服务路径转换和诊断流水。
     */
    public static boolean fireRaw(final Context ctx, final String service, final String entityId,
                                  final JSONObject payload, final String phrase) {
        if (service == null || service.trim().isEmpty()
                || entityId == null || entityId.trim().isEmpty()) return false;
        reloadIfChanged(ctx);
        if (sBaseUrl.isEmpty()) {
            Log.w(TAG + " 未配置 HA 连接，忽略延时指令");
            record(ctx, phrase, "未配置 HA", "voice-delay-no-ha");
            return false;
        }
        final JSONObject body = payload == null ? new JSONObject() : payload;
        try {
            body.put("entity_id", entityId.trim());
        } catch (Throwable ignored) {
        }
        final String path = "/api/services/" + servicePath(service);
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                String outcome = "未执行";
                long t0 = System.currentTimeMillis();
                try {
                    conn = open("POST", path, body.toString());
                    int code = conn.getResponseCode();
                    outcome = "HTTP " + code;
                    if (code >= 200 && code < 300) {
                        Log.v(TAG + " 语音已下发 " + phrase + " -> " + path + " " + body);
                    } else {
                        Log.w(TAG + " 语音下发失败 " + path + " -> " + code);
                    }
                } catch (Throwable t) {
                    outcome = "异常 " + brief(t);
                    Log.e(TAG + " 语音下发异常 " + path, t);
                } finally {
                    close(conn);
                    record(ctx, phrase, outcome, path);
                }
            }
        });
        return true;
    }

    private static void record(Context ctx, String phrase, String outcome, String note) {
        try {
            CallLog.record(ctx, OP_VOICE, null, "voice", phrase, phrase, outcome, 0L, note);
        } catch (Throwable ignored) {
        }
    }

    private static String brief(Throwable t) {
        String s = String.valueOf(t);
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    private static HttpURLConnection open(String method, String path, String body) throws Exception {
        URL url = new URL(sBaseUrl + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(2000);
        c.setReadTimeout(2500);
        c.setUseCaches(false);
        c.setDoInput(true);
        c.setDoOutput(true);
        c.setRequestProperty("Authorization", "Bearer " + sToken);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Accept", "application/json");
        java.io.OutputStream os = c.getOutputStream();
        try {
            os.write(body.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } finally {
            try { os.close(); } catch (Throwable ignored) {}
        }
        return c;
    }

    private static void close(HttpURLConnection c) {
        if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
    }

    private static String readAll(File f) {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(64, f.length()));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }
}
