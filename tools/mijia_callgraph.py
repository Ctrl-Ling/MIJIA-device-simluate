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
判断办法：看它有没有 create()/invoke()（有 = SuspendLambda，会被直接调；
没有 = ContinuationImpl，走 resumeWith），或者直接看父类对应方法有没有调用。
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


def count(outdir, cls, method=None):
    d = desc(cls)
    pref = d + "." + method + ":" if method else d + "."
    hit = [(n, s) for n, s in load(outdir) if s.startswith(pref)]
    if not hit:
        print("0 次调用：%s%s" % (cls, ("." + method) if method else ""))
        return 0
    for n, s in hit:
        print("%6d  %s" % (n, s))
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
