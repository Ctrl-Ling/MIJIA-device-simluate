/*
 * HA REST 连接的唯一出口（v410 / T4 代码审查重构）。
 *
 * 收敛前：HaBridge.open()、VoiceBridge.open()、HaBridge.testConnection() 各自
 * 拼 URL、设超时、写 Authorization 与 body，三份代码几乎逐行相同，超时与鉴权
 * 分散在三处，改一处容易漏另外两处。收敛后统一走这里，行为保持一致。
 *
 * 说明：body 为空时按 GET/无 body 语义处理（不 setDoOutput、不写 Content-Type），
 * 覆盖 HaBridge 的 GET /api/states 与 testConnection 的 GET /api/。
 */
package com.mijia.devicesim.core;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public final class HaHttp {

    /** 常规请求超时：与收敛前 HaBridge/VoiceBridge 一致。 */
    public static final int CONNECT_TIMEOUT_MS = 2000;
    public static final int READ_TIMEOUT_MS = 2500;
    /** 连接测试的超时：与收敛前 testConnection 一致。 */
    public static final int TEST_TIMEOUT_MS = 3500;

    private HaHttp() {
    }

    /** 常规请求：用调用方已初始化的 baseUrl/token。 */
    public static HttpURLConnection open(String baseUrl, String token, String method, String path, String body)
            throws Exception {
        return open(baseUrl, token, method, path, body, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    /** 带显式超时：连接测试用（地址/令牌由输入框传入，不走全局配置）。 */
    public static HttpURLConnection open(String baseUrl, String token, String method, String path, String body,
                                         int connectTimeoutMs, int readTimeoutMs) throws Exception {
        URL url = new URL(baseUrl + path);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(connectTimeoutMs);
        c.setReadTimeout(readTimeoutMs);
        c.setUseCaches(false);
        c.setDoInput(true);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream os = c.getOutputStream();
            try {
                os.write(body.getBytes(StandardCharsets.UTF_8));
                os.flush();
            } finally {
                os.close();
            }
        }
        return c;
    }

    /**
     * 请求成功、响应体已读完：把连接交回 JDK 的 keep-alive 池，<b>不</b> disconnect。
     *
     * <p>v580：此前每条命令都走 {@link #close}，也就是 {@code disconnect()} —— 那会直接关掉
     * socket，下一次请求只能重新建 TCP、HTTPS 还要再握一次手。局域网里这是每次操作
     * 100~300ms 的白等；手机上更贵（射频唤醒 + 两次往返）。
     *
     * <p>使用条件：响应码是 2xx/3xx，且响应体已经（或即将）被读完。没读完就还回去，
     * JDK 复用时会自己丢弃这条连接，行为退化成「和以前一样重建」，不会读错数据。
     */
    public static void keepAlive(HttpURLConnection c) {
        if (c == null) return;
        boolean drained = false;
        try {
            InputStream in = c.getInputStream();
            if (in == null) {
                drained = true;
            } else {
                byte[] buf = new byte[1024];
                int guard = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (++guard >= 64) break;   // 体量异常大时不硬啃，交给 disconnect
                }
                drained = n == -1;
                in.close();                     // 关流不关连接：连接才能回池子
            }
        } catch (Throwable ignored) {
        }
        if (!drained) close(c);
    }

    /** 统一断开连接：空指针安全、异常吞掉。出错路径 / 需要立刻放手时用。 */
    public static void close(HttpURLConnection c) {
        if (c == null) return;
        try {
            c.disconnect();
        } catch (Throwable ignored) {
        }
    }
}
