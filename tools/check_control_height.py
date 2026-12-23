#!/usr/bin/env python3
"""核对「主操作控件高度」这一个数字在四处来源里是否一致。

为什么需要
----------
44 这个高度在本工程里**同时**写在四个地方，谁也不知道另外三个存在：

| 来源 | 位置 | 谁在用 |
|---|---|---|
| Java 常量 | `ui/Ui.java` 的 `H_CONTROL` | 编辑页 / 详情页 / 批量栏的动态按钮（`Ui.dp(this, Ui.H_CONTROL)`） |
| 尺寸资源 | `res/values/dimens.xml` 的 `control_h` | XML 布局里的 `android:layout_height="@dimen/control_h"` |
| 尺寸资源 | `res/values/dimens.xml` 的 `topbar_h` | 顶栏（注释写明「顶栏与主按钮统一 44」） |
| 样式 | `res/values/themes.xml` 里 `Widget.MijiaSim.Button.Pill` 的 `android:minHeight` | 所有药丸的**最小高**（`wrap_content` 的药丸靠它定高） |

附一百～附一百零二 把「药丸到底多高」摊开之后，结论是：想把全 App 压到 40dp，
真正要动的是这几个数字，而不是一页一页改 `layout_height`。问题是这四个数**没有任何
机制保证同步** —— 改三个漏一个，编译能过、单测测不到、截图上看不出来（差 4dp），
下一次自查又会像附一百那样「发现某某页还是 44dp」重新查一遍。

所以本脚本只做一件事：把四个来源的现值列出来，不一致就红。

用法
----
    python3 tools/check_control_height.py           # 默认查当前仓库
    python3 tools/check_control_height.py --quiet    # 只在出问题时输出

判定口径
--------
- 基准取 `dimens.xml` 的 `control_h`（XML 侧用得最多、最像「源」的那个）。
- `Ui.H_CONTROL`、药丸 style 的 `minHeight`、`topbar_h` 都必须等于基准；
  `@dimen/xxx` 形式的 minHeight 会解析成真值再比，不按字符串比。
- 药丸 style 里写**字面量**（`44dp`）而不是 `@dimen/control_h` 时，额外给一条提示：
  今天数值相同所以不报错，但它是第四个副本，迟早漂。2026-12-20 第 63 轮已把它改成
  引用 `@dimen/control_h`，这条提示用于防止有人改回字面量。
- 退出码：0 全一致；1 有不一致（或引用了不存在的 dimen）。

边界（故意不做的）
------------------
- 不去改任何值、不给「应该多少」的建议：40 vs 44 是产品/无障碍取舍，要人拍板。
- 不扫布局里写死的 `40dp` 字面量（那是 `pill_height_audit.py` 的活）。
- 不解析 `values-land` / `values-sw600dp` 等覆盖目录。
"""
import argparse
import io
import os
import re
import sys

DIMEN_RE = re.compile(r'<dimen\s+name="([\w.]+)"\s*>\s*([0-9.]+)dp\s*</dimen>')
STYLE_RE = re.compile(r'<style\s+name="([^"]+)"[^>]*>(.*?)</style>', re.S)
MINH_RE = re.compile(r'<item\s+name="android:minHeight"\s*>\s*([^<]+?)\s*</item>')
JAVA_RE = re.compile(r'public\s+static\s+final\s+int\s+H_CONTROL\s*=\s*(\d+)\s*;')
PILL_STYLE = 'Widget.MijiaSim.Button.Pill'


def read(path):
    if not os.path.exists(path):
        return None
    return io.open(path, encoding='utf-8').read()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--res', default='app/src/main/res')
    ap.add_argument('--ui', default='app/src/main/java/com/mijia/devicesim/ui')
    ap.add_argument('--quiet', action='store_true')
    args = ap.parse_args()

    problems, notes = [], []

    dimens_src = read(os.path.join(args.res, 'values', 'dimens.xml')) or ''
    dimens = {m.group(1): float(m.group(2)) for m in DIMEN_RE.finditer(dimens_src)}
    if 'control_h' not in dimens:
        problems.append('dimens.xml 里找不到 control_h')
        base = None
    else:
        base = dimens['control_h']
    if 'topbar_h' not in dimens:
        problems.append('dimens.xml 里找不到 topbar_h（顶栏高度）')

    rows = [('dimens.control_h（基准）', 'values/dimens.xml',
             f'{base:g}dp' if base is not None else '缺失')]
    rows.append(('dimens.topbar_h（顶栏）', 'values/dimens.xml',
                 f'{dimens["topbar_h"]:g}dp' if 'topbar_h' in dimens else '缺失'))

    ui_src = read(os.path.join(args.ui, 'Ui.java')) or ''
    m = JAVA_RE.search(ui_src)
    java_h = float(m.group(1)) if m else None
    rows.append(('Ui.H_CONTROL（Java 常量）', 'ui/Ui.java',
                 f'{java_h:g}dp' if java_h is not None else '缺失'))
    if java_h is None:
        problems.append('Ui.java 里找不到 `public static final int H_CONTROL = N;`')
    elif base is not None and java_h != base:
        problems.append(f'Ui.H_CONTROL = {java_h:g}dp，与 control_h = {base:g}dp 不一致')

    themes_src = read(os.path.join(args.res, 'values', 'themes.xml')) or ''
    style_min, style_raw = None, None
    for sm in STYLE_RE.finditer(themes_src):
        if sm.group(1) != PILL_STYLE:
            continue
        mm = MINH_RE.search(sm.group(2))
        if not mm:
            break
        style_raw = mm.group(1)
        if style_raw.startswith('@dimen/'):
            key = style_raw.split('/', 1)[1]
            if key in dimens:
                style_min = dimens[key]
            else:
                problems.append(f'药丸 style 的 minHeight 引用了不存在的 dimen：{style_raw}')
        else:
            lm = re.fullmatch(r'([0-9.]+)dp', style_raw)
            style_min = float(lm.group(1)) if lm else None
            notes.append('药丸 style 的 minHeight 写的是字面量 '
                         f'（{style_raw}），建议改成 @dimen/control_h —— 否则它是第 4 个副本')
        break
    rows.append((f'{PILL_STYLE} 的 minHeight', 'values/themes.xml',
                 (f'{style_min:g}dp' if style_min is not None else '缺失')))
    if style_min is None and style_raw is None:
        problems.append(f'themes.xml 里找不到 {PILL_STYLE} 的 android:minHeight')
    elif base is not None and style_min is not None and style_min != base:
        problems.append(f'药丸 style minHeight = {style_min:g}dp，与 control_h = {base:g}dp 不一致')

    if 'topbar_h' in dimens and base is not None and dimens['topbar_h'] != base:
        problems.append(f'topbar_h = {dimens["topbar_h"]:g}dp，与 control_h = {base:g}dp 不一致'
                        '（dimens 注释约定「顶栏与主按钮统一」）')

    if not args.quiet:
        print('主操作控件高度：四处来源\n')
        for name, where, val in rows:
            print(f'  {val:<10} {name}   [{where}]')
        print()
        if problems:
            for p in problems:
                print(f'  ✗ {p}')
        for n in notes:
            print(f'  ! {n}')
        print()

    if problems:
        print(f'✗ 不一致 {len(problems)} 处：改一处别忘了另外三处（见 docs/HOOKS.md 附一百零三）')
        return 1
    print('✓ 主操作控件高度四处一致' + (f'（{base:g}dp）' if base is not None else ''))
    return 0


if __name__ == '__main__':
    sys.exit(main())
