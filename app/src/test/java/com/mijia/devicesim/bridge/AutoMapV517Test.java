package com.mijia.devicesim.bridge;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** v517：改挂弹窗的类型筛选 + 关键词搜索。*/
public class AutoMapV517Test {

    private static HaEntity e(String id, String name, String state) {
        JSONObject a = new JSONObject();
        try {
            a.put("friendly_name", name);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static List<HaEntity> pool() {
        List<HaEntity> all = new ArrayList<HaEntity>();
        all.add(e("sensor.jia_quan_nong_du", "智能除醛仪 甲醛浓度", "0.06"));
        all.add(e("sensor.pm25_woshi", "卧室 PM2.5", "60"));
        all.add(e("sensor.hai_xin_bing_xiang_temperature_refrigerator_actual",
                "海信冰箱 温度-冷藏室实际", "3"));
        all.add(e("number.hai_xin_bing_xiang_set_temperature_refrigerator",
                "海信冰箱 温度设定-冷藏室", "3.0"));
        all.add(e("input_number.limit", "阈值", "0.1"));
        return all;
    }

    @Test
    public void 按实体类型筛选() {
        List<HaEntity> all = pool();
        assertEquals(3, HaAutoMapper.filterRepoints(all, "sensor", "", 0).size());
        assertEquals(1, HaAutoMapper.filterRepoints(all, "number", "", 0).size());
        assertEquals(1, HaAutoMapper.filterRepoints(all, "input_number", "", 0).size());
        assertEquals(5, HaAutoMapper.filterRepoints(all, "", "", 0).size());
    }

    @Test
    public void 关键词同时搜ID与名称且不区分大小写() {
        List<HaEntity> all = pool();
        assertEquals(1, HaAutoMapper.filterRepoints(all, "", "甲醛", 0).size());
        assertEquals(2, HaAutoMapper.filterRepoints(all, "", "HAI_XIN", 0).size());
        assertEquals(1, HaAutoMapper.filterRepoints(all, "sensor", "pm25", 0).size());
        assertEquals(0, HaAutoMapper.filterRepoints(all, "", "不存在的东西", 0).size());
    }

    @Test
    public void 类型与关键词可以叠加() {
        List<HaEntity> all = pool();
        List<HaEntity> out = HaAutoMapper.filterRepoints(all, "number", "海信", 0);
        assertEquals(1, out.size());
        assertEquals("number.hai_xin_bing_xiang_set_temperature_refrigerator", out.get(0).id);
    }

    @Test
    public void limit只截断显示不影响命中数() {
        List<HaEntity> all = pool();
        assertEquals(2, HaAutoMapper.filterRepoints(all, "sensor", "", 2).size());
        assertEquals(3, HaAutoMapper.filterRepoints(all, "sensor", "", 0).size());
    }
}
