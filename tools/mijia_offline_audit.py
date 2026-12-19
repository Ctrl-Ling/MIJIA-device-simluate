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

口径（2026-12-19 第 19 轮补）：六处挂点那一段现在给每个命中点标「入边 N」，
数字来自 `calls.tsv`（调用图，`grep -P "\t<签名>$"` 的同一份）。
- 入边 N = 全包里有多少处 invoke 调它；N=0 打「⚠ 零入边」并在段末汇总「入边总账」。
- 零入边意味着：形状对、hook 挂得上，但运行期没人调用 → **等于没接管**。
  附二十六 的「501 副标题刷新零调用」就是这么悬着的，复验证明它其实有 3 条入边。
- 判零入边**只能**看 `calls.tsv`；`index.tsv` 第 2 列是 `access & ACC_STATIC` 标志位，
  不是入边数（第 14 轮踩过，见 docs/HOOKS.md 附五十九）。
- 只数被 invoke 的次数，不区分「同一方法里多次调用」还是「多处调用」，够用来判死活。

口径（2026-12-19 第 24 轮补）：「同形状 N 个」那条提示原来写死「601 上这对已经核过」，
换 623 跑也在说 601，属于误述。现在改成版本中立：601/623 两侧都已按字节码核过
（601 附三十七、623 附六十九），并提示认 View id（标题 `.DO` / 副标题 `.RR`）而不是认名字。
"""
import io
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
# v630：501 的同一对方法参数顺序相反（(JSONObject, View)），两个都要认
SHAPE_JSON_SUBTITLE_REV = "(Lorg/json/JSONObject;%s)V" % VIEW

# ---- v628 的宽松规则（与 app 里 logic/ShapeLoose 对齐）----
#   返回类型必须一致；期望参数按顺序在实参里都能找到；实参最多比期望多 2 个
MAX_EXTRA_PARAMS = 2

# 六处副标题挂点：体检页那六项一一对应
#   label, 期望返回（None = 不看）, 期望参数, 预期的宿主类
LOOSE_POINTS = [
    ("融合面板副标题刷新", "V", [DEVICE_INFO, DEVICE, VIEW],
     {"Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;"}, False),
    # 601 上本来就没有这个形状（它走建卡 + 纯函数兜底），缺失不算漂移；
    # 只看卡片 host —— 融合 host 上那个 (DeviceInfo,Device,View) 是上面第 1 行，别算进来
    ("卡片侧副标题刷新", "V", [DEVICE_INFO, VIEW],
     {"Lcom/xiaomi/smarthome/control/card/ControlViewHostService;"}, True),
    ("卡片建卡入口", VIEW, [DEVICE_INFO, "I", "Z", "Z"],
     {"Lcom/xiaomi/smarthome/control/card/ControlViewHostService;"}, False),
    ("卡片副标题纯函数", None, ["Z", "Z", STRING, STRING, OBJECT, STRING],
     {"L_m_j/np3;",
      "Lcom/xiaomi/smarthome/control/card/ControlViewHostService$OooO00o;",
      "Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService$OooO0O0;"}, False),
    ("JSON 建卡入口", VIEW, [DEVICE_INFO, "Lorg/json/JSONObject;", "I", "Z", "Z"],
     {"Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;"}, False),
    # 参数顺序每个版本都可能翻：601 是 (View, JSONObject)，501 与 623 是 (JSONObject, View)。
    # 这里放「多套可接受形状」，任一命中即算，别把某一版的顺序当成唯一真理。
    ("JSON 副标题刷新", "V",
     [[VIEW, "Lorg/json/JSONObject;"], ["Lorg/json/JSONObject;", VIEW]],
     {"Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;"}, False),
]


def parse_sig(sig):
    """'(Lcom/a;B)V' -> (['Lcom/a;', 'B'], 'V')"""
    if not sig.startswith("(") or ")" not in sig:
        return None, None
    i = sig.index(")")
    body, ret = sig[1:i], sig[i + 1:]
    params, cur = [], ""
    for ch in body:
        cur += ch
        if ch == ";" or (len(cur) == 1 and ch in "ZIJFDBCS"):
            params.append(cur)
            cur = ""
    if cur:
        params.append(cur)
    return params, ret


def loose_match(want_ret, want_params, sig):
    """app 里 Shape.looseOf 的 Python 版：返回类型严格比，期望参数按顺序包含于实参。"""
    actual, ret = parse_sig(sig)
    if actual is None:
        return False
    if want_ret is not None and ret != want_ret:
        return False
    if len(actual) > len(want_params) + MAX_EXTRA_PARAMS:
        return False
    wi = 0
    for a in actual:
        if wi < len(want_params) and a == want_params[wi]:
            wi += 1
    return wi == len(want_params)


def strict_match(want_ret, want_params, sig):
    actual, ret = parse_sig(sig)
    if actual is None:
        return False
    if want_ret is not None and ret != want_ret:
        return False
    return actual == list(want_params)


def shape_variants(want_params):
    """want_params 可能是单套形状，也可能是多套可接受形状（第一层是 list 就是多套）。"""
    if want_params and isinstance(want_params[0], list):
        return want_params
    return [want_params]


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


def sig_params(sig):
    """'(LA;LB;)V' → ['LA;','LB;']，只看参数不看返回。"""
    body = sig[1:sig.rindex(")")]
    out, i = [], 0
    while i < len(body):
        c = body[i]
        if c == "L":
            j = body.index(";", i)
            out.append(body[i:j + 1])
            i = j + 1
        elif c == "[":
            j = i
            while body[j] == "[":
                j += 1
            if body[j] == "L":
                k = body.index(";", j)
                out.append(body[i:k + 1])
                i = k + 1
            else:
                out.append(body[i:j + 1])
                i = j + 1
        else:
            out.append(c)
            i += 1
    return out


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


# ---------- 脚本的期望形状 vs 仓库里 Hook 代码实际写的形状 ----------
JVM_SIMPLE = {
    "V": "void", "Z": "boolean", "I": "int", "J": "long", "F": "float",
    "D": "double", "B": "byte", "S": "short", "C": "char",
}


def jvm_simple(t):
    """JVM 描述符 → Java 里的简单类名，够比对就行，不求全。"""
    if t is None:
        return None
    if t in JVM_SIMPLE:
        return JVM_SIMPLE[t]
    if t.startswith("L") and t.endswith(";"):
        t = t[1:-1]
    return t.rsplit("/", 1)[-1]


def code_shapes(hook_file):
    """从 ControlCenterStateHook 里读出现役 Shape.xxxOf(...) 的 (返回, 参数列表)。"""
    try:
        src = io.open(hook_file, encoding="utf-8").read()
    except Exception:
        return []
    out = []
    for m in re.finditer(r"Shape\.(strictOf|looseOf|of|anyArgs|noArgs)\(([^)]*)\)", src):
        kind, raw = m.group(1), m.group(2)
        args = [a.strip() for a in raw.split(",")]
        if kind in ("anyArgs", "noArgs"):
            continue
        vals = [None if a == "null" else a.strip('"') for a in args]
        if not vals:
            continue
        out.append((kind, vals[0], vals[1:]))
    return out


def shape_sync_section():
    """把脚本的 LOOSE_POINTS 和 Hook 代码逐条对一遍，防止脚本自己说谎。"""
    section("脚本的期望形状 vs Hook 代码现在的形状")
    hook = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..",
                        "app", "src", "main", "java", "com", "mijia", "devicesim",
                        "hook", "ControlCenterStateHook.java")
    code = code_shapes(hook)
    if not code:
        print("  读不到 hook 源码（%s），跳过这项" % os.path.normpath(hook))
        return None
    print("  hook 源码里现役的 Shape：")
    for kind, ret, params in code:
        if kind not in ("strictOf", "looseOf"):
            continue
        print("    %-8s (%s) -> %s" % (kind, ", ".join(p or "任意" for p in params), ret or "任意"))
    print()
    bad = 0
    for label, want_ret, want_params, _hosts, optional in LOOSE_POINTS:
        want_r = jvm_simple(want_ret)
        hit = False
        for variant in shape_variants(want_params):
            want_p = [jvm_simple(x) for x in variant]
            for kind, ret, params in code:
                if kind not in ("strictOf", "looseOf"):
                    continue
                if want_r is not None and ret is not None and ret != want_r:
                    continue
                if [x for x in params if x is not None] != [x for x in want_p if x is not None]:
                    continue
                hit = True
                break
            if hit:
                break
        if hit:
            print("  ✓ %-16s 脚本与代码一致" % label)
        elif optional:
            print("  - %-16s 脚本里标了可选，代码里没有对应挂点（正常）" % label)
        else:
            bad += 1
            print("  ✗ %-16s 脚本有、代码里没有 —— 这一行已经过期，改脚本" % label)
    print()
    if bad == 0:
        print("  结论：脚本与代码没有漂移。")
    else:
        print("  结论：%d 行过期，先修 tools/mijia_offline_audit.py 再用它的结论。" % bad)
    print()
    return bad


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
    print("  两版的方法参数顺序相反：601 是 OooOOo(View, JSONObject)，")
    print("  501 是 o0000Oo0(JSONObject, View)（o0000Oo 是标题，不是副标题）。")
    e = scan(index, lambda m, s: s == SHAPE_JSON_CARD_ROOT)
    print(" 形状 (DeviceInfo, JSONObject, int, boolean, boolean)View   ← JSON 建卡入口")
    alive_e = report(e, calls, hosts={FUSION_HOST})
    f = scan(index, lambda m, s: s in (SHAPE_JSON_SUBTITLE, SHAPE_JSON_SUBTITLE_REV))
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

    # ---------- ⑤ toggleOnline 守卫点 ----------
    section("⑤ toggleOnline 守卫点（「点开卡片就变离线」这条症状的直接修复点）")
    print("  用户最初报的「原本没检测到离线，一点开卡片就提示离线」，直接修复点在这里：")
    print("  云端在线结果回来后会对 Device 调 toggleOnline，展开卡片正是触发它的一次时机。")
    print("  模块在 Device#toggleOnline(Z)V 上直接拦住（非 optional 挂点），所以换版本若要报错，")
    print("  会在体检页的「钩子命中」里以灰字 SKIP 出现（类缺失）或红字 FAIL（形状不符），不会静默。")
    print()
    toggle_alive = 0
    dev_desc = "Lcom/xiaomi/smarthome/device/Device;"
    toggles = [(m, sig) for (m, sig, _acc) in index.get(dev_desc, []) if m == "toggleOnline"]
    if not toggles:
        print("  ✗ %s 里没有 toggleOnline —— 名字被改或方法挪走了，这个守卫点会挂不上" % pretty(dev_desc))
    else:
        for m, sig in toggles:
            n = n_calls(calls, dev_desc, m, sig)
            if n > 0:
                toggle_alive += 1
            print("  %s %s%s  %s  ← (Z)V，名字未混淆、调用点在调用方"
                  % ("✓" if n else "○", m, sig, ("%d 次调用" % n) if n else "0 次调用"))
        print()
        if toggle_alive:
            print("  守卫点还在，体检页应显示「展开卡片不再把模拟设备改成离线（toggleOnline 已守住）」")
        else:
            print("  ⚠ 方法在、但一次调用都没数到 —— 调用方可能在别处或已内联，"
                  "挂钩子本身仍然有效（挂的是方法定义），这条只影响「会不会被调用」的判断")

    # ---------- ⑥ 在线态另外三个入口 ----------
    section("⑥ 在线态另外三个入口（名字多半没混淆，但 601 上已经死了一条）")
    print("  这三条和 toggleOnline 是同一层：管的不是副标题文案，而是「这个设备到底在不在线」。")
    print("  代码里它们是 hook（非 optional）：类缺失记一条灰字 SKIP（附侦察兵），")
    print("  只有「类在、但方法形状对不上」才报红 FAIL。")
    print()
    online_points = [
        # (标签, 类, 方法名, 期望返回或 None, 期望参数, 是否允许整类不存在)
        ("云端批量查在线", "Lcom/xiaomi/smarthome/device/api/DeviceApi;", "getDeviceOnline",
         None, ["Landroid/content/Context;", "Ljava/util/Collection;", None], False),
        ("控制中心在线表", "Lcom/xiaomi/smarthome/control/ControlDataUtils;", "OoooOOo",
         None, ["Landroid/content/Context;", "Ljava/util/List;", "Ljava/util/Map;",
                "Ljava/util/Map;"], True),
        ("控制中心取数打点", "Lcom/xiaomi/smarthome/control/MijiaStateRequest;", "call",
         "Landroid/os/Bundle;", ["Ljava/lang/String;", "Landroid/os/Bundle;"], False),
    ]
    online_alive = 0
    for label, desc, want_name, want_ret, want_params, may_absent in online_points:
        cls_methods = index.get(desc, [])
        if not cls_methods:
            if may_absent:
                print("  - %-16s 类 %s 整个不在（R8 改名）—— 这条必然挂不上，" % (label, pretty(desc)))
                print("      601 就是这样：只剩内部类还带着 ControlDataUtils$ 前缀。靠上面那条云端接口兜住即可")
            else:
                print("  ✗ %-16s 类 %s 不在 —— 这条彻底失效" % (label, pretty(desc)))
            continue
        cands = [(m, sg) for (m, sg, _a) in cls_methods if m == want_name]
        if not cands:
            names = sorted({m for m, _s in cls_methods if not m.startswith("<")})
            print("  ✗ %-16s 类在、但没有 %s；同类方法：%s"
                  % (label, want_name, ", ".join(names[:8])))
            continue
        exact = []
        for m, sg in cands:
            if want_ret is not None and sg[sg.rindex(")") + 1:] != want_ret:
                continue
            ps = sig_params(sg)
            if len(ps) == len(want_params) and all(
                    w is None or p == w for p, w in zip(ps, want_params)):
                exact.append((m, sg))
        if exact:
            hit = 0
            for m, sg in exact:
                n = n_calls(calls, desc, m, sg)
                hit += 1 if n > 0 else 0
                print("  ✓ %-16s %s%s  %s"
                      % (label, pretty(desc) + ".", sg, ("%d 次调用" % n) if n else "0 次调用"))
            online_alive += 1 if hit else 0
            if not hit:
                print("      方法在但没数到调用 —— 可能被内联或在别处调用，挂方法定义仍然有效")
        else:
            print("  ~ %-16s 名字在、形状变了：%s" % (label, "; ".join(sg for _m, sg in cands[:3])))
            print("      这条会挂不上，需要在代码里改 Shape")
    print()
    print("  小计：%d/3 个入口在形状上还认得到（601 上缺的是「控制中心在线表」，属已知）" % online_alive)

    # ---------- 先确认脚本自己没过期 ----------
    shape_sync_section()

    # ---------- v628 宽松规则：换版本后还认不认 ----------
    section("六处挂点在 v628 宽松规则下还认不认（换到没核对过的版本时看这一段）")
    print("  规则：返回类型必须一致；期望参数按顺序在实参里都能找到；实参最多多 2 个。")
    print("  严格命中 = 与 601 完全一致；只有宽松命中 = 签名漂移了，靠 v628 的兜底才挂得上。")
    print()
    loose_only = 0
    loose_missing = []
    tot_hits = tot_zero = 0
    for point in LOOSE_POINTS:
        label, want_ret, want_params, hosts, optional = point
        strict_in, loose_in, strict_other = [], [], []
        for desc, ms in index.items():
            for method, sig, _acc in ms:
                variants = shape_variants(want_params)
                if any(strict_match(want_ret, v, sig) for v in variants):
                    if desc in hosts:
                        strict_in.append((desc, method, sig))
                    else:
                        strict_other.append((desc, method, sig))
                elif desc in hosts and any(loose_match(want_ret, v, sig) for v in variants):
                    loose_in.append((desc, method, sig))
        if strict_in:
            print("  ✓ %-16s 严格命中 %d 处" % (label, len(strict_in)))
            zero = 0
            for desc, method, sig in sorted(strict_in)[:3]:
                n = n_calls(calls, desc, method, sig)
                zero += 1 if n == 0 else 0
                print("      %s.%s%s   ← 入边 %d%s"
                      % (pretty(desc), method, sig, n,
                         "   ⚠ 零入边" if n == 0 else ""))
            if len(strict_in) > 3:
                print("      … 另 %d 处（只列前 3）" % (len(strict_in) - 3))
            if zero:
                print("      ⚠ 其中 %d 处零入边 —— 形状在、调用图里没人调：挂得上也不生效，"
                      "别当成已覆盖（附六十四）" % zero)
            tot_hits += len(strict_in)
            tot_zero += zero
            if len(strict_in) > 1:
                print("      ⚠ 同形状 %d 个 —— 按名挂只挂认知的那个，纯形状兜底会全挂。" % len(strict_in))
                print("        601/623 上这对都已核过：一个写标题、一个写副标题，多挂无害（623 上是 .DO / .RR）")
                print("        （601 见附三十七，623 见附六十九；别按名字长短猜，认 View id）")
        elif loose_in:
            loose_only += 1
            print("  ~ %-16s 只有宽松命中 %d 处（签名与 601 不一致，v628 起能挂上）" % (label, len(loose_in)))
            lzero = 0
            for desc, method, sig in sorted(loose_in)[:3]:
                n = n_calls(calls, desc, method, sig)
                lzero += 1 if n == 0 else 0
                print("      %s.%s%s   ← 入边 %d%s"
                      % (pretty(desc), method, sig, n,
                         "   ⚠ 零入边" if n == 0 else ""))
            if lzero:
                print("      ⚠ 其中 %d 处零入边 —— 挂得上也不生效（附六十四）" % lzero)
            tot_hits += len(loose_in)
            tot_zero += lzero
        elif optional:
            print("  - %-16s 预期宿主里没有这个形状（601/类似版本靠另一条路覆盖，不算漂移）" % label)
        else:
            loose_missing.append(label)
            print("  ✗ %-16s 严格、宽松都没有" % label)
        if strict_other and not strict_in:
            print("      （另有 %d 处同形状在别的类，运行时按名/按宿主扫不会误挂：%s）"
                  % (len(strict_other), pretty(strict_other[0][0])))

    # 入边总账：零入边 = 形状在、调用图里没人调 —— 这种点挂上去也不生效，
    # 是最容易在「静态命中 ✓」的假安全里漏掉的一类（附二十六 就因此悬了两版）。
    if tot_hits:
        print()
        print("  入边总账：命中 %d 处，其中零入边 %d 处%s"
              % (tot_hits, tot_zero,
                 "（零入边要按 calls.tsv 人工核，别只看形状命中）" if tot_zero else "（全部有真实入边）"))

    # ---------- 体检页预测 ----------
    #
    # 口径必须和产品一致（ControlCenterStateHook 末尾那段 + logic/OfflineGuardLevel）：
    #   核心 = 2 项 —— ① 副标题刷新跳过、② 卡片侧（入口直挡 或 建卡+改参，占一条即算）；
    #   JSON 建卡路径**不在核心分母里**，它是独立的一条 `cardJson` 报告行；
    #   加强 = 2 项（属性仓库两个读取入口）。
    # 早先这里把 JSON 路径当成「核心 ③」，于是 501（本来就没有这一对方法）会被预测成
    # 「核心 2/3 · 仍可能写设备离线」，而产品的实际输出是「核心 2/2 · 加强 2/2」—— 这正是
    # v626 在产品里修掉的同一个误报，不能在工具里重犯。
    section("对照：这一版装上去，体检页的「离线防线」大概会显示")
    core = (1 if core1 else 0) + (1 if core2 else 0)
    print("  卡片侧走的是：" + ("入口直挡（(DeviceInfo,View)V 命中）" if alive_b > 0
                          else ("建卡 + 纯函数兜底" if core2 else "两条都不通")))
    print()
    if core == 2 and extra == 2:
        print("  离线防线已完整就位（核心 2/2 · 加强 2/2）")
    elif core == 2:
        print("  卡片副标题防线已就位（核心 2/2）；加强层 %d/2 未命中"
              "（详情页等处的在线状态可能不同步）" % extra)
    else:
        miss = []
        if not core1:
            miss.append("融合面板副标题刷新")
        if not core2:
            miss.append("卡片副标题")
        print("  核心防线 %d/2（缺 %s）—— 卡片仍可能写「设备离线」" % (core, "、".join(miss)))
    print()
    # JSON 建卡路径单列，和产品的 cardJson 那条 ok/skip 对齐
    if alive_e > 0 and alive_f > 0:
        print("  JSON 建卡路径：建卡入口 ✓ / 副标题刷新 ✓ —— 体检页「JSON 渲染路径已接管」")
    elif core3:
        print("  JSON 建卡路径：只挂到一半 —— 体检页会显示「JSON 渲染路径只挂到一半」")
    else:
        print("  JSON 建卡路径：这一版没有这一对方法（%s）—— 体检页不会为它报缺"
              % ("建卡入口没认到、副标题刷新没认到" if not alive_e and not alive_f
                 else ("建卡入口 ✓、副标题刷新没认到" if alive_e else "建卡入口没认到、副标题刷新 ✓")))
    print()
    print("  在线态挂点：toggleOnline %s" % ("✓（应显示「toggleOnline 已守住」）" if toggle_alive
                                              else "✗（这一版会显示「没找到在线态挂点」）"))
    print()
    print("  ⚠ 这是静态推断：形状在 ≠ 运行时一定挂得上（类加载时机、ClassLoader、")
    print("    strictOf 名字冲突都可能让 hookOptional 记 SKIP）。真机仍以体检页为准。")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
