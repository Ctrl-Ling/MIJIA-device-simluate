package com.mijia.devicesim.core;

/**
 * 静默关闭资源。
 *
 * <p>v509 收口：{@code finally} 里关闭 Cursor / SQLiteDatabase 的样板
 * （{@code if (c != null) try { c.close(); } catch (Throwable ignored) {}}）
 * 在 {@code SceneTcaDataHook}、{@code SceneTcaSeedHook} 里重复了七次。
 *
 * <p>关闭失败在这里一律吞掉：这个 finally 都在 catch 之后执行，真正的失败原因已经记过日志，
 * 让 close 的异常冒出来只会盖住原始错误。
 */
public final class Quiet {

    private Quiet() {
    }

    /** 依次关闭，null 与异常都跳过。*/
    public static void close(AutoCloseable... resources) {
        if (resources == null) return;
        for (AutoCloseable c : resources) {
            if (c == null) continue;
            try {
                c.close();
            } catch (Throwable ignored) {
                // 见类注释：不覆盖上层的失败原因
            }
        }
    }
}
