package com.mijia.devicesim.core;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;

/**
 * 从「订阅登记对象」的方法表里挑出真正该调的那个入口。
 *
 * <p>米家两版的宿主形态不一样，但判定条件一致：**单参数、参数是 Map、返回 void、且不是静态**。
 * 参数类型精确写成 {@code Map} 的优先于 {@code HashMap} 之类的子类型。
 *
 * <p>三点都踩过：
 * <ol>
 *   <li>不排静态会静静写错地方 —— 11.11.501 的 {@code DevicePropSubscriber} 上同时有
 *       {@code static OooO0o(Map)} / {@code static OooO0o0(Map)} 与实例方法 {@code OooO0Oo(Map)}，
 *       米家 {@code updateState} 调的是实例那个；反射调静态方法时实例参数被忽略、照样走通，
 *       于是登记表进了与订阅无关的静态容器，不抛异常、日志干净，只是状态再也不透传。</li>
 *   <li>不排 {@code HashSet} 之类的子类型参数会漏掉入口 —— 601 的 {@code ir4} 只有一个
 *       {@code OooO0O0(Map)}，形状宽松才挂得上。</li>
 *   <li>{@code getDeclaredMethods} 的顺序不作保证，所以「第一个命中」只能当兜底，
 *       精确 Map 的候选要先挑出来。</li>
 * </ol>
 */
public final class SubscribeEntryPicker {

    private SubscribeEntryPicker() {
    }

    /** 挑选结果：{@code method} 为空表示一个可用入口都没有。*/
    public static final class Entry {
        public final Method method;
        /** 参与挑选的实例候选数（已排除静态）。*/
        public final int candidates;
        /** 因是静态方法被排掉的候选数，用于出日志时解释「为什么没挂上」。*/
        public final int staticCandidates;

        Entry(Method method, int candidates, int staticCandidates) {
            this.method = method;
            this.candidates = candidates;
            this.staticCandidates = staticCandidates;
        }
    }

    /**
     * 能不能当「普通实例方法」反射调用：非静态、非合成。
     *
     * <p>两条都会静默出错：静态方法被反射调用时实例参数直接忽略、调用照样成功，
     * 于是写进了与实例无关的地方；合成的桥方法参数类型是 {@code Object}，
     * 挑重载时会被当成「宽松命中」而顶掉真正那个。
     */
    public static boolean isPlainInstance(Method m) {
        if (m == null) return false;
        int mod = m.getModifiers();
        return !Modifier.isStatic(mod) && !m.isSynthetic();
    }

    public static Entry pick(List<Method> all) {
        Method exact = null;
        Method loose = null;
        int hits = 0;
        int staticHits = 0;
        if (all == null) return new Entry(null, 0, 0);
        for (Method m : all) {
            if (m == null) continue;
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 1 || !Map.class.isAssignableFrom(ps[0])) continue;
            if (m.getReturnType() != void.class) continue;
            if (!isPlainInstance(m)) {
                if (Modifier.isStatic(m.getModifiers())) staticHits++;
                continue;
            }
            hits++;
            if (loose == null) loose = m;
            if (exact == null && ps[0] == Map.class) exact = m;
        }
        return new Entry(exact != null ? exact : loose, hits, staticHits);
    }
}
