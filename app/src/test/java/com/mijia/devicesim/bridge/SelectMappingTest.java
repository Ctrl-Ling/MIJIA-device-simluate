package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 新版第三方集成把「工作模式」做成了 select（选项是中文），不再是三个互斥 switch。
 *
 * <p>这类实体没有 on/off，只能靠「enumMap + select.select_option(option)」双向对值，
 * 所以这里钉住三件事：能不能识别成模式、选项名对上时生成的对照表、
 * 选项名对不上时要么按顺序推断（标需确认）、要么干脆不生成（别把「设备位置」配上）。
 */
public class SelectMappingTest {

    /** 除醛仪形态的 spec：2:1 电源、2:4 工作模式（0/3/5）、8:1 童锁。 */
    private static MiotSpec dehumidifier() throws Exception {
        String spec = "{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A002:demo:1\","
                + "\"model\":\"xiaomi.airp.mp4\",\"description\":\"除醛仪\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-purifier:0000780B:demo:1\","
                + "\"description\":\"除醛仪\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:1\",\"description\":\"开关\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]},"
                + "{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:mode:00000008:demo:1\",\"description\":\"工作模式\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\",\"notify\"],\"value-list\":["
                + "{\"value\":0,\"description\":\"智能\"},{\"value\":3,\"description\":\"睡眠\"},"
                + "{\"value\":5,\"description\":\"母婴\"}]},"
                + "{\"iid\":6,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:2\",\"description\":\"强效净化\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]}"
                + "]}]}";
        return new MiotSpec(new JSONObject(spec));
    }

    private static HaEntity select(String... options) throws Exception {
        JSONObject a = new JSONObject();
        JSONArray arr = new JSONArray();
        for (String o : options) arr.put(o);
        a.put("options", arr);
        return new HaEntity("select.demo_gong_zuo_mo_shi", "除醛仪工作模式",
                options.length > 0 ? options[0] : "", a);
    }

    private static HaAutoMapper.Proposal byProp(List<HaAutoMapper.Proposal> list, String prop) {
        for (HaAutoMapper.Proposal p : list) if (prop.equals(p.prop)) return p;
        return null;
    }

    /** 有枚举模式的设备，预筛里必须出现 select，否则选择器默认就把这类实体过滤掉了。 */
    @Test
    public void candidateDomainsIncludesSelectForModeSpec() throws Exception {
        Set<String> d = HaAutoMapper.candidateDomains(dehumidifier());
        assertTrue("缺 select 预筛：" + d, d.contains("select"));
    }

    /** 选项名与 spec 枚举名一致：生成 0:智能,3:睡眠,5:母婴，服务是 select.select_option。 */
    @Test
    public void selectOptionsMatchingSpecProduceEnumMap() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(dehumidifier(),
                select("智能", "睡眠", "母婴"));
        HaAutoMapper.Proposal p = byProp(ps, "2:4");
        assertNotNull(ps.toString(), p);
        assertEquals("select.select_option", p.numService);
        assertEquals("option", p.numAttr);
        assertEquals("0:智能,3:睡眠,5:母婴", p.enumMapOfSlots());
        assertEquals(HaAutoMapper.Status.OK, p.status);
        assertTrue(p.enumMapOfSlots(), p.enumMapOfSlots().contains("5:母婴"));
    }

    /**
     * 选项写成「智能模式」这种带后缀的：contain 匹配仍能对上，
     * 但 enumMap 必须写 HA 的原始字符串（下发和反查都按整串比），不能退化成「智能」。
     */
    @Test
    public void suffixedOptionsKeepOriginalHaStrings() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(dehumidifier(),
                select("智能模式", "睡眠模式", "母婴模式"));
        HaAutoMapper.Proposal p = byProp(ps, "2:4");
        assertNotNull("应生成候选：" + ps, p);
        assertEquals("0:智能模式,3:睡眠模式,5:母婴模式", p.enumMapOfSlots());
        assertEquals(HaAutoMapper.Status.OK, p.status);
    }

    /** 选项名完全对不上但数量一致（如 "A"/"B"/"C"）：按顺序推断，并标成需确认。 */
    @Test
    public void unmatchedOptionsWithSameCountAreInferredButFlagged() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(dehumidifier(),
                select("A", "B", "C"));
        HaAutoMapper.Proposal p = byProp(ps, "2:4");
        assertNotNull("数量一致应生成候选：" + ps, p);
        assertEquals(HaAutoMapper.Status.NEEDS_CHOICE, p.status);
        assertEquals("0:A,3:B,5:C", p.enumMapOfSlots());
        assertFalse("推断出来的不能算已确认", p.warning.isEmpty());
    }

    /** 选项数量与米家枚举不一致（「设备位置」这种选择器）：绝不生成，避免把位置配成模式。 */
    @Test
    public void selectWithDifferentOptionCountIsIgnored() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(dehumidifier(),
                select("次卧", "客厅"));
        assertNull("不该生成模式候选：" + ps, byProp(ps, "2:4"));
    }
}
