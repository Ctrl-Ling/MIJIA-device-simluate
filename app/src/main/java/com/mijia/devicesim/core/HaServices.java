package com.mijia.devicesim.core;

/**
 * Home Assistant 服务名的唯一换算口（v529）。
 *
 * <p>HA 的 REST 路径既要收 {@code light.turn_on} 这种「域.服务」写法，也要收
 * {@code light/turn_on} 写法，桥接与语音下发都得先归一。这段逻辑以前在
 * {@code bridge/HaBridge} 和 {@code voice/VoiceBridge} 各写一份，改一处漏一处。
 */
public final class HaServices {

    private HaServices() {
    }

    /** 把 {@code domain.service} 归一成 {@code domain/service}；已经是斜杠形式就原样返回。*/
    public static String path(String service) {
        String s = service == null ? "" : service.trim();
        if (s.contains("/")) return s;
        int dot = s.indexOf('.');
        if (dot > 0) s = s.substring(0, dot) + "/" + s.substring(dot + 1);
        return s;
    }
}
