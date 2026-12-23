/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-27 09:30:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * 配置的进程内缓存。米家进程和界面进程各自持一份，同一份数据源是 Provider 里的 config.json。
 *
 * 生效路径：界面保存 -> Provider 写文件 + notifyChange -> 米家进程里的 ContentObserver 回调
 * -> {@link #reload()} -> 监听者（HookRegistry / UI 列表）刷新。所以改配置不需要重编模块，
 * 也不需要杀米家进程；已经在屏上的首页列表要等它下一次读列表才会带上新的假设备。
 *
 * <p>「没读到」和「读到但是空的」是两件事，这里严格分开：
 * Provider 不可达时读回来的是 null，此时用本进程 files 目录里的 last-known-good 镜像顶上，
 * 并记住来源；两条路都空才叫未加载。未加载时不缓存空配置当权威 ——
 * 下一次有钩子真要读设备（{@link #current()}）就再试一次，直到读到为止，靠状态判断不靠定时器。
 */
public final class ConfigRepository {

    private ConfigRepository() {
    }

    private static volatile SimConfig sConfig = SimConfig.empty();
    private static volatile Context sAppContext;
    private static volatile boolean sObserving;
    /** 最近一次读取的来源，见 {@link Consts} 里的 SOURCE_*。*/
    private static volatile String sSource = Consts.SOURCE_NONE;
    /** 是否真读到过内容（镜像也算）。*/
    private static volatile boolean sLoaded;
    /**
     * v670：上次读配置时「一次都没读到」（Provider 不可达、本地也没镜像）。
     *
     * <p>和 {@link #sLoaded} 分开记：保存/异步保存会乐观地把 sLoaded 置 true，
     * 但「这台进程到底看没看见过真数据」不能因此被抹掉 —— 写保护只看这个。
     */
    private static volatile boolean sBlind;
    /** 自上次「数据可能变了」的事件以来，是否已经重试过：避免热路径反复敲 Provider。*/
    private static volatile boolean sRetriedSinceEvent;
    private static final Object LOCK = new Object();
    private static final List<Runnable> sListeners = new ArrayList<>();

    /**
     * v563：本进程「上一次成功写进 Provider 的那份 JSON」。
     *
     * <p>备份上一版以前要为了拿旧内容再跨进程读一次整份配置 —— 保存路径于是变成
     * 「读一次 + 写一次」两趟 Binder，外加 3 次文件轮转，全压在点「保存」/ 松手的那一帧上。
     * 现在改成：读配置时顺手把这份 JSON 记下来（反正已经读到内存了），保存成功后更新它，
     * 备份用这份内容去轮转，省掉那一趟读。</p>
     */
    private static volatile String sLastWritten;

    /** 备份轮转是纯文件 IO，扔到后台；失败只记日志，不影响保存结果。*/
    private static final java.util.concurrent.ExecutorService BACKUP_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "config-backup");
                t.setDaemon(true);
                return t;
            });

    /** 第一次拿到 Context 时调用；重复调用只做一次注册。*/
    public static void init(Context context) {
        if (context == null) return;
        synchronized (LOCK) {
            sAppContext = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            sRetriedSinceEvent = false;
            reloadLocked();
            if (!sObserving) {
                sObserving = observeChanges(sAppContext);
                Log.d("ConfigRepository 初始化完成，观察通道=" + (sObserving ? "Provider" : "仅首屏加载"));
            }
        }
    }

    public static SimConfig current() {
        SimConfig cfg = sConfig;
        if (!sLoaded && !sRetriedSinceEvent) {
            // 上次没读到：现在有人要用设备了，再试一趟（读到以后 sLoaded=true，之后不再重读）
            synchronized (LOCK) {
                if (!sLoaded && !sRetriedSinceEvent) {
                    sRetriedSinceEvent = true;
                    reloadLocked();
                    cfg = sConfig;
                }
            }
        }
        return cfg;
    }

    /** 最近一次配置读到的来源；界面和钩子报告都拿它说话。*/
    public static String source() {
        return sSource;
    }

    /** 是否真读到过一份配置（Provider / adb 兜底 / 本地镜像任一）。*/
    public static boolean loaded() {
        return sLoaded;
    }

    /**
     * v670：上次读配置是否「一次都没读到」。界面用它区分「真没有设备」和「没读到配置」——
     * 后者显示「共 0 台」并不代表用户把设备删光了，此时保存会被写保护挡下。
     */
    public static boolean blindRead() {
        return sBlind;
    }

    /**
     * v675：把一份配置直接挂到本进程内存里（不落盘）。
     * 只在「Provider 写不进去 / 写进去读不回来」时给界面兜底用，免得用户连自己有几台设备都看不见。
     */
    public static void adoptInMemory(SimConfig cfg, String source) {
        if (cfg == null) return;
        synchronized (LOCK) {
            sConfig = cfg;
            sSource = source == null ? Consts.SOURCE_MIRROR : source;
            sLoaded = true;
            // 已经把一份具体内容摆上来了，就不再让 current() 反复去敲 Provider
            sRetriedSinceEvent = true;
            sMemoryOnly = true;
        }
        notifyListeners();
    }

    /** v677：当前这份配置是不是「只在内存、没落盘」——状态卡用它说实话，别让人以为已经存住了。*/
    private static volatile boolean sMemoryOnly;

    public static boolean memoryOnly() {
        return sMemoryOnly;
    }

    public static Context context() {
        return sAppContext;
    }

    public static void reload() {
        synchronized (LOCK) {
            // 外部事件（保存/通知）意味着数据又可能变了，重试额度重新给满
            sRetriedSinceEvent = false;
            reloadLocked();
        }
        notifyListeners();
    }

    /** 老版本单文件备份名，新版本仍认它（老用户第一次升级时不会「没有上一版」）。*/
    public static final String BACKUP_FILE = "devices.bak.json";

    /** v472 起保留 3 代：改错一轮能退一版，改错两三轮也还能捞回来。*/
    public static final int BACKUP_GENERATIONS = 3;

    private static java.io.File backupFile(Context ctx, int gen) {
        String name = gen <= 1 ? "devices.bak.1.json" : "devices.bak." + gen + ".json";
        return new java.io.File(ctx.getFilesDir(), name);
    }

    private static java.io.File legacyBackupFile(Context ctx) {
        return new java.io.File(ctx.getFilesDir(), BACKUP_FILE);
    }

    /** 现有备份，从新到旧；新格式一个都没有时退回老的单文件。*/
    public static java.util.List<java.io.File> backupFiles(Context ctx) {
        java.util.List<java.io.File> out = new java.util.ArrayList<>();
        if (ctx == null) return out;
        for (int g = 1; g <= BACKUP_GENERATIONS; g++) {
            java.io.File f = backupFile(ctx, g);
            if (f.isFile() && f.length() > 0) out.add(f);
        }
        if (out.isEmpty()) {
            java.io.File legacy = legacyBackupFile(ctx);
            if (legacy.isFile() && legacy.length() > 0) out.add(legacy);
        }
        return out;
    }

    /**
     * 保存前留一份上一版。以前写盘是直接覆盖的：拖错顺序、批量改错房间之后
     * 没有任何退路（语音表有备份，设备配置却没有）。这里只在内容确实变化时刷，
     * 免得同一条配置反复保存把真正有价值的上一版冲掉。
     */
    /**
     * v563：保存路径上的备份 —— 已知「上一版内容」，只做文件轮转，放后台。
     *
     * <p>首次保存（{@code prev == null}，本进程还没读过配置）时跳过：没有可备份的内容，
     * 也不值得为此在主线程再读一趟 Provider；下一次保存起就有上一版了。</p>
     */
    private static void backupAsync(Context ctx, String prev, String next) {
        if (ctx == null || prev == null || next == null) return;
        if (prev.trim().equals(next.trim())) return;
        final Context app = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        final String content = prev;
        BACKUP_EXEC.execute(() -> {
            try {
                rotateThenWrite(app, content);
            } catch (Throwable t) {
                Log.w("备份上一版配置失败（后台）: " + t);
            }
        });
    }

    /** 同步版备份：只在「恢复上一版」这种冷路径上用，它本来就要按顺序落盘。*/
    static void backupPrevious(Context ctx, String next) {
        try {
            ConfigChannel.Payload p = ConfigChannel.readConfigWithSource(ctx);
            if (!p.loaded() || p.json == null || p.json.trim().isEmpty()) return;
            if (p.json.trim().equals(next.trim())) return;
            rotateThenWrite(ctx, p.json);
        } catch (Throwable t) {
            Log.w("备份上一版配置失败: " + t);
        }
    }

    /** 把当前内容写进第 1 代，旧的往后挪：.1→.2、.2→.3、.3 丢掉。*/
    private static void rotateThenWrite(Context ctx, String json) throws java.io.IOException {
        // 老的单文件视作比 .1 更旧的一版，先并进 .2（.2 已有就直接丢）
        java.io.File legacy = legacyBackupFile(ctx);
        if (legacy.isFile()) {
            java.io.File g2 = backupFile(ctx, 2);
            if (g2.isFile() || !legacy.renameTo(g2)) legacy.delete();
        }
        backupFile(ctx, BACKUP_GENERATIONS).delete();
        for (int g = BACKUP_GENERATIONS - 1; g >= 1; g--) {
            java.io.File from = backupFile(ctx, g);
            if (!from.isFile()) continue;
            java.io.File to = backupFile(ctx, g + 1);
            if (!from.renameTo(to)) {
                // 改名失败（少见）：直接读出来覆盖写，别让轮转把备份弄丢
                try {
                    java.nio.file.Files.copy(from.toPath(), to.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (Throwable t) {
                    Log.w("备份轮转失败: " + t);
                }
            }
        }
        java.io.FileOutputStream fo = new java.io.FileOutputStream(backupFile(ctx, 1));
        try {
            fo.write(json.getBytes("UTF-8"));
        } finally {
            fo.close();
        }
    }

    /** 恢复指定那一版：写回配置通道，并让本进程立刻读到。返回设备数，-1 表示失败。
     *  恢复前先把当前配置留成新的一版，所以「恢复」这一步本身也能再撤回来。*/
    public static int restoreBackupFile(Context ctx, java.io.File f) {
        if (ctx == null || f == null) return -1;
        try {
            if (!f.isFile() || f.length() == 0) return -1;
            byte[] buf = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            } finally {
                in.close();
            }
            String json = new String(buf, "UTF-8");
            SimConfig parsed = SimConfig.parse(json);
            if (parsed == null) return -1;
            backupPrevious(ctx, parsed.toJsonString());
            if (!ConfigChannel.writeConfig(ctx, parsed.toJsonString())) return -1;
            synchronized (LOCK) {
                sConfig = parsed;
                sSource = Consts.SOURCE_PROVIDER;
                sLoaded = true;
            }
            Log.w("已恢复上一版配置，设备数=" + parsed.size());
            return parsed.size();
        } catch (Throwable t) {
            Log.w("恢复上一版配置失败: " + t);
            return -1;
        }
    }

    /**
     * v670：没见过真数据时，拒绝用「0 台」覆盖米家进程里的配置。
     *
     * <p>Provider 不可达且本地无镜像时内存里是空配置，界面显示「共 0 台」。这时候
     * 用户随手一个动作（拖排序、批量启停、改一下开关）就会走保存：写入把真配置盖成空的，
     * 而备份那边因为 sLastWritten 是 null 直接跳过 —— 一次点击就静默清库。
     * 所以只要这台进程一次都没成功读到过配置，就不允许把空配置写盘。
     */
    private static boolean isModuleProcess(Context ctx) {
        try {
            return ctx != null && Consts.MODULE_PACKAGE.equals(ctx.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * v678：米家进程里的保存 —— 降级成「字段级合并」。
     *
     * <p>宿主内存里的配置不可信（冷启动常读到 0 台、或读到一份旧镜像），拿它整份覆盖
     * 就等于用陈旧快照覆盖真配置。这里只把宿主真正会改的东西交上去：
     * 每台设备的 {@code cardSize}、以及宿主新建的设备；删设备一律不认（删只在模块界面做）。
     */
    private static boolean saveFromHost(Context ctx, SimConfig config) {
        try {
            org.json.JSONArray upsert = new org.json.JSONArray();
            for (SimDevice d : config.devices) {
                // v679：不要求 isValid —— 只缺 cardSize 的设备也要能同步过去
                if (d == null || d.did == null || d.did.trim().isEmpty()) continue;
                try {
                    upsert.put(d.toJson());
                } catch (Throwable ignored) {
                }
            }
            org.json.JSONObject sizes = new org.json.JSONObject();
            if (config.realCardSizes != null) {
                for (java.util.Map.Entry<String, Integer> e : config.realCardSizes.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) sizes.put(e.getKey(), e.getValue());
                }
            }
            org.json.JSONObject payload = new org.json.JSONObject();
            payload.put("upsert", upsert);
            payload.put("realCardSizes", sizes);
            boolean ok = ConfigChannel.mergeConfig(ctx, payload.toString());
            if (ok) {
                synchronized (LOCK) {
                    sConfig = config;
                    sSource = Consts.SOURCE_PROVIDER;
                    sLoaded = true;
                    sBlind = false;
                }
                Log.d("宿主侧改动已合并落盘：提交 " + upsert.length() + " 台（不删任何设备）");
            } else {
                sLastSaveError = "宿主合并写失败：" + ConfigChannel.lastPutError();
                Log.w(sLastSaveError);
            }
            return ok;
        } catch (Throwable t) {
            sLastSaveError = "宿主合并写异常：" + t;
            Log.w(sLastSaveError);
            return false;
        }
    }

    private static boolean isBlindEmptyWrite(SimConfig config) {
        return sBlind && (config == null || config.devices == null || config.devices.isEmpty());
    }

    /** 界面保存入口：写盘 + 让本进程立刻看到。*/
    public static boolean save(Context ctx, SimConfig config) {
        if (ctx == null || config == null) return false;
        beginSaveAttempt();
        // v678：宿主进程（米家）没有「整份写」的资格，只能提交改动。
        // 这条堵的是实测里的清空链路：进入米家 → 卡片尺寸钩子 → save(宿主那份 0 台) → 全清。
        if (!isModuleProcess(ctx)) {
            return saveFromHost(ctx, config);
        }
        if (isBlindEmptyWrite(config)) {
            sLastSaveError = BLIND_REJECT;
            Log.w("拒写空配置：" + sLastSaveError);
            return false;
        }
        config.version = SimConfig.CURRENT_VERSION;
        config.updatedAt = System.currentTimeMillis();
        // v484：结构可能被原地改过（批量启停、改房间），显式让启用列表缓存失效；
        // 即使某处漏掉 updatedAt 也会因为 stamp 变化重算，这里是双保险。
        config.invalidateEnabledCache();
        final String json = config.toJsonString();
        // v676：toJsonString 的兜底是 "{}"，一旦序列化真炸了就会把「一片空」写进盘，
        // 米家侧随即读到 0 台。宁可这次保存失败，也不能拿空配置覆盖盘上那份。
        if (config.size() > 0 && SimConfig.parse(json).size() == 0) {
            sLastSaveError = "序列化失败：内存里 " + config.size() + " 台，序列化出来是 0 台（"
                    + json.length() + " 字节）";
            Log.w(sLastSaveError);
            return false;
        }
        // v563：备份不再为拿旧内容读一趟 Provider，也不再在调用线程上做文件轮转
        backupAsync(ctx, sLastWritten, json);
        boolean ok = ConfigChannel.writeConfig(ctx, json, config.size() == 0);
        if (ok) {
            sLastWritten = json;
            sBlind = false;
            sMemoryOnly = false;
            synchronized (LOCK) {
                sConfig = config;
                sSource = Consts.SOURCE_PROVIDER;
                sLoaded = true;
                sRetriedSinceEvent = false;
            }
            Log.d("配置已保存，设备数=" + config.size());
        } else {
            String put = ConfigChannel.lastPutError();
            String mirror = ConfigChannel.lastMirrorError();
            sLastSaveError = "Provider " + (put == null ? "未收单" : put)
                    + "；本地镜像 " + (mirror == null ? "也写不进去" : mirror);
            Log.w("配置写入失败：" + sLastSaveError);
        }
        return ok;
    }

    /** v675：最近一次保存失败的原因（成功时为空）。界面失败提示用它说人话。*/
    private static volatile String sLastSaveError;

    /** 「这次进程没读到过配置，为防清空被拒写」—— 同步、异步两条入口共用同一句原文。*/
    private static final String BLIND_REJECT =
            "这次进程没读到过配置，为防清空被拒写（去「配置自检与修复」看哪条通道坏了）";

    /**
     * 夜间自查第 17 轮：**一次保存尝试开始，上一次的原因一律作废**。
     *
     * <p>这一格是全局的、谁都能写（v678 起界面侧拒绝也往里写原因）。以前只有同步 {@code save()}
     * 在开头清它，异步入口 {@code saveAsync} 的「这次进程没读到过配置 → 拒写」分支既不写原因、
     * 也不清旧的：于是用户点复制/保存失败时，{@code Ui.saveFail} 读到的是<b>上一次无关动作</b>
     * 留下的原因（比如上一轮的「要写的 HA 映射是空的（0 条规则）」），而真正的毛病是通道坏了 ——
     * 教训 6、8 说的「用一句话盖住、指错方向」。</p>
     *
     * <p>所以清空点提到「尝试开始」：同步、异步两条入口都先调这里，拒写分支再写自己的原因。
     * 没有原因可写时不冒充，界面自己退回「配置通道不可用」。</p>
     */
    public static void beginSaveAttempt() {
        sLastSaveError = null;
    }

    public static String lastSaveError() {
        return sLastSaveError;
    }

    /**
     * v678：界面侧自己判定的失败原因（不是写盘失败，但用户看到的同样是「没成功」）。
     *
     * <p>以前这类失败一律掉进「配置通道不可用（模块未生效或被禁用）」，
     * 把「一台都没找到」说成了「通道坏了」，指错方向。
     */
    public static void noteUiFailure(String reason) {
        sLastSaveError = reason;
    }

    /** v581：异步保存完成回调（在主线程回调）。*/
    public interface SaveCb {
        void done(boolean ok);
    }

    /**
     * v581：保存挪到后台线程，界面线程只做「内存态替换」。
     *
     * <p>原来点保存时在主线程同步跑 {@code toJsonString()} + 跨进程 {@code writeConfig}：
     * 整份配置（每台设备都带着 haMap 文本）序列化一遍再交给 Provider 落盘，设备几十台时
     * 按钮会明显顿一下。现在内存里的 {@code sConfig} 立刻换成新对象（界面马上读到新值），
     * 序列化 + 落盘排到单线程队列里按顺序做，完成后在主线程回调结果。
     *
     * <p>失败时内存态已经是新的了 —— 只影响「米家进程能不能看到这次修改」，
     * 所以回调里必须提示保存失败，不能让用户以为已经生效。
     */
    public static void saveAsync(Context ctx, SimConfig config, SaveCb cb) {
        // 夜间自查第 17 轮：先作废上一次的原因。这个入口的「拒写」分支不会走到 save()，
        // 以前就不清也不写，界面读到的是上一次无关动作留下的原因（指错方向）。
        beginSaveAttempt();
        if (ctx == null || config == null) {
            if (cb != null) cb.done(false);
            return;
        }
        if (isBlindEmptyWrite(config)) {
            Log.w("拒写空配置（异步）：这次进程没读到过配置，写入会把米家进程里的设备清空");
            sLastSaveError = BLIND_REJECT;
            if (cb != null) cb.done(false);
            return;
        }
        final Context appCtx = ctx.getApplicationContext() == null ? ctx : ctx.getApplicationContext();
        config.version = SimConfig.CURRENT_VERSION;
        config.updatedAt = System.currentTimeMillis();
        config.invalidateEnabledCache();
        synchronized (LOCK) {
            sConfig = config;
            sSource = Consts.SOURCE_PROVIDER;
            sLoaded = true;
            sRetriedSinceEvent = false;
        }
        try {
            SAVE_QUEUE.execute(new Runnable() {
                @Override
                public void run() {
                    boolean ok;
                    try {
                        ok = save(appCtx, config);
                    } catch (Throwable t) {
                        Log.e("配置保存失败", t);
                        ok = false;
                    }
                    final boolean result = ok;
                    if (cb != null) {
                        new android.os.Handler(android.os.Looper.getMainLooper())
                                .post(new Runnable() {
                                    @Override
                                    public void run() {
                                        cb.done(result);
                                    }
                                });
                    }
                }
            });
        } catch (Throwable t) {
            Log.e("配置保存排队失败", t);
            if (cb != null) cb.done(false);
        }
    }

    /** 保存串行队列：两次快速保存不会互相插队，落盘顺序和点击顺序一致。*/
    private static final java.util.concurrent.ExecutorService SAVE_QUEUE =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "mijia-config-save");
                    t.setDaemon(true);
                    return t;
                }
            });

    public static void addListener(Runnable r) {
        synchronized (sListeners) {
            if (r != null && !sListeners.contains(r)) sListeners.add(r);
        }
    }

    /**
     * v374：界面发起「同步 HA 设备状态」。
     *
     * <p>只往 config.json 里写一个请求号，不自己拉 HA —— 回写必须落在米家进程的
     * 状态机上（见 {@link SimConfig#haSyncReq}）。写盘 + notifyChange 之后，
     * 米家进程的 HaSyncWatchdog 会在 300ms 内执行一次 {@code HaBridge.refreshNow}。
     *
     * <p>写回时用 {@link #saveQuiet} 语义：不弹「已保存」，也不改 updatedAt，
     * 因为这个请求不是用户改配置。
     */
    public static boolean requestHaSync(Context ctx) {
        if (ctx == null) return false;
        SimConfig cur = current();
        cur.haSyncReq = System.currentTimeMillis();
        String json = cur.toJsonString();
        boolean ok = ConfigChannel.writeConfig(ctx, json);
        if (ok) {
            synchronized (LOCK) {
                sSource = Consts.SOURCE_PROVIDER;
                sLoaded = true;
            }
            Log.d("已投递 HA 手动同步请求 #" + cur.haSyncReq);
        } else {
            Log.w("HA 手动同步请求投递失败：Provider 不可达");
        }
        return ok;
    }

    /**
     * 米家进程执行完手动同步后把请求号清零，避免下一次配置重载重复触发。
     *
     * <p>只改这一格、直接写盘，不 notify（这次是我们自己消费，不需要再惊动
     * 别的观察者；而且发通知会让队列里多一次无用重载）。读-改-写用最新文件内容，
     * 不要拿内存缓存反写，免得把界面刚保存的其它字段盖掉。
     */
    public static void consumeHaSyncRequest(Context ctx, long handled) {
        if (ctx == null) return;
        try {
            ConfigChannel.Payload p = ConfigChannel.readConfigWithSource(ctx);
            if (!p.loaded() || p.json == null) return;
            org.json.JSONObject o = new org.json.JSONObject(p.json);
            if (o.optLong("haSyncReq", 0L) != handled) return;   // 期间又来了新请求，别抹
            o.remove("haSyncReq");
            ConfigChannel.writeConfig(ctx, o.toString(2));
            synchronized (LOCK) {
                sConfig.haSyncReq = 0L;
            }
            Log.v("HA 手动同步请求 #" + handled + " 已消费");
        } catch (Throwable t) {
            Log.v("清除 HA 同步请求号失败: " + t);
        }
    }

    private static void notifyListeners() {
        List<Runnable> copy;
        synchronized (sListeners) {
            copy = new ArrayList<>(sListeners);
        }
        for (Runnable r : copy) {
            try {
                r.run();
            } catch (Throwable t) {
                Log.e("配置监听者回调异常", t);
            }
        }
    }


    /**
     * 这一趟读到的东西要不要换掉内存里那份。
     *
     * <p>v669–v678 那串事故里最贵的一条：一次「没读到」的重载把内存里 15 台换成 0 台，
     * 钩子侧立刻按 0 台注入，用户看到模拟设备全部消失，只能重进米家才回来。所以裁决写在
     * 一处，只认两个事实：这一趟到底读没读到东西、内存里原来有没有设备。</p>
     *
     * <ul>
     *   <li>读到了一份具体配置 —— 哪怕 0 台（用户真的删空了也走这里），都用它；</li>
     *   <li>一份都没读到（Provider 不可达、本地镜像也没了）—— 内存里那份非空配置原样留着，
     *       不拿「什么都没读到」冒充「配置是空的」；</li>
     *   <li>内存里本来也空 —— 照实给空，不伪造内容。</li>
     * </ul>
     *
     * @param before    这一趟之前内存里的那一份（可为 null）
     * @param read      这一趟解析出来的那一份（可为 null）
     * @param loadedNow 这一趟有没有读到内容（{@code ConfigChannel.Payload#loaded()}）
     * @return 真正该挂上去的那一份；{@code == read} 表示「换掉」，{@code == before} 表示「留着」
     */
    static SimConfig pickConfig(SimConfig before, SimConfig read, boolean loadedNow) {
        SimConfig empty = read == null ? SimConfig.empty() : read;
        if (loadedNow) return empty;
        if (before != null && before.size() > 0) return before;
        return empty;
    }

    /** v678：这一趟读到的结果是不是「明显不合理」，值得补读。*/
    private static boolean needsRetryRead(ConfigChannel.Payload p) {
        if (p == null || !p.loaded()) {
            // 从没读到过：冷启动，值得补
            return !sLoaded;
        }
        if (ConfigPreference.deviceCount(p.json) > 0) return false;
        // 读到 0 台：只有「本进程刚才还有设备」才说明这是异常，用户真删空时不补读
        SimConfig before = sConfig;
        return before != null && before.size() > 0;
    }

    private static void reloadLocked() {
        ConfigChannel.Payload p = ConfigChannel.readConfigWithSource(sAppContext);
        // v678：冷启动第一趟常撞在「米家进程比 Provider 先起来」上，读到 0 台或读不到。
        // 以前就这样认了 —— 米家侧于是注入 0 台（用户看到「模拟设备没被添加进来」），
        // 界面上那份 0 台再被钩子回写，就成了「全部清空」。这里只在「明显不合理」时补读两趟：
        // 本进程此前明明有设备，或者这一趟压根没读到。
        if (needsRetryRead(p)) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    Thread.sleep(attempt == 1 ? 120L : 320L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
                ConfigChannel.Payload again = ConfigChannel.readConfigWithSource(sAppContext);
                if (again == null) continue;
                p = again;
                if (!needsRetryRead(again)) {
                    Log.d("配置补读第 " + attempt + " 趟成功："
                            + ConfigPreference.deviceCount(again.json) + " 台");
                    break;
                }
            }
        }
        SwitchPerfProbe.onConfigReload(p.source);   // v421：切家庭窗口内的真实配置重载次数
        sSource = p.source;
        sLoaded = p.loaded();
        sBlind = !sLoaded;
        SimConfig parsed = SimConfig.parse(p.json);
        // v673：读到内容却解出 0 台 —— 先别信这个结果，逐条再解一遍。
        // 出现过的真实场景：整份 JSON 里某个字段把 org.json 弄崩，parse 兜底返回空配置，
        // 于是界面「共 0 台」而盘上其实有 15 台；导入多少次都看不见。
        if (sLoaded && parsed.size() == 0 && p.json != null && p.json.contains("\"devices\"")) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(p.json);
                java.util.List<SimDevice> loose = SimDevice.listFromJson(o.optJSONArray("devices"));
                if (!loose.isEmpty()) {
                    parsed.devices = loose;
                    Log.w("整份解析出 0 台，逐条兜底读出 " + loose.size() + " 台（备份与导出仍可用）");
                } else {
                    Log.w("配置里有 devices 但逐条也读不出来，长度=" + p.json.length()
                            + "，开头=" + p.json.substring(0, Math.min(120, p.json.length())));
                }
            } catch (Throwable t) {
                Log.w("配置逐条兜底解析失败: " + t);
            }
        }
        SimConfig before = sConfig;
        SimConfig chosen = pickConfig(before, parsed, sLoaded);
        if (chosen != parsed) {
            // 这一趟一份都没读到：内存里那份原样留着，别把 N 台换成 0 台
            Log.w("这一趟没读到任何配置，内存里那 " + chosen.size()
                    + " 台原样留着（注入按这份继续，等下一次读到再更新）");
        } else {
            repairAutoNames(parsed);
            repairFixedTypes(parsed);
        }
        parsed = chosen;
        sConfig = parsed;
        // 记下磁盘上的这一份，供下一次保存时做「上一版」备份，不再为备份多读一趟 Provider
        if (sLoaded && p.json != null && !p.json.trim().isEmpty()) sLastWritten = p.json;
        Log.setVerbose(parsed.verboseLog);
        // v671：只在镜像里读到内容（Provider 没起 / 米家 files 被清过）→ 顺手把这份回灌过去。
        // 回灌成功就等于自愈：下一次保存又能正常落进米家进程。
        if (sLoaded && Consts.SOURCE_MIRROR.equals(p.source)
                && p.json != null && !p.json.trim().isEmpty()) {
            final String heal = p.json;
            try {
                BACKUP_EXEC.execute(() -> {
                    try {
                        if (ConfigChannel.writeConfig(sAppContext, heal)) {
                            Log.d("本地镜像已回灌给 Provider（自愈）");
                        }
                    } catch (Throwable t) {
                        Log.w("镜像回灌失败: " + t);
                    }
                });
            } catch (Throwable ignored) {
            }
        }
        if (sLoaded && !Consts.SOURCE_MIRROR.equals(p.source)) {
            // 只有真从 Provider / adb 兜底读到的才配当镜像；拿镜像回灌自己没意义
            ConfigChannel.mirrorWrite(sAppContext, Consts.MIRROR_CONFIG, p.json);
        }
        if (sLoaded) {
            Log.v("读到配置：设备 " + parsed.size() + " 台，注入=" + parsed.injectEnabled + "，来源=" + p.source);
        } else {
            // 这条不是啰嗦，是「为什么首页没有假设备」的第一答案，所以不受 verboseLog 控制
            Log.w("没读到任何配置（Provider 不可达且本地无镜像），注入暂时空转；"
                    + "打开一次模块界面或到安全中心给本模块开自启动即可恢复");
        }
    }

    /**
     * 老版本把「#型号」直接写成了设备名。读到配置时把这种程序自动生成的名字
     * 按米家官方中文名纠正成「#中文名」；用户自己改过的名字不动。
     */
    private static void repairAutoNames(SimConfig cfg) {
        if (cfg == null || cfg.devices == null || cfg.devices.isEmpty()) return;
        for (SimDevice d : cfg.devices) {
            String fixed = DeviceNames.repair(sAppContext, d);
            if (fixed != null && !fixed.equals(d.name)) {
                Log.d("自动改名: " + d.did + " " + d.name + " → " + fixed);
                d.name = fixed;
            }
        }
    }

    /**
     * 读配置时按型号纠正接入类型：见 {@link Consts#fixedType(String)}。
     * 比如 xiaomi.waterheater.ymm9 以前被写成 ble，这里统一掰回 wifi，
     * 内存里的配置一改，注入层和界面看到的都是纠正后的值。
     */
    private static void repairFixedTypes(SimConfig cfg) {
        if (cfg == null || cfg.devices == null || cfg.devices.isEmpty()) return;
        for (SimDevice d : cfg.devices) {
            String fixed = Consts.fixedType(d.model);
            if (fixed != null && !fixed.equals(d.type)) {
                Log.d("纠正接入类型: " + d.model + " " + d.type + " → " + fixed);
                d.type = fixed;
            }
        }
    }

    /**
     * v562：配置变更回调和界面首屏都改走后台线程。
     *
     * <p>以前两条路都在主线程上 {@code ContentResolver.call} 拿整份 config.json 再 JSON 解析：
     * 米家进程写一次配置就会通知一次，界面正在滑动时来一发就是一次掉帧；
     * 二级页 onCreate 里的 {@code UiBackend.ensure} 也一样。这里统一挪到一条单线程上，
     * 顺带保证「多次通知」不会并发重载互相覆盖。</p>
     */
    private static final java.util.concurrent.ExecutorService RELOAD_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "config-reload");
                t.setDaemon(true);
                return t;
            });

    /** 后台重载一次配置（不阻塞调用线程）。*/
    public static void reloadAsync() {
        RELOAD_EXEC.execute(ConfigRepository::reload);
    }

    private static boolean observeChanges(Context ctx) {
        try {
            Handler handler = Looper.myLooper() != null ? new Handler(Looper.myLooper()) : new Handler(Looper.getMainLooper());
            ContentObserver observer = new ContentObserver(handler) {
                @Override
                public void onChange(boolean selfChange) {
                    Log.d("收到配置变更通知，转入后台重载");
                    reloadAsync();
                }
            };
            ctx.getContentResolver().registerContentObserver(ConfigChannel.uri(Consts.PATH_CONFIG), false, observer);
            return true;
        } catch (Throwable t) {
            Log.w("注册配置观察失败: " + t);
            return false;
        }
    }
}
