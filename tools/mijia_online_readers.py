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

2026-12-19 口径修正（夜间自查第 3 轮，字节码证据见 docs/HOOKS.md 附四十八）：

  4. 新增可选 `--calls <calls.tsv>`：把 CLOUD_ONLY 名单与全包调用图交叉，逐类标
     「命中方法里有没有入边」。没有入边的读法是「静态缺口、实际走不到」（死方法，
     或已被 R8 内联进调用方 —— 内联的话调用方自己会命中 CLOUD，类级分类仍然覆盖）。
     首个实证：601 的 `MiJiaFusionDeviceRender.getOnline(JSONObject)` 在 307,547 条
     调用边里零入边，是留作兜底的取值方法，不是独立缺口。
     calls.tsv 由 `mijia_offline_audit.py --workdir` 生成（`<workdir>/calls.tsv`）。

  5. 修掉 `RE_CODE` 的致命口径 bug：原来用「竖线 + 4 位数字 + 冒号」匹配指令行，
     而 dexdump 的指令偏移是**十六进制**，`|005b:` 这种带 a–f 的行整行被丢弃 ——
     方法越长丢得越多。改成匹配 4–6 位十六进制后：
     601 有在线态读法的类 274→361、FIELD 系 150→214，623 279→365、153→217。
     所以本脚本 2026-12-19 00:5x 之前的绝对数字一律作废（见 docs/HOOKS.md 附四十八）。
     同批修掉：RE_CLASS/RE_METHOD 锚定行首缩进（防代码里的字符串常量冒充结构行）、
     行归属改为按类收集（dexdump 会把同一方法分几段输出）。
  6. 新增 `INTENT_EXTRA`：字面量附近是 `Intent.get*Extra/put*Extra` 的，
     是跨界面传参（桌面小组件跳设备页），不是读设备在线态。

2026-12-19 口径修正（夜间自查第 8 轮，字节码证据见 docs/HOOKS.md 附五十三）：

  7. 新增 `ENUM_STRING`：字面量窗口里有 `String.equals/equalsIgnoreCase`，且另一边是
     `iget-object` 读**本类自己声明的 `Ljava/lang/String;` 字段**（`Admin$Mico.isOnline`
     的 `"online".equalsIgnoreCase(this.presence)`），归 ENUM_STRING 而不是 CLOUD ——
     这是模型内部的字符串枚举状态，既不是 DeviceInfo 字段也不是 JSON 键。
     「字段属本类」这条限制是防误伤：跨类比较（如 `"online".equals(info.presence)`）
     仍留在 CLOUD。影响：601 CLOUD 10→9 / CLOUD_ONLY 7→6，623 CLOUD 9→8 / CLOUD_ONLY 5→4；
     其余身份与 FIELD 系 214/217、PROP 115/120 一个没动（无连带误伤）。

2026-12-19 口径修正（夜间自查第 10 轮，字节码证据见 docs/HOOKS.md 附五十五）：

  8. 新增 `JSON_WRITE`：同一个方法里，**同一个 key 寄存器先被 `JSONObject.opt*` 读、
     读出来的值只喂给 `if-eq/if-ne` 比一下、然后又被 `JSONObject.put` 写回** ——
     这是「值没变就不写」的**幂等短路**，属写侧，不是云端下发来源，不计入 CLOUD。
     实证：601 `mamlwidget/OooO00o`（`TinyMamlUiDataManagerImpl`）的
     `OooOoo(String,Z)`：`const-string v6,"isOnline"` → `optBoolean(v5,v6)` →
     `move-result v7` → `if-eq v9,v7`（v9 = 入参 online）→ `put(v5,v6,v9)`。
     三条同时成立才判，避免把「读了显示、顺手也写一遍」的类误判成写侧。
     影响：601 CLOUD 9→8 / CLOUD_ONLY 6→5，623 不变（8 / 4，该版这一支已归 KEY_ONLY）。

2026-12-20 口径补齐（日间自查第 7 轮，见 docs/HOOKS.md 附一百零四）：

  9. 补打印「CLOUD 合计」一行：以前只 dump 了两个子桶（`CLOUD_ONLY` 与「字段与云端都读」），
     合计 N 一直在基线里核对、工具却不打印 —— 每轮比较时这一项是**凭记忆**对的。
     现在输出 `CLOUD 合计 N（= 只读云端 a + 字段与云端都读 b + 其它另有已知读法 c）`，
     并在 `--json` 里补 `cloud` 键（全部命中 CLOUD 的类名，不只子桶）。
     补印后首跑与基线吻合：601 CLOUD 8（5+1+2）、623 CLOUD 7（4+2+1）；
     `c` 的成员是「还命中 ENTITY_FIELD / KEY_ONLY 等已知兜法」的类，601 为
     `device/Device`（FIELD+KEY_ONLY）与 `device/api/XmPluginHostApi$1`（ENTITY_FIELD），
     623 只剩 `XmPluginHostApi$1`。不改任何判据，只补输出面。

用法：
    python3 tools/mijia_online_readers.py hookapk/mijia-11.11.601.apk
    python3 tools/mijia_online_readers.py <apk> --top 40 --json out.json
    python3 tools/mijia_online_readers.py <apk> --calls /tmp/aud601/calls.tsv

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

# "online" / "isOnline" 只是候选：它们是 JSON key、MatrixCursor 列名、日志文案、
# Intent 传参名三合一的字面量。要看字面量的**使用点**（前后 3 条指令窗口）才算。
#
# 2026-12-20（附九十六）：别的拼法**查过了，故意不收**。601 上「在线」相关字面量还有
# `is_online`（5 dex）、`online_status`（4）、`deviceOnline`（2）、`onlineStatus`（1），
# 逐条追到底的落点：
#   is_online   → ① `_m_j/vo2.Oooo0oo` / `Oooo0oO`（云端设备列表 → new Device 直写
#                    isOnline 字段），两条链唯一终点都是 `feature/backscreen` 背屏相机；
#                 ② `control/OooOo00.onSuccess` + `control/card/OooO.onSuccess`（控制中心
#                    在线表，601 上 ControlDataUtils 已改名挂不上，见附三十八）；
#                 ③ `_m_j/wn3` 13 参模型（`bie.Oooooo` 建，唯一消费者 `control.OooOO0O`，
#                    还是控制中心）。首页网格一条都不用。
#   online_status → `_m_j/vka.accept` 统计上报（读 DeviceStat.isOnline 塞 map）。
#   deviceOnline / onlineStatus → 只是日志文案和更长的类名/标识符，没有 const-string 用它们。
#   online_state / is_device_online / online_flag / onlineFlag → 全包不存在。
# 所以加了只会把背屏相机和控制中心一堆类塞进 CLOUD、数字虚增，还会把人引去无关链。
#   **623 同构**（附九十七，2026-12-20 06:22 复核）：`is_online` 收敛到 const-string 后 7 处
#   7 个方法，落点 = `_m_j/fo1.OooO0O0`（→ BackScreenCameraPlayActivity）/ MijiaStateRequest /
#   ControlViewHostService / `_m_j/tlt`（返回 ControlDataUtils$OooO00o）/ MiJiaControlViewHostService /
#   SpeakerDeviceInfoEntity.parseFromJson / `_m_j/vfo`（日志占位）；`online_status` 3 处是上报；
#   `deviceOnline`、`onlineStatus` const-string 0 处（只是类名子串，`grep *.dex` 会虚报）。
#   两版四类拼法全查过 ⇒ 这条线收口，不扩 Candidate 是有据的决定，不是没查。
# 第 10 轮起捕获寄存器号（写侧判据要比「读的 key 寄存器」和「put 的 key 寄存器」是不是同一个）。
JSON_KEY_CANDIDATE = re.compile(r'const-string(?:/jumbo)? (v\d+), "(?:online|isOnline)"')
JSON_OBJECT_REF = re.compile(r"Lorg/json/JSONObject;")
# 真的在读 JSON：optBoolean/getBoolean/has/opt 之类
JSON_READ = re.compile(r"Lorg/json/JSONObject;\.(?:opt|get|has)\w*:")
# 字面量拿来和某个字符串做等值判断，就是「读一个字符串形态的在线态」（如 Mico 的
# Admin$Mico.isOnline：const-string "online" + String.equalsIgnoreCase）。
STRING_CMP = re.compile(r"Ljava/lang/String;\.(?:equals|equalsIgnoreCase|contentEquals):")
# 同一个类里声明的字符串字段（`iget-object vX, vY, Lself;.presence:Ljava/lang/String;`）。
# 拿来和字面量比等值 = 读「模型内部的字符串枚举状态」（Admin$Mico.presence = "online"/"offline"），
# 既不是 DeviceInfo 也不是 JSON —— 单独归 ENUM_STRING，别混进云端读。
SELF_STRING_FIELD = re.compile(r"iget-object v\d+, v\d+, (L[^;\s]+;)\.([A-Za-z0-9_$]+):Ljava/lang/String;")
# Intent 参数名：`Intent.getBooleanExtra("isOnline", ...)` / `putExtra("isOnline", ...)`
# 是跨界面传参（桌面小组件跳设备页就是这么传的），不是读设备在线态。
INTENT_EXTRA = re.compile(r"Landroid/content/Intent;\.(?:get|put)\w*Extra:")
# 写侧：`JSONObject.put("isOnline", x)` / putOpt —— 同一个 key 寄存器既读又写、
# 且读值只用来判等，就是「值没变就不写」的幂等短路（见附五十五）。
JSON_WRITE = re.compile(r"Lorg/json/JSONObject;\.put(?:Opt)?:\(Ljava/lang/String;")
# 指令行里的寄存器列表 `{v1, v2, v3}`，用来核对「是不是同一个寄存器」。
REG_LIST = re.compile(r"\{([^}]*)\}")
# 读出来的值被条件分支消费：`if-eq v7, v9` / `if-ne p1, v0`
BRANCH_CMP = re.compile(r"if-(?:eq|ne) (?:v|p)\d+, (?:v|p)\d+")

# 别的实体的 isOnline 字段：派生，不是直接读 Device，也不是云端下发对象。
ENTITY_FIELD = re.compile(r"(?:iget|iput)-boolean v\d+, v\d+, (L[^;\s]+;)\.isOnline:Z")

# 属性仓库的已知类名（跨版本）：501 / 623 是真名，601 被 R8 改成 _m_j.y4f。
# 运行时我们用 PropStoreLocator 从内部类构造函数参数反推，这里用同一思路先列已知值。
PROP_STORE_CLASSES = [
    "L_m_j/y4f;",
    "Lcom/xiaomi/smarthome/state/SmartHomePropManager;",
    "Lcom/xiaomi/smarthome/smarthome/props/SmartHomePropManager;",
]

# dexdump 的结构行必须锚定行首缩进：代码里也可能出现 `const-string "Class descriptor  : '…'"`，
# 用 search 会被字符串常量误判成「新类开始」，把后面的指令全部切走到别的桶里
# （623 `RnSceneProviderImpl.o00o0oO` 的 `Device.isOnlineAdvance()` 就是这么消失的）。
RE_CLASS = re.compile(r"^\s{2}Class descriptor  : '([^']+)'")
RE_METHOD = re.compile(r"^\s{6}name          : '([^']+)'")
# 指令行形如 `2a7f86: 6e10 0b33 0400      |005b: invoke-virtual ...`。
# 偏移是十六进制，含 a-f 的行以前用「竖线+4 位数字」的正则全部被丢掉（`|005b:` 里 b 不是数字），
# 于是恰好落在字母偏移上的指令（如 `RnSceneProviderImpl.o00o0oO` 的
# `Device.isOnlineAdvance()`）被静默漏判 —— 夜间自查第 3 轮实测。
RE_CODE = re.compile(r"\|[0-9a-f]{4,6}: ")


def _regs(line):
    """取指令行的寄存器列表 `{v1, v2}`；没有就返回空集。"""
    m = REG_LIST.search(line)
    if not m:
        return set()
    return {t.strip() for t in m.group(1).split(",") if t.strip()}


def json_write_key_regs(seq):
    """返回这个方法里「读来判等再写回」的 key 寄存器集合（写侧幂等短路）。

    三条同时成立才算（少一条都不判，避免误伤「读来显示、顺手写一遍」的类）：
      ① 同一个 key 寄存器被 `JSONObject.opt*/get*/has*` 读过；
      ② 读出来的值紧接着被 `if-eq/if-ne` 消费（只用来比一下）；
      ③ 同一个 key 寄存器随后出现在 `JSONObject.put(...)` 里（写回）。
    实证：601 mamlwidget/OooO00o.OooOoo —— 附五十五。
    """
    out = set()
    for i, line in enumerate(seq):
        m = JSON_KEY_CANDIDATE.search(line)
        if not m:
            continue
        tok = m.group(1)
        read_at = None
        for j in range(i + 1, min(len(seq), i + 5)):
            w = seq[j]
            if JSON_READ.search(w) and tok in _regs(w):
                read_at = j
                break
            if JSON_KEY_CANDIDATE.search(w):
                break
        if read_at is None:
            continue
        if not any(BRANCH_CMP.search(seq[k])
                   for k in range(read_at + 1, min(len(seq), read_at + 4))):
            continue
        if any(JSON_WRITE.search(seq[k]) and tok in _regs(seq[k])
               for k in range(read_at + 1, min(len(seq), read_at + 5))):
            out.add(tok)
    return out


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


def load_calls(path):
    """读 offline_audit 产出的 calls.tsv（`次数\tLcom/x/A;.method:(sig)ret`），
    返回 {(类描述符, 方法名): 入边次数}。类描述符保持原样（含 `L...;`）。"""
    edges = {}
    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            cnt, _, sig = line.rstrip("\n").partition("\t")
            if not sig:
                continue
            try:
                n = int(cnt)
            except ValueError:
                continue
            cls, sep, rest = sig.partition(";.")
            if not sep:
                continue
            meth = rest.partition(":")[0]
            key = (cls + ";", meth)
            edges[key] = edges.get(key, 0) + n
    return edges


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--top", type=int, default=25, help="每类最多打印多少个类")
    ap.add_argument("--json", help="把完整结果写成 JSON")
    ap.add_argument("--prop-class", action="append", default=[],
                    help="额外指定属性仓库类名（可多次），用于统计「谁在调属性仓库」")
    ap.add_argument("--all", action="store_true",
                    help="连包内第三方 SDK（支付宝/facebook 等）一起统计；默认只看米家自己的代码")
    ap.add_argument("--calls", help="offline_audit 的 calls.tsv，用全包调用图给 CLOUD_ONLY 标入边")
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

        def mark(cls, tag, meth):
            readers.setdefault(cls, {}).setdefault(tag, set()).add(meth or "?")

        def flush_class(cls, lines, meths):
            """一个类扫完再判。lines/meths 是同一类内所有 code 行与其所属方法名（平行数组）。

            按「类」收行而不是按方法 flush：dexdump 偶尔会把一个方法输出成几段
            （`RnSceneProviderImpl.o00o0oO` 在 623 classes6 就是这样：0000→0099 只被收进
            48 条，`|005b: Device.isOnlineAdvance()` 落到了别的桶里），按方法切就会漏判。
            行序是 dex 里的真实顺序，所以窗口判定仍然有效。
            """
            if cls is None or not lines:
                return
            if not args.all and not own.match(cls):
                return
            # ① 行内自证的判据（FIELD / FIELD_GETTER / PROP / CLOUD-DeviceInfo / ENTITY_FIELD）
            for i, line in enumerate(lines):
                for tag, rx in MARKERS:
                    if rx.search(line):
                        mark(cls, tag, meths[i])
                        break
                m = ENTITY_FIELD.search(line)
                if m and m.group(1) != "Lcom/xiaomi/smarthome/device/Device;":
                    mark(cls, "ENTITY_FIELD", meths[i])
            # ② 写侧识别（先算，字面量判定要用）：同方法内「读来判等再写回」的 key 寄存器
            per_meth = {}
            for i, name in enumerate(meths):
                per_meth.setdefault(name, []).append(lines[i])
            write_regs = {name: json_write_key_regs(v) for name, v in per_meth.items()}
            # ③ 字面量候选：只看同一方法内前后 3 条指令，判它的身份
            for i, line in enumerate(lines):
                m_key = JSON_KEY_CANDIDATE.search(line)
                if not m_key:
                    continue
                if m_key.group(1) in write_regs.get(meths[i], ()):
                    # 写侧（幂等短路）：读来只比一下、随后 put 写回，不是云端下发来源
                    mark(cls, "JSON_WRITE", meths[i])
                    continue
                # 同一个方法里既有「拼请求体 JSON」又有「读响应 JSON」很常见，
                # 全方法级会互相污染（DeviceLauncher2.OooOOo0 就是这么被误判的）。
                win = [lines[j] for j in range(max(0, i - 3), min(len(lines), i + 4))
                       if meths[j] == meths[i]]
                if any(JSON_READ.search(w) for w in win):
                    mark(cls, "CLOUD", meths[i])
                elif any(STRING_CMP.search(w) for w in win):
                    # 比的是本类自己声明的字符串字段（如 Admin$Mico.isOnline 的
                    # `"online".equalsIgnoreCase(this.presence)`）→ 模型内部枚举状态，
                    # 不是云端下发对象本身，归 ENUM_STRING 单独列。
                    self_str = any(
                        (m := SELF_STRING_FIELD.search(w)) and m.group(1) == cls
                        for w in win)
                    mark(cls, "ENUM_STRING" if self_str else "CLOUD", meths[i])
                elif any(INTENT_EXTRA.search(w) for w in win):
                    mark(cls, "INTENT_EXTRA", meths[i])
                else:
                    mark(cls, "KEY_ONLY", meths[i])

        for name in names:
            path = os.path.join(work, name)
            proc = subprocess.Popen([dexdump, "-d", path], stdout=subprocess.PIPE,
                                    stderr=subprocess.DEVNULL, text=True,
                                    encoding="utf-8", errors="replace")
            cls = meth = None
            lines, meths = [], []
            for line in proc.stdout:
                m = RE_CLASS.search(line)
                if m:
                    flush_class(cls, lines, meths)
                    lines, meths = [], []
                    cls = m.group(1)
                    class_dex[cls] = name
                    meth = None
                    continue
                m = RE_METHOD.match(line)
                if m:
                    meth = m.group(1)
                    total_methods += 1
                    continue
                if not RE_CODE.search(line):
                    continue
                lines.append(line)
                meths.append(meth)
            flush_class(cls, lines, meths)
            proc.wait()

        groups = {"FIELD": [], "FIELD_GETTER": [], "PROP": [], "PROP_ANCHOR": [], "PROP_STORE": [],
                  "CLOUD": [], "CLOUD_ONLY": [], "FIELD_AND_CLOUD": [],
                  "ENTITY_FIELD": [], "KEY_ONLY": [], "INTENT_EXTRA": [],
                  "ENUM_STRING": [], "JSON_WRITE": []}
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

        def dump(title, key, note="", tag=None):
            items = sorted(groups[key])
            print("\n## %s（%d 个类）%s" % (title, len(items), note))
            for cls, hit in items[:args.top]:
                meths = readers[cls].get(tag or key, set())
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
        # CLOUD 合计：此前只打印了两个子桶（CLOUD_ONLY / FIELD_AND_CLOUD），
        # 合计 N 一直是基线里在核对、工具却不打印的数字（2026-12-20 补）。
        _cloud_total = len(groups["CLOUD"])
        _cloud_only = len(groups["CLOUD_ONLY"])
        _cloud_field = len(groups["FIELD_AND_CLOUD"])
        print("   CLOUD 合计 %d 个类（= 只读云端 %d + 字段与云端都读 %d + 其它另有已知读法 %d）"
              % (_cloud_total, _cloud_only, _cloud_field,
                 _cloud_total - _cloud_only - _cloud_field))
        dump("只读云端下发对象", "CLOUD_ONLY", "（没兜 —— 缺口候选）")
        if args.calls:
            edges = load_calls(args.calls)
            print("\n## CLOUD_ONLY 入边核查（按 %s）" % args.calls)
            live = dead = 0
            for cls, _hit in sorted(groups["CLOUD_ONLY"]):
                meths = sorted(readers[cls].get("CLOUD", set()))
                ref = {m: edges.get((cls, m), 0) for m in meths}
                active = [m for m, n in ref.items() if n]
                label = "有入边" if active else "UNREF 零入边"
                if active:
                    live += 1
                else:
                    dead += 1
                names = ", ".join(m if ref[m] else m + "(0)" for m in meths[:5])
                more = "" if len(meths) <= 5 else " +%d" % (len(meths) - 5)
                print("  %-58s %-12s %s%s" % (cls.replace("L", "", 1).rstrip(";"), label, names, more))
            print("   → 活跃 %d 个 / 零入边 %d 个（零入边 = 静态缺口但实际走不到，"
                  "或被 R8 内联进调用方 —— 后者调用方自己也命中 CLOUD，类级仍覆盖）"
                  % (live, dead))
        dump("字段与云端都读", "FIELD_AND_CLOUD", "（字段这条路已兜住）")
        dump("读派生实体的 isOnline 字段", "ENTITY_FIELD",
             "（不是 Device 也不是 DeviceInfo，看写点来源）")
        dump("只有 online/isOnline 字面量", "KEY_ONLY",
             "（附近无 JSON 读/字符串比较/Intent 传参 = 列名/序列化名/写出/日志）")
        dump("Intent 参数里带 online/isOnline", "INTENT_EXTRA",
             "（跨界面传参，不是读设备在线态）")
        dump("与本类字符串字段比等值", "ENUM_STRING",
             "（模型内部枚举状态，如 Admin$Mico.presence；不是云端下发对象）")
        dump("读来判等再写回（写侧）", "JSON_WRITE",
             "（同 key 寄存器 opt→if-eq/ne→put，幂等短路；输入通常就是 Device.isOnline）")

        if args.json:
            out = {cls: {t: sorted(v) for t, v in slot.items()} for cls, slot in readers.items()}
            payload = {"apk": args.apk, "readers": out,
                       "cloud": [c for c, _ in groups["CLOUD"]],
                       "cloud_only": [c for c, _ in groups["CLOUD_ONLY"]],
                       "entity_field": [c for c, _ in groups["ENTITY_FIELD"]],
                       "key_only": [c for c, _ in groups["KEY_ONLY"]],
                       "enum_string": [c for c, _ in groups["ENUM_STRING"]],
                       "json_write": [c for c, _ in groups["JSON_WRITE"]],
                       "field_union": sorted(field_union)}
            if args.calls:
                edges = load_calls(args.calls)
                payload["cloud_only_ref"] = {
                    cls: {m: edges.get((cls, m), 0)
                          for m in sorted(readers[cls].get("CLOUD", set()))}
                    for cls, _ in groups["CLOUD_ONLY"]}
            with open(args.json, "w", encoding="utf-8") as f:
                json.dump(payload, f, ensure_ascii=False, indent=1)
            print("\n写出 %s" % args.json)

        if not groups["PROP_STORE"]:
            print("\n⚠ 没有识别到属性仓库调用方：用 --prop-class 传本版本的类名，"
                  "否则 PROP 只剩 prop.online 锚点（会少算一批只读其它属性的地方）。")
        print("\n判定口径：CLOUD_ONLY 只是「静态上没被兜住」，不等于现在会显示离线 ——"
              "它还要被走到才生效。验的时候按页面实测，不要按这里的分组下结论。"
              "\n2026-12-19 起：'online'/'isOnline' 字面量要看**前后 3 条指令**的实际用法 ——"
              "附近有 JSONObject.opt/get/has 或 String.equals 才是云端读；"
              "附近是 Intent.get/putExtra 归 INTENT_EXTRA（跨界面传参）；"
              "附近是与本类字符串字段比等值归 ENUM_STRING（模型内部枚举状态）；"
              "都不是归 KEY_ONLY（列名/序列化名/写出/日志）；"
              "同一个 key 寄存器 opt→if-eq/ne→put 的归 JSON_WRITE（读来判等再写回，写侧）。"
              "\n同批修正：指令行正则改 [0-9a-f]{4,6}（原 \\d{4} 会丢掉所有含 a-f 的偏移，"
              "导致统计少算约四成，旧数字作废）。"
              "\nFIELD 系含 isOnline() 与 isOnlineAdvance()；--calls 可给 CLOUD_ONLY 标入边。")
        return 0
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
