package com.mijia.devicesim.logic;

/**
 * 「模拟设备的 {@code prop.online} 一律按在线」的判定条件。
 *
 * <p>米家的设备属性全部从本地状态仓库读：601 上是 {@code _m_j.y4f#OooOO0(did, key)}，
 * 方法体只有 11 条指令 —— 查 {@code ValueEntry}，查到就返回它的 {@code OooOo} 字段，
 * 查不到返回 null。模拟设备的 did 米家从没跟云端同步过，仓库里永远没有它的条目，
 * 所以凡是 {@code OooOO0(did, "prop.online")} 的地方拿到的都是 null。
 *
 * <p>control card 的副标题拼接（{@code OooO0o0} → {@code _m_j.np3.OooO00o}）就是靠这个值
 * 决定要不要拼「设备离线」的：只有严格等于 {@code Boolean.FALSE} 才不拼，null 就当成
 * 「不是 FALSE」→ 照拼。这也是「卡片折叠正常、一展开就写离线」的最后一层原因。
 *
 * <p>在这里直接补 {@code Boolean.TRUE} 比「入口打标记 + 纯函数改参」稳：
 * 它不依赖任何 ThreadLocal、不需要两个挂点同时命中，而且覆盖所有读 {@code prop.online}
 * 的消费点，不止卡片副标题。{@code TRUE} 正是真机在同一位置拿到的值 —— 真机天天跑这条路径，
 * 所以填 {@code TRUE} 是安全上界。
 *
 * <p>纯 Java，方便在 JVM 单测里直接跑。
 */
public final class PropOnlineFill {

    /** 设备在线属性键，601 上以字符串常量出现 23 处。 */
    public static final String KEY_ONLINE = "prop.online";

    private PropOnlineFill() {
    }

    /**
     * 是否该由模块直接回答「在线」。
     *
     * @param simDeviceOnline 该 did 是不是「配置里启用且在线的模拟设备」
     * @param key             API 收到的属性键（{@code OooOO0} 的第二个参数）
     * @return true 表示跳过米家自己的查询、直接返回 {@code Boolean.TRUE}
     */
    public static boolean shouldClaim(boolean simDeviceOnline, Object key) {
        if (!simDeviceOnline) return false;
        if (!(key instanceof String)) return false;
        return KEY_ONLINE.equals(key);
    }
}
