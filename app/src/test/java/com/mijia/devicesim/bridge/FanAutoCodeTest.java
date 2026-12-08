package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.lang.reflect.Constructor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * v466：HA 把「自动」编码成 102 这类超出 0-100 的值时，不能当百分比落点。
 *
 * <p>现场：书房中央空调 HA 侧 fan_modes 是 20/40/60/80/100 + 自动，自动在内部是 102。
 * 旧代码把 102 当第六个百分比值，最高一档吸附到 102 —— 米家拨 7 档，HA 反而变成自动。
 */
public class FanAutoCodeTest {

    private static MiotSpec.Prop prop7() throws Exception {
        JSONObject o = new JSONObject();
        o.put("iid", 2);
        o.put("format", "uint8");
        o.put("access", new JSONArray().put("read").put("write").put("notify"));
        JSONArray vl = new JSONArray();
        vl.put(new JSONObject().put("value", 0).put("description", "Auto").put("comment", "自动"));
        for (int i = 1; i <= 7; i++) {
            vl.put(new JSONObject().put("value", i).put("description", "Level " + i)
                    .put("comment", i + "档"));
        }
        o.put("value-list", vl);
        Constructor<MiotSpec.Prop> c = MiotSpec.Prop.class.getDeclaredConstructor(int.class, JSONObject.class);
        c.setAccessible(true);
        return c.newInstance(2, o);
    }

    private static HaAutoMapper.Proposal run(String... haValues) throws Exception {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("3:2", "climate.ac", "风速");
        p.round = true;
        HaAutoMapper.fillGearPercentSlots(p, prop7(), new JSONArray(java.util.Arrays.asList(haValues)));
        return p;
    }

    private static HaAutoMapper.Slot find(HaAutoMapper.Proposal p, int mi) {
        for (HaAutoMapper.Slot s : p.slots) if (s.mi == mi) return s;
        throw new AssertionError("没有 " + mi + " 档");
    }

    @Test
    public void autoCodeIsNotAPercentSlot() throws Exception {
        HaAutoMapper.Proposal p = run("20", "40", "60", "80", "100", "102");

        assertEquals("102 不能进百分比候选", 5, p.percentCand.size());
        assertEquals("100", find(p, 7).ha);          // 最高档落在满风，不再变自动
        assertEquals("102", find(p, 0).ha);          // 自动档单独绑编码值
        assertFalse(find(p, 0).ignored);
        assertTrue(p.warning.contains("102"));
    }

    @Test
    public void sevenGearsIntoFiveValuesMergesTwo() throws Exception {
        HaAutoMapper.Proposal p = run("20", "40", "60", "80", "100");
        HaAutoMapper.refitPercent(p);

        int live = 0;
        for (HaAutoMapper.Slot s : p.slots) {
            if (s.mi == 0) continue;
            if (!s.ignored) live++;
        }
        assertEquals("7 档塞 5 个值，合并 2 个", 5, live);
        assertEquals("", find(p, 0).ha);
    }
}
