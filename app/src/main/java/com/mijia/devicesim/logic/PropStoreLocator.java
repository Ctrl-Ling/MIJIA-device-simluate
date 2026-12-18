package com.mijia.devicesim.logic;

/**
 * 从「内部类构造函数参数类型」里推断属性仓库的类名。
 *
 * <p>为什么要这样绕：米家的属性全从这里读 —— 501 上这个类叫
 * {@code com.xiaomi.smarthome.state.SmartHomePropManager}（真名没混淆，{@code Oooo00O(did,key)}，
 * 106 处调用），601 上同一个类被 R8 改名成了 {@code _m_j.y4f}（{@code OooOO0(did,key)}，97 处调用），
 * 方法名也整套重新分配。硬编码任何一个名字，换个版本就失效。
 *
 * <p>但它的**内部类名字是保留的** —— 601 上能看到
 * {@code com.xiaomi.smarthome.state.SmartHomePropManager$onChanged$1}
 * 和 {@code $1$1}，而它们的构造函数参数类型正好就是那个被改名后的外部类
 * （601 上是 {@code L_m_j/y4f;}，501 上是 {@code SmartHomePropManager} 自己）。
 * 于是「读内部类构造函数的第一个引用类型参数」就成了一条跨版本可用的线索。
 *
 * <p>这个类只做纯字符串判断，反射的部分留在 hook 层，方便在 JVM 单测里跑。
 */
public final class PropStoreLocator {

    private static final String[] SKIP = {
            "java.lang.String", "java.lang.Object", "java.lang.Boolean", "java.lang.Integer",
            "java.lang.Long", "java.lang.Byte", "java.lang.CharSequence",
            "boolean", "byte", "char", "short", "int", "long", "float", "double"
    };

    private PropStoreLocator() {
    }

    /**
     * 从一组参数类型名里挑属性仓库。
     *
     * <p>取**第一个**既不是基本类型、也不是值/字符串类型的引用类型 ——
     * 属性仓库总是构造函数里的第一个业务参数。
     *
     * @param typeNames 构造函数参数类型的全名（{@code Class#getName()} 的结果）
     * @return 候选类名；挑不出来返回 null
     */
    public static String pickFromCtorParams(String[] typeNames) {
        if (typeNames == null) return null;
        for (String t : typeNames) {
            if (t == null || t.isEmpty()) continue;
            if (isSkipped(t)) continue;
            return t;
        }
        return null;
    }

    private static boolean isSkipped(String type) {
        for (String s : SKIP) {
            if (s.equals(type)) return true;
        }
        return false;
    }
}
