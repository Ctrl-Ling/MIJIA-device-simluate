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
}
