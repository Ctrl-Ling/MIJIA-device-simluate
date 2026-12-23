package com.mijia.devicesim.core;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 整份备份的附属数据（v670）。
 *
 * <p>只测纯 JSON 的两段：包里「有什么」的描述、恢复结果的报数文案。
 * 落盘与 Provider 往返要真机环境，归夜间自查与真机验收。
 */
public class ConfigBundleTest {

    private static JSONObject bundle() throws Exception {
        JSONObject ex = new JSONObject();
        ex.put(ConfigBundle.K_SCHEMA, ConfigBundle.SCHEMA);
        return ex;
    }

    @Test
    public void describeListsWhatIsActuallyThere() throws Exception {
        JSONObject ex = bundle();
        ex.put(ConfigBundle.K_VOICE, "{\"rules\":[]}");
        ex.put(ConfigBundle.K_ROOMS, "[{\"id\":\"1\"}]");
        ex.put(ConfigBundle.K_FAV, "{\"fav\":[\"yeelink.light.color1\"]}");
        ex.put(ConfigBundle.K_CATALOG, new JSONObject().put("url", "https://example.com/c.json"));
        JSONObject icons = new JSONObject();
        icons.put("custom_1", "AAAA");
        icons.put("custom_2", "BBBB");
        ex.put(ConfigBundle.K_ICONS, icons);

        String desc = ConfigBundle.describe(ex);
        assertEquals("语音表 / 房间 / 自定义图标 2 张 / 型号收藏 / 设备库源", desc);
    }

    /** 老包只有 voicecmd：必须明说「不含语音表」，这是 v669 之前的真实缺陷所在。 */
    @Test
    public void describeFlagsLegacyVoicecmd() throws Exception {
        JSONObject ex = bundle();
        ex.put(ConfigBundle.K_VOICECMD, "{\"did\":\"x\",\"key\":\"2:1\"}");
        String desc = ConfigBundle.describe(ex);
        assertTrue(desc, desc.contains("转发命令队列"));
        assertTrue(desc, desc.contains("不含语音表"));
    }

    @Test
    public void describeEmptyBundle() throws Exception {
        assertEquals("", ConfigBundle.describe(bundle()));
        assertEquals("", ConfigBundle.describe(null));
    }

    @Test
    public void summaryOnlyCountsWhatWasWritten() {
        ConfigBundle.Restored r = new ConfigBundle.Restored();
        assertEquals("", r.summary());
        assertEquals(0, r.total());

        r.voice = 1;
        r.icons = 3;
        r.specs = 1;
        r.prefs = 1;
        assertEquals("语音表 / 自定义图标 3 张 / 型号规格 1 份 / 界面偏好", r.summary());
        assertEquals(6, r.total());
    }

    /** 旧格式恢复：只写回转发命令时，文案不能谎称「语音表已恢复」。 */
    @Test
    public void summaryMarksLegacyVoice() {
        ConfigBundle.Restored r = new ConfigBundle.Restored();
        r.voicecmd = 1;
        r.legacyVoice = true;
        assertEquals("转发命令（旧格式，不含语音表）", r.summary());
    }
}
