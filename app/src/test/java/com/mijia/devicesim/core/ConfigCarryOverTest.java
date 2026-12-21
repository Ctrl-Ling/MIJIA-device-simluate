package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 重载配置时的裁决：这一趟读到的东西要不要换掉内存里那份。
 *
 * <p>要守住四件事：① 一份都没读到的重载**不许**把内存里 15 台换成 0 台（钩子侧就是按
 * {@code current()} 注入的，换掉等于模拟设备当场全部消失）；② 真的读到了 0 台（用户在模块里
 * 把设备删空了）照实生效，不能因为「怕清空」把删空挡回去；③ 内存本来就是空的时候照实给空，
 * 不许伪造内容；④ 保留只是「这一趟」的事 —— 下一次读到就换，不需要重进米家。</p>
 */
public class ConfigCarryOverTest {

    private static SimDevice dev(String did, String name) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.name = name;
        d.model = "xiaomi.airc.3rf1r1";
        d.extra.put("haMap", "{\"climate.ke_ting\":\"power\"}");
        return d;
    }

    private static SimConfig cfg(SimDevice... devices) {
        SimConfig c = new SimConfig();
        c.devices = new ArrayList<SimDevice>(Arrays.asList(devices));
        return c;
    }

    private static List<String> dids(SimConfig c) {
        List<String> out = new ArrayList<String>();
        for (SimDevice d : c.devices) out.add(d.did);
        return out;
    }

    /** ① 这一趟三路全空（Provider 不可达、镜像也没了），内存里那 15 台原样留着。*/
    @Test
    public void 没读到的那一趟_内存里的非空配置不许换成0台() {
        SimConfig before = cfg(dev("1", "客厅空调"), dev("2", "主卧空调"), dev("3", "书房空调"));
        SimConfig read = SimConfig.empty();

        SimConfig chosen = ConfigRepository.pickConfig(before, read, false);

        assertSame("没读到时该原样留着内存里那一份", before, chosen);
        assertEquals("台数不许变", 3, chosen.size());
        assertEquals("did 原文不许变", Arrays.asList("1", "2", "3"), dids(chosen));
        assertEquals("haMap 原文不许变", "{\"climate.ke_ting\":\"power\"}",
                chosen.devices.get(0).extra.get("haMap"));
    }

    /** ② 真读到了 0 台（用户删空了）照实生效，不能被「怕清空」挡回去。*/
    @Test
    public void 读到0台照实_用户真的删空了就该是0台() {
        SimConfig before = cfg(dev("1", "客厅空调"), dev("2", "主卧空调"), dev("3", "书房空调"));
        SimConfig read = SimConfig.empty();

        SimConfig chosen = ConfigRepository.pickConfig(before, read, true);

        assertEquals("读到 0 台就是 0 台", 0, chosen.size());
        assertFalse("不该把旧的那份顶回来", chosen == before);
    }

    /** ③ 内存本来就空：没读到也还是空，不许伪造。*/
    @Test
    public void 内存本来就空_没读到还是空_不伪造内容() {
        SimConfig chosen = ConfigRepository.pickConfig(SimConfig.empty(), null, false);
        assertNotNull("不许回 null", chosen);
        assertEquals("台数照实是 0", 0, chosen.size());

        SimConfig chosen2 = ConfigRepository.pickConfig(null, null, false);
        assertNotNull("连 before 都没有时也不许回 null", chosen2);
        assertEquals(0, chosen2.size());
    }

    /** ④ 保留只是这一趟：下一次读到就换，不用重进米家。*/
    @Test
    public void 留着之后下一次读到就更新_写后立刻读() {
        SimConfig before = cfg(dev("1", "客厅空调"), dev("2", "主卧空调"), dev("3", "书房空调"));
        SimConfig carried = ConfigRepository.pickConfig(before, SimConfig.empty(), false);
        assertEquals(3, carried.size());

        SimConfig later = cfg(dev("1", "客厅空调"), dev("2", "主卧空调"));
        SimConfig chosen = ConfigRepository.pickConfig(carried, later, true);

        assertSame("读到新的就换掉，不再抱着旧的", later, chosen);
        assertEquals("台数跟着新读到的那份走", 2, chosen.size());
        assertEquals(Arrays.asList("1", "2"), dids(chosen));
    }

    /** 读到一份更少的也照实换（用户确实删了，不能拿旧的顶回去）。*/
    @Test
    public void 读到的新内容更少也照实换() {
        SimConfig before = cfg(dev("1", "客厅空调"), dev("2", "主卧空调"), dev("3", "书房空调"));
        SimConfig read = cfg(dev("9", "阳台空调"));

        SimConfig chosen = ConfigRepository.pickConfig(before, read, true);

        assertEquals(1, chosen.size());
        assertEquals(Arrays.asList("9"), dids(chosen));
        assertTrue("不是旧的那份", chosen != before);
    }
}
