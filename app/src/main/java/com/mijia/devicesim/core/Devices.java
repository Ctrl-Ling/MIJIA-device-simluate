package com.mijia.devicesim.core;

/**
 * 设备归属判定的唯一出口（v409，代码审查 T2）。
 *
 * <p>{@link Consts#isSimulatedDid(String)} 只是语法判断（10 位、首位 9、全数字），
 * 它回答的是「这个 did 长得像不像模拟设备」，不是「这个 did 是不是本模块的设备」。
 * 小米真实设备的 did 也可能是 10 位且首位为 9，单靠语法判断会把真设备误判成模拟设备：
 * 轻则属性读被本地应答成 0，重则从家庭/房间名单里被摘掉、首页消失。
 *
 * <p>凡是要回答「是不是我的设备」的地方，一律用 {@link #isOwnDid(String)}：
 * 语法判断 AND 配置清单里有这个 did（用 findByDid 而非 findEnabledByDid——
 * 停用设备仍归本模块所有，否则停用期间它的 did 会被当成真设备放行）。
 */
public final class Devices {
    private Devices() {
    }

    /** 严格归属：语法命中且出现在模拟设备清单（含停用设备）中。*/
    public static boolean isOwnDid(String did) {
        if (!Consts.isSimulatedDid(did)) return false;
        try {
            return ConfigRepository.current().findByDid(did) != null;
        } catch (Throwable t) {
            // 配置还没加载好时保守返回 false：宁可这一次不拦，也不误伤真设备。
            return false;
        }
    }
    /** did 属于手机，或 model 属于手表/手环这类个人穿戴（首页不按家庭设备处理）。*/
    public static boolean isPersonal(String did, String model) {
        String d = did == null ? "" : did.toLowerCase(java.util.Locale.ROOT);
        String m = model == null ? "" : model.toLowerCase(java.util.Locale.ROOT);
        if (d.startsWith("phone.")) return true;
        String[] prefixes = {"mphone.", "miwear.", "huami.", "amazfit.",
                "miband.", "xiaomi.watch.", "xiaomi.band.", "mijia.watch.", "mijia.band."};
        for (String p : prefixes) if (m.startsWith(p)) return true;
        return false;
    }

    /** 严格归属 + 处于启用状态。与 {@link #isOwnDid} 的区别是停用的设备在这里算 false。*/
    public static boolean isEnabledOwnDid(String did) {
        if (!Consts.isSimulatedDid(did)) return false;
        try {
            return ConfigRepository.current().findEnabledByDid(did) != null;
        } catch (Throwable t) {
            return false;
        }
    }

}
