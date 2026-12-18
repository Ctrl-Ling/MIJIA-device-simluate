#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按「谁在读在线态」给整个包分类，回答「还有没有没兜住的离线判断」。

为什么按读取方式分类，而不是按「设备离线」文案 id 分类：

    文案 id 每个版本都会挪（501 是 0x7f0c052a、601 是 0x7f0c052d、623 是 0x7f0c051d），
    而且同一个 id 会被十几处共用；反过来，真正决定「卡片显示离线」的是那一段代码
    从哪儿拿到在线态。只有三条路：

      FIELD   读 Device.isOnline 字段          → 我们用 DeviceBeanFactory 把它填成 cfg.online
      FIELD_GETTER
              调 Device.isOnline() / isOnlineAdvance()  → 两者都是单行 iget 同一个字段，同源
      PROP    调属性仓库（601 _m_j.y4f 等）    → 我们挂了 OooOO0(did,key) / OooO(Device,key) 回答 TRUE
      CLOUD   读云端下发对象（DeviceInfo.online / JSON "online"）→ 没兜，只是目前没走到
      ENTITY_FIELD
              读别的实体的 isOnline 字段（WidgetDeviceEntity 等）→ 属于派生，要看写点来源
      KEY_ONLY
              只有 "online"/"isOnline" 字面量、方法里压根没有 JSONObject
              → 是 MatrixCursor 列名 / JSON 写出 / 日志文案，不是读数来源

所以这个脚本扫全包，按类统计这几种读法，列出「只走 CLOUD」的类 —— 那些才是潜在缺口。

2026-12-19 口径修正（夜间自查第 2 轮，字节码证据见 docs/HOOKS.md 附四十七）：

  1. 判据从「逐行首个命中就 break」改成「先攒完一个方法体再统一判」。
     原因："isOnline" 这个字面量同时是 JSON key、MatrixCursor 列名和日志文案三种身份，
     逐行判必然把列名当云端读（`MiniDeviceWidgetContentProvider.<init>` 就是这么被误判的）。
     现在字面量只算「候选」，同方法内出现 `Lorg/json/JSONObject;` 或
     `String.equals/equalsIgnoreCase` 才升为 CLOUD（前者是 JSON 读，后者是拿字面量
     比一个字符串形态的状态，如 Mico 的 Admin$Mico.isOnline），否则归 KEY_ONLY
     （只是名字/写出/打印，不进缺口名单）。
  2. 新增 FIELD_GETTER：`Device.isOnline()` 与 `Device.isOnlineAdvance()` 都是
     `iget-boolean v0, v1, Device;.isOnline:Z` + `return v0`，读的是同一个字段，
     我们填字段就同时生效。它们不进 FIELD 计数（保持与历史轮次可比），单独一节列。
  3. 新增 ENTITY_FIELD：`iget/iput-boolean ... <某实体>;.isOnline:Z`（实体不是 Device）。
     这类是派生字段，是否已兜取决于写点：桌面小组件那条链已核清闭合
     （WidgetDeviceEntity ← MiuiDeviceCacheManager.convertDeviceModel ← isWidgetDeviceOnline
     ← Device.isOnlineAdvance，pid!=6 时直接返回 true），所以同样不算缺口。

用法：
    python3 tools/mijia_online_readers.py hookapk/mijia-11.11.601.apk
    python3 tools/mijia_online_readers.py <apk> --top 40 --json out.json

需要 dexdump（默认从 $ANDROID_HOME/build-tools/*/ 里找）。
"""
import argparse
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

MARKERS = [
    ("FIELD", re.compile(r"Lcom/xiaomi/smarthome/device/Device;\.isOnline:Z")),
    # Device.isOnline() / isOnlineAdvance() 都是 `iget-boolean v0, v1, Device;.isOnline:Z; return v0`，
    # 读的是同一个字段，我们填字段就同时生效（623 classes16 实证，见附四十七）。
    ("FIELD_GETTER", re.compile(r"Lcom/xiaomi/smarthome/device/Device;\.(?:isOnline|isOnlineAdvance):\(\)Z")),
    # 属性仓库的类名每个版本都被 R8 重排（501 SmartHomePropManager、601 _m_j.y4f、
    # 623 又是别的），硬编码必然漏。锚点改成属性 key 字面量：谁去问 prop.online，
    # 谁就在读在线态 —— 这一条跨版本稳定。
    # 两条互补的「属性仓库」判据：
    #   PROP_ANCHOR —— 类里出现 key 字面量 "prop.online"，跨版本稳定，但只覆盖问在线态的那些
    #   PROP_STORE  —— 类里调用属性仓库本身，覆盖所有读属性的地方，但要按版本传类名
    #                  （501/623 = com.xiaomi.smarthome.state.SmartHomePropManager，601 = _m_j.y4f）
    ("PROP_ANCHOR", re.compile(r'const-string v\d+, "prop\.online"')),
    ("CLOUD", re.compile(r"Lcom/miui/circulate/device/api/DeviceInfo;\.\w*[Oo]nline")),
]

# "online" / "isOnline" 只是候选：它们是 JSON key、MatrixCursor 列名、日志文案三合一的字面量。
# 同方法里出现 JSONObject 才算云端读，否则归 KEY_ONLY（不进缺口名单）。
JSON_KEY_CANDIDATE = re.compile(r'const-string v\d+, "(?:online|isOnline)"')
JSON_OBJECT_REF = re.compile(r"Lorg/json/JSONObject;")
# 字面量拿来和某个字符串做等值判断，就是「读一个字符串形态的在线态」（如 Mico 的
# Admin$Mico.isOnline：const-string "online" + String.equalsIgnoreCase）。
STRING_CMP = re.compile(r"Ljava/lang/String;\.(?:equals|equalsIgnoreCase|contentEquals):")

# 别的实体的 isOnline 字段：派生，不是直接读 Device，也不是云端下发对象。
ENTITY_FIELD = re.compile(r"(?:iget|iput)-boolean v\d+, v\d+, (L[^;\s]+;)\.isOnline:Z")

# 属性仓库的已知类名（跨版本）：501 / 623 是真名，601 被 R8 改成 _m_j.y4f。
# 运行时我们用 PropStoreLocator 从内部类构造函数参数反推，这里用同一思路先列已知值。
PROP_STORE_CLASSES = [
    "L_m_j/y4f;",
    "Lcom/xiaomi/smarthome/state/SmartHomePropManager;",
    "Lcom/xiaomi/smarthome/smarthome/props/SmartHomePropManager;",
]

RE_CLASS = re.compile(r"Class descriptor  : '([^']+)'")
RE_METHOD = re.compile(r"\s+name          : '([^']+)'")
RE_CODE = re.compile(r"\|\d{4}: ")


def add_store_markers(extra_classes):
    classes = list(PROP_STORE_CLASSES) + [c if c.startswith("L") else "L%s;" % c.replace(".", "/")
                                          for c in (extra_classes or [])]
    for cls in dict.fromkeys(classes):
        MARKERS.append(("PROP_STORE", re.compile(re.escape(cls) + r"\.\w+:")))


def find_dexdump():
    cand = shutil.which("dexdump")
    if cand:
        return cand
    for home in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")):
        if not home:
            continue
        hits = sorted(glob.glob(os.path.join(home, "build-tools", "*", "dexdump")))
        if hits:
            return hits[-1]
    raise SystemExit("找不到 dexdump：请设 ANDROID_HOME 或把它放进 PATH")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--top", type=int, default=25, help="每类最多打印多少个类")
    ap.add_argument("--json", help="把完整结果写成 JSON")
    ap.add_argument("--prop-class", action="append", default=[],
                    help="额外指定属性仓库类名（可多次），用于统计「谁在调属性仓库」")
    ap.add_argument("--all", action="store_true",
                    help="连包内第三方 SDK（支付宝/facebook 等）一起统计；默认只看米家自己的代码")
    args = ap.parse_args()

    # 只看米家自己的类：第三方 SDK 里也有 "online" 之类的常量，混进来会淹没结论
    own = re.compile(r"^L(_m_j/|com/xiaomi/|com/miui/|miui/|com/android/)")

    add_store_markers(args.prop_class)
    dexdump = find_dexdump()
    work = tempfile.mkdtemp(prefix="onlineread_")
    try:
        with zipfile.ZipFile(args.apk) as z:
            names = [n for n in z.namelist() if re.match(r"classes\d*\.dex$", n)]
            names.sort(key=lambda n: int(re.sub(r"\D", "", n) or 1))
            z.extractall(work, members=names)

        readers = {}       # class -> {'FIELD':set(method), 'PROP':..., 'CLOUD':...}
        class_dex = {}
        total_methods = 0

        def flush(cls, meth, body):
            """一个方法体扫完再判：字面量要看同方法里有没有 JSONObject 才算云端读。"""
            if not body or cls is None:
                return
            if not args.all and not own.match(cls):
                return
            tags = set()
            has_json = any(JSON_OBJECT_REF.search(l) for l in body)
            has_strcmp = any(STRING_CMP.search(l) for l in body)
            for line in body:
                for tag, rx in MARKERS:
                    if rx.search(line):
                        tags.add(tag)
                        break
                else:
                    if JSON_KEY_CANDIDATE.search(line):
                        tags.add("CLOUD" if (has_json or has_strcmp) else "KEY_ONLY")
                    m = ENTITY_FIELD.search(line)
                    if m and m.group(1) != "Lcom/xiaomi/smarthome/device/Device;":
                        tags.add("ENTITY_FIELD")
            for tag in tags:
                readers.setdefault(cls, {}).setdefault(tag, set()).add(meth or "?")

        for name in names:
            path = os.path.join(work, name)
            proc = subprocess.Popen([dexdump, "-d", path], stdout=subprocess.PIPE,
                                    stderr=subprocess.DEVNULL, text=True,
                                    encoding="utf-8", errors="replace")
            cls = meth = None
            body = []
            for line in proc.stdout:
                m = RE_CLASS.search(line)
                if m:
                    flush(cls, meth, body)
                    body = []
                    cls = m.group(1)
                    class_dex[cls] = name
                    continue
                m = RE_METHOD.match(line)
                if m:
                    flush(cls, meth, body)
                    body = []
                    meth = m.group(1)
                    total_methods += 1
                    continue
                if not RE_CODE.search(line):
                    continue
                body.append(line)
            flush(cls, meth, body)
            proc.wait()

        groups = {"FIELD": [], "FIELD_GETTER": [], "PROP": [], "PROP_ANCHOR": [], "PROP_STORE": [],
                  "CLOUD": [], "CLOUD_ONLY": [], "FIELD_AND_CLOUD": [],
                  "ENTITY_FIELD": [], "KEY_ONLY": []}
        field_union = set()
        for cls, slot in readers.items():
            tags = set(slot)
            if "FIELD" in tags or "FIELD_GETTER" in tags:
                field_union.add(cls)
            if tags & {"PROP_ANCHOR", "PROP_STORE"}:
                tags.add("PROP")
            hit = "-".join(sorted(tags))
            for t in tags:
                groups[t].append((cls, hit))
            # 缺口 = 有云端读，且没有任何已知兜法（字段/字段法/属性仓库/派生实体）覆盖
            if "CLOUD" in tags and not (tags & {"FIELD", "FIELD_GETTER", "PROP_ANCHOR", "PROP_STORE",
                                                "ENTITY_FIELD"}):
                groups["CLOUD_ONLY"].append((cls, hit))
            if "FIELD" in tags and "CLOUD" in tags:
                groups["FIELD_AND_CLOUD"].append((cls, hit))

        def dump(title, key, note=""):
            items = sorted(groups[key])
            print("\n## %s（%d 个类）%s" % (title, len(items), note))
            for cls, hit in items[:args.top]:
                meths = readers[cls].get(key, set())
                shown = ", ".join(sorted(meths)[:4])
                more = "" if len(meths) <= 4 else " +%d" % (len(meths) - 4)
                print("  %-62s %s" % (cls.replace("L", "", 1).rstrip(";"), shown + more))
            if len(items) > args.top:
                print("  … 另有 %d 个" % (len(items) - args.top))

        print("== %s" % args.apk)
        print("   dex %d 个 / 方法 %d / 有在线态读法的类 %d" % (len(names), total_methods, len(readers)))
        dump("读 Device.isOnline 字段", "FIELD", "（我们填的，应全部覆盖）")
        dump("调 Device.isOnline() / isOnlineAdvance()", "FIELD_GETTER", "（同一字段，同源覆盖）")
        print("   FIELD 系合计 %d 个类" % len(field_union))
        dump("调属性仓库（合计）", "PROP", "（我们回答 TRUE，应全部覆盖）")
        dump("  ├ 含 prop.online 字面量", "PROP_ANCHOR", "（跨版本稳定锚点）")
        dump("  └ 调属性仓库类", "PROP_STORE", "（按类名，覆盖所有属性读取）")
        dump("只读云端下发对象", "CLOUD_ONLY", "（没兜 —— 缺口候选）")
        dump("字段与云端都读", "FIELD_AND_CLOUD", "（字段这条路已兜住）")
        dump("读派生实体的 isOnline 字段", "ENTITY_FIELD",
             "（不是 Device 也不是 DeviceInfo，看写点来源）")
        dump("只有 online/isOnline 字面量", "KEY_ONLY",
             "（方法内无 JSONObject = 列名/写出/日志，已从缺口名单剔除）")

        if args.json:
            out = {cls: {t: sorted(v) for t, v in slot.items()} for cls, slot in readers.items()}
            with open(args.json, "w", encoding="utf-8") as f:
                json.dump({"apk": args.apk, "readers": out,
                           "cloud_only": [c for c, _ in groups["CLOUD_ONLY"]],
                           "entity_field": [c for c, _ in groups["ENTITY_FIELD"]],
                           "key_only": [c for c, _ in groups["KEY_ONLY"]],
                           "field_union": sorted(field_union)},
                          f, ensure_ascii=False, indent=1)
            print("\n写出 %s" % args.json)

        if not groups["PROP_STORE"]:
            print("\n⚠ 没有识别到属性仓库调用方：用 --prop-class 传本版本的类名，"
                  "否则 PROP 只剩 prop.online 锚点（会少算一批只读其它属性的地方）。")
        print("\n判定口径：CLOUD_ONLY 只是「静态上没被兜住」，不等于现在会显示离线 ——"
              "它还要被走到才生效。验的时候按页面实测，不要按这里的分组下结论。"
              "\n2026-12-19 起：'online'/'isOnline' 字面量要同方法内出现 JSONObject 或"
              " String.equals 才算云端读，否则进 KEY_ONLY（序列化字段名/Cursor 列名/拼日志/写出）；"
              "FIELD 系含 isOnline() 与 isOnlineAdvance()。")
        return 0
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
