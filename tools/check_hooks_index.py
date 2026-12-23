#!/usr/bin/env python3
"""核对 docs/HOOKS.md 顶部索引表与正文附节是否对得上。

为什么需要：`HOOKS.md` 的写法是「正文末尾追加一个 `## 附X：…` 小节，再回顶部索引表
里补一行」。两件事分开做，二十多轮夜检下来就必然漏 —— 2026-12-20 这轮实测漏了 3 节
（附四十一、附八十三、附八十四：正文有、索引里一个字都没有），靠人翻是翻不出来的。

        python3 tools/check_hooks_index.py                # 查 docs/HOOKS.md
        python3 tools/check_hooks_index.py --doc some.md   # 查别的文档
        python3 tools/check_hooks_index.py --strict-gaps   # 连编号断号也报错

判定口径：
  - 附节 = 以 `附` 开头且带中文数字编号的 `##` / `###` 标题（`## 附录索引`、`## 附：…` 这种
    没有编号的不算附节，跳过）。
  - 索引行 = 索引表里以 `| 附` 开头的表格行；**一行可以挂多个编号**（如 `| 附五十三 / 附五十五 |`、
    `| 附八十（菜单口径） |`），所以按行内出现的所有编号取并集，不能只认第一列第一个。
  - 编号按中文数字回读成整数比较（`附十二` == `附十二`），否则 `附三十` 与 `附三十（工具口径半节）`
    会被当成两回事 —— 旧的手工核对就栽在「只比字符串」上。
  - 断号只提示不报错（默认）：`附七十三`～`附七十九` 这种号本来就没人用过，不是缺陷。

退出码：0 全部对齐；1 有「正文有节、索引没行」「索引有行、正文没节」或「同一编号两节」。
"""
import argparse
import io
import re
import sys

NUM = '零一二三四五六七八九十百'
DIGITS = {c: i for i, c in enumerate('零一二三四五六七八九')}

HEAD = re.compile(r'^#{2,3} (附([' + NUM + r']+)([：:、 ].*)?)$')
ROW = re.compile(r'^\| (附[^|]*)\|')
TOK = re.compile(r'附([' + NUM + r']+)')
LAST = re.compile(r'Last Modified At:\s*(\S+ \S+)')


def cn2int(s):
    """中文数字 → int，支持「十」「二十」「三十七」「一百」「一百零一」「一百二十三」。

    2026-12-20（第 61 轮）修：旧版 `一百零一` 走 `百` 分支后把尾巴 `零一` 丢给递归，
    而递归不认识「零+个位」的组合，`or 0` 一兜就变成 **100** —— 于是新写的
    「附一百零一」被算成和「附一百」同一个号，校验报「同一编号两节」，真·重复反而
    会被这层假重复盖住。现在先剥掉尾巴开头的 `零` 再递归。
    """
    if not s:
        return None
    if '百' in s:
        head, _, tail = s.partition('百')
        base = (DIGITS.get(head, 1) if head else 1) * 100
        if not tail:
            return base
        tail = tail[1:] if tail.startswith('零') else tail
        rest = cn2int(tail)
        return base + (rest if rest is not None else 0)
    if '十' in s:
        head, _, tail = s.partition('十')
        tens = DIGITS.get(head, 1) if head else 1
        ones = DIGITS.get(tail, 0) if tail else 0
        return tens * 10 + ones
    if len(s) == 1:
        return DIGITS.get(s)
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--doc', default='docs/HOOKS.md')
    ap.add_argument('--strict-gaps', action='store_true')
    args = ap.parse_args()

    text = io.open(args.doc, encoding='utf-8').read()
    lines = text.splitlines()

    heads = []          # (num, 标题)
    for ln in lines:
        m = HEAD.match(ln)
        if m:
            n = cn2int(m.group(2))
            if n is not None:
                heads.append((n, m.group(1)))

    indexed = set()
    for ln in lines:
        m = ROW.match(ln)
        if not m:
            continue
        for tok in TOK.findall(m.group(1)):
            n = cn2int(tok)
            if n is not None:
                indexed.add(n)

    head_nums = [n for n, _ in heads]
    dup = sorted({n for n in head_nums if head_nums.count(n) > 1})
    no_row = [(n, t) for n, t in heads if n not in indexed]
    no_sec = sorted(n for n in indexed if n not in set(head_nums))

    problems = 0
    print('文档      :', args.doc)
    m = LAST.search(text)
    print('头部时间  :', m.group(1) if m else '(未找到)')
    print('正文附节  :', len(heads), '  索引编号:', len(indexed),
          '  最大编号: 附%d' % max(head_nums) if head_nums else '')

    if dup:
        problems += 1
        print('\n✗ 同一编号出现在多节:')
        for n in dup:
            for h in head_nums.count(n) and [t for k, t in heads if k == n]:
                print('    附%d  %s' % (n, h[:60]))

    if no_row:
        problems += 1
        print('\n✗ 正文有节、索引表里没有对应行:')
        for n, t in no_row:
            print('    附%d  %s' % (n, t[:64]))

    if no_sec:
        problems += 1
        print('\n✗ 索引表里有编号、正文没有这一节:')
        for n in no_sec:
            print('    附%d' % n)

    gaps = [i for i in range(1, max(head_nums) + 1) if i not in set(head_nums)] if head_nums else []
    if gaps:
        print('\n· 编号断号（默认只提示）:', '、'.join('附%d' % g for g in gaps))
        if args.strict_gaps:
            problems += 1

    print('\n' + ('✓ 索引与正文全部对齐' if not problems else '✗ 发现 %d 类问题' % problems))
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
