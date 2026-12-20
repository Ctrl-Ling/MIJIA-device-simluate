package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Provider 与本地镜像都解析得出来时，该信哪一份（v677）。
 *
 * <p>现实里的触发场景：写盘失败、镜像写成功 —— Provider 里留着一份「0 台」的旧配置，
 * 以前见到 Provider 有内容就直接返回，于是 15 台永远读不到。
 */
public class ConfigPreferenceTest {

    /** 造一份最小可用配置：n 台设备 + updatedAt。*/
    private static String cfg(int n, long updatedAt) throws Exception {
        JSONObject o = new JSONObject();
        o.put("version", 2);
        o.put("schemaVersion", 2);
        o.put("updatedAt", updatedAt);
        JSONArray arr = new JSONArray();
        for (int i = 0; i < n; i++) {
            JSONObject d = new JSONObject();
            d.put("did", "90000000" + i);
            d.put("model", "xiaomi.airc.3rf1r1");
            d.put("name", "空调" + i);
            arr.put(d);
        }
        o.put("devices", arr);
        return o.toString();
    }

    @Test
    public void providerWithDevicesAlwaysWins() throws Exception {
        // Provider 里 15 台、镜像里 20 台且更新：仍然以 Provider 为准（它是唯一真源）
        assertFalse(ConfigPreference.preferMirror(cfg(15, 100), cfg(20, 999)));
    }

    @Test
    public void emptyProviderFallsBackToNewerMirror() throws Exception {
        assertTrue(ConfigPreference.preferMirror(cfg(0, 100), cfg(15, 200)));
    }

    @Test
    public void staleMirrorDoesNotResurrectDeletedDevices() throws Exception {
        // 用户把设备全删了（Provider 0 台、时间更新），镜像旧 → 不能拿镜像复活
        assertFalse(ConfigPreference.preferMirror(cfg(0, 200), cfg(15, 100)));
        assertFalse(ConfigPreference.preferMirror(cfg(0, 200), cfg(15, 200)));
    }

    @Test
    public void bothEmptyMeansNothingToPrefer() throws Exception {
        assertFalse(ConfigPreference.preferMirror(cfg(0, 100), cfg(0, 200)));
    }

    @Test
    public void missingProviderIsFilledByMirror() throws Exception {
        assertTrue(ConfigPreference.preferMirror(null, cfg(15, 200)));
        assertFalse(ConfigPreference.preferMirror(null, null));
        assertEquals(15, ConfigPreference.deviceCount(cfg(15, 1)));
        assertEquals(0, ConfigPreference.deviceCount("坏了"));
        assertEquals(200L, ConfigPreference.updatedAt(cfg(0, 200)));
    }
}
