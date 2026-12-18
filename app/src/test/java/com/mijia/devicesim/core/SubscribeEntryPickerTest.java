package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * 订阅登记入口的挑选规则。这些用例都是照着真机方法表摆出来的形状 ——
 * 选错的后果不是崩，而是登记表写进错的地方、状态悄悄不透传。
 */
public class SubscribeEntryPickerTest {

    /** 照 11.11.501 的 {@code DevicePropSubscriber} 摆的：两个静态 + 一个实例，都单 Map 入参 void 返回。*/
    static class Like501 {
        static void statA(Map<String, Object> m) {
        }

        static void statB(Map<String, Object> m) {
        }

        void real(Map<String, Object> m) {
        }
    }

    /** 照 11.11.601 的 {@code _m_j.ir4} 摆的：只有一个实例入口，其余形状都不对。*/
    static class Like601 {
        void only(Map<String, Object> m) {
        }

        void other(Object o) {
        }

        Object make() {
            return null;
        }
    }

    /** 参数类型精确 Map 与 HashMap 混在一起（Map 优先）。*/
    static class Mixed {
        void hashEntry(HashMap<String, Object> m) {
        }

        void mapEntry(Map<String, Object> m) {
        }
    }

    /** 全是形状不对的方法。*/
    static class Junk {
        void multiArg(Map<String, Object> a, int b) {
        }

        Map<String, Object> returnsMap(Map<String, Object> m) {
            return m;
        }

        void notMap(Set<String> s) {
        }
    }

    private static List<Method> methodsOf(Class<?> c) {
        return new ArrayList<>(Arrays.asList(c.getDeclaredMethods()));
    }

    @Test
    public void 静态方法一律排掉_只留实例入口() {
        SubscribeEntryPicker.Entry e = SubscribeEntryPicker.pick(methodsOf(Like501.class));
        assertEquals("real", e.method.getName());
        assertEquals(1, e.candidates);
        assertEquals(2, e.staticCandidates);
        assertEquals(false, Modifier.isStatic(e.method.getModifiers()));
    }

    @Test
    public void 只有一个实例入口时直接命中() {
        SubscribeEntryPicker.Entry e = SubscribeEntryPicker.pick(methodsOf(Like601.class));
        assertEquals("only", e.method.getName());
        assertEquals(1, e.candidates);
        assertEquals(0, e.staticCandidates);
    }

    @Test
    public void 参数精确是Map的优先于HashMap() {
        SubscribeEntryPicker.Entry e = SubscribeEntryPicker.pick(methodsOf(Mixed.class));
        assertEquals("mapEntry", e.method.getName());
        assertSame(Map.class, e.method.getParameterTypes()[0]);
        assertEquals(2, e.candidates);
    }

    @Test
    public void 形状不对的一个都不算() {
        SubscribeEntryPicker.Entry e = SubscribeEntryPicker.pick(methodsOf(Junk.class));
        assertNull(e.method);
        assertEquals(0, e.candidates);
        assertEquals(0, e.staticCandidates);
    }

    @Test
    public void 只有静态入口时返回空且单独计数() {
        List<Method> staticsOnly = new ArrayList<>();
        for (Method m : methodsOf(Like501.class)) {
            if (Modifier.isStatic(m.getModifiers())) staticsOnly.add(m);
        }
        SubscribeEntryPicker.Entry e = SubscribeEntryPicker.pick(staticsOnly);
        assertNull(e.method);
        assertEquals(0, e.candidates);
        assertEquals(2, e.staticCandidates);
    }

    @Test
    public void 空列表与null都不炸() {
        SubscribeEntryPicker.Entry empty = SubscribeEntryPicker.pick(new ArrayList<>());
        assertNull(empty.method);
        assertEquals(0, empty.candidates);

        SubscribeEntryPicker.Entry nulled = SubscribeEntryPicker.pick(null);
        assertNull(nulled.method);
        assertEquals(0, nulled.candidates);
        assertEquals(0, nulled.staticCandidates);
    }

    @Test
    public void 父类声明的入口也在候选里() {
        // 调用方会沿继承链收集 getDeclaredMethods，这里模拟「子类没有、只有父类声明」
        class Child extends Like601 {
        }
        List<Method> all = new ArrayList<>();
        for (Class<?> c = Child.class; c != null && c != Object.class; c = c.getSuperclass()) {
            all.addAll(Arrays.asList(c.getDeclaredMethods()));
        }
        SubscribeEntryPicker.Entry e = SubscribeEntryPicker.pick(all);
        assertEquals("only", e.method.getName());
    }

    // ---------- isPlainInstance：回调挑选也用同一条判定 ----------

    @Test
    public void 实例方法算普通入口() throws Exception {
        Method m = Like501.class.getDeclaredMethod("real", Map.class);
        assertEquals(true, SubscribeEntryPicker.isPlainInstance(m));
    }

    @Test
    public void 静态方法不算普通入口() throws Exception {
        Method m = Like501.class.getDeclaredMethod("statA", Map.class);
        assertEquals(false, SubscribeEntryPicker.isPlainInstance(m));
    }

    @Test
    public void null方法不算普通入口() {
        assertEquals(false, SubscribeEntryPicker.isPlainInstance(null));
    }

    /** 合成的桥方法（泛型擦除产物）参数是 Object，挑重载时会顶掉真正那个。*/
    @Test
    public void 桥方法不算普通入口() {
        Method bridge = null;
        Method real = null;
        for (Method m : BridgeHost.class.getDeclaredMethods()) {
            if (!m.getName().equals("accept")) continue;
            if (m.isSynthetic()) bridge = m;
            else real = m;
        }
        // 编译器没生成桥方法时这条跳过，只校验真实方法那条
        if (bridge != null) {
            assertEquals(false, SubscribeEntryPicker.isPlainInstance(bridge));
        }
        assertEquals(true, SubscribeEntryPicker.isPlainInstance(real));
    }

    /** 用泛型接口逼编译器生成桥方法：{@code accept} 会多出一份 {@code (Object)} 的合成版本。*/
    interface Sink<T> {
        void accept(T t);
    }

    static class BridgeHost implements Sink<Map<String, Object>> {
        @Override
        public void accept(Map<String, Object> m) {
        }
    }
}
