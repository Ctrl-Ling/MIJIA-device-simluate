/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 12:12:31 +08:00
 */
package com.mijia.devicesim.hook;

import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.logic.ShapeLoose;
import com.mijia.devicesim.core.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 狙击手：把一个「目标」解析成真的 {@link Method} 并挂上，且能说清楚是靠什么命中的。
 *
 * <p>三级解析链，一级不行退一级：
 * <ol>
 *   <li><b>名字 + 形状</b>：类名对、方法名对，参数/返回类型也符合 {@link Shape} —— 最稳；</li>
 *   <li><b>名字</b>：方法名还在但参数变了（米家给某个方法多加了个参数），全挂上，
 *       让回调自己去按运行时参数分派 —— 和旧的 {@code hookAllByName} 等价；</li>
 *   <li><b>形状</b>：方法连名字都换了，就在类里按「参数个数 + 参数类型 + 可选的混淆名模式」
 *       扫一遍，把形状对上的都挂上；调用方一般会给个 {@code [oO0]{6,9}} 之类的模式，
 *       避免把整个仓库的所有 {@code (String, Continuation)} 查询都误挂。</li>
 * </ol>
 *
 * <p>类还没加载（页面类常见）时，不在安装阶段硬失败，而是交给 {@link HookScout#await}：
 * 类一被加载，同一个挂载流程重跑一次，命中/失败照样写进 {@link HookReport}。
 *
 * <p>命中方式会写进报告（{@code 名字+形状 / 名字 / 形状+模式}），升级后一眼就能看出
 * 「这次是靠名字还是靠形状活下来的」。
 */
public final class HookSniper {

    private HookSniper() {
    }

    /** 已挂过的方法，防重复回调（多进程/延迟挂载 + 直接挂载可能撞车）。*/
    private static final Set<String> sHooked = ConcurrentHashMap.newKeySet();

    /** 方法形状描述：参数按「简单类名」比，{@code null} 表示任意。*/
    public static final class Shape {
        private final String[] params;
        private final String ret;
        /** 严格模式：方法名在但形状全变时**不**退回「按名全挂」，直接报问题。
         *  <p>默认的宽松兜底是为了「米家给方法加了个参数也还能挂上」，但遇到同名的
         *  静态方法（形状完全无关）时会挂错地方 —— 这类点位用 {@link #strictOf}。*/
        private final boolean strict;
        /** 宽松模式（v628）：名字在、形状不符时，允许「插了几个参数」也挂上。*/
        private final boolean loose;

        private Shape(String ret, String[] params) {
            this(ret, params, false, false);
        }

        private Shape(String ret, String[] params, boolean strict) {
            this(ret, params, strict, false);
        }

        private Shape(String ret, String[] params, boolean strict, boolean loose) {
            this.ret = ret;
            this.params = params;
            this.strict = strict;
            this.loose = loose;
        }

        /**
         * {@code Shape.of("Object", "String", "Continuation")}；ret 传 null 表示不看返回类型。
         * 不传参数 = 无参方法；要「任意参数」用 {@link #anyArgs(String)}。
         */
        public static Shape of(String ret, String... params) {
            return new Shape(ret, params == null ? new String[0] : params);
        }

        /** 同 {@link #of}，但形状不符时宁可不挂，也不按名字兜底。*/
        public static Shape strictOf(String ret, String... params) {
            return new Shape(ret, params == null ? new String[0] : params, true);
        }

        /**
         * 严格优先、宽松兜底（v628）：先按 {@link #strictOf} 的规则找；名字在但形状不符时，
         * 再按 {@link ShapeLoose} 的规则找一遍（返回类型必须一致，允许插入参数）。
         *
         * <p>给「命中不了就等于功能坏掉」的挂点用 —— 离线防线就是这类：
         * 目标版本（623）没有包可核对，只能让它在签名漂移时也别整条掉线。
         * 命中方式会写进报告（{@code 名字+形状 / 名字+宽松形状}），体检页也单独计数。
         */
        public static Shape looseOf(String ret, String... params) {
            return new Shape(ret, params == null ? new String[0] : params, true, true);
        }

        /** 只看返回类型/任意参数。*/
        public static Shape anyArgs(String ret) {
            return new Shape(ret, null);
        }

        /** 无参。*/
        public static Shape noArgs(String ret) {
            return new Shape(ret, new String[0]);
        }

        boolean matches(Method m) {
            if (params != null) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != params.length) return false;
                for (int i = 0; i < p.length; i++) {
                    String want = params[i];
                    if (want == null) continue;
                    if ("Continuation".equals(want)) {
                        // R8 会把 Continuation 的具体实现类也混淆掉（实测 cy5），
                        // 所以协程挂起参数不能按类名死比，认「实现了 Continuation」就行
                        if (!isContinuation(p[i])) return false;
                        continue;
                    }
                    if (!want.equals(p[i].getSimpleName())) return false;
                }
            }
            if (ret != null) {
                String got = m.getReturnType().getSimpleName();
                if (!ret.equals(got) && !"Object".equals(ret)) return false;
            }
            return true;
        }

        /** 实参方法的参数简单名，协程参数归一成 {@code Continuation}。*/
        private static String paramName(Class<?> c) {
            return isContinuation(c) ? "Continuation" : c.getSimpleName();
        }

        /** 宽松匹配（只有在 {@link #looseOf} 造出来的 Shape 上才会被调用）。*/
        boolean matchesLoose(Method m) {
            if (!loose) return false;
            Class<?>[] p = m.getParameterTypes();
            String[] actual = new String[p.length];
            for (int i = 0; i < p.length; i++) actual[i] = paramName(p[i]);
            return ShapeLoose.matches(ret, params, m.getReturnType().getSimpleName(), actual);
        }

        /**
         * 这个类型是不是 Kotlin 协程的 Continuation。
         *
         * <p>实测 11.10.623 的参数类型是 {@code cy5} —— 米家把 kotlin 协程类也一起混淆了，
         * 光比类名认不出来。所以除了名字，还按结构认：Continuation 必然带
         * {@code resumeWith(Object)}，顺着接口/父类递归找。
         */
        private static boolean isContinuation(Class<?> c) {
            return shapeWalk(c, 0);
        }

        private static boolean shapeWalk(Class<?> c, int depth) {
            if (c == null || c == Object.class || depth > 6) return false;
            String simple = c.getSimpleName();
            if ("Continuation".equals(simple) || "ContinuationImpl".equals(simple)) return true;
            if (c.isInterface() && hasResumeWith(c)) return true;
            for (Class<?> i : c.getInterfaces()) {
                if (shapeWalk(i, depth + 1)) return true;
            }
            return shapeWalk(c.getSuperclass(), depth + 1);
        }

        private static boolean hasResumeWith(Class<?> c) {
            try {
                for (Method m : c.getDeclaredMethods()) {
                    if ("resumeWith".equals(m.getName()) && m.getParameterCount() == 1) return true;
                }
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    /**
     * 解析并挂载一个类的若干方法。
     *
     * @param loader    米家的 ClassLoader
     * @param group     报告分组（和 {@link HookReport} 里看到的 group 一致）
     * @param className 目标类名（可能已改名）
     * @param names     已知的方法名（多个重载名），null/空表示直接按形状扫
     * @param shape     期望形状，null 表示不看形状
     * @param nameRegex 形状兜底时的方法名过滤（可空），比如 {@code "[oO0]{6,9}"}
     * @param callback  命中后挂的回调
     * @return 实际新挂上的方法个数
     */
    public static int hook(ClassLoader loader, String group, String className, String[] names,
                           Shape shape, String nameRegex, XC_MethodHook callback) {
        if (loader == null || className == null || callback == null) return 0;
        Class<?> clazz = HookUtil.findClassQuiet(className, loader);
        if (clazz == null) {
            // 页面类/插件类经常是点进去才加载 —— 交给侦察兵，类到了自动重跑这一套
            HookScout.await(className, c -> {
                int n = mount(group, c, names, shape, nameRegex, callback);
                if (n > 0) Log.d("狙击手延迟命中 " + className + " → " + n + " 个挂点");
            });
            HookReport.skip(group, className, "类尚未加载，已交侦察兵等待（加载后自动挂）");
            return 0;
        }
        return mount(group, clazz, names, shape, nameRegex, callback);
    }

    /** 不带形状兜底的简便版。*/
    public static int hook(ClassLoader loader, String group, String className, String[] names,
                           Shape shape, XC_MethodHook callback) {
        return hook(loader, group, className, names, shape, null, callback);
    }

    /**
     * 候选类名版：一个逻辑目标在版本间换过好几个类名时，逐个试；没加载的全部交侦察兵，
     * 谁先到就挂谁。去重键按「声明类#方法/参数数」，别名类同时存在也不会重复回调。
     */
    public static int hook(ClassLoader loader, String group, String[] classNames, String[] names,
                           Shape shape, String nameRegex, XC_MethodHook callback) {
        if (loader == null || classNames == null || classNames.length == 0 || callback == null) return 0;
        int total = 0;
        int loaded = 0;
        for (String cn : classNames) {
            if (cn == null || cn.isEmpty()) continue;
            Class<?> clazz = HookUtil.findClassQuiet(cn, loader);
            if (clazz != null) {
                loaded++;
                total += mount(group, clazz, names, shape, nameRegex, callback);
            } else {
                HookScout.await(cn, c -> {
                    int n = mount(group, c, names, shape, nameRegex, callback);
                    if (n > 0) Log.d("狙击手延迟命中 " + cn + " → " + n + " 个挂点");
                });
            }
        }
        if (loaded == 0) {
            HookReport.skip(group, classNames[0],
                    "候选类都尚未加载（" + classNames.length + " 个），已交侦察兵");
        }
        return total;
    }

    /**
     * 已经拿到 {@link Class} 的场景（实现类是从字段/单例反出来的，类名运行时才知道）：
     * 不走类名等待，直接跑同一套三级解析。这样「仓库出口」这类晚绑定目标也归狙击手管。
     */
    public static int hookOnClass(Class<?> clazz, String group, String[] names, Shape shape,
                                  String nameRegex, XC_MethodHook callback) {
        if (clazz == null || callback == null) return 0;
        return mount(group, clazz, names, shape, nameRegex, callback);
    }

    /** {@link #hookOnClass(Class, String, String[], Shape, String, XC_MethodHook)} 的无模式版。*/
    public static int hookOnClass(Class<?> clazz, String group, String[] names, Shape shape,
                                  XC_MethodHook callback) {
        return hookOnClass(clazz, group, names, shape, null, callback);
    }

    /**
     * 可选挂点：目标接口在某个版本被删掉、改名是正常演进（例如 11.10.703 把 OTA/百科
     * 换成了 void + Callback，DeviceStat 也不再带 getPropertyValue），挂不上不该把「体检」
     * 刷成红线。命中照常记 OK；没命中记 SKIP 并写明本类实际方法形状，方便下次照着改。
     *
     * <p>注意：仍然只在 nameRegex 允许的方法名里做形状兜底，不会因为「方法没了」就
     * 把整个类的方法都挂一遍。
     */
    public static int hookOptional(ClassLoader loader, String group, String className, String[] names,
                                   Shape shape, String nameRegex, XC_MethodHook callback) {
        if (loader == null || className == null || callback == null) return 0;
        Class<?> clazz = HookUtil.findClassQuiet(className, loader);
        if (clazz == null) {
            HookScout.await(className, c -> {
                int n = mountOptional(group, c, names, shape, nameRegex, callback);
                if (n > 0) Log.d("可选挂点延迟命中 " + className + " → " + n + " 个");
            });
            HookReport.skip(group, className, "类尚未加载，已交侦察兵（可选挂点，加载后再试）");
            return 0;
        }
        return mountOptional(group, clazz, names, shape, nameRegex, callback);
    }

    /** {@link #hookOptional(ClassLoader, String, String, String[], Shape, String, XC_MethodHook)} 的无模式版。*/
    public static int hookOptional(ClassLoader loader, String group, String className, String[] names,
                                   Shape shape, XC_MethodHook callback) {
        return hookOptional(loader, group, className, names, shape, null, callback);
    }

    /** 已拿到 {@link Class} 的可选挂点。*/
    public static int hookOnClassOptional(Class<?> clazz, String group, String[] names, Shape shape,
                                          String nameRegex, XC_MethodHook callback) {
        if (clazz == null || callback == null) return 0;
        return mountOptional(group, clazz, names, shape, nameRegex, callback);
    }

    /** {@link #hookOnClassOptional(Class, String, String[], Shape, String, XC_MethodHook)} 的无模式版。*/
    public static int hookOnClassOptional(Class<?> clazz, String group, String[] names, Shape shape,
                                          XC_MethodHook callback) {
        return hookOnClassOptional(clazz, group, names, shape, null, callback);
    }

    /**
     * 插件 dex 目标：主 dex 里的同名类常常只剩空壳（R8 占位、或混淆名被复用到无关类），
     * 真正的方法体在运行期才加载的插件包里。这类挂点当前没命中不代表功能坏了 ——
     * 先登记「同名类再次加载」再试一次，报告记 SKIP；插件类到了并命中会补一条 OK。
     */
    public static int hookDeferred(ClassLoader loader, String group, String className, String[] names,
                                   Shape shape, String nameRegex, XC_MethodHook callback) {
        if (loader == null || className == null || callback == null) return 0;
        Class<?> clazz = HookUtil.findClassQuiet(className, loader);
        if (clazz == null) {
            HookScout.await(className, c -> {
                int n = mountOptional(group, c, names, shape, nameRegex, callback);
                if (n > 0) Log.d("插件挂点延迟命中 " + className + " → " + n + " 个");
            });
            HookReport.skip(group, className, "插件类尚未加载，已交侦察兵（加载后自动挂）");
            return 0;
        }
        return mountDeferred(group, clazz, names, shape, nameRegex, callback);
    }

    /** {@link #hookDeferred(ClassLoader, String, String, String[], Shape, String, XC_MethodHook)} 的无模式版。*/
    public static int hookDeferred(ClassLoader loader, String group, String className, String[] names,
                                   Shape shape, XC_MethodHook callback) {
        return hookDeferred(loader, group, className, names, shape, null, callback);
    }

    /**
     * 调用方已经按形状选好了 {@link Method}（比如设备管理器那种「一类的出口都扫一遍」）：
     * 统一走狙击手的去重/挂载口，报告由调用方按自己的节奏写，避免一条方法一条报告刷屏。
     */
    public static boolean hookResolved(Method m, XC_MethodHook callback) {
        return m != null && callback != null && hookOnce(m, callback);
    }

    /** 解析结果：命中列表 + 命中方式；problem 非空表示「根本没得挂」。*/
    private static final class Resolution {
        final List<Method> hits = new ArrayList<>();
        String how = "";
        String problem;
    }

    private static Resolution resolve(Class<?> clazz, String[] names, Shape shape, String nameRegex) {
        Resolution r = new Resolution();
        List<Method> byName = names == null ? new ArrayList<>() : byName(clazz, names);
        if (!byName.isEmpty()) {
            if (shape == null) {
                r.hits.addAll(byName);
                r.how = "名字";
            } else {
                for (Method m : byName) if (shape.matches(m)) r.hits.add(m);
                if (!r.hits.isEmpty()) {
                    r.how = r.hits.size() == byName.size() ? "名字+形状" : "名字+形状（部分重载）";
                } else if (shape.loose && looseHits(byName, shape, r.hits)) {
                    r.how = "名字+宽松形状（实际 " + describe(byName) + "）";
                } else if (shape.strict) {
                    // 严格模式：名字在、形状全变，说明这个类里现在是另一个方法（常见于 R8 把
                    // 同名静态方法塞进同一个类），挂上去只会污染调用链 —— 直接报出来不挂
                    r.problem = "严格模式：方法名存在但形状不符，不兜底；实际 " + describe(byName);
                } else {
                    // 名字在、形状全变（米家加参数了）——退回旧的「按名全挂」，由回调自己分派；
                    // 实际形状写进报告，下次直接照它改 Shape 常量
                    r.hits.addAll(byName);
                    r.how = "名字（形状已变，全挂；实际 " + describe(byName) + "）";
                }
            }
        } else if (shape != null) {
            Pattern p = null;
            if (nameRegex != null && !nameRegex.isEmpty()) {
                try {
                    p = Pattern.compile(nameRegex);
                } catch (Throwable ignored) {
                }
            }
            for (Method m : allDeclared(clazz)) {
                if (p != null && !p.matcher(m.getName()).matches()) continue;
                if (shape.matches(m)) r.hits.add(m);
            }
            r.how = p == null ? "形状" : "形状+模式";
        } else {
            r.problem = "方法名不存在且没有形状兜底；本类方法形状: " + describe(clazz);
        }
        return r;
    }

    /** 宽松兜底命中的方法数（体检页据此提示「这一版是靠宽松形状活下来的」）。*/
    private static final java.util.concurrent.atomic.AtomicInteger sLooseHits =
            new java.util.concurrent.atomic.AtomicInteger();

    /** 自进程启动以来靠宽松形状命中的方法总数。*/
    public static int looseHits() {
        return sLooseHits.get();
    }

    private static boolean looseHits(List<Method> byName, Shape shape, List<Method> out) {
        for (Method m : byName) if (shape.matchesLoose(m)) out.add(m);
        return !out.isEmpty();
    }

    private static int mount(String group, Class<?> clazz, String[] names, Shape shape,
                             String nameRegex, XC_MethodHook callback) {
        Resolution r;
        try {
            r = resolve(clazz, names, shape, nameRegex);
        } catch (Throwable t) {
            HookReport.fail(group, clazz.getName(), "解析异常: " + HookUtil.shortMsg(t));
            return 0;
        }
        if (r.problem != null) {
            HookReport.fail(group, clazz.getName(), r.problem);
            return 0;
        }
        int n = hookHits(r.hits, callback);
        countLoose(r, n);
        if (n > 0) {
            HookReport.ok(group, clazz.getName(), n + " 个方法（" + r.how + "）");
            Log.d("狙击手命中 " + clazz.getName() + " → " + n + " 个（" + r.how + "）");
        } else if (!r.hits.isEmpty()) {
            HookReport.skip(group, clazz.getName(), "命中 " + r.hits.size() + " 个但都已经挂过");
        } else {
            HookReport.fail(group, clazz.getName(), "没有方法符合形状；本类方法形状: " + describe(clazz));
        }
        return n;
    }

    private static void countLoose(Resolution r, int hooked) {
        if (hooked > 0 && r.how != null && r.how.startsWith("名字+宽松形状")) {
            sLooseHits.addAndGet(hooked);
        }
    }

    /** 可选挂点：没命中只记 SKIP，不刷 FAIL。*/
    private static int mountOptional(String group, Class<?> clazz, String[] names, Shape shape,
                                     String nameRegex, XC_MethodHook callback) {
        Resolution r;
        try {
            r = resolve(clazz, names, shape, nameRegex);
        } catch (Throwable t) {
            HookReport.skip(group, clazz.getName(), "可选挂点解析异常: " + HookUtil.shortMsg(t));
            return 0;
        }
        if (r.problem != null) {
            HookReport.skip(group, clazz.getName(), "可选挂点跳过：" + r.problem);
            return 0;
        }
        int n = hookHits(r.hits, callback);
        countLoose(r, n);
        if (n > 0) {
            HookReport.ok(group, clazz.getName(), n + " 个方法（" + r.how + "）");
            Log.d("可选挂点命中 " + clazz.getName() + " → " + n + " 个（" + r.how + "）");
        } else if (!r.hits.isEmpty()) {
            HookReport.skip(group, clazz.getName(), "命中 " + r.hits.size() + " 个但都已经挂过");
        } else {
            HookReport.skip(group, clazz.getName(),
                    "可选挂点：本版本没有这个方法（接口已删/改名）；本类方法形状: " + describe(clazz));
        }
        return n;
    }

    /** 插件 dex 目标：主 dex 只有空壳时登记同名类再次加载后重试。*/
    private static int mountDeferred(String group, Class<?> clazz, String[] names, Shape shape,
                                     String nameRegex, XC_MethodHook callback) {
        Resolution r;
        try {
            r = resolve(clazz, names, shape, nameRegex);
        } catch (Throwable t) {
            r = new Resolution();
            r.problem = "解析异常: " + HookUtil.shortMsg(t);
        }
        if (r.problem != null || r.hits.isEmpty()) {
            HookScout.await(clazz.getName(), new DeferredRetry(group, clazz, names, shape, nameRegex, callback));
            HookReport.skip(group, clazz.getName(), "主 dex 同名类是空壳/已改名（插件 dex 承载），"
                    + "已登记同名类再次加载时重试；本类方法形状: " + describe(clazz));
            return 0;
        }
        int n = hookHits(r.hits, callback);
        if (n > 0) {
            HookReport.ok(group, clazz.getName(), n + " 个方法（" + r.how + "）");
            Log.d("狙击手命中 " + clazz.getName() + " → " + n + " 个（" + r.how + "）");
        } else {
            HookReport.skip(group, clazz.getName(), "命中 " + r.hits.size() + " 个但都已经挂过");
        }
        return n;
    }

    /**
     * 插件类再次加载时的重试。注意同名空壳被重复请求时侦察兵也会回调 ——
     * 这时把登记补回去接着等，别把空壳当插件类又试一遍。
     */
    private static final class DeferredRetry implements HookScout.Watcher {
        private final String group;
        private final Class<?> shell;
        private final String[] names;
        private final Shape shape;
        private final String nameRegex;
        private final XC_MethodHook callback;

        DeferredRetry(String group, Class<?> shell, String[] names, Shape shape, String nameRegex,
                      XC_MethodHook callback) {
            this.group = group;
            this.shell = shell;
            this.names = names;
            this.shape = shape;
            this.nameRegex = nameRegex;
            this.callback = callback;
        }

        @Override
        public void onLoaded(Class<?> clazz) {
            if (clazz == null) return;
            if (clazz == shell) {
                HookScout.await(shell.getName(), this);
                return;
            }
            int n = mountOptional(group, clazz, names, shape, nameRegex, callback);
            if (n > 0) Log.d("插件挂点命中 " + clazz.getName() + " → " + n + " 个");
        }
    }

    private static int hookHits(List<Method> hits, XC_MethodHook callback) {
        int n = 0;
        for (Method m : hits) {
            if (hookOnce(m, callback)) n++;
        }
        return n;
    }

    private static boolean hookOnce(Method m, XC_MethodHook callback) {
        // 去重键必须带上「回调身份」：同一个方法经常被两个不同用途的挂点盯上
        // （比如 RnBridgeProbe 把桥上的方法全挂一遍做观测，RnCloudStub 还要真正应答）。
        // 只按「声明类#方法/参数数」去重的话，后装的应答层会被静默丢掉 —— v139 的
        // callSmartHomeAPI=0 就是撞在这里。匿名回调类名按声明处唯一，重复挂载同一声明仍会去重。
        String key = m.getDeclaringClass().getName() + "#" + m.getName() + "/" + m.getParameterCount()
                + "@" + callback.getClass().getName();
        if (!sHooked.add(key)) return false;
        try {
            XposedBridge.hookMethod(m, callback);
            return true;
        } catch (Throwable t) {
            sHooked.remove(key);
            Log.w("狙击手挂载失败 " + key + ": " + HookUtil.shortMsg(t));
            return false;
        }
    }

    private static List<Method> byName(Class<?> clazz, String[] names) {
        List<Method> out = new ArrayList<>();
        for (Method m : allDeclared(clazz)) {
            for (String n : names) {
                if (m.getName().equals(n)) {
                    out.add(m);
                    break;
                }
            }
        }
        return out;
    }

    /** 沿继承链取全部声明方法，跳过桥接/合成和抽象（抽象方法挂了也不会被调用）。*/
    private static List<Method> allDeclared(Class<?> clazz) {
        List<Method> out = new ArrayList<>();
        Class<?> c = clazz;
        while (c != null && c != Object.class) {
            Method[] methods;
            try {
                methods = c.getDeclaredMethods();
            } catch (Throwable t) {
                break;
            }
            for (Method m : methods) {
                if (m.isBridge() || m.isSynthetic()) continue;
                if (Modifier.isAbstract(m.getModifiers())) continue;
                out.add(m);
            }
            c = c.getSuperclass();
        }
        return out;
    }

    /** 失败时把类里「长什么样」写进报告，方便下次直接照着改常量。最多列 12 条。*/
    private static String describe(Class<?> clazz) {
        return describe(allDeclared(clazz));
    }

    /** 指定方法列表的形状摘要，同样最多 12 条。*/
    private static String describe(List<Method> methods) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (Method m : methods) {
            if (shown >= 12) {
                sb.append(" …");
                break;
            }
            if (shown > 0) sb.append("; ");
            sb.append(m.getName()).append('(');
            Class<?>[] p = m.getParameterTypes();
            for (int i = 0; i < p.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(p[i].getSimpleName());
            }
            sb.append(")->").append(m.getReturnType().getSimpleName());
            shown++;
        }
        return sb.length() == 0 ? "空" : sb.toString();
    }
}