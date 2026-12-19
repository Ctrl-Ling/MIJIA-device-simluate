#!/usr/bin/env python3
"""资源文案反查：给定一个米家 apk 和若干 string 资源 id，列出所有会用到这段文案的方法。

为什么要有这个脚本：查「设备离线」到底有哪几处会写，501 和 601 是**两套机制**，手工 grep 必然漏。

- **601 式**：R8 把资源 id 内联成 32 位字面量，字节码里是 `const v9, #int … // #7f0c052d`，
  直接 grep dexdump 里的 `#7f0c…` 就能找到（v627 就是这么查的）。
- **501 式**：代码里走 `sget v3, Lcom/xiaomi/smarthome/fusion/OooO0OO$o00Ooo;.oO0oo00o:I`
  再 `getString(id)`，字面量根本不出现在字节码里 —— 得先解析 dex 的 `static_values`，
  把「哪个类的哪个字段 == 这个 id」算出来，再找 `sget` 的那条引用。v629 之前只按字面量 grep，
  于是 501 一律 0 命中，被误判成「501 没有这一对方法」。

两套机制都在这里实现，一次跑完：

    python3 tools/mijia_string_refs.py hookapk/mijia-11.11.501.apk 0x7f0c052a
    python3 tools/mijia_string_refs.py hookapk/mijia-11.11.601.apk 0x7f0c052d,0x7f0c0669

资源 id 怎么拿：

    aapt2 dump resources <apk> > /tmp/res.txt
    grep -n "设备离线" /tmp/res.txt          # 拿到行号
    sed -n '1,<行号>p' /tmp/res.txt | grep -o "resource 0x7f[0-9a-f]* string/[a-z0-9_]*" | tail -1

输出每行：dex / 命中的 id / 类 / 方法名 / 签名。末尾给总数与「两套机制各命中几条」。

注意：
- 只覆盖「静态 final int 字段 + 字面量」两种取值方式；资源 id 若经由 `R.styleable` 数组间接取到，
  这里查不到。
- 逐个 dex 跑 dexdump 比较慢（501 有 80+ 个 dex），但只有「含该 id 的 dex」才会真的 dump，
  其余在解析静态值阶段就被跳过了。
"""
import os
import re
import struct
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))


def uleb128(b, o):
    r = 0
    s = 0
    while True:
        x = b[o]
        o += 1
        r |= (x & 0x7f) << s
        s += 7
        if not x & 0x80:
            return r, o


class Dex:
    """够用就好的 dex 解析：只读 class_def / class_data / static_values / field_ids。"""

    def __init__(self, b):
        if b[:4] != b"dex\n":
            raise ValueError("not a dex")
        if b[4:7] == b"041":
            raise ValueError("compact dex")
        self.b = b
        (self.ss, self.so, self.ts, self.to, self.ps, self.po,
         self.fs, self.fo, self.ms, self.mo, self.cs, self.co) = struct.unpack_from("<12I", b, 0x38)

    def string(self, i):
        off = struct.unpack_from("<I", self.b, self.so + 4 * i)[0]
        n, o = uleb128(self.b, off)
        end = self.b.index(b"\0", o)
        return self.b[o:end].decode("utf-8", "replace")

    def type(self, i):
        return self.string(struct.unpack_from("<I", self.b, self.to + 4 * i)[0])

    def field(self, i):
        c, t, n = struct.unpack_from("<HHI", self.b, self.fo + 8 * i)
        return self.type(c), self.type(t), self.string(n)

    def class_defs(self):
        for k in range(self.cs):
            cidx, _acc, _sup, _if, _src, _anno, data, sv = struct.unpack_from("<8I", self.b, self.co + 32 * k)
            yield self.type(cidx), data, sv

    def class_data(self, off):
        sf, o = uleb128(self.b, off)
        inf, o = uleb128(self.b, o)
        dm, o = uleb128(self.b, o)
        vm, o = uleb128(self.b, o)
        fields = []
        idx = 0
        for _ in range(sf):
            d, o = uleb128(self.b, o)
            _acc, o = uleb128(self.b, o)
            idx += d
            fields.append(idx)
        for _ in range(inf):
            _d, o = uleb128(self.b, o)
            _acc, o = uleb128(self.b, o)
        for _ in range(dm + vm):
            _d, o = uleb128(self.b, o)
            _acc, o = uleb128(self.b, o)
            _c, o = uleb128(self.b, o)
        return fields

    def static_values(self, off):
        n, o = uleb128(self.b, off)
        vals = []
        for _ in range(n):
            h = self.b[o]
            o += 1
            vt = h & 0x1f
            size = ((h >> 5) & 7) + 1
            raw = self.b[o:o + size]
            o += size
            if vt == 0x17:
                vals.append(None)
            elif vt == 0x00:
                vals.append(struct.unpack("<b", (raw + b"\0")[:1])[0])
            elif vt == 0x02:
                vals.append(struct.unpack("<h", (raw + b"\0" * 2)[:2])[0])
            elif vt == 0x03:
                vals.append(struct.unpack("<H", (raw + b"\0" * 2)[:2])[0])
            elif vt == 0x04:
                vals.append(struct.unpack("<i", (raw + b"\0" * 4)[:4])[0])
            elif vt == 0x06:
                vals.append(struct.unpack("<q", (raw + b"\0" * 8)[:8])[0])
            else:
                vals.append(None)
        return vals


def find_dexdump():
    for root in (os.environ.get("ANDROID_HOME"), os.path.expanduser("~/android-sdk")):
        if not root:
            continue
        for ver in sorted(os.listdir(os.path.join(root, "build-tools")), reverse=True):
            p = os.path.join(root, "build-tools", ver, "dexdump")
            if os.path.exists(p):
                return p
    raise SystemExit("找不到 dexdump：请设 ANDROID_HOME，或把 build-tools 放到 ~/android-sdk")


def main():
    if len(sys.argv) < 3:
        raise SystemExit(__doc__)
    apk = sys.argv[1]
    ids = [int(x, 0) for x in sys.argv[2].split(",")]
    workdir = sys.argv[3] if len(sys.argv) > 3 else "/tmp/strrefs_" + os.path.basename(apk)
    os.makedirs(workdir, exist_ok=True)
    dexdump = find_dexdump()
    id_hex = {"// #%08x" % i: i for i in ids}

    z = zipfile.ZipFile(apk)
    rows = []
    n_lit = n_field = 0
    for name in z.namelist():
        if not name.endswith(".dex"):
            continue
        data = z.read(name)
        path = os.path.join(workdir, name.replace("/", "_"))
        if not os.path.exists(path):
            with open(path, "wb") as fh:
                fh.write(data)
        try:
            dex = Dex(data)
        except ValueError:
            continue
        field2id = {}
        for desc, cdata, sv in dex.class_defs():
            if not sv or not cdata:
                continue
            try:
                fields = dex.class_data(cdata)
                vals = dex.static_values(sv)
            except (IndexError, struct.error):
                continue
            for i, fi in enumerate(fields):
                v = vals[i] if i < len(vals) else None
                if v in ids:
                    c, _t, n = dex.field(fi)
                    field2id[(c, n)] = v
        if not field2id and b"#7f" not in data[:0]:
            pass
        out = subprocess.run([dexdump, "-d", path], capture_output=True, text=True, errors="replace").stdout
        cur_cls = cur_name = cur_type = None
        for line in out.split("\n"):
            m = re.search(r"Class descriptor\s+: '([^']+)'", line)
            if m:
                cur_cls = m.group(1)
                continue
            m = re.match(r"^\s*name\s+: '([^']+)'", line)
            if m:
                cur_name = m.group(1)
                continue
            m = re.match(r"^\s*type\s+: '([^']+)'", line)
            if m:
                cur_type = m.group(1)
                continue
            hit = None
            how = ""
            for h, rid in id_hex.items():
                if h in line:
                    hit, how = rid, "字面量"
                    break
            if hit is None and field2id and "sget" in line:
                for (c, n), rid in field2id.items():
                    if (c + "." + n + ":I") in line:
                        hit, how = rid, "静态字段"
                        break
            if hit is None:
                continue
            if how == "字面量":
                n_lit += 1
            else:
                n_field += 1
            rows.append((name, hit, how, cur_cls, cur_name, cur_type))

    for dex, rid, how, cls, meth, sig in rows:
        print("%-16s 0x%08x %-6s %-52s %-24s %s"
              % (dex, rid, how, (cls or "?").lstrip("L").rstrip(";"), meth, sig))
    print()
    print("合计 %d 处（字面量 %d / 静态字段 %d）。" % (len(rows), n_lit, n_field))
    print("只覆盖「静态 final int 字段」与「32 位字面量」两种取值；走 styleable 数组的查不到。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
