package com.mijia.devicesim.core;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 9 轮：「自动匹配」点一次就该到位 —— 本地没 spec 时当场在线取，并等这一趟回来接着做。
 *
 * <p>以前的写法是 {@code forModelClick} 发出去异步请求、当场返回 null，界面立刻弹
 * 「这台设备还没有 spec，先补全型号库再试」就收工，用户得自己再点一次。这里把顺序钉死：
 * ①本地有 → 一次网络都不发；②本地没有 → 先取一次、发一次请求；③请求回来成功 → 再取一次、拿到就交出去；
 * ④请求回来成功但仍读不出来 → 照实说、不再发第二次；⑤请求失败 → 原因原文给用户，不重试。</p>
 */
public class SpecAwaitTest {

    private static final String MODEL = "xiaomi.airp.ua3";

    private static final String SPEC = "{\"type\":\"urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-ua3:1\","
            + "\"model\":\"" + MODEL + "\",\"services\":[{\"iid\":2,"
            + "\"type\":\"urn:miot-spec-v2:service:air-conditioner:00007801:xiaomi-ua3:1\","
            + "\"properties\":[{\"iid\":1,"
            + "\"type\":\"urn:miot-spec-v2:property:on:00000006:xiaomi-ua3:1\","
            + "\"format\":\"bool\",\"access\":[\"read\",\"write\"]}]}]}";

    private static MiotSpec parse(String json) {
        try {
            return new MiotSpec(new JSONObject(json));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 记账用的取数口：本地这一趟读得到什么由 json 决定。*/
    private static final class Loader implements SpecAwait.Load {
        String json;
        int calls;

        Loader(String json) {
            this.json = json;
        }

        @Override
        public MiotSpec load() {
            calls++;
            return json == null ? null : parse(json);
        }
    }

    /** 记账用的网络口：calls 是「发了几次请求」，thenJson 模拟落盘后本地变成什么。*/
    private static final class Fetcher implements SpecAwait.Fetch {
        final Loader load;
        int calls;
        boolean ok = true;
        String reason = "";
        String thenJson;

        Fetcher(Loader load) {
            this.load = load;
        }

        @Override
        public void start(SpecAwait.Done done) {
            calls++;
            if (thenJson != null) load.json = thenJson;
            done.onResult(ok, reason);
        }
    }

    /** 一次调用里把 spec 与原因都收好；assert 只允许回调一次。*/
    private static final class Recorder implements SpecAwait.Callback {
        final List<MiotSpec> specs = new ArrayList<>();
        final List<String> reasons = new ArrayList<>();

        @Override
        public void onSpec(MiotSpec spec, String reason) {
            specs.add(spec);
            reasons.add(reason);
        }

        MiotSpec spec() {
            assertEquals(1, specs.size());
            return specs.get(0);
        }

        String reason() {
            assertEquals(1, reasons.size());
            return reasons.get(0);
        }
    }

    @Test
    public void 本地有spec就不发网络() {
        Loader load = new Loader(SPEC);
        Fetcher fetch = new Fetcher(load);
        Recorder rec = new Recorder();
        SpecAwait.run(load, fetch, rec);
        assertNotNull(rec.spec());
        assertNull(rec.reason());
        assertEquals(1, load.calls);
        assertEquals(0, fetch.calls);
    }

    @Test
    public void 本地没有就当场取一份() {
        Loader load = new Loader(null);
        Fetcher fetch = new Fetcher(load);
        fetch.thenJson = SPEC;
        Recorder rec = new Recorder();
        SpecAwait.run(load, fetch, rec);
        MiotSpec spec = rec.spec();
        assertNotNull(spec);
        assertEquals(MODEL, spec.model);
        // 取一次 → 发一次请求 → 再取一次（以前少了最后这步，界面直接说没有 spec）
        assertEquals(2, load.calls);
        assertEquals(1, fetch.calls);
    }

    @Test
    public void 取成功但仍读不出来就照实说且不再发第二次请求() {
        Loader load = new Loader(null);
        Fetcher fetch = new Fetcher(load);   // thenJson 留空：回调说成功，本地还是空的
        Recorder rec = new Recorder();
        SpecAwait.run(load, fetch, rec);
        assertNull(rec.spec());
        assertTrue(rec.reason().contains("还是读不出来"));
        assertEquals(2, load.calls);
        assertEquals(1, fetch.calls);   // 关键：不会陷入反复下载那份 7MB 清单
    }

    @Test
    public void 请求失败时原因原样给用户() {
        Loader load = new Loader(null);
        Fetcher fetch = new Fetcher(load);
        fetch.ok = false;
        fetch.reason = "官方库里没有这个型号";
        Recorder rec = new Recorder();
        SpecAwait.run(load, fetch, rec);
        assertNull(rec.spec());
        assertEquals("官方库里没有这个型号", rec.reason());
        assertEquals(1, load.calls);
        assertEquals(1, fetch.calls);
    }

    @Test
    public void 失败没给原因时也不留空() {
        Loader load = new Loader(null);
        Fetcher fetch = new Fetcher(load);
        fetch.ok = false;
        fetch.reason = "   ";
        Recorder rec = new Recorder();
        SpecAwait.run(load, fetch, rec);
        assertEquals("在线取 spec 失败，原因没返回", rec.reason());
        assertEquals(1, load.calls);
    }

    @Test
    public void 本地坏文件也算没有并按取回来的新数据来() {
        // 本地有文件但解析不出来：取数口给 null，随后在线取把好的那份覆盖进去
        Loader load = new Loader("不是 JSON");
        Fetcher fetch = new Fetcher(load);
        fetch.thenJson = SPEC;
        Recorder rec = new Recorder();
        SpecAwait.run(load, fetch, rec);
        assertNotNull(rec.spec());
        assertEquals(2, load.calls);
        assertEquals(1, fetch.calls);
    }

    @Test
    public void 没有网络口时照实说本地没有() {
        Loader load = new Loader(null);
        Recorder rec = new Recorder();
        SpecAwait.run(load, null, rec);
        assertNull(rec.spec());
        assertEquals("本地没有这台设备的 spec", rec.reason());
        assertEquals(1, load.calls);
    }
}
