package com.mijia.devicesim.core;

import java.lang.reflect.Method;

/**
 * 调试开关：从系统属性读 {@code persist.*} 标志。
 *
 * <p>v509 收口：{@code BleConnectStub} 与 {@code LockBleSimStub} 里各有一份逐字相同的
 * {@code enabled()}（读 {@code persist.mijia.bleconn}）。以后加开关只改这里，
 * 不会再出现「一个 stub 认开关、另一个不认」的分叉。
 */
public final class ModuleFlags {

    private ModuleFlags() {
    }

    /** 蓝牙连接模拟总开关，默认开。*/
    public static boolean bleConnect() {
        return systemFlag("persist.mijia.bleconn", true);
    }

    /** 门锁蓝牙模拟总开关（与连接模拟分开，默认开）。*/
    public static boolean lockBle() {
        return systemFlag("persist.mijia.lockble", true);
    }

    /**
     * 读 {@code SystemProperties.get(key)}，值不是 {@code "0"} 即为开。
     *
     * <p>读不到（非 Android 环境 / 属性服务没起来）返回 {@code fallback}。
     */
    public static boolean systemFlag(String key, boolean fallback) {
        try {
            // PrivateApi：persist.* 系统属性只能走 SystemProperties；
            // 模块要靠它做「不重启改开关」，没有公开 API 可用。
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method m = sp.getMethod("get", String.class);
            Object v = m.invoke(null, key);
            return !"0".equals(v);
        } catch (Throwable t) {
            return fallback;
        }
    }
}
