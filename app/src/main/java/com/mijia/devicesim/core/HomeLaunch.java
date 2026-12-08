/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 14:32:36 +08:00
 */
package com.mijia.devicesim.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.concurrent.TimeUnit;

/**
 * v463：米家进程探活 + 拉起（「米家不在就自动拉起」开关的实现）。
 *
 * <p>为什么需要它：控制命令只能由米家进程执行（宿主 API 和模拟写通道的副作用都在那边），
 * 米家被 MIUI 杀进后台后命令会一直躺在 cmd.json 里。打开开关后，Provider 收单时先探活，
 * 真的没跑才拉起——米家在跑时绝不动它，避免每条命令都把米家顶到前台。
 *
 * <p>为什么探活用 root：普通应用读不到别的 uid 的 /proc（pidof 对米家永远返回空），
 * 只能走 {@code su -c pidof}。探活失败（su 没授权、命令超时）一律按「不确定」处理，
 * 不确定就不拉起——宁可让命令多躺一会儿，也不要在用户面前乱跳界面。
 */
public final class HomeLaunch {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String PKG = Consts.TARGET_PACKAGE;
    private static final String LAUNCHER = "com.xiaomi.smarthome/.SmartHomeMainActivity";
    private static final long TIMEOUT_MS = 3000L;

    private HomeLaunch() {
    }

    public enum State { ALIVE, DEAD, UNKNOWN }

    /** 探活：root 下 pidof，拿到 pid 就是活着；明确没有才是 DEAD；其它一律 UNKNOWN。*/
    public static State probe() {
        String out = exec(new String[]{"su", "-c", "pidof " + PKG + " || echo NONE"});
        if (out == null) return State.UNKNOWN;
        String s = out.trim();
        if (s.isEmpty()) return State.UNKNOWN;
        if (s.contains("NONE")) return State.DEAD;
        return s.matches("\\d+([\\s\\n]+\\d+)*") ? State.ALIVE : State.UNKNOWN;
    }

    /** 拉起米家；只有 probe 明确 DEAD 时调用方才该进来。返回是否启动成功。*/
    public static boolean start() {
        String out = exec(new String[]{"su", "-c", "am start -n " + LAUNCHER});
        if (out == null) return false;
        // am start 成功时会打印 "Starting: Intent {...}"；被拒/不存在会带 Error/Exception
        return out.contains("Starting:") && !out.contains("Error:");
    }

    private static String exec(String[] cmd) {
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                p.destroy();
                return null;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            InputStream in = p.getInputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), UTF8);
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
    }
}
