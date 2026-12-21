package com.mijia.devicesim.core;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 8 轮：spec 负缓存不该把「在线取」这一趟一起挡掉。
 *
 * <p>v682 的点击入口是「先作废缓存、本地取；没有就当场发一次在线取」。可第一趟本地取失败
 * 刚好把这个型号记进了 {@code sMissing}，第二趟被负缓存直接短路 —— 在线取一次都没发出过。
 * 同一道闸也挡着钩子里的 {@code forModelOnline}，所以自动路径永远拿不到 spec，
 * 只有详情页那颗直接走 {@code SpecFetcher} 的「在线取 spec」按钮能成，
 * 正是用户那句「还是不行，要点击在线取 spec 才可以」。</p>
 *
 * <p>钉住四件事：①本地取失败后确实记负缓存、不再重复读；②紧接着那趟在线取必须真的去读、真的发请求；
 * ③同型号在线取只发一次；④本地有 spec 时绝不发请求。</p>
 */
public class SpecLookupTest {

    private static final String MODEL = "xiaomi.airp.ua3";

    private static final String SPEC = "{\"type\":\"urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-ua3:1\","
            + "\"model\":\"" + MODEL + "\",\"services\":[{\"iid\":2,"
            + "\"type\":\"urn:miot-spec-v2:service:air-conditioner:00007801:xiaomi-ua3:1\","
            + "\"properties\":[{\"iid\":1,"
            + "\"type\":\"urn:miot-spec-v2:property:on:00000006:xiaomi-ua3:1\","
            + "\"format\":\"bool\",\"access\":[\"read\",\"write\"]}]}]}";

    /** 计数用的假取数口：记下每趟到底读了几次、要了几次在线取。*/
    private static final class Fake implements SpecRepository.Lookup {
        final List<String> loaded = new ArrayList<>();
        final List<String> fetched = new ArrayList<>();
        String json;   // null = 本地没有
        /** 与真实通道同义：读回 null 时「这趟没读到结论」还是「确实没有」。*/
        boolean inconclusive;

        Fake(String json) {
            this.json = json;
        }

        @Override
        public String load(String model, boolean[] said) {
            loaded.add(model);
            if (said != null) said[0] = json == null && inconclusive;
            return json;
        }

        @Override
        public void requestFetch(String model) {
            fetched.add(model);
        }

        int loads() {
            return loaded.size();
        }

        int fetches() {
            return fetched.size();
        }
    }

    @Before
    public void reset() {
        SpecRepository.clearCache();
        SpecRepository.sClock = new SpecRepository.Clock() {
            @Override
            public long now() {
                return System.currentTimeMillis();
            }
        };
    }

    /** 固定时钟：证明「没读到」的负缓存会过期重试、「确实没有」的不会。*/
    private static final class FixedClock implements SpecRepository.Clock {
        long t;

        FixedClock(long t) {
            this.t = t;
        }

        @Override
        public long now() {
            return t;
        }
    }

    @Test
    public void 本地取失败后不再重复读盘() {
        Fake f = new Fake(null);
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
        // 第二趟本地取：负缓存生效，连读盘都不去
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
    }

    @Test
    public void 紧接着的在线取必须真的发出去() {
        Fake f = new Fake(null);
        // forModelClick 的第一趟：本地取，失败并记负缓存
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        // 第二趟：在线取放行 —— 这一趟以前被 sMissing 直接挡回，一次都没发出去
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(2, f.loads());
        assertEquals(1, f.fetches());
        assertEquals(MODEL, f.fetched.get(0));
    }

    @Test
    public void 同型号在线取只发一次() {
        Fake f = new Fake(null);
        SpecRepository.lookup(MODEL, true, f);
        assertEquals(1, f.fetches());
        // 异步结果还没落地：第二趟不再发请求，也不再多读一趟盘（回到负缓存）
        SpecRepository.lookup(MODEL, true, f);
        assertEquals(1, f.loads());
        assertEquals(1, f.fetches());
    }

    @Test
    public void 本地有spec时不发请求() {
        Fake f = new Fake(SPEC);
        MiotSpec spec = SpecRepository.lookup(MODEL, true, f);
        assertNotNull(spec);
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
        // 命中缓存：同一个对象、不再读盘
        assertEquals(spec, SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
    }

    @Test
    public void 补全型号库后按新数据来() {
        Fake f = new Fake(null);
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        // 导入/在线取落地后 SpecFetcher 调的就是这个
        SpecRepository.invalidate(MODEL);
        f.json = SPEC;
        assertNotNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(2, f.loads());
    }

    @Test
    public void 解析失败也记负缓存且不因它误发请求() {
        // 本地有文件但内容坏了：算「没有」，但这不是「本地没有」，不发在线取
        // （在线取只在 json == null 时进行，这条口径本轮不动）
        Fake f = new Fake("不是 JSON");
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(0, f.fetches());
    }

    @Test
    public void 空型号不读盘也不发请求() {
        Fake f = new Fake(SPEC);
        assertNull(SpecRepository.lookup(null, true, f));
        assertNull(SpecRepository.lookup("", true, f));
        assertEquals(0, f.loads());
        assertEquals(0, f.fetches());
    }

    // ---- 夜间自查第 12 轮：缓存键必须与读盘口径一致（去空白 + 忽略大小写）----

    private static final String UPPER = MODEL.toUpperCase(java.util.Locale.ROOT);

    @Test
    public void 负缓存按忽略大小写共用() {
        Fake f = new Fake(null);
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        // 型号库里那条是大写：同一台设备不该再读一遍盘、更不该被当成另一个型号
        assertNull(SpecRepository.lookup(UPPER, false, f));
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
    }

    @Test
    public void 正缓存按忽略大小写共用只读一次盘() {
        Fake f = new Fake(SPEC);
        assertNotNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(1, f.loads());
        MiotSpec again = SpecRepository.lookup(UPPER, false, f);
        assertNotNull(again);
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
    }

    @Test
    public void 导入时大小写与设备型号不一致也能立刻生效() {
        Fake f = new Fake(null);
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        f.json = SPEC;
        // 型号库里导入/删除/在线取落地时传进来的就是「库里那个名字」，大小写可能不同
        SpecRepository.invalidate(UPPER);
        MiotSpec spec = SpecRepository.lookup(MODEL, false, f);
        assertNotNull(spec);
        assertEquals(2, f.loads());
        assertEquals(0, f.fetches());
    }

    // ---- 夜间自查第 20 轮：米家进程侧的正缓存要有跨进程作废入口 ----

    /** 造一份「服务条数可控」的合法 spec：用来分辨读到的是旧那份还是新那份。*/
    private static String specWith(int services) {
        StringBuilder sb = new StringBuilder("{\"type\":\"urn:miot-spec-v2:device:air-conditioner:"
                + "0000A004:xiaomi-ua3:1\",\"model\":\"" + MODEL + "\",\"services\":[");
        for (int i = 0; i < services; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"iid\":").append(2 + i)
                    .append(",\"type\":\"urn:miot-spec-v2:service:air-conditioner:00007801:xiaomi-ua3:")
                    .append(1 + i).append(":1\",\"properties\":[{\"iid\":1,"
                    + "\"type\":\"urn:miot-spec-v2:property:on:00000006:xiaomi-ua3:1\","
                    + "\"format\":\"bool\",\"access\":[\"read\",\"write\"]}]}");
        }
        return sb.append("]}").toString();
    }

    @Test
    public void 写后立刻读_收到spec变更后读到的是新内容() {
        Fake f = new Fake(specWith(1));
        MiotSpec old = SpecRepository.lookup(MODEL, false, f);
        assertNotNull(old);
        assertEquals(1, old.services.size());
        assertEquals(1, f.loads());
        // 用户在模块界面重导/换掉了这份 spec：Provider 里已经是新文件
        f.json = specWith(3);
        // 没有作废入口时，米家侧继续命中旧那份 —— 面板与自动化都是旧的，直到进程重启
        assertEquals(1, SpecRepository.lookup(MODEL, false, f).services.size());
        assertEquals(1, f.loads());
        // 观察者收到 PATH_SPEC 的 notify 后做的就是这个
        SpecRepository.clearCache();
        MiotSpec fresh = SpecRepository.lookup(MODEL, false, f);
        assertNotNull(fresh);
        assertEquals(3, fresh.services.size());
        assertEquals(2, f.loads());
    }

    @Test
    public void 作废时负缓存与已试过在线取一并清掉() {
        Fake f = new Fake(null);
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(1, f.fetches());
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(1, f.fetches());   // 试过就不在热路径上反复发
        SpecRepository.clearCache();
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(2, f.fetches());   // 作废后重新放行一趟
        assertEquals(2, f.loads());
    }

    @Test
    public void 在线取只发一次的判断也按忽略大小写() {
        Fake f = new Fake(null);
        SpecRepository.lookup(MODEL, true, f);
        assertEquals(1, f.fetches());
        // 换个大小写再点一下：不是「另一个型号」，不该再下一次 7MB 清单
        SpecRepository.lookup(UPPER, true, f);
        assertEquals(1, f.fetches());
        assertEquals(1, f.loads());
    }

    @Test
    public void 首尾空白不造出第二个型号() {
        Fake f = new Fake(null);
        assertNull(SpecRepository.lookup(" " + MODEL + " ", false, f));
        assertEquals(1, f.loads());
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        // 只有空白不是型号：不读盘、不发请求
        assertNull(SpecRepository.lookup("   ", true, f));
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
    }

    /**
     * 夜间自查第 32 轮：导入那道闸与读侧必须是同一把尺子。
     *
     * <p>以前 {@code importSpec} 只验 JSON 语法，于是这里这份「services 是空数组」的壳子
     * 能写进盘、回执报「入库 1 个型号」，型号库里也多一行；而 {@code lookup} 每次读都判
     * {@code isValid() == false}、记负缓存 —— 写进去了、读不回来，界面永远空白。</p>
     */
    @Test
    public void 读侧判无效的空壳spec_写侧闸门也判无效() {
        String shell = "{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A007:xiaomi-ua3:1\","
                + "\"services\":[]}";
        Fake f = new Fake(shell);
        assertNull("读侧按无效丢掉", SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        assertEquals("丢无效不该顺带去在线取", 0, f.fetches());
        // 写侧现在问的就是这个判据：同一份内容必须被判「不能用」并给出原文
        String why;
        try {
            why = MiotSpec.whyUnusable(new JSONObject(shell));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        assertFalse(why, why.isEmpty());
        assertTrue("原因要落到回执里，能看出是 services 没了", why.contains("services"));
    }

    /**
     * 夜间自查第 33 轮：写盘失败的原因不许空着。
     *
     * <p>以前 {@code importSpec} 写失败只回 false，调用方拿不到任何原因，界面就落成
     * 「另 1 份没导入：」（冒号后空白）或「没有导入任何型号：文件里没有可入库的 spec」——
     * 真相是配置通道一次都没写进去。现在失败原因走返回值（不再读进程级的 lastPutError，
     * 那个单值会被别的写入顶掉），并且缺原因时也补一句兜底原文。</p>
     */
    @Test
    public void 写盘失败的原因不许空着() {
        // 通道自己会给原因：ctx 为空这一支不碰 Bundle，单测里能真跑到
        String err = ConfigChannel.writeSpecError(null, MODEL, "{}");
        assertNotNull("写失败必须有原因", err);
        assertTrue(err, err.contains("ctx"));
        assertFalse("同一个入参走旧布尔口还是 false", ConfigChannel.writeSpec(null, MODEL, "{}"));

        // 原因带型号落地，回执能直接给人看
        String note = SpecRepository.writeFailNote(MODEL, err);
        assertTrue(note, note.startsWith(MODEL + "："));
        assertTrue(note, note.contains(err));
        assertTrue(note, note.contains("没能写进配置通道"));

        // 老版 Provider 没给原因 / 异常消息为 null：也不许留空
        for (String blank : new String[]{null, "", "   "}) {
            String fallback = SpecRepository.writeFailNote(MODEL, blank);
            assertTrue(fallback, fallback.startsWith(MODEL + "："));
            assertTrue("空原因要有兜底原文: " + fallback, fallback.contains("没有给出原因"));
        }

        // 型号本身空白：不留「：」开头的怪句
        String noModel = SpecRepository.writeFailNote("  ", "服务端拒绝");
        assertFalse(noModel, noModel.startsWith("："));
        assertTrue(noModel, noModel.contains("服务端拒绝"));
        // 型号两侧空白收掉
        assertEquals(MODEL + "：没能写进配置通道 —— x",
                SpecRepository.writeFailNote("  " + MODEL + "  ", "  x  "));
    }

    /**
     * 夜间自查第 34 轮：读不回来的那份不许挡住后面能用的那份。
     *
     * <p>以前 {@code loadJson} 是「谁先回非 null 就用谁」。Provider 里留着一份空壳
     * （旧版本只验 JSON 语法时导进去的、被截断后仍能解析的）时，同型号的内置 assets
     * 根本没机会被读到：{@code lookup} 解析出来判无效、记进负缓存，面板永久空白 ——
     * 型号库那行明明亮着、内置那份也好好的。</p>
     */
    @Test
    public void 读不回来的那份不许挡住后面能用的那份() {
        String shell = "{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A007:xiaomi-ua3:1\","
                + "\"services\":[]}";
        // ① 空壳在前、好的在后 → 用后面那份（旧口径会直接返回空壳，面板永久空白）
        assertEquals(SPEC, SpecRepository.firstUsable(MODEL, () -> shell, () -> SPEC));
        // ② 解析不出来的在前也不挡
        assertEquals(SPEC, SpecRepository.firstUsable(MODEL, () -> "{\"services\":", () -> SPEC));
        // ③ 全都不行就回 null（不伪造内容）
        assertNull(SpecRepository.firstUsable(MODEL, () -> shell, () -> "{}"));
        assertNull(SpecRepository.firstUsable(MODEL));
        // ④ 前一份能用就不读后面 —— 每帧都会取 spec，跨进程读不能涨
        final int[] reads = {0};
        assertEquals(SPEC, SpecRepository.firstUsable(MODEL,
                () -> {
                    reads[0]++;
                    return SPEC;
                },
                () -> {
                    reads[0]++;
                    return shell;
                }));
        assertEquals(1, reads[0]);
        // ⑤ 这一路没读到（null）就跳过，接着试下一份
        assertEquals(SPEC, SpecRepository.firstUsable(MODEL, () -> null, () -> SPEC));
    }

    // ---- 夜间自查第 35 轮：Provider 超时 / 读失败不许钉成「本地没有」----

    @Test
    public void 超时读不到_过一阵自己重读_不用重进米家() {
        FixedClock clock = new FixedClock(1_000_000L);
        SpecRepository.sClock = clock;
        Fake f = new Fake(null);
        f.inconclusive = true;          // Provider 冷启动超时：说不清有没有
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        // 同一时刻再来：负缓存仍然挡着（不许每帧都跨进程）
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        // 模块进程起来了、spec 本来就在：过了有效期这一趟自己重读出来
        clock.t += SpecRepository.RETRY_UNREAD_MS + 1;
        f.json = SPEC;
        f.inconclusive = false;
        MiotSpec spec = SpecRepository.lookup(MODEL, false, f);
        assertNotNull(spec);
        assertEquals(2, f.loads());
        // 读到就进正缓存：之后不再读盘
        assertEquals(spec, SpecRepository.lookup(MODEL, false, f));
        assertEquals(2, f.loads());
    }

    @Test
    public void 确实没有的型号不会被时间放行_不制造跨进程风暴() {
        FixedClock clock = new FixedClock(1_000_000L);
        SpecRepository.sClock = clock;
        Fake f = new Fake(null);        // inconclusive = false：Provider 明确答没有
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        clock.t += 60L * 60L * 1000L;   // 一小时
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
    }

    // ---- 夜间自查第 43 轮：「没读到」不许被当成「本地没有」，更不许拿它去打整份清单 ----

    /**
     * 冷启动那 800ms 超时（Provider 还没起来）不是「本地没有」。
     *
     * <p>第 35 轮只让负缓存别把这种结论钉死；可紧接着的在线取判断还在用同一个 NULL，
     * 于是钩子里 {@code forModelOnline}（设备列表、造设备对象、读属性都走它）每台发一次下载，
     * 整份清单（约 3MB 字符 / 12,338 条）白下一趟；{@code store} 落的是官方那份，
     * 真写进去了就把用户自己导入的 spec 顶掉；{@code sFetchTried} 还被这一趟占掉，
     * 等 Provider 起来、真该取的时候反而取不了。</p>
     */
    @Test
    public void 没读到结论时不发在线取_也不占掉那一趟() {
        FixedClock clock = new FixedClock(3_000_000L);
        SpecRepository.sClock = clock;
        Fake f = new Fake(null);
        f.inconclusive = true;              // Provider 超时：这一趟根本没问出结论
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(1, f.loads());
        assertEquals("没读到不等于本地没有，不许去打整份清单", 0, f.fetches());
        // 模块进程起来了，Provider 明确答「没有」：这一趟该取、而且没被上面那趟占掉
        clock.t += SpecRepository.RETRY_UNREAD_MS + 1;
        f.inconclusive = false;
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(2, f.loads());
        assertEquals(1, f.fetches());
        assertEquals(MODEL, f.fetched.get(0));
    }

    /** 一直读不到就一直不取：同一时刻不重复读盘，过了有效期只重读一次、仍然不取。*/
    @Test
    public void 读不到期间热路径不反复去打整份清单() {
        FixedClock clock = new FixedClock(2_000_000L);
        SpecRepository.sClock = clock;
        Fake f = new Fake(null);
        f.inconclusive = true;
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(1, f.loads());
        // 同一时刻再来（设备列表每帧都调）：负缓存挡着，不读也不取
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
        // 过期后放行重读一次，仍是「没读到」→ 依旧不取
        clock.t += SpecRepository.RETRY_UNREAD_MS + 1;
        assertNull(SpecRepository.lookup(MODEL, true, f));
        assertEquals(2, f.loads());
        assertEquals(0, f.fetches());
    }

    @Test
    public void 读失败之后重新导入_立刻生效不必等有效期() {
        FixedClock clock = new FixedClock(1_000_000L);
        SpecRepository.sClock = clock;
        Fake f = new Fake(null);
        f.inconclusive = true;
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(1, f.loads());
        // 用户重导了一份好的：importSpec 落盘后调的就是 invalidate
        f.json = SPEC;
        f.inconclusive = false;
        SpecRepository.invalidate(MODEL);
        assertNotNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals(2, f.loads());
    }

    // ---- 夜间自查第 44 轮：一趟点击只许读一趟盘 ----

    /** 第二趟起 Provider 就超时：用来证明「量两遍、第二遍盖掉第一遍」这个形状。*/
    private static final class FlakyFake implements SpecRepository.Lookup {
        int loads;
        final List<String> fetched = new ArrayList<>();

        @Override
        public String load(String model, boolean[] said) {
            loads++;
            // 第一趟问出「确认没有」，第二趟起就超时（真机上 Provider 冷启动就是这个样子）
            if (said != null) said[0] = loads > 1;
            return null;
        }

        @Override
        public void requestFetch(String model) {
            fetched.add(model);
        }
    }

    /**
     * 用户点一下（整机识别 / 从 HA 选实体 / 编辑当前映射）只该读一趟本地。
     *
     * <p>v682 的点击入口是「本地取一趟，没有就再走一整趟 lookup」，第 43 轮把在线取的判据
     * 收进 lookup 之后，第二趟除了发一次 requestFetch 之外全是重复读盘
     * （一次 Provider 调用、最长 800ms 超时窗口 ＋ {@code listSpecs} ＋ 内置资产枚举）。</p>
     */
    @Test
    public void 点击入口_确认没有时只读一趟盘_在线取照发一次() {
        FixedClock clock = new FixedClock(4_000_000L);
        SpecRepository.sClock = clock;
        Fake f = new Fake(null);
        assertNull(SpecRepository.forModelClick(MODEL, f));
        assertEquals("一趟点击只许读一趟盘", 1, f.loads());
        assertEquals("确认没有 → 在线取照发一次", 1, f.fetches());
        assertEquals(MODEL, f.fetched.get(0));
    }

    /**
     * 第二趟读盘超时的后果：旧写法不但多读一趟，还把「确认没有」降级成「没读到」的 30 秒有效期，
     * 同时把在线取整个吞掉 —— 用户点了没反应。
     */
    @Test
    public void 点击入口_第二趟读盘超时不许把结论降级_更不许吞掉在线取() {
        FixedClock clock = new FixedClock(4_500_000L);
        SpecRepository.sClock = clock;
        FlakyFake f = new FlakyFake();
        assertNull(SpecRepository.forModelClick(MODEL, f));
        assertEquals("确认没有只量一遍，不该有第二趟", 1, f.loads);
        assertEquals("确认没有那一趟就该把在线取发出去", 1, f.fetched.size());
        // 结论仍是「确认没有」：之后设备列表每帧来问、哪怕 Provider 这时开始超时，也不许重读
        clock.t += 1000L;
        assertNull(SpecRepository.lookup(MODEL, false, f));
        assertEquals("确认没有的型号不许被时间放行重读", 1, f.loads);
    }

    /** 第 43 轮那条尺子对点击入口同样有效：没读到结论时不发在线取，也不多读。*/
    @Test
    public void 点击入口_没读到结论时不发在线取() {
        Fake f = new Fake(null);
        f.inconclusive = true;
        assertNull(SpecRepository.forModelClick(MODEL, f));
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
    }

    /** 本地有 spec 时点击入口照旧：读一趟、不发请求、回那份 spec；再点一次仍回得出来。*/
    @Test
    public void 点击入口_本地有spec时不发请求也不重复读() {
        Fake f = new Fake(SPEC);
        MiotSpec s = SpecRepository.forModelClick(MODEL, f);
        assertNotNull(s);
        assertEquals(1, f.loads());
        assertEquals(0, f.fetches());
        // 再点一次：invalidate 会重读一趟，仍不许回退成「没有」、也不许发在线取
        assertNotNull(SpecRepository.forModelClick(MODEL, f));
        assertEquals(2, f.loads());
        assertEquals(0, f.fetches());
    }

    /** 空型号 / null 一律不读盘、不发请求（教训 6：空值是最高危输入）。*/
    @Test
    public void 点击入口_空型号不读盘也不发请求() {
        Fake f = new Fake(SPEC);
        assertNull(SpecRepository.forModelClick("", f));
        assertNull(SpecRepository.forModelClick("   ", f));
        assertNull(SpecRepository.forModelClick(null, f));
        assertEquals(0, f.loads());
        assertEquals(0, f.fetches());
    }
}
