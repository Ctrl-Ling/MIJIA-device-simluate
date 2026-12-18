/*
 * Author: Ctrl-Ling
 * Last Modified At: 2026-12-07 12:40:00 +08:00
 */
package com.mijia.devicesim.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * 可读表（CSV）的往返测试。这条链路负责"导出给别人改、改完再导回来"，
 * 一旦某个字段的引号转义错了，导回来的口令就会静默变成另一句话，所以逐项钉住。
 */
public class VoiceCsvTest {

    private static VoiceCsv.Row row(String phrase, String service, String entity,
                                    String payload, String lf) {
        return VoiceCsv.Row.of(phrase, service, entity, payload, lf);
    }

    private static List<VoiceCsv.Row> sample() {
        List<VoiceCsv.Row> rows = new ArrayList<VoiceCsv.Row>();
        rows.add(row("打开主卧中央空调", "switch.turn_on", "switch.zw_kong_dian_yuan", "{}", ""));
        rows.add(row("主卧空调26度", "climate.set_temperature",
                "climate.zw_kong_tiao", "{\"temperature\":26}", ""));
        rows.add(row("开次卧灯", "", "", "", "{\"did\":\"90001\",\"key\":\"2:1\"}"));
        return rows;
    }

    /** 导出必须带 BOM（Excel 双击打开中文才不乱码）和表头。*/
    @Test
    public void buildWritesBomAndHeader() {
        String csv = VoiceCsv.build(sample());
        assertTrue(csv.startsWith("\ufeff" + VoiceCsv.HEADER));
        assertEquals(4, csv.split("\r\n").length); // 表头 + 3 行
    }

    /** 空口令行不导出，免得别人打开看到一堆空行。*/
    @Test
    public void buildSkipsBlankPhrase() {
        List<VoiceCsv.Row> rows = new ArrayList<VoiceCsv.Row>();
        rows.add(row("", "switch.turn_on", "switch.a", "", ""));
        rows.add(row("  ", "switch.turn_on", "switch.b", "", ""));
        rows.add(row("开灯", "switch.turn_on", "switch.c", "", ""));
        String csv = VoiceCsv.build(rows);
        assertEquals(2, csv.split("\r\n").length); // 表头 + 1 行
        assertTrue(csv.contains("开灯"));
        assertFalse(csv.contains("switch.a"));
    }

    /** 导出再解析回来，五个字段一个都不能少。*/
    @Test
    public void roundTripKeepsAllFields() {
        List<VoiceCsv.Row> back = VoiceCsv.parse(VoiceCsv.build(sample()));
        assertEquals(3, back.size());
        assertEquals("打开主卧中央空调", back.get(0).phrase);
        assertEquals("switch.turn_on", back.get(0).service);
        assertEquals("switch.zw_kong_dian_yuan", back.get(0).entity);
        assertEquals("{}", back.get(0).payload);
        assertEquals("{\"temperature\":26}", back.get(1).payload);
        assertEquals("{\"did\":\"90001\",\"key\":\"2:1\"}", back.get(2).localForward);
    }

    /** 参数列里带逗号（多个属性一起下发）不能被当成列分隔符。*/
    @Test
    public void payloadWithCommaStaysInOneCell() {
        List<VoiceCsv.Row> rows = new ArrayList<VoiceCsv.Row>();
        rows.add(row("空调制冷26度风速自动", "climate.set_hvac_mode",
                "climate.zw_kong_tiao", "{\"temperature\":26,\"fan\":\"auto\"}", ""));
        List<VoiceCsv.Row> back = VoiceCsv.parse(VoiceCsv.build(rows));
        assertEquals(1, back.size());
        assertEquals("{\"temperature\":26,\"fan\":\"auto\"}", back.get(0).payload);
    }

    /** 别人用 Excel 另存的朴素 CSV（不带引号、CRLF、末尾空行）也要能读。*/
    @Test
    public void parseToleratesPlainCsv() {
        String csv = "\ufeff口令,服务,HA实体,参数,本地转发\r\n"
                + "开客厅灯,switch.turn_on,switch.ke_ting,, \r\n"
                + "\r\n"
                + "关客厅灯,switch.turn_off,switch.ke_ting,,\r\n";
        List<VoiceCsv.Row> rows = VoiceCsv.parse(csv);
        assertEquals(2, rows.size());
        assertEquals("开客厅灯", rows.get(0).phrase);
        assertEquals("switch.turn_on", rows.get(0).service);
        assertEquals("关客厅灯", rows.get(1).phrase);
    }

    /** 只改口令不改目标的，差异统计要算成「删一条 + 增一条」，并说清楚原因。*/
    @Test
    public void compareCountsRenameAsRemoveAndAdd() {
        List<VoiceCsv.Row> before = sample();
        List<VoiceCsv.Row> after = sample();
        after.get(0).phrase = "打开主卧冷气";
        VoiceCsv.Diff d = VoiceCsv.compare(before, after);
        assertEquals(1, d.added);
        assertEquals(1, d.removed);
        assertEquals(0, d.modified);
        assertEquals(2, d.same); // 三条里另外两条没动
        assertTrue(VoiceCsv.describe(d).contains("删旧 + 增新"));
    }

    /** 口令和目标都没变、只有参数改了，算「修改」而不是增删。*/
    @Test
    public void compareTreatsPayloadChangeAsModified() {
        List<VoiceCsv.Row> before = sample();
        List<VoiceCsv.Row> after = sample();
        after.get(1).payload = "{\"temperature\":24}";
        VoiceCsv.Diff d = VoiceCsv.compare(before, after);
        assertEquals(0, d.added);
        assertEquals(0, d.removed);
        assertEquals(1, d.modified);
        assertEquals(2, d.same);
        assertTrue(VoiceCsv.describe(d).contains("修改 1 条"));
    }

    /** 同一句话打到两台设备：身份不同，不算冲突也不算修改。*/
    @Test
    public void samePhraseDifferentTargetIsNotConflict() {
        List<VoiceCsv.Row> before = new ArrayList<VoiceCsv.Row>();
        before.add(row("开灯", "switch.turn_on", "switch.a", "", ""));
        List<VoiceCsv.Row> after = new ArrayList<VoiceCsv.Row>();
        after.add(row("开灯", "switch.turn_on", "switch.a", "", ""));
        after.add(row("开灯", "switch.turn_on", "switch.b", "", ""));
        VoiceCsv.Diff d = VoiceCsv.compare(before, after);
        assertEquals(1, d.added);
        assertEquals(0, d.removed);
        assertEquals(0, d.modified);
    }

    /** 完全没动过要明说，不要让人以为"没变化"是导入失败。*/
    @Test
    public void compareIdenticalSaysNothingToDo() {
        VoiceCsv.Diff d = VoiceCsv.compare(sample(), sample());
        assertTrue(d.isEmpty());
        assertTrue(VoiceCsv.describe(d).contains("完全一样"));
    }

    /** 服务与实体都空、本地转发也空，这条喊了没动作，要能被标出来。*/
    @Test
    public void danglingRowDetected() {
        assertTrue(row("开灯", "", "", "", "").dangling());
        assertFalse(row("开灯", "switch.turn_on", "switch.a", "", "").dangling());
        assertFalse(row("开灯", "", "", "", "{\"did\":\"90001\"}").dangling());
    }
    /** v569：可读表最后一列「启用」，0 表示这条口令在模块里被单独停用。*/
    @Test
    public void 停用标记能导出也能导回() {
        List<VoiceCsv.Row> rows = new ArrayList<VoiceCsv.Row>();
        rows.add(VoiceCsv.Row.of("开灯", "switch.turn_on", "switch.a", "", "", true));
        rows.add(VoiceCsv.Row.of("关灯", "switch.turn_off", "switch.a", "", "", false));
        String csv = VoiceCsv.build(rows);
        assertTrue("表头要带启用列", csv.startsWith("\ufeff" + VoiceCsv.HEADER));
        assertTrue(csv.contains(",启用"));
        assertTrue("停用的那条导成 0", csv.contains("\"关灯\",\"switch.turn_off\",\"switch.a\",\"\",\"\",\"0\""));

        List<VoiceCsv.Row> back = VoiceCsv.parse(csv);
        assertEquals(2, back.size());
        assertTrue(back.get(0).enabled);
        assertFalse("导回来仍应是停用", back.get(1).enabled);
    }

    @Test
    public void 老表没有启用列时按启用处理() {
        String csv = "\ufeff口令,服务,HA实体,参数,本地转发\r\n\"开灯\",\"switch.turn_on\",\"switch.a\",\"\",\"\"\r\n";
        List<VoiceCsv.Row> rows = VoiceCsv.parse(csv);
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).enabled);
    }

    @Test
    public void 启用状态变化算修改不算还原样() {
        List<VoiceCsv.Row> before = new ArrayList<VoiceCsv.Row>();
        before.add(VoiceCsv.Row.of("开灯", "switch.turn_on", "switch.a", "", "", true));
        List<VoiceCsv.Row> after = new ArrayList<VoiceCsv.Row>();
        after.add(VoiceCsv.Row.of("开灯", "switch.turn_on", "switch.a", "", "", false));
        VoiceCsv.Diff d = VoiceCsv.compare(before, after);
        assertEquals(0, d.added);
        assertEquals(1, d.modified);
    }
}
