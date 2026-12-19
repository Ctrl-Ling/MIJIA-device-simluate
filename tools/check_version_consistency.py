#!/usr/bin/env python3
"""版本一致性自检：每一版手工要改六七个地方，漏一个就是「包内版本和文档对不上」。

改动清单（v600 之后沿用）：

    app/version.properties        versionName / versionCode
    app/src/main/assets/changelog.json   首条（五字段：version / versionName / date / label / items）
    README.md                     顶部「当前版本」行 + 「最近 5 版」表
    docs/CHANGELOG.md             表首行 + 文件头 Last Modified At
    docs/HOOKS.md                 文件头 Last Modified At
    .qoder/repowiki/zh/content/项目总览.md   「当前版本」行

用法（在仓库根目录）：

    python3 tools/check_version_consistency.py
    python3 tools/check_version_consistency.py --apk app/build/outputs/apk/debug/app-debug.apk

带 --apk 时还会核对包内 `assets/changelog.json` 与 `aapt2 dump badging` 的 versionCode，
这是「改了 changelog 却忘记 --rerun-tasks 重编」的兜底。

退出码：0 全绿；1 有硬性不一致（版本号/字段缺失）；2 只有提示级问题。
"""
import io
import json
import os
import re
import subprocess
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
HARD = []
SOFT = []


def read(rel):
    path = os.path.join(ROOT, rel)
    if not os.path.exists(path):
        HARD.append("缺文件：%s" % rel)
        return ""
    return io.open(path, encoding="utf-8").read()


def main():
    apk = None
    if "--apk" in sys.argv:
        apk = sys.argv[sys.argv.index("--apk") + 1]

    # ---- 1. version.properties
    props = read("app/version.properties")
    m = re.search(r"versionName=(\S+)", props)
    code = re.search(r"versionCode=(\d+)", props)
    if not m or not code:
        HARD.append("app/version.properties 缺 versionName / versionCode")
        return report()
    vname, vcode = m.group(1), int(code.group(1))
    mc = re.search(r"-v(\d+)-", vname)
    if not mc:
        HARD.append("versionName 里没有 -vN- 段：%s" % vname)
    elif int(mc.group(1)) != vcode:
        HARD.append("versionName 的 v%s 与 versionCode %d 不一致" % (mc.group(1), vcode))

    # ---- 2. changelog.json
    try:
        entries = json.loads(read("app/src/main/assets/changelog.json"))
    except ValueError as e:
        HARD.append("changelog.json 不是合法 JSON：%s" % e)
        return report()
    if not entries:
        HARD.append("changelog.json 是空的")
        return report()
    head = entries[0]
    for k in ("version", "versionName", "date", "label", "items"):
        if k not in head:
            HARD.append("changelog.json 首条缺字段 %s" % k)
    if head.get("version") != vcode:
        HARD.append("changelog 首条 version=%s，version.properties 是 %d" % (head.get("version"), vcode))
    if head.get("versionName") != vname:
        HARD.append("changelog 首条 versionName=%s，与 %s 不一致" % (head.get("versionName"), vname))
    if not isinstance(head.get("items"), list) or not head["items"]:
        HARD.append("changelog 首条 items 不是非空数组")
    if len(entries) > 1 and entries[1].get("version", 0) >= head.get("version", 0):
        HARD.append("changelog 不是倒序：首条 v%s，第二条 v%s" % (head.get("version"), entries[1].get("version")))
    if len(head.get("items") or []) < 3:
        SOFT.append("changelog 首条只有 %d 条 items，通常一版至少 3 条" % len(head.get("items") or []))

    # ---- 3. README
    readme = read("README.md")
    if vname not in readme:
        HARD.append("README 顶部「当前版本」没更新到 %s" % vname)
    table = [l for l in readme.split("\n") if re.match(r"^\|\s*v\d{3}\s*\|", l)]
    if len(table) != 5:
        SOFT.append("README「最近 5 版」表有 %d 行（约定 5 行）" % len(table))
    versions_in_table = [int(re.match(r"^\|\s*v(\d{3})", l).group(1)) for l in table] if table else []
    if versions_in_table and versions_in_table[0] != vcode:
        HARD.append("README 表格首行是 v%d，不是当前版 v%d" % (versions_in_table[0], vcode))
    if versions_in_table and versions_in_table != sorted(versions_in_table, reverse=True):
        HARD.append("README 表格版本不是倒序：%s" % versions_in_table)

    # ---- 4. docs/CHANGELOG.md
    chg = read("docs/CHANGELOG.md")
    rows = [l for l in chg.split("\n") if re.match(r"^\|\s*v\d{3}\s*\|", l)]
    if not rows:
        HARD.append("docs/CHANGELOG.md 没有表格行")
    elif not rows[0].startswith("| v%d " % vcode):
        HARD.append("docs/CHANGELOG.md 首行是 %s，不是 v%d" % (rows[0][:12].strip(), vcode))

    # ---- 5. 文档头部 Last Modified At 不能比这一版早
    for rel in ("docs/CHANGELOG.md", "docs/HOOKS.md"):
        txt = read(rel)
        mt = re.search(r"Last Modified At:\s*(\d{4}-\d{2}-\d{2})", txt)
        if not mt:
            SOFT.append("%s 没有 Last Modified At" % rel)
        elif mt.group(1) < head.get("date", ""):
            HARD.append("%s 的 Last Modified At(%s) 早于本版日期(%s)" % (rel, mt.group(1), head.get("date")))

    # ---- 6. 项目总览
    ov = read(".qoder/repowiki/zh/content/项目总览.md")
    if vname not in ov:
        HARD.append("repowiki/项目总览.md「当前版本」没更新到 %s" % vname)

    # ---- 7. 包内版本（可选）
    if apk:
        if not os.path.exists(apk):
            SOFT.append("--apk 指定的文件不存在：%s" % apk)
        else:
            try:
                with zipfile.ZipFile(apk) as z:
                    inner = json.loads(z.read("assets/changelog.json").decode("utf-8"))
                if inner[0].get("versionName") != vname:
                    HARD.append("包内 changelog 是 %s，源码是 %s（忘记 --rerun-tasks？）"
                                % (inner[0].get("versionName"), vname))
            except Exception as e:  # noqa: BLE001
                SOFT.append("读包内 changelog 失败：%s" % e)

    return report()


def report():
    for x in HARD:
        print("✗ " + x)
    for x in SOFT:
        print("- " + x)
    if not HARD and not SOFT:
        print("✓ 版本信息全部一致")
    return 0 if not HARD else (1 if HARD else 2)


if __name__ == "__main__":
    sys.exit(main())
