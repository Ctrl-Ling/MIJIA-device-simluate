#!/usr/bin/env python3
"""离线审计：给定一个米家 apk，核对「融合卡片显示设备离线」这条线的四个挂点。

为什么要有这个脚本：v606 到 v625 这二十版，每换一个米家版本都要手工做一遍
「dump dex → grep 类名 → 数调用次数 → 判断形状唯不唯一」，一轮下来几十分钟，
而且极易出错（v611 就因为只 dump 了单个被截断的 dex 得出了反向结论）。

这个脚本把那一套流程固化下来，拿到新包（比如 623）一条命令就能出结论：

    python3 tools/mijia_offline_audit.py hookapk/mijia-11.11.601.apk
    python3 tools/mijia_offline_audit.py hookapk/mijia-11.11.623.apk --workdir /tmp/aud623

它查的是**形状**而不是名字 —— 501 到 601 之间这些方法的混淆名全换了一遍
（`updateSubTitle` → `OooOOo0` / `o0000OOo`，属性仓库 `SmartHomePropManager` →
`_m_j.y4f`），但参数类型里的 `DeviceInfo` / `Device` / `View` 是跨包 API、没被动过。
所以在「名字不可靠、形状可靠」这个前提下，形状扫描才是能跨版本用的判据。

四道防线（见 docs/HOOKS.md 附三十三）：

    核心 ① 副标题刷新入口      (DeviceInfo,Device,View)V  /  (DeviceInfo,View)V
    核心 ② 卡片建卡 + 纯函数    (DeviceInfo,int,boolean,boolean)View
                              + (boolean,boolean,String,String,Object,String)
    加强 ③ 属性读取 (did,key)   (String,String)Object
    加强 ④ 属性读取 (Device,key)(Device,String)Object

③④ 必须在**同一个类**里都出现才算属性仓库 —— 这也是运行时
`logic/PropStoreLocator` + 候选列表在做的事，脚本在离线侧给出同样的判断。

输出末尾会给出「这一版体检页大概会显示什么」，方便和真机上看到的那一行对照。
"""
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))

# 形状（只比参数部分时用 SIG_ARGS 截断）
DEVICE_INFO = "Lcom/miui/circulate/device/api/DeviceInfo;"
DEVICE = "Lcom/xiaomi/smarthome/device/Device;"
VIEW = "Landroid/view/View;"
STRING = "Ljava/lang/String;"
OBJECT = "Ljava/lang/Object;"

SHAPE_SUBTITLE_DEV = "(%s%s%s)V" % (DEVICE_INFO, DEVICE, VIEW)   # 融合面板 / 601 卡片 host
SHAPE_SUBTITLE_CARD = "(%s%s)V" % (DEVICE_INFO, VIEW)            # 501 控制中心卡片 host
SHAPE_CARD_ROOT = "(%sIZZ)%s" % (DEVICE_INFO, VIEW)              # 601 建卡入口 OooO0o0
SHAPE_PURE_ARGS = "(ZZ%s%s%s%s)" % (STRING, STRING, OBJECT, STRING)  # 副标题纯函数（返回类型会变，不比）
SHAPE_PROP_GET = "(%s%s)%s" % (STRING, STRING, OBJECT)           # 属性仓库：读一条
SHAPE_PROP_DEV = "(%s%s)%s" % (DEVICE, STRING, OBJECT)           # 属性仓库：按 Device 读

# 融合面板的 JSON 渲染路径（v627）：云端下发 JSON 自己拼副标题，两条挂点配对才有意义
FUSION_HOST = "Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;"
SHAPE_JSON_CARD_ROOT = "(%s%sIZZ)%s" % (DEVICE_INFO, "Lorg/json/JSONObject;", VIEW)
SHAPE_JSON_SUBTITLE = "(%s%s)V" % (VIEW, "Lorg/json/JSONObject;")

# 已知的 host（只用来标注「命中在预期位置」，不作为判定条件）
KNOWN_FUSION_HOSTS = {
    "Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;",
}
KNOWN_CARD_HOSTS = {
    "Lcom/xiaomi/smarthome/control/card/ControlViewHostService;",
}


def run(cmd):
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0:
        sys.stderr.write(r.stdout)
        raise SystemExit("命令失败：" + " ".join(cmd))
    return r.stdout


def ensure(apk, workdir):
    idx = os.path.join(workdir, "index.tsv")
    calls = os.path.join(workdir, "calls.tsv")
    os.makedirs(workdir, exist_ok=True)
    if not os.path.exists(idx):
        print("[1/2] 建类-方法索引 …")
        print("      " + run([sys.executable, os.path.join(HERE, "mijia_dex_index.py"),
                              "build", apk, workdir]).strip().replace("\n", "\n      "))
    if not os.path.exists(calls):
        print("[2/2] 建调用图 …")
        cg = os.path.join(workdir, "cg")
        print("      " + run([sys.executable, os.path.join(HERE, "mijia_callgraph.py"),
                              "build", apk, cg]).strip().replace("\n", "\n      "))
        import shutil
        shutil.copy(os.path.join(cg, "calls.tsv"), calls)
    return idx, calls


def load_index(path):
    """desc -> [(method, sig, access)]"""
    m = {}
    with open(path, "r", errors="replace") as fh:
        for line in fh:
            p = line.rstrip("\n").split("\t")
            if len(p) < 4:
                continue
            m.setdefault(p[0], []).append((p[2], p[3], p[1]))
    return m


def load_calls(path):
    c = {}
    with open(path, "r", errors="replace") as fh:
        for line in fh:
            n, sig = line.rstrip("\n").split("\t", 1)
            c[sig] = int(n)
    return c


def pretty(desc):
    return desc[1:-1].replace("/", ".")


def n_calls(calls, desc, method, sig):
    return calls.get(desc + "." + method + ":" + sig, 0)


def scan(index, pred):
    """返回 [(desc, method, sig)]，pred 只看 (method, sig)。"""
    out = []
    for desc, ms in index.items():
        for method, sig, _acc in ms:
            if pred(method, sig):
                out.append((desc, method, sig))
    return out


def section(title):
    print()
    print("=" * 78)
    print(title)
    print("=" * 78)


def report(hits, calls, tag="", hosts=None, need_call=True):
    """打印一组命中，返回「有几处是活的」。"""
    if not hits:
        print("  ✗ 一个都没有")
        return 0
    alive = 0
    for desc, method, sig in sorted(hits):
        n = n_calls(calls, desc, method, sig)
        mark = "✓" if n > 0 else "○"
        if n > 0:
            alive += 1
        where = ""
        if hosts:
            where = "  [预期位置]" if desc in hosts else "  [非预期位置]"
        print("  %s %-58s %s" % (mark, pretty(desc) + "." + method, ("%d 次调用" % n) if n else "0 次调用"))
        print("      %s%s" % (sig, where))
    if need_call and alive == 0:
        print("  ⚠ 全部零调用 —— 挂上去也不会触发，按 docs/HOOKS.md 附二十五的判定表定性")
    return alive


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    apk = argv[1]
    workdir = "/tmp/audit"
    for i, a in enumerate(argv):
        if a == "--workdir" and i + 1 < len(argv):
            workdir = argv[i + 1]
    if not os.path.exists(apk):
        print("找不到 apk：" + apk)
        return 2

    print("apk : " + apk)
    print("工作目录: " + workdir)
    idx, calls_path = ensure(apk, workdir)
    index = load_index(idx)
    calls = load_calls(calls_path)
    print("\n索引：%d 个类、%d 个方法、%d 条调用记录"
          % (len(index), sum(len(v) for v in index.values()), len(calls)))

    # ---------- 核心 ① ----------
    section("核心 ① 副标题刷新入口 —— 命中就别让它跑")
    a = scan(index, lambda m, s: s == SHAPE_SUBTITLE_DEV)
    print(" 形状 (DeviceInfo, Device, View)V   ← 融合面板 / 601 卡片 host 用这个")
    alive_a = report(a, calls, hosts=KNOWN_FUSION_HOSTS | KNOWN_CARD_HOSTS)
    b = scan(index, lambda m, s: s == SHAPE_SUBTITLE_CARD)
    print("\n 形状 (DeviceInfo, View)V          ← 501 控制中心卡片 host 用这个")
    alive_b = report(b, calls, hosts=KNOWN_CARD_HOSTS)
    core1 = alive_a > 0      # 融合面板

    # ---------- 核心 ② ----------
    section("核心 ② 601 卡片的第二条路径 —— 建卡入口 + 副标题纯函数")
    c = scan(index, lambda m, s: s == SHAPE_CARD_ROOT)
    print(" 形状 (DeviceInfo, int, boolean, boolean)View   ← 建卡入口（v615 的 OooO0o0）")
    alive_c = report(c, calls, hosts=KNOWN_CARD_HOSTS)
    d = scan(index, lambda m, s: s.startswith(SHAPE_PURE_ARGS))
    print("\n 形状 (boolean, boolean, String, String, Object, String)  ← 副标题纯函数")
    print("     注意：这个形状很通用，命中可能有多个；运行时靠建卡栈把关，误挂不会改参")
    alive_d = report(d, calls)
    # 卡片侧：501 那种「入口本来就有」和 601 那种「建卡 + 纯函数兜底」两条路，占一条就算挡住
    core2 = alive_b > 0 or (alive_c > 0 and alive_d > 0)

    # ---------- 核心 ③ ----------
    section("核心 ③ 融合面板的 JSON 渲染路径 —— 云端下发 JSON 自己拼副标题")
    e = scan(index, lambda m, s: s == SHAPE_JSON_CARD_ROOT)
    print(" 形状 (DeviceInfo, JSONObject, int, boolean, boolean)View   ← JSON 建卡入口")
    alive_e = report(e, calls, hosts={FUSION_HOST})
    f = scan(index, lambda m, s: s == SHAPE_JSON_SUBTITLE)
    print("\n 形状 (View, JSONObject)void   ← JSON 副标题刷新（体内拼「 | 设备离线」）")
    print("     这个形状不罕见，只有落在融合 host 上的那一个才是目标")
    alive_f = report([h for h in f if h[0] == FUSION_HOST], calls, hosts={FUSION_HOST})
    core3 = alive_e > 0 and alive_f > 0

    # ---------- 加强 ③④ ----------
    section("加强 ③④ 属性仓库 —— 必须在同一个类里同时有两个读取入口")
    get_hits = scan(index, lambda m, s: s == SHAPE_PROP_GET)
    dev_hits = scan(index, lambda m, s: s == SHAPE_PROP_DEV)
    get_by_cls = {}
    for desc, method, sig in get_hits:
        get_by_cls.setdefault(desc, []).append((method, sig))
    dev_by_cls = {}
    for desc, method, sig in dev_hits:
        dev_by_cls.setdefault(desc, []).append((method, sig))
    stores = sorted(set(get_by_cls) & set(dev_by_cls))
    if not stores:
        print("  ✗ 找不到「同时有 (String,String)Object 和 (Device,String)Object」的类")
        print("    只命中其一的类：")
        for desc in sorted(set(get_by_cls) | set(dev_by_cls)):
            only = "只有 (String,String)Object" if desc in get_by_cls else "只有 (Device,String)Object"
            print("      %-58s %s" % (pretty(desc), only))
    else:
        for desc in stores:
            print("  候选属性仓库：" + pretty(desc))
            tot = 0
            for method, sig in get_by_cls[desc]:
                n = n_calls(calls, desc, method, sig)
                tot += n
                print("    %s %-48s %s  ← (String,String)Object（读一条属性）" % ("✓" if n else "○", method, ("%d 次调用" % n) if n else "0 次"))
            for method, sig in dev_by_cls[desc]:
                n = n_calls(calls, desc, method, sig)
                tot += n
                print("    %s %-48s %s  ← (Device,String)Object（按 Device 读）" % ("✓" if n else "○", method, ("%d 次调用" % n) if n else "0 次"))
            print("    「读一条属性」的形状在同一个类里有 %d 个、按 Device 读 %d 个"
                  % (len(get_by_cls[desc]), len(dev_by_cls[desc])))
            if len(get_by_cls[desc]) > 1 or len(dev_by_cls[desc]) > 1:
                print("    ⚠ 不止一个 —— 运行时的纯形状扫描会把它们全挂上，需要人工确认有没有误挂")
            print("    合计 %d 次调用" % tot)
    extra = 0
    for desc in stores:
        extra += sum(1 for m, s in get_by_cls[desc] if n_calls(calls, desc, m, s) > 0) > 0
        extra += sum(1 for m, s in dev_by_cls[desc] if n_calls(calls, desc, m, s) > 0) > 0
    extra = min(extra, 2)

    # ---------- 体检页预测 ----------
    section("对照：这一版装上去，体检页的「离线防线」大概会显示")
    core = (1 if core1 else 0) + (1 if core2 else 0) + (1 if core3 else 0)
    print("  卡片侧走的是：" + ("入口直挡（(DeviceInfo,View)V 命中）" if alive_b > 0
                          else ("建卡 + 纯函数兜底" if core2 else "两条都不通")))
    print()
    if core == 3 and extra == 2:
        print("  离线防线已完整就位（核心 3/3 · 加强 2/2）")
    elif core == 3:
        print("  卡片副标题防线已就位（核心 3/3）；加强层 %d/2 未命中" % extra)
    else:
        miss = []
        if not core1:
            miss.append("融合面板副标题刷新")
        if not core2:
            miss.append("卡片副标题")
        print("  核心防线 %d/3（缺 %s）—— 卡片仍可能写「设备离线」" % (core, "、".join(miss)))
    print()
    print("  ⚠ 这是静态推断：形状在 ≠ 运行时一定挂得上（类加载时机、ClassLoader、")
    print("    strictOf 名字冲突都可能让 hookOptional 记 SKIP）。真机仍以体检页为准。")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
