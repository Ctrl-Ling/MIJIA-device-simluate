package com.mijia.devicesim.logic;

/**
 * v471：红外抓码 → {@code adb shell service call consumer_ir} 命令的纯函数部分。
 *
 * <p>从 {@code ui/IrShellCommandActivity} 里抽出来，只因为这段拼接和校验最容易算错
 * （段数、载波、新旧签名），而它又完全不依赖 Android 上下文，放在这里能直接跑 JVM 单测。
 *
 * <p>命令形态：
 * <pre>
 * adb shell service call consumer_ir 2 s16 &lt;pkg&gt; i32 &lt;freq&gt; i32 &lt;n&gt; i32 &lt;v1&gt; i32 &lt;v2&gt; ...
 * </pre>
 * 第三个参数之后的 {@code s16} 段是新签名（Android 13 起部分 ROM 的
 * {@code transmit(String packageName, int carrierFrequency, int[] pattern)}）才需要的。
 */
public final class IrCommand {

    /** 红外载波常见 30–56 kHz；超出这个带宽基本不是按键码，是采样噪声。*/
    public static final int FREQ_MIN = 20000;
    public static final int FREQ_MAX = 60000;

    /** 正常红外码几百段；上万段说明抓串了，别写进 ircap.json 把文件撑爆。*/
    public static final int MAX_PULSES = 4096;

    private IrCommand() {
    }

    /** 一段波形能不能用：载波在合理带宽、段数非空且不超限、没有负数段。*/
    public static boolean usable(int freq, int[] pattern) {
        if (freq < FREQ_MIN || freq > FREQ_MAX) return false;
        if (pattern == null || pattern.length == 0 || pattern.length > MAX_PULSES) return false;
        for (int v : pattern) {
            if (v < 0) return false;
        }
        return true;
    }

    /** 波形总时长（毫秒）。pattern 的单位是微秒，所以先累加再除以 1000。*/
    public static long durationMs(int[] pattern) {
        if (pattern == null) return 0L;
        long sum = 0L;
        for (int v : pattern) sum += v;
        return sum / 1000L;
    }

    /**
     * 拼一条 service call。
     *
     * @param packageName 需要包名参数的新签名传万能遥控包名；旧签名传 null 或空串
     */
    public static String serviceCall(int freq, int[] pattern, String packageName) {
        StringBuilder sb = new StringBuilder("adb shell service call consumer_ir 2 ");
        if (packageName != null && !packageName.trim().isEmpty()) {
            sb.append("s16 ").append(packageName.trim()).append(' ');
        }
        int n = pattern == null ? 0 : pattern.length;
        sb.append("i32 ").append(freq).append(" i32 ").append(n);
        if (pattern != null) {
            for (int v : pattern) sb.append(" i32 ").append(v);
        }
        return sb.toString();
    }
}
