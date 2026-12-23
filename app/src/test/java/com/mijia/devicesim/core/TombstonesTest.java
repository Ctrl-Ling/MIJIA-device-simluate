/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-21 18:30:00 +08:00
 */
package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 米家侧删除墓碑的追加：整批一次读改写，一条都不许丢。
 *
 * <p>背景：钩子原来按 did 各起一条后台任务跑「读 → 去重 → 写」，Bg 是 cached 池，
 * 一次删除调用里带两台假设备就会两路同时读、同时写，后写覆盖先写 —— 丢掉的墓碑
 * 对应的设备下次注入又冒出来（「删了又活了」）。</p>
 */
public class TombstonesTest {

    /** 内存版通道：记录写了几次、写下了什么，并可在读到写之间塞延迟把并发窗口拉开。*/
    private static final class FakeStore implements Tombstones.Store {
        final AtomicReference<String> data = new AtomicReference<>(null);
        final AtomicInteger writes = new AtomicInteger(0);
        final AtomicInteger reads = new AtomicInteger(0);
        final String failWith;
        final long readSleepMs;
        final long writeSleepMs;

        FakeStore(String initial, String failWith, long readSleepMs, long writeSleepMs) {
            this.data.set(initial);
            this.failWith = failWith;
            this.readSleepMs = readSleepMs;
            this.writeSleepMs = writeSleepMs;
        }

        @Override
        public String read() {
            reads.incrementAndGet();
            sleep(readSleepMs);
            return data.get();
        }

        @Override
        public String write(String json) {
            writes.incrementAndGet();
            sleep(writeSleepMs);
            if (failWith != null) return failWith;
            data.set(json);
            return null;
        }
    }

    private static void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<String> list(String json) {
        List<String> out = new ArrayList<>();
        JSONArray arr;
        try {
            arr = new JSONArray(json);
        } catch (org.json.JSONException e) {
            throw new AssertionError("墓碑不是合法 JSON: " + json, e);
        }
        for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i));
        return out;
    }

    @Test
    public void 一次删除带三台_整批一次读一次写() {
        FakeStore store = new FakeStore(null, null, 0, 0);
        Tombstones.Outcome out =
                Tombstones.record(store, Arrays.asList("1", "2", "3"));
        assertTrue(out.written());
        assertFalse(out.nothing());
        assertEquals(1, store.writes.get());
        assertEquals(Arrays.asList("1", "2", "3"), out.added);
        assertEquals(Arrays.asList("1", "2", "3"), list(out.json));
    }

    @Test
    public void 已经记过的不再加_原有顺序也不动() {
        FakeStore store = new FakeStore("[\"a\",\"b\"]", null, 0, 0);
        Tombstones.Outcome out =
                Tombstones.record(store, Arrays.asList("b", "c"));
        assertEquals(Arrays.asList("c"), out.added);
        assertEquals(Arrays.asList("a", "b", "c"), list(out.json));
        assertEquals(1, store.writes.get());
    }

    @Test
    public void 同一批里的重复与空白只算一次() {
        FakeStore store = new FakeStore(null, null, 0, 0);
        Tombstones.Outcome out = Tombstones.record(store,
                Arrays.asList(" 1 ", "1", "", "   ", null, " 2"));
        assertEquals(Arrays.asList("1", "2"), out.added);
        assertEquals(Arrays.asList("1", "2"), list(out.json));
    }

    @Test
    public void 原文解不开按空表重建_并说明() {
        FakeStore store = new FakeStore("{\"a\":1", null, 0, 0);
        Tombstones.Outcome out =
                Tombstones.record(store, Arrays.asList("7", "8"));
        assertTrue(out.brokenOld);
        assertTrue(out.written());
        assertEquals(Arrays.asList("7", "8"), list(out.json));
    }

    @Test
    public void 一条都没新增_通道一个字都不写() {
        FakeStore store = new FakeStore("[\"a\"]", null, 0, 0);
        Tombstones.Outcome out = Tombstones.record(store, Arrays.asList("a", " a "));
        assertTrue(out.nothing());
        assertEquals(0, store.writes.get());
        // 原文照原样带回来，没有被重新序列化
        assertEquals("[\"a\"]", out.json);
        assertEquals("[\"a\"]", store.data.get());
    }

    @Test
    public void 并发追加八台_一条都不许丢() throws Exception {
        final FakeStore store = new FakeStore(null, null, 6, 2);
        final int n = 8;
        final CountDownLatch go = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(n);
        final List<Throwable> errors = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            final String did = String.valueOf(i + 1);
            Thread t = new Thread(() -> {
                try {
                    go.await(5, TimeUnit.SECONDS);
                    Tombstones.record(store, Arrays.asList(did));
                } catch (Throwable e) {
                    synchronized (errors) {
                        errors.add(e);
                    }
                } finally {
                    done.countDown();
                }
            }, "tombstone-" + did);
            t.setDaemon(true);
            t.start();
        }
        go.countDown();
        assertTrue("并发任务没跑完", done.await(20, TimeUnit.SECONDS));
        assertTrue("线程里抛了异常: " + errors, errors.isEmpty());
        List<String> finalList = list(store.data.get());
        assertEquals("八条墓碑丢了一条以上：" + finalList, n, finalList.size());
        for (int i = 1; i <= n; i++) {
            assertTrue("缺了 did=" + i + "：" + finalList, finalList.contains(String.valueOf(i)));
        }
        // 本来就地串行，八条各写一次即可（有几次是「读到已有、只写自己那条」）
        assertTrue("写得过多次=" + store.writes.get(), store.writes.get() <= n);
    }

    @Test
    public void 写没成时不报成功_带出原因与要写的原文() {
        FakeStore store =
                new FakeStore(null, "Provider 返回 null（进程没起来或 authority 不匹配）", 0, 0);
        Tombstones.Outcome out = Tombstones.record(store, Arrays.asList("9"));
        assertFalse(out.written());
        assertNotNull(out.error);
        assertEquals(Arrays.asList("9"), out.added);
        assertEquals(Arrays.asList("9"), list(out.json));
        assertNull(store.data.get());
    }

    @Test
    public void 通道为空或入参为空都不抛() {
        Tombstones.Outcome noStore = Tombstones.record(null, Arrays.asList("1"));
        assertFalse(noStore.written());
        assertNotNull(noStore.error);
        assertTrue(noStore.nothing());

        FakeStore store = new FakeStore("[\"a\"]", null, 0, 0);
        Tombstones.Outcome noDid = Tombstones.record(store, null);
        assertTrue(noDid.nothing());
        assertEquals(0, store.writes.get());
        assertEquals("[\"a\"]", store.data.get());
    }
}
