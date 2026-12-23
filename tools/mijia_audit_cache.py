#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""夜间自查用的离线审计缓存：把 `mijia_offline_audit.py` 的产出放到不会被清的地方。

## 为什么有这个脚本

`/tmp` 在云端 vm 上会被不定期清空（实测夜检每轮之间都清）。`mijia_offline_audit.py` 拆一版
240MB/280MB 的 apk 要几分钟，一轮自检如果每次都重建，纯等待就吃掉大半时间。

这个脚本把审计目录放进 `$HOME/.cache/mijia-audit/aud<ver>/`（跨 /tmp 清空存活），
再在 `/tmp` 下建**软链接** `/tmp/aud<ver>` 指过去。只存一份数据，符号链接随 /tmp 一起消失也无所谓，
下次 `ensure` 会重建链接，不重跑审计。

## 用法

    python3 tools/mijia_audit_cache.py ensure 601
    python3 tools/mijia_audit_cache.py ensure 623
    python3 tools/mijia_audit_cache.py status
    python3 tools/mijia_audit_cache.py clean        # 删缓存（换 apk 时手动用）

`ensure <ver>` 会自动找 `hookapk/` 下唯一匹配 `mijia-*-<ver>.apk` 的文件。

## 缓存键（stamp）

`.stamp` 里存「apk 绝对路径 + 文件大小 + mtime」。三者任一变化就判定缓存过期，删掉缓存重建。
只比路径不比内容摘要：夜检期间 apk 不会原地改，够用且省几秒。

## 口径（与既有工具的关系，别混）

- 审计产物（`calls.tsv` / `cg/` / `dex/` / `index.tsv`）仍然只由 `mijia_offline_audit.py` 生成，
  本脚本不解析、不改写、不补挂点，只负责「放哪儿 / 要不要重建」。
- `index.tsv` 第 2 列仍是 static 标志位，**不是**入边数；判死活只看 `calls.tsv`。
- 软链接指向的目录里文件布局与直接跑 `--workdir /tmp/aud601` 完全一致，
  所以 `mijia_online_readers.py --calls /tmp/aud601/calls.tsv` 这类命令不用改。

2026-12-20 半夜检第 47 轮新增。纯工具脚本，不影响版本号。
"""

from __future__ import print_function

import os
import shutil
import subprocess
import sys

ROOT = os.path.join(os.path.expanduser("~"), ".cache", "mijia-audit")
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HOOKAPK = os.path.join(REPO, "hookapk")


def _apk_path(ver):
    cands = sorted(
        os.path.join(HOOKAPK, n)
        for n in os.listdir(HOOKAPK)
        if n.startswith("mijia-") and n.endswith(".%s.apk" % ver)
    )
    if len(cands) != 1:
        raise SystemExit("hookapk 下匹配 mijia-*.%s.apk 的文件数量 = %d，无法确定唯一 apk" % (ver, len(cands)))
    return cands[0]


def _stamp(apk):
    st = os.stat(apk)
    return "%s\t%d\t%d\n" % (os.path.abspath(apk), st.st_size, int(st.st_mtime))


def _cache_dir(ver):
    return os.path.join(ROOT, "aud%s" % ver)


def _link(ver):
    dst = "/tmp/aud%s" % ver
    target = _cache_dir(ver)
    if os.path.islink(dst):
        if os.readlink(dst) == target:
            return "ok"
        os.unlink(dst)
    elif os.path.isdir(dst):
        # 老式真实目录：先搬进缓存（省一次重建），再建链接
        if not os.path.exists(os.path.join(target, "calls.tsv")):
            os.makedirs(ROOT, exist_ok=True)
            if os.path.exists(target):
                shutil.rmtree(target)
            shutil.move(dst, target)
            return "moved"
        shutil.rmtree(dst)
    elif os.path.exists(dst):
        os.unlink(dst)
    os.makedirs(ROOT, exist_ok=True)
    os.symlink(target, dst)
    return "linked"


def cmd_ensure(ver):
    apk = _apk_path(ver)
    cdir = _cache_dir(ver)
    want = _stamp(apk)
    stamp_path = os.path.join(cdir, ".stamp")
    have = None
    if os.path.exists(stamp_path):
        with open(stamp_path) as f:
            have = f.read()
    fresh = (
        have == want
        and os.path.exists(os.path.join(cdir, "calls.tsv"))
        and os.path.exists(os.path.join(cdir, "index.tsv"))
    )
    if fresh:
        how = _link(ver)
        print("[缓存命中] aud%s  (%s)" % (ver, how))
    else:
        if os.path.isdir(cdir):
            shutil.rmtree(cdir)
        os.makedirs(ROOT, exist_ok=True)
        cmd = [
            sys.executable,
            os.path.join(REPO, "tools", "mijia_offline_audit.py"),
            apk,
            "--workdir",
            cdir,
        ]
        print("[重建] %s" % " ".join(cmd))
        rc = subprocess.call(cmd, cwd=REPO)
        if rc != 0:
            raise SystemExit("离线审计失败 rc=%d" % rc)
        with open(stamp_path, "w") as f:
            f.write(want)
        how = _link(ver)
        print("[已重建并缓存] aud%s  (%s)" % (ver, how))
    print("  · /tmp/aud%s -> %s" % (ver, cdir))
    print("  · calls.tsv: %s" % os.path.join("/tmp/aud%s" % ver, "calls.tsv"))


def cmd_status():
    if not os.path.isdir(ROOT):
        print("缓存根不存在：%s" % ROOT)
        return
    for name in sorted(os.listdir(ROOT)):
        path = os.path.join(ROOT, name)
        if not os.path.isdir(path):
            continue
        stamp = os.path.join(path, ".stamp")
        info = "(无 stamp)"
        if os.path.exists(stamp):
            with open(stamp) as f:
                parts = f.read().strip().split("\t")
            info = "%s  %s B" % (os.path.basename(parts[0]), parts[1] if len(parts) > 1 else "?")
        size = 0
        for base, _dirs, files in os.walk(path):
            for fn in files:
                try:
                    size += os.path.getsize(os.path.join(base, fn))
                except OSError:
                    pass
        print("%s\t%.0f MB\t%s" % (name, size / 1048576.0, info))


def cmd_clean():
    if os.path.isdir(ROOT):
        shutil.rmtree(ROOT)
        print("已删缓存根 %s" % ROOT)
    else:
        print("缓存根本来就不存在")


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    cmd = argv[1]
    if cmd == "ensure" and len(argv) >= 3:
        cmd_ensure(argv[2])
    elif cmd == "status":
        cmd_status()
    elif cmd == "clean":
        cmd_clean()
    else:
        print(__doc__)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
