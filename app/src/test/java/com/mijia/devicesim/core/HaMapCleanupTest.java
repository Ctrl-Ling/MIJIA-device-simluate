package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;

/** v555：体检里「清理失效 HA 映射」的纯计算部分。 */
public class HaMapCleanupTest {

    private static SimDevice dev(String map) {
        SimDevice d = new SimDevice();
        d.did = "9000000001";
        d.extra.put("haMap", map);
        return d;
    }

    private static String map(String... entityAndProp) throws Exception {
        JSONArray arr = new JSONArray();
        for (int i = 0; i + 1 < entityAndProp.length; i += 2) {
            JSONObject o = new JSONObject();
            o.put("prop", entityAndProp[i]);
            o.put("entity", entityAndProp[i + 1]);
            arr.put(o);
        }
        return arr.toString();
    }

    @Test
    public void dropsStructuralAndMissingButKeepsLive() throws Exception {
        List<SimDevice> list = new ArrayList<>();
        SimDevice d = dev(map("2:1", "light.on", "3:1", "light.missing", "", "switch.bad"));
        list.add(d);
        Set<String> ha = new HashSet<>();
        ha.add("light.on");

        assertEquals(2, HaMapCleanup.cleanDead(list, ha, true));
        assertEquals(3, d.extra.get("haMap").split("\"entity\"").length - 1);
        assertEquals(2, HaMapCleanup.cleanDead(list, ha, false));
        assertEquals(1, d.extra.get("haMap").split("\"entity\"").length - 1);
    }

    @Test
    public void noHaListOnlyDropsStructural() throws Exception {
        List<SimDevice> list = new ArrayList<>();
        SimDevice d = dev(map("2:1", "light.on", "3:1", "light.missing", "", "switch.bad"));
        list.add(d);
        assertEquals(1, HaMapCleanup.cleanDead(list, null, true));
        assertEquals(1, HaMapCleanup.cleanDead(list, null, false));
    }

    @Test
    public void brokenJsonIsLeftAlone() {
        List<SimDevice> list = new ArrayList<>();
        SimDevice d = dev("not json");
        list.add(d);
        assertEquals(0, HaMapCleanup.cleanDead(list, new HashSet<String>(), false));
        assertEquals("not json", d.extra.get("haMap"));
    }
}
