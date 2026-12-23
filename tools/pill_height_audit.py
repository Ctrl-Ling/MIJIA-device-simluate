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
6. v641·第 60 轮再补一处：**XML 侧**。型号库那页的药丸是写在
   `res/layout/*.xml` 里的（`style="@style/Widget.MijiaSim.Button.Pill"` 或
   `android:background="@drawable/bg_glass_pill"`），旧版只扫 Java 工厂，那页一直是空白。
   现在顺带扫 `res/layout`：`android:layout_height` 归一成 dp，`@dimen/control_h`
   会解析到 `values/dimens.xml` 的真实值（44dp），不把 dimen 名当答案照抄。
4. 只报告，不判定对错：同一页里 44dp 可能是对话框按钮、32dp 可能是行内 chip，
   要人来定。工具的价值是把「一页里有几种高度」摊开。
5. v641 补两处漏判（HealthActivity 从 44 压到 40 时暴露的）：
   - **工厂最小高**：`Button x = button("…")` 后面没有任何 LayoutParams 的，以前一律写
     「继承 44dp」，但工厂自己可能已经把最小高改掉了（HealthActivity 的 `button()` 就是
     `setMinimumHeight(Ui.dp(this, 40))`）。现在先从文件里读出工厂的最小高，没写 LP 的按它算。
   - **LP 助手**：`LinearLayout.LayoutParams rp = weight(1f)` / `= pillLp(MATCH_PARENT)`
     这类把高度藏在自家助手返回值里的，以前认不出、退回「继承 44dp」。现在解析本类里
     所有返回 `new LinearLayout.LayoutParams(…)` 的私有方法，取它们的第二个参数当高度。
   两处都只在「认不出具体 LP」时兜底，认得出来仍以现场写的为准。
7. v641·第 61 轮补**生效高度**：XML 侧药丸吃的是 `Widget.MijiaSim.Button.Pill`
   里的 `android:minHeight`（44dp，定义在 `values/themes.xml`）。写死 `40dp` 的能被
   EXACTLY 压下去，写 `wrap_content` 的会被顶回 44dp —— 上一版把这类报成
   「wrap_content」，看着像「待定」，实际运行时就是 44dp。现在从 styles/themes 里解析
   药丸 style 的最小高（没有就沿 parent 往上找，`@dimen` 会解析），`wrap_content` 的
   写成 `wrap_content→44dp`，**分组也按生效值算**。元素自带 `android:minHeight` 的优先用它。
8. v642·第 62 轮补**直接构造点**：第一轮只认 `Button x = button("…")` 这种工厂调用，
   于是 `Ui.pillButton(this, "复制成文本")` 与文件内局部包装 `pillButton("选择真设备")`
   构造出来的药丸**一颗都看不见** —— 实测漏掉 19 处（DeviceEditActivity 12 / HaOverview 6 /
   HaSettingsSheet 1），而全仓 `pillButton(` 站点一共 28 处。现在第二轮单独扫这两种写法，
   报告里标 `[pillButton]` / `[pillButton(局部)]`；没写 LP 的记
   `未设(继承 Ui 44dp 最小高)`，写了 38dp 这类非标高度的按现场值报（`H_CONTROL(44dp)` 亦然）。
   只认带引号字面量或带括号的实参 —— 裸标识符（如工厂体内的 `Ui.pillButton(this, label)`）
   视为转发，跳过，免得把工厂自己算一处、体内再算一处。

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
# v642·第 62 轮：直接 new 的药丸（不走 `button()` 工厂，而是 `Ui.pillButton(...)`
# 或文件内同名的局部包装 `pillButton(...)`）。第一版工具只认工厂调用，这类一颗都看不见。
PILL_UI_RE = re.compile(r'Ui\.pillButton\(\s*[^,()]+?\s*,\s*"([^"]*)"')
PILL_LOCAL_RE = re.compile(r'(?<![\w.])pillButton\(\s*"([^"]*)"')
PILL_VAR_RE = re.compile(r'(?:final\s+)?Button\s+(\w+)\s*=[^;]*$')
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


FACTORY_RE = re.compile(r'Button\s+button\(\s*String[^)]*\)\s*\{')
HELPER_RE = re.compile(
    r'private\s+LinearLayout\.LayoutParams\s+(\w+)\([^)]*\)\s*\{')


def detect_factory_min_height(src: str):
    """工厂 `button()` 里如果统一 setMinimumHeight，就返回那个高度；没有则 None。"""
    m = FACTORY_RE.search(src)
    if not m:
        return None
    tail = src[m.end():m.end() + 1200]
    cut = tail.find('\n    }')
    body = tail[:cut] if cut > 0 else tail
    mm = re.search(r'setMinimumHeight\(\s*Ui\.dp\(\s*\w+\s*,\s*(\d+)\s*\)\s*\)', body)
    return f'{mm.group(1)}dp' if mm else None


def detect_lp_helpers(src: str):
    """本类里所有返回 `new LinearLayout.LayoutParams(...)` 的私有助手 → {名字: 高度}。"""
    out = {}
    for m in HELPER_RE.finditer(src):
        name = m.group(1)
        tail = src[m.end():m.end() + 600]
        pos = tail.find(LP_HEAD)
        if pos < 0:
            continue
        _, h, _ = split_args(tail, pos + len(LP_HEAD))
        if h:
            out[name] = norm_height(h)
    return out


def resolve_lp_var(head: str, lpvar: str, helpers):
    """`lpvar = helper(...)` 形式的高度：返回 (高度, 标签) 或 None。"""
    for mm in reversed(list(re.finditer(rf'\b{re.escape(lpvar)}\s*=\s*(\w+)\s*\(', head))):
        name = mm.group(1)
        if name in helpers:
            return helpers[name], f'({name}() 助手)'
        return None
    return None


DIMEN_RE = re.compile(
    r'<dimen\s+name="(control_h|space_\w+|text_\w+)"[^>]*>\s*([0-9.]+)dp\s*</dimen>')
XML_VIEW_RE = re.compile(
    r'<(Button|androidx\.appcompat\.widget\.AppCompatButton|TextView)\b([^>]*?)/?>', re.S)
ATTR_RE = re.compile(r'android:(layout_width|layout_height|layout_weight|id|minHeight)="([^"]*)"')


def load_dimens(res_dir: str):
    out = {}
    for name in ('dimens.xml',):
        path = os.path.join(res_dir, 'values', name)
        if not os.path.exists(path):
            continue
        for m in DIMEN_RE.finditer(open(path, encoding='utf-8').read()):
            out[m.group(1)] = f'{m.group(2)}dp'
    return out


STYLE_RE = re.compile(
    r'<style\s+name="([^"]+)"(?:\s+parent="([^"]+)")?[^>]*>(.*?)</style>', re.S)
STYLE_ITEM_RE = re.compile(r'<item\s+name="android:minHeight">\s*([^<]+?)\s*</item>')


def load_pill_style_min_height(res_dir: str, style: str = 'Widget.MijiaSim.Button.Pill'):
    """读出药丸 style 自带的最小高（`Widget.MijiaSim.Button.Pill` 的 android:minHeight）。

    为什么要这一层：v641 之后 Java 工厂把最小高改成 40dp，但 **XML 侧的药丸吃的是
    style 里的 44dp**。写死 `layout_height="40dp"` 的能被 EXACTLY 压到 40dp，
    写 `wrap_content` 的则被 minimumHeight 顶回 44dp —— 之前工具把这类一律报
    「wrap_content」，看起来是「待定」，其实运行时就是 44dp，只是没人算过。
    """
    styles, parents = {}, {}
    for name in ('styles.xml', 'themes.xml'):
        path = os.path.join(res_dir, 'values', name)
        if not os.path.exists(path):
            continue
        src = open(path, encoding='utf-8').read()
        for m in STYLE_RE.finditer(src):
            key = m.group(1)
            parents[key] = m.group(2) or ''
            mm = STYLE_ITEM_RE.search(m.group(3))
            if mm:
                styles[key] = mm.group(1)
    seen = 0
    cur, out = style, None
    while cur and seen < 8:
        if cur in styles:
            out = styles[cur]
            break
        cur, seen = parents.get(cur, ''), seen + 1
    if not out:
        return None
    if out.startswith('@dimen/'):
        dimens = load_dimens(res_dir)
        return dimens.get(out.split('/', 1)[1], out)
    m = re.fullmatch(r'([0-9.]+)dp', out)
    return f'{m.group(1)}dp' if m else out


def norm_xml_height(expr: str, dimens) -> str:
    e = expr.strip()
    m = re.fullmatch(r'@dimen/(\w+)', e)
    if m:
        return dimens.get(m.group(1), f'@dimen/{m.group(1)}')
    return norm_height(e)


def audit_xml(layout_dir: str, dimens, style_min: str = None):
    """扫 XML 里的药丸：靠样式名或玻璃底认出，高度按 layout_height 归一。

    `style_min` 给药丸 style 的最小高：`wrap_content` 的药丸会被它顶住，
    所以报告里写 `wrap_content→44dp`，分组也按这个生效值算，别当成「待定」。
    """
    per_file = {}
    for name in sorted(os.listdir(layout_dir)):
        if not name.endswith('.xml'):
            continue
        src = open(os.path.join(layout_dir, name), encoding='utf-8').read()
        rows = []
        for m in XML_VIEW_RE.finditer(src):
            attrs = dict(ATTR_RE.findall(m.group(2)))
            blob = m.group(2)
            if 'Widget.MijiaSim.Button.Pill' not in blob and 'bg_glass_pill' not in blob:
                continue
            if not ('style=' in blob or 'background=' in blob):
                continue
            line = src.count('\n', 0, m.start()) + 1
            rid = attrs.get('id', '').replace('@+id/', '') or m.group(1)
            w = attrs.get('layout_width', '?')
            h = norm_xml_height(attrs.get('layout_height', '?'), dimens)
            eff = h
            if h in ('wrap_content', 'MATCH_PARENT') and style_min:
                inline = attrs.get('minHeight')
                floor = norm_xml_height(inline, dimens) if inline else style_min
                eff = floor if h == 'wrap_content' else h
                h = f'{h}→{floor}' if h == 'wrap_content' else h
            elif h == 'wrap_content' and attrs.get('minHeight'):
                eff = norm_xml_height(attrs['minHeight'], dimens)
                h = f'wrap_content→{eff}'
            if 'layout_weight' in attrs:
                w = f'{w}+weight={attrs["layout_weight"]}'
            rows.append((line, rid, h, w, eff))
        if rows:
            per_file[name] = rows
    return per_file


def audit_file(path: str):
    src = open(path, encoding='utf-8').read()
    lines = src.split('\n')
    factory_h = detect_factory_min_height(src)
    helpers = detect_lp_helpers(src)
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
            rows.append((i + 1, var, label,
                         f'未设(工厂最小高 {factory_h})' if factory_h else '未设(继承 44dp 最小高)'))
            continue
        head = window[:max(anchors)]
        lp = find_lp_before(head)
        if lp is None:
            mm = re.search(rf'\b{re.escape(var)}\s*\.setMinimumHeight\(\s*([^)]+)\)', window)
            if mm:
                rows.append((i + 1, var, label, norm_height(mm.group(1))))
                continue
            # 挂上去时用的是 LP 变量：看这个变量是不是自家助手算出来的
            hit = None
            for am in re.finditer(rf'\b\w+\s*\.addView\(\s*{re.escape(var)}\b\s*,\s*(\w+)\s*\)',
                                  window):
                hit = resolve_lp_var(head, am.group(1), helpers)
                if hit:
                    break
            if hit:
                rows.append((i + 1, var, label, f'{hit[0]} {hit[1]}'))
            elif factory_h:
                rows.append((i + 1, var, label, f'未设(工厂最小高 {factory_h})'))
            else:
                rows.append((i + 1, var, label, '未设(继承 44dp 最小高)'))
            continue
        rows.append((i + 1, var, label, norm_height(lp[1])))

    # --- 第二轮：`Ui.pillButton(...)` / 局部 `pillButton("...")` 直接构造的药丸 ---
    # 第一轮只认 `Button x = button("…")`，所以 HaOverviewActivity、DeviceDetailActivity、
    # DeviceEditActivity 里那一堆动态药丸（复制成文本 / 清除筛选 / 加载更多 / 选真设备…）
    # 从来没进过报告。这类默认高度 = `Ui.pillButton` 的最小高（44dp），除非后面又被 LP 改过。
    for i, line in enumerate(lines):
        if BTN_RE.search(line):
            continue
        m = PILL_UI_RE.search(line) or PILL_LOCAL_RE.search(line)
        if not m:
            continue
        label = m.group(1)
        vm = PILL_VAR_RE.search(line[:m.start()])
        var = vm.group(1) if vm else ''
        tag = 'pillButton' if PILL_UI_RE.search(line) else 'pillButton(局部)'
        window = '\n'.join(lines[i:i + 60])
        height = '未设(继承 Ui 44dp 最小高)'
        if var:
            anchors = []
            for mm in re.finditer(rf'\b{re.escape(var)}\s*\.(?:setLayoutParams|setMinimumHeight)\s*\(', window):
                anchors.append(mm.start())
            for mm in re.finditer(rf'\b\w+\s*\.addView\(\s*{re.escape(var)}\b[^;]*?\)\s*;', window, re.S):
                anchors.append(mm.end())
            if anchors:
                head = window[:max(anchors)]
                lp = find_lp_before(head)
                if lp is not None:
                    height = norm_height(lp[1])
                else:
                    mm = re.search(rf'\b{re.escape(var)}\s*\.setMinimumHeight\(\s*([^)]+)\)', window)
                    if mm:
                        height = norm_height(mm.group(1))
        rows.append((i + 1, var or '-', f'[{tag}] {label}', height))
    rows.sort(key=lambda r: r[0])
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--dir', default='app/src/main/java/com/mijia/devicesim/ui')
    ap.add_argument('--res', default='app/src/main/res',
                    help='资源根目录；给空串可跳过 XML 侧')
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
    if args.res:
        dimens = load_dimens(args.res)
        style_min = load_pill_style_min_height(args.res)
        print(f'\n药丸 style 最小高（Widget.MijiaSim.Button.Pill）：{style_min or "未找到"}'
              '  —— 写死 dp 的按 dp 算，wrap_content 的会被它顶住')
        xml_per_file = audit_xml(os.path.join(args.res, 'layout'), dimens, style_min)
        n_xml = sum(len(v) for v in xml_per_file.values())
        print(f'\nXML 药丸清单（{args.res}/layout）：{n_xml} 个\n')
        for name, rows in xml_per_file.items():
            print(f'== {name}')
            for ln, rid, h, w, _ in rows:
                print(f'  {ln:5d}  {h:<18} {rid}  宽 {w}')
            print()
        if n_xml:
            agg = Counter(r[4] for rows in xml_per_file.values() for r in rows)
            print('按生效高度分组（XML 侧）：')
            for h, n in agg.most_common():
                where = [f'{name}:{ln}' for name, rows in xml_per_file.items()
                         for r in rows for ln in [r[0]] if r[4] == h]
                print(f'  {h:<18} {n} 个   ' + ', '.join(where))

    print('\n只报告，不判定对错：同一页 44dp 可能是对话框按钮、32dp 可能是行内 chip。')


if __name__ == '__main__':
    main()
