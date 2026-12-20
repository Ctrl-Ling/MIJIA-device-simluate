package com.mijia.devicesim.core;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 14 轮：同一型号并发取 spec 时的挂号簿 —— 谁在跑、谁排队、跑完谁被叫到。
 *
 * <p>要钉住的是一条不变量：<b>不会有等者被挂进一个再也没人叫的队伍</b>。
 * 旧实现把「判在跑」和「挂号」分成两步、把「摘队」和「清在跑标记」也分成两步，
 * 刚好落在缝隙里的那次点击就永远等不到回调（界面「点了没反应」）。
 */
public class FetchGateTest {

    private FetchGate gate;

    @Before
    public void setUp() {
        gate = new FetchGate();
    }

    private static final class Rec implements FetchGate.Waiter {
        final List<String> got = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void onDone(boolean ok, String model, String payload) {
            got.add(ok + "/" + model + "/" + payload);
        }
    }

    @Test
    public void 同型号并发只让一个发起_其余排队() {
        Rec a = new Rec();
        Rec b = new Rec();
        Rec c = new Rec();
        assertTrue(gate.begin("xiaomi.airp.ua3", a));
        assertFalse(gate.begin("xiaomi.airp.ua3", b));
        assertFalse(gate.begin("xiaomi.airp.ua3", c));
        assertEquals(1, gate.runningCount());
        assertEquals(2, gate.waitingCount("xiaomi.airp.ua3"));
        assertTrue(gate.isRunning("xiaomi.airp.ua3"));
    }

    @Test
    public void 结束时把这一轮排队的等者一次带走且不留残余() {
        Rec a = new Rec();
        Rec b = new Rec();
        Rec c = new Rec();
        gate.begin("m", a);
        gate.begin("m", b);
        gate.begin("m", c);
        List<FetchGate.Waiter> ws = gate.end("m");
        assertEquals(2, ws.size());
        assertTrue(ws.contains(b) && ws.contains(c));
        assertFalse(gate.isRunning("m"));
        assertEquals(0, gate.runningCount());
        assertEquals(0, gate.waitingCount("m"));
        assertTrue("再取一次必须是空的", gate.end("m").isEmpty());
    }

    @Test
    public void 跑完之后再来的人重新发起_不会被挂进空队伍() {
        Rec a = new Rec();
        gate.begin("m", a);
        assertTrue("本轮没有等者，结束时表是空的", gate.end("m").isEmpty());
        Rec late = new Rec();
        assertTrue("上一轮已结束，后来者必须自己发起", gate.begin("m", late));
        assertEquals(0, gate.waitingCount("m"));
        assertEquals(1, gate.runningCount());
    }

    @Test
    public void 空白型号不占位也不排队() {
        Rec a = new Rec();
        assertFalse(gate.begin("", a));
        assertFalse(gate.begin("   ", a));
        assertFalse(gate.begin(null, a));
        assertEquals(0, gate.runningCount());
        assertEquals(0, gate.waitingCount(""));
        assertTrue(gate.end("").isEmpty());
        assertTrue(gate.end(null).isEmpty());
    }

    @Test
    public void 型号带首尾空白按同一个认() {
        Rec a = new Rec();
        Rec b = new Rec();
        assertTrue(gate.begin(" m ", a));
        assertFalse(gate.begin("m", b));
        assertEquals(1, gate.waitingCount("m"));
        List<FetchGate.Waiter> ws = gate.end("m");
        assertEquals(1, ws.size());
        assertTrue(ws.contains(b));
    }

    @Test
    public void 等者为空也照样占位_只是没人可叫() {
        assertTrue(gate.begin("m", null));
        assertFalse(gate.begin("m", null));
        assertTrue(gate.end("m").isEmpty());
        assertEquals(0, gate.runningCount());
    }

    @Test
    public void 不同型号互不排队() {
        Rec a = new Rec();
        Rec b = new Rec();
        assertTrue(gate.begin("a.b", a));
        assertTrue(gate.begin("a.c", b));
        assertEquals(2, gate.runningCount());
        assertEquals(0, gate.waitingCount("a.c"));
    }

    /**
     * 压住缝里丢人的那条：一个线程反复发起、另一个线程反复结束，同时第三个线程不断来挂号 ——
     * 每一次 begin 返回 false 的，都必须落进某一次 end 的返回表里被叫到，一件都不能丢。
     */
    @Test
    public void 并发下每一个被排队的等者都会被叫到() throws Exception {
        final int rounds = 400;
        final AtomicInteger queued = new AtomicInteger();
        final AtomicInteger delivered = new AtomicInteger();
        final CountDownLatch done = new CountDownLatch(rounds);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            for (int i = 0; i < rounds; i++) {
                final String model = "m" + i;
                final CountDownLatch started = new CountDownLatch(1);
                pool.execute(() -> {
                    assertTrue(gate.begin(model, null));   // 发起者
                    started.countDown();
                    drain(model, delivered);               // 发起者结束
                });
                pool.execute(() -> {
                    try {
                        started.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    FetchGate.Waiter w = (ok, m, p) -> delivered.incrementAndGet();
                    if (gate.begin(model, w)) {
                        drain(model, delivered);       // 恰逢上一轮已结束：自己当发起者，随即结束
                    } else {
                        queued.incrementAndGet();      // 排进队伍：必须由某一次 end 叫到
                    }
                });
                pool.execute(() -> {
                    try {
                        started.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                    drain(model, delivered);               // 另一条结束路径
                    done.countDown();
                });
            }
            assertTrue("并发轮次没跑完", done.await(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals("排队的数量与被叫到的数量必须相同（挂进死队伍的会少一个）",
                queued.get(), delivered.get());
        assertEquals(0, gate.runningCount());
    }

    /** 结束一轮，把取到的等者逐个回话；「被叫到几次」只由等者自己数，避免重复计数。*/
    private void drain(String model, AtomicInteger ignored) {
        for (FetchGate.Waiter w : gate.end(model)) w.onDone(true, model, "");
    }
}
