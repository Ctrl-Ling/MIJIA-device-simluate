#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""入口审计：把一个界面上的「点击入口」和它真正要做的事对上号，找出重复入口。

## 为什么有这个脚本

用户反复提「各界面按钮太多、入口重复」。v637 已经收了一批（语音页三颗导出/导入/回退收进「更多」页），
但「还有没有重复」这种问题靠肉眼翻 4000 行的 `MainActivity` 不现实，也容易漏。
这个脚本只做一件事：**把每个 `setOnClickListener` 认出来，再看它第一句真正干活的话是什么**，
同一件事挂在两个以上入口上的，全列出来。

## 口径（很粗，只看源码文本，不做 AST）

1. 入口 = 六种注册面（第 51 轮补列表项/勾选，第 52 轮补下拉）：`.setOnClickListener`（点击）、
   `.setOnLongClickListener`（长按）、`.setOnItemClickListener`（列表项）、`.setOnItemLongClickListener`（列表项长按）、
   `.setOnCheckedChangeListener`（勾选/开关）、`.setOnItemSelectedListener`（下拉选中，Spinner）。
   输出里「点击 / 长按 / 列表项 / 列表项长按 / 勾选 / 下拉」分行标出。
   `setOnCheckedChangeListener(null)` 是复用 holder 前解绑，不是入口，直接跳过。holder 的名字**回头看**，因为 holder 不一定是个标识符：
   - `b.pageMore.rowExportConfig.setOnClickListener` → `rowExportConfig`（取最后一段）；
   - `view.findViewById(R.id.about_close).setOnClickListener` → `about_close`（前缀以 `)` 结尾时取最近的 `R.id.xxx`）；
   - `dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener` → `BUTTON_POSITIVE`，
     `i.getRoot()` → `getRoot`（没有 `R.id` 就退化成最后一个标识符）。
2. 动作 = 处理体里的「干活」标记，按出现位置排，去重保序，取最早的一个：
   - `startActivity(new Intent(this, Xxx.class))` → `打开 Xxx`
   - `Xxx.show(` / `Xxx.open(` → `Xxx.show`
   - `arr[i].run(` → `arr.run`（`chips` 点完重渲染就是这种）
   - `Xxx.yyy(` → `Xxx.yyy`
   - `yyy(`（本类方法）→ `类名.yyy`（带类名：不同界面的同名方法不是同一个入口，
     `MainActivity.showRowMenu` 与 `DeviceLibraryPage.showRowMenu` 曾因此误并一组）
   - `Ui.list(this, "标题"` → `Ui.list:标题`（接收者是 `this|act|ctx|getActivity()` 都认；
     只认 `this` 时 `Ui.confirm(act, "写回这台设备？"…)` 会掉成光秃秃的 `Ui.confirm`，跟别的确认框混一组）
   - `Ui.redactChoice(this, "标题"` → `Ui.redactChoice:标题`
3. 噪声（不算动作，往后找）：`Toasts.show`；`setText/getText/setVisibility/setEnabled/setChecked/setTextColor/`
   `setImageResource/setAlpha/setSelected/setTag/addView/removeAllViews/invalidate/requestFocus/setClickable`；
   `isChecked`（条件不是动作）；`startActivity`（目标交给「打开 Xxx」那条）。
4. 只把**同一动作**出现在 **≥2 个不同入口 id** 上记成「重复」。
5. **重复组里会打「↳ 后续动作」**：只取第一个动作会把「保存 + 触发同步」这种复合按钮报成
   跟「保存」重复（`HaSettingsSheet.btnSync` 与 `settings_save` 都调 `applyFields`，
   但前者后面还有 `saveQuiet.run` / `requestHaSync` / `refresh.run`）。看到 ↳ 就是复合按钮，不算重复入口。
6. **两种交互方式做同一件事会单列**：`== 同一个动作，两种交互方式都能到 ==` 一节。
   这种「一件事两个入口」是用户抱怨重复的典型形态：首页行长按与 `deviceMore` 都进 `showRowMenu`（两个手势），
   属性行布尔项用 `Switch`、枚举项用 `Spinner`，但最终都走 `commit.onCommit`（两种控件一种写入口）。
7. **本地接收者带「类.所属方法」**：`dlg.dismiss()` 这种接收者是小写标识符的是本地变量，
   4 个界面类的方法里都有个 `dlg`，不带限定就会被并成「5 个入口共用 dlg.dismiss」的假重复。
   加上「类.方法」前缀（`AboutSheet.show.dlg.dismiss`）后分开。
8. **取值/边界判断不算动作**：`if (pos >= list.size()) return;`、`Entity hit = list.get(pos);`、
   `getString(R.string.x)`、`findViewById(R.id.x)` 都是读，进 `NOISE_METHOD`。
9. **动态拼的按钮照样认得出**：`Button debug = button("实时调试"); debug.setOnClickListener(…)`
   一样有 `.setOnClickListener`，入口 id 就是变量名（`run` / `debug` / `dumpBtn`）。
   2026-12-20 第 48 轮曾在这里写「动态 addView 操作栏看不见」——**那是错的**，第 49 轮实测推翻。
   真正认不出的是「处理体里只有外观/状态操作」的入口（`undoClose` 只 `setVisibility`、搜索框 `clear` 只
   `setText("")`、语音页折叠头 `head` 只切换可见性），这类按口径本来就该报「无动作」，不是漏判。

## 用法

    python3 tools/mijia_entry_audit.py                # 全部 ui/*.java
    python3 tools/mijia_entry_audit.py MainActivity   # 只扫一个文件
    python3 tools/mijia_entry_audit.py --verbose      # 连「一个入口独占一个动作」也打出来

2026-12-20 夜检第 48 轮新增；第 49 轮改口径（holder 回看 `R.id`、`arr[i].method()` 算动作、
噪声补 `isChecked`/`setTextColor`、重复组打「后续动作」区分复合按钮，并撤回第 48 轮「动态按钮看不见」的错误结论）；
第 50 轮补 `setOnLongClickListener`（6 处）、本类动作带类名、`Ui.*` 接收者放宽到 `act|ctx|getActivity()`；
第 51 轮补 `setOnItemClickListener` / `setOnItemLongClickListener` / `setOnCheckedChangeListener`（9 处）、
跳过 `setOnCheckedChangeListener(null)` 解绑、取值噪声（`size/get/getString/findViewById` 等）、
本地接收者加「类.所属方法」前缀；第 52 轮补 `setOnItemSelectedListener`（Spinner 下拉选中，8 处有效 + 1 处 `(null)` 解绑）。
纯只读分析脚本，不参与构建、不影响版本号。
"""

from __future__ import print_function

import io
import os
import re
import sys
from collections import OrderedDict

UI_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                      "app", "src", "main", "java", "com", "mijia", "devicesim", "ui")

# 只认「.setOnClickListener(」这个位置，holder 名字回头看 —— 因为 holder 不一定是标识符，
# 常见写法是 `view.findViewById(R.id.xxx).setOnClickListener(…)`、`dlg.getButton(…).setOnClickListener(…)`。
CLICK_CALL = re.compile(r"\.set(OnClickListener|OnLongClickListener|"
                        r"OnItemClickListener|OnItemLongClickListener|"
                        r"OnCheckedChangeListener|OnItemSelectedListener)\s*\(")
# 处理体开头：`v ->` / `(v) ->` / `this::method`
CLICK_REF = re.compile(r"\s*\(?\s*(?:[A-Za-z_]\w*\s*\)?\s*->|this\s*::\s*([A-Za-z_]\w*))")
RID = re.compile(r"R\.id\.([A-Za-z_]\w*)")
TAIL_ID = re.compile(r"([A-Za-z_]\w*)\s*$")
INTENT = re.compile(r"new\s+Intent\s*\(\s*[^,]+,\s*([A-Za-z_]\w*)\.class")
STATIC_OPEN = re.compile(r"\b([A-Z]\w*)\.(show|open|openFor|launch)\s*\(")
QUAL_CALL = re.compile(r"\b([A-Za-z_]\w*\.[A-Za-z_]\w*)\s*\(")
LOCAL_CALL = re.compile(r"(?<![\w.])([a-z][A-Za-z_]\w*)\s*\(")
# `render[0].run()` 这种「数组/列表取一个再调」也当动作（`chips` 点击后重渲染就是这种写法）
ARRAY_CALL = re.compile(r"\b([A-Za-z_]\w*)\s*\[[^\]]{0,24}\]\s*\.\s*([A-Za-z_]\w*)\s*\(")
# 接收者可能是 `this` / `act` / `ctx` / `getActivity()` —— 只认 `this` 时 `Ui.confirm(act, "写回这台设备？"…)`
# 会掉到 QUAL_CALL 变成光秃秃的 `Ui.confirm`，跟别的确认框混成一组。
UI_LIST = re.compile(
    r"Ui\.(list|redactChoice|confirm)\s*\(\s*(?:this|act|ctx|getActivity\(\))\s*,\s*\"([^\"]{0,30})")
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
    "isChecked",       # `if (sw.isChecked())` 是条件，不是这个入口要做的事
    "setTextColor",    # 只改颜色，属于外观
    # 列表项/勾选处理体里最常见的「读一下」：`if (position >= k.shown.size()) return;`
    # 和 `HaEntity hit = k.shown.get(position);` 是取值与边界判断，不是入口要做的事。
    # 不排除的话 3 处 item click 会以 `shown.size` 冒充同一个动作（假重复组）。
    "size", "isEmpty", "get", "indexOf", "contains", "length",
    "getCount", "getItem", "getItemId", "getPosition",
    "findViewById", "getRoot",
    "getString",       # `Toasts.show(this, getString(R.string.x))` 里的取字符串，不是动作
    "startActivity",   # 具体目标由「打开 XxxActivity」那条接管
}


def handler_span(text, pos):
    """返回 `holder.setOnClickListener( … )` 这一整个调用的结尾下标。

    `pos` 是 `.setOnClickListener` 的起点。按括号配对，不按花括号 —— 表达式 lambda
    （`v -> doIt()`）没有花括号，只按花括号截会一路吃到下一段代码，把别人的动作记到本入口头上。
    """
    open_idx = text.find("(", pos)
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


def entry_id(prefix):
    """从 `.setOnClickListener` 之前那段源码里猜这个入口叫什么。

    - holder 是标识符（`btnSave`、`b.pageMore.rowExportConfig`）→ 取最后一段，与旧口径一致；
    - holder 是调用表达式（前缀以 `)` 结尾）→ 取最近的 `R.id.xxx`（`findViewById(R.id.about_close)`
      → `about_close`）；没有 `R.id` 时退化成最后一个标识符
      （`dlg.getButton(AlertDialog.BUTTON_POSITIVE)` → `BUTTON_POSITIVE`、`i.getRoot()` → `getRoot`）。
    """
    tail = prefix.rstrip()
    if tail.endswith(")"):
        near = RID.findall(tail[-240:])
        if near:
            return near[-1]
        while tail and tail[-1] in ")(":
            tail = tail[:-1].rstrip()
    m = TAIL_ID.search(tail)
    return m.group(1) if m else "?"


METHOD_DEF = re.compile(
    r"(?m)^    (?:@\w+\s*)?(?:public|private|protected)\s+"
    r"(?:static\s+|final\s+|synchronized\s+)*[\w<>\[\],.\s]*?\b(\w+)\s*\(")


def enclosing_method(text, pos):
    """`pos` 落在这个文件的哪个方法里。

    本地变量会重名：4 个界面类各自的方法里都有一个 `dlg`，`dlg.dismiss()` 于是被并成
    「5 个入口共用 dlg.dismiss」的假重复。带上「类.方法.接收者.方法」就分开了。
    """
    name = ""
    for m in METHOD_DEF.finditer(text, 0, pos):
        if m.group(1) not in ("if", "for", "while", "switch"):
            name = m.group(1)
    return name


def action_seq(body, cls="", scope=""):
    """处理体里所有「真干活」标记，按出现位置排序（同名去重，保序）。

    `first_action` 只取第一个；但这种取法会把「保存 + 触发同步」这类复合按钮
    报成跟「保存」重复（例：HaSettingsSheet 的 `btnSync` 与 `settings_save` 共用
    `applyFields`）。所以重复组里额外把每个入口的**后续动作**打出来，
    是同一个动作还是只共用第一步，一眼能分。
    """
    cands = []
    for m in INTENT.finditer(body):
        cands.append((m.start(), "打开 %s" % m.group(1)))
    for m in UI_LIST.finditer(body):
        cands.append((m.start(), "Ui.%s:%s" % (m.group(1), m.group(2))))
    for m in STATIC_OPEN.finditer(body):
        if m.group(1) in ("Toasts",):
            continue
        cands.append((m.start(), "%s.%s" % (m.group(1), m.group(2))))
    for m in ARRAY_CALL.finditer(body):
        cands.append((m.start(), "%s.%s" % (m.group(1), m.group(2))))
    for m in QUAL_CALL.finditer(body):
        act = m.group(1)
        # `new AdapterView.OnItemSelectedListener() {…}` 是构造匿名类，不是调用
        if body[:m.start()].endswith("new "):
            continue
        if act in NOISE_QUAL or act.split(".")[-1] in NOISE_METHOD:
            continue
        # 接收者是小写标识符（`dlg`/`lv`/`saveQuiet`）说明是本地变量，不是类；
        # 本地变量跨方法会重名，补上「类.所属方法」才不会被当成同一个动作。
        if act[0].islower() and scope and scope != cls:
            act = "%s.%s.%s" % (cls, scope, act) if cls else "%s.%s" % (scope, act)
        cands.append((m.start(), act))
    for m in LOCAL_CALL.finditer(body):
        name = m.group(1)
        if name in SKIP_LOCAL or name in NOISE_METHOD:
            continue
        # `public void onItemSelected(...)` 是匿名类里重写方法**声明**，不是调用
        if re.search(r"\bvoid\s+$", body[:m.start()]):
            continue
        # 本类方法带上类名：不同界面的同名方法（`showRowMenu`）不是同一个入口，
        # 不带类名会把「首页行更多按钮」和「设备库型号行长按」误并成一组。
        cands.append((m.start(), "%s.%s" % (cls, name) if cls else name))
    cands.sort(key=lambda x: x[0])
    seq = []
    for _, act in cands:
        if act not in seq:
            seq.append(act)
    return seq


def first_action(body, cls=""):
    """最早的一个「真干活」标记；提示类 / 摆样子类的调用跳过。没有就 None。"""
    seq = action_seq(body, cls)
    return seq[0] if seq else None


KIND = {
    "OnClickListener": "点击",
    "OnLongClickListener": "长按",
    "OnItemClickListener": "列表项",
    "OnItemLongClickListener": "列表项长按",
    "OnCheckedChangeListener": "勾选",
    "OnItemSelectedListener": "下拉",
}


def scan_file(path):
    text = io.open(path, encoding="utf-8", errors="replace").read()
    cls = os.path.basename(path)[:-5]   # 每个 ui 源文件名 = 其中的主类名
    out = []
    for m in CLICK_CALL.finditer(text):
        holder = entry_id(text[:m.start()])
        scope = enclosing_method(text, m.start())
        end = handler_span(text, m.start())
        if end is None:
            continue
        body = text[m.end() - 1:end]
        # `setOnCheckedChangeListener(null)` 是解绑（复用 holder 先清监听），不是入口
        if body.lstrip().startswith("null"):
            continue
        ref = CLICK_REF.match(body)
        if ref and ref.group(1):
            seq = [ref.group(1)]
        else:
            seq = action_seq(body, cls, scope)
        if seq:
            kind = KIND.get(m.group(1), "点击")
            out.append((holder, seq[0], seq, os.path.basename(path), kind))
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
        for holder, action, seq, fname, kind in scan_file(f):
            groups.setdefault(action, []).append((holder, kind, fname, seq))

    dup = OrderedDict((k, v) for k, v in groups.items() if len({(h, kd) for h, kd, _, _ in v}) >= 2)
    cross = OrderedDict(
        (k, v) for k, v in dup.items() if len({kd for _, kd, _, _ in v}) >= 2
    )
    print("扫了 %d 个 ui 源文件，认出 %d 个交互入口、%d 种动作"
          % (len(files), sum(len(v) for v in groups.values()), len(groups)))
    print()
    if dup:
        print("== 同一动作挂在多个入口上（%d 组，含长按）==" % len(dup))
        for action, hits in sorted(dup.items(), key=lambda kv: -len(kv[1])):
            print("  %s    ← %d 个入口" % (action, len(hits)))
            for holder, kind, fname, seq in hits:
                print("      %-24s %-4s %s" % (holder, kind, fname))
                if len(seq) > 1:
                    print("      %-24s        ↳ 后续: %s" % ("", ", ".join(seq[1:4])))
    else:
        print("== 没有 setOnClickListener 形式的重复入口 ==")
    if cross:
        print()
        print("== 同一个动作，两种交互方式都能到（%d 组）==" % len(cross))
        for action, hits in sorted(cross.items(), key=lambda kv: -len(kv[1])):
            print("  %s" % action)
            for holder, kind, fname, seq in hits:
                print("      %-24s %-4s %s" % (holder, kind, fname))
    if verbose:
        print()
        print("== 全部入口 ==")
        for action, hits in sorted(groups.items()):
            for holder, kind, fname, seq in hits:
                more = ("  +%d" % (len(seq) - 1)) if len(seq) > 1 else ""
                print("  %-24s %-4s %-32s %s%s" % (holder, kind, action, fname, more))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
