#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""入口审计：把一个界面上的「点击入口」和它真正要做的事对上号，找出重复入口。

## 为什么有这个脚本

用户反复提「各界面按钮太多、入口重复」。v637 已经收了一批（语音页三颗导出/导入/回退收进「更多」页），
但「还有没有重复」这种问题靠肉眼翻 4000 行的 `MainActivity` 不现实，也容易漏。
这个脚本只做一件事：**把每个 `setOnClickListener` 认出来，再看它第一句真正干活的话是什么**，
同一件事挂在两个以上入口上的，全列出来。

## 口径（很粗，只看源码文本，不做 AST）

1. 入口 = `xxx.setOnClickListener(v -> …)` 或 `xxx.setOnClickListener(this::method)`；
   `xxx` 最后一段当作入口 id（`b.pageMore.rowExportConfig` → `rowExportConfig`）。
2. 动作 = 处理体里**第一个**能认出来的「干活」标记，按优先级：
   - `startActivity(new Intent(this, Xxx.class))` → `打开 Xxx`
   - `Xxx.show(` / `Xxx.open(` → `Xxx.show`
   - `Xxx.yyy(` → `Xxx.yyy`
   - `yyy(`（本类方法）→ `yyy`
   - `Ui.list(this, "标题"` → `Ui.list:标题`
   - `Ui.redactChoice(this, "标题"` → `Ui.redactChoice:标题`
3. 只把**同一动作**出现在 **≥2 个不同入口 id** 上记成「重复」。
4. 只扫 `addActionBar`/动态 new Button 那类手工拼的按钮**不认**（脚本认不出它们的 id），
   所以本脚本报「没有重复」只能说「没有 setOnClickListener 形式的重复」，不代表绝对没有重复入口。
   手工按钮那部分靠人肉看 + 文档里的清单。

## 用法

    python3 tools/mijia_entry_audit.py                # 全部 ui/*.java
    python3 tools/mijia_entry_audit.py MainActivity   # 只扫一个文件
    python3 tools/mijia_entry_audit.py --verbose      # 连「一个入口独占一个动作」也打出来

2026-12-20 夜检第 48 轮新增。纯只读分析脚本，不参与构建、不影响版本号。
"""

from __future__ import print_function

import io
import os
import re
import sys
from collections import OrderedDict

UI_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                      "app", "src", "main", "java", "com", "mijia", "devicesim", "ui")

CLICK = re.compile(r"([A-Za-z_][\w.]*)\.setOnClickListener\s*\(\s*(?:[A-Za-z_]\w*\s*->|this\s*::\s*([A-Za-z_]\w*))")
INTENT = re.compile(r"new\s+Intent\s*\(\s*[^,]+,\s*([A-Za-z_]\w*)\.class")
STATIC_OPEN = re.compile(r"\b([A-Z]\w*)\.(show|open|openFor|launch)\s*\(")
QUAL_CALL = re.compile(r"\b([A-Za-z_]\w*\.[A-Za-z_]\w*)\s*\(")
LOCAL_CALL = re.compile(r"(?<![\w.])([a-z][A-Za-z_]\w*)\s*\(")
UI_LIST = re.compile(r"Ui\.(list|redactChoice|confirm)\s*\(\s*this\s*,\s*\"([^\"]{0,30})")
SKIP_LOCAL = {
    "if", "for", "while", "switch", "return", "new", "else", "try", "catch", "synchronized",
    "get", "set", "show", "run", "post", "equals", "valueOf", "size", "toString",
}

# 这些调用在任何按钮里都只是「提示 / 摆样子」，不是这个入口真正要做的事。
# 首句就是它们的入口，要往后找真正的动作，否则 Toasts.show 会被算成 8 个入口共用的动作。
NOISE_QUAL = {
    "Toasts.show", "Toasts.showLong",
}
NOISE_METHOD = {
    "setVisibility", "setText", "getText", "setEnabled", "setChecked", "setAlpha",
    "setImageResource", "setSelected", "addView", "requestFocus", "setClickable",
    "removeAllViews", "invalidate", "setTag",
    "startActivity",   # 具体目标由「打开 XxxActivity」那条接管
}


def handler_span(text, click_match):
    """返回 `holder.setOnClickListener( … )` 这一整个调用的结尾下标。

    按括号配对，不按花括号 —— 表达式 lambda（`v -> doIt()`）没有花括号，
    只按花括号截会一路吃到下一段代码，把别人的动作记到本入口头上。
    """
    open_idx = text.find("(", click_match.start())
    if open_idx < 0:
        return None
    depth = 0
    in_str = False
    esc = False
    for i in range(open_idx, len(text)):
        ch = text[i]
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
            continue
        if ch == '"':
            in_str = True
        elif ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return i
    return None


def entry_id(expr):
    tail = expr.split(".")[-1]
    return tail


def first_action(body):
    """从处理体里取最早的一个「真干活」标记；提示类 / 摆样子类的调用跳过。"""
    cands = []
    for m in INTENT.finditer(body):
        cands.append((m.start(), "打开 %s" % m.group(1)))
    for m in UI_LIST.finditer(body):
        cands.append((m.start(), "Ui.%s:%s" % (m.group(1), m.group(2))))
    for m in STATIC_OPEN.finditer(body):
        if m.group(1) in ("Toasts",):
            continue
        cands.append((m.start(), "%s.%s" % (m.group(1), m.group(2))))
    for m in QUAL_CALL.finditer(body):
        act = m.group(1)
        if act in NOISE_QUAL or act.split(".")[-1] in NOISE_METHOD:
            continue
        cands.append((m.start(), act))
    for m in LOCAL_CALL.finditer(body):
        name = m.group(1)
        if name in SKIP_LOCAL or name in NOISE_METHOD:
            continue
        cands.append((m.start(), name))
    if not cands:
        return None
    cands.sort(key=lambda x: x[0])
    return cands[0][1]


def scan_file(path):
    text = io.open(path, encoding="utf-8", errors="replace").read()
    out = []
    for m in CLICK.finditer(text):
        holder = entry_id(m.group(1))
        ref = m.group(2)
        end = handler_span(text, m)
        if end is None:
            continue
        body = text[m.end():end]
        action = ref if ref else first_action(body)
        if action:
            out.append((holder, action, os.path.basename(path)))
    return out


def main(argv):
    verbose = "--verbose" in argv
    only = [a for a in argv[1:] if not a.startswith("-")]
    files = sorted(
        os.path.join(UI_DIR, n) for n in os.listdir(UI_DIR) if n.endswith(".java")
    )
    if only:
        files = [f for f in files if any(o in os.path.basename(f) for o in only)]

    groups = OrderedDict()
    for f in files:
        for holder, action, fname in scan_file(f):
            groups.setdefault(action, []).append((holder, fname))

    dup = OrderedDict((k, v) for k, v in groups.items() if len({h for h, _ in v}) >= 2)
    print("扫了 %d 个 ui 源文件，认出 %d 个 setOnClickListener 入口、%d 种动作"
          % (len(files), sum(len(v) for v in groups.values()), len(groups)))
    print()
    if dup:
        print("== 同一动作挂在多个入口上（%d 组）==" % len(dup))
        for action, hits in sorted(dup.items(), key=lambda kv: -len(kv[1])):
            print("  %s    ← %d 个入口" % (action, len(hits)))
            for holder, fname in hits:
                print("      %-28s %s" % (holder, fname))
    else:
        print("== 没有 setOnClickListener 形式的重复入口 ==")
    if verbose:
        print()
        print("== 全部入口 ==")
        for action, hits in sorted(groups.items()):
            for holder, fname in hits:
                print("  %-28s %-32s %s" % (holder, action, fname))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
