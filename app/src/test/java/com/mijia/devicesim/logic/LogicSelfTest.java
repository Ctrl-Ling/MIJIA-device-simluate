/*
 * v422：判定逻辑最小用例集（10 条）。零依赖纯 Java，gradle verifyLogic 直接跑。
 *
 * 用 main + 断言而不是 JUnit：本机与 CI 都是离线构建，gradle 缓存里没有 junit 依赖，
 * 引入它反而会让 assembleRelease 的前提变脆弱。这里只测不依赖 Android 的纯函数，
 * 失败时非零退出，CI 因此不出包。
 */
package com.mijia.devicesim.logic;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class LogicSelfTest {

    private static int passed;
    private static int failed;

    private LogicSelfTest() {
    }

    public static void main(String[] args) {
        final long writeAt = 1_000_000L;
        final long maxAge = 15_000L;

        // 1. 立牌后 HA 未确认，5 秒内读到不同值 → 拦截
        check("01 立牌后 5s 内读到不同值 → 拦截",
                EchoGate.decide(Boolean.TRUE, writeAt, Boolean.FALSE, 0L,
                        writeAt + 5_000L, maxAge) == EchoGate.Decision.BLOCK);

        // 2. 立牌后 20 秒才读到 HA 值 → 放行并撤牌（硬上限）
        check("02 立牌后 20s → 放行撤牌",
                EchoGate.decide(Boolean.TRUE, writeAt, Boolean.FALSE, 0L,
                        writeAt + 20_000L, maxAge) == EchoGate.Decision.RELEASE);

        // 3. 设备没有 HA 映射 → 从不立牌，读写直通
        check("03 无 HA 映射 → 不立牌", !EchoGate.shouldGuard(false, true));

        // 4. HA 未启用时写属性 → 不立牌
        check("04 HA 未启用 → 不立牌", !EchoGate.shouldGuard(true, false));

        // 5. HA 时间戳早于本地写入 → 旧快照，拦截
        check("05 HA 时间戳早于写入 → 拦截",
                EchoGate.decide(Boolean.TRUE, writeAt, Boolean.FALSE, writeAt - 5_000L,
                        writeAt + 1_000L, maxAge) == EchoGate.Decision.BLOCK);

        // 6. HA 时间戳晚于本地写入 → 放行并撤牌
        check("06 HA 时间戳晚于写入 → 放行撤牌",
                EchoGate.decide(Boolean.TRUE, writeAt, Boolean.FALSE, writeAt + 2_000L,
                        writeAt + 3_000L, maxAge) == EchoGate.Decision.RELEASE);

        // 7. state 规则读 state 字段 → 取 last_changed
        eq("07 state 规则 → last_changed", HaTimestamp.fieldFor(false), "last_changed");

        // 8. attribute 规则读 brightness → 取 last_updated
        eq("08 attribute 规则 → last_updated", HaTimestamp.fieldFor(true), "last_updated");

        // 9. 三种时间格式都要解析成正确毫秒
        long withMs = HaTimestamp.parse("2026-12-05T13:42:18.123456+08:00");
        long noFrac = HaTimestamp.parse("2026-12-05T13:42:18+08:00");
        long utc = HaTimestamp.parse("2026-12-05T05:42:18Z");
        check("09a 带毫秒可解析", withMs > 0L);
        check("09b 不带小数可解析", noFrac > 0L);
        check("09c 纯秒 UTC 可解析", utc > 0L);
        eq("09d 微秒截到毫秒", withMs - noFrac, 123L);
        eq("09e 时区等价", noFrac, utc);
        eq("09f 非法串返回 0", HaTimestamp.parse("not-a-time"), 0L);

        // 10. 落盘期间并发写入新键 → 新键保留、本次键移除、不退回整表
        Set<String> dirty = new HashSet<String>(Arrays.asList("d1|2:1", "d2|2:1"));
        Set<String> snap = DirtyKeyMerger.snapshot(dirty);
        dirty.add("d3|2:1");                       // 模拟落盘期间并发新增
        DirtyKeyMerger.committed(dirty, snap);
        check("10a 并发新键不被清空", dirty.contains("d3|2:1"));
        check("10b 本次已提交键被移除", !dirty.contains("d1|2:1") && !dirty.contains("d2|2:1"));
        check("10c 无脏键且非删除语义 → 不落盘",
                !DirtyKeyMerger.needed(false, Collections.<String>emptySet()));
        check("10d 删除语义 → 仍落盘", DirtyKeyMerger.needed(true, Collections.<String>emptySet()));
        eq("10e 脏键拆分", Arrays.toString(DirtyKeyMerger.splitSlot("9202631638|2:1")),
                "[9202631638, 2:1]");

        // 11. TCA 条目 sc_id 号段：触发项 90 万段、条件项 100 万段，两段不重叠、都不越界
        String[] models = {"mijia.zhimi.airpurifier.mb3", "mijia.lumi.lock.v1", "x", "",
                "polygenelubricants"};   // 最后这个的 hashCode 是 Integer.MIN_VALUE
        boolean inTrigger = true;
        boolean inCondition = true;
        boolean apart = true;
        for (String m : models) {
            int t = TcaSeq.trigger(m);
            int c = TcaSeq.condition(m);
            inTrigger &= t >= TcaSeq.TRIGGER_BASE && t < TcaSeq.TRIGGER_BASE + TcaSeq.SPAN;
            inCondition &= c >= TcaSeq.CONDITION_BASE && c < TcaSeq.CONDITION_BASE + TcaSeq.SPAN;
            apart &= c > t;
        }
        check("11a 触发项落在 90 万段内", inTrigger);
        check("11b 条件项落在 100 万段内", inCondition);
        check("11c 条件项号恒大于触发项号", apart);
        eq("11d 空型号取段首", TcaSeq.trigger(""), TcaSeq.TRIGGER_BASE);
        check("11e hash 极小值不越界",
                TcaSeq.of(TcaSeq.CONDITION_BASE, "polygenelubricants") >= TcaSeq.CONDITION_BASE);

        // 12. DeviceInfo.getId() 的前缀还原（v616）
        //     601 建卡字节码里 id 先 removePrefix("d:") 才交给 getDeviceByDid，
        //     v609 漏了这一步，所有无 Device 入参的入口都查不到设备、静默放行。
        eq("12a 去掉 d: 前缀", DeviceIds.stripDidPrefix("d:123456"), "123456");
        eq("12b 没前缀原样返回", DeviceIds.stripDidPrefix("123456"), "123456");
        eq("12c 只有前缀算无效", DeviceIds.stripDidPrefix("d:"), null);
        eq("12d 空串算无效", DeviceIds.stripDidPrefix(""), null);
        eq("12e null 算无效", DeviceIds.stripDidPrefix(null), null);
        eq("12f 非 did 前缀不动", DeviceIds.stripDidPrefix("c:env"), "c:env");
        eq("12g 只剥开头一处", DeviceIds.stripDidPrefix("d:d:9"), "d:9");

        // 13. 建卡标记栈（v618）
        //   v615 用单值 ThreadLocal 记「这次建卡是不是在线模拟设备」，after 里无条件清掉。
        //   601 的卡片入口会嵌套调自己，内层出栈顺手清掉外层的标记，回到外层后
        //   纯函数那层就不再把离线参数按成 FALSE —— 副标题又写「设备离线」。
        BuildMarkStack st = new BuildMarkStack();
        check("13a 空栈不当成模拟设备", !st.topIsSimDevice());
        st.pop();
        check("13b 空栈出栈不抛且仍为空", st.isEmpty());
        st.push(true);
        check("13c 入栈后栈顶生效", st.topIsSimDevice() && st.depth() == 1);
        st.push(false);
        check("13d 内层是别的设备 → 栈顶不再生效", !st.topIsSimDevice());
        st.pop();
        check("13e 内层出栈后恢复外层标记", st.topIsSimDevice() && st.depth() == 1);
        st.push(true);
        st.pop();
        st.pop();
        check("13f 出到栈空且不再残留", st.isEmpty() && !st.topIsSimDevice());

        // 14. 模拟设备的 prop.online 由模块直接回答在线（v619）
        //   601 的 y4f.OooOO0(did,key) 查本地状态仓库，模拟 did 永远查不到 → null，
        //   卡片副标题就把 null 当「不是 FALSE」照拼「设备离线」。
        check("14a 在线模拟设备读在线属性 → 接管",
                PropOnlineFill.shouldClaim(true, PropOnlineFill.KEY_ONLINE));
        check("14b 离线模拟设备不接管", !PropOnlineFill.shouldClaim(false, PropOnlineFill.KEY_ONLINE));
        check("14c 别的属性不接管", !PropOnlineFill.shouldClaim(true, "prop.power"));
        check("14d 空键 / null 不接管",
                !PropOnlineFill.shouldClaim(true, null) && !PropOnlineFill.shouldClaim(true, ""));
        check("14e 键必须严格相等（带空格不算）",
                !PropOnlineFill.shouldClaim(true, "prop.online ")
                        && !PropOnlineFill.shouldClaim(true, "prop.Online"));
        check("14f 非字符串键不接管", !PropOnlineFill.shouldClaim(true, Integer.valueOf(1)));
        eq("14g 键常量与 601 字节码一致", PropOnlineFill.KEY_ONLINE, "prop.online");

        // 15. 属性仓库类名定位（v621）
        //   同一个类：501 叫 com.xiaomi.smarthome.state.SmartHomePropManager，
        //   601 被 R8 改名成 _m_j.y4f，方法名也整套重分配。硬编码任一名字都只在那一版生效。
        //   保留下来的内部类（SmartHomePropManager$onChanged$1 / $1$1）构造函数第一个参数
        //   就是改名后的属性仓库类，所以「取第一个非基本类型的引用参数」可以跨版本推出来。
        eq("15a 601 的混淆类可从构造参数推出",
                PropStoreLocator.pickFromCtorParams(new String[]{
                        "_m_j.y4f", "java.lang.String", "java.lang.String",
                        "java.lang.Object", "long", "byte"}),
                "_m_j.y4f");
        eq("15b 501 的真名同样推得出",
                PropStoreLocator.pickFromCtorParams(
                        new String[]{"com.xiaomi.smarthome.state.SmartHomePropManager"}),
                "com.xiaomi.smarthome.state.SmartHomePropManager");
        eq("15c 全是值类型时挑不出",
                PropStoreLocator.pickFromCtorParams(
                        new String[]{"java.lang.String", "java.lang.Object", "int"}),
                null);
        eq("15d null 数组 / 空数组挑不出",
                PropStoreLocator.pickFromCtorParams(null) == null
                        && PropStoreLocator.pickFromCtorParams(new String[0]) == null ? null : "x",
                null);
        eq("15e 跳过 null 与空串",
                PropStoreLocator.pickFromCtorParams(
                        new String[]{null, "", "_m_j.Abc", "java.lang.String"}),
                "_m_j.Abc");
        eq("15f 基本类型在前也不误取",
                PropStoreLocator.pickFromCtorParams(
                        new String[]{"boolean", "long", "_m_j.Abc"}),
                "_m_j.Abc");

        // ---- 第 16 组：离线防线档位（v626）----
        // 501 的形状：融合面板 (DeviceInfo,Device,View) 命中、卡片入口 (DeviceInfo,View) 命中，
        // 但纯函数不在候选名单里（当时还是 v623 的口径，报成了「核心 1/2」）
        eq("16a 501 双入口直挡 → 核心 2/2",
                OfflineGuardLevel.core(true, 1, 1, 0), 2);
        eq("16a 文案走入口直挡",
                OfflineGuardLevel.cardRoute(1, 1, 0), "入口直挡");
        // 601 的形状：卡片入口两个形状都没有，靠建卡 + 纯函数兜底
        eq("16b 601 只靠兜底 → 核心 2/2",
                OfflineGuardLevel.core(true, 0, 1, 1), 2);
        eq("16b 文案走兜底",
                OfflineGuardLevel.cardRoute(0, 1, 1), "建卡 + 改参兜底");
        // 半套：只有建卡标记、纯函数没挂上 —— 不构成兜底
        eq("16c 只有建卡标记不算挡住",
                OfflineGuardLevel.core(true, 0, 1, 0), 1);
        eq("16c 只有纯函数也不算挡住",
                OfflineGuardLevel.core(true, 0, 0, 1), 1);
        // 全无
        eq("16d 全无 → 核心 0/2",
                OfflineGuardLevel.core(false, 0, 0, 0), 0);
        eq("16d 缺失清单两条都列",
                OfflineGuardLevel.missing(false, 0, 0, 0), "融合面板副标题刷新、卡片副标题");
        eq("16e 只缺融合面板",
                OfflineGuardLevel.missing(false, 1, 0, 0), "融合面板副标题刷新");
        eq("16e 只缺卡片",
                OfflineGuardLevel.missing(true, 0, 0, 0), "卡片副标题");
        eq("16f 齐了返回空串",
                OfflineGuardLevel.missing(true, 1, 0, 0), "");
        eq("16f 两条都不通文案",
                OfflineGuardLevel.cardRoute(0, 0, 0), "两条都不通");

        // 17. 宽松形状兜底（v628）：方法名在、签名漂移时还能不能挂上
        //     目标版本 623 没有包可核对，这一组盯的是「别整条掉线」
        String[] wantSubtitle = {"DeviceInfo", "Device", "View"};
        // 17a 严格形状原样命中 —— 601/501 的现状
        check("17a 形状完全一致 → 宽松也认",
                ShapeLoose.matches("void", wantSubtitle, "void", wantSubtitle));
        // 17b 中间插一个参数（米家最常见的一种漂移）
        check("17b 插入一个参数 → 认",
                ShapeLoose.matches("void", wantSubtitle, "void",
                        new String[]{"DeviceInfo", "int", "Device", "View"}));
        // 17c 末尾多一个参数
        check("17c 末尾多一个参数 → 认",
                ShapeLoose.matches("void", wantSubtitle, "void",
                        new String[]{"DeviceInfo", "Device", "View", "boolean"}));
        // 17d 返回类型变了 —— 这是另一个方法，必须不认
        check("17d 返回 Unit → 不认",
                !ShapeLoose.matches("void", wantSubtitle, "Unit",
                        new String[]{"DeviceInfo", "Device", "View"}));
        // 17e 参数被换掉（不是插入）
        check("17e View 换了类型 → 不认",
                !ShapeLoose.matches("void", wantSubtitle, "void",
                        new String[]{"DeviceInfo", "Device", "String"}));
        // 17f 顺序反了
        check("17f 参数顺序反了 → 不认",
                !ShapeLoose.matches("void", wantSubtitle, "void",
                        new String[]{"Device", "DeviceInfo", "View"}));
        // 17g 多出太多参数（超过 2 个）→ 已经不是插参数，是换了方法
        check("17g 多出 3 个参数 → 不认",
                !ShapeLoose.matches("void", new String[]{"DeviceInfo", "View"}, "void",
                        new String[]{"DeviceInfo", "int", "int", "View", "boolean"}));
        // 17h 完全对不上
        check("17h 毫不相干 → 不认",
                !ShapeLoose.matches("void", wantSubtitle, "void", new String[]{"String"}));
        // 17i 无参期望：只能多 2 个
        check("17i 无参期望 + 实参 2 个 → 认",
                ShapeLoose.matches("void", new String[0], "void", new String[]{"int", "int"}));
        check("17i 无参期望 + 实参 3 个 → 不认",
                !ShapeLoose.matches("void", new String[0], "void", new String[]{"int", "int", "int"}));
        // 17j null 期望参数 = 任意（和 Shape.of 的语义一致）
        check("17j null 期望参数 → 任意",
                ShapeLoose.matches("void", new String[]{"DeviceInfo", null}, "void",
                        new String[]{"DeviceInfo", "Whatever"}));
        // 17k Object 返回 = 不看返回类型
        check("17k wantRet=Object → 不看返回",
                ShapeLoose.retMatches("Object", "int"));
        check("17k wantRet=null → 不看返回",
                ShapeLoose.retMatches(null, "int"));
        // 17l 描述串（体检页/日志里出现的那句）
        eq("17l 描述串", ShapeLoose.describe("void", new String[]{"View", "JSONObject"}),
                "(View,JSONObject)void ±2");

        System.out.println("LogicSelfTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  PASS " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name);
        }
    }

    private static void eq(String name, Object actual, Object expected) {
        boolean ok = actual == null ? expected == null : actual.equals(expected);
        if (!ok) System.out.println("    expected=" + expected + " actual=" + actual);
        check(name, ok);
    }
}
