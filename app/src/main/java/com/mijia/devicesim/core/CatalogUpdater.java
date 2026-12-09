/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 11:03:16 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * v428：设备库在线更新（保留离线可用）。
 *
 * <p>机内始终有一份兜底目录：APK 里打包的 {@code assets/catalog/catalog.bin}。
 * 用户点了「更新设备库」才去仓库取最新的一份，校验（gzip 可解 + JSON 合法 + ts 更新）
 * 通过后写进 {@code files/catalog-synced.bin}，和「同步米家目录」共用同一个快照通道。
 * 所以没网、下载失败、文件损坏，都只是这次更新失败，型号库照旧能用。
 *
 * <p>下载走 HTTPS，手动跟随最多 5 次 302（raw.githubusercontent 会跳到 media 域名，
 * HttpURLConnection 默认不跟）。
 */
public final class CatalogUpdater {

    /** 默认取 fork 的 main 分支资产；换了仓库只改这一行。*/
    public static final String DEFAULT_URL =
            "https://raw.githubusercontent.com/Ctrl-Ling/MIJIA-device-simluate/main/app/src/main/assets/catalog/catalog.bin";

    private static final int MAX_REDIRECT = 5;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 45000;

    /** 更新结果：ok=false 时 message 是给人看的原因，catalog 为 null。*/
    public static final class Result {
        public final boolean ok;
        public final String message;
        public final int models;
        public final long ts;
        public final DeviceCatalog catalog;

        Result(boolean ok, String message, int models, long ts, DeviceCatalog catalog) {
            this.ok = ok;
            this.message = message;
            this.models = models;
            this.ts = ts;
            this.catalog = catalog;
        }
    }

    private CatalogUpdater() {
    }

    /** 用户可在设备库页把更新源指到自己的镜像，存偏好即可，不必重编 APK。*/
    private static final String PREF = "catalog_updater";
    private static final String KEY_URL = "source_url";

    public static String sourceUrl(Context ctx) {
        try {
            String v = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getString(KEY_URL, "");
            if (v != null && v.trim().length() > 0) return v.trim();
        } catch (Throwable ignored) {
        }
        return DEFAULT_URL;
    }

    /** 传空串 = 恢复默认源。*/
    public static void setSourceUrl(Context ctx, String url) {
        String v = url == null ? "" : url.trim();
        if (!v.isEmpty() && !v.startsWith("https://") && !v.startsWith("http://")) {
            throw new IllegalArgumentException("更新源要以 http:// 或 https:// 开头");
        }
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY_URL, v).apply();
    }

    private static final String KEY_ORIGIN = "last_origin";

    /** 当前目录是哪儿来的（内置 / 米家同步 / 仓库），只用于界面上一句话交代，不影响逻辑。*/
    public static void setLastOrigin(Context ctx, String origin) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putString(KEY_ORIGIN, origin == null ? "" : origin).apply();
        } catch (Throwable t) {
            // v452：写 prefs 静默失败＝界面上那句「目录来自哪儿」永远不更新，至少留条日志
            Log.w("记录目录来源失败：" + t);
        }
    }

    public static String lastOrigin(Context ctx) {
        try {
            String v = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getString(KEY_ORIGIN, "");
            if (v != null && v.length() > 0) return v;
        } catch (Throwable ignored) {
        }
        return DeviceCatalog.hasSyncedCache(ctx) ? "米家同步" : "内置";
    }

    public static boolean isDefaultSource(Context ctx) {
        return DEFAULT_URL.equals(sourceUrl(ctx));
    }

    /** 阻塞方法，调用方必须在后台线程跑。*/
    public static Result update(Context ctx) {
        return update(ctx, sourceUrl(ctx));
    }

    public static Result update(Context ctx, String url) {
        return update(ctx, url, true);
    }

    /**
     * @param requireNewer true = 远端 ts 不比本机大就不安装（只在后台自动检查时用）
     */
    public static Result update(Context ctx, String url, boolean requireNewer) {
        HttpURLConnection conn = null;
        File tmp = new File(ctx.getFilesDir(), DeviceCatalog.CACHE_FILE + ".download");
        try {
            conn = open(url);
            int code = conn.getResponseCode();
            if (code != 200) {
                return new Result(false, "仓库返回 HTTP " + code, 0, 0, null);
            }
            long len = conn.getContentLength();
            if (len > 40L * 1024 * 1024) {
                return new Result(false, "文件异常（" + len + " 字节），拒绝安装", 0, 0, null);
            }
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                    if (total > 40L * 1024 * 1024) {
                        tmp.delete();
                        return new Result(false, "下载超过 40MB，已中止", 0, 0, null);
                    }
                }
            }
            // 先读 ts 做比较，再决定要不要装
            long remoteTs = peekTs(tmp);
            DeviceCatalog cur = DeviceCatalog.cached();
            long localTs = cur == null ? 0L : cur.stamp();
            if (requireNewer && remoteTs > 0 && remoteTs <= localTs) {
                tmp.delete();
                return new Result(false, "已经是最新（" + DeviceCatalog.cached().size() + " 个型号）",
                        0, localTs, null);
            }
            DeviceCatalog.InstallResult r;
            try (InputStream in = new java.io.FileInputStream(tmp)) {
                r = DeviceCatalog.installFromGz(ctx, in);
            }
            tmp.delete();
            return new Result(true, "设备库已更新到 " + r.ts + "（" + r.models + " 个型号）",
                    r.models, r.ts, r.catalog);
        } catch (Throwable t) {
            tmp.delete();
            String m = t.getMessage();
            if (m == null || m.trim().isEmpty()) m = t.getClass().getSimpleName();
            return new Result(false, "更新失败：" + m, 0, 0, null);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * 试一下这个地址能不能出设备库：只拉前 64KB 解个数据时间戳，不安装。
     * 换源时先验一遍，地址写错当场就知道，不用等一整轮下载失败。
     */
    public static Result probe(Context ctx, String url) {
        HttpURLConnection conn = null;
        File tmp = new File(ctx.getFilesDir(), "catalog.probe");
        try {
            conn = open(url);
            int code = conn.getResponseCode();
            if (code != 200) {
                return new Result(false, "这个地址返回 HTTP " + code, 0, 0, null);
            }
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[4096];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                    if (total >= 64L * 1024) break; // 只要头部够解出 ts
                }
            }
            long ts = peekTs(tmp);
            if (ts <= 0) {
                return new Result(false, "能下到文件，但解不出数据时间戳，不像设备库", 0, 0, null);
            }
            String when = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
                    .format(new java.util.Date(ts * 1000L));
            return new Result(true, "地址可用，远端设备库更新于 " + when, 0, ts, null);
        } catch (Throwable t) {
            String m = t.getMessage();
            if (m == null || m.trim().isEmpty()) m = t.getClass().getSimpleName();
            return new Result(false, "连不上：" + m, 0, 0, null);
        } finally {
            tmp.delete();
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** ts 在 JSON 最前面（gen_catalog 先写 ts），从头部文本里抠出来。*/
    private static long tsOf(String head) {
        int i = head.indexOf("\"ts\"");
        if (i < 0) return 0L;
        int colon = head.indexOf(':', i);
        if (colon < 0) return 0L;
        int end = colon + 1;
        while (end < head.length() && (head.charAt(end) == ' ' || head.charAt(end) == '\t')) end++;
        int start = end;
        while (end < head.length() && Character.isDigit(head.charAt(end))) end++;
        try {
            return start == end ? 0L : Long.parseLong(head.substring(start, end));
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 只取远端数据时间戳，既不落盘也不安装 —— 启动时静默检查与健康体检都用它。
     * 失败（断网、地址错、内容不是 gzip）一律返回 0，调用方当作「没查到」。
     */
    public static long remoteStamp(String url) {
        HttpURLConnection conn = null;
        try {
            conn = open(url);
            if (conn.getResponseCode() != 200) return 0L;
            StringBuilder head = new StringBuilder();
            try (InputStream raw = conn.getInputStream();
                 java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(raw)) {
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = in.read(buf)) > 0) {
                    head.append(new String(buf, 0, n, "UTF-8"));
                    total += n;
                    if (total >= 64 * 1024) break;
                }
            }
            return tsOf(head.toString());
        } catch (Throwable t) {
            return 0L;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static final String KEY_REMOTE_TS = "remote_ts";
    private static final String KEY_CHECK_AT = "check_at";
    private static final String KEY_CHECK_ON_START = "check_on_start";

    /** 启动时是否自动看一眼仓库（默认开）：只提示不安装，离线无感。*/
    public static boolean checkOnStart(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getBoolean(KEY_CHECK_ON_START, true);
        } catch (Throwable t) {
            return true;
        }
    }

    public static void setCheckOnStart(Context ctx, boolean on) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_CHECK_ON_START, on).apply();
        } catch (Throwable t) {
            Log.w("保存「启动时检查」开关失败：" + t);
        }
    }

    /** 上次看到的远端 ts（0 = 没查过或查失败），体检和提示文案用，不再走网络。*/
    public static long knownRemoteTs(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getLong(KEY_REMOTE_TS, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static long lastCheckAt(Context ctx) {
        try {
            return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getLong(KEY_CHECK_AT, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void recordCheck(Context ctx, long remoteTs) {
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_REMOTE_TS, remoteTs)
                    .putLong(KEY_CHECK_AT, System.currentTimeMillis())
                    .apply();
        } catch (Throwable t) {
            Log.w("记录上次检查时间失败：" + t);
        }
    }

    /** 静默检查结果：remoteTs 为 0 表示没查到，deltaDays 只在有新版本时才有意义。*/
    public static final class Check {
        public final long remoteTs;
        public final long localTs;

        Check(long remoteTs, long localTs) {
            this.remoteTs = remoteTs;
            this.localTs = localTs;
        }

        public boolean newer() {
            return remoteTs > 0 && localTs > 0 && remoteTs > localTs;
        }

        public int behindDays() {
            if (!newer()) return 0;
            long d = (remoteTs - localTs) / 86400L;
            return d <= 0 ? 1 : (int) d;
        }
    }

    /** 阻塞，后台线程调用：只比时间戳，不下载安装。*/
    public static Check quietCheck(Context ctx) {
        long remote = remoteStamp(sourceUrl(ctx));
        recordCheck(ctx, remote);
        DeviceCatalog cur = DeviceCatalog.cached();
        return new Check(remote, cur == null ? 0L : cur.stamp());
    }

    /** 只读 gzip 头部解出 ts，避免为比较版本把整个目录装进内存两遍。*/
    private static long peekTs(File f) {
        try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(
                new java.io.FileInputStream(f))) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 16);
            byte[] buf = new byte[8192];
            int n;
            // ts 在 JSON 最前面（gen_catalog 先写 ts），读前 64KB 足够
            while ((n = in.read(buf)) > 0 && bos.size() < (1 << 16)) bos.write(buf, 0, n);
            return tsOf(bos.toString("UTF-8"));
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        String cur = url;
        for (int i = 0; i <= MAX_REDIRECT; i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "MIJIA-device-simluate");
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOExceptionNoLocation();
                cur = loc.startsWith("http") ? loc : new URL(new URL(cur), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOExceptionTooManyRedirects();
    }

    private static final class IOExceptionNoLocation extends Exception {
        IOExceptionNoLocation() {
            super("重定向没有 Location");
        }
    }

    private static final class IOExceptionTooManyRedirects extends Exception {
        IOExceptionTooManyRedirects() {
            super("重定向超过 " + MAX_REDIRECT + " 次");
        }
    }

    /** 读一遍远端 JSON 里是否带 cats，给单测和诊断用。*/
    static boolean looksValid(File f) {
        try (java.util.zip.GZIPInputStream in = new java.util.zip.GZIPInputStream(
                new java.io.FileInputStream(f))) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 18);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new JSONObject(bos.toString("UTF-8")).optJSONArray("cats") != null;
        } catch (Throwable t) {
            return false;
        }
    }
}
