/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 10:20:00 +08:00
 */
package com.mijia.devicesim.core;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * v480：字段解析结果缓存（含「确定不存在」的否定结果）。
 *
 * <p>为什么需要它：设备列表出口、真设备采集、场景 TCA 补数据这些热路径，会对每个 bean
 * 探测 {@code did/model/name/homeId/roomId} 等一串字段名。米家的 bean 是混淆过的，
 * 同一个字段名在不同 bean 上大多**不存在**——而旧实现里「不存在」这条正常路径是这样走的：
 * {@code XposedHelpers.getObjectField} 抛 NoSuchField → {@code findField} 逐层
 * getDeclaredField 再抛同一种异常。每次探测都靠异常驱动，异常要填栈，
 * 在 2000 台设备 × 每台 5~6 个字段 × 每次列表刷新 的规模上，这部分开销是实打实的。
 *
 * <p>这里只做两件事：
 * <ol>
 *   <li>把解析成功的 {@link Field}（已 setAccessible）缓存下来，后续直接 get；</li>
 *   <li>把「类层次都翻完、确实没有这个字段」也缓存下来，后续探测直接返回空，不再抛异常。</li>
 * </ol>
 *
 * <p>并发约定：缓存按 Class 分桶，桶内 ConcurrentHashMap；确认不存在的类不缓存任何东西，
 * 避免把「SecurityException 之类的一次性失败」误记成永久缺失。桶总数有上限，
 * 超过就整体清空重来——混淆类名虽多但有限，正常不会触发。
 */
public final class ReflectFields {

    private ReflectFields() {
    }

    private static final int MAX_CLASSES = 512;
    private static final Object MISSING = new Object();
    private static final Object UNRESOLVED = new Object();

    private static final Map<Class<?>, ConcurrentHashMap<String, Object>> CACHE = new ConcurrentHashMap<>();

    /** 解析一个字段（含父类），找不到返回 null。不会抛异常。*/
    public static Field find(Class<?> clazz, String name) {
        if (clazz == null || name == null) return null;
        ConcurrentHashMap<String, Object> bucket = bucket(clazz);
        Object hit = bucket.get(name);
        if (hit == null) {
            Object r = resolve(clazz, name);
            if (r == UNRESOLVED) return null;   // 一次性失败：不入缓存，下次再试
            bucket.put(name, r == null ? MISSING : r);
            hit = bucket.get(name);
        }
        return hit == MISSING ? null : (Field) hit;
    }

    /**
     * 这个类（含父类）是不是确定没有该字段。
     *
     * <p>与 {@link #find} 的区别：这里只查缓存，不主动解析——首次探测的代价仍然由
     * {@link #find}（或调用方的反射回退）承担，之后就是纯 map 查询。
     */
    public static boolean isMissing(Class<?> clazz, String name) {
        if (clazz == null || name == null) return false;
        ConcurrentHashMap<String, Object> bucket = CACHE.get(clazz);
        return bucket != null && bucket.get(name) == MISSING;
    }

    /** 读字段，失败返回 null。字段确认不存在时不产生异常开销。*/
    public static Object get(Object target, String name) {
        if (target == null || name == null) return null;
        Field f = find(target.getClass(), name);
        if (f == null) return null;
        try {
            return f.get(target);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 写字段，成功返回 true。*/
    public static boolean set(Object target, String name, Object value) {
        if (target == null || name == null) return false;
        Field f = find(target.getClass(), name);
        if (f == null) return false;
        try {
            f.set(target, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 缓存里有多少个类桶（单测与诊断用）。*/
    public static int classCount() {
        return CACHE.size();
    }

    /** 清空缓存（单测隔离用；运行期不需要调用）。*/
    public static void clear() {
        CACHE.clear();
    }

    private static ConcurrentHashMap<String, Object> bucket(Class<?> clazz) {
        ConcurrentHashMap<String, Object> b = CACHE.get(clazz);
        if (b != null) return b;
        if (CACHE.size() >= MAX_CLASSES) CACHE.clear();
        ConcurrentHashMap<String, Object> fresh = new ConcurrentHashMap<>();
        ConcurrentHashMap<String, Object> prev = CACHE.putIfAbsent(clazz, fresh);
        return prev != null ? prev : fresh;
    }

    /**
     * 逐层向上找字段。返回值三态：
     * {@link Field} = 找到；{@code null} = 翻到顶确定没有；{@link #UNRESOLVED} = 这次解析异常、不要缓存。
     */
    private static Object resolve(Class<?> clazz, String name) {
        Class<?> c = clazz;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                try {
                    f.setAccessible(true);
                } catch (Throwable ignored) {
                    // Android 上偶发失败不致命：Field.get 仍可能成功，失败由上层返回 null
                }
                return f;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return UNRESOLVED;   // SecurityException / 链接错误等：别把结论写死
            }
        }
        return null;
    }
}
