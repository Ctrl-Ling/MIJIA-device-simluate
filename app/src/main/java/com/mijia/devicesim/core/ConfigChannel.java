/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 11:10:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 跨进程读写通道。米家进程拿不到本模块的私有目录（SELinux 挡死），所以：
 * <ol>
 *   <li>主通道 —— 本模块导出的 {@link com.mijia.devicesim.provider.ConfigProvider}，界面写、米家读；</li>
 *   <li>兜底通道 —— {@code /data/local/tmp/mijia_devicesim/}，有 root/adb 的用户可以直接放文件，
 *       存在且能解析时优先级高于 Provider，方便离线灌配置和回归对比。</li>
 *   <li>本地镜像 —— 每次真从上面两条读到东西，都在「本进程自己的」files 目录留一份 last-known-good。
 *       MIUI 的自启动管控（WakePathChecker）会在模块进程没活着时拒绝米家拉起 Provider，
 *       那时读到的就是这份镜像，冷启动也不会整场空转。</li>
 * </ol>
 * 任何一步失败都只返回 null，绝不抛异常到调用方：Hook 层抛异常就是米家崩。
 */
public final class ConfigChannel {

    private ConfigChannel() {
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");
    public static final String EXTRA_PAYLOAD = "payload";
    public static final String EXTRA_ARG = "arg";
    /** Provider 返回 Bundle 里的结果键。*/
    public static final String EXTRA_OK = "ok";
    /**
     * 夜间自查第 22 轮：{@code CALL_GET_SPEC} 的应答里带上「这份 spec 到底怎么了」。
     * 老版 Provider 不带这个键 —— 那时只能靠 payload 是否为空粗分。
     */
    public static final String EXTRA_SPEC_STATE = "specState";
    /** 有内容（payload 里就是 spec 原文）。*/
    public static final String SPEC_STATE_PRESENT = "present";
    /** 文件确实不存在，或存在但内容为空 —— 这份 spec 就是没有。*/
    public static final String SPEC_STATE_ABSENT = "absent";
    /** 文件在、这次读不出来（IO 错、权限、正在被替换）—— 说不清有没有。*/
    public static final String SPEC_STATE_FAILED = "failed";
    /**
     * 夜间自查第 24 轮：{@code CALL_DELETE_SPEC} 的应答里带上「这一趟到底删掉了几份文件」。
     * 一个型号可能有两份（仅大小写不同），所以份数不是布尔能表达的；
     * 老版 Provider 不带这个键 —— 那时只知道删成功，不知道删了几份，不能当成 0 份。
     */
    public static final String EXTRA_DELETED = "deleted";
    /** 本地镜像上限：配置最多几百 KB，超了说明数据有问题，宁可不写也别把宿主目录塞满。*/
    public static final int MAX_MIRROR_BYTES = 1024 * 1024;

    /**
     * v422：跨进程读取超时上限。ContentResolver.call 没有超时参数，对方进程（米家）冷启动
     * 或无响应时同步调用会一直挂住，catch 根本没机会执行。这里用独立线程池 + Future.get
     * 设上限，超时返回 null 让上层走镜像兜底。
     */
    public static final long PROVIDER_TIMEOUT_MS = 800L;

    /**
     * daemon 线程池：超时后 binder 调用本身可能还在后台挂着，线程不能是主线程/前台线程，
     * 否则会拖住进程退出。用 cached 而非 single，避免一次超时把后续所有读取堵在同一队列
     * （报告骨架用 singleThreadExecutor 会让超时任务排队，反而放大卡顿）。
     */
    private static final ExecutorService PROVIDER_IO = Executors.newCachedThreadPool(new ThreadFactory() {
        private final AtomicInteger seq = new AtomicInteger();
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "cfg-provider-get-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    /**
     * 让所有注册了配置观察的进程（= 米家那几个进程）立刻重读一次配置。
     * 界面每次打开、每次保存都喊一嗓子，米家侧就不需要靠定时器去猜配置有没有变。
     */
    public static boolean notifyConfigChanged(Context ctx) {
        if (ctx == null) return false;
        try {
            ctx.getContentResolver().notifyChange(uri(Consts.PATH_CONFIG), null);
            return true;
        } catch (Throwable t) {
            Log.v("配置变更广播失败: " + t);
            return false;
        }
    }

    public static Uri uri(String path) {
        return Uri.parse(Consts.PROVIDER_BASE + path);
    }

    /* ---------- Provider ---------- */

    public static String providerGet(Context ctx, String method, String arg) {
        if (ctx == null) return null;
        try {
            // v422：把真正可能挂住的 binder 调用丢到 daemon 线程池，主线程只等上限时间。
            Future<String> f = PROVIDER_IO.submit(new Callable<String>() {
                @Override public String call() {
                    return providerGetRaw(ctx, method, arg);
                }
            });
            try {
                return f.get(PROVIDER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                // cancel 中断不了 binder 调用本身，但能让 Future 不再被引用；挂住的
                // daemon 线程随进程退出，不阻塞。只记内存流水，绝不 scheduleFlush，
                // 否则 flush 的 mergeWithStored 又读 CallLog → 自我循环。
                f.cancel(true);
                CallLog.recordQuiet(CallLog.OP_EVENT, "", "", "PROVIDER_TIMEOUT",
                        method, arg, PROVIDER_TIMEOUT_MS, "provider-get-timeout");
                Log.v("providerGet " + method + " 超时 " + PROVIDER_TIMEOUT_MS + "ms，走兜底");
                return null;
            }
        } catch (Throwable t) {
            Log.v("providerGet " + method + " 失败: " + t);
            return null;
        }
    }

    /** 真正的一次同步跨进程读取（不含超时包裹）。*/
    private static String providerGetRaw(Context ctx, String method, String arg) {
        try {
            Bundle in = new Bundle();
            if (arg != null) in.putString(EXTRA_ARG, arg);
            Bundle out = ctx.getContentResolver().call(uri(Consts.PATH_CONFIG), method, arg, in);
            if (out == null) return null;
            return out.getString(EXTRA_PAYLOAD);
        } catch (Throwable t) {
            Log.v("providerGet " + method + " 失败: " + t);
            return null;
        }
    }

    public static boolean providerPut(Context ctx, String method, String arg, String payload) {
        return providerPutError(ctx, method, arg, payload) == null;
    }

    /** v678：写整份配置时可以声明「这次允许写成 0 台」（只有用户真的删空了才带上）。*/
    public static boolean providerPutAllowEmpty(Context ctx, String method, String payload) {
        return providerPutError(ctx, method, null, payload, true) == null;
    }

    /** v678：被 Provider 以「0 台不许覆盖 N 台」拦下的次数（进程内累计，诊断用）。*/
    private static final java.util.concurrent.atomic.AtomicInteger sPutBlockedEmpty =
            new java.util.concurrent.atomic.AtomicInteger();

    public static void notePutBlockedEmpty(int existing) {
        sPutBlockedEmpty.incrementAndGet();
        CallLog.recordQuiet(CallLog.OP_EVENT, "", "", "PUT_BLOCKED_EMPTY",
                "incoming=0", "existing=" + existing, 0, "provider-guard");
    }

    public static int putBlockedEmptyCount() {
        return sPutBlockedEmpty.get();
    }

    /** v678：为了保住非空镜像，主动放弃「0 台覆盖」的次数。*/
    private static final java.util.concurrent.atomic.AtomicInteger sMirrorKept =
            new java.util.concurrent.atomic.AtomicInteger();

    public static int mirrorKeptCount() {
        return sMirrorKept.get();
    }

    /** v675：最近一次 Provider 写入失败的原因；成功时清空。界面失败提示直接用它。*/
    private static volatile String sLastPutError;

    public static String lastPutError() {
        return sLastPutError;
    }

    /**
     * v675：和 {@link #providerPut} 一样，但把失败原因带出来 —— 配置写了却没生效时，
     * 「ok=false」这四个字帮不上忙，异常类名与消息才是唯一线索。
     *
     * @return null 表示写成功；否则是「异常类名: 消息」或者「服务端拒绝」
     */
    public static String providerPutError(Context ctx, String method, String arg, String payload) {
        return providerPutError(ctx, method, arg, payload, false);
    }

    public static String providerPutError(Context ctx, String method, String arg, String payload,
                                          boolean allowEmpty) {
        if (ctx == null) return "ctx 为空";
        try {
            Bundle in = new Bundle();
            in.putString(EXTRA_PAYLOAD, payload);
            if (arg != null) in.putString(EXTRA_ARG, arg);
            // v678：允许 0 台写盘时带标记；Provider 侧只有见到它才放行「清空」
            if (allowEmpty) in.putBoolean(Consts.EXTRA_FORCE_EMPTY, true);
            Bundle out = ctx.getContentResolver().call(uri(Consts.PATH_CONFIG), method, arg, in);
            if (out == null) return "Provider 返回 null（进程没起来或 authority 不匹配）";
            if (out.getBoolean(EXTRA_OK, false)) {
                sLastPutError = null;
                return null;
            }
            String detail = out.getString(EXTRA_PAYLOAD);
            String why = detail == null ? "服务端拒绝（鉴权或写入失败）" : detail;
            sLastPutError = method + ": " + why;
            Log.w("providerPut " + method + " 失败: " + why);
            return why;
        } catch (Throwable t) {
            sLastPutError = method + ": " + t.getClass().getSimpleName() + ": " + t.getMessage();
            Log.w("providerPut " + method + " 失败: " + t);
            return sLastPutError;
        }
    }

    /** v675：落盘探针，null=可写；否则是原因。用来区分「写不进去」和「读的路径不对」。*/
    public static String probeProviderWrite(Context ctx) {
        if (ctx == null) return "ctx 为空";
        try {
            Bundle in = new Bundle();
            // v676：探针写 64KB —— 只写十几字节测不出「空间不够」，而整份配置就是几十 KB 这个量级
            StringBuilder sb = new StringBuilder(64 * 1024 + 32);
            sb.append("{\"probe\":\"");
            for (int i = 0; i < 64 * 1024; i++) sb.append('x');
            sb.append("\"}");
            in.putString(EXTRA_PAYLOAD, sb.toString());
            Bundle out = ctx.getContentResolver().call(uri(Consts.PATH_CONFIG),
                    Consts.CALL_PUT_PROBE, null, in);
            if (out == null) return "Provider 返回 null";
            if (out.getBoolean(EXTRA_OK, false)) return null;
            String detail = out.getString(EXTRA_PAYLOAD);
            return detail == null ? "未返回原因" : detail;
        } catch (Throwable t) {
            return t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    public static boolean providerAlive(Context ctx) {
        return "1".equals(providerGet(ctx, Consts.CALL_PING, null));
    }

    /* ---------- 兜底文件 ---------- */

    public static File rootDir() {
        return new File(Consts.ROOT_DIR);
    }

    public static String rootFile(String name) {
        File f = new File(rootDir(), name);
        if (!f.isFile() || !f.canRead()) return null;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(64, f.length()));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String s = new String(bos.toByteArray(), UTF8).trim();
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            Log.v("读兜底配置失败 " + name + ": " + t);
            return null;
        }
    }

    /** 只在目录本身可写时成功（root/shell 场景），普通应用进程会静默失败。*/
    public static boolean writeRootFile(String name, String payload) {
        File dir = rootDir();
        File f = new File(dir, name);
        if (!dir.isDirectory() && !dir.mkdirs()) return false;
        if (!dir.canWrite()) return false;
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(payload.getBytes(UTF8));
            return true;
        } catch (Throwable t) {
            Log.v("写兜底配置失败 " + name + ": " + t);
            return false;
        }
    }

    /* ---------- 宿主本地镜像 ---------- */

    /**
     * 镜像文件放在「当前进程自己的」files 目录：米家进程写的是米家的目录，
     * 界面进程写的是模块的目录。这是唯一一条 MIUI 拦不住的通道 ——
     * 它不需要跨应用启动任何东西，SELinux 也本来就允许进程读写自己的数据。
     */
    public static File mirrorFile(Context ctx, String name) {
        if (ctx == null) return null;
        File dir = ctx.getFilesDir();
        return dir == null ? null : new File(dir, name);
    }

    public static String mirrorRead(Context ctx, String name) {
        File f = mirrorFile(ctx, name);
        if (f == null || !f.isFile() || !f.canRead()) return null;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(64, f.length()));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String s = new String(bos.toByteArray(), UTF8).trim();
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            Log.v("读本地镜像失败 " + name + ": " + t);
            return null;
        }
    }

    /** 先写 .tmp 再 rename：镜像永远是一份完整 JSON，不会出现半截。*/
    public static boolean mirrorWrite(Context ctx, String name, String payload) {
        sLastMirrorError = null;
        File f = mirrorFile(ctx, name);
        if (f == null || payload == null) {
            sLastMirrorError = "镜像路径取不到（ctx 为空？）";
            return false;
        }
        if (payload.getBytes(UTF8).length > MAX_MIRROR_BYTES) {
            Log.w("本地镜像内容过大，跳过写入: " + name);
            sLastMirrorError = "内容超过镜像上限 " + MAX_MIRROR_BYTES + " 字节";
            return false;
        }
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            sLastMirrorError = "目录建不出来: " + parent.getAbsolutePath();
            return false;
        }
        File tmp = new File(parent, f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(payload.getBytes(UTF8));
            out.flush();
            try {
                out.getFD().sync();
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            Log.v("写本地镜像失败 " + name + ": " + t);
            sLastMirrorError = t.getClass().getSimpleName() + ": " + t.getMessage()
                    + " @ " + tmp.getAbsolutePath();
            return false;
        }
        if (f.exists() && !f.delete()) {
            sLastMirrorError = "旧镜像删不掉: " + f.getAbsolutePath();
            return false;
        }
        if (!tmp.renameTo(f)) {
            sLastMirrorError = "改名失败: " + tmp.getAbsolutePath();
            return false;
        }
        return true;
    }

    /** v676：最近一次本地镜像写入失败的原因（成功时为空）。*/
    private static volatile String sLastMirrorError;

    public static String lastMirrorError() {
        return sLastMirrorError;
    }

    /** v676：数据目录（本模块 files）剩余空间，写不进去时第一个要看的数字。*/
    public static long freeBytes(Context ctx) {
        try {
            File dir = ctx == null ? null : ctx.getFilesDir();
            if (dir == null) return -1;
            android.os.StatFs st = new android.os.StatFs(dir.getAbsolutePath());
            return st.getAvailableBytes();
        } catch (Throwable t) {
            return -1;
        }
    }

    /* ---------- 语义化读写 ---------- */

    /** 一次读取的结果：内容 + 到底从哪读来的（界面和报告都要显示这个）。*/
    /** v425：配置三路全空后的退避时间戳（0 = 上次读成功）。*/
    private static volatile long sLastConfigMissMs;
    private static final long CONFIG_MISS_BACKOFF_MS = 800L;

    public static final class Payload {
        public final String source;
        public final String json;

        public Payload(String source, String json) {
            this.source = source;
            this.json = json;
        }

        public boolean loaded() {
            return json != null;
        }
    }

    /**
     * 配置读取顺序：adb 兜底文件 → Provider → 宿主本地镜像。
     * 前两条都拿到 null 时才落到镜像，并且镜像只当「上次成功读到的那一份」用。
     */
    public static Payload readConfigWithSource(Context ctx) {
        String root = rootFile("config.json");
        // v673：根兜底文件以前无条件优先。只要 /data/local/tmp 里躺着一份旧的（或空壳）
        // config.json，它就会盖住 Provider 里那份真配置 —— 界面「共 0 台」，导入怎么导都不显示。
        // 现在只有当它确实能解出设备时才采用，否则记一条日志跳过。
        if (root != null) {
            if (SimConfig.parse(root).size() > 0) {
                return new Payload(Consts.SOURCE_ROOT, root);
            }
            Log.w("根兜底 config.json 解析出 0 台，忽略它改用 Provider / 镜像");
        }
        // v425：Provider 冷启动未就绪时的退避窗口。
        // 三路全空的瞬间，紧接着会有几十上百个 hook 来问配置（诊断包里 3 秒内 3 条
        // FALLBACK_UNAVAILABLE 就是这波），每次都是一趟跨进程读（v422 起还带 800ms 上限）。
        // 800ms 内不再打 Provider，只走本地镜像；窗口过了再试。
        boolean backoff = sLastConfigMissMs > 0
                && System.currentTimeMillis() - sLastConfigMissMs < CONFIG_MISS_BACKOFF_MS;
        String viaProvider = backoff ? null : providerGet(ctx, Consts.CALL_GET_CONFIG, null);
        // v671：Provider 活着但文件是空的（米家被清过数据 / 配置还没播种）时，
        // 以前会把它当「读到了一份 0 台配置」，直接把本地镜像跳过 —— 界面永远空白，
        // 导入也像是没生效。空串等同于没读到，继续往镜像落。
        if (viaProvider != null && !viaProvider.trim().isEmpty()) {
            sLastConfigMissMs = 0;
            return new Payload(Consts.SOURCE_PROVIDER, viaProvider);
        }
        if (viaProvider != null) {
            Log.w("Provider 返回了空配置，改读本地镜像");
        }
        String mirror = mirrorRead(ctx, Consts.MIRROR_CONFIG);
        if (mirror != null) {
            sLastConfigMissMs = 0;
            return new Payload(Consts.SOURCE_MIRROR, mirror);
        }
        sLastConfigMissMs = System.currentTimeMillis();
        // v422：三路全空时明确记一条流水。报告建议改 ROOT_DIR 到模块可读目录，但那会
        // 破坏「root/adb 用户直接放文件、米家进程也能读」的跨进程兜底约定（见类头注释），
        // 故采用报告同条的替代分支「明确记录兜底不可用」，不静默返回 null。
        CallLog.recordQuiet(CallLog.OP_EVENT, "", "", "FALLBACK_UNAVAILABLE",
                "config", "root/provider/mirror all null", 0, "config-fallback-unavailable");
        return new Payload(Consts.SOURCE_NONE, null);
    }

    /**
     * 状态读取：Provider → 宿主本地镜像，不再读 /data/local/tmp 的根兜底文件。
     * v413：state 是运行时状态、Provider 是唯一真源，写入只走 Provider。
     * 早期版本曾优先读根目录 state.json，一旦残留旧快照，写进 Provider 的新值
     * 每次落盘都被旧文件盖回（面板卡旧值、状态反复回退），且米家进程普通 uid
     * 无权删除该文件。根治办法是从读取路径彻底移除根兜底分支 —— 与 config
     * 不同，state 没有「adb 灌文件播种」的合法场景，删掉不会影响任何正常流程。
     */
    public static Payload readStateWithSource(Context ctx) {
        String viaProvider = providerGet(ctx, Consts.CALL_GET_STATE, null);
        if (viaProvider != null) return new Payload(Consts.SOURCE_PROVIDER, viaProvider);
        String mirror = mirrorRead(ctx, Consts.MIRROR_STATE);
        if (mirror != null) return new Payload(Consts.SOURCE_MIRROR, mirror);
        return new Payload(Consts.SOURCE_NONE, null);
    }

    /** 配置：兜底文件优先，其次 Provider，最后本地镜像。*/
    public static String readConfig(Context ctx) {
        return readConfigWithSource(ctx).json;
    }

    /**
     * v671：写配置 = 写米家进程那份 + 模块自己留一份。
     *
     * <p>以前只写 Provider：米家进程没起、Provider 没注册、或米家的 files 被清过，
     * 写就失败，而界面读到的仍是「0 台」—— 用户看到的现象就是「导入成功但列表空」。
     * 现在无论 Provider 收没收单，配置都落一份到模块自己的 files 目录（镜像），
     * 界面立刻能读到；等米家进程回来，{@code ConfigRepository} 会把镜像回灌给它。</p>
     */
    /** v672：上一次写配置有没有真的落到米家进程（false = 只写了本地镜像）。*/
    private static volatile boolean sLastPutReachedProvider = true;

    /** 上一次写配置是否被米家进程收单；界面用它区分「已存本机」和「注入已经能生效」。*/
    public static boolean lastConfigWriteReachedProvider() {
        return sLastPutReachedProvider;
    }

    public static boolean writeConfig(Context ctx, String json) {
        return writeConfig(ctx, json, false);
    }

    /**
     * v678：整份配置写入。
     *
     * @param allowEmpty 允许把配置写成 0 台。只有模块自己的界面在用户真的删空时才传 true ——
     *                   米家进程里那些「顺手存一下」的钩子永远不传，它们读到 0 台时写不进去。
     */
    public static boolean writeConfig(Context ctx, String json, boolean allowEmpty) {
        boolean ok = providerPutError(ctx, Consts.CALL_PUT_CONFIG, null, json, allowEmpty) == null;
        sLastPutReachedProvider = ok;
        // v678：镜像是「最后一份能用的」，不许被一份 0 台盖掉。
        // 这条堵的是：米家进程冷启动读不到配置 → 它的钩子回写 0 台 → 连镜像一起清空。
        int incoming = ConfigPreference.deviceCount(json);
        int existing = ConfigPreference.deviceCount(mirrorRead(ctx, Consts.MIRROR_CONFIG));
        boolean mirrored;
        if (incoming == 0 && existing > 0 && !allowEmpty) {
            sMirrorKept.incrementAndGet();
            sLastMirrorError = "这次是 0 台，镜像里 " + existing + " 台原样保留（没覆盖）";
            mirrored = true;   // 旧镜像仍在，算「有一份能用的」
            Log.w("镜像守护：拒绝用 0 台覆盖 " + existing + " 台");
        } else {
            mirrored = mirrorWrite(ctx, Consts.MIRROR_CONFIG, json);
        }
        if (!ok && mirrored) Log.w("Provider 未收单，配置只写进了本地镜像（" + json.length() + " 字节）");
        return ok || mirrored;
    }

    /**
     * v678：宿主进程（米家自己）的写入口 —— 只提交「它改动的那部分」。
     *
     * <p>整份覆盖在这里是致命的：米家进程冷启动没读到配置时内存里是 0 台，
     * 它的卡片大小钩子照样会存一次，那份 0 台会顶掉 Provider 里真配置。
     * 合并由 Provider 在自己的进程里读-改-写完成，宿主连「写少」这个机会都没有。
     */
    public static boolean mergeConfig(Context ctx, String payload) {
        if (ctx == null || payload == null) return false;
        try {
            Bundle in = new Bundle();
            in.putString(EXTRA_PAYLOAD, payload);
            Bundle out = ctx.getContentResolver().call(uri(Consts.PATH_CONFIG),
                    Consts.CALL_MERGE_CONFIG, null, in);
            if (out == null) {
                sLastPutError = Consts.CALL_MERGE_CONFIG + ": Provider 返回 null";
                return false;
            }
            boolean ok = out.getBoolean(EXTRA_OK, false);
            if (!ok) {
                String detail = out.getString(EXTRA_PAYLOAD);
                sLastPutError = Consts.CALL_MERGE_CONFIG + ": " + (detail == null ? "合并被拒" : detail);
            } else {
                sLastPutError = null;
            }
            return ok;
        } catch (Throwable t) {
            sLastPutError = Consts.CALL_MERGE_CONFIG + ": " + t.getClass().getSimpleName() + ": " + t.getMessage();
            Log.w("宿主合并写失败: " + t);
            return false;
        }
    }

    public static String readState(Context ctx) {
        return readStateWithSource(ctx).json;
    }

    public static boolean writeState(Context ctx, String json) {
        // v416：回到单一真源——只写 Provider，state 镜像只在 DeviceStateStore.ensureLoaded
        // 确实从 Provider 读到新值之后才落盘。v415 曾在写路径无条件 + 异步写镜像，
        // 一旦 Provider 被 MIUI 拦下（writeState 返回 false），Provider 留旧值、镜像却是新值，
        // readStateWithSource「Provider 优先、读不到才回退镜像」就会让列表页和详情页
        // 在不同时刻读到不同代的状态快照 —— 实测为开关状态对不上。
        // 上游版本一直只写 Provider，是唯一真实的来源；镜像只能反映「确实从 Provider 读到的值」，
        // 绝不能记录一个写失败、根本没生效的新值。
        return providerPut(ctx, Consts.CALL_PUT_STATE, null, json);
    }

    /* ---------- v457：shell 控制命令与回执 ---------- */

    /** 下发一条控制命令（模块侧统一入口；Provider 负责补 seq + notify）。返回是否已收单。*/
    public static boolean control(Context ctx, String cmdJson) {
        return providerPut(ctx, Consts.CALL_CONTROL, null, cmdJson);
    }

    /**
     * v458：等某条命令的回执（op=wait）。同步直调、不走 {@link #providerGet} 的 800ms 超时封装——
     * 等待本身就可能比 800ms 长。timeout 由调用方给，Provider 侧上限 30s。
     * 返回 JSON 字符串（含 ack），失败返回 null。
     */
    public static String controlWait(Context ctx, long seq, long timeoutMs) {
        if (ctx == null || seq <= 0) return null;
        try {
            String payload = "{\"op\":\"wait\",\"seq\":" + seq + ",\"timeout\":" + timeoutMs + "}";
            Bundle in = new Bundle();
            in.putString(EXTRA_PAYLOAD, payload);
            Bundle out = ctx.getContentResolver().call(
                    uri(Consts.PATH_CONFIG), Consts.CALL_CONTROL, payload, in);
            return out == null ? null : out.getString(EXTRA_PAYLOAD);
        } catch (Throwable t) {
            Log.w("controlWait 失败: " + t);
            return null;
        }
    }

    /** v458：按 did/model 拿 spec 派生的属性/动作清单（Provider describe）。*/
    public static String describe(Context ctx, String didOrModel) {
        return providerGet(ctx, Consts.CALL_DESCRIBE, didOrModel);
    }

    /** v458：下发命令并拿回收单结果（含 seq），给界面「发送并等回执」用。失败返回 null。*/
    public static String controlResult(Context ctx, String cmdJson) {
        if (ctx == null || cmdJson == null) return null;
        try {
            Bundle in = new Bundle();
            in.putString(EXTRA_PAYLOAD, cmdJson);
            Bundle out = ctx.getContentResolver().call(
                    uri(Consts.PATH_CONFIG), Consts.CALL_CONTROL, cmdJson, in);
            return out == null ? null : out.getString(EXTRA_PAYLOAD);
        } catch (Throwable t) {
            Log.w("controlResult 失败: " + t);
            return null;
        }
    }

    /** 当前排队中的命令（诊断用；正常执行由米家进程的 CmdExecutor 消费）。*/
    public static String readCmd(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_CMD, null);
    }
    /** 最近一条命令的执行回执。*/
    public static String readCmdAck(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_CMDACK, null);
    }

    public static boolean writeCmdAck(Context ctx, String json) {
        return providerPut(ctx, Consts.CALL_PUT_CMDACK, null, json);
    }

    /**
     * 读一份型号 spec，三个来源按「不依赖跨应用启动」的优先级排：
     * <ol>
     *   <li>adb 兜底文件（root/shell 场景）；</li>
     *   <li>Provider（模块 App 活着时才有）；</li>
     *   <li>宿主进程自己的镜像 —— 米家冷启动时模块 App 多半被 MIUI 摁着没起来，
     *       Provider 一叫就是 null（v85 实测 provider=false），只有镜像是
     *       进程自己读写自己数据，谁都拦不住。</li>
     * </ol>
     * 每次从 Provider 读到就顺手落一份镜像，下一次 Provider 不在也能用。
     */
    public static String readSpec(Context ctx, String model) {
        return readSpec(ctx, model, null);
    }

    /**
     * 夜间自查第 35 轮：读回 null 时把「这一趟没读到结论」带出去。
     *
     * <p>{@link #providerSay} 早就分了三种，可 {@link #readSpec} 只回一个 String，三种都被压成
     * null —— 调用方（{@code SpecRepository.loadJson} → {@code lookup}）只能当成「本地没有」记进
     * 负缓存。于是 Provider 超时（{@code SPEC_SAY_UNREAD}）或者文件在但这次读不出来
     * （{@code SPEC_SAY_FAILED}）也会把型号钉成「没有」：明明有 spec 的设备面板一直空白，
     * 只有重进米家或者点带 invalidate 的入口才好（红线「只在重启后生效」）。
     * 出参为 true 只表示这两种「说不清有没有」；「Provider 明确答没有」仍是确定结论。</p>
     */
    public static String readSpec(Context ctx, String model, boolean[] inconclusive) {
        if (inconclusive != null) inconclusive[0] = false;
        if (model == null || model.isEmpty()) return null;
        String name = "specs/" + safeFileName(model) + ".json";
        String root = rootFile(name);
        // 夜间自查第 21 轮：root 命中就不打扰 Provider，否则这趟要能分清「应答了」与「没读到」。
        // 第 22 轮：应答里再分清「确实没有」「有内容」「读失败」三种（见 EXTRA_SPEC_STATE）。
        Bundle reply = root == null ? specReply(ctx, model) : null;
        String viaProvider = reply == null ? null : reply.getString(EXTRA_PAYLOAD);
        int say = reply == null ? SPEC_SAY_UNREAD
                : providerSay(reply.getString(EXTRA_SPEC_STATE), viaProvider != null);
        String viaMirror = null;
        if (root == null && say != SPEC_SAY_PRESENT) viaMirror = mirrorRead(ctx, name);
        switch (specSource(root != null, say, viaMirror != null)) {
            case SPEC_SRC_ROOT:
                return root;
            case SPEC_SRC_PROVIDER:
                mirrorWrite(ctx, name, viaProvider);
                return viaProvider;
            case SPEC_SRC_MIRROR:
                Log.d("spec 走本进程镜像: " + model);
                return viaMirror;
            default:
                // 第 35 轮：UNREAD（超时 / 没应答）与 FAILED（文件在、这次读不出来）都是
                // 「说不清有没有」，调用方的负缓存不许把它们当成「确实没有」。
                if (inconclusive != null) inconclusive[0] = noVerdict(say);
                if (mirrorStale(say)) {
                    // Provider 明确说「没有这份 spec」：本进程镜像里那份一定是过期的
                    // （用户删了 / 换了），留着它就会让「删了还在」一直复活。
                    int dropped = SpecMirror.purge(ctx.getFilesDir(), model);
                    if (dropped > 0) Log.d("Provider 说没有，清掉过期镜像 " + dropped + " 份: " + model);
                }
                return null;
        }
    }

    /** 「Provider 应答了但内容为空」＝ 确实没有；这根线以前被 {@link #providerGet} 的 null 吞掉了。*/
    static final int SPEC_SRC_NONE = 0;
    static final int SPEC_SRC_ROOT = 1;
    static final int SPEC_SRC_PROVIDER = 2;
    static final int SPEC_SRC_MIRROR = 3;

    /** 这一趟没能问出结论：Provider 没读到（超时 / 进程没起来 / 异常）。*/
    static final int SPEC_SAY_UNREAD = 0;
    /** Provider 答了：有内容，就是 payload 里那份。*/
    static final int SPEC_SAY_PRESENT = 1;
    /** Provider 答了：这份 spec 确实没有（文件不存在 / 内容为空）。可以清镜像。*/
    static final int SPEC_SAY_ABSENT = 2;
    /** Provider 答了：文件在，但这次读不出来 —— 说不清有没有，不许清镜像。*/
    static final int SPEC_SAY_FAILED = 3;

    /**
     * 第 22 轮：把 Provider 应答里的状态串折成三态（纯函数，见 {@code SpecSourceTest}）。
     * 老版 Provider 不带 {@link #EXTRA_SPEC_STATE}，仍按第 21 轮的口径：有 payload 就是有、
     * 没有 payload 就当确实没有 —— 与那版行为一致，不会因为升级前后错判。
     */
    static int providerSay(String state, boolean hasPayload) {
        if (hasPayload) return SPEC_SAY_PRESENT;
        if (SPEC_STATE_FAILED.equals(state)) return SPEC_SAY_FAILED;
        return SPEC_SAY_ABSENT;
    }

    /**
     * 读 spec 三条来源的取舍表（纯函数，见 {@code SpecSourceTest}）：
     * root 兜底 &gt; Provider 说「有」 &gt; Provider 说「没有」= 真的没有 &gt;
     * 没读到或读失败才退回镜像。
     */
    static int specSource(boolean hasRoot, int providerSay, boolean hasMirror) {
        if (hasRoot) return SPEC_SRC_ROOT;
        if (providerSay == SPEC_SAY_PRESENT) return SPEC_SRC_PROVIDER;
        if (providerSay == SPEC_SAY_ABSENT) return SPEC_SRC_NONE;
        return hasMirror ? SPEC_SRC_MIRROR : SPEC_SRC_NONE;
    }

    /**
     * 夜间自查第 35 轮：这一趟有没有问出结论。{@code UNREAD}（超时 / 没应答）与
     * {@code FAILED}（文件在、这次读不出来）都答不上「到底有没有这份 spec」，
     * 调用方的负缓存不许把它们当成「确实没有」长期生效。
     */
    static boolean noVerdict(int providerSay) {
        return providerSay == SPEC_SAY_UNREAD || providerSay == SPEC_SAY_FAILED;
    }

    /** 只有「Provider 明确说没有」才能清本进程镜像；读失败、没读到都不算。*/
    static boolean mirrorStale(int providerSay) {
        return providerSay == SPEC_SAY_ABSENT;
    }

    /**
     * 夜间自查第 21 轮：一次同步读取，并把「Provider 明确应答（payload 可能为空）」与
     * 「压根没读到（进程没起来 / 超时 / 异常）」分开。
     *
     * <p>{@link #providerGet} 两种情况都回 null，读 spec 时就分不出「这份 spec 确实被删了」
     * 和「模块 App 被 MIUI 摁着没起来」—— 前者绝不能用本进程镜像顶上（那就是「删了还在」），
     * 后者必须用（冷启动全靠它）。返回 null 表示没读到；返回 Bundle（payload 可能是 null）
     * 表示 Provider 答了这一趟。</p>
     */
    private static Bundle specReply(Context ctx, final String model) {
        try {
            Future<Bundle> f = PROVIDER_IO.submit(new Callable<Bundle>() {
                @Override
                public Bundle call() {
                    try {
                        Bundle in = new Bundle();
                        in.putString(EXTRA_ARG, model);
                        return ctx.getContentResolver().call(
                                uri(Consts.PATH_CONFIG), Consts.CALL_GET_SPEC, model, in);
                    } catch (Throwable t) {
                        Log.v("spec 读取失败: " + t);
                        return null;
                    }
                }
            });
            return f.get(PROVIDER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            CallLog.recordQuiet(CallLog.OP_EVENT, "", "", "PROVIDER_TIMEOUT",
                    Consts.CALL_GET_SPEC, model, PROVIDER_TIMEOUT_MS, "provider-get-timeout");
            Log.v("spec 读取超时 " + PROVIDER_TIMEOUT_MS + "ms，走镜像兜底");
            return null;
        } catch (Throwable t) {
            Log.v("spec 读取失败: " + t);
            return null;
        }
    }

    public static boolean writeSpec(Context ctx, String model, String json) {
        return writeSpecError(ctx, model, json) == null;
    }

    /**
     * 夜间自查第 33 轮：写 spec 失败时把原因带出来（null = 写进去了）。
     *
     * <p>以前这里只回 {@code boolean}，调用方只能报「没导入」或干脆不报 ——
     * 真相（进程没起来、authority 不匹配、服务端拒绝、异常类名）全丢在
     * {@link #lastPutError()} 这个进程级单值里，多个写入挤在一起还会互相盖掉。
     * 走返回值就不会被别的写入顶掉。</p>
     */
    public static String writeSpecError(Context ctx, String model, String json) {
        return providerPutError(ctx, Consts.CALL_PUT_SPEC, model, json);
    }

    /** 移除一份导入的 spec（内置 assets 里的那份不受影响）。*/
    public static boolean deleteSpec(Context ctx, String model) {
        return deleteSpecCount(ctx, model) != DELETE_FAILED;
    }

    /**
     * 没问到 Provider（进程没起来 / 超时 / 异常），或 Provider 答了但没删成。
     * 这一支**不许**被当成「本来就没有」——那会让界面把「没删掉」说成「没导入过」。
     */
    public static final int DELETE_FAILED = -1;
    /** 删成了，但老版 Provider 没报份数：只能说「删了」，不能说「删了 0 份」。*/
    public static final int DELETE_UNKNOWN = -2;

    /**
     * 夜间自查第 24 轮：删 spec 的回执要能说明「删掉了几份」。
     *
     * <p>老接口只回 true/false，而 Provider 侧本来就是「一个型号可能有大小写不同的两份」
     * （第 23 轮起一起删）。于是：本来就没导入过的型号也回 true，界面照旧说「已删除」——
     * 用户回到型号库，看到那份 spec 还在（退回了内置版本），又成了「删了还在」；
     * 删掉两份时更是连一个字都没提。这里把份数带回调用方，界面才报得准。</p>
     *
     * @return &gt;= 0 删掉的份数（0 ＝ 本来就没有，删除是幂等的成功）；
     *         {@link #DELETE_UNKNOWN} 删成功但没拿到份数；{@link #DELETE_FAILED} 没删成
     */
    public static int deleteSpecCount(Context ctx, String model) {
        if (ctx == null) return DELETE_FAILED;
        try {
            Bundle in = new Bundle();
            if (model != null) in.putString(EXTRA_ARG, model);
            Bundle out = ctx.getContentResolver().call(
                    uri(Consts.PATH_CONFIG), Consts.CALL_DELETE_SPEC, model, in);
            boolean answered = out != null;
            boolean ok = answered && out.getBoolean(EXTRA_OK, false);
            boolean hasCount = answered && out.containsKey(EXTRA_DELETED);
            int count = hasCount ? out.getInt(EXTRA_DELETED, 0) : 0;
            int n = deleteResult(answered, ok, hasCount, count);
            if (n == DELETE_FAILED) {
                sLastPutError = Consts.CALL_DELETE_SPEC + ": "
                        + (answered ? "Provider 答了但没删成" : "Provider 没答（进程没起来或超时）");
                Log.w("删 spec 失败: " + sLastPutError);
            } else {
                sLastPutError = null;
            }
            return n;
        } catch (Throwable t) {
            sLastPutError = Consts.CALL_DELETE_SPEC + ": " + t.getClass().getSimpleName() + ": " + t.getMessage();
            Log.w("删 spec 失败: " + t);
            return DELETE_FAILED;
        }
    }

    /**
     * 把 {@code CALL_DELETE_SPEC} 的应答折成「删掉几份」（纯函数，见 {@code SpecSourceTest}）。
     *
     * <p>三件事必须分开：没问到（说什么都不能算删成功）、答了没删成、删成了但份数未知。
     * 旧版 Provider 只回 ok，没有份数键 —— 那时按 {@link #DELETE_UNKNOWN} 报「已删除」，
     * 既不会谎报 0 份，也不会因为缺键就把成功当失败。</p>
     */
    static int deleteResult(boolean answered, boolean ok, boolean hasCount, int count) {
        if (!answered || !ok) return DELETE_FAILED;
        if (!hasCount) return DELETE_UNKNOWN;
        return count > 0 ? count : 0;
    }

    /** 型号库清单：JSON 数组，元素是 {model, urn, source, plugin}。*/
    public static String listSpecs(Context ctx) {
        return providerGet(ctx, Consts.CALL_LIST_SPEC, null);
    }

    public static String readReport(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_REPORT, null);
    }

    public static boolean writeReport(Context ctx, String json) {
        return providerPut(ctx, Consts.CALL_PUT_REPORT, null, json);
    }

    public static String readCallLog(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_CALLLOG, null);
    }

    public static boolean writeCallLog(Context ctx, String json) {
        return providerPut(ctx, Consts.CALL_PUT_CALLLOG, null, json);
    }

    /**
     * v573：只把「本进程新增的那几条」交给 Provider 合并。
     * 老实现是「读整份 → 去重排序 → 整份写回」，每 800ms 一次、每次搬 200 条 JSON，
     * 流水一满就等于持续写放大；追加接口把去重和截断放到 Provider 侧做，调用方只发增量。
     */
    public static boolean appendCallLog(Context ctx, String deltaJson) {
        return providerPut(ctx, Consts.CALL_APPEND_CALLLOG, null, deltaJson);
    }

    /**
     * 语音本地转发命令：小爱进程写、米家进程读。
     * 单条命令 JSON（含 seq 去抖），米家侧靠 ContentObserver 监听 PATH_VOICECMD 变化即时执行。
     */
    public static String readVoiceCmd(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_VOICECMD, null);
    }

    public static boolean writeVoiceCmd(Context ctx, String json) {
        return providerPut(ctx, Consts.CALL_PUT_VOICECMD, null, json);
    }

    /** 喊一嗓子让米家进程重读 voicecmd（Provider 写入自身会 notify，这里是显式兜底）。*/
    public static void notifyVoiceCmd(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getContentResolver().notifyChange(uri(Consts.PATH_VOICECMD), null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * v407：延时任务跨进程通道。小爱进程写、米家进程读，都走 Provider，
     * 因为两个进程都是普通 uid，写不了 root 目录（v406 实测 100% 失败）。
     */
    public static String readDelayTasks(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_DELAYTASKS, null);
    }

    public static boolean writeDelayTasks(Context ctx, String json) {
        return providerPut(ctx, Consts.CALL_PUT_DELAYTASKS, null, json);
    }

    /* ---------- 米家侧删除墓碑 / 属性历史 ---------- */

    /** 米家侧删除的模拟设备 did 列表（JSON 数组）；没有返回 null。*/
    public static String readRemoved(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_REMOVED, null);
    }

    /** 覆盖写墓碑列表；界面处理完写空数组即可清空。*/
    public static boolean writeRemoved(Context ctx, String json) {
        return providerPut(ctx, Consts.CALL_PUT_REMOVED, null, json);
    }

    /**
     * v685：本地场景登记表的镜像（{@code {"at":毫秒,"records":[...]}}）。
     *
     * <p>真正的表在米家进程的 SharedPreferences 里，界面进程读不到；整份备份要带上自建场景，
     * 只能走这份镜像。没有返回 null（「还没有」与「没读到」在这里不做区分，调用方按空表处理）。
     */
    public static String readScenes(Context ctx) {
        return providerGet(ctx, Consts.CALL_GET_SCENES, null);
    }

    /** 覆盖写场景镜像；调用方负责把 {@code at} 写成当前时刻，米家进程据此判断「该采纳这份」。*/
    public static boolean writeScenes(Context ctx, String json) {
        return providerPut(ctx, Consts.CALL_PUT_SCENES, null, json);
    }

    /** 某台设备的属性历史（JSON 数组，元素 {"t","k","v"}）；没有返回 null。*/
    public static String readHistory(Context ctx, String did) {
        return providerGet(ctx, Consts.CALL_GET_HISTORY, did);
    }

    /** 追加采样点（JSON 数组），Provider 侧负责 185 天 / 1000 条裁剪。*/
    public static boolean appendHistory(Context ctx, String did, String entriesJson) {
        return providerPut(ctx, Consts.CALL_APPEND_HISTORY, did, entriesJson);
    }

    /**
     * 米家的真实房间清单，格式 {@code [{"id":"...","name":"客厅"}]}。
     *
     * <p>方向和其他数据相反：这份是**米家进程写、模块界面读**。米家进程的
     * {@code Home#getRoomList()} 每次被调用都会把清单推过来（只在内容变了时写一次），
     * 编辑页再也不用让用户手打房间名。
     */
    /* ---------- v575：homes / rooms / realdevs 三份清单的短 TTL 缓存 ---------- */

    /**
     * 三份清单都是「米家进程写、模块界面读」，编辑页的弹窗会连着读好几遍
     * （选房间读一次、选家庭再读一次、选真设备又读一次）。走 root 文件时是两次文件读，
     * 走 Provider 时每次最多要等 {@code PROVIDER_TIMEOUT_MS} —— 连着读三遍就是两秒多白等，
     * 而且全在 UI 线程上。这里给 3 秒 TTL 的小缓存，写点自己失效。
     *
     * <p>跨进程写入（米家侧推新清单）最多滞后 3 秒，对「选房间」这种操作无感。
     */
    private static final long LIST_TTL_MS = 30_000L;
    private static final java.util.Map<String, Object[]> sListCache = new java.util.HashMap<>();
    private static final Object LIST_LOCK = new Object();
    /** 每份清单各挂一个 ContentObserver：米家侧写新清单会 notify，缓存立刻作废。*/
    private static final java.util.Map<String, android.database.ContentObserver> sObservers =
            new java.util.HashMap<>();

    private interface ListLoader {
        String load();
    }

    /** 第一次用到某份清单时，给它挂上「变了就失效」的观察者（只挂一次）。*/
    private static void ensureObserver(Context ctx, String key, String path) {
        if (ctx == null) return;
        synchronized (LIST_LOCK) {
            if (sObservers.containsKey(key)) return;
            final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            try {
                android.database.ContentObserver ob = new android.database.ContentObserver(
                        new android.os.Handler(android.os.Looper.getMainLooper())) {
                    @Override
                    public void onChange(boolean selfChange) {
                        invalidateList(key);
                    }
                };
                app.getContentResolver().registerContentObserver(uri(path), false, ob);
                sObservers.put(key, ob);
            } catch (Throwable t) {
                Log.v("清单观察者挂不上（继续用 TTL 兜底）: " + t);
            }
        }
    }

    private static String cachedList(String key, ListLoader loader) {
        synchronized (LIST_LOCK) {
            Object[] hit = sListCache.get(key);
            if (hit != null && System.currentTimeMillis() - (Long) hit[1] < LIST_TTL_MS) {
                return (String) hit[0];
            }
        }
        String v;
        try {
            v = loader.load();
        } catch (Throwable t) {
            Log.v("读清单 " + key + " 失败: " + t);
            v = null;
        }
        if (v != null) {
            synchronized (LIST_LOCK) {
                sListCache.put(key, new Object[]{v, System.currentTimeMillis()});
            }
            return v;
        }
        // v658：这一次没读到（米家进程被冻、Provider 超时、文件正在被重写）时不能把空值
        // 交给界面 —— homes 一空，真实设备页的家庭/房间两排 chip 就整块消失，用户只能反复
        // 切页等它自己回来。这里退回上一次成功读到的那份（不看 TTL），从未成功读过才真返回 null。
        // 真要把清单写成空表时走 writeHomes → invalidateList，缓存已被删，不会在这里复活旧值。
        synchronized (LIST_LOCK) {
            Object[] stale = sListCache.get(key);
            if (stale != null && stale[0] != null) {
                Log.v("读清单 " + key + " 这次为空，沿用上次成功值（"
                        + ((String) stale[0]).length() + " 字符）");
                return (String) stale[0];
            }
        }
        return null;
    }

    /** 写完清单立刻让缓存失效，自己写的东西不能读回旧的。*/
    private static void invalidateList(String key) {
        synchronized (LIST_LOCK) {
            sListCache.remove(key);
        }
    }

    public static String readRooms(Context ctx) {
        ensureObserver(ctx, "rooms", Consts.PATH_ROOMS);
        final Context c = ctx;
        return cachedList("rooms", () -> {
            String root = rootFile("rooms.json");
            if (root != null) return root;
            return providerGet(c, Consts.CALL_GET_ROOMS, null);
        });
    }

    public static boolean writeRooms(Context ctx, String json) {
        boolean ok = providerPut(ctx, Consts.CALL_PUT_ROOMS, null, json);
        if (ok) invalidateList("rooms");
        return ok;
    }

    /**
     * 米家的家庭清单，格式 {@code [{"id":"...","name":"我的家","rooms":[{"id","name"}]}]}。
     * 和 rooms.json 一样是米家写、模块界面读：界面用它选择「这台设备属于哪个家庭的哪个房间」。
     */
    public static String readHomes(Context ctx) {
        ensureObserver(ctx, "homes", Consts.PATH_HOMES);
        final Context c = ctx;
        return cachedList("homes", () -> {
            String root = rootFile("homes.json");
            if (root != null) return root;
            return providerGet(c, Consts.CALL_GET_HOMES, null);
        });
    }

    public static boolean writeHomes(Context ctx, String json) {
        boolean ok = providerPut(ctx, Consts.CALL_PUT_HOMES, null, json);
        if (ok) invalidateList("homes");
        return ok;
    }

    /**
     * 米家账号里真实已配设备清单，格式 {@code [{"did":"...","model":"...","name":"..."}]}。
     * 和 rooms/homes 一样是米家写、模块界面读：新增设备页的「真设备转发映射」用它列出
     * 账号里现成的设备并标出型号，选一台就自动填 did，不用手打。
     */
    public static String readRealDevs(Context ctx) {
        ensureObserver(ctx, "realdevs", Consts.PATH_REALDEVS);
        final Context c = ctx;
        return cachedList("realdevs", () -> {
            String root = rootFile("realdevs.json");
            if (root != null) return root;
            return providerGet(c, Consts.CALL_GET_REALDEVS, null);
        });
    }

    public static boolean writeRealDevs(Context ctx, String json) {
        boolean ok = providerPut(ctx, Consts.CALL_PUT_REALDEVS, null, json);
        if (ok) invalidateList("realdevs");
        return ok;
    }

    /** 型号名会当文件名用，必须先把路径分隔符和奇怪字符换掉。*/
    public static String safeFileName(String raw) {
        if (raw == null || raw.isEmpty()) return "_empty";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length() && sb.length() < 160; i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == '_';
            sb.append(ok ? c : '_');
        }
        return sb.toString();
    }
}
