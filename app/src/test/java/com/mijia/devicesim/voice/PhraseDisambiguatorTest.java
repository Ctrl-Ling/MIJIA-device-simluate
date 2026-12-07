/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 11:50:00 +08:00
 */
package com.mijia.devicesim.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 口令撞车改名算法的回归测试。这段逻辑以前埋在生成器里，只有真机生成一次才能看出问题；
 * 抽成纯函数后，下面这些场景跑一次 JVM 单测就能确认。
 */
public class PhraseDisambiguatorTest {

    private static PhraseDisambiguator.Item item(String phrase, String rawName,
                                                 String nick, String label) {
        return new PhraseDisambiguator.Item(phrase, rawName, nick, label);
    }

    /** 不冲突时一条都不改，也不返回清单。*/
    @Test
    public void leavesUniquePhrasesAlone() {
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        items.add(item("打开客厅空调", "客厅空调", "客厅空调", ""));
        items.add(item("关闭客厅空调", "客厅空调", "客厅空调", ""));
        assertTrue(PhraseDisambiguator.disambiguate(items).isEmpty());
        assertEquals("打开客厅空调", items.get(0).phrase);
        assertEquals("关闭客厅空调", items.get(1).phrase);
    }

    /**
     * 两台除醛仪都叫「除醛仪」：第一条保原口令，第二条序号兜底成「打开除醛仪2」。
     * 这台型号的设备就是用户配置里冲突出得最多的场景。
     */
    @Test
    public void sameNameGetsOrdinalSuffix() {
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        items.add(item("打开除醛仪", "除醛仪", "除醛仪", ""));
        items.add(item("打开除醛仪", "除醛仪", "除醛仪", ""));
        List<String> fixed = PhraseDisambiguator.disambiguate(items);
        assertEquals(1, fixed.size());
        assertEquals("打开除醛仪", items.get(0).phrase);
        assertEquals("打开除醛仪2", items.get(1).phrase);
    }

    /** 三条撞车：后两条各拿一个不重复的序号，不会都变成「…2」。*/
    @Test
    public void threeWayCollisionNeverDuplicates() {
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        for (int i = 0; i < 3; i++) items.add(item("主卧空调制冷", "主卧空调", "主卧空调", ""));
        PhraseDisambiguator.disambiguate(items);
        assertEquals("主卧空调制冷", items.get(0).phrase);
        assertEquals("主卧空调制冷2", items.get(1).phrase);
        assertEquals("主卧空调制冷3", items.get(2).phrase);
    }

    /**
     * 简称 vs 全名：挂机本来就叫「主卧空调」，中央空调叫「主卧中央空调」。
     * 原口令留给简称那台，全名那台补成完整名，比加序号好读。
     */
    @Test
    public void prefersFullNameOverOrdinal() {
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        // 中央空调在前，也不能抢走原口令
        items.add(item("主卧空调制冷", "主卧中央空调", "主卧空调", ""));
        items.add(item("主卧空调制冷", "主卧空调", "主卧空调", ""));
        PhraseDisambiguator.disambiguate(items);
        assertEquals("主卧中央空调制冷", items.get(0).phrase);
        assertEquals("主卧空调制冷", items.get(1).phrase);
    }

    /** 设备名就是简称、没有全名可替换时，退到实体功能词（强效净化 / 睡眠 之类）。*/
    @Test
    public void fallsBackToEntityLabel() {
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        items.add(item("打开除醛仪", "除醛仪", "除醛仪", ""));
        items.add(item("打开除醛仪", "除醛仪", "除醛仪", "强效净化"));
        PhraseDisambiguator.disambiguate(items);
        assertEquals("打开除醛仪", items.get(0).phrase);
        assertEquals("打开除醛仪强效净化", items.get(1).phrase);
    }

    /** 两台都是「型号全名」时，第一条留短口令、第二条补全名，比加序号好读。*/
    @Test
    public void expandsNickToFullName() {
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        items.add(item("打开除醛仪", "除醛仪智能模式", "除醛仪", ""));
        items.add(item("打开除醛仪", "除醛仪母婴模式", "除醛仪", ""));
        PhraseDisambiguator.disambiguate(items);
        assertEquals("打开除醛仪", items.get(0).phrase);
        assertEquals("打开除醛仪母婴模式", items.get(1).phrase);
    }

    /** 改名结果不能和已有的其它口令撞上，否则等于把冲突挪了个位置。*/
    @Test
    public void neverRenamesIntoExistingPhrase() {
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        items.add(item("主卧空调制冷", "主卧中央空调", "主卧空调", ""));
        items.add(item("主卧空调制冷", "主卧空调", "主卧空调", ""));
        // 已经存在一条叫「主卧中央空调制冷」，全名替换的目标被占
        items.add(item("主卧中央空调制冷", "客厅空调", "客厅空调", ""));
        PhraseDisambiguator.disambiguate(items);
        assertEquals("主卧中央空调制冷", items.get(2).phrase);
        // 被占后只能序号兜底，绝不能顶掉别人的口令
        assertTrue(items.get(0).phrase.endsWith("2"));
    }
}
