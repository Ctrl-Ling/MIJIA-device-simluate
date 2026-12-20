/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 13:05:00 +08:00
 */
package com.mijia.devicesim.core;

/**
 * 一键重启作用域内的宿主进程（root）。
 *
 * <p>LSPosed 改了作用域、或刚装完新版本后，宿主必须完全退出再进才会重新注入。
 * 以往只能在 LSPosed 里手动「强制停止」再开，这里把它做成一键：
 * 只做 {@code am force-stop} 干掉作用域里的全部宿主（米家、小爱各可能包名、万能遥控）。
 *
 * <p><b>刻意不自动拉起应用</b>：用户不需要重启完被弹出米家/小爱界面。
 * 下次用户自己打开它们时才加载新 Hook，效果一样且不打扰。
 *
 * <p>模块 App 自身没有 root 时 {@code su} 会失败，此时返回明确错误让用户去
 * 系统 root 管理器给本模块授权，绝不假装成功。
 *
 * <p><b>v644</b>：光发 {@code am force-stop} 不算数，发完必须复查 pid。旧写法用 {@code ;}
 * 串命令，{@code am} 报错也照样打印结尾哨兵，于是一路报「已重启」，而进程根本没死 ——
 * 表现就是「编辑完点重启，米家还是旧样子，只有从最近任务划掉重开才对」。现在逐包
 * force-stop → 多用户再停 → {@code kill -9} → 复查 pid，结论按 MISSING/DEAD/ALIVE 汇总。
 */
public final class ProcessRestarter {

    private ProcessRestarter() {
    }

    /**
     * v400：只探测 root 是否可用（不执行 force-stop），给配置导入后决定是否自动重启。
     * 和 {@link #restartAll()} 用同一套 su 查找 + 授权探测，口径一致；
     * 放调用方的后台线程执行（su 探测会阻塞几秒）。
     */
    public static Result hasRoot() {
        String su = findSu();
        if (su == null) {
            return Result.fail(MSG_NO_SU_AUTH);
        }
        return checkRoot(su);
    }

    /** root 提示统一口令：不点名具体的 root 管理器，也不重复解释。*/
    private static final String MSG_NO_SU_AUTH =
            "没有 root 权限（找不到 su）。请给「米家设备模拟」授权后重试。";

    /** 执行结果。ok=false 时 message 是可直接给用户看的原因。 */
    public static final class Result {
        public final boolean ok;
        public final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }

        static Result fail(String msg) {
            return new Result(false, msg);
        }

        static Result success(String msg) {
            return new Result(true, msg);
        }
    }

    /** 命令结尾的哨兵：只有整串命令跑完才会打印，用来区分「超时半途」和「真成功」。 */
    private static final String DONE = "__DS_RESTART_DONE__";

    /**
     * 重启整个作用域（小爱 + 米家 + 万能遥控）。调用方应放到后台线程，本方法会阻塞几秒。
     */
    public static Result restartAll() {
        return restart(allPackages(), true);
    }

    /**
     * 公共实现：探 root → （可选）写待重采标记 → 逐个 force-stop。
     *
     * @param packages 要停的包名
     * @param rescan   是否写 FLAG_RESCAN_REALDEVS（只有米家启动时才读它）
     */
    private static Result restart(String[] packages, boolean rescan) {
        String su = findSu();
        if (su == null) {
            return Result.fail(MSG_NO_SU_AUTH);
        }

        // 1) 先探一下 root 是否真的可用（授权弹窗还没点 / 没授权都会在这里露馅）
        Result auth = checkRoot(su);
        if (!auth.ok) return auth;

        // 2) 组装并执行命令
        // v351：force-stop 之前写一个「待重采」标记。米家下次被拉起、Hook 重新加载时
        // DeviceListHook 读到该标记，会主动重扫一遍真设备清单，确保重启后同步更新。
        // 标记路径是 root 可写的 /data/local/tmp 目录，和 realdevs.json 同源。
        StringBuilder cmd = new StringBuilder();
        cmd.append("mkdir -p ").append(Consts.ROOT_DIR).append(";");
        if (rescan) {
            cmd.append("date +%s%3N > ").append(Consts.ROOT_DIR).append('/')
                    .append(Consts.FLAG_RESCAN_REALDEVS).append(";");
        }
        cmd.append("for p in");
        for (String pkg : packages) cmd.append(' ').append(pkg);
        cmd.append("; do ");
        // v644：不再「发完 force-stop 就当成功」。旧写法用 `;` 串起来，am 报错也照样走到
        // 结尾哨兵，于是界面显示「已重启」而进程其实还活着（编辑后重启看不到变化就是这个）。
        // 现在逐个包：先看装没装 → force-stop → 看 pid 还在不在 → 多用户再停一遍 → kill -9
        // → 复查，最后把每个包的结局打成 MISSING / DEAD / ALIVE 供解析。
        cmd.append("if [ -z \"$(pm path $p 2>/dev/null)\" ]; then echo \"MISSING $p\"; continue; fi;");
        cmd.append("am force-stop $p >/dev/null 2>&1; sleep 0.4;");
        cmd.append("ids=$(pidof $p 2>/dev/null);");
        // 双开 / 分身 / 工作资料：进程跑在别的 user 下，默认 user 0 的 force-stop 杀不到
        cmd.append("if [ -n \"$ids\" ]; then for u in $(pm list users 2>/dev/null"
                + " | grep -o 'UserInfo{[0-9]*' | grep -o '[0-9]*'); do"
                + " am force-stop --user $u $p >/dev/null 2>&1; done; sleep 0.5;"
                + " ids=$(pidof $p 2>/dev/null); fi;");
        // 还被保活（厂商守护、前台服务、锁定的最近任务）就直接 kill -9
        cmd.append("if [ -n \"$ids\" ]; then kill -9 $ids >/dev/null 2>&1; sleep 0.4;"
                + " ids=$(pidof $p 2>/dev/null); fi;");
        cmd.append("if [ -n \"$ids\" ]; then echo \"ALIVE $p $ids\"; else echo \"DEAD $p\"; fi;");
        cmd.append("done;");
        cmd.append(" echo ").append(DONE);

        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{su, "-c", cmd.toString()});
            String out = readAll(p.getInputStream());
            String err = readAll(p.getErrorStream());
            boolean finished = waitFor(p, 30000);
            if (!finished) {
                return Result.fail("重启命令超时（授权弹窗可能还没确认）。请确认授权后重试。");
            }
            if (!out.contains(DONE)) {
                String detail = (err == null ? "" : err.trim());
                if (detail.length() > 200) detail = detail.substring(detail.length() - 200);
                return Result.fail("重启命令未执行完成。" + (detail.isEmpty() ? "" : "\n" + detail));
            }
            return judge(out);
        } catch (Throwable t) {
            return Result.fail("执行失败：" + t);
        } finally {
            if (p != null) try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * v644：解析逐个包的结局。
     *
     * <p>{@code ALIVE} 意味着 force-stop、多用户 force-stop、kill -9 三步全没杀掉 —— 这种
     * 情况绝不能报成功，否则用户看到「已重启」却怎么都不生效，只会以为是配置没写进去。
     * 一个包都没停掉时同理：先把「作用域没勾 / 包名不对」的真相说出来。
     */
    private static Result judge(String out) {
        int dead = 0;
        int missing = 0;
        StringBuilder alive = new StringBuilder();
        for (String raw : out.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("DEAD ")) {
                dead++;
            } else if (line.startsWith("MISSING ")) {
                missing++;
            } else if (line.startsWith("ALIVE ")) {
                String[] t = line.split("\\s+");
                if (t.length < 2) continue;
                if (alive.length() > 0) alive.append('、');
                alive.append(t[1]);
                if (t.length > 2) alive.append("(pid ").append(t[2]).append(')');
            }
        }
        if (alive.length() > 0) {
            return Result.fail("这些应用杀不掉：" + alive
                    + "。系统可能做了保活，或它装在分身/工作资料里，请手动在最近任务里划掉再打开。");
        }
        if (dead == 0) {
            return Result.fail("作用域里一个应用都没停掉（未安装 " + missing
                    + " 个）。确认 LSPosed 作用域勾了米家、且包名与本机一致。");
        }
        return Result.success("已停止 " + dead + " 个应用进程"
                + (missing > 0 ? "，跳过未安装 " + missing + " 个" : ""));
    }

    /**
     * 要杀的进程：作用域里的全部宿主——米家、小爱各可能包名、万能遥控（v470 起抓红外码的是它）。
     * 提示文案里不点具体应用名：作用域随时会扩，文案跟着列容易过期。
     * 不存在的包 force-stop 只是报错，无害。模块自身不在此列：重启界面进程等于自杀。
     */
    private static String[] allPackages() {
        String[] voice = Consts.VOICE_PACKAGES;
        String[] all = new String[voice.length + 2];
        System.arraycopy(voice, 0, all, 0, voice.length);
        all[voice.length] = Consts.TARGET_PACKAGE;
        all[voice.length + 1] = Consts.IR_REMOTE_PACKAGE;
        return all;
    }

    private static Result checkRoot(String su) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{su, "-c", "id -u"});
            String out = readAll(p.getInputStream());
            readAll(p.getErrorStream());
            if (!waitFor(p, 6000)) {
                return Result.fail("等待 root 授权超时。确认授权弹窗后重试。");
            }
            if (out == null || !"0".equals(out.trim())) {
                return Result.fail("没有 root 权限（id -u=" + (out == null ? "空" : out.trim())
                        + "）。请给「米家设备模拟」授权后重试。");
            }
            return Result.success("");
        } catch (Throwable t) {
            return Result.fail("检查 root 失败：" + t);
        } finally {
            if (p != null) try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
    }

    /** su 常见安装位置都试一遍，兼容 Magisk / KernelSU / 老旧系统。 */
    private static String findSu() {
        String[] candidates = {"su", "/system/xbin/su", "/system/bin/su", "/sbin/su", "/vendor/bin/su"};
        for (String c : candidates) {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{c, "-c", "true"});
                boolean done = waitFor(p, 3000);
                if (done && p.exitValue() == 0) return c;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean waitFor(Process p, long timeoutMs) {
        try {
            return p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 读干一个流，避免缓冲区满了把子进程卡死。 */
    private static String readAll(java.io.InputStream in) {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (sb.length() < 8192) sb.append(new String(buf, 0, n, "UTF-8"));
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }
}
