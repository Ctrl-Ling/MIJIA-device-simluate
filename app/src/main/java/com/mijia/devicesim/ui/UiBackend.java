/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-10 12:28:06 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.net.Uri;

import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.R;
import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.hook.ActivationProbe;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;

/**
 * 界面这一侧的公共底座：初始化配置缓存、保存并生效、读钩子侧回传的报告、
 * 以及和「文件」SAF 选择器打交道时需要的读写。
 *
 * <p>界面进程不 hook 任何东西，它只当 Provider 的客户端；
 * 所有「改完立刻生效」靠的是 {@link ConfigRepository#save} 之后的 notifyChange。
 */
final class UiBackend {

    private UiBackend() {
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static volatile boolean sInited;

    /**
     * 每个 Activity 的 onCreate 先调这个。
     *
     * <p>v562：以前每次进二级页都会再 {@code reload()} 一次，而它是一条同步跨进程读
     * （ContentResolver.call 拿整份 config.json 再解析），米家进程忙的时候就是白屏几百毫秒。
     * 现在只保证「有一份可用的配置」：没初始化过就初始化（那是真的没有数据），
     * 已经初始化过就直接用缓存 —— 外部改动本来就有 ContentObserver 在后台重载并通知。</p>
     */
    static void ensure(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (!sInited) {
            ConfigRepository.init(app);
            sInited = true;
        } else if (!ConfigRepository.loaded()) {
            // 上次一份都没读到（Provider 没起来）：这次再试一趟，成功与否由后续读取决定
            ConfigRepository.reloadAsync();
        }
    }

    static SimConfig config() {
        return ConfigRepository.current();
    }

    /** 保存 = 写 Provider + 触发米家进程重载；返回 false 说明 Provider 不通。*/
    static void saveAsync(Context ctx, SimConfig cfg, ConfigRepository.SaveCb cb) {
        ConfigRepository.saveAsync(ctx, cfg, cb);
    }

    static boolean save(Context ctx, SimConfig cfg) {
        return ConfigRepository.save(ctx, cfg);
    }

    /** 放弃未保存的修改：直接从数据源重载，不做任何本地回滚逻辑。*/
    static void revert(Context ctx) {
        ConfigRepository.reload();
    }

    /** 框架是否真的在给本模块下钩子（自挂探针）。*/
    static boolean moduleActive() {
        return ActivationProbe.isActive();
    }

    /**
     * 小爱进程语音 Hook 是否实测工作：读调用流水里 ASR/VOICE 记录条数。
     * 小爱的 Hook 跑在 com.miui.voiceassist 进程，和米家那份 report 完全独立，
     * 米家 report 停在旧版不影响语音；所以状态卡必须单独显示这一路。
     */
    static int voiceCaptures(Context ctx) {
        try {
            String raw = ConfigChannel.readCallLog(ctx);
            if (raw == null || raw.isEmpty()) return 0;
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            int n = 0;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String op = o.optString("op", "");
                if ("ASR".equals(op) || "VOICE".equals(op)) n++;
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Provider 是否可达；不可达时界面写不进配置，Hook 侧也读不到。*/
    static boolean providerAlive(Context ctx) {
        return ConfigChannel.providerAlive(ctx);
    }

    /**
     * 喊米家那几个进程重读一次配置。
     *
     * <p>为什么界面上要主动喊：MIUI 的自启动管控不让米家把本模块进程拉起来，
     * 冷启动时米家那边读配置会失败。而用户能打开这个界面，说明模块进程此刻是活的，
     * 这一嗓子 notifyChange 过去，米家侧的 ContentObserver 就会重新读一趟 ——
     * 读得到就注入，读不到也有本地镜像兜着，不需要任何定时器。
     */
    static boolean wakeHost(Context ctx) {
        return ConfigChannel.notifyConfigChanged(ctx);
    }

    /** 米家进程上报的那份钩子报告；还没上报过（返回 null）就说明模块没进米家进程。*/
    static org.json.JSONObject hostReport(Context ctx) {
        String raw = ConfigChannel.readReport(ctx);
        if (raw == null) return null;
        try {
            org.json.JSONObject o = new org.json.JSONObject(raw);
            return o.has("process") ? o : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 本模块 apk 的版本名，用来判断米家侧那份报告是不是旧版留下的。
     *
     * <p>v567：加一级缓存。状态卡每跳（原来 3 秒）都会问一次，而版本名在一个进程里
     * 不可能变 —— 等于每 3 秒白敲一次 PackageManager。</p>
     */
    private static volatile String sModuleVersion;

    static String moduleVersion(Context ctx) {
        String cached = sModuleVersion;
        if (cached != null) return cached;
        String v;
        try {
            v = ctx.getPackageManager().getPackageInfo(Consts.MODULE_PACKAGE, 0).versionName;
        } catch (Throwable t) {
            return "?";   // 取不到就别缓存，下次再试
        }
        if (v != null) sModuleVersion = v;
        return v == null ? "?" : v;
    }

    /**
     * 米家侧到底读到了什么，一行说清楚。
     * 数据全部来自 Hook 进程写进 Provider 的报告，界面只是转述，不猜。
     */
    static String hostStatus(Context ctx) {
        // 本机版本永远显示当前 APK，这是唯一权威；不能用米家 report 里的版本号，
        // 那份是米家进程启动那一刻的旧 Hook 版本，用户装了新版没重启米家就会一直显示旧号。
        String mine = moduleVersion(ctx);
        StringBuilder head = new StringBuilder();
        head.append("本机模块版本：").append(mine).append("（当前已安装）");

        org.json.JSONObject r = hostReport(ctx);
        if (r == null) return head.append("\n").append(ctx.getString(R.string.msg_host_missing_report)).toString();
        String source = r.optString("configSource", Consts.SOURCE_NONE);
        String reported = r.optString("moduleVersion", "?");
        StringBuilder sb = new StringBuilder(head);
        sb.append("\n米家进程 Hook：");
        if (!"?".equals(mine) && !mine.equals(reported)) {
            sb.append("报告版本 ").append(reported).append("（旧进程，到「更多」点「重启作用域」后会更新为 ")
                    .append(mine).append("）。此版本差不影响小爱语音。");
        } else {
            sb.append("已是当前版本 ").append(reported);
        }
        sb.append("\n").append(ctx.getString(R.string.lbl_host_report)).append("：")
                .append(ctx.getString(R.string.lbl_host_source)).append('=')
                .append(Labels.sourceText(ctx, source)).append("　")
                .append(ctx.getString(R.string.lbl_host_devices)).append('=')
                .append(r.optInt("injectDevices")).append(" 台　")
                .append("注入开关=").append(r.optInt("injectEnabled", 1) == 1 ? "开" : "关").append("　")
                .append(ctx.getString(R.string.lbl_process)).append("：").append(r.optString("process"));
        if (Consts.SOURCE_NONE.equals(source)) {
            sb.append('\n').append(ctx.getString(R.string.msg_host_none));
        } else if (Consts.SOURCE_MIRROR.equals(source)) {
            sb.append('\n').append(ctx.getString(R.string.msg_host_mirror));
        }
        return sb.toString();
    }

    /** v564：已经读过报告时直接用这份算，别再为同一份报告再走一趟 Provider。*/
    static long capturedAt(org.json.JSONObject r) {
        return r == null ? 0L : r.optLong("capturedAt", 0L);
    }

    /**
     * 状态卡第三行：只报本机版本号。
     * 不再挂「（当前已安装）」——那是废话；只在米家进程 Hook 版本和本机不一致时，
     * 才提示重启米家，让新版本的代码注入进去。
     */
    static String localVersionLine(Context ctx) {
        return localVersionLine(ctx, hostReport(ctx));
    }

    /** v564 重载：传入已读到的报告，避免状态卡为同一份 report 连续读三遍。*/
    static String localVersionLine(Context ctx, org.json.JSONObject r) {
        String mine = moduleVersion(ctx);
        StringBuilder sb = new StringBuilder("本地模块版本：").append(mine);
        String reported = r == null ? null : r.optString("moduleVersion", "?");
        if (reported != null && !"?".equals(mine) && !mine.equals(reported)) {
            sb.append("（与米家进程 Hook 版本 ").append(reported)
                    .append(" 不一致，请到「更多」点「重启作用域」）");
        }
        return sb.toString();
    }

    /**
     * 状态卡第四行：米家侧上报。字段跟旧版一模一样，只是改成缩进对齐的两行，
     * 避免「注入开关」被换行拆成「注入开 / 关=开」那种读不通的样子。
     */
    static String hostReportLine(Context ctx) {
        return hostReportLine(ctx, hostReport(ctx));
    }

    /** v564 重载：用调用方已经读到的报告。*/
    static String hostReportLine(Context ctx, org.json.JSONObject r) {
        if (r == null) {
            return ctx.getString(R.string.lbl_host_report) + "：—（米家侧还没有上报）";
        }
        String source = r.optString("configSource", Consts.SOURCE_NONE);
        StringBuilder sb = new StringBuilder();
        sb.append(ctx.getString(R.string.lbl_host_report)).append("：\n")
                .append(ctx.getString(R.string.lbl_host_source)).append('=')
                .append(Labels.sourceText(ctx, source)).append("　")
                .append(ctx.getString(R.string.lbl_host_devices)).append('=')
                .append(r.optInt("injectDevices")).append(" 台").append('\n')
                .append("注入开关=").append(r.optInt("injectEnabled", 1) == 1 ? "开" : "关")
                .append("　").append(ctx.getString(R.string.lbl_process)).append('=')
                .append(r.optString("process"));
        if (Consts.SOURCE_NONE.equals(source)) {
            sb.append('\n').append(ctx.getString(R.string.msg_host_none));
        } else if (Consts.SOURCE_MIRROR.equals(source)) {
            sb.append('\n').append(ctx.getString(R.string.msg_host_mirror));
        }
        return sb.toString();
    }

    /**
     * 米家进程是否真的被钩住了：以它自己上报的那份报告为准 ——
     * 报告里有 process 字段就说明模块代码在米家进程里跑过，版本号对得上就说明是当前这份 apk。
     *
     * <p>为什么不能只看 {@link #moduleActive()}：那个探针查的是「框架有没有给本模块自己的进程下钩子」，
     * 作用域里只勾米家、没勾模块自身时它永远是 false，可注入其实完全正常。两个信号各说各的，
     * 混成一个就会把「其实好用」的界面写成「未生效」。
     */
    static boolean hostInjected(Context ctx) {
        return injected(hostReport(ctx), moduleVersion(ctx));
    }

    /** v564 重载：报告与版本号都由调用方给（版本号在状态卡里也只查一次包信息）。*/
    static boolean injected(org.json.JSONObject r, String mine) {
        if (r == null) return false;
        String reported = r.optString("moduleVersion", "?");
        return "?".equals(mine) || mine.equals(reported);
    }

    /** 界面进程自己这侧读到了什么：一行说清楚，用来和米家侧那份对照。
     * 两侧都写在同一个 Provider 后面，但进程不同、能不能拉起彼此也不同，
     * 对照着看才知道卡在哪一层。
     */
    static String localStatus(Context ctx) {
        SimConfig cfg = ConfigRepository.current();
        StringBuilder sb = new StringBuilder();
        sb.append(ctx.getString(R.string.lbl_local_report)).append("：")
                .append(ctx.getString(R.string.lbl_host_source)).append('=')
                .append(Labels.sourceText(ctx, ConfigRepository.source())).append("　")
                .append(ctx.getString(R.string.lbl_devices)).append('=').append(cfg.size()).append(" 台");
        if (!ConfigRepository.loaded()) {
            sb.append("\n").append(ctx.getString(R.string.msg_local_none));
        }
        return sb.toString();
    }

    /**
     * 小爱是否装了：装了却「未生效」才是提醒勾作用域，没装就该直接说没装
     * —— 以前两种情况共用一句「勾小爱作用域」，没装小爱的机器上等于指错方向。
     */
    static boolean voiceInstalled(Context ctx) {
        if (ctx == null) return false;
        for (String pkg : Consts.VOICE_PACKAGES) {
            try {
                ctx.getPackageManager().getPackageInfo(pkg, 0);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 目标 App 是否装了：没装的话提示用户先去装米家。*/
    static boolean targetInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(Consts.TARGET_PACKAGE, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /* ---------- 文件读写（SAF Uri） ---------- */

    /**
     * v567：后台写文件，写完回主线程报告结果。
     *
     * <p>整份配置、语音表 JSON/CSV、型号库 spec 汇总都是几百 KB 起，以前都在
     * {@code onActivityResult} 里同步写 SAF 流 —— 目标在云盘或慢速 SD 卡上时界面就僵住。
     * 诊断包那条链路早已后台化，这里补上其余几处。</p>
     */
    static void writeTextAsync(final Context ctx, final Uri uri, final String text,
                               final java.util.function.Consumer<Boolean> then) {
        if (ctx == null || uri == null || text == null) {
            if (then != null) then.accept(false);
            return;
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Bg.io("export-writer", () -> {
            final boolean ok = writeText(app, uri, text);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (then != null) then.accept(ok);
            });
        });
    }

    static boolean writeText(Context ctx, Uri uri, String text) {
        if (ctx == null || uri == null || text == null) return false;
        try (OutputStream out = ctx.getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) return false;
            out.write(text.getBytes(UTF8));
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * v564：带体积上限的读取。超限时置 {@code tooLarge[0] = true} 并返回 null ——
     * 导入是一份外部文件，以前整份读进内存、在主线程解析，选错一个几十 MB 的文件就 ANR。
     */
    static String readTextCapped(Context ctx, Uri uri, long maxBytes, boolean[] tooLarge) {
        if (ctx == null || uri == null) return null;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            if (in == null) return null;
            byte[] buf = new byte[16384];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (maxBytes > 0 && total > maxBytes) {
                    if (tooLarge != null && tooLarge.length > 0) tooLarge[0] = true;
                    return null;
                }
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), UTF8);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * v565：导入类文件统一的读法 —— 后台线程读、带回体积上限、读完回主线程。
     *
     * <p>首页的配置导入在 v564 已经这么做了，语音表、可读表、设备库 spec 三个入口还留在
     * 「主线程一次读完整个文件」的老写法上：这几处同样是文件选择器给的任意文件，
     * 选错一个大包就会把界面钉住。</p>
     */
    static final long IMPORT_MAX_BYTES = 2L * 1024 * 1024;

    static void readImportText(final Context ctx, final Uri uri, final long maxBytes,
                               final java.util.function.Consumer<String> ok,
                               final Runnable tooLarge) {
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        Bg.io("import-reader", () -> {
            final boolean[] big = new boolean[1];
            final String text = readTextCapped(ctx, uri, maxBytes, big);
            h.post(() -> {
                if (big[0]) {
                    if (tooLarge != null) tooLarge.run();
                    return;
                }
                if (ok != null) ok.accept(text);
            });
        });
    }

    /** 超限时统一说这句话，免得几个页面几种说法。*/
    static String tooLargeText(long maxBytes) {
        long mb = Math.max(1L, maxBytes / (1024 * 1024));
        return "文件太大（超过 " + mb + "MB），先确认有没有选错文件";
    }

    /** 导出文件名带上时间，省得每次覆盖。*/
    static String stamp() {
        return TimeFmt.stamp(System.currentTimeMillis());
    }

    static String timeText(long ts) {
        if (ts <= 0) return "—";
        return TimeFmt.shortSec(ts);
    }

    /** Hook 侧回传的两份 JSON（报告 / 调用流水）：界面进程自己那份内存是空的，只能读 Provider。*/
    static String readReport(Context ctx) {
        String s = ConfigChannel.readReport(ctx);
        return s == null ? "{}" : s;
    }

    static String readCallLog(Context ctx) {
        String s = ConfigChannel.readCallLog(ctx);
        return s == null ? "[]" : s;
    }
}
