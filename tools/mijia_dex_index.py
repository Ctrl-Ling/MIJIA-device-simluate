#!/usr/bin/env python3
"""
米家 APK 的 dex 方法索引：把「类 + 是否静态 + 方法名 + 描述符 + 所在 dex」摊平成一张 tsv。

跨版本核对挂点时反复要用它（比如确认 601 的 `_m_j.ir4` 上那个单参 `Map` 入口到底是静态还是实例），
但每次都得重写一遍 dex 解析 —— 这个脚本就是为了不再重写。

用法：

    # 1) 建索引（解包 + 解析，一条命令）
    python3 tools/mijia_dex_index.py build hookapk/mijia-11.11.601.apk /tmp/idx601
    #    -> /tmp/idx601/dex/classes*.dex
    #    -> /tmp/idx601/index.tsv

    # 2) 查某个类的全部方法（类名两种写法都认：L_m_j/ir4; 或 _m_j.ir4）
    python3 tools/mijia_dex_index.py find /tmp/idx601/index.tsv _m_j.ir4

    # 3) 按方法名过滤
    python3 tools/mijia_dex_index.py find /tmp/idx601/index.tsv _m_j.ir4 OooO0O0

    # 4) 全库找「单参 Map、返回 void」的方法（挑反射入口时最常用）
    python3 tools/mijia_dex_index.py grep /tmp/idx601/index.tsv --sig '(Ljava/util/Map;)V'

    # 5) 某个方法被哪些类声明（同名不同类，判断有没有挑错对象）
    python3 tools/mijia_dex_index.py grep /tmp/idx601/index.tsv --name OooO0O0 --sig '(Ljava/util/Map;)V'

    # 6) 连内部类一起查（--class 结尾加 *）：R8 常把外壳类改掉、留下 $xxx$1
    python3 tools/mijia_dex_index.py grep /tmp/idx601/index.tsv --class 'com.xiaomi.smarthome.specscene.manager.OooOOOO*'

    # 7) 谁在签名里引用了某个类（精确 --class 查不到，得按整行子串）
    python3 tools/mijia_dex_index.py grep /tmp/idx601/index.tsv --contains 'OooOOOO;'

`--class` 是**精确**匹配类描述符，所以拿不到内部类，也拿不到「别人把这个类当参数」的行；
这两种分别用 `--class 'X*'` 和 `--contains X`。管道接 `head` 不会再抛 BrokenPipeError。

tsv 列：类描述符、**static(1/0)**、方法名、描述符、dex 文件名。

⚠ 第 2 列是 `access & ACC_STATIC` 的标志位，**不是入边数**（601 全库只有 0/434,314 与 1/111,786 两个取值，
当计数用会得出「所有实例方法都零入边」的荒谬结论；反例：`Device.isOnline()Z` 该列是 0，实际被调 67 次）。
要「有没有人调用 / 是不是死方法 / 调用几次」，用 `mijia_callgraph.py build` 出的 `calls.tsv`（`次数\t签名`），
或 `mijia_offline_audit.py` 建的 `<workdir>/calls.tsv`。本索引只回答「这个方法在哪、什么形状、静不静态」。

三个必须踩过的坑（写进解析器里了，改的时候别踩回去）：
  1. string_ids 里的偏移指向的是 **uleb128 的 utf16 长度**，字符串本体在长度之后；
     直接把偏移当字符串起点会读出乱码，进而把类名、方法名全解错。
  2. class_def_item 是 **8 个 u32**，`class_data_off` 是第 7 个（索引 6），不是第 5 个；
     取错会得到 0（当成「没有方法」）或者离谱偏移（读越界）。
  3. dex 文件名排序要特判：第一个是 `classes.dex`（无数字），之后才是 `classes2.dex`…；
     按字符串排序会把 `classes10.dex` 排到 `classes2.dex` 前面。

另外 `encoded_method` 的 idx 是**相对前一个的差值**（method_idx_diff），必须累加。
"""

import os
import struct
import subprocess
import sys
import zipfile

# dex 里 encoded_method 的访问标志位
ACC_STATIC = 0x0008


def _uleb128(buf, pos):
    """读一个 uleb128，返回 (值, 新位置)。"""
    result = 0
    shift = 0
    while True:
        byte = buf[pos]
        pos += 1
        result |= (byte & 0x7F) << shift
        if byte < 0x80:
            return result, pos
        shift += 7


def _mutf8(buf, pos):
    """读一个 MUTF-8 字符串（pos 指向 uleb128 长度前缀），返回 (str, 新位置)。"""
    length, pos = _uleb128(buf, pos)
    units = []
    count = 0
    while count < length:
        byte = buf[pos]
        if byte < 0x80:
            units.append(byte)
            pos += 1
            count += 1
        elif (byte & 0xE0) == 0xC0:
            units.append(((byte & 0x1F) << 6) | (buf[pos + 1] & 0x3F))
            pos += 2
            count += 1
        else:
            code = ((byte & 0x0F) << 12) | ((buf[pos + 1] & 0x3F) << 6) | (buf[pos + 2] & 0x3F)
            units.append(code)
            pos += 3
            count += 1
    return "".join(chr(u) for u in units), pos


def _dex_order(name):
    """classes.dex 排最前，其余按数字升序 —— 字符串排序会把 classes10 排到 classes2 前面。"""
    if name == "classes.dex":
        return 0
    try:
        return int(name[len("classes"):-len(".dex")])
    except ValueError:
        return 10 ** 6


def parse_dex(path, dex_name):
    """解析一个 dex，产出 (类描述符, 是否静态, 方法名, 描述符, dex 名) 元组。"""
    with open(path, "rb") as fh:
        buf = fh.read()

    def u32(off):
        return struct.unpack_from("<I", buf, off)[0]

    strings_off, strings_size = u32(0x3C), u32(0x38)
    types_off, types_size = u32(0x44), u32(0x40)
    protos_off, protos_size = u32(0x4C), u32(0x48)
    methods_off, methods_size = u32(0x5C), u32(0x58)
    classes_off, classes_size = u32(0x64), u32(0x60)

    strings = []
    for i in range(strings_size):
        text, _ = _mutf8(buf, u32(strings_off + 4 * i))
        strings.append(text)

    types = [strings[u32(types_off + 4 * i)] for i in range(types_size)]

    protos = []
    for i in range(protos_size):
        base = protos_off + 12 * i
        ret_type = u32(base + 4)
        params_off = u32(base + 8)
        if params_off == 0:
            params = []
        else:
            n = u32(params_off)
            params = [types[struct.unpack_from("<H", buf, params_off + 4 + 2 * k)[0]] for k in range(n)]
        protos.append("(" + "".join(params) + ")" + types[ret_type])

    out = []
    for i in range(classes_size):
        base = classes_off + 32 * i
        cls = types[u32(base)]
        class_data_off = u32(base + 24)
        if class_data_off == 0:
            continue
        pos = class_data_off
        static_fields, pos = _uleb128(buf, pos)
        instance_fields, pos = _uleb128(buf, pos)
        direct_methods, pos = _uleb128(buf, pos)
        virtual_methods, pos = _uleb128(buf, pos)

        for _ in range(static_fields + instance_fields):
            _, pos = _uleb128(buf, pos)   # field_idx_diff
            _, pos = _uleb128(buf, pos)   # access_flags

        for count in (direct_methods, virtual_methods):
            method_idx = 0
            for _ in range(count):
                diff, pos = _uleb128(buf, pos)
                access, pos = _uleb128(buf, pos)
                _, pos = _uleb128(buf, pos)   # code_off
                method_idx += diff
                entry = methods_off + 8 * method_idx
                name = strings[u32(entry + 4)]
                proto_idx = struct.unpack_from("<H", buf, entry + 2)[0]
                out.append((cls, "1" if access & ACC_STATIC else "0", name, protos[proto_idx], dex_name))
    return out


def cmd_build(apk_path, out_dir):
    dex_dir = os.path.join(out_dir, "dex")
    os.makedirs(dex_dir, exist_ok=True)
    with zipfile.ZipFile(apk_path) as zf:
        members = [n for n in zf.namelist() if n.startswith("classes") and n.endswith(".dex")]
        if not members:
            sys.exit("APK 里没有 classes*.dex：" + apk_path)
        for name in members:
            zf.extract(name, dex_dir)

    dex_names = sorted(
        (n for n in os.listdir(dex_dir) if n.startswith("classes") and n.endswith(".dex")),
        key=_dex_order,
    )
    index_path = os.path.join(out_dir, "index.tsv")
    rows = 0
    with open(index_path, "w", encoding="utf-8") as out:
        for dex_name in dex_names:
            for row in parse_dex(os.path.join(dex_dir, dex_name), dex_name):
                out.write("\t".join(row) + "\n")
                rows += 1
    print("dex %d 个，方法 %d 行 -> %s" % (len(dex_names), rows, index_path))


def _normalize_class(raw):
    """把 _m_j.ir4 / _m_j/ir4 / L_m_j/ir4; 统一成 L_m_j/ir4;。"""
    text = raw.strip()
    if text.startswith("L") and text.endswith(";"):
        return text
    text = text.replace(".", "/")
    return "L" + text + ";"


def _load_rows(index_path, cls=None, cls_prefix=None, name=None, sig=None,
               contains=None):
    with open(index_path, encoding="utf-8") as fh:
        for line in fh:
            parts = line.rstrip("\n").split("\t")
            if len(parts) != 5:
                continue
            row_cls, static, row_name, row_sig, dex = parts
            if cls is not None and row_cls != cls:
                continue
            if cls_prefix is not None and not row_cls.startswith(cls_prefix):
                continue
            if name is not None and row_name != name:
                continue
            if sig is not None and row_sig != sig:
                continue
            if contains is not None and contains not in line:
                continue
            yield row_cls, static, row_name, row_sig, dex


def _print_rows(rows):
    count = 0
    for row_cls, static, row_name, row_sig, dex in rows:
        print("%-58s %-6s %s%s   [%s]" % (row_cls, "static" if static == "1" else "inst", row_name, row_sig, dex))
        count += 1
    if count == 0:
        print("（没有命中）")


def main(argv):
    if len(argv) < 2:
        print(__doc__.strip())
        return 1
    cmd = argv[1]

    if cmd == "build":
        if len(argv) < 4:
            sys.exit("用法: build <apk> <out_dir>")
        cmd_build(argv[2], argv[3])
        return 0

    if cmd == "find":
        if len(argv) < 4:
            sys.exit("用法: find <index.tsv> <class> [method]")
        cls = _normalize_class(argv[3])
        name = argv[4] if len(argv) > 4 else None
        _print_rows(_load_rows(argv[2], cls=cls, name=name))
        return 0

    if cmd == "grep":
        if len(argv) < 3:
            sys.exit("用法: grep <index.tsv> [--name N] [--sig S] [--class C[*]] [--contains T]")
        name = sig = cls = cls_prefix = contains = None
        i = 3
        while i < len(argv):
            flag = argv[i]
            if flag == "--name" and i + 1 < len(argv):
                name = argv[i + 1]
            elif flag == "--sig" and i + 1 < len(argv):
                sig = argv[i + 1]
            elif flag == "--class" and i + 1 < len(argv):
                raw = argv[i + 1]
                if raw.endswith("*"):
                    # 前缀匹配，用来把内部类 $xxx$1 / $1 一起捞出来：
                    # L.../OooOOOO$1; 是 startswith("L.../OooOOOO") 的，
                    # 所以这里必须去掉规范化时补上的结尾分号。
                    cls_prefix = _normalize_class(raw[:-1]).rstrip(";")
                else:
                    cls = _normalize_class(raw)
            elif flag == "--contains" and i + 1 < len(argv):
                # 整行子串：查「谁在签名里引用了这个类/方法名」，精确 --class 查不到。
                contains = argv[i + 1]
            else:
                sys.exit("未知参数: " + flag)
            i += 2
        _print_rows(_load_rows(argv[2], cls=cls, cls_prefix=cls_prefix,
                               name=name, sig=sig, contains=contains))
        return 0

    print(__doc__.strip())
    return 1


if __name__ == "__main__":
    # 接了 `head` 的时候下游会提前关管道，print 抛 BrokenPipeError 并以非 0 退出；
    # 以前每回都得手动拼 `| head -3 || true`。这里把 stdout 换成 /dev/null 再退 0。
    try:
        sys.exit(main(sys.argv))
    except BrokenPipeError:
        try:
            devnull = os.open(os.devnull, os.O_WRONLY)
            os.dup2(devnull, sys.stdout.fileno())
        except Exception:
            pass
        os._exit(0)
    except KeyboardInterrupt:
        os._exit(130)
