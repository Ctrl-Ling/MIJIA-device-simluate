package com.mijia.devicesim.core;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 2 轮：haMap 写入闸门。
 *
 * <p>核心断言只有一条：<b>空串永远走不到</b> {@code HaBridge.setHaMap}。
 * haMap 是整份替换，写空就等于把这台设备已有的映射清掉，而且不会报错。</p>
 */
public class HaMapWritesTest {

    private static Map<String, String> m(String... kv) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(kv[i], kv[i + 1]);
        return out;
    }

    @Test
    public void 空值判定() {
        assertFalse(HaMapWrites.usable(null));
        assertFalse(HaMapWrites.usable(""));
        assertFalse(HaMapWrites.usable("   "));
        assertFalse(HaMapWrites.usable("\n\t"));
        assertTrue(HaMapWrites.usable("[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]"));
    }

    @Test
    public void 空串与空did被剔除() {
        Map<String, String> in = m(
                "1", "",
                "2", "   ",
                "", "[{\"prop\":\"2:1\"}]",
                "3", "[{\"prop\":\"2:1\"}]");
        Map<String, String> out = HaMapWrites.sanitize(in);
        assertEquals(1, out.size());
        assertTrue(out.containsKey("3"));
    }

    @Test
    public void 正常值原样保留_并按did去空白() {
        String json = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\",\"on\":\"switch.turn_on\"}]";
        Map<String, String> out = HaMapWrites.sanitize(m(" 948174 ", " " + json + " "));
        assertEquals(1, out.size());
        assertEquals(json, out.get("948174"));
    }

    @Test
    public void 空输入返回空_不返回null() {
        assertEquals(0, HaMapWrites.sanitize(null).size());
        assertEquals(0, HaMapWrites.sanitize(m()).size());
    }

    @Test
    public void 去空白后同did只留第一条() {
        // Map 本身不允许同键，这里用「差一个空白的两个 did」模拟同一台被写了两次
        Map<String, String> out = HaMapWrites.sanitize(m(
                "9", "[{\"prop\":\"2:1\",\"entity\":\"a\"}]",
                " 9 ", "[{\"prop\":\"2:1\",\"entity\":\"b\"}]"));
        assertEquals(1, out.size());
        assertTrue(out.get("9").contains("\"a\""));
    }

    private static SimDevice dev(String did) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.model = "m." + did;
        d.enabled = true;
        return d;
    }

    @Test
    public void 重载后的旧实例要按did找回新对象() {
        SimConfig live = new SimConfig();
        live.devices.add(dev("1"));
        live.devices.add(dev("2"));
        // 界面上攥着的旧实例：did 一样，但不是当前配置里的对象
        SimDevice stale1 = dev("1");
        SimDevice stale2 = dev("2");
        java.util.List<SimDevice> got = HaMapWrites.live(live, m("1", "", "2", "").keySet());
        assertEquals(2, got.size());
        assertSame(live.devices.get(0), got.get(0));
        assertSame(live.devices.get(1), got.get(1));
        org.junit.Assert.assertNotSame(stale1, got.get(0));
        org.junit.Assert.assertNotSame(stale2, got.get(1));
    }

    @Test
    public void 已不在清单里的did一台都不返回() {
        SimConfig live = new SimConfig();
        live.devices.add(dev("1"));
        assertEquals(0, HaMapWrites.live(live, m("7", "", "8", "").keySet()).size());
        assertEquals(0, HaMapWrites.live(null, m("1", "").keySet()).size());
        assertEquals(0, HaMapWrites.live(live, null).size());
    }

    @Test
    public void 重复did与空白did只留一台() {
        SimConfig live = new SimConfig();
        live.devices.add(dev("1"));
        live.devices.add(dev("2"));   // 清单里的 did 不带空格，输入侧的空白由 live 自己 trim
        java.util.List<SimDevice> got = HaMapWrites.live(live, java.util.Arrays.asList("1", " 1 ", "", "  ", "2"));
        assertEquals(2, got.size());
        assertSame(live.devices.get(0), got.get(0));
        assertSame(live.devices.get(1), got.get(1));
    }

    // ---- 夜间自查第 11 轮：写入计划的归因（能写的 / 已不在清单的）----

    private static SimConfig cfg(String... dids) {
        SimConfig c = new SimConfig();
        for (String d : dids) c.devices.add(dev(d));
        return c;
    }

    @Test
    public void 计划_部分did已不在清单要单独数出来() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        HaMapWrites.Plan p = HaMapWrites.plan(cfg("1", "2", "3"), m("1", j, "2", j, "9", j));
        assertEquals(2, p.size());
        assertFalse(p.empty());
        assertEquals(1, p.missingCount());
        assertEquals("9", p.missing.get(0));
        assertEquals(3, p.asked());
        assertEquals(3, p.total);
        assertEquals(j, p.byDid.get("1"));
    }

    @Test
    public void 计划_全部不在清单时原因带数字且不提写盘() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        HaMapWrites.Plan p = HaMapWrites.plan(cfg("1", "2", "3"), m("7", j, "8", j));
        assertTrue(p.empty());
        assertEquals(2, p.missingCount());
        String note = HaMapWrites.allMissingNote(p);
        assertTrue(note.contains("2 台"));
        assertTrue(note.contains("共 3 台"));
        assertFalse(note.contains("写盘"));
    }

    @Test
    public void 计划_空输入不产出也不报原因() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        HaMapWrites.Plan p = HaMapWrites.plan(cfg("1"), m());
        assertTrue(p.empty());
        assertEquals(0, p.missingCount());
        assertEquals("", HaMapWrites.allMissingNote(p));
        HaMapWrites.Plan q = HaMapWrites.plan(cfg("1"), null);
        assertTrue(q.empty());
        assertEquals("", HaMapWrites.allMissingNote(q));
        assertEquals("", HaMapWrites.allMissingNote(null));
        // 值全是空白：被 sanitize 剔除，不能算成「设备被删了」
        HaMapWrites.Plan r = HaMapWrites.plan(cfg("1"), m("2", "   "));
        assertTrue(r.empty());
        assertEquals(0, r.missingCount());
        assertFalse(HaMapWrites.allMissingNote(r).contains("台"));
    }

    @Test
    public void 计划_空白did不算已删_正常值原样带出() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        HaMapWrites.Plan p = HaMapWrites.plan(cfg("1"), m(" 1 ", " " + j + " ", "  ", j));
        assertEquals(1, p.size());
        assertEquals(0, p.missingCount());
        assertEquals(j, p.byDid.get("1"));
        assertEquals(1, p.total);
    }

    /* ---------- 夜间自查第 15 轮：空数组 / 空对象也是「没有映射」 ---------- */

    @Test
    public void 空数组与空对象不算可写() {
        // 全仓口径：ConfigBundle.hasContent / 编辑页「编辑当前配置」/ 总览页 showBulkCopy
        // 都把 "[]" 当 0 条映射。闸门必须同一口径，否则整份替换＝清空。
        assertFalse(HaMapWrites.usable("[]"));
        assertFalse(HaMapWrites.usable("[] "));
        assertFalse(HaMapWrites.usable(" [ ] "));
        assertFalse(HaMapWrites.usable("[\n\t]"));
        assertFalse(HaMapWrites.usable("{}"));
        assertFalse(HaMapWrites.usable("{ }"));
        // 一条真规则就照写（不误伤）
        assertTrue(HaMapWrites.usable("[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]"));
        assertTrue(HaMapWrites.usable("[\n  {\"prop\":\"2:1\",\"entity\":\"switch.kt\"}\n]"));
    }

    @Test
    public void 空数组条目被剔除_兄弟条目照写() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        Map<String, String> in = m("1", "[]", "2", j, "3", "[ ]");
        Map<String, String> out = HaMapWrites.sanitize(in);
        assertEquals(1, out.size());
        assertFalse(out.containsKey("1"));
        assertFalse(out.containsKey("3"));
        assertEquals(j, out.get("2"));
    }

    @Test
    public void 计划_空数组值不进写入也不当成已删() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        HaMapWrites.Plan p = HaMapWrites.plan(cfg("1", "2"), m("1", "[]", "2", j));
        assertEquals(1, p.size());
        assertEquals(0, p.missingCount());   // 设备在，只是值空：不能说成「已被删」
        assertEquals(1, p.asked());
        assertEquals(2, p.total);
        assertEquals(j, p.byDid.get("2"));
        assertFalse(p.byDid.containsKey("1"));
    }

    @Test
    public void 计划_全是空数组时为空计划且原因不是设备被删() {
        HaMapWrites.Plan p = HaMapWrites.plan(cfg("1"), m("1", "[]"));
        assertTrue(p.empty());
        assertEquals(0, p.missingCount());
        // 「已不在清单」那句话一个字都不出现，否则用户会去重进列表
        assertEquals("", HaMapWrites.allMissingNote(p));
        String note = HaMapWrites.emptyValueNote(1);
        assertTrue(note.contains("0 条规则"));
        assertTrue(note.contains("清空原有映射"));
        assertTrue(note.contains("勾选 1 台"));
    }

    @Test
    public void 空值原因不带台数时不提勾选() {
        String note = HaMapWrites.emptyValueNote(0);
        assertTrue(note.contains("0 条规则"));
        assertFalse(note.contains("勾选"));
    }

    /* ---------- 夜间自查第 16 轮：确认台数的分子只取「真写进去的那批」 ---------- */

    @Test
    public void 分子只数真写进去的_空数组计划再多也不算确认() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        // 勾了 3 台：1 号真写、2 号的计划是 "[]"（第 15 轮起进不了写入）、3 号已不在清单
        Map<String, String> byDid = m("1", j, "2", "[]", "3", j);
        Map<String, String> want = HaMapWrites.written(byDid, m("1", j).keySet());

        assertEquals(1, want.size());
        assertEquals(j, want.get("1"));
        assertFalse(want.containsKey("2"));

        // 读回来：1 号是写进去的这份；2 号保持原样，而它原本就是 "[]"
        Map<String, String> readBack = m("1", j, "2", "[]");
        int confirmed = com.mijia.devicesim.bridge.HaMapCompare.count(want, readBack);
        assertEquals(1, confirmed);

        // 旧口径（按 byDid 整批数）会得 2，比 receipt.count=1 的还大 ——
        // 那就是界面上「只写入 2/1 台，剩下的写盘没生效」的来源
        int oldStyle = 0;
        for (Map.Entry<String, String> e : byDid.entrySet()) {
            String actual = readBack.get(e.getKey());
            if (actual != null
                    && com.mijia.devicesim.bridge.HaMapCompare.same(e.getValue(), actual)) oldStyle++;
        }
        assertEquals(2, oldStyle);
        assertTrue(confirmed < oldStyle);
    }

    @Test
    public void 分子_没写进去的不凭空造() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        assertEquals(0, HaMapWrites.written(null, m("1", j).keySet()).size());
        assertEquals(0, HaMapWrites.written(m("1", j), null).size());
        Map<String, String> empty = new LinkedHashMap<String, String>();
        assertEquals(0, HaMapWrites.written(m("1", j), empty.keySet()).size());
        // 请求里没有的 did（不该出现，但出现时不假装写过）
        assertEquals(0, HaMapWrites.written(empty, m("9", j).keySet()).size());
    }

    @Test
    public void 分子_键首尾空白容忍且原文逐字带出() {
        String j = "[ {\"prop\":\"2:1\",\"entity\":\"switch.kt\"} ]";
        Map<String, String> byDid = m("  1  ", j);
        Map<String, String> want = HaMapWrites.written(byDid, m("1", j).keySet());
        assertEquals(1, want.size());
        assertEquals("1", want.keySet().iterator().next());
        assertEquals(j, want.get("1"));
    }

    @Test
    public void 分子_只留真写进去的那几台并按写入顺序() {
        String a = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        String b = "[{\"prop\":\"3:1\",\"entity\":\"switch.ac\"}]";
        Map<String, String> byDid = m("1", a, "2", b, "3", a);
        Map<String, String> want = HaMapWrites.written(byDid, m("3", a, "1", a).keySet());
        assertEquals(2, want.size());
        assertEquals(a, want.get("3"));
        assertEquals(a, want.get("1"));
        assertFalse(want.containsKey("2"));
    }

    /* ---------- 夜间自查第 18 轮：一台都没命中时先分「0 台配置」与「设备被删」 ---------- */

    @Test
    public void 归因_读到0台配置时不说成设备被删也不让你重进() {
        // ConfigRepository.current() 读不到就补读两趟，最后给出 0 台的空配置 —— 通道坏了
        // 在写入侧看到的就是 0 台。以前这条写成「列表数据过期，退回重进这一页再复制」。
        String note = HaMapWrites.allMissingNote(3, 0);
        assertTrue(note.contains("0 台"));
        assertTrue(note.contains("3 台"));
        assertTrue(note.contains("配置自检与修复"));
        assertFalse(note.contains("列表数据过期"));
        assertFalse(note.contains("重进"));
    }

    @Test
    public void 归因_配置里有设备时才说这几台不在清单() {
        String note = HaMapWrites.allMissingNote(3, 15);
        assertTrue(note.contains("勾选的 3 台"));
        assertTrue(note.contains("共 15 台"));
        assertTrue(note.contains("列表数据过期"));
        assertFalse(note.contains("配置自检与修复"));
        // 一台都没要求写时不报原因
        assertEquals("", HaMapWrites.allMissingNote(0, 0));
        assertEquals("", HaMapWrites.allMissingNote(0, 15));
    }

    @Test
    public void 归因_计划口径同样按0台分开报() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        // 当前配置 0 台、要写 2 台 → 计划里两台都算「不在清单」，但原因不能说成设备被删
        HaMapWrites.Plan p = HaMapWrites.plan(cfg(), m("7", j, "8", j));
        assertTrue(p.empty());
        assertEquals(2, p.missingCount());
        assertEquals(0, p.total);
        String note = HaMapWrites.allMissingNote(p);
        assertTrue(note.contains("0 台配置"));
        assertFalse(note.contains("列表数据过期"));
        // 有设备时仍走旧口径（回归）
        HaMapWrites.Plan q = HaMapWrites.plan(cfg("1", "2", "3"), m("7", j));
        assertEquals(1, q.missingCount());
        assertTrue(HaMapWrites.allMissingNote(q).contains("共 3 台"));
    }

    // ---- 夜间自查第 19 轮：applyAsync 的差额（勾选里有已被删掉的台）也要报出来 ----

    @Test
    public void 差额_勾选里有已删的只数那几台() {
        String j = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        java.util.List<String> dids = java.util.Arrays.asList("1", "2", "9", null, "  ", "1");
        // 去重去空后：1、2、9 共 3 台；配置里只有 1、2
        assertEquals(3, HaMapWrites.uniqueDids(dids).size());
        assertEquals(1, HaMapWrites.missedCount(cfg("1", "2"), dids));
        // 与 live 同源：真能写 2 台
        assertEquals(2, HaMapWrites.live(cfg("1", "2"), dids).size());
        // 与 plan 的 missing 同口径
        Map<String, String> req = m("1", j, "2", j, "9", j);
        HaMapWrites.Plan p = HaMapWrites.plan(cfg("1", "2"), req);
        assertEquals(1, p.missingCount());
        // 按「请求写的那批 did」比，不能拿 plan.byDid（那里面只剩能写的）
        assertEquals(p.missingCount(), HaMapWrites.missedCount(cfg("1", "2"), req.keySet()));
    }

    @Test
    public void 差额_同一did重复不算多台() {
        java.util.List<String> dids = java.util.Arrays.asList("1", "1", " 1 ");
        assertEquals(1, HaMapWrites.uniqueDids(dids).size());
        assertEquals(0, HaMapWrites.missedCount(cfg("1"), dids));
        // 配置 0 台时整批都算不在清单（第 18 轮的 0 台口径由 allMissingNote 负责，这里只数台数）
        assertEquals(1, HaMapWrites.missedCount(cfg(), dids));
    }

    @Test
    public void 差额_回执那半句只在不为零时出现() {
        assertEquals("", HaMapWrites.skippedNote(0));
        assertEquals("", HaMapWrites.skippedNote(-1));
        String note = HaMapWrites.skippedNote(2);
        assertTrue(note.contains("另 2 台"));
        assertTrue(note.contains("不在当前清单里了"));
        assertTrue(note.contains("没写"));
        // 不能说成写盘没生效 —— 那会让人去查通道和磁盘
        assertFalse(note.contains("写盘"));
    }

    // ---- 夜间自查第 45 轮：空壳规则（[{}] / [null] / [{"prop":""}]）与 [] 同义 ----

    @Test
    public void 空壳规则数组不算可写() {
        // 一条「带内容」的规则都没有 —— 与 "[]" 是同一件事：写下去＝整份替换成没人看得懂的数组
        assertFalse(HaMapWrites.usable("[{}]"));
        assertFalse(HaMapWrites.usable("[{ }]"));
        assertFalse(HaMapWrites.usable("[{ },{ }]"));
        assertFalse(HaMapWrites.usable("[null]"));
        assertFalse(HaMapWrites.usable("[\"\"]"));
        assertFalse(HaMapWrites.usable("[{\"prop\":\"\",\"entity\":\"   \"}]"));
        assertFalse(HaMapWrites.usable("[{\"caseMap\":{},\"access\":[]}]"));
        // 不误伤：只要有一条带内容就照写
        assertTrue(HaMapWrites.usable("[{ },{\"entity\":\"switch.kt\"}]"));
        assertTrue(HaMapWrites.usable("[{\"prop\":\"2:1\"}]"));   // 只有 prop 的历史写法照旧放行
        assertTrue(HaMapWrites.usable("[{\"on\":true}]"));
        // 不是 JSON 数组的原文仍按旧口径（非空就可写），本轮不扩大到非数组
        assertTrue(HaMapWrites.usable("prop=2:1,entity=switch.kt"));
    }

    @Test
    public void 空壳规则被闸门挡住_原有映射不动也不当成设备被删() {
        String keep = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        SimConfig c = cfg("1", "2");
        c.devices.get(0).extra.put("haMap", keep);   // 1 号本来有一份好映射
        HaMapWrites.Plan p = HaMapWrites.plan(c, m("1", "[{}]", "2", "[null]"));
        // 两台都要求写、两台都还在清单里，但没有一条能写的：空计划、missing 为 0
        // （值在 sanitize 那一步就被剔了，所以 plan.asked() 是 0；调用方报原因用的是它自己那份 byDid.size()）
        assertTrue(p.empty());
        assertEquals(0, p.missingCount());
        assertEquals(0, p.asked());
        assertEquals(2, m("1", "[{}]", "2", "[null]").size());
        // 原有映射一个字节都没动（闸门在写之前，不是写了再回滚）
        assertEquals(keep, c.devices.get(0).extra.get("haMap"));
        // 给用户的原因是「0 条规则，会清空原有映射」，不是「设备被删」也不是「写盘没生效」
        assertEquals("", HaMapWrites.allMissingNote(p));
        String note = HaMapWrites.emptyValueNote(2);   // 与 applyManyAsync 里 asked = byDid.size() 同源
        assertTrue(note.contains("0 条规则"));
        assertTrue(note.contains("勾选 2 台"));
        assertFalse(note.contains("写盘"));
    }
}
