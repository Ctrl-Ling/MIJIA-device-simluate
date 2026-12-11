package com.mijia.devicesim.core;

/**
 * 日志用的短文本工具（v529）。
 *
 * <p>RN 回包动辄几百字符，日志里只留前 220 个。以前 {@code RnCloudStub} 与
 * {@code RnDeviceCallStub} 各有一份 {@code shorten()}，值也一样，合成一份。
 */
public final class Txt {

    /** 日志里一段文本最多留这么多个字符。*/
    public static final int LOG_LIMIT = 220;

    private Txt() {
    }

    /** 超长就截断加省略号；null 写成字面 null，避免日志里出现「null」和空串分不清。*/
    public static String ellipsis(String text) {
        if (text == null) return "null";
        return text.length() <= LOG_LIMIT ? text : text.substring(0, LOG_LIMIT) + "…";
    }
}
