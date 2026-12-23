#!/usr/bin/env python3
"""给米家 apk 建「方法被调用次数」表，用来判断一个 hook 挂点是不是死的。

为什么需要这个：挂一个方法之前，光看它在类里存在不够 —— 还得知道有没有人调它。
v611 就吃过这个亏（挂了个方法，后来才发现得先确认调用点）。

        python3 tools/mijia_callgraph.py build hookapk/mijia-11.11.601.apk /tmp/cg601
        python3 tools/mijia_callgraph.py count /tmp/cg601 com.xiaomi.smarthome.fusion.MiJiaControlViewHostService OooOOo0
        python3 tools/mijia_callgraph.py zero  /tmp/cg601 com.xiaomi.smarthome.fusion.MiJiaControlViewHostService

build 会 dump 每个 dex 再抽 invoke 目标，12 个 dex 约 30 秒、峰值磁盘 ~2G（--keep 保留 dump）。
count/zero 只用 calls.tsv，很快。

重要：**零调用不等于死代码**。下面这些情况静态调用图天然看不到，必须人工判断：
  - Activity/Fragment 生命周期：框架调基类，dex 里没有对子类方法的 invoke
  - React Native native module：JS bridge 按名字反射调用
  - 接口 / 抽象方法：实现类被动态分派，直接调用记在接口类型上
  - Kotlin 协程续体：`invokeSuspend` 由 BaseContinuationImpl.resumeWith 动态分派
  - 子类覆写父类方法：调用点写成父类类型时，入边全记在父类签名；子类同名方法只剩续体自重那 1 条
    （例：623 `data.HouseNormalRoomRepository.getMemoryLatest`，父签名 2 入边、子签名 1 条自重，见 HOOKS 附八十九）
判断办法：看它有没有 create()/invoke()（有 = SuspendLambda，会被直接调；
没有 = ContinuationImpl，走 resumeWith），或者直接看父类对应方法有没有调用。

反查「谁调了 Lx/y;.Oooo」的两个坑（2026-12-20 附九十六踩过）：
  - **不能拿 "Lx/y;.Oooo" 做 dex 字节级预筛**。dex 字符串表里类描述符、方法名、签名是三份
    独立字符串，拼起来的串不存在，预筛会 0 命中。要用**类描述符** "Lx/y;" 筛出候选 dex，
    再在 dexdump 输出里匹配 "Lx/y;.Oooo:"（注意 dexdump 用 `;.` 连接，不是 `;->`）。
  - **类级共现没有意义**。R8 会把几十个不相关的小方法合并进同一个类（601 的 `_m_j/vo2`、
    `_m_j/bie` 就是垃圾场），必须按方法看，别按类下结论。
"""
import os
import re
import subprocess
import sys

DEXDUMP = os.path.expanduser("~/android-sdk/build-tools/36.0.0/dexdump")

# invoke 行的目标形如：Lcom/x/y;.OooOOo0:(Lcom/a/b;)V // method@1234
TARGET = re.compile(r"(L[^;\s]+;\.[A-Za-z0-9_$<>]+:\([^)]*\)[^\s]*)")


def dexes(outdir):
    return sorted(
        (f for f in os.listdir(outdir) if re.fullmatch(r"classes\d*\.dex", f)),
        key=lambda n: (len(n), n),
    )


def build(apk, outdir, keep=False):
    os.makedirs(outdir, exist_ok=True)
    tmp = os.path.join(outdir, "dex")
    if not os.path.isdir(tmp):
        import zipfile

        with zipfile.ZipFile(apk) as z:
            z.extractall(tmp, [n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)])

    counts = {}
    dumpdir = os.path.join(outdir, "dump")
    os.makedirs(dumpdir, exist_ok=True)
    for name in dexes(tmp):
        txt = os.path.join(dumpdir, name + ".txt")
        if not os.path.exists(txt):
            with open(txt, "w") as fh:
                subprocess.run([DEXDUMP, "-d", os.path.join(tmp, name)], stdout=fh, stderr=subprocess.DEVNULL)
        with open(txt, "r", errors="replace") as fh:
            for line in fh:
                if "invoke-" not in line:
                    continue
                m = TARGET.search(line)
                if m:
                    k = m.group(1)
                    counts[k] = counts.get(k, 0) + 1
        if not keep:
            os.remove(txt)
    if not keep:
        try:
            os.rmdir(dumpdir)
        except OSError:
            pass

    out = os.path.join(outdir, "calls.tsv")
    with open(out, "w") as fh:
        for k, v in sorted(counts.items(), key=lambda kv: -kv[1]):
            fh.write("%d\t%s\n" % (v, k))
    print("dex %d 个，调用目标 %d 个 -> %s" % (len(dexes(tmp)), len(counts), out))


def load(outdir):
    rows = []
    with open(os.path.join(outdir, "calls.tsv")) as fh:
        for line in fh:
            n, sig = line.rstrip("\n").split("\t", 1)
            rows.append((int(n), sig))
    return rows


def desc(cls):
    return "L" + cls.replace(".", "/") + ";"


def class_heads(outdir):
    """calls.tsv 里出现过的全部类 descriptor，如 L_m_j/y4f;"""
    seen = set()
    for _n, s in load(outdir):
        i = s.find(";.")
        if i > 0:
            seen.add(s[: i + 1])
    return seen


def suggest(outdir, cls, method):
    """0 次调用时给个方向，别让人对着「0」自己猜。

    v621 就栽在这上面：查 `y4f` 得到 0 次，误判成「没人调」，其实是漏了包名，
    工具把它拼成了 `Ly4f;`，真实类名是 `L_m_j/y4f;`，正确调用是 97 次。
    """
    heads = class_heads(outdir)
    if desc(cls) not in heads:
        # ① 类根本不存在 —— 最常见的错因是少写了包名
        tail = "/" + cls.replace(".", "/") + ";"
        cand = sorted(h for h in heads if h.endswith(tail) or h.endswith("$" + cls + ";"))
        if "." not in cls:
            print("  提示：类名里没有包名，可能要找的是全限定名（count 需要 `_m_j.y4f` 这种写法）")
        if cand:
            print("  同名候选（apk 里确实有这些类）：")
            for h in cand[:8]:
                n = sum(x for x, sg in load(outdir)
                        if sg.startswith(h + ".") and (method is None or sg.startswith(h + "." + method + ":")))
                print("    %-60s %s" % (h[1:-1].replace("/", "."), ("%d 次" % n) if n else "0 次"))
            if len(cand) > 8:
                print("    …还有 %d 个" % (len(cand) - 8))
        else:
            print("  apk 里没有与之同名的类，检查包名是否拼错")
        return

    # ② 类在，但这个方法名一次都没被调用过 —— 把这个类上真实被调用的方法列出来。
    #    混淆名很容易记错一位（OooO0o / OooO0O0 / OooOO0o 都是不同方法），
    #    与其让人反复试，不如直接把名单给出来。
    d = desc(cls)
    if method:
        same = sorted({sg.split(":", 1)[1] for _x, sg in load(outdir)
                       if sg.startswith(d + "." + method + ":")})
        if same:
            print("  有同名方法但签名不同：" + ", ".join(same[:8]))
        rows = sorted(((n, sg) for n, sg in load(outdir) if sg.startswith(d + ".")), reverse=True)
        if rows:
            print("  这个方法没有被调用过。%s 上真实有调用的方法（%d 个）：" % (cls, len(rows)))
            for n, sg in rows[:14]:
                print("  %6d  %s" % (n, sg.split(".", 1)[1] if sg.startswith(d + ".") else sg))
            if len(rows) > 14:
                print("  …还有 %d 个" % (len(rows) - 14))
        else:
            print("  这个类整体没有任何方法被直接调用（可能是纯数据类或只被反射使用）")


def count(outdir, cls, method=None):
    d = desc(cls)
    pref = d + "." + method + ":" if method else d + "."
    hit = [(n, s) for n, s in load(outdir) if s.startswith(pref)]
    if not hit:
        print("0 次调用：%s%s" % (cls, ("." + method) if method else ""))
        suggest(outdir, cls, method)
        return 0
    for n, s in hit:
        print("%6d  %s" % (n, s))
    if len(hit) > 1:
        print("  合计 %d 次" % sum(n for n, _ in hit))
    return sum(n for n, _ in hit)


def zero(outdir, cls):
    """列出这个类里「一次都没被直接调用」的方法，配合 docstring 的注意事项人工判断。"""
    d = desc(cls)
    rows = [(n, s) for n, s in load(outdir) if s.startswith(d + ".")]
    seen = {}
    for n, s in rows:
        seen[s] = n
    print("%s：%d 个方法有直接调用记录" % (cls, len(seen)))
    return seen


def main(argv):
    if len(argv) < 3:
        print(__doc__)
        return 2
    cmd = argv[1]
    if cmd == "build":
        if len(argv) < 4:
            print(__doc__)
            return 2
        build(argv[2], argv[3], keep="--keep" in argv)
    elif cmd == "count":
        count(argv[2], argv[3], argv[4] if len(argv) > 4 else None)
    elif cmd == "zero":
        zero(argv[2], argv[3])
    else:
        print(__doc__)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
