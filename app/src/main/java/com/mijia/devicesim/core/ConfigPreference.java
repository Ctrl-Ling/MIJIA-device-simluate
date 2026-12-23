/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 23:10:00 +08:00
 */
package com.mijia.devicesim.core;

/**
 * v677：Provider 那份和本地镜像那份都解析得出来时，到底该信哪一份。
 *
 * <p>背景：写盘失败（Provider 收不到单）但镜像写成功时，Provider 里留着的是**旧的一份**，
 * 而旧的那份常常是「0 台」——`readConfigWithSource` 以前见到 Provider 有内容就直接返回，
 * 于是镜像里那份 15 台永远轮不上，界面和米家侧一起显示 0 台。
 * 更早的 v671 只处理了「Provider 返回空串」，管不了「Provider 返回一份合法的空配置」。</p>
 *
 * <p>判定规则只有两条，都是「新者胜」的保守版本：</p>
 * <ol>
 *   <li>Provider 里有设备 —— 无条件以 Provider 为准（它是唯一真源，不猜）；</li>
 *   <li>Provider 里 0 台，而镜像有设备且 {@code updatedAt} 更新 —— 用镜像。</li>
 * </ol>
 * 反过来「镜像更旧」时不采用：那是上次成功读到的一份快照，拿它复活已删设备是错的。
 */
public final class ConfigPreference {

    private ConfigPreference() {
    }

    /** 能解析出几台设备；解不出就是 0。*/
    public static int deviceCount(String json) {
        if (json == null || json.trim().isEmpty()) return 0;
        try {
            return SimConfig.parse(json).size();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 配置里的 updatedAt；取不到就是 0。*/
    public static long updatedAt(String json) {
        if (json == null || json.trim().isEmpty()) return 0L;
        try {
            return new org.json.JSONObject(json).optLong("updatedAt", 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 该不该改用镜像那份。
     *
     * @param providerJson Provider 读回来的内容（null = 没读到）
     * @param mirrorJson   本地镜像的内容（null = 没有）
     */
    public static boolean preferMirror(String providerJson, String mirrorJson) {
        if (mirrorJson == null || mirrorJson.trim().isEmpty()) return false;
        if (providerJson == null || providerJson.trim().isEmpty()) {
            return deviceCount(mirrorJson) > 0;
        }
        if (deviceCount(providerJson) > 0) return false;
        if (deviceCount(mirrorJson) <= 0) return false;
        return updatedAt(mirrorJson) > updatedAt(providerJson);
    }
}
