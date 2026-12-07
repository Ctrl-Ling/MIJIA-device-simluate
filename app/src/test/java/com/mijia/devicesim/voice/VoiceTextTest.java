package com.mijia.devicesim.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音文本归一化的回归测试。全部是纯函数，不需要真机、不需要 HA。
 *
 * <p>这些用例对应真实踩过的坑：
 * 小爱把「除醛仪」听成「除全仪」、把「二十六度」写成中文、口令表里混进全角标点，
 * 以及别名表里长短叫法重叠（「空气净化器」和「净化器」）。
 */
public class VoiceTextTest {

    @Test
    public void 同音字归一后两条口令等价() {
        assertEquals(VoiceText.normalize("打开除醛仪"), VoiceText.normalize("打开除全仪"));
        assertEquals(VoiceText.normalize("打开次卧空调"), VoiceText.normalize("打开刺卧空调"));
    }

    @Test
    public void 全角标点和空格不影响匹配() {
        assertEquals("打开空调", VoiceText.normalize("打开 空调！"));
        assertEquals("主卧空调26度", VoiceText.normalize("主卧，空调 ２６度。"));
    }

    @Test
    public void 中文数字转阿拉伯数字() {
        assertEquals("空调26度", VoiceText.normalize("空调二十六度"));
        assertEquals("空调26度", VoiceText.normalize("空调二六度"));
        assertEquals("空调20度", VoiceText.normalize("空调二十度"));
    }

    @Test
    public void 单个十不参与转换_避免把十字头词改坏() {
        // 「十」本身不是中文数字字，collect 从数字字开始，所以这里保持原样
        assertEquals("空调十度", VoiceText.normalize("空调十度"));
    }

    @Test
    public void 数字闸只比较数字串() {
        assertEquals("26", VoiceText.digits("主卧空调26度"));
        assertEquals("", VoiceText.digits("打开主卧空调"));
        assertNotEquals(VoiceText.digits("空调26度"), VoiceText.digits("空调24度"));
    }

    @Test
    public void 同义动作词归一() {
        assertEquals("关闭空调", VoiceText.canonicalActions("关掉空调"));
        assertEquals("关闭空调", VoiceText.canonicalActions("关了空调"));
        assertEquals("打开空调", VoiceText.canonicalActions("开启空调"));
        assertEquals("打开空调", VoiceText.canonicalActions("打开空调"));
    }

    @Test
    public void 别名替换成规范词() {
        Map<String, List<String>> aliases = new LinkedHashMap<String, List<String>>();
        aliases.put("除醛仪", Arrays.asList("空气净化器"));
        assertEquals("打开除醛仪", VoiceText.applyAliases("打开空气净化器", aliases));
    }

    @Test
    public void 长别名优先_短别名不会把长别名拆坏() {
        Map<String, List<String>> aliases = new LinkedHashMap<String, List<String>>();
        aliases.put("除醛仪", Arrays.asList("空气净化器", "净化器"));
        // 「净化器」是「空气净化器」的子串，若先替换短的会得到「空气除醛仪」
        assertEquals("打开除醛仪", VoiceText.applyAliases("打开空气净化器", aliases));
        assertEquals("打开除醛仪", VoiceText.applyAliases("打开净化器", aliases));
    }

    @Test
    public void 别名表为空时原样返回() {
        assertEquals("打开空调", VoiceText.applyAliases("打开空调", null));
        assertEquals("打开空调", VoiceText.applyAliases("打开空调", new LinkedHashMap<String, List<String>>()));
    }
}
