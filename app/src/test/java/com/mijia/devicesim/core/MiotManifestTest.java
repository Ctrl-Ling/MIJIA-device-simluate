package com.mijia.devicesim.core;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 28 轮：官方库清单检索 / urn 型号复核必须与读侧同一把尺子（忽略大小写）。
 *
 * <p>在线取 spec 的两道判断题以前都逐字比型号：清单里用 {@code indexOf("\"model\":\"<型号>\"")}，
 * urn 复核用 {@code tokenOf(...).equals(...)}。设备型号写成 {@code XIAOMI.AIRP.UA3}、官方记录是
 * 小写时，两道闸一起把同一个型号当成「另一个型号」——界面回「官方库里没有这个型号」/「返回的
 * spec 型号对不上」，可型号库 / 删除 / 读侧 / 缓存早就都按忽略大小写认同一份了。</p>
 *
 * <p>钉住四件事：①大小写不同必须命中；②逐字同名照旧命中，且位置仍指向 {@code "model"} 键首；
 * ③同前缀 / 更短 / 更长的型号一律不算命中（不许拿同族顶替）；④空型号不命中任何记录。
 * 另钉 urn 复核：忽略大小写，空型号永远判「不同」。</p>
 */
public class MiotManifestTest {

    /** 仿官方全量清单：压缩 JSON，键与值之间没有空格。*/
    private static final String BODY = "["
            + "{\"model\":\"xiaomi.airp.ua3\",\"type\":\"urn:miot-spec-v2:device:air-conditioner:"
            + "0000A004:xiaomi-ua3:1\",\"version\":3,\"status\":\"released\"},"
            + "{\"model\":\"xiaomi.airp.ua3\",\"type\":\"urn:miot-spec-v2:device:air-conditioner:"
            + "0000A004:xiaomi-ua3:2\",\"version\":2,\"status\":\"developing\"},"
            + "{\"model\":\"xiaomi.airp.ua3x\",\"type\":\"urn:miot-spec-v2:device:air-conditioner:"
            + "0000A004:xiaomi-ua3x:1\",\"version\":1,\"status\":\"released\"},"
            + "{\"model\":\"xiaomi.airp.ua\",\"type\":\"urn:miot-spec-v2:device:air-conditioner:"
            + "0000A004:xiaomi-ua:1\",\"version\":7,\"status\":\"released\"},"
            + "{\"model\":\"lumi.sensor_ht.agl02\",\"type\":\"urn:miot-spec-v2:device:sensor-ht:"
            + "0000A00B:lumi-agl02:1\",\"version\":1,\"status\":\"released\"}"
            + "]";

    @Test
    public void 大小写不同也能搜到同一个型号() {
        List<Integer> hits = MiotManifest.hits(BODY, "XIAOMI.AIRP.UA3");
        // 两条 xiaomi.airp.ua3（不同版本）都要命中，且不是 ua3x / ua 那两条
        assertEquals(2, hits.size());
        for (int idx : hits) assertTrue(BODY.startsWith("\"model\":\"xiaomi.airp.ua3\"", idx));
    }

    @Test
    public void 逐字同名照旧命中且位置指向model键() {
        List<Integer> hits = MiotManifest.hits(BODY, "xiaomi.airp.ua3");
        assertEquals(2, hits.size());
        // parseHit 依赖这个位置往前找最近的 '{'，挪了就会截错记录
        assertTrue(BODY.startsWith("\"model\":\"xiaomi.airp.ua3\"", hits.get(0)));
        assertTrue(hits.get(0) < hits.get(1));
        assertEquals(1, MiotManifest.hits(BODY, "LUMI.SENSOR_HT.AGL02").size());
    }

    @Test
    public void 同前缀与更短的型号一条都不算() {
        // 改之前这里可能靠 public 端逐字命中；改之后必须仍然一条不认，不许拿同族顶替
        assertEquals(0, MiotManifest.hits(BODY, "xiaomi.airp").size());
        assertEquals(0, MiotManifest.hits(BODY, "xiaomi.airp.ua33").size());
        assertEquals(0, MiotManifest.hits(BODY, "airp.ua3").size());
    }

    @Test
    public void 首尾空白不影响命中() {
        assertEquals(2, MiotManifest.hits(BODY, "  xiaomi.airp.ua3  ").size());
    }

    @Test
    public void 空型号与空原文不命中任何记录() {
        assertEquals(0, MiotManifest.hits(BODY, "").size());
        assertEquals(0, MiotManifest.hits(BODY, "   ").size());
        assertEquals(0, MiotManifest.hits(BODY, null).size());
        assertEquals(0, MiotManifest.hits(null, "xiaomi.airp.ua3").size());
        // 只有键没有值（截断的清单）也不能把后面整份当成命中
        assertEquals(0, MiotManifest.hits("[{\"model\":", "xiaomi.airp.ua3").size());
    }

    @Test
    public void urn型号复核忽略大小写() {
        assertTrue(MiotManifest.sameProduct("xiaomi.airp.ua3", "XIAOMI.AIRP.UA3"));
        assertTrue(MiotManifest.sameProduct("XIAOMI.AIRP.UA3", "xiaomi.airp.ua3"));
        // 同品牌不同产品、同产品不同品牌都不算同一个
        assertFalse(MiotManifest.sameProduct("xiaomi.airp.ua4", "xiaomi.airp.ua3"));
        assertFalse(MiotManifest.sameProduct("roborock.vacuum.a64", "xiaomi.vacuum.a64"));
        // 没写型号的 spec 不能顶替任何型号
        assertFalse(MiotManifest.sameProduct("", "xiaomi.airp.ua3"));
        assertFalse(MiotManifest.sameProduct(null, "xiaomi.airp.ua3"));
        assertFalse(MiotManifest.sameProduct("xiaomi.airp.ua3", "   "));
    }

    @Test
    public void 品牌产品标记取首尾两段() {
        assertEquals("xiaomi-ua3", MiotManifest.productToken("xiaomi.airp.ua3"));
        assertEquals("lumi-agl02", MiotManifest.productToken("lumi.sensor_ht.agl02"));
        // 只有一段的型号原样返回，不造出一个假标记
        assertEquals("xiaomi", MiotManifest.productToken("xiaomi"));
        assertEquals("", MiotManifest.productToken("  "));
    }

    /* ---------- 第 30 轮：导入一份 spec 时型号从哪儿来 ---------- */

    /** 12 个内置 spec 的 type / 文件名对照（内置库全是「urn 第 6 段 = 品牌-产品」，没有 model 字段）。*/
    private static final String[][] BUILTIN = {
            {"lumi.gateway.mgl03", "urn:miot-spec-v2:device:gateway:0000A019:lumi-mgl03:1"},
            {"lumi.plug.sacn02", "urn:miot-spec-v2:device:outlet:0000A002:lumi-sacn02:1"},
            {"lumi.sensor_ht.agl02", "urn:miot-spec-v2:device:temperature-humidity-sensor:0000A00A:lumi-agl02:1"},
            {"mijia.vacuum.v3", "urn:miot-spec-v2:device:vacuum:0000A006:mijia-v3:1"},
            {"miot.sensor_ht.s2", "urn:miot-spec-v2:device:temperature-humidity-sensor:0000A00A:miot-s2:1"},
            {"roborock.vacuum.a64", "urn:miot-spec-v2:device:vacuum:0000A006:roborock-a64:1"},
            {"viomi.waterheater.u34", "urn:miot-spec-v2:device:water-heater:0000A02A:viomi-u34:1"},
            {"xiaomi.lock.s1", "urn:miot-spec-v2:device:lock:0000A038:xiaomi-s1:3"},
            {"xiaomi.plug.mcn003", "urn:miot-spec-v2:device:outlet:0000A002:xiaomi-mcn003:1"},
            {"xiaomi.wifispeaker.l17a", "urn:miot-spec-v2:device:speaker:0000A015:xiaomi-l17a:2"},
            {"yeelink.light.bslamp2", "urn:miot-spec-v2:device:light:0000A001:yeelink-bslamp2:2"},
            {"yeelink.light.spot1", "urn:miot-spec-v2:device:light:0000A001:yeelink-spot1:1"},
    };

    @Test
    public void urn取的是品牌产品段而不是版本号() {
        // 下标 6 是版本号（1/3/2 各不相同）：取错段就会把每份 spec 都写到同一个键上
        assertEquals("xiaomi-3rf1r1",
                MiotManifest.urnToken("urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-3rf1r1:1"));
        assertEquals("xiaomi-s1",
                MiotManifest.urnToken("urn:miot-spec-v2:device:lock:0000A038:xiaomi-s1:3"));
        int resolved = 0;
        for (String[] row : BUILTIN) {
            String token = MiotManifest.urnToken(row[1]);
            assertEquals(MiotManifest.productToken(row[0]), token);
            // 版本号绝不能被当成标记
            assertFalse(token.matches("\\d+"));
            resolved++;
        }
        assertEquals(12, resolved);
        // 没有版本段（少一段）也照样取到品牌-产品，不整串回退
        assertEquals("xiaomi-s1",
                MiotManifest.urnToken("urn:miot-spec-v2:device:lock:0000A038:xiaomi-s1"));
        // service / property 的 urn 也带这段，但那不是设备型号
        assertEquals("", MiotManifest.urnToken(
                "urn:miot-spec-v2:service:air-conditioner:0000780A:xiaomi-3rf1r1:1"));
        assertEquals("", MiotManifest.urnToken("xiaomi.airp.ua3"));
        assertEquals("", MiotManifest.urnToken("urn:miot-spec-v2:device:lock"));
        assertEquals("", MiotManifest.urnToken(""));
        assertEquals("", MiotManifest.urnToken("   "));
        assertEquals("", MiotManifest.urnToken(null));
    }

    @Test
    public void 按标记找型号只认整段且撞了就回两条() {
        List<String> known = java.util.Arrays.asList(
                "xiaomi.airp.ua3", "XIAOMI.AIRP.UA3", "xiaomi.airp.ua3x", "xiaomi.airp.ua",
                "xiaomi.airc.3rf1r1", null, "  ", "lumi.sensor_ht.agl02");
        // 忽略大小写 + 去重：大写那条不额外算一个
        assertEquals(java.util.Arrays.asList("xiaomi.airp.ua3"),
                MiotManifest.modelsForToken("xiaomi-ua3", known));
        // 同前缀 / 更短的不算
        assertEquals(java.util.Arrays.asList("xiaomi.airp.ua3"),
                MiotManifest.modelsForToken("XIAOMI-UA3", known));
        // 只比「品牌-产品」：两段型号会和三段撞在同一个标记上，必须如实回两条让调用方判「不确定」
        List<String> two = MiotManifest.modelsForToken("xiaomi-3rf1r1",
                java.util.Arrays.asList("xiaomi.airc.3rf1r1", "xiaomi.airp.3rf1r1"));
        assertEquals(2, two.size());
        assertEquals("xiaomi.airc.3rf1r1", two.get(0));
        assertEquals("xiaomi.airp.3rf1r1", two.get(1));
        // 空标记 / 空清单不许把谁都算命中
        assertEquals(0, MiotManifest.modelsForToken("", known).size());
        assertEquals(0, MiotManifest.modelsForToken("   ", known).size());
        assertEquals(0, MiotManifest.modelsForToken(null, known).size());
        assertEquals(0, MiotManifest.modelsForToken("xiaomi-ua3", null).size());
    }

    @Test
    public void 导入型号_内容写了就不许被键或urn顶掉() {
        List<String> known = java.util.Arrays.asList("xiaomi.airp.ua3");
        // 原文自己写了型号：一个字都不改，也不被批量键 / urn 覆盖
        MiotManifest.Pick p = MiotManifest.pickImportModel("  用户手写的.型号  ",
                "xiaomi.airp.ua3",
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-3rf1r1:1", known);
        assertTrue(p.ok());
        assertEquals("用户手写的.型号", p.model);
        assertEquals(MiotManifest.FROM_CONTENT, p.source);
        // 没有 model 才用批量键
        p = MiotManifest.pickImportModel("", "xiaomi.lock.s1", "", known);
        assertEquals("xiaomi.lock.s1", p.model);
        assertEquals(MiotManifest.FROM_KEY, p.source);
        // 键不像型号（有空格 / 没点）就当没给，继续走 urn
        p = MiotManifest.pickImportModel("", "主卧空调", "", known);
        assertFalse(p.ok());
        assertEquals(0, p.source);
        p = MiotManifest.pickImportModel("", "  ", "", known);
        assertFalse(p.ok());
    }

    @Test
    public void 导入型号_配不上就不入库并给出原文() {
        List<String> known = java.util.Arrays.asList(
                "xiaomi.airp.ua3", "lumi.sensor_ht.agl02", "xiaomi.airc.3rf1r1",
                "xiaomi.airp.3rf1r1");
        // 唯一命中：按 urn 认成真型号（正是 urn 反推做不到的那 6/6）
        MiotManifest.Pick p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-ua3:1", known);
        assertTrue(p.ok());
        assertEquals("xiaomi.airp.ua3", p.model);
        assertEquals(MiotManifest.FROM_URN, p.source);
        // 撞上两个型号：不许挑一个，说清是哪两个
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-3rf1r1:1", known);
        assertFalse(p.ok());
        assertTrue(p.why.contains("能对上 2 个型号"));
        assertTrue(p.why.contains("xiaomi.airc.3rf1r1"));
        assertTrue(p.why.contains("xiaomi.airp.3rf1r1"));
        // 本机没有对得上的型号：把 urn 能推成什么写出来
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-zz99:1", known);
        assertFalse(p.ok());
        assertTrue(p.why.contains("xiaomi-zz99"));
        // type 不是 device urn / 根本没有 type：都要说清，不许拿整串 urn 当型号
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:service:air-conditioner:0000780A:xiaomi-ua3:1", known);
        assertFalse(p.ok());
        assertTrue(p.why.contains("不是 miot-spec 的 device urn"));
        p = MiotManifest.pickImportModel("", null, "", known);
        assertFalse(p.ok());
        assertTrue(p.why.contains("也没有 type"));
        // 空型号一定不 ok，返回的 model 是空串（调用方照此不入库）
        assertEquals("", p.model);
    }

    /**
     * 第 31 轮：已知名单（型号库已有 spec + 当前设备型号）空着的时候，再看本机型号目录。
     *
     * <p>这条正是「先导入 spec、后建设备」的场景：用户换机后先导 spec，设备列表还没建，已知名单是空的，
     * urn 唯一命中永远落空。目录里型号是全的（内置目录实测 12,338 条，7 个真型号全在），
     * 所以点一次就能落对键 —— 但对不上唯一就得如实拒收，不许拿同族顶替。</p>
     */
    @Test
    public void 导入型号_已知名单空时再看型号目录() {
        java.util.List<String> none = java.util.Collections.emptyList();
        // 内置目录里真实存在的牌子-产品标记（与 DeviceCatalog 同一条 productToken 尺子）
        java.util.Collection<String> catalog = new java.util.LinkedHashSet<>(java.util.Arrays.asList(
                "bull.airer.v1", "robam.hood.81i1", "xiaomi.airp.ua3", "xiaomi.airc.3rf1r1",
                "xiaomi.lock.s1", "xiaomi.bhf_light.s1", "xiaomi.wifispeaker.l17a"));
        // 目录里唯一命中 → 入库，来源记 FROM_URN
        MiotManifest.Pick p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-ua3:1", none, catalog);
        assertTrue(p.ok());
        assertEquals("xiaomi.airp.ua3", p.model);
        assertEquals(MiotManifest.FROM_URN, p.source);
        // 目录里两个型号共用一个标记（xiaomi-s1 真的有：lock 与 bhf_light）→ 不猜，说清是哪两个
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:lock:0000A038:xiaomi-s1:3", none, catalog);
        assertFalse(p.ok());
        assertTrue(p.why.contains("能对上 2 个型号"));
        assertTrue(p.why.contains("xiaomi.lock.s1"));
        assertTrue(p.why.contains("xiaomi.bhf_light.s1"));
        // 目录也没有 → 还是那句原文，不写任何键
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-zz99:1", none, catalog);
        assertFalse(p.ok());
        assertTrue(p.why.contains("本机没有对得上的型号"));
        // 已知名单里已经唯一命中 → 目录那条（即便会撞）不许推翻它
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:lock:0000A038:xiaomi-s1:3",
                java.util.Arrays.asList("xiaomi.lock.s1"), catalog);
        assertTrue(p.ok());
        assertEquals("xiaomi.lock.s1", p.model);
        // 已知名单里已经撞两条 → 目录里只剩一条也不许拿它「裁决」
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-3rf1r1:1",
                java.util.Arrays.asList("xiaomi.airp.3rf1r1", "xiaomi.airc.3rf1r1"),
                java.util.Arrays.asList("xiaomi.airp.3rf1r1"));
        assertFalse(p.ok());
        assertTrue(p.why.contains("能对上 2 个型号"));
        // 不给目录（null）／目录与已知是同一份 → 行为与第 30 轮完全一致
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-ua3:1", none, null);
        assertFalse(p.ok());
        p = MiotManifest.pickImportModel("", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-ua3:1", none, none);
        assertFalse(p.ok());
        // 内容写了型号：目录再大也不参与，一个字都不改
        p = MiotManifest.pickImportModel("用户手写的.型号", null,
                "urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-ua3:1", none, catalog);
        assertEquals("用户手写的.型号", p.model);
        assertEquals(MiotManifest.FROM_CONTENT, p.source);
    }

    /** 第 31 轮：候选可以是任何 Collection（目录给的是 keySet 只读视图，不为查重抄成 List）。*/
    @Test
    public void 按标记找型号_候选可以是只读集合视图() {
        java.util.Collection<String> view = java.util.Collections.unmodifiableSet(
                new java.util.LinkedHashSet<>(java.util.Arrays.asList(
                        "xiaomi.airp.ua3", "XIAOMI.AIRP.UA3", "xiaomi.ua3", "xiaomi.airp.ua3x")));
        List<String> hit = MiotManifest.modelsForToken("xiaomi-ua3", view);
        // 三段与两段共用同一个标记 → 如实两条；大小写重复只算一条；同前缀不算
        assertEquals(2, hit.size());
        assertEquals("xiaomi.airp.ua3", hit.get(0));
        assertEquals("xiaomi.ua3", hit.get(1));
    }
}
