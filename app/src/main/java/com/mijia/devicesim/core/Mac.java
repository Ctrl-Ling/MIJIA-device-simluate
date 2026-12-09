package com.mijia.devicesim.core;

/**
 * MAC 归一的唯一实现。
 *
 * <p>v509 从三个 BLE stub（{@code BleConnectStub}、{@code BleGatewayStub}、{@code LockBleSimStub}）
 * 里收出来的：这三处各有一份逐字相同的 {@code normalizeMac}，判定「这个 mac 是不是我的模拟设备」
 * 的 {@code isSimMac} 也是各写一份。归属判定必须只有一种口径，否则改了一处漏一处就会出现
 * 「连接拦得住、网关拦不住」这类分叉。
 */
public final class Mac {

    private Mac() {
    }

    /** 只保留十六进制字符并统一小写；null 归一成空串。*/
    public static String normalize(String mac) {
        if (mac == null) return "";
        StringBuilder sb = new StringBuilder(mac.length());
        for (int i = 0; i < mac.length(); i++) {
            char c = mac.charAt(i);
            if (c >= '0' && c <= '9') sb.append(c);
            else if (c >= 'a' && c <= 'f') sb.append(c);
            else if (c >= 'A' && c <= 'F') sb.append((char) (c + 32));
        }
        return sb.toString();
    }

    /** 归一后是否等于某台「启用中」模拟设备登记的 MAC。*/
    public static boolean isSimulated(String mac) {
        String norm = normalize(mac);
        if (norm.isEmpty()) return false;
        for (SimDevice d : ConfigRepository.current().devices) {
            if (d == null || !d.enabled) continue;
            if (norm.equals(normalize(d.mac))) return true;
        }
        return false;
    }
}
