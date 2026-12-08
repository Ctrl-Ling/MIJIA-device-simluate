package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 门锁映射的语义钉子。
 *
 * <p>门锁和其他品类不一样：HA 的 state 只有 locked / unlocked，服务 lock.lock / lock.unlock
 * 不带参数，所以规矩是「enumMap 双向对状态 + on/off 只决定调哪个服务」，
 * 并且 enumMap 第一条必须是 unlocked（对应 on = unlock）。这几条错了的表现是
 * 「面板上点了开锁，门锁反而锁上」——最难被用户发现、代价最大的一类错。
 */
public class LockMappingTest {

    private static MiotSpec lockSpec(String access, String extra) throws Exception {
        String spec = "{\"type\":\"urn:miot-spec-v2:device:lock:0000A00A:demo:1\","
                + "\"model\":\"demo.lock\",\"description\":\"测试门锁\",\"services\":[{\"iid\":3,"
                + "\"type\":\"urn:miot-spec-v2:service:lock:0000781B:demo:1\",\"description\":\"门锁\","
                + "\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:lock-state:00000000:demo:1\","
                + "\"description\":\"门锁状态\",\"format\":\"uint8\",\"access\":[" + access + "]"
                + extra + "},"
                + "{\"iid\":2,\"type\":\"urn:miot-spec-v2:property:battery-level:0000000E:demo:1\","
                + "\"description\":\"电量\",\"format\":\"uint8\",\"access\":[\"read\",\"notify\"],"
                + "\"value-range\":[0,100,1]}]}]}";
        return new MiotSpec(new JSONObject(spec));
    }

    private static HaEntity lockEntity(boolean withBattery) throws Exception {
        JSONObject a = new JSONObject();
        if (withBattery) a.put("battery_level", 80);
        return new HaEntity("lock.front_door", "大门", "unlocked", a);
    }

    private static HaAutoMapper.Proposal find(List<HaAutoMapper.Proposal> list, String title) {
        for (HaAutoMapper.Proposal p : list) if (title.equals(p.title)) return p;
        return null;
    }

    /** 中文 value-list：0 未锁 / 1 已锁 → 第一条 unlocked，on 必须是 unlock 而不是 lock。 */
    @Test
    public void chineseValueListGeneratesUnlockRule() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(
                lockSpec("\"read\",\"write\",\"notify\"", ", \"value-list\":[{\"value\":0,\"description\":\"未锁\"},"
                        + "{\"value\":1,\"description\":\"已锁\"}]"),
                lockEntity(false));
        HaAutoMapper.Proposal p = find(ps, "门锁状态");
        assertNotNull(p);
        assertEquals("lock.unlock", p.on);
        assertEquals("lock.lock", p.off);
        assertEquals("0:unlocked,1:locked", p.slots.isEmpty() ? "" : p.enumMapOfSlots());
        assertFalse(p.readOnly);
    }

    /** 英文 value-list 同样要认得出，且 unlocked 仍然排第一条。 */
    @Test
    public void englishValueListRecognizesBothStates() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(
                lockSpec("\"read\",\"write\",\"notify\"", ", \"value-list\":[{\"value\":0,\"description\":\"unlocked\"},"
                        + "{\"value\":1,\"description\":\"locked\"}]"),
                lockEntity(false));
        HaAutoMapper.Proposal p = find(ps, "门锁状态");
        assertNotNull(p);
        assertEquals("0:unlocked,1:locked", p.enumMapOfSlots());
    }

    /** spec 只说「上锁/开锁动作」没写状态值时，按 0 未锁 / 1 已锁 生成，但标成需确认。 */
    @Test
    public void missingValueListMarksNeedsChoice() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(
                lockSpec("\"read\",\"write\",\"notify\"", ",\"value-range\":[0,1,1]"), lockEntity(false));
        HaAutoMapper.Proposal p = find(ps, "门锁状态");
        assertNotNull(p);
        assertEquals(HaAutoMapper.Status.NEEDS_CHOICE, p.status);
        assertTrue(p.warning.contains("0=未锁"));
        assertEquals("0:unlocked,1:locked", p.enumMapOfSlots());
    }

    /** 属性只读时只能同步状态，不能生成下发服务（否则点开锁会被静默丢弃）。 */
    @Test
    public void readOnlyStateOnlySyncs() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(
                lockSpec("\"read\",\"notify\"", ", \"value-list\":[{\"value\":0,\"description\":\"未锁\"},"
                        + "{\"value\":1,\"description\":\"已锁\"}]"),
                lockEntity(false));
        HaAutoMapper.Proposal p = find(ps, "门锁状态");
        assertNotNull(p);
        assertTrue(p.readOnly);
        assertEquals("", p.on);
        assertEquals("", p.off);
    }

    /** HA lock 实体带 battery_level 时，把电量另起一条只读规则。 */
    @Test
    public void batteryAttributeGeneratesSecondRule() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(
                lockSpec("\"read\",\"write\",\"notify\"", ", \"value-list\":[{\"value\":0,\"description\":\"未锁\"},"
                        + "{\"value\":1,\"description\":\"已锁\"}]"),
                lockEntity(true));
        HaAutoMapper.Proposal bat = find(ps, "门锁电量（仅同步）");
        assertNotNull(bat);
        assertEquals("battery_level", bat.attr);
        assertTrue(bat.readOnly);
        assertEquals("3:2", bat.prop);
    }

    /** 预筛要把 lock 放进来，否则实体选择器里根本看不到锁实体。 */
    @Test
    public void candidateDomainsIncludesLock() throws Exception {
        Set<String> d = HaAutoMapper.candidateDomains(
                lockSpec("\"read\",\"write\",\"notify\"", ", \"value-list\":[{\"value\":0,\"description\":\"未锁\"},"
                        + "{\"value\":1,\"description\":\"已锁\"}]"));
        assertTrue(d.contains("lock"));
    }
}
