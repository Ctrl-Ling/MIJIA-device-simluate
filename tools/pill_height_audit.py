#!/usr/bin/env python3
"""药丸按钮高度盘点：谁 40dp、谁 44dp、谁 wrap_content。

为什么需要它
------------
v638–v640 连续三轮都在改「按钮高度不齐」：先是顶部两颗 44dp 和状态卡的
「一键补齐缺失口令」40dp 对不上，接着「测试匹配 / 编辑默认指令 / 编辑别名」
因为是 wrap_content、落回 Ui.pillButton 的 44dp 最小高，又比 40dp 高一截。
这类问题编译能过、单测也测不到，只能靠人拿真机截图一行行比。

口径（故意写得窄，避免误报）
----------------------------
1. 只认 `Button x = button("标签")` 这种工厂调用，标签直接当报告里的名字。
2. 在该行之后 40 行窗口内找**最后一次** `x.setLayoutParams(<param>)` / `x.addView` 前的
   `new LinearLayout.LayoutParams(A, B)`，取 B 作为高度；找不到就记 `继承最小值`。
3. 高度分三档：
   - `40dp`  —— v639 起的页面级标准（Ui.dp(host, 40)）；
   - `44dp / H_CONTROL` —— Ui.pillButton 的最小高，历史上是页面按钮默认值；
   - `wrap_content` —— 会落回 44dp，视觉上跟写死 44dp 一样，但排查时看不出来。
4. 只报告，不判定对错：同一页里 44dp 可能是对话框按钮、32dp 可能是行内 chip，
   要人来 결정。工具的价值是把「一页里有几种高度」摊开。

用法
----
    python3 tools/pill_height_audit.py            # 全仓 ui/ 目录
    python3 tools/pill_height_audit.py --dir app/src/main/java/com/mijia/devicesim/ui

输出：每个文件一段，按行号排序，末行给出「按高度分组」的统计。
"""

import argparse
import os
import re
from collections import Counter, defaultdict

BTN_RE = re.compile(r'(?:final\s+)?Button\s+(\w+)\s*=\s*button\("([^"]*)"\)')
LP_HEAD = 'new LinearLayout.LayoutParams('


def split_args(text: str, start: int):
    """从 LP_HEAD 之后的第一个括号起做深度计数，返回 (两个参数, 结束位置)。"""
    depth, i = 1, start
    while i < len(text) and depth:
        if text[i] == '(':
            depth += 1
        elif text[i] == ')':
            depth -= 1
        i += 1
    inner = text[start:i - 1]
    # 顶层逗号切分
    depth, cut = 0, None
    for k, ch in enumerate(inner):
        if ch == '(':
            depth += 1
        elif ch == ')':
            depth -= 1
        elif ch == ',' and depth == 0:
            cut = k
            break
    if cut is None:
        return None, None, i
    return inner[:cut].strip(), inner[cut + 1:].strip(), i


def find_lp_before(text: str):
    """返回 text 里最后一个 LayoutParams 的两个参数。"""
    pos = text.rfind(LP_HEAD)
    if pos < 0:
        return None
    w, h, _ = split_args(text, pos + len(LP_HEAD))
    return (w, h) if h is not None else None


def norm_height(expr: str) -> str:
    e = expr.strip()
    if 'WRAP_CONTENT' in e:
        return 'wrap_content'
    m = re.search(r'dp\(\s*(?:host|this|ctx)\s*,\s*(\d+)\s*\)', e)
    if m:
        return f'{m.group(1)}dp'
    if 'H_CONTROL' in e:
        return 'H_CONTROL(44dp)'
    if 'MATCH_PARENT' in e:
        return 'MATCH_PARENT'
    return e


def audit_file(path: str):
    lines = open(path, encoding='utf-8').read().split('\n')
    rows = []
    for i, line in enumerate(lines):
        m = BTN_RE.search(line)
        if not m:
            continue
        var, label = m.group(1), m.group(2)
        window = '\n'.join(lines[i:i + 60])
        # 三种挂法都算：自己 setLayoutParams / 自己 addView(var, lp) / 父容器 addView(var, lp)
        anchors = []
        for mm in re.finditer(rf'\b{re.escape(var)}\s*\.(?:setLayoutParams|setMinimumHeight)\s*\(', window):
            anchors.append(mm.start())
        for mm in re.finditer(rf'\b\w+\s*\.addView\(\s*{re.escape(var)}\b[^;]*?\)\s*;', window, re.S):
            anchors.append(mm.end())
        if not anchors:
            rows.append((i + 1, var, label, '未设(继承 44dp 最小高)'))
            continue
        head = window[:max(anchors)]
        lp = find_lp_before(head)
        if lp is None:
            mm = re.search(rf'\b{re.escape(var)}\s*\.setMinimumHeight\(\s*([^)]+)\)', window)
            if mm:
                rows.append((i + 1, var, label, norm_height(mm.group(1))))
            elif re.search(r'=\s*weight\(', head):
                # Ui.weight()/本类 weight() 助手只给宽高比，高度仍是 WRAP_CONTENT → 44dp
                rows.append((i + 1, var, label, 'weight()助手(高度 wrap→44dp)'))
            else:
                rows.append((i + 1, var, label, '未设(继承 44dp 最小高)'))
            continue
        rows.append((i + 1, var, label, norm_height(lp[1])))
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dir', default='app/src/main/java/com/mijia/devicesim/ui')
    args = ap.parse_args()

    total = 0
    per_file = defaultdict(list)
    for name in sorted(os.listdir(args.dir)):
        if not name.endswith('.java'):
            continue
        rows = audit_file(os.path.join(args.dir, name))
        if not rows:
            continue
        per_file[name] = rows
        total += len(rows)

    print(f'药丸按钮清单（{args.dir}）：{total} 个\n')
    for name, rows in per_file.items():
        print(f'== {name}')
        for ln, var, label, height in rows:
            print(f'  {ln:5d}  {height:<18} {label}  [{var}]')
        print()

    agg = Counter(h for rows in per_file.values() for (_, _, _, h) in rows)
    print('按高度分组：')
    for h, n in agg.most_common():
        where = [f'{name}:{ln}' for name, rows in per_file.items() for (ln, _, _, hh) in rows if hh == h]
        print(f'  {h:<18} {n} 个   ' + ', '.join(where))
    print('\n只报告，不判定对错：同一页 44dp 可能是对话框按钮，32dp 可能是行内 chip。')


if __name__ == '__main__':
    main()
