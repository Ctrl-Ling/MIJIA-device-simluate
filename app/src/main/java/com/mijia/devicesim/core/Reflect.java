package com.mijia.devicesim.core;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 反射小工具：hook 里反复出现的三件事。
 *
 * <p>v507 从 8 个 hook 类里收出来的：每个类都有一份逐字相同的
 * {@code getMethod("invoke", Object[].class) → setAccessible → invoke} 样板（各 8 行），
 * 外加三处探针各自抄了一遍「public / 非抽象 / 非合成」的方法筛选。行为与原实现逐字一致，
 * 只是换了个地方放，失败一律吞掉返回 false / 空数组——hook 路径不能因反射失败抛出来。
 */
public final class Reflect {

    private static final Method[] NONE = new Method[0];

    private Reflect() {
    }

    /** 回调对象有没有 {@code invoke(Object[])}：判断某个匿名类是不是我们认识的回调。*/
    public static boolean hasInvoke(Object callback) {
        if (callback == null) return false;
        try {
            callback.getClass().getMethod("invoke", Object[].class);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 反射调一次回调：把整包 values 当作「一个数组参数」传进去。
     *
     * <p>注意是 {@code (Object) values} 而不是 {@code values}——后者会被 varargs 摊平成多个参数。
     */
    public static boolean invoke(Object callback, Object... values) {
        if (callback == null) return false;
        try {
            Method m = callback.getClass().getMethod("invoke", Object[].class);
            m.setAccessible(true);
            m.invoke(callback, (Object) values);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 类上可以直接挂的方法：public、非抽象、非合成。
     *
     * <p>取不到（太早、被隐藏 API 限制）返回空数组，调用方的 for 循环自然不执行，
     * 与原实现里 {@code catch { break; }} 的语义一致。
     */
    public static Method[] hookable(Class<?> c) {
        if (c == null) return NONE;
        Method[] all;
        try {
            all = c.getDeclaredMethods();
        } catch (Throwable t) {
            return NONE;
        }
        int n = 0;
        for (Method m : all) if (hookable(m)) n++;
        if (n == 0) return NONE;
        if (n == all.length) return all;
        Method[] out = new Method[n];
        int i = 0;
        for (Method m : all) if (hookable(m)) out[i++] = m;
        return out;
    }

    private static boolean hookable(Method m) {
        int mod = m.getModifiers();
        return Modifier.isPublic(mod) && !Modifier.isAbstract(mod) && !m.isSynthetic();
    }
    /** 有没有同名、同参数个数的 public 方法（探针判断宿主版本走哪条分支用）。*/
    public static boolean hasMethod(Class<?> c, String name, int argc) {
        if (c == null) return false;
        try {
            for (Method m : c.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == argc) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

}
