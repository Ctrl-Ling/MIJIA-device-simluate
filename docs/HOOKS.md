<!--
  Author: Ctrl-Ling
  Last Modified By: Ctrl-Ling
  Last Modified At: 2026-12-22 00:53:00 +08:00
-->

# 钩子点清单（Phase 1 实测取证）

目标 APK：`hookapk/mijia_11.9.705.apk`（米家 11.9.705）
取证方式：**纯静态**。本机内存不足以对 73MB 主 apk 做 jadx 全量反编译，所以用自研的
Node DEX 解析器 `recon/dexkit.mjs` 直接扫 classes*.dex 的 type/descriptor 表和方法签名。
11-10 起再加一条快路：`java -cp D:\SoftWare\jadx-gui\lib\jadx-gui-1.5.5-all.jar jadx.cli.JadxCLI
-q --no-res --single-class <类名> --single-class-output <file> dex/classesNN.dex` ——
单类反编译一个 4 秒，够把方法体读成人话（`_m_j` 里有些类被标 DONT_GENERATE，只能回去看 dexdump）。
下面每一条都是「在 dex 里真实存在」的形状；标了 **待实测** 的是静态层面看不到、
必须上真机验证的（没有真机在手，这些一律做成可关可开的开关，默认不依赖它们）。

## 附录索引

正文的 1–9 节是各条链路的总览；附一是 hook 类清单，附二之后是按版本推进的取证记录。
**追一条线的时候按下面的分组看，不用从头读。**

### A. 601 场景 / 自动化编辑链（v603–v605 这轮的主线）

按「用户在页面上点一步」的顺序排：

| 附 | 回答的问题 | 一句话结论 |
|---|---|---|
| 附八 | 601 的选设备页还能不能接 | **能**。601 只是把数据出口从同步列表换成挂起函数，房间分组仍在原构造点拼；v597–v602 判「结构性无解」是因为拿混淆名当类名查 |
| 附九 | 名单里有 did、设备却没了 | 仓库另一半按 did 查是 `o00Oo0`，被「只注 `getDeviceByDid`」的收窄规则一并跳过 → 查 null 被丢 |
| 附十 | 选设备页完整的过滤链 | 逐层数清 which 环节丢设备，定位在「解析 Device 失败」这一步 |
| 附十一 | 选进去了、回看提示设备缺失 | `OooOoo(did)` 三段回落 + 别名 `Ooooo00(did)` 两处漏挂；顺带查明 `OooO0o0` 参数是 **mac** 不是 did |
| 附十二 | 选完设备进能力列表是空的 | 三个类名在 601 全被改名 → 整条链挂空；补过期判定与 VM 补型号两处 |
| 附十三 | 点「执行」为什么没反应 | `executeScene` 交给 `scene.api` 云端接口，动作由云端拆解 —— 这是模块改不了的一条边界 |
| 附四十五 | `OooOOOO.OooO0oo` / `OooOoo0` 是什么 | 场景 TCA 配置的读与同步（DAO + JSON），需要设备时走 `getDeviceByDid`（已挂钩）；卡的是配置数据不是查询 |
| 附四十四 | `_m_j.ocf` 到底是什么 | 编辑延时页的行视图模型（did/model/name/图标/时长/选中），由页面已有 Device 拼出来，「显示」不是「查询」，挂钩无意义 |
| 附十五 | 编辑延时页为什么补不进设备 | 这页按 did 查 `Tplv2Provider.OooOO0`，唯一写入点是云端 JSON 解析；补写必然被筛掉 |
| 附十六 | 为什么不干脆自己造能力条目 | 601 的条目是 `t14` + 14 参 `wzf`，623 那串名字全被重分配；造错会崩，风险不对等 |
| 附十八 | 补写 `pcf` 的四个参数顺序对不对 | 用宿主自己的构造点证实：`(did, model, name, icon)`，逐个位置一致 |
| 附十九 | 501 的 VM 补型号为什么没生效 | 501 把 did 当**入参**不是字段，钩子挂在 getter 上，一次也没补过 |
| 附二十一 | 601 上「只注主查询」这条收窄真的开着吗 | **没开**。仓库类名在 601 被改成 `impl.OooO0O0`，字面比较恒 false，七个方法全挂 |

### B. 跨版本 / 版本边界

| 附 | 结论 |
|---|---|
| 附五 | 501 与 601 的锚点对账（同名同义 / 同名不同义 / 只在一边有） |
| 附七十三 | `Device` 在线态成员面：两版同为 7 个成员、`isOnline()` 全包无覆写；`isOnlineAdvance()` 三处覆写只会变宽不会变严（`BleDevice` 恒 true / `BleMeshDevice` 读同一字段 / `MiioDeviceV2` 先查 registry 再回落 super）⇒ 模块填字段对 `Device`/`MiioDeviceV2`/`BleDevice` 都成立，无「子类绕过」缺口 |
| 附七十四 | `MiioDeviceV2.isOnlineAdvance()` 的 registry 分支判的是「插件设备类型 18」，不是云端在线：key `key.com.xiaomi.smarthome.device.impl` → 31 进制哈希 base36 = `seo7id` → `ServiceInit_seo7id.getImpl()` 得 `_m_j/xi4`（601）/ `_m_j/wf7`（623），逻辑都是「`PluginDeviceInfo` 非空且类型字段 == 18」；兜底单例 `_m_j/z54` 是四个常量（false/false/true/""）⇒ 这条分支只增不减，`isOnlineAdvance` 不需要单独 hook 参见附七十三 |
| 附七十五 | `pickDeviceClass` 三候选类的差异面（两版同数）：`Device` 261/263 成员、`MiioDeviceV2` 9/9、`BleDevice` 32/32、`BleMeshDevice` 5/5；`MiioDeviceV2` 只是多一个 `mIsFactory` 字段 + `getDid`/`getName` 直读字段 + 附七十四 的 19 cu，全类无 IO ⇒ 选它代价≈0；`BleDevice` 的 `equals` 在 `Device.equals`（纯 did 驱动）之上再叠 `mac.equals`（接收者直调，null 即 NPE）与 `TextUtils.equals(model)`，`hashCode` = `super.hashCode()*31 + mac.hashCode() + model.hashCode()`（两个直调，null 即 NPE）⇒ **新增 BLE 造实例路径必须同时写 mac**；模块现有 12 处路径都有 `newMac()` 兜底，判等契约成立 |
| 附十四 | 放行表回归：`OooOoo` / `Ooooo00` 在 501 上**不存在**，对 501 空转 |
| 附十七 | 「支持 501」支持到哪一步：选设备 / 三路缓存 / VM 字段都在，但「按 spec 现造」这条链在 501 不成立 |
| 附二十二 | 601 里 16 个未混淆类名已不存在，逐个说明影响；结论是静默失效只有一处 |
| 附二十三 | 「601 起」只核过 601 一个点：700/703 同走一档但没包，文案已按 `v[2]` 分开写；623 不落这一档 |
| 附六十三 | 副标题刷新入口的入边数三版齐了：501 `o0000OOo` 3 条 / 601 `OooOOo0` 4 条 / 623 `o0000O` 3 条，**没有一版是死方法**；501 的两处就在 `createCardRoot` 里，第三处是 `refreshSubTitle`。参见 E 组同号附节 |
| 附六十八 | 第 2 轮遗留的「本地设备表 `isOnline` 列」算不算第三类来源 | **不算，两端整条链都不可达**。601：`DeviceRecord.readCursor` 唯一调用方 `queryAllByUserId` 及 `insert`/`deleteByUserId` 全 0 入边，`getDeviceRecordDao` 只被这两个死方法调；全 82 dex 无 `getLocalStoredDevicesFromDB`/`…FromParcelFile`/`DeviceManagerStore` 三串。623：`_m_j/lp7.OooO0o`（文件/DB 二选一入口）**0 入边** → `OooO0oO`（DB 回落）→ `queryAllByUserId` → `readCursor` 依次只是死链内的 1 条；行→Device 只做 `Device.toggleOnline(record.isOnline==1)`，模块已守且模拟设备从不入库 |

### C. 其他入口

| 附 | 结论 |
|---|---|
| 附五十四 | 桌面小组件（`mamlwidget/OooO00o` = `TinyMamlUiDataManagerImpl`）的 `isOnline` 是**写侧**：`OooOoo(did, online)` 把值 `put` 进组件缓存 JSON 再写 MMKV + 发 `action.tiny.generator.device.info.change`，`optBoolean` 只是「值没变就跳过」的短路；唯一入边是合成 lambda `_m_j/q3g.run`，它 `iget-boolean Device;.isOnline:Z` 直接传进来（`blt.`/`miwifi.` 跳过）—— 与附四十七 读侧结论闭环，不是缺口 —— **写侧入口数见附七十六 订正（实为 3 处，其中 2 处写事件常量）** |
| 附七十六 | 订正附五十四：小组件缓存 `isOnline` 写侧共 3 个入口（两版同构）—— 601 侧字段驱动那条被 `blt.`/`miwifi.` 串成 AND 而恒不执行；`TinyGeneratorViewHolder.onStateChanged` 的 `event.dev_online`/`dev_offline` 两份支传 **常量 1/0**，与 `toggleOnline` 不同源，钩子守不住该缓存；模拟设备不产事件 ⇒ 非现行缺口 |
| 附七十七 | **结案 C 组最后两处 `env` CLOUD_ONLY**：环境测量设备卡的 `online` 是**纯云端 JSON 直读** —— 601 链路 `_m_j/jg4.parse`（2506 cu，method-id 分发器，先 `getString("content")` 再 `kotlinx.serialization` 解码，tag `EightPointZeroApi`，常量池含 `result`/`state_code`/`room_devices`/`devices`/`wifi`/`local`）→ 5 次 `env/OooO00o.OooO0o(key,json)`（`pm25`/`temp`/`hum`/`hcho`/`co2`，classes10 `@25d7fe/25d80c/25d818/25d824/25d830`）→ `OooO(json)`（65 cu）→ `optBoolean("online")` → `SelDevice.online:Boolean`；623 同构（`Companion.OoooOoo` 65 cu、`OoooO0` 87 cu、5 键 `@1097c0…@1097f0`、装 `EnvDevices(List×5)`）。`SelDevice.online` 只在构造器 `iput-object`（601 `@57ad38/@57ad3e/@57ad9e`）、之后只读 ⇒ 无第二写点、不经 Device 字段/属性仓库；模拟设备不在服务端名单 ⇒ **非缺口，不挂兜底**。残余风险：`online` 是可空 `Boolean`，消费侧若按 null 判离线，但当前无写 null 的路径 |
| 附七十八 | **E 组悬案结案：`_m_j/s1a.OooO00o`（6 参、返回 `_m_j/v1a`）全包只有 2 个 invoke 点，且都在 `fusion/MiJiaControlViewHostService`** —— ① `OooOOo0` |00cc（活路径）；② `computeSubtitleOutcome$fusion_control_service_release`（`4b5d0c`，首条 `4b5d26`）。`calls.tsv` 里 `computeSubtitle…` **一条都没有 = 0 调用者**，且 ① 体内已有同一调用的内联副本 ⇒ 纯函数**只有一条活入口**，不存在第三条未兜的渲染路径。同时发现平行兄弟 `control/card/ControlViewHostService.computeSubtitleOutcome$control_cards_release`（classes10 `4cbea8`）签名逐字相同但返回 `L_m_j/qp3` ⇒ 卡片侧是另一套结果包装、不与融合侧共用 s1a；卡片侧入口 `(DeviceInfo,View)V` 已被模块直挡，故其自算不影响结果。623 名字面同样只见于 classes14（卡片 host）/classes21（融合），calls.tsv 亦无条目 |
| 附七十九 | **E 组收尾：`BleDevice.isBeaconOnly` / `isMiioDevice` 不在任何在线态路径上** —— 两方法体各 3–4 cu，形如 `iget Device.model` → `invoke-static _m_j/u0g.Oooo0OO(String)I` → 同一分类结果与两个不同小常量比大小（`isBeaconOnly` |0007 跳 3、`isMiioDevice` |0007 跳 4）。`calls.tsv`：`isBeaconOnly` **1 次**、`isMiioDevice` **4 次**；调用者只有 `_m_j/a41`（3 次，`o0000o`/`o0000oO0`/`o0000oOO`）与 `MiConnectBleMatchActivity.onDeviceMatched`（BLE 配对页 1 次）。两者**都不在 online_readers 的 163/65/115 名单里**（grep 全空）⇒ 与在线态无关；且 `BleDevice.isOnlineAdvance()` 恒 true（附七十三），模拟设备走 BleDevice 时也不受这两个谓词影响 |
| 附五十三 | `Admin$Mico.isOnline` 不是云端读：`presence` 是本类声明的字符串枚举字段（`"online".equalsIgnoreCase(this.presence)`），写点只有 `expectOnlineAfterBind()`（current==false 时置 "online"），30 个调用点全在 `com/xiaomi/mico/**`，主壳不读 —— 工具原来把它算 CLOUD，本轮加 `ENUM_STRING` 口径；CLOUD_ONLY 601 7→6、623 5→4，两版到此每处都有结论 |
| 附五十二 | 623 的 `_m_j/pdf` = 601 的 `gy8`+`cy8` 合并版（日志 tag `Central-DevM`，静态常量 `OooO0oO=30000` 即 30s 节流）：`OooO0oO(String,Z)` 只收 `specV2Access && online` 的 did，`OooO0oo(JSONObject,Z)` 只把 `has("online")` 的值写进 `tf4.OooO0oO`（= 601 `qk2.OooO0o0`，`tf4.<init>` 初值 true）；`pdf` 只被 `tf4` 门面调用，模拟设备不在白名单里全程空转 —— 与 601 同结论，不是缺口。注意 623 另一个 `_m_j/qk2` 是 `ColorFilter` 类，不能按混淆名对号 |
| 附五十一 | 首页「环境测量设备」列表的 `online` 来自云端 `getEnvDeviceData`（`_m_j.j8a` + `_m_j.ss3` 的 NetRequest），解析成 `SelDevice` 后全包只有 `_m_j.ljd.onBindViewHolder` 一个消费点：`online==true` 文字 alpha 1.0、否则 0.3（图标却按 did 查本地 `Device`）—— 第四条设备级来源，模拟设备被选入后云端必给 false，属数据问题；兜点候选是纯函数 `env/OooO00o.OooO(JSONObject)` | —— **写侧见附七十七 结案（云端 content 直读，非缺口）** |
| 附六 | `nff.OooO0o` 的真身是 `getRemoteControlPropKey` |
| 附七 | `isPlainInstance` 反射挑方法时的两条静默坑 |
| 附四 | `scene.bridge.OooO00o` 的三条出口 |

### E. 融合卡片「一点开就离线」（v606–v630，当前主线）

按「先在真机上看到什么 → 再一层层往回挖」的顺序排：

| 附 | 回答的问题 | 一句话结论 |
|---|---|---|
| 附七十二 | 601 `createCardRoot` 与 623 是不是同一份逻辑；按钮那行字按什么选 | **是同一份**：752 cu 主体 + 18 cu switch data，逐段同构（同一套 pad 算法、同一套「pad 不同就丢壳」、复用壳只清容器 + 重刷按钮文案后 return）。两版同位字段：壳 `.ooOO`/`.o0oOo000`、壳 pad `.o00O0O`/`.o0Oo0OOO`、pad `.Oooo0OO`/`.o0OOoOo0`；同位资源：容器 `0x7f0b0ef8`/`0x7f0b0e70`、按钮 `0x7f0b15af`/`0x7f0b14f1`。订正附七十一 两处：复用壳读的是**字段**不是方法；按钮文案按**第一个 Z 形参**选（Z1==0 → "More operations"，601 `0x7f0c0536` / 623 `0x7f0c0526`；Z1≠0 → "Turn on remote control"，601 `0x7f0c14ab` / 623 `0x7f0c145a`），与 pad 无关。复用壳分支不刷副标题，正确性全压在 `OooOOo0`/`o0000O` 上 |
| 附七十一 | 623 `createCardRoot` 里 `.DO`/`.RR` 有没有像 601 那样记反；那张卡到底怎么被刷 | **没记反**：`OooOo00.DO`=`0x7f0b1d27`（18sp 加粗，bc3/bc4 一致）是标题、`.RR`=`0x7f0b1e07`（13sp/`maxLines=1`）是副标题、`.cm`=`0x7f0b14f1`（17sp/48dp）是「遥控」按钮条。补全 623 `createCardRoot`（698 cu/240 指令）全图，并订正旧记「`|0040` 无条件刷副标题」——那是 `cm.setVisibility(0)`。新记一条**复用旧壳**分支（`o0oOo000` + `o0Oo0OOO==pad`，日志 `createCardRoot reuse shell`，601 也有该串）。模拟设备走 `d:` 分支 → 副标题由 `|00d2` `o0000O(info,device,root)` **每卡无条件刷**，与我们的挂点重合；非 `d:` 的 `c:` 融合卡才只在标题空时兜底 |
| 附七十 | 601 融合卡那两个 TextView 谁是谁；`OooOOo0` 的在线判定是不是 spec 相关 | **`0x7f0b1e10` = 标题（18sp 加粗）、`0x7f0b1ef5` = 副标题（13sp `maxLines=1`）**，按 `aapt2 dump xmltree` 的 b33/b34 几何定死；五处写点（`d:` 分支设备名、非 `d:` 分支类型串、非 `d:` 分支 `getTitle()`、`OooOOo0`、JSON 标题/副标题）全部归位，附六十六 的「7f0b1ef5 是标题」已行内订正。601 `OooOOo0` 的在线链末段 `_m_j/v6.Oooo(model)` = **`model.split(".")[1] == "car"`（车机白名单）**，不是 spec 缺失 → 模拟设备必判离线，**该门是 601 的必需项**。同时复核 601 JSON 副标题门与 623 同极（`areEqual` 相等返回 1 + `if-nez` 非零才跳 ⇒ 只有 FALSE 拼「设备离线」，`commonInfo` 缺失默认在线；`subTitle` 数组 ≥2 段时在线态不参与） |
| 附六十九 | 623 那对同形状的 JSON 刷新到底哪个写标题、`"设备离线"` 在什么条件下才拼 | **`o0000OO` 写标题（`"title".value` → `.DO`）、`o0000OO0` 写副标题（`subTitle` → `.RR`）**；后者 `commonInfo.isOnline` 经 `areEqual(v, Boolean.FALSE)` + `if-nez` 判定，**只有等于 FALSE 才拼 `getString(0x7f0c051d)`**，`commonInfo` 缺失 → null → 走纯文本分支（防御性默认在线）。`FORCE_JSON_ONLINE` 的生效点就是 `|0041` 那次判等；`o0000O`（融合面板入口）把同一个 0x7f0c051d 当第 6 个实参喂给纯函数 `OooO00o(ZZString;String;Object;String)` |
| 附六十七 | 501 的 `createCardRoot` 第二处刷新是不是也判「标题」、与 601 是否同构 | **完全同构**。第一道门 `gis.oOO00O(getId(),"d:",…)` = `startsWith$default`；`d:` 分支 icon `ahs.oo000o` + 标题空回落 `Device.name`，非 `d:` 分支 `utils/FusionIdUtils.OooO0O0`（未混淆）解类型 + `_m_j/te4` 出布局/标签。第二处 `0d1fac`（`016a`）门是 `TextUtils.isEmpty(getTitle())`（`.DS` 是**标题** TextView，类型标签走 `lP`）且传 `Device=null`（`v10`）——附六十三 措辞已在行内订正 |
| 附六十六 | 601 `createCardRoot` 两处副标题刷新分别在哪条路上、第二处的门判什么 | **第一道门是 `getId().startsWith("d:")`**（`urf.o000OO00`）：`d:`→复用分支（标题空回落 `Device.name`，`00dc` 带真 Device 刷副标题）；非 `d:`→`c:<type>.<id>` 融合卡（`vb8.OooooOo` 解类型 → sparse-switch 选布局），**门是 `TextUtils.isEmpty(getTitle())` 且刻意传 `Device=null`**（`0188`）。附六十三 的「副标题文本为空」措辞按此修正；模拟设备 id 恒 `d:` → `4b61a4` 不可达，623 缺这一支不构成落差 |
| 附六十五 | 623 卡片侧直挡只有 1 条入边，是不是「最薄一环」、要不要担心它 | **不用担心**。唯一入边在 `createCardRoot` `|0040`（`0ddbd8`，标题 setText 完紧接刷副标题，三版同构）；方法体内已串 `prop.online`（加强③）+ 副标题纯函数 + 自身直挡 **三重**，模块四个挂点里 3 个在这条链上。顺带排除：`createCardRoot` 里 `yxl$o00Ooo.XB` = `0x7f0c145a` = `string/d0c`「Turn on remote control」，不是副标题也不是离线文案 |
| 附六十三 | 501 的副标题刷新入口是不是死方法（附二十六 留下的「零调用」没复验过） | **不是**。`calls.tsv` 记 501 `o0000OOo(DeviceInfo,Device,View)V` **3 条入边**、601 `OooOOo0` 4 条、623 `o0000O` 3 条，三版都真被调用。501 的两处就在 `createCardRoot` 里（`0d1eba`/`0d1fac`，标题 setText 之后与副标题文本为空的分支），第三处是 `o000000o()`=`refreshSubTitle`（`0d688a`）。顺记两个坑：`StringsKt` 501=`_m_j/gis`、623=`_m_j/yas`；501 的 `c:env` 判「环境设备隐藏副标题」与 623 的 `d:` 门无关；601 第 4 条入边来自 `AbsMainGridItemHolder` 的 R8 合并 lambda 分发属正常 |
| 附六十二 | 那个 `replaceFirst` 是正则版还是字面版；`_m_j/ras` 能不能整体当「字面工具」；与模块 `stripDidPrefix` 语义是否一致 | **字面版**（`kotlin.text`）：`ras.o00` → `yas.o00OOO`(indexOf$default) → `yas.o00OOO00`(indexOf) + `replaceRange`，全链零 `java/util/regex`；Java 正则版签名是 `(String,String)String`，623 全包仅 1 处（`0x254d38`），可据签名分流。`ras` 自己带 `o00O0OO0`/`oo0o0O0` 两个 `toRegex`，不是纯字面门面。与模块 `stripDidPrefix`（`substring`，只剥一处）在现实输入上等价，唯 `"d:"` 独存时模块 null / 宿主 `""`，不可达 |
| 附六十一 | `ControlDataUtils.Oooo00O` 会不会把 `d:` 前缀带进 `getDeviceByDid`；623 配置变更重建对模拟设备是否空转 | **不空转**。它就是 `getId().replaceFirst("d:", "")`（`_m_j/ras.o0O0ooO`=`replaceFirst$default` → `ras.o00`，42 code unit，单次 `indexOf`+`replaceRange`）；601 无此类，故该剥前缀只 623 有。顺带钉住陷阱：`replace$default`（`o000oooO`）与它同签名，区别在 `replace` 有 StringBuilder+循环+OOM |
| 附六十 | 623 那道 `"d:"` 门到底是什么判断；模拟设备会不会被它挡住 | 就是 `info.getId().startsWith("d:")`（`_m_j/ras.oOO00O` = Kotlin `startsWith$default`，`$mask=2` → `ignoreCase=false` → 原生 `String.startsWith`，不是 commons-lang3）。**门判的是 `getId()`（`d:<did>` 复合串）而不是裸 did**：模块自造 did 是 `9` 开头，若把门误读成判裸 did，会得出「模拟设备被挡住、NPE 风险为零」的相反结论；实际 `d:9xxxxxxxxx` 命中门，重建路径可达、附五十九 的风险仍活着。同批把历史「零入边」结论全部回 `calls.tsv` 复核（`getOnline`、`computeSubtitleOutcome` 两版仍 0） |
| 附五十九 | `renderCardFromJson` 到底几处入边；第三处会不会也踩非空形参；623 是不是同构 | **3 处**（不是 2 处），第三处是渲染类自己的 `updateCardFromJson` 在 `applyOps` 抛错时的整卡重建兜底；但这条自己判空——`commonInfo` 为 null 就新造空 `JSONObject` 顶上去，所以「旧 schema 跑不通」只对首次建卡两条路成立。顺手纠正工具口径：`index.tsv` 第 2 列是 static 标志位，不是入边数 |
| 附五十八 | 601 到底有没有 `renderCardFromJson`；旧线自己读不读在线态；`commonInfo` 为 null 会怎样 | 有，就在 `MiJiaFusionDeviceRender`（classes11，PUBLIC FINAL，302 code unit，入边 3 处：2 处在 `MiJiaControlViewHostService`、第 3 处在 `updateCardFromJson`，见附五十九）；它整段没有 `isOnline`，只做 `getLayoutData` → `buildLine` → `attachItemSideEffects`（纯埋点 + `item.OooOOoo()` 刷新），所以旧线在线态仍只在 item 层（`BaseControlCardItem.OooOO0O()`），`getOnline(JSONObject)` 依旧零入边；且形参 `commonInfoData` 被 `Intrinsics.checkNotNullParameter` 钉死非空，而两处调用点传的都是可空 `optJSONObject("commonInfo")` → `commonInfo` 缺失时会在第 0 条指令 NPE，**「换旧扁平 schema 渲染」这条路实际跑不通**，`FORCE_JSON_ONLINE` 的 `common == null → continue` 不是缺口、不用补 |
| 附五十七 | 「`commonInfo` 缺失换渲染路线」是不是只有配置变更一种场景 | 不是。主建卡协程 `createCardDevice$…$onCreate$1.invokeSuspend` 的 `0037 if-nez $commonInfoData, 0056` 就在同一个分流：非空走 `createEmptyViewFromJsom`，为空走 `createCardRootFromJson` + `renderCardFromJson`。旁证：`tinyJsonMode` 两版都有 true 写点（601 `_m_j/p1a.onChanged` 00d5、623 `OoooO0` 007c，日志 `createView From Tiny Json start`），所以附五十六 的分流运行期可达、不是死代码；兜底要放更上游的 JSON 建卡入口，别只改 `OooOo0` |
| 附五十六 | `FORCE_JSON_ONLINE` 里 `commonInfo` 为 null 时跳过，算不算漏 | `MiJiaControlViewHostService.OooOo0()`（= `rebuildTinyFromCacheOnConfigChanged`）在 `0086` 按 `json.optJSONObject("commonInfo")` 分流：非空走 `OooO0o0`→`OooO0OO`（v631 两处挂点覆盖的那条），为空走 `createCardRootFromJson` + `renderCardFromJson(View,int,Device,topComponent,commonInfoData,titleAndChild,Resources)` 旧扁平 schema，在线态取 `commonInfoData.isOnline`。所以跳过不是漏判；要兜旧 schema 就改顶层 `commonInfoData`，**别造 `commonInfo`**（会让宿主换渲染器） |
| 附二十四 | 列表里正常、点开就写「设备离线」是为什么 | 副标题自己算了一遍：短路条件看 `DeviceInfo.mijiaParams`，模拟设备没有这份云端数据，短路失效 → `pid != 6` 把非蓝牙设备判成离线 |
| 附二十五 | 挂上去的钩子到底会不会被调到 | `tools/mijia_callgraph.py` dump 全部 dex 数每个方法的直接调用次数；175 处挂点 43 处有调用，27 处零调用逐个查明是间接调用 |
| 附二十六 | 501 的调用图和被截断的 dump | 单 dex dump 被截断到 36MB 会得出反向结论；501 其实与 601 同构（`createCardRoot` 里调 `o0000OOo`） |
| 附二十七 | 601 卡片还有第二条副标题路径 | `OooO0o0(DeviceInfo,I,Z,Z)` 体内直接调 `_m_j.np3` 拼副标题；同版查出 `DeviceInfo.getId()` 返回值带 `d:` 前缀 |
| 附二十八 | 形状兜底什么时候才该跑 | 按名挂上了就不扫形状，否则每轮刷一堆重复 SKIP（v617） |
| 附二十九 | 建卡标记为什么必须是栈 | 入口会嵌套调自己，单值 `ThreadLocal` 会被内层清掉，表现为「时好时坏」（v618） |
| 附三十 | 真正让副标题拼离线的总闸在哪 | 属性仓库里读 `prop.online` 恒为 null（模拟 did 没同步过），所以在读取入口直接回答 TRUE（v619） |
| 附三十一 | 在线属性有几个读取入口 | 两个：`(String,String)` 与 `(Device,String)`，后者要多一步取 did（v620） |
| 附三十二 | 属性仓库类名能不能硬编码 | 不能：501 是真名 `SmartHomePropManager`、601 是 `_m_j.y4f`；靠「外部类改名、内部类名保留」从构造参数反推（v621） |
| 附三十三 | 下拉控制中心的磁贴为什么不用管 | 磁贴读的是 `DeviceShadowEntity` 构造时的 `Device.isOnline` 字段，不走 `prop.online` |
| 附三十四 | 501 的体检页为什么会误报「核心 1/2」 | 判定只认「建卡+改参」这一条路；改成两条路占一条即算，判定抽成 `logic/OfflineGuardLevel`（v626） |
| 附三十五 | 还有没有第三条副标题路径 | 有：融合面板的 JSON 渲染。改用「从字符串反查」而不是「顺着方法追」，查出 `OooOOo(View,JSONObject)`（v627） |
| 附三十六 | JSON 建卡什么时候走、要不要放宽形状 | `createView` 按 did 是否 `d:` 前缀分流，模拟设备全走 JSON；六个挂点改「严格优先 + 宽松兜底」（v628） |
| 附三十七 | JSON 建卡里两个同形状方法谁写离线 | `OooOOo` 才是副标题（读 `commonInfo.isOnline`），`OooOOoo` 是标题；两者由同一入口相邻调用 |
| 附三十八 | 体检页那条「类尚未加载」是怎么回事 | 601 把 `ControlDataUtils` 整个改名，这一层从没挂上、一直靠 `DeviceApi.getDeviceOnline` 兜；改成显式 SKIP 且不登记侦察兵（v629） |
| 附三十九 | 501 的 JSON 建卡为什么一直没被覆盖 | 参数顺序和 601 相反（`o0000Oo0(JSONObject,View)`），形状一条都不命中，且这一支不走入口直挡（v630） |
| 附四十二 | 11.10.623 的包到手后，六个挂点还认不认 | 形状全在、**名字一个都对不上**；顺带修掉脚本只认一种参数顺序的毛病（v631） |
| 附四十 | 「设备离线」到底有几处会写 | 501 走 R 类静态字段、601 走内联字面量，两套机制都要扫；501 的 UI 写入只有融合 host 两处，均已挂钩（v630 附） |

### F. 首页卡片大小（v632）

| 附 | 回答的问题 | 一句话结论 |
|---|---|---|
| 附八十 | 模拟设备为什么切不了大/中/小卡片，三档怎么补 | `Device.getCardSize()` 只读 `comFlag` 第 6/11 位；大卡还要过 `isTinyMaxScaleAvailable` 的云端机型配置门；写入口打 `/v2/home/card_scale_set`，假 did 必失败。v632 用 `CardSizeHook` 接管读、解析、写三处，档位存 `SimDevice.cardSize`（**更正**：601 上写入口不是 `CardScaleApi`，该类名在 601 不存在，见附八十五） |
| 附八十二 | 真机诊断包里 card-size 钩子全 OK，为什么卡片还是不变 | 601 上 `Device.getCardSize` 与 `CardScale$Companion.OooO00o` 都挂上了（诊断包 `card-size` 组 3 条 OK/1 条 SKIP），但首页网格吃的是 `UIModel$DeviceModel.scale` —— 模型在 `getMemoryLatest` 里建好后不再重算。v634 直接 hook `UIModel$DeviceModel.<init>`，按模块档位改写 `scale` 字段；并在模块行菜单给出入口 |
| 附八十一 | 真机装了 v632 仍切不动，为什么？ | 静态三处挂点都在，但宿主首页的 `CardScale` 只在 `getMemoryLatest` 建 `UIModel` 时算一次，模块侧改配置不会让它重建；v633 起另把档位写进注入 Bean 的 `comFlag`，并让体检页报「X 大/Y 小/Z 中 + card-size 钩子状态」，先分清是钩子没命中还是首页没重建 |
| 附八十（菜单口径） | 长按菜单里的「設為大/中/小卡片」是怎么算出来的 | `EditMenuFactory$getEditAction$1` 先把选中设备的 `CardScale` 收成两张表，再按「有没有 Min/Middle/Max」分别决定三档项；灰不灰、出不出现都取决于能否解析出对应 `CardScale` —— 所以绕开 Max 的能力门是前提 |
| 附八十五 | 601 上 `CardScaleApi` 为什么永远 SKIP | 601 dex 里没有这个类（index.tsv 零行），只剩 `$setCardScale$1` / `$setCategoryCardScale$1` 两个孤儿 continuation；真写入口是匿名实现 `support.OooO00o.OooO00o`（7 入边，`OooO0O0` 2 入边），先过 `Home.getPermitLevel() >= 9`，不足直接 `return FALSE`，通过才由 `_m_j/jg2` 组 `/v2/home/card_scale_set`。623 才是 `support.CardScaleApi` 本尊（`OooOO0` 8 入边） |
| 附八十六 | v634 的 `UIModel$DeviceModel.<init>` 钩子覆盖全了吗 | 两版各有 3 个 `<init>` 形状，钩子只挂到 4 参与 6 参带 mask 两个；第 3 个是 kotlinx 序列化构造器 `(int, MainPageDeviceModel, List, CardScale, SerializationConstructorMarker)`，体内直接 `iput-object scale`，绕开被挂的那个 → 从 JSON 还原的模型不会被改写档位。当前首页刷新与 `copy()`（11 入边）都走已覆盖形状，故与「大小能改」不矛盾；真机若出现「还原后个别卡回中卡」先查这里 |
| 附八十七 | 卡大小钩子的 5 个形状能落到两版的真实方法上吗 | 能。`Device.getCardSize:()I` 两版都在（601 classes10、623 classes16）；601 的 `CardScale$Companion` 只有 `OooO00o(Integer,Device,Z)` 一个同形方法（名字直接命中），623 改成 `OooO0O0` / `OooO0oo` 两个，靠 `[oO0]{6,9}` 兜底且 `hookHits` 挂全部命中，不会漏；623 的 `CardScaleApi` 三条形状分别命中 `OooOO0`/`OooOOOO`、`OooO0Oo`/`OooOO0o`、`OooO0O0`/`OooOOo`/`OooO0o`/`OooOOo0` 共 8 个方法。601 唯一 SKIP 仍是本版本不存在的 `CardScaleApi`（附八十五） |
| 附八十八 | 623 上 `Companion` 那两个同形方法是什么关系，钩子为什么必须挂两个 | 不是重载也不是委托，是两条**并行入口**：`OooO0O0`（23 处入边，调用方全在 `feature.vm.repository` 五个仓库 + 编辑菜单/`EditOperations` + `_m_j/w31$OooO00o`/`_m_j/aag`/`_m_j/n1f`）走「先看 cardSize 整数再上卡门」；`OooO0oo`（1 处入边，唯一调用方 `data.HouseNormalRoomRepository$getMemoryLatest$uiModels$1`）是「门驱动版」，**函数体第一条指令就把 Integer 形参覆盖掉、全程不读**，且 device 为 null 直接给 `Max(false)`。601 只有 `OooO00o` 一个，且 `data` 包那个仓库在 601 上只调日志函数、不解析 scale |
| 附八十九 | 623 上 `data` 包那条老路径到底活不活 | 活。它是**子类覆写 + 父类引用虚调**：`data.HouseNormalRoomRepository extends feature.vm.repository.NormalRoomRepository` 覆写 `getMemoryLatest`，真实调用点是 `feature/vm/NormalRoomViewModel$1$state$1` 与 `$2` 两个协程（2 条入边全记在父类签名上），实例由 `HouseNormalRoomFragment` / `MultiDeviceFragmentV2` → `data.HouseNormalRoomViewModel$Companion$obtain` → `Repository$Companion.get` 建出来后当父类引用传进 VM。子类签名那 1 条入边只是协程自身重入 |
| 附九十 | 夜检提速：审计产物挪出 `/tmp` 做软链接缓存 | `/tmp` 每轮被清 ⇒ 每轮重跑两版离线审计。新增 `tools/mijia_audit_cache.py`，把审计目录放 `~/.cache/mijia-audit/aud<ver>`（stamp = apk 路径+大小+mtime），`/tmp/aud<ver>` 只留软链接；命中缓存 0.07s，重建 601 35s / 623 61s，产物与直跑逐字节一致 |
| 附九十一 | 「入口重复」还剩多少，能不能机器查 | 新增 `tools/mijia_entry_audit.py`：把每个 `setOnClickListener` 与它第一句真活对上号。37 个 ui 源 / 130 个入口 / 117 种动作，重复 9 组**全部良性**（一双开关共用一个方法、两页跳同一页）；导出/导入/回退/诊断包在监听器形式下已无残留重复 |
| 附九十二 | 「动态按钮看不见」这句话是错的 —— 入口审计口径修正 | 按 `.setOnClickListener` 定位、holder 回看 `R.id`，补 `arr[i].method()` 与两条噪声；入口 130→**142**、动作 117→124、重复 9→**12 组**（新增 3 组全良性）；复合按钮用「↳ 后续动作」区分，撤回附九十一 §三 的错误盲区表 |
| 附九十三 | 长按也算入口 —— 6 处长按补进来，动作带类名 | 补 `setOnLongClickListener`（6 处）、本类动作带类名、`Ui.*` 接收者放宽；148 入口 / 130 动作 / 13 组重复；发现首页行「长按」与 `deviceMore` 都进 `showRowMenu`（同菜单两个手势入口），选中态下点与长按都 `toggleSelect` |
| 附九十四 | 入口审计补「列表项 / 勾选」两种注册面 | 补 `setOnItemClickListener`×3、`setOnCheckedChangeListener`×6，跳过 `(null)` 解绑 2 处；取值噪声（`size/get/getString`）收进 NOISE；本地接收者（`dlg`）加「类.方法」前缀拆掉 `dlg.dismiss`×5 假重复；157 入口 / 141 动作 / 13 组 |
| 附九十五 | 入口审计补下拉（Spinner）并修匿名类两处误判 | `setOnItemSelectedListener` 8 处进统计（1 处 `(null)` 解绑跳过）；跳过 `new XxxListener()` 构造与 `void onItemSelected(...)` 声明；165 入口 / 148 动作 / 14 组；并记一条「字段写入侧无重复、重复都在面板层」的实测 |
| 附九十六 | 在线态「别的 key 写法」全集核查：`is_online` 等 9 种写法逐条落到背屏相机 / 控制中心 / 音箱 / 统计，首页链路**没有**第二套 key，读取器口径不需扩 | `is_online` 三条实质用途（`_m_j/vo2` 两个方法 = 背屏相机专用、`control` 两个 `onSuccess` = 控制中心在线表、`wn3` 13 参模型由 `bie.Oooooo` 建、唯一消费方 `control.OooOO0O`）；`online_status` 是统计上报；`deviceOnline`/`onlineStatus` 只是日志与更长的类名 |
| 附九十七 | 11.10.623 上同一件事：在线态「别的 key 写法」是否同构，首页链路有没有多一套 | **完全同构**。623 上 `is_online` / `online_status` 收敛到 `const-string` 后只有 8 个方法，落点仍是背屏相机（`_m_j/fo1.OooO0O0` → `BackScreenCameraPlayActivity.parseDeviceFromApiResponse$main_page_common_release`，与 601 `vo2.Oooo0oo` 逐条同构）、控制中心（`MijiaStateRequest` / `ControlViewHostService` / `_m_j/tlt` 返回 `ControlDataUtils$OooO00o` / `MiJiaControlViewHostService`）、音箱 widget（`SpeakerDeviceInfoEntity.parseFromJson`）、统计上报（`_m_j/fsr.Oooo0o`、RN `report.OooO0OO`）。`deviceOnline`/`onlineStatus` const-string 0 处。`JSON_KEY_CANDIDATE` 两版都不扩，这条线收口 |

### G. UI 收口（v635–v641）

| 附 | 回答的问题 | 一句话结论 |
|---|---|---|
| 附八十三 | 设备编辑页底部「取消 / 保存」两颗药丸为什么像黏在一起 | 不是没设间距，是 `space_8` 在 3x 屏只有 24px、深绿底上两个半透白药丸看不出缝；v635 改 `space_12`、v636 加到 `space_16`，字号/高度/圆角/底色一律不动。同页「HA 映射设置 / 再次应用映射到同型号」那对创建时 `topMargin=0`，v636 补 10dp；其余药丸本来就带 `SPACE_L`/`SPACE_M` |
| 附八十四 | 语音指令表页顶部那三颗（导出/导入/回退）与「更多」页重复，怎么收 | 只动入口不动数据：语音页撤掉三颗、只留「刷新」「生成语音指令表」，原位置留一行指路；「更多 → 导入 / 恢复上一版」先选范围（全部设备配置 / 语音指令表），转调 `VoiceRulesPage.importFromCenter()` / `rollbackFromCenter()`。导出/导入/回退各只剩一套实现 |
| 附九十九 | 一页里到底有几种药丸高度，谁能机器数出来 | 新加 `tools/pill_height_audit.py`（只数高度，不判对错）。v641 补掉「工厂最小高」与「LP 助手」两处漏判后：语音页 6 颗、体检页 6 颗（含 3 个动态挂法）全部 40dp，两页 12 颗同高。盲区照实写：跨类助手、字段转挂的认不出；宽度与间距一概不判 |
| 附一百 | XML 侧的药丸高度，工具以前全盲 | `pill_height_audit.py` 加 `--res` 扫 `res/layout`（认 Pill style / bg_glass_pill，dimen 会解析真值）。查出一处真不一致：型号库搜索行的外层行、输入药丸、搜索药丸三处仍是 `@dimen/control_h`（44dp），而注释写着 40dp，同页另外 8 颗早已 40dp —— 已改齐。另 18 颗 44dp（编辑页 9 / 批量栏 7 / 详情页 1）属 v532 旧分层，未动，留待单独拍板 |
| 附一百零一 | XML 药丸的 `wrap_content` 其实是 44dp | 药丸 style `Widget.MijiaSim.Button.Pill` 的 `android:minHeight=44dp` 会把 `wrap_content` 顶住，上一版把它们当成「待定」。工具改为解析 style 最小高、按生效高度分组：39 颗其实是 9×40dp + 30×44dp。顺带记清「全 App 压到 40dp」的真正杠杆是 `Ui.pillButton` / `themes.xml` / `dimens.xml` 三行 44，需先拍板 |
| 附一百零二 | `Ui.pillButton` 直接构造的 19 颗从没数过 | 工具第二轮扫 `Ui.pillButton(...)` / 局部 `pillButton("…")`，Java 侧从 19 颗变 **31 颗**：`40dp` 12 / `44dp` 16 / `38dp` 3。DeviceEditActivity 一页 44+38 并存（38 是行内次级动作，有意）；HaOverview 5 颗 `wrap_content` 实为 44（被 `Ui.pillButton` 最小高顶住）；HaSettingsSheet「测试连接」连 LP 都没设。40dp 真实覆盖率只有 12/31 |
| 附一百零三 | 44 写在四个地方，谁也不知道另外三个在 | `Ui.H_CONTROL` / `dimens.control_h` / `dimens.topbar_h` / 药丸 style 的 `minHeight` 各一份，第 4 处原本还是字面量 `44dp`。themes 改成 `@dimen/control_h`（视觉零变化），新增 `tools/check_control_height.py` 守四处同步（写回字面量也会提示）；不改值、不建议 40/44 |
| 附一百零四 | 基线里的「CLOUD 8」工具从没打印过 —— 每轮凭记忆核一项 | `online_readers` 有 `CLOUD` 桶但只 dump 两个子桶（CLOUD_ONLY / 字段与云端都读），合计一直不可复核。补印 `CLOUD 合计 N（= a+b+c）` 并在 `--json` 加 `cloud` 键，判据不动；首跑 601 8（5+1+2）、623 7（4+2+1）与基线吻合 ⇒ **查询问题不是数据问题**。c 的成员写实：`device/Device`、`XmPluginHostApi$1`（623 另含 `MiJiaControlViewHostService`）都另有已知兜法 |
| 附一百零五 | 设备图标只是一串 URL —— 换图标不用挂任何加载 | 宿主 601/623 都打包未混淆 fork Picasso（`com/squareup/picasso/mishop`，含 Content/Asset/File 三个 RequestHandler）⇒ `content://` 本来就能读；全包 `(String,ImageView)` 签名只有 1 个（音乐封面），设备图不在某个设置点上。v642：`IconStore` 存 `files/icons/<id>.webp`、Provider `openFile` 只读递 fd、`ensureIcon` 换 URL 并给缓存键加 iconId、编辑页加「设备图标」行 + `IconPickerActivity`（内置 1602 张按型号搜 / 相册）。内置包 PNG→WebP 16MB→3.2MB。盲区：插件页若走别的加载器不认 content://；宿主是否校验 icon URL 形态需真机 |
| 附一百零六 | 设备图标那串 URL 宿主认不认 —— v642 为什么画不出来 | **不认 content://**。601 全部 12 个 dex 的 78 个 `Device.getIcon()` 调用点里，能定位到画图动作的全是 Fresco `SimpleDraweeView.setImageURI`（不是 Picasso）；`_m_j.ni4.o0000oo`（中央助手）先 `startsWith("http")`、`_m_j.w41 / _m_j.jia.onBindViewHolder` 先 `startsWith("https://")`，不满足就 `setImageURI(null)` 或换 `res://` 占位图。v643 改成给 `https://icon.mijia-sim.local/<id>` 过门 + 新挂点 `IconDrawHook` 在 `setImageURI` 处换回本地 `content://`（挂库类名，不挂混淆的 `_m_j` 助手） |
| 附一百零七 | 「点重启」报成功、米家却还是旧样子 —— 到底是重启没生效还是配置没写进去 | **重启没生效**。旧命令把整段循环拼成 `... ; do am force-stop $p; done; echo 哨兵`，`am` 报错也只是 stderr，`;` 照样走到哨兵 ⇒ 模块一路报「已重启」，进程其实还活着。推理链：Hook 只认进程，冷启动一次就重读配置；「从最近任务划掉重开」有效而「点重启」无效，说明另一条路上进程根本没死。v644 逐包复查：`pm path` → `am force-stop` → `pidof` → `pm list users` 各 user 再停（分身/工作资料）→ `kill -9` → 再 `pidof`，按 MISSING/DEAD/ALIVE 汇总，ALIVE 直接报错列 pid |
| 附一百零八 | 设备列表页要同时装「模拟设备」和「真实设备」，两者数据源差在哪 | 模拟设备是本模块配置里造出来、注入宿主的；真实设备只有宿主进程知道，模块能拿到的唯一一份是米家进程自己写的 `files/realdevs.json`（`DeviceListHook` 采集段，含 did/name/model/homeId/shared，受 `realDeviceBinding` 总开关门控）。所以真实设备面板做成**只读清单**：模块不碰宿主数据库、不改真设备名称型号，只负责如实列出来；顶栏两段切换只切可见性，模拟设备那块的数据/筛选/批量/拖拽一概不重建。v645 落地：`tab_devices`→「设备列表」、`seg_sim/seg_real`、`sim_panel/real_panel`、`ui/RealDeviceAdapter`、`item_real_device.xml` |
| 附一百零九 | 真实设备列表怎么才和模拟设备长一致、家庭 / 房间筛选的数据从哪来 | 行样式差异源于两套各写各的 `item_*.xml`，v646 把 `item_real_device` 重写成 `item_device` 同构（64dp、`text_16` 粗体名 + 「真机」标签 + `text_13` 灰字）；房间筛选的数据前提是采集段把 `roomId` 落进 `realdevs.json`（旧清单无此字段，需装 v646 后回米家刷一次）；`homes.json` 只有家庭/房间名与顺序、没有设备映射，所以房间按设备自己的 `roomId` 分组；顶部两颗按钮就地覆盖到 34dp，不动 44dp 药丸 style |
| 附一百一十 | 型号库四排药丸压成两颗：范围循环换档、维度先问再选，动了哪些口径 | 范围三颗合成 `btn_scope_cycle`，点击 `(scope+1)%3`，固定文案 + 当前段 accent/BOLD 着色，条数撤出按钮避免字宽抖动；品牌/类型/子类合成 `btn_filter_cycle`，点击先弹维度选择（每项带当前摘要）再进老弹窗 `showBrandPicker`/`pickCategory`/`pickSubcategory`，有筛选挂 `· N` 转 accent，目录缺失时置灰；`filter_panel` 只剩数量/排序一行，收放动画口径不变 |
| 附一百一十一 | 「全部家庭有设备、点进家庭全空」的根因与改法 | 601 字节码确认 `Device`（继承 Object）字段表里没有 homeId/roomId，v646 写进去的 roomId 恒为空串；可用归属在 `Room.dids`（`classes11.dex`，带 `getDids`）——v648 让 `roomsArray` 一并写 `dids`，界面按 did → 房间 → 家庭补齐，并在渲染前覆盖空/不认识的 homeId，空态按「带归属设备数」分流提示 |
| 附一百一十二 | `Room.dids` 真有数据吗 —— `Room.parse` 与 `getDids` 的活跃度核对 | 601 `classes11.dex` 的 `Room.parse` 第一条指令就是 `const-string "dids"`，`0x008b` 判 null → `optJSONArray` → `new _m_j/grg(new CopyOnWriteArrayList())` → `iput-object Room.dids`（`field@58db`）→ 逐个 `optString(i)` 塞列表 ⇒ 解析路径必填 `dids`；但 `calls.tsv` 里 `Room.parse` 只有 **3** 处入边（多数 Room 走 DB/DAO），真正说明「手里的 Room 带名单」的是 `getDids` **84** 处、`setDids` **27** 处 —— v648 的假设成立；残余风险只剩「某次 getRoomList 返回的 Room 来自没落 dids 的旧行」，兜底仍是回米家重新归位一次 |
| 附一百一十三 | v649 两颗按钮收口：维度丸只写一个词、真实设备行去掉「真机」 | 维度丸不再写「品牌 / 类型 / 子类」全称：新增 `filterDim`（0/1/2）记住上次维度，正文 = `dim_brand`/`dim_cat`/`dim_sub`，有筛选挂 ` · N`（`filter_dimension_count` 改成 `%1$s · %2$d`），点开仍弹 `title_pick_dimension` 三选一并回写；`real_type` 标签与 `real_device_tag` 一并删除，真实设备行第二行直接 `real_meta`（型号 · 房间 · 家庭）；44dp/34dp/32dp 三档高度口径未动 |
| 附一百一十四 | v650 维度选择换形态：按钮下三行小卡，而不是系统列表 | 用户要「选项精简」指的是点开之后：旧 `AlertDialog` 三项带「· 全部品牌」摘要 + 标题 + 取消按钮。v650 换成锚在 `btn_filter_cycle` 下沿的 `PopupWindow`（`popup_dimension_menu.xml`，宽随按钮、行高 40dp、`bg_glass_popup` 底、当前 `filterDim` 行主色加粗），点行先 dismiss 再进维度多选；按钮正文回退成 `filter_dimension_label` 全称 + ` · N`，`filterDimName`/`title_pick_dimension`/`dim_item_fmt` 删除 |
| 附一百一十五 | 真实设备房间多了划不动、一划就跳型号库 —— 横向手势被整页滑动抢走 | `TabSwipeLayout.onInterceptTouchEvent` 只要横向位移超过 slop 且大于纵向 1.6 倍就 return true，`HorizontalScrollView` 里的房间 chip 还没开始滚就被截走，抬手方向决定切到上一个/下一个 tab（型号库）。AOSP 的 `HorizontalScrollView` 自己不会 `requestDisallowInterceptTouchEvent`，所以在 `MainActivity.freeHorizontalRows` 里补齐：递归给每行挂 `OnTouchListener`，`ACTION_DOWN` 时 `canScrollHorizontally(±1)` 为真才 `getParent().requestDisallowInterceptTouchEvent(true)`；内容不溢出时照旧让整页滑动切 tab。注意该方法在 `ViewGroup` 上，`View` 变量要先 `getParent()` |
| 附一百一十六 | v652 横向手势改在拦截层判定 —— v651 的 `OnTouchListener` 为何一场空 | 真因不是阈值也不是 `requestDisallowInterceptTouchEvent` 本身失灵，而是 v651 把声明挂在 `HorizontalScrollView` 的 `OnTouchListener` 上：chip 行里每颗 chip 都是带 `OnClickListener` 的 `TextView`，`ACTION_DOWN` 先被这个子 View 消费，`HorizontalScrollView` 不走到自己的 `onTouchEvent`，`OnTouchListener` 也就永远不回调 ⇒ 声明从未发出。v652 把判定上移一层：`TabSwipeLayout` 加 `blocked` + `hitsHorizontalScroller(ViewGroup,x,y)`，`ACTION_DOWN` 递归可见子树（跳过 GONE 页），落点命中 `canScrollHorizontally(±1)` 的 View 就整段手势不接管。附一百一十五一节末尾的「声明法」作废，只留 `freeHorizontalRows` 作为按在行内空白处的兜底 |
| 附一百一十七 | 真实设备换图标与卡片大小 —— 在取值处回答，不写宿主库 | 真实设备的 bean 由米家自己造，模块不能改它的字段（那是往宿主库里写）。601 反汇编：`com.xiaomi.smarthome.device.Device` 里 `getIcon()`/`getLogo()` 原型都是 `()Ljava/lang/String;`、`setIcon(String)`、`getDid()` 同在该类；图标改由 `RealIconHook` 在这两个方法的 `before` 里 `setResult` 假 https（`IconStore.url`），后段复用 v643 的 `IconDrawHook`。卡片大小不改宿主 `comFlag`，只把 `CardSizeHook` 三个读点（`getCardSize` / `resolve` / 首页 UIModel 构造）改走 `cardSizeOverride`：模拟设备读 `SimDevice.cardSize`（0 也是权威档位），真实设备读 `config.json#realCardSizes`，缺键返回哨兵 `NO_OVERRIDE`（`Integer.MIN_VALUE`，因为 0 = 中卡片不能当空值） |
| 附一百一十八 | 模拟设备列表的家庭 / 房间两级筛选（v654）—— 纯 UI，与真实设备同规则 | 真实设备那两排 chip 的数据来自 `realdevs.json`+`homes.json`；模拟设备这边全部读本模块自己的 `cfg.devices`：家庭取 `homeId`（空串 = 未归属，排在最后且不参与「只有一个家庭」的判定），房间取 `Consts.effectiveRoom(roomName)`，去重后按 `DeviceOrder.Layout#homeRank/roomRank` 排序 —— 与「房间视图」的组顺序同源。过滤放在 `DeviceAdapter.matches` 的最前面（先家庭、再房间、最后才是搜索词），`reloadKey` 拼上两个 id 让切 chip 一定重建列表；只有 ≤1 个真家庭时家庭行 `GONE`、房间 ≤1 个时房间行 `GONE`，选中项被删空则回退「全部」 |
| 附一百一十九 | 图标签名链（`icon-draw` / `real-icon`）在体检页没有专属项 | 体检页唯一按 group 名取数的地方是 `HealthCheck.java:754` 的 `"card-size"`；两条图标钩子只被 ⑧「钩子报告有没有 FAIL」泛判罩着 —— 挂不上会黄/红，但「挂上了却一次没命中」看不出来。601 字段表复核：`did`、`icon` 都在 `Device` 类自己的字段表里（plain dump 1783180 行起），所以 `RealIconHook` 反射读 `did` 成立，不必改走 `getDid()`。属可见性缺口、不是功能缺口，本轮只记录不改码 |
| 附一百二十 | 设备行行首图标与「筛选过的维度不再重复」—— 本地解码优先，云端只是兜底 | `ui/RowIcon` 三级取值：`iconId`（用户换过，`IconStore`）→ `model`（`assets/icons/<model>.webp` 内置 1602 张）→ `MijiaIcons.iconFor` 云端产品图交 `ModelIconLoader`；4MB `LruCache` + 2 线程后台解码、按 tag 核对防串图，取不到时 `INVISIBLE` 保行高。`Labels.meta(ctx,d,showHome,showRoom)` 与 `RealDeviceAdapter.setScope` 让「已筛到具体值的那一维」不再写进第二行（用户四条口径：具体家庭+全部房间→只写房间；双具体→都不写；双全部→都写；全部家庭+具体房间→只写家庭）。模拟设备行右侧 `online_badge` 删除。附一百一十七 的换图标/卡片大小已获真机回执确认生效 |
| 附一百二十一 | 真实设备「本地排序 + 本地重命名」—— 顺序与名字都只改本模块，不写米家 | `SimConfig` 增 `realOrder`（did 列表）与 `realNames`（did→别名），`toJson` 空表不写、`fromJson` 缺键即空；`RealDeviceAdapter.load` 按 `realRank` 稳定排序（未排过的排后面、保持米家原序），行内优先显示别名；`MainActivity.RealReorderCallback` 只接 UP/DOWN（`isLongPressDragEnabled=false`，按住 `real_drag` 才 `startDrag`），`clearView` 用 `mergeRealOrder` 把「当前可见行的先后」填回全序中属于可见集的那几个槽位，所以筛着房间拖也不会挤乱别的房间；重命名只写 `putRealName`，弹窗明说米家側不变 —— 与附一百一十七 同一口径：在显示处回答，不往宿主库里写 |
| 附一百二十二 | v656 `mergeRealOrder` 的基底选错 —— 第二次拖拽会撤销第一次（v657 已修） | `mergeRealOrder` 原本拿 `realAll`（本次加载的原始顺序）铺全序，只拖一次没问题；「先全部拖动、再筛房间拖动」时，第二次合并按 `realAll` 写回，把第一次的先后还原成加载时顺序 ⇒ 前一次静默失效。改法：基底换成 `cfg.realOrder`（只保留 `realAll` 里仍存在的 did），没排过的按其原顺序补到末尾，再把可见集所占槽位填成新先后。静态可判：问题不在拖拽、不在落库，只在「合并的方向」 |
| 附一百二十三 | v658：真实设备页三件事的证据链 —— 子设备（按键）判定、挪房间的宿主接口、筛选消失的两个真因 | 见正文：`Device.parentId`/`isSubDevice()`、`XmPluginHostApi.moveDevicesToRoom`、`cachedList` 读空即清空 |
| 附一百二十四 | v659：家庭/房间筛选整排消失的真因 —— `homes.json` 是唯一数据源，而它由米家归属扫描产出 | 见正文：`HomeScope`/`HomeAutoScanHook` 写盘时序、`realWithScope` 兜底 |
| 附一百二十五 | v660：`realCardSize` 的 -1 漏进 `Device.getCardSize()` 读侧 —— 「没设过」两套哨兵没对齐 | 见正文：`realCardSize` 返回 -1 / `NO_OVERRIDE=Integer.MIN_VALUE`、三个挂点照单全收 |
| 附一百二十六 | v660：多实体设备收成一行、逐键维护、主设备图标联动子按键；`HookReport.once` 命中可观测性 | 见正文：`realSubsByParent`、`applyRealIcon` 联动规则、`#hit` 行与体检 ⑧d |
| 附一百二十七 | v661：卡片大小整条交回米家；`Ui.list`「说明 + 选项」机型坑第三次踩；采集被转发开关门控 → 旧清单补不进 `parentId` | 见正文：`hostVerdict` 的 `comFlag` 让路、`HeaderListAdapter` 表头、`op=pingRealList` 一次性采集、`parentOfDid` 形状兜底 |
| 附一百二十八 | v662：`Ui.HeaderListAdapter` 表头被回收给选项复用 → 两种 view type 分开回收 | 见正文：`getViewTypeCount()=2` / `getItemViewType(0)=0`，为什么只改 `getView` 不够 |
| 附一百二十九 | v663：卡片大小四问（谁能设 / 米家改完怎么同步 / 为什么不能再整体让路）+ 移动房间 no-ack 的两层原因 + 按键折叠的手动父设备 | 见正文：`adoptHostSize`、`WRITE` 落 `realCardSizes`、插件通道 → 直连 `o0ooOO0`、`realParents` |
| 附一百三十 | v664：623 的 `(String)→Room` 有三个同形状（`o000OOO` 按 `Room.getId()`，`OoooOo0`/`OoooOoO` 按 `Room.getName()`），v663 按「第一个同形状」挑会落到按名字的那两个 → 房间 id 恒查不到 | 见正文：`classes25.dex` `0fcfa0` / `0c2204` 的 `TextUtils.equals(参数, getName())`、601 `i37.OooOOOO` 调 `getId()` 的对照，以及 v664 的 `roomById` / `roomInHome` 回验写法 |
| 附一百三十一 | v665：`op` 先 `toLowerCase()` 再与驼峰 `"moveRoom"` / `"pingRealList"` 比较 → 三条分支全是死码，「移动到房间」从未写进 cmd.json（界面只能报 no-ack）；另一处 `optBoolean("ok")` 读 Provider 从不会给的键 | 见正文：三处的调用点、Provider 的 `did.isEmpty()` 兜底路径、`realSplit` 撤回设计 |
| 附一百三十二 | v667：真实设备页界面收口（下拉胶囊 / 排序合并 / 底栏去胶囊 / 米家圆钮）+ 移动房间的真病根是「命令落进 `:plugin0` 子进程」+ 按键按名字自动归并 | 见正文：`inHostMainProcess()` 的判据与让路写法、`keyBaseName()` 正则与同房间约束 |
| 附一百三十三 | v670：整份备份到底漏了什么 —— `extras.voicecmd` 是转发命令队列，不是语音指令表；自定义图标 / 型号收藏 / 设备库源 / 手动 spec / 界面偏好全都不在包里 | 见正文：`ConfigBundle` 的九个键、`IconStore.listCustom/readBytes/saveCustom`、老包（无 `schema`）怎么降级、撤销快照为何只收字符串域 |
| 附一百三十四 | v670：真实设备页整段下线 —— 只读清单 + 换图标 / 卡片大小 / 别名 / 父子归并 / 拆行 / 移动到房间全删，界面、适配器、行菜单、24 个方法一起走 | 见正文：删的是「模块侧的改写入口」，转发真机（编辑页 `realDeviceBinding`）与配置里 `real*` 字段读取、钩子侧 `realIcons` / `realCardSizes` 读路径都不动 |
| 附一百三十五 | v670：「配置突然全没了」的机制 —— 没读到配置时内存是空配置，随便一个保存动作就会把空配置写盘，而备份因 `sLastWritten==null` 直接跳过 | 见正文：`ConfigRepository.sBlind` 与 `isBlindEmptyWrite` 写保护、空态文案怎么区分「真没有设备」和「没读到配置」 |
| 附一百三十六 | v671：「导入后仍为空白」的两处单点 —— 写只写 Provider（失败即什么都没存）、读把 Provider 的空串当成「0 台配置」从而跳过镜像 | 见正文：`writeConfig` 双写与返回口径、`readConfigWithSource` 的空串当 miss、`reloadLocked` 的镜像回灌自愈 |
| 附一百三十七 | v672：「导入失败：不是合法 JSON 或写入被拒」一句话兼三种失败 —— 文件读不出、JSON 坏了、结构不对，用户回报时无法区分 | 见正文：`ClipCandidate.problem` 的四条分支、`SimDevice.listFromJson` 逐条兜底、`lastConfigWriteReachedProvider` 区分「存本机」与「注入已生效」 |
| 附一百三十八 | v673：读配置的三处暗礁 —— 根兜底文件无条件优先、整份解析崩成 0 台还照收、写盘后无人回读 | 见正文：`SimConfig.parse(root).size()>0` 作为根兜底的准入门槛、`reloadLocked` 的逐条兜底、`commitImport` 的回读核对 |
| 附一百三十九 | v675：配置自检与修复 —— 四个通道各几台 + 落盘探针 + 一键写回，失败原因上界面 | 见正文：`core/ConfigDoctor.java`、`Consts.CALL_PUT_PROBE`、`ConfigChannel.providerPutError/lastPutError`、`ConfigRepository.adoptInMemory/lastSaveError`、`page_more.xml` 的 `row_config_doctor` |
| 附一百四十八 | v685：完整备份补齐全量 —— 自建场景镜像、已删设备墓碑、属性历史 | 见正文：`ConfigBundle`（`scenes`/`removed`/`history` 三键，schema 3）、`Consts.CALL_GET_SCENES`/`CALL_PUT_SCENES`、`ConfigProvider.FILE_SCENES`、`core/SceneTable`、`core/HistoryLog`、`hook/LocalSceneStore` 镜像与采纳 |
| 附一百四十七 | v683：同型号多台「各配各的」——`SameModelRemap` 与批量写入后的读盘核对 | 见正文：`SameModelRemap.planAll`、`filter`/`nameScore`、`HaMapBulk.applyManyAsync`、`HaCopySection.autoMatch`/`applyPlans` |
| 附一百四十六 | v682：映射入口自己把 spec 取回来（不再让用户手动点「在线取 spec」） | 见正文：`SpecRepository.forModelClick`、`DeviceEditActivity.fetchSpecThenRetry`、`loadJson` 大小写兜底 |
| 附一百四十五 | v681：spec 负缓存 —— 补全型号库却仍说「没有规格」 | 见正文：`SpecRepository.sMissing`、`importSpec`/`deleteSpec` 走 `invalidate`、`forModelRefresh` 三个入口 |
| 附一百四十四 | v680：导出前确认「真的有设备」—— 空备份比没有备份更糟 | 见正文：`exportGuardOk()`、`ConfigDoctor.scan()` 回报、`doExport` 入口拦截 |
| 附一百四十三 | v679：模拟设备卡片档位「模块优先」—— comFlag 自证循环让设置失效 | 见正文：`CardSizeHook` 的 `GET_CARD_SIZE`/`RESOLVE` 分流、`adoptHostSize` 只跟真 did、合并写准入放宽 |
| 附一百四十二 | v678：删除失败的三个真因 —— 对象身份查找、宿主整份回写、0 台覆盖 | 见正文：`DeviceActions` 的 did 兜底、`CALL_MERGE_CONFIG`、`ConfigProvider` 的 0 台闸、`writeConfig` 的镜像守护、冷启动补读 |
| 附一百四十一 | v677：Provider 0 台 + 镜像更新时改读镜像 —— 写盘失败不再让 15 台消失 | 见正文：`ConfigPreference.preferMirror`、`readConfigWithSource` 的镜像仲裁、`memoryOnly()` 的「未落盘」、`ConfigDoctor.repair` 的覆盖保护 |
| 附一百四十 | v676：写入失败说人话 —— Provider/镜像两头原文、剩余空间、64KB 探针、序列化 0 台拒绝落盘 | 见正文：`ConfigChannel.lastPutError/lastMirrorError/freeBytes`、`ConfigRepository.save` 的序列化闸门、`Ui.saveFail` 带出原文 |

### D. 工具与早期记录

| 附 | 内容 |
|---|---|
| 附四十一 | 每版发布前的两步自检：`check_version_consistency.py`（七件事：版本文件、changelog 首条、README 最近 5 版表、CHANGELOG 首行、两处文件头时间、repowiki 版本行、以及 `--apk` 时包内 `versionCode`）+ 离线防线跑一遍；写完在真机上验之前先过这两步 |
| 附六十四 | **六处挂点现在自带 `calls.tsv` 入边数**，零入边打 `⚠` 并在段末汇总「入边总账」，专治附二十六 那种「形状命中 ✓ 但没人调用」的假安全；601 六点入边 4/—/2/1/2/2+2（零入边 0），623 3/1/2/2/2/2+2（零入边 0）。顺记 623 卡片侧直挡 `o00000OO` 只有 1 条入边，是全表最薄一环 |
| 附五十九 / 附六十（工具口径） | **「零入边 / 死方法 / 调用几次」只能读 `calls.tsv`（`次数\t签名`），不能用 `index.tsv` 第 2 列** —— 那列是 `access & ACC_STATIC` 的 1/0 标志位（601 全库 546,100 个方法里只有 434,314 个 `0` 与 111,786 个 `1`；反证 `Device.isOnline()Z` 该列是 `0` 却被调 67 次）。已把历史结论回验：`MiJiaFusionDeviceRender.getOnline(JSONObject)Z`、`computeSubtitleOutcome$control_cards_release` 两版 `calls.tsv` 都仍是 0，真死方法；501 的 `o0000OOo` 零调用未复验（无 501 `calls.tsv`），且该结论附二十六 已自我推翻 |
| 附五十 | `_m_j/gy8` + `_m_j/cy8` 是本地中枢直控通道：`cy8.onReply` 解析 `appMsg/getDevList` 后只收「`specV2Access && online`」的 did 进可控集，`gy8.OooO0O0` 把中枢回报的 `online` 写进全局 `qk2.OooO0o0`（`isNetOnline` 的实现）—— 是通道级「中枢在线」，不是设备在线态，模拟设备不走这条，**不需要兜**；在线态来源收官为四条（字段 / 属性仓库 / 云端对象 / 通道级开关） |
| 附五十五（工具口径半节） | 新增 `JSON_WRITE`：同方法内同一个 key 寄存器「`opt*` 读 → 值只喂 `if-eq/if-ne` → `put` 写回」= 幂等短路，属写侧，不算云端读（601 `mamlwidget/OooO00o`、623 `TinyMamlUiDataManagerImpl.OooO0o0` 两版同形互证）；CLOUD 9→8 / 8→7，CLOUD_ONLY 601 6→5、623 4→4。同批补 `const-string/jumbo` 漏判（623 +3 个埋点 SDK 类，落 KEY_ONLY） |
| 附五十三（工具口径半节） | `STRING_CMP` 之前一律升 `CLOUD`，把「本类字符串枚举字段比等值」也算成云端读；补 `ENUM_STRING`（要求字段属本类，跨类比较仍留 CLOUD），两版只有 `Admin$Mico` 换桶 |
| 附四十九 | `BaseControlCardItem.OooOO0O()Z` 读 `controlCardData.commonInfo.isOnline`，fallback 到 `commonInfoData.isOnline`；13 条入边全在 `fusion/carditem/widget/*CardItem.OooOOoo()` 的离线置灰/隐藏逻辑里 —— 与副标题是同一个键，v631 已覆盖；唯一没兜的是 fallback 分支（`commonInfo` 缺失时副标题正常、按钮变灰），留两个备选兜底点 |
| 附四十七 | 桌面小组件的在线态其实也走 `Device.isOnline`；`"isOnline"` 字面量要同方法内有 JSONObject 或 `String.equals` 才算云端读。`WidgetDeviceEntity.isOnline` ← `isWidgetDeviceOnline` ← `Device.isOnlineAdvance()` ← `Device.isOnline` 字段，一圈全是同一个字段；`CLOUD_ONLY` 601 20→8、623 19→7，退出的 14 个是 Cursor 列名/序列化名/Intent 写出 |
| 附四十八 | `RE_CODE` 把 dexdump 的十六进制偏移当十进制，含 a–f 的指令行全被丢 —— 之前所有在线态统计少算约四成（601 类 274→361、FIELD 系 150→214；623 279→365、153→217）；`--calls` 交叉调用图后 `MiJiaFusionDeviceRender.getOnline` 全包零入边结案；字面量补 `INTENT_EXTRA` 身份 |
| 附四十六 | `mijia_online_readers.py`：按「谁在读在线态」分类 | 三条路 `FIELD` / `PROP` / `CLOUD`；601 111·96·20、623 115·102·19；623 属性仓库是真名；CLOUD 独占的是小组件/RN/MIOT 模型 |
| 附二十 | `mijia_dex_index.py` 的 `--class 'X*'` 与 `--contains`，以及 BrokenPipeError 修复 |
| 附四十三 | 详情页状态文字要不要接管 / 两个 `(String)Device` 到底查什么 | 详情页读 `prop.online` 与 `Device.isOnline`，两者都已守住；`OoooOo0`/`o0ooOoO` 是 5/7 号缓存取，调用者不在场景链上 |
| 附一 | 模块侧 hook 类索引（v471） |
| 附二 / 附三 | 601 适配现状实测汇总（v593）、`_m_j` 锚点静态排查（v595） |
| 附九十八 | `docs/HOOKS.md` 顶部索引与正文附节会不会悄悄漂移 —— **会**。本轮机器核对发现 3 节「正文有、索引里一个字没有」（附四十一、附八十三、附八十四），另有 `## 附：模块侧 hook 类索引` 与索引行的「附一」对不上号；新增 `tools/check_hooks_index.py`（中文数字回读、一行多编号、断号只提示、退出码可挂 CI），本次已补齐索引并新开 G 组 |

---

## 1. 设备管理类（把假设备塞进列表）

R8 把实现类名混淆掉了，但方法形状没变，所以定位靠「形状指纹」而不是类名。

| 目标 | 位置（11.9.705 实测） | 方法形状 | 用途 |
|---|---|---|---|
| 设备管理接口 | `_m_j.c67` | 声明 `getDeviceByDid(String)` / `getDeviceList(String)` 等 | 接口本身不能 hook（抽象方法），只用来识别实现类 |
| 实现类候选 1 | `_m_j.zxf` | 同上 | 已知名字，首屏直接挂 |
| 实现类候选 2 | `_m_j.ob7` | 同上 | 同上 |
| 实现类候选 3 | `com.xiaomi.smarthome.device.impl.OooO0O0` | 同名方法 + **一堆模糊名 getter** | 未混淆包里的实现；同时是 `_m_j.k87`（自动化那套 Kotlin 设备仓库）的实现 |
| 列表 getter（模糊名） | 上述类 | `Oooo0oO()` / `OoooO00()` / `o000000O()` -> `List` | R8 把名字改没了，只能按「无参返回集合」挂，运行时验元素 |
| 映射 getter（模糊名） | 上述类 | `OooOOO()` / `Oooo0()` / `Oooo00o()` / `Ooooooo()` -> `Map` | did -> Device，自动化「家居设备」页按 Map 遍历；复制返回，不动活缓存 |
| 子设备查询 | 上述类 | `getSubDeviceByParentDid(String) -> Collection` | Zigbee / BLE Mesh 子设备挂到假网关下 |

> 11-11 修正：之前 `looksLikeDeviceManager` 只认白名单方法名（`getDeviceList` 等），
> 于是 `impl.OooO0O0` 这种「getter 全被改名」的真仓库从未被挂过 —— 首页列表靠
> `Home.getDids()` + 老管理类还正常，但自动化选设备页走这个仓库，假设备就没了。
> 现在判定放宽成：**有 `(String) -> Device` 查询方法 + 任意无参返回 Collection/Map**，
> 没名字的 getter 一律走运行时元素类型校验（`APPEND_IF_DEVICE_LIST` / `APPEND_IF_DEVICE_MAP`），
> 空表则看泛型签名里有没有设备类型，签名不明就不动。

`hook/HookRegistry.java` 的两条路径：
1. **加速路径**：先按上表已知类名挂（覆盖当前版本，冷启动就能生效）；
2. **指纹路径**：钩 `ClassLoader.loadClass`，对每个新载入的类做 `looksLikeDeviceManager`
   （有没有 `getDeviceByDid(String)`、有没有返回 `Device` 集合的方法），命中就挂上；
   挂满 3 个类（`ENOUGH`）以后把所有 loadClass 钩子摘掉，不留长期性能尾巴。

> 米家升级把 `_m_j.*` 改名以后，第 1 条路会 SKIP，第 2 条码仍然能找到；
> 界面「实时调试」页会显示是哪一组黄了。

## 2. 设备 bean（造出来的假对象是什么类型）

| 类 | 用途 |
|---|---|
| `com.xiaomi.smarthome.device.Device` | 列表里的主 bean；按调用方声明的返回类型造 |
| `com.xiaomi.smarthome.device.api.DeviceStat` | 控制面板/统计用的 bean |
| `com.xiaomi.smarthome.device.MiioDeviceV2` | WiFi（miio）设备 |
| `com.xiaomi.smarthome.device.BleDevice` | 蓝牙设备 |

`hook/DeviceBeanFactory.java` 用反射按 bean 类型填字段（did / model / extra / token / mac /
online / propInfo / sort / parentDid），字段不存在就跳过（`XposedFieldSetter.setIfPresent`），
所以 bean 字段改名不会抛异常到米家。

## 3. 家庭/房间的 did 名单（**不补这里假设备永远不被请求**）

| 类 | 方法 | 说明 |
|---|---|---|
| `com.xiaomi.smarthome.homeroom.model.Home` | `dids` 字段 / `setDids(List)` / `setAllDids(List)` | 首页按 did 名单去设备管理里取每台设备 |
| `com.xiaomi.smarthome.homeroom.model.Room` | `dids` / `setDids(List)` | 房间维度同上 |

两个动作：
- **读侧注入**（`DeviceListHook`）：读到名单时复制一份、把假 did 追加进去；
- **写侧过滤**（`CloudSyncGuard`）：`setDids` 里把保留段 did 摘掉，
  保证假 did 不会落进米家本地 DB、被云同步当成真实家庭成员上报。
  复制返回是这一节的关键：直接 `list.add()` 会写进米家自己缓存的那份列表。

## 4. 控制面板（点开关不联网，走本地状态机）

米家的 spec 操作层 **没有被混淆**（属于对外 API），所以这一层签名是硬绑的：

| 类 | 方法签名（实测） | 挂钩动作 |
|---|---|---|
| `com.xiaomi.smarthome.device.api.spec.operation.controller.DeviceController` | `getSpecProperties(Context, List, Callback)` | 假设备命中 → 直接 `succeed` 本地值，`setResult(null)` 阻断网络 |
| 同上 | `setSpecProperty(Context, PropertyParam, Callback)` | 写进 `DeviceStateStore`，回写 `propInfo` |
| 同上 | `doAction(Context, ActionParam, Callback)` | 记流水 + `toggle` 类动作翻转对应属性 |
| 同上 | `subscribeProperty(DeviceStat, List, Callback)` | 订阅回调给当前值 |
| `com.xiaomi.smarthome.device.api.DeviceStat` | `getPropertyValue(int siid, int piid)` | 面板直接读的那一格 |
| `com.xiaomi.smarthome.device.api.Callback` | — | 结果载体 |
| `...spec.operation.PropertyParam` / `ActionParam` | — | 入参，含 did / siid / iid / value |

只挂 `DeviceController` 这一层，原生面板和插件面板都覆盖：
插件宿主内部也是 `getSpecDeviceController(did)` 拿同一个控制器，两层都挂会出现二次回调。

插件宿主实现类（`DeviceListHook` 的插件名单注入用到，共 6 个）：

```
com.xiaomi.smarthome.frame.plugin.host.IPluginHostApiImpl
com.xiaomi.smarthome.framework.api.provider.core.RnPluginHostApiProviderImpl
com.xiaomi.smarthome.framework.plugin.mpk.PluginHostApiImpl
com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTBaseJavaModuleTiny
com.xiaomi.smarthome.plugin.DefaultPluginHostApi
com.miot.provider.internal.impl.TinyPluginHostApiProviderImpl
```

## 5. 添加设备流程（按需合成所选型号，默认关）

### 5.1 数据流（11-10 真机 + dexdump/jadx 双证）

```
SmartHomeMainActivity
 └─ device.choosedevice.ChooseDeviceActivity          「添加设备/手动添加」，result 3
     └─ device.choosedevice.ChooseSubCategoryDeviceActivity  「选具体型号」，result 1003
         └─ device.ResetDevicePage                     「设备已重置」，Intent 带 extras ← 型号在这里
             └─ wificonfig.RescanWifiV2Activity         选网/重扫（实测只活 1.4s，带 result 退回）
                  → 真正出扫描列表的那一屏（12:06–12:09 那轮有 4 次 dispatchOnScan）
```

| 类 | 位置 | 说明 |
|---|---|---|
| `com.xiaomi.smarthome.device.DeviceScanManager` | 枚举单例，未混淆 | 扫描管理器；`dispatchOnScan(List)` 是**唯一分发出口**（遍历 `mListener` 调 `gua.onScan(List)`） |
| `_m_j.gua` | `void onScan(List)` | 回调接口；实现类实测有 `ChooseDeviceActivity`、`ChooseDeviceManually`、`ChooseConnectDevice`、`ChooseUdpDeviceActivity`、`BLEMeshBatchBindSelectActivity`、`_m_j.awf` —— 全在 `dispatchOnScan` 下游，不用挨个挂 |
| `device.ResetDevicePage` | classes10.dex | **型号来源①**：`showActivity()` 里 `intent.putExtra("model", pluginDeviceInfo.OooOO0o())`；`onCreate` 读 `"model"`，空则退 `"device_model"`，再退 Parcelable `"plugin_record"`。查不到本机插件记录会自己 `finish()` —— **所以能停在这一页的型号，本机一定有插件记录** |
| `device.choosedevice.ResetPageRoute` | classes10.dex | **型号来源②**：`EXTRA_MODEL = "extra_model"`（`@RouterUri("ResetPageRoute")`） |
| `device.ResetDevicePageScan` | classes10.dex | **型号来源③**：读 `"model"`，加载 `home.mi.com/views/deviceReset.html?model=` |
| `com.xiaomi.smarthome.smartconfig.PushBindEntity` | classes12.dex | 条目 bean。`static create(JSONObject, boolean)`（本版本方法名混淆成 `OooO0O0`，按 `(JSONObject,boolean)→PushBindEntity` 形状找）。**字段映射（构造函数逐条实测）**：`OooOo=PluginDeviceInfo`、`OooOoO=ssid`、`OooOoOO=bssid`(没有 bssid 键时改用 `mac`)、`OooOoo=router_bssid`、`OooOoo0=router_ssid`、`OooOooO=rssi`(String)、`Oooo000=did`、`Oooo00O=model`、`Oooo00o=public_key`、`Oooo0=token`、`Oooo0OO=sn` 末 4 位 |
| `_m_j.ol2`（`ChooseConnectDeviceAdapter`） | classes10.dex | 扫描列表适配器。`OooOOO0(List)` → 静态 `OooOOOO(List)` 预筛：`BleDeviceGroup/BleDevice/ScanResult` 有去重和 `n8h` 校验，**其它类型（含 PushBindEntity）原样通过** |
| `_m_j.em2.OooO00o(PluginDeviceInfo, Intent, boolean)` | classes10.dex | 「下一步」的总路由：按 pid 分派到 `ResetDevicePage` / `ScanBarcodeActivity` / `SmartConfigMainActivity` / `ConfigRouterStationActivity` / `ETHStationActivity` 等 |

### 5.2 「假条目不显示」的真凶（v8 已修）

`ol2.OooOOOO(List)` 对每个 `PushBindEntity` **无条件**执行 `pushBindEntity.OooOo.OooOO0o()`
（`OooOo` 就是那个 `PluginDeviceInfo`）。而 `create(json, force)` 在 `force=true` 时
**不检查记录是否存在**就 `new PushBindEntity(record, json)`，`record` 为 null 时字段就是 null ——
于是本机没装过该型号插件的条目会让**整张扫描列表在刷新时 NPE**，一条都不出。
这就是 v6/v7「`in=0 out=4 PushBindEntity 4 条` 记了、屏幕上却没有」的解释。

修法（`AddFlowHook.hasPluginRecord`）：按**类型**（`*PluginDeviceInfo`）找那个字段，
null 就丢弃这条目、只记原因，绝不塞进去。字段类型改名/不存在时按「说明不了什么」放行。

### 5.3 模块的做法

1. `install()` 同时挂 `dispatchOnScan(List)` 和三个向导页的 `onCreate`/`onDestroy`，
   把「他此刻选的型号」记进 `core/RequestedModel`（含现场合成的 did/token/mac，同型号复用不抖动）。
2. 派发时**先按请求型号**造条目，再补配置清单里启用的设备；两条都过 5.2 的记录校验。
3. 每个向导页 `onCreate` 额外记一条 `wizard` 调用日志，把 **extras 全量键值**（截断）写进去 ——
   `dumpsys` 只给 `(has extras)`，这条日志才是把键名钉死的证据。
4. 新抓到型号时由主进程立刻 `HookReport.publish()`，界面「正在请求的型号」当场可见
   （子进程上报的报告里没有这个状态）。

> 仍待实测（要真机）：
> 1. 三个键名里哪一个真是米家用的（`wizard` 日志一跑就知道，别再猜）；
> 2. 过完校验的条目在扫描屏到底显不显示（同一时刻截图对比）；
> 3. 点条目 →「完成添加」：米家会拿 `did/token` 走 miio 握手/云端绑定，本地假设备没人应答，
>    这一跳要不要拦、在哪拦（`_m_j.em2`、`DevicePushBindManager`、`IXmPluginHostActivity$DeviceFindCallback`）。
>
> `settings.scanInjection` 默认 false 不变；关掉时「界面写配置 → 首页列表注入」那条路照样能加出设备。

## 6. 面板 spec 解析（增强项，未实现）

| 位置 | 说明 |
|---|---|
| `_m_j.ge7#o00O0O(Device) -> SpecDevice` | 米家自己把 Device 解析成 SpecDevice 的入口 |
| `com.xiaomi.smarthome.newui.card.oo0o0Oo#OooO0o(String)` | 按 model 拿卡片配置 |

未知型号（米家本地没这份 spec）时，这两处需要自建 `SpecDevice` 才能画满卡片；
按 plan 属于增强项，当前版本的行为是：**型号有 spec 就正常，没有则面板读数来自配置初值**。
真机上如果确认「部分型号面板一片空白」，从这里开始做。

## 7. 拿 Context

| 位置 | 说明 |
|---|---|
| `android.app.Instrumentation#callApplicationOnCreate(Application)` | 第一优先，稳定 |
| `android.app.Application#onCreate()` | 兜底 |
| 反射 `ActivityThread.currentApplication()` | 惰性兜底（`SimContextHolder.get()`） |

## 8. 身份约定与云同步隔离

- 假 did：**9 开头的 10 位纯数字**（真实米家 did 是 10~11 位且不以 9 开头），
  判定函数 `Consts.isSimulatedDid`；
- `Device.extra` 里打标记 `mijiaSimulated=1`，作为第二重识别；
- token：32 位大写 hex，本地生成即可（miio 校验格式不校验内容）；
- 所有注入都走「复制返回」，不改米家自己的缓存列表和 `Home.dids` 字段本体。

## 9. 失败即降级

`hook/HookUtil.java` 的每个挂点都过 `HookReport.ok/skip/fail`，报告写进 Provider，
界面「实时调试」页按 FAIL → SKIP → OK 排序显示。
任何一处注入异常都在自己的 try/catch 里吃掉（`Log.e`），绝不冒到米家；
挂不上的类一律保留真实行为，不影响真机设备。

## 附一：模块侧 hook 类索引（v471）

上面各节记的是「米家侧被钩的点和形状」，这一节是「模块自己有哪些 hook 类、各自管什么」，
按职责分组，方便按功能找代码。类名都在 `app/src/main/java/com/mijia/devicesim/hook/`。

### 入口与调度（9）

- **XposedEntry** — 模块入口（`assets/xposed_init` 里写的就是这个类）
- **HookRegistry** — 钩子点调度（plan Phase 6「版本自适应」的实现处）
- **HookScout** — 侦察兵：盯住米家把类加载进来的那一刻，只做「发现」，不做「挂载」
- **HookSniper** — 狙击手：把一个「目标」解析成真的 Method 并挂上，且能说清楚是靠什么命中的
- **HookUtil** — 所有钩子动作的安全壳：任何一步失败都只记一条报告，绝不把异常抛回米家
- **SimContextHolder** — 拿米家的 Application Context
- **XposedFieldSetter** — 字段写入的类型对齐层
- **PageDevice** — 「现在这个页面上，用户看的是哪台模拟设备」
- **CloudSyncGuard** — 抗检测 / 防云端覆盖（plan Phase 6 的「云同步隔离」）

### 设备列表与家/房间（8）

- **DeviceListHook** — 设备列表注入（plan Phase 3）。两条路一起走，缺一条首页就不显示：
- **HomeRoomDeviceHook** — 新版首页（11.10.623 的 newui）房间设备列表的兜底注入。宿主按版本换：≤11.11.5xx 是 `homeroom.HomeManager`，11.11.601 起合并成 `homeroom.OooOo00`；出口形状从 `(Room)->List` 放宽到 `(Room[,x])->List`（601 的 `o0000O0O(Room, mq3)` 多一个参数），按形状扫、命中即挂
- **NormalRoomDeviceHook** — 首页房间 tab（feature.vm 这一套）的设备列表注入
- **FreqDeviceHook** — 「全屋」首页（`CommonRoomFragment`）设备卡片的注入点。出口按版本换：≤11.10.623 是 `CommonRoomRepository` 字段持有的频次仓库 `homeroom.OooO0o#Oooo00o(String)`；11.10.703 是 `_m_j.tv6#OooO00o(String)`；11.11.601 起两者都没了（前者主类被合并成 `feature.vm.repository.OooO0o` 且全是协程方法，后者退化成 lambda），落点是 `homeroom.o00Ooo#OooO0Oo(String)` —— 按 homeId 取家庭设备缓存，分享页与消息中心在用。出口识别必须「名字 + 形状」双重校验：601 的 `o00Ooo` 上有个同名静态方法 `OooO00o(o00Ooo)V`，只按名字会误挂（v592）
- **RoomDidsHook** — 房间 / 家庭设备 did 名单补假设备
- **HomeAutoScanHook** — 自动抓取「账号里所有家庭」的 did 归属（v349）
- **DeviceRemovalHook** — 米家侧删除/解绑反向同步（官方语义：删除 = 云端解绑，关联自动化失效）
- **DeviceBeanFactory** — 用反射造米家自己的设备对象。两个产物：

### 扫描页与添加流程（4）

- **ScanPageHook** — 「设备已重置 → 扫描中…」这一页（`RescanWifiV2Activity`）的注入
- **BleScanPageHook** — 蓝牙型号的「设备已重置 → 扫描设备」页（`ScanChooseBluetoothDeviceV2`）注入
- **AddFlowHook** — 「添加设备 → 扫描」这一步的注入（plan Phase 3 里驱动原生添加动画的那条路）
- **AddShortCircuit** — 「完成添加」短路：假设备被点开时不进入米家的真实配网，而是就地落成正式设备

### 控制面板与 spec（10）

- **SpecPanelHook** — 控制面板可交互（plan Phase 4 的核心）
- **HostApiPanelHook** — 设备详情页的数据层：插件 Host API（`XmPluginHostApi`）这一层
- **CardPropSyncHook** — 首页卡片快捷按钮 ↔ 详情页面板：双向同步
- **CardMoreActionHook** — 设备卡片「更多操作」：恢复米家原链路，只做观测（v134）
- **SpecCardReadStub** — spec 属性读的本地应答层，双路线并存：老的 `DeviceCardApi.OooOO0o(...)`（≤11.11.5xx）+ 新的 `SpecStateUpdater#updateState(...)`（v589 起，11.11.6xx 把外层 DeviceCardApi 合并掉了，`updateState` 是未混淆的订阅汇总入口）。谁先到谁接，整批不是模拟设备就放行。`updateState` 的 value 里除三段式 `prop.<siid>.<piid>`（`core/SpecKey`）外，米家还会**追加**一条遥控属性 key —— `nff.OooO0o(device.specUrn)` 名字骗人，返回值是「`recommended-standard` 服务里 `remote-controllable` 属性的 key」，两条都是 `prop.` 开头；接管后反射补回 `mPropSubscriber` 的 did→HashSet 登记，并按 `MiotSpec#remoteControlPropKey` 复刻那条追加，否则远程控制的回执到不了卡片（v590 登记、v599 补遥控属性）
- **SpecCardWriteStub** — spec 卡片的写闸口（v588）：`DeviceCardApi$SpecPropertyApi#setDeviceSpecProp` / `$SpecActionApi#setDeviceSpecAction`，融合面板与首页卡片的开关、模式键落本地状态机
- **SpecSubscribeStub** — 设备控制页（RN 插件页）的订阅应答层：`PluginHostApiImpl.subscribeDeviceV2`
- **SpecOverBleStub** — BLE 直连设备的「spec over BLE」本地应答层（小米智能门锁 4 Pro 这类新协议设备）
- **StdPluginRouteHook** — 标准插件路由兜底：让「没有专属 RN 插件的模拟型号」也能落到标准插件上。11.11.601 把 `StdPluginConfig` 整个类合并进 `standard.OooO0o`、方法名全部重排，所以 601 这条按形状 + 名字模式挂：候选 `(String,String)->ArrayList`、型号 `(String,String)->String`、白名单两个 `(String,String)->boolean`；老版本的三处挂法保留。**候选这一支必须用 601 的真名 `OooO0OO` + `strictOf`**：601 的白名单方法名恰好是老候选名 `OooO0oO`，若沿用老名字会触发「名字命中但形状不符 → 按名全挂」的兜底，候选钩子挂到白名单上并 `setResult(List)` 覆盖 boolean 返回值，米家侧转 Boolean 抛异常
- **RnPropInfoHook** — RN 详情页初始状态：用状态机的值重写 `Device.doGetConstants` 里的 `propInfo`
- **RnSpecHook** — RN 插件页（`PluginRNActivity`）的数据闸口：`MIOTSpec` 这个 NativeModule

### RN 插件页云端应答（2）

- **RnCloudStub** — RN 插件页的「云端应答」层：`MIOTService.callSmartHomeAPI(path, params, callback)`
- **RnDeviceCallStub** — RN 插件页的 JSI 应答层：`MIOTDeviceModuleCore.callMethodFromCloud / callMethodFromLocal`

### 本地自动化场景（11）

- **LocalSceneStore** — 「本地才有」的自动化场景登记表
- **SceneListLocalHook** — 让「只在本地成立」的自动化出现在米家「智能」tab 列表里（623 重写版，v134）
- **SceneMenuLocalHook** — 智能 tab 长按「本地自动化」也弹出重命名 / 复制 / 删除三个按钮（623 版）
- **ScenePickerListHook** — 自动化选设备页：把启用中的模拟设备真正塞进列表（v148）
- **SceneDetailGuard** — 本地模拟自动化不去拉云端详情 —— 保住「智能」tab 的长按多选
- **SceneDeviceStateHook** — 自动化编辑页「不在当前家庭 / 部分功能已失效 / 创建点不了」的根修复（v133）
- **SceneConfigHook** — 自动化触发条件的「设备必须有场景配置」补丁
- **SceneValidationHook** — 自动化编辑页校验码清零（v133）
- **SceneCreateLocalHook** — 11.10.623 的「创建自动化 → 保存失败」就地成功（v134）
- **SceneTcaDataHook** — 触发能力列表（TCA）的补数据层
- **SceneTcaSeedHook** — 11.10.623 版「可触发能力列表」的补数据层（TCA）

### 门锁与 BLE（6）

- **LockBleSimStub** — 假门锁的「虚拟蓝牙外设」应答层（只对启用中的模拟设备生效）
- **LockPasswordBypass** — 门锁「验证安全密码」UI 层绕过（仅模拟设备）
- **DevicePinVerifyBypass** — 门锁模拟设备「验证安全密码」**判断层**绕过（只碰模拟 did）
- **SecurityPasswordBypass** — 米家账号级「验证安全密码」弹窗绕过（仅模拟设备场景）
- **BleConnectStub** — 假设备的「本地蓝牙已连接」应答层（门锁这类要直连 BLE 的插件页）
- **BleGatewayStub** — 蓝牙网关「已连接」应答层：让走网关的假设备（子擎存在传感器、人体传感器 2……）

### HA 同步与小爱（3）

- **HaSyncWatchdog** — 「同步 HA 设备状态」跨进程请求的落地端（跑在米家进程）
- **HaUiSyncTrigger** — v361：HA 数据「主动刷新」的页面触发层
- **XiaoaiTextHook** — 小爱同学（手机端）语音文本捕获 PoC

### 红外抓码（1）

- **IrCaptureHook** — v469/v470 红外波形抓取（`logic/IrCommand` 负责拼命令）：挂 `ConsumerIrManager.transmit`，另挂 `IConsumerIrService$Stub$Proxy#transmit` 兜底 Binder 直连的 ROM；后台线程经 Provider 写 `files/ircap.json`，1.2 秒内同码去重、超 4096 段丢弃

### 探针（诊断页用）（4）

- **ActivationProbe** — 激活探针
- **HostApiProbe** — 详情页读属性到底走了哪条 Java 通道？
- **RnBridgeProbe** — 设备详情页是 RN 插件页（`PluginRNActivity`，跑在 `:plugin0`）
- **RnProviderProbe** — RN 插件的「Provider」层打点：JS 通过 `MIOTBaseJavaModule.getProvider(Class)。


## 附二：米家 11.11.601 适配现状（v593 实测汇总）

> **v603 更正**：本附二以及附三、附四里关于「601 场景/自动化编辑结构性无解」的结论**作废**。
> 那批排查是用混淆名去查类（`specscene.manager.OooOOOO` 之类）查不到就推成「被 R8 合并掉了」，
> 方法上走了反路。601 的真实情况与挂点见 **附八**。

601 对 501 是**激进 R8 合并 + 架构协程化**：dex 从 84 个/238 MB 压到 12 个/93 MB，大量未混淆类连类型描述符都消失；场景 / 房间这批业务类同时从「同步方法 + 单例」迁到「Flow + suspend」。判断某个 hook 在不在，不能只看类名 —— 下面这张表是反编译 `classes*.dex` 逐个核过的结果。

### 已适配（能用）

| 组件 | 501 落点 | 601 落点 | 处理 |
|---|---|---|---|
| 设备管理器 | `device.DeviceManagerImpl` | `device.impl.OooO0O0` | `KNOWN_MANAGERS` 第 4 位即命中，含 `getDeviceByDid` |
| spec 读汇总入口 | `SpecStateUpdater#updateState` | 同名未混淆 | v589 新增读路线，v590 修 specUrn 与订阅登记 |
| spec 卡写闸口 | `DeviceCardApi$SpecPropertyApi/ActionApi` | 同签名保留 | v588 已接管 |
| 标准插件路由 | `framework.plugin.standard.StdPluginConfig` | `standard.OooO0o`（整个类被合并，方法名全重排） | v591 按形状 + 名字模式挂；v594 候选改真名 `OooO0OO` + 严格形状（老候选名被白名单占用，会误挂） |
| 家庭 / 房间 | `homeroom.HomeManager` | `homeroom.OooOo00`；房间出口 `o0000O0O(Room,mq3):List` 多一参 | v591 扫描放宽到 1–2 参 |
| 全屋设备表 | `CommonRoomRepository` 字段持有的频次仓库 | `homeroom.o00Ooo#OooO0Oo(String)`（按 homeId 取缓存） | v592 重接；出口识别必须「名字 + 形状」双校验 |
| 场景 TCA 数据层 | `scene.dao.LocalDataResource` / `OooOO0` | 同名保留，`OooO(String,Continuation)`、`OooO00o(ArrayList,Continuation)` 形状完全一致 | 无需改动 |

### 挂空（601 上结构已不存在，需真机日志再定位）

| 组件 | 501 落点 | 601 现状 |
|---|---|---|
| 场景选设备解析 | `_m_j.dxe#OooOO0(String):Device` | `_m_j.dxe` 变成一个 RecyclerView ViewHolder，与场景无关 |
| 场景列表 ViewModel | `scene.ui.list.SceneListViewModel` | 合并成 `scene.ui.list.OooOOO0`，出口 `Oooo0OO` 不存在，整身改成 Flow |
| 场景设备选择 VM | `specscene.manager.SpecSceneDeviceListViewModel` | 合并成 `Oooo000`，只剩 `OooO0o():String` + 静态 lambda |
| 场景配置仓库 | `specscene.manager.SpecSceneConfigRepository` | 合并成 `OooOOOO`，缓存/远端方法名全变 |
| 场景详情选择 VM | `specscene.manager.TcaDetailSelectViewModel` | 合并成 `o00oO0o` |
| 场景操作单例 | `specscene.SceneOperationManager` | 主类消失，只剩匿名 lambda，静态方法拆散 |
| 场景配置表 | `specscene.manager.OooOOO#OooOOo0(Map,Map)` | 该类还在，但出口变成 `OooOOO0(Context,boolean,ArrayList×4,Pair,kef,boolean)V` 的模板批量入口 |

### 结论与影响面

- **设备控制主路径（首页卡片 / 详情页 / 融合面板 / 房间视图）在 601 上是完整的**，上面「已适配」那六行覆盖了它。
- 挂空的都是**场景 / 自动化编辑**相关：给模拟设备建自动化时，设备选择页可能选不到、场景卡片可能显示设备缺失。不影响已有设备的控制与状态回传。
- 这类点位必须靠真机日志定位（哪个页面、点了什么、日志里 `HookReport` 报了什么），纯静态推断容易挂到同名无关方法上 —— v591 的 `OooO00o(o00Ooo)V` 就是这么踩到的。所以 `HookSniper` 在 v593 加了 `Shape.strictOf`：名字在但形状全变时宁可不挂，也不按名兜底。

## 附三：`_m_j` 锚点与场景仓库的静态排查结论（v595）

附二只覆盖了 `com.xiaomi.*` 稳定类的锚点。剩下 17 个挂在 `_m_j.*` 上的点位当时没查，这里补齐 —— 因为混淆名跨版本会被**复用到完全无关的类**上，一旦「类名命中 + 方法名也恰好命中」就会挂到别人身上。

### `_m_j` 系锚点在 601 的实测状态

17 个挂点里 13 个的类在 601 直接不存在（`findClassQuiet` 返回 null，走 skip/await，无风险）。剩下 4 个「类名还在」的全部是 R8 重名巧合，**没有一个能挂上**：

| 锚点 | 501 语义 | 601 同名的实际是什么 | 是否误挂 |
| --- | --- | --- | --- |
| `_m_j.dxe` | 场景选设备解析 `OooOO0(String):Device` | 只剩 `<init>(View)V` | 否，无 `(String)` 方法 |
| `_m_j.awe` | 保存结果 lambda（`invoke`） | Jackson 的 `BeanPropertyDefinition` 一族 | 否，无 `invoke`，`OooOOo(PropertyName)Z` 参数类型也对不上 |
| `_m_j.aag` | 首页造卡 `OooO0o(Device,boolean,int,Object)` | 只剩 `invoke(Object)Object` + 一个 `<init>` | 否，参数个数与名字模式都不匹配 |
| `_m_j.osf` | 详情构建 `Oooooo(String,String,JSONObject)` | 只剩 `<clinit>()V` | 否，无方法可挂 |

结论：`_m_j` 系在 601 上**全部静默失效但不误挂**。这个「不误挂」是靠 601 恰好没长出同形状方法，不是设计保证 —— 所以这四个点位的 `hookOptional`/`hookDeferred` 语义要保留（挂不上只记 SKIP），不能改成 `hook`（会刷红体检）。

### 场景仓库 `specscene.manager.OooOOOO`（原 `SpecSceneConfigRepository`）

整身方法表扫完：**没有任何同步的「取配置列表」出口**，全是 `(…,ContinuationImpl)` 的 suspend 方法，返回 `Object`/`Serializable`。唯一的同步静态方法 `OooOo0o(Home, Set): ArrayList` 反编译后确认是**把 did 集合按类型分类计数**（`_m_j.v6.Oooo`/`o000oOoO`/`OoooOOO` 三个判定 + `split(".")` 取 `insight`），不是设备列表出口。其中 `Oooo(String)` 就是 `model.split(".")[1] == "car"`，判车类设备 —— 见附二十四的勘误。

同理 `specscene.manager.o00oO0o`（原 `TcaDetailSelectViewModel`）里那个同步的 `OooOO0o(List, je6): ArrayList` 是**把 `List<t14>` 按 `wzf.OooO0o` 分组、用 `je6.invoke(key, name, wrapper)` 转成选项**的纯映射函数：

```text
for (t14 item : list) {
    wzf w = item.OooO0O0;
    if (w.OooO0o <= 0) { out.add(item); continue; }   // 无分组 key 直接塞
    group[w.OooO0o].add(item);                         // 按 key 归组
    out.add(je6.invoke(w.OooO0o, w.OooO0oO, w));       // 转成选择项
}
```

它只处理「已经在那份 List 里」的设备。上游拿不到模拟设备时，挂在这里也补不出条目 —— 要补就得自己造 `t14` 与 `wzf` 实例并写混淆字段，成本高且没有真机可验证。

**所以 601 的场景/自动化编辑在静态层面确实没有可靠注入点**，不是没找到，而是这一版把入口全挪进了挂起函数链。这条结论写在这里，避免下次再重复挖一遍。

## 附四：`scene.bridge.OooO00o` 的三条出口（v597 补查）

附二、附三都把 601 场景系判成「无同步注入点」。v597 把 129 方法的场景桥接合并体 `scene.bridge.OooO00o` 里剩下的三条可疑出口也读完了，结论不变，但把语义记下来免得再挖：

| 方法 | 形状 | 实际做什么 |
| --- | --- | --- |
| `Oooooo` | `(String)Device` | 只有 5 条指令，纯转发到 `_m_j.ni4.o00000OO(String)` |
| `o000O00O` | `(String)Device` | 读静态 `_m_j.aff.OooO00o:_m_j.zef`，再转发 `zef.OooOOOO(String)` |
| `o0000O0O` | `(String)List` | **按 did 反查引用它的场景**，不是「按场景取设备」 |

`o0000O0O` 反编译后的语义（入参是 did，出参是 `List<SceneInfo>`）：

```text
ArrayList all = _m_j.n6e.OooO0O0().OooO00o;        // 全局场景缓存
if (TextUtils.isEmpty(did)) return out;
for (k1e scene : all) {
    long t = scene.OooOoO;                          // LAUNCH_TYPE 的数值
    if (!(1000 <= t && t <= 1003)) continue;        // 只看「按设备触发」那几类
    for (y0e trigger : scene.Oooo0oo) {             // 触发项
        if (trigger.OooO00o != LAUNCH_TYPE.DEVICE) continue;
        if (trigger.OooO0OO == null) continue;
        if (!TextUtils.equals(trigger.OooO0OO.OooO00o, did)) continue;
        out.add(n6e.OooO0Oo(scene)); break;
    }
    for (x0e action : scene.Oooo0oO) {              // 动作项
        String s = (String) action.OooO0oO.OooO0Oo;
        if (TextUtils.isEmpty(s)) continue;
        if (!s.equalsIgnoreCase(did)) continue;
        out.add(n6e.OooO0Oo(scene)); break;
    }
}
```

方向和场景编辑页要的正相反 —— 它给 did 找场景，而编辑页要的是给场景找设备。挂它顶多能让「删除模拟设备」时提示「有 N 个场景在用它」，与「让模拟设备出现在可选设备列表里」无关。

两个 `(String)Device` 转发同理：只在「已经拿到 did、想换成 Device 对象取名字/图标」的路径上有用，不改上游列表就补不出条目。三条都不作注入锚点。

## 附五：501 / 601 双版本锚点对账（v598）

附二到附四都只看 601。v598 把 501 的 dex 索引也建了起来（`hookapk/dex/` 84 个 dex，861,892 行），于是可以反问一个更该问的问题：**v589 以后新加的 601 专用分支，在 501 上会不会被误触发？**

### 601 专用锚点在 501 上的身份

| 601 锚点 | 在 501 上 | 风险 |
| --- | --- | --- |
| `framework.plugin.standard.OooO0o`（`CL_CONFIG_601`） | 类不存在 | 无，走 skip |
| `homeroom.OooOo00`（`CL_HOME_MANAGER_601`） | 类不存在 | 无，走 skip |
| `homeroom.o00Ooo`（v592 频次落点） | 类不存在 | 无，走 skip |
| `specscene.manager.OooOOOO` | 存在，但是另一个类 | 无，代码没挂它 |
| `scene.bridge.OooO00o` | 存在，只有 1 个方法，不是场景桥接 | 无，代码没挂它 |

结论：两套锚点并行挂、靠类与形状自适应的做法是安全的，**501 上不会误入 601 分支**。

### `SpecStateUpdater` 在 501 上也有 `updateState`

v589 的读路线二按名字 `updateState` 挂 `SpecStateUpdater`，一度怀疑这只在 601 存在。实际 501 上也有：

```text
updateState(Ljava/util/Map;JL_m_j/z51;)V
updateState(Ljava/util/Map;L_m_j/z51;)V
```

只是 501 的 `SpecStateUpdater` 还是「每台设备一个实例」的旧形态（`<init>(List, OnStateChangedListener)`），另有静态 `OooO00o(List, SpecParamFilter, Map)V`。**两条读路线在 501 都能挂上**，不是假红。

### 三处真会记 FAIL 的挂点（v598 已修）

`HookSniper.mount` 记 FAIL 的条件是「类存在 + `resolve` 没命中 + problem 为空」，典型场景就是**名字不在、形状有兜底、正则又精确**。这类锚点跨版本被 R8 挪走是常态，记 FAIL 会白刷红体检：

| 挂点 | 501 上是什么 | 601 上是什么 | 修法 |
| --- | --- | --- | --- |
| `SceneCreateLocalHook` → `_m_j.x0p` | 长按监听器，只有 `<init>(j1p,int)` / `onLongClick(View)Z` | 类不存在 | `hookOptional` |
| `SceneTcaDataHook` → `specscene.manager.OooOo00` | lambda，只有 `<init>(ZZ,List,String,Ref$ObjectRef)` / `invoke()` | Flow 收集器，只有 `<init>(FlowCollector)` / `emit(Object,sm3)` | 循环两个候选类、各自 `hookOptional` |
| `BleGatewayStub` → `PluginHostApiImpl#setCurrentDid` | 无此方法（有 10 个 `OooO0o(String)` 形态的混淆方法，一个都不叫这名字） | 无此方法 | `hookOptional` |

这三处**都不会误挂**（名字正则精确、形状也对不上），只是报告难看。改完以后，501 与 601 上普通 `hook` 已经没有「类在、名不在、正则精确」的组合。

### 601 `standard.OooO0o`：两个 boolean 都是白名单判定

v594 只定性了 `OooO0oO(String,String):Z`。v598 反编译了另一个 `OooO0o(String,String):Z`，两者结构几乎一样，只是取串的路径不同：

```text
OooO0o(arg0, arg1):
    c = anf.OooO0O0(arg0)              // category int
    s = anf.OooO0Oo(c, arg0)           // category -> 串
    list = OooO0Oo(c, s, "model_list", arg0)
    return list != null && !list.isEmpty() && list.contains(arg1)   // catch: log "get isWhiteListContained err: "

OooO0oO(arg0, arg1):
    s = anf.OooO0o0(arg0)              // 直接取串，少一步 category 映射
    list = OooO0Oo(0, s, "model_list", arg0)
    return list != null && list.size() > 0 && list.contains(arg1)   // catch: 只 printStackTrace
```

所以白名单钩子在这两个方法上各挂一次是**正确**的 —— 601 把白名单判定拆成了「按 category」与「直接」两条入口。

## 附六：`nff.OooO0o` 的真身 —— `getRemoteControlPropKey`（v599）

`SpecStateUpdater#updateState(Map,JL_m_j/b80;)V`（601，`classes10.dex`）的实际流程：

```text
if (map == null || map.isEmpty()) { if (cb != null) cb.onSuccess(new ArrayList()); return; }
u0g.Oooo0oO() -> y4f;  y4f.Oooo(this)                  // 注册到全局状态中心
HashMap out = new HashMap();
for (String did : map.keySet()) {
    Collection s = (Collection) map.get(did);
    if (s == null) s = new HashSet();
    else if (!(s instanceof HashSet)) s = new HashSet(s);   // ★ 先复制成 HashSet
    Device d = o00oO0o.OooO0Oo.OooO0O0.getDeviceByDid(did);
    if (d != null) {
        String rk = nff.OooO0o(d.specUrn);                  // ★ 返回值是属性 key，不是 urn
        if (!TextUtils.isEmpty(rk)) s.add(rk);
    }
    out.put(did, s);
}
mPropSubscriber.OooO0O0(out);                               // 传这份新 map
yu4.OooO00o(out, ts, dataSource, filter, cb);               // 真正干活
```

`_m_j.nff#OooO0o(String):String`（同 `classes11.dex`，tag `SpecUtils`）的三步：

```text
if (TextUtils.isEmpty(urn)) return "";
SpecialDevice sd = o0O0O00.OooO0o0(urn);                    // urn -> spec 实例
if (sd == null) { log("getRemoteControlPropKey specInstance is null "); return ""; }
for (Service sv : sd.getServices().values()) {
    if (!"recommended-standard".equals(sv.getTypeName())) continue;
    for (Property p : sv.getProperties().values()) {
        if (!"remote-controllable".equals(p.getTypeName())) continue;
        return "prop." + sv.getIid() + "." + p.getIid();     // 形如 prop.2.1
    }
}
return "";
```

三点结论：

1. **名字骗人**：入参是设备的 `specUrn`，返回值是一条 `prop.<siid>.<piid>`。判断依据是异常分支的日志文案 `getRemoteControlPropKey specInstance is null`，以及拼接点前一次 `StringBuilder.append("prop.")`。
2. **它不是噪音，是补偿**：`updateState` 的入参 map 只带调用方关心的属性，米家在这里给每台设备补一条「遥控」属性订阅，保证远程控制的状态回执能回来。模块接管后如果只传剔除过的 `ArrayList`，这条订阅就丢了。
3. **value 的元素是字符串**（`Collection<String>`），不是 `SpecParam` 对象 —— 所以 `restoreSubscribe` 那边按「单 Map 参数 + void」反射调用是成立的，真正要补的是 `HashSet` 复制与这条 key。

模块侧对应实现：`MiotSpec#remoteControlPropKey()` 用 `typeSegment()`（取 urn 第四段）比对 `recommended-standard` / `remote-controllable`，拼同样的 `prop.siid.piid`；`SpecCardReadStub` 在接管时按 did 构造 `HashSet` 并并入该 key。注意 `remote-control` 与 `remote-controllable` 是**两个不同的短名**，官方 spec 里更常见的是前者，所以这一条多数情况下算不出来、返回空串即是正确行为（不补也不影响，只是少了米家原本那条补偿）。

### 附六补：11.11.501 上的同一步，以及一个会静默写错的地方（v600）

501 的 `SpecStateUpdater#updateState(Map,JL_m_j/z51;)V`（`classes16.dex`）流程与 601 逐句对应：

```text
u0g/smarthome$state.SmartHomePropManager.OooOoO0().Ooooo00(this)   // 注册监听
HashMap out = new HashMap();
for (did : map.keySet()) {
    HashSet v = new HashSet();
    HashSet s = new HashSet(v);                      // 复制
    Device d = SmartHomeDeviceManager.OooOooO().OooOo0(did);   // 按 did 取设备
    String rk = L_m_j/wqr;.OooOo00(d);               // SpecUtils 取遥控属性 key
    if (!TextUtils.isEmpty(rk)) s.add(rk);
    out.put(did, s);
}
v11.OooO0Oo(out)                                     // DevicePropSubscriber，登记 did -> props
L_m_j/y18;.OooO0OO(out, ts, dataSource, filter, cb)
```

`_m_j.wqr` = `com.xiaomi.smarthome.newui.card.spec.SpecUtils`，两个版本的方法都在：`getRemoteControlPropKey`（直接查 spec 实例）与 `getRemoteControlPropKey2`（memory miss 时回落到 rawData，还判 `isIoThread`）。601 的 `nff.OooO0o` 是前者的瘦身版。

**这里的坑在「挑哪个方法登记」**：`DevicePropSubscriber` 有三个「单 Map 参数、返回 void」的方法 ——

| 方法 | 静态 | 是不是米家入口 |
|---|---|---|
| `static OooO0o(Map)` | 是 | 不是 |
| `static OooO0o0(Map)` | 是 | 不是 |
| `OooO0Oo(Map)` | 否 | **是** |

反射挑方法时不排静态就会挑中前两个之一。而 `Method#invoke` 调静态方法时**实例参数被忽略、照样调通**，于是 did→props 登记表写进一个与订阅无关的静态容器：不抛异常、日志干净、面板也不报错，只是状态再也不透传。

结论固化成 `core/SubscribeEntryPicker`：单参数 + 参数是 `Map` + 返回 `void` + **非静态**，参数精确写成 `Map` 的优先于 `HashMap` 之类的子类型（`getDeclaredMethods` 顺序不作保证，不能靠"第一个命中"）。只找到静态候选时单独记一条日志说明「已跳过」，不跟「没找到入口」混在一起。

## 附七：`isPlainInstance` —— 反射挑方法时的两条静默坑（v602）

v600 在为订阅登记挑入口时踩过「反射挑中静态方法」，v602 把这条判定抽成 `SubscribeEntryPicker.isPlainInstance(Method)`
（非静态 + 非合成）并复用到别处。两条形状的后果一样：**不抛异常、日志干净、只是写到了错的地方**。

```java
// core/SubscribeEntryPicker.java
public static boolean isPlainInstance(Method m) {
    if (m == null) return false;
    int mod = m.getModifiers();
    return !Modifier.isStatic(mod) && !m.isSynthetic();
}
```

**坑一：静态方法。** `Method#invoke` 调静态方法时**接收者参数被直接忽略**，调用照样成功。
所以「参数个数与类型都对得上」的静态重载会被当成实例方法调通，写进静态容器而不是实例上。

**坑二：合成桥方法。** 泛型接口实现类里，编译器会额外生成一份参数擦成 `Object` 的桥方法。
凡是用「参数可赋值」做兜底的地方（`p.isAssignableFrom(target)`），桥方法都算命中，
而且它往往排在真实方法之前 —— 挑中它等于把参数塞进 `Object` 形参，行为取决于桥方法怎么转发。

**已核对的两个调用点**

| 调用点 | 挑法 | 结论 |
|---|---|---|
| `SpecCardReadStub#restoreSubscribe` | 沿继承链收集 → `SubscribeEntryPicker.pick` | 601 的 `_m_j.ir4` 只有 `OooO0O0(Ljava/util/Map;)V`（实例）；501 的 `com.xiaomi.smarthome.devicesubscribe.DevicePropSubscriber` 是 `static OooO0o(Map)` / `static OooO0o0(Map)` / 实例 `OooO0Oo(Map)`，两个静态被排掉 |
| `SceneCreateLocalHook#findSuccessMethod` | 名字 `onSuccess` + 单参，先精确类型再可赋值 | v602 起加 `isPlainInstance` 过滤；回调类里若带同名静态重载，以前会被调成「静默成功」，现在跳过 |

**仓库内其余「扫方法表」的点都不需要它**：`HomeScope#getDidMethod` 只取零参 `getDid`，
误挑静态会在 `invoke(d)` 时抛参数不匹配，被 `catch` 成 `null`，属于安全失败；
`Reflect#hookable` 只是筛出可挂 hook 的方法交给 `XposedBridge`，不涉及挑选；
其余全部是「按名字 + 形状」挂 hook，命中与否由 `HookSniper` 决定。

**跨版本核对用 `tools/mijia_dex_index.py`**，不用再手写 dex 解析：

```bash
python3 tools/mijia_dex_index.py build hookapk/mijia-11.11.601.apk /tmp/idx601   # 601：12 dex / 546,100 行，约 5 秒
python3 tools/mijia_dex_index.py build hookapk/mijia-11.11.501.apk /tmp/idx501   # 501：84 dex / 861,892 行，约 12 秒
python3 tools/mijia_dex_index.py find  /tmp/idx601/index.tsv _m_j.ir4            # 列某个类的全部方法（静态/实例分列）
python3 tools/mijia_dex_index.py grep  /tmp/idx601/index.tsv --name OooO0O0 --sig '(Ljava/util/Map;)V'
```

类名三种写法都认：`_m_j.ir4`、`_m_j/ir4`、`L_m_j/ir4;`。索引 tsv 五列：类描述符、static(1/0)、方法名、
描述符、所在 dex。脚本里注明了三个解析坑（string_ids 的偏移指向 uleb128 长度前缀、class_def_item 是 8 个 u32
且 `class_data_off` 在第 7 个、dex 文件名要特判 `classes.dex` 与数字排序），改脚本前先看那几行注释。

## 附八：601 场景选设备页的真实挂点（v603）

### 先纠正方法论

v597–v602 一路把 601 判成「场景编辑结构性无解」，根子在于**拿混淆名当类名去查**：
`SpecSceneDeviceListViewModel` / `SpecSceneConfigRepository` 这两个名字在 601 里根本不存在，
查不到就推成「被 R8 合并掉了」。实际上 601 的 `com/xiaomi/smarthome/specscene` 包还有 **3,706 行方法**，
`com/xiaomi/smarthome/scene` 有 3,255 行 —— 包在、类在，只是外层类名被混淆了。

正确姿势：**内层类 `$xxx$1` 在 601 里常常保留原名**，用它的 `<init>` 第一个参数类型反推宿主混淆名：

| 未混淆的内层类 | 宿主 = `<init>` 第一个参数类型 | 宿主是谁 |
|---|---|---|
| `…specscene.manager.SpecSceneConfigRepository$batchCheckTCA$1` | `Lcom/xiaomi/smarthome/specscene/manager/OooOOOO;` | `SpecSceneConfigRepository` |
| `…specscene.manager.SpecSceneDeviceListViewModel$getAllData$1` | `Lcom/xiaomi/smarthome/specscene/manager/Oooo000;` | `SpecSceneDeviceListViewModel` |

顺带一个读字节码的小坑：`dexdump -d` 输出里类与方法之间是**点号**（`L_m_j/wqr;.OooOo00:`），不是 `->`，
按 `->` grep 会一条都抓不到。

### 数据流：出口换了，构造点没换

601 的 `Oooo000`（选设备页 ViewModel）只剩三个方法：`<init>(OooOOOO, String, Z)`、
`static OooO0o0(Oooo000, ContinuationImpl): Object`（`getAllData` 的静态实现）、`OooO0o(): String`。
501 那个直接返回列表的 `OooOOO(): List<DeviceInfo>` **在 601 已经不存在** —— 这就是模块第一挂点
（`CL_LIST_VM` + `M_COLLECT`）在 601 上静默 skip、选不到模拟设备的根因。

`getAllData` 的流程（日志串可作真机核对锚点）：打 `"SceneDeviceList"`、
`"server room=" + Room.getName() + ") dids=" + Room.getDids()`、`"server home.dids(unassigned)=" + Home.getDids()`，
数据源是 `homeroom.OooOo00.o0000oo()`（= HomeManager）→ `OooO0Oo(): Home` → `Home.getRoomList()`
→ `Room.getDids()` / `Home.getDids()`，逐台解析成 `Device`。**与 501 逻辑一致，所以 `RoomDidsHook`
补进去的模拟 did 能走到这一步。**

差别只在收尾：结果不是返回值，而是 emit 进 `Oooo000.OoooOoOO`（`MutableSharedFlow`）。

### 三层数据类（字段名已混淆，类型已确认）

| 混淆名 | 形状 | 语义 |
|---|---|---|
| `_m_j.pcf` | 4 个 String：`OooO00o` / `OooO0O0` / `OooO0OO` / `OooO0Oo` | DeviceInfo —— 参数序字节码确认是 **`Device.did` → `Device.model` → `Device.name`（扬声器组走 `zef.Oooo0o0(Device)` 取名）→ `Device.getIcon()`** |
| `_m_j.fff` | `String roomId` / `String roomName` / `List` / `Z isDefault` | 房间分组；另有 `static OooO00o(fff, ArrayList): fff` |
| `_m_j.d0g` | `ArrayList` + `<init>(ArrayList)` | emit 出去的包装 |

`pcf` 的第一个字段名仍是 `OooO00o`，与 501 的 `F_DID` 常量一致，所以读 did 的代码两版通用。

### 挂点

`HookSniper` 按方法名找、不支持 `<init>`，这里直接用 `XposedHelpers.findAndHookConstructor`：

```java
XposedHelpers.findAndHookConstructor(group,                      // _m_j.fff
        String.class, String.class, List.class, boolean.class,
        BEFORE_ROOM_GROUP_601);                                  // before 里换掉 args[2]
```

在 `beforeHookedMethod` 里把 `args[2]` 复制成 `ArrayList`、用 `injectSimItems` 补上该房间缺的模拟设备、
再写回 `args[2]`。四个防护点（改之前想清楚为什么要）：

1. `args[2]` 不是 `List` 直接返回；
2. 列表非空时**元素类名必须是 `_m_j.pcf`** 才动手 —— `fff` 是混淆产物，短名可能被别的「三字段 + 列表」
   模型摊到同一个名字上，宁可不动；
3. 按 did 去重（避免 `RoomDidsHook` 已经把 did 补进 `Room.getDids()` 时重复两条）；
4. 列表不可写（`Arrays.asList` 之类）时逐条 try，抛了就停、保留宿主原数据。

623 与 601 共用 `injectSimItems(List<Object>, Class<?>)`：623 在 `AFTER_COLLECT` 里补返回值，
601 在构造前补分组列表，构造条目都是 4 String（did / model / name / icon）。

### 还没验证的部分

静态证据到这里是闭合的，但**没有真机跑过**：装 v603 后进米家 → 自动化 → 新建 → 选设备，
看模拟设备在不在列表、选中后能不能保存。若不在，先看体检页「钩子命中」里 `scene-picker` /
`_m_j.fff` 是 OK 还是 FAIL —— OK 却没有设备，说明宿主在构造之后又做了过滤（那时再往上找一层）。

## 附九：601 选设备页的漏挂入口 `o00Oo0`（v604）

### 线索从哪来

v603 找到房间分组构造点之后，继续读 `specscene.manager.Oooo000#getAllData` 的字节码，日志串里有两句值得盯：

```
"findDeviceById null: did="
"batchCheckTCA filtered(no TCA capability): "
```

前一句说明取数过程中会「按 did 反查 Device，查不到就丢」。顺着看它到底走哪个入口：

```
50336c: iget-object v5, v5, Lcom/xiaomi/smarthome/device/o00oO0o;.OooO0O0:L_m_j/ri7;
503370: invoke-interface {v5, v9}, L_m_j/ri7;.getDeviceByDid:(Ljava/lang/String;)Lcom/xiaomi/smarthome/device/Device;
5034ac: invoke-interface {v5, v4}, L_m_j/ri7;.o00Oo0:(Ljava/lang/String;)Lcom/xiaomi/smarthome/device/Device;
```

同一个方法里**两种按 did 查询交替用**：`getDeviceByDid`（未分配那组）与 `o00Oo0`（按房间那组）。
`EditDurationDeviceList` 里也一样（`4e1704` 用 `ri7.getDeviceByDid`，`4e0d56` 走 `icf.OooO00o` 分组）。

### 为什么 `o00Oo0` 没被挂

`L_m_j.ri7` 是接口，实现类查一下就知道：

```
Class descriptor  : 'Lcom/xiaomi/smarthome/device/impl/OooO0O0;'
  Superclass      : 'Ljava/lang/Object;'
  Interfaces      -
    #0            : 'L_m_j/ri7;'
    #1            : 'L_m_j/io7;'
```

也就是模块唯一挂设备仓库的那个 `DeviceManagerImpl`。而 `DeviceListHook#isAuxTableLookup` 一直是：

```java
return "com.xiaomi.smarthome.device.impl.DeviceManagerImpl".equals(clazz.getName())
        && !"getDeviceByDid".equals(m.getName());
```

**这个类里只注字面名 `getDeviceByDid`，其余 7 个 `(String)->Device` 全跳过。** 这条规则是为「隐藏成员表」立的 ——
往隐藏成员表塞假设备，场景页那层会把它当「组内隐藏成员」直接丢掉（见 `DeviceListHook` 里那段注释）。
但 `o00Oo0` 不是隐藏成员表，它是主查询的另一半入口，于是模拟 did 在这一半查出来是 null，
设备在「`Room.getDids()` 里 did 有、按 did 解析 Device 失败」这一步被丢掉。

**这就是 601 上新建自动化选不到模拟设备的直接原因。** 也解释了为什么 v602 之前改挂点、改 TCA 放行都没用 ——
源头根本没认出模拟 did。

### 放行依据

`DeviceManagerImpl` 上的 `(String)->Device` 方法共 7 个：`getDeviceByDid` / `o00Oo0` / `o0ooOoO` /
`OooO0o0` / `Ooooo00` / `OoooOo0` / `OooOoo`。全放行风险太大（有几个可能就是隐藏成员表），
所以只按证据放 `o00Oo0`。601 dex 全量数它的调用点，一共 10 个：

| 调用方 | 个数 | 语义 |
|---|---|---|
| `_m_j.zef` | 2 | 扬声器组取名（用 `Device.name`） |
| `specscene.manager.Oooo000` | 2 | 选设备 ViewModel 的 `getAllData` |
| `specscene.device.EditDurationDeviceList` | 1 | 选设备页自己 |
| `_m_j.hia` / `_m_j.ifg` | 各 1 | 普通设备查询 |
| `smartconfig.initdevice.InitNameBaseActivity` / `InitDeviceMoreSettingActivity` / `InitLightGroupControlActivity` | 各 1 | 配网初始化设备页 |

**没有一处是隐藏成员语义。**

### 改法与兜底关系

- 判定抽到 `core/DeviceLookupNames#isMainLookup`（`Collections.unmodifiableSet`，只读，可单测）；
- `isAuxTableLookup` 改调它，放行表当前是 `{getDeviceByDid, o00Oo0}`；
- 注入仍是窄口的：`BY_DID` 只在 `Consts.isSimulatedDid(did)` 为真时 `setResult`，真实 did 一律走原逻辑
  （`after` 里那套真设备采集也照旧）；
- **v603 的房间分组补写保留**。两层的关系：源头认识模拟设备后，分组里按 did 去重会直接跳过补写（正常路径）；
  宿主哪天又改取数形状，第 2 层还能兜住。日志里「选设备名单补 N 台模拟设备（601 房间分组）」出现，
  就说明走的是兜底那一层。

### 仍待真机确认

v604 与 v603 都只有静态证据。601 上实测时**按这个顺序看**：

1. 进 米家 → 自动化 → 新建 → 选设备，看模拟设备在不在；
2. 不在就看体检页「钩子命中」里 `device-list` 组的失败项 —— `o00Oo0` 若记 FAIL，说明这个类名/方法名在真机上又变了；
3. 日志搜 `findDeviceById null: did=`，若模拟 did 仍出现在这里，说明宿主换成了第三个入口（那时再按同样方法数调用点）。

## 附十：601 选设备页的完整过滤链（v604 复核）

附八、附九分别讲了「分组构造点」和「漏挂的 by-did 入口」。把 `Oooo000#getAllData` 的字节码整段读完之后，
中间还有一道过滤必须交代清楚，否则前面两层为什么能生效会看不懂。

### 调用顺序（`getAllData` 里）

```
0306: iget-boolean v6, Oooo000.OooOoO:Z            // mode 之类
0308: iget-object v7, Oooo000.OooOo:OooOOOO        // 配置仓库
030a: iget-object v8, Oooo000.OooOoO0:String
030c: invoke-virtual {v7, v4, v8, v6, v2}, OooOOOO.OooO0o0:(ArrayList;String;Z;ContinuationImpl;)Object
031a: check-cast v1, Ljava/util/Set;               // ← 返回值是 Set
...
0337: check-cast v9, L_m_j/pcf;                    // 第一次遍历：把 pcf.did 收集成 ArrayList
0355: invoke-interface {v1, v10}, Ljava/util/Set;.contains:(Object;)Z
0378: invoke-virtual {v4}, Home;.getRoomList:()Ljava/util/List;   // 之后才按房间拼分组
```

也就是：**先算出「具备 TCA 能力」的 did 集合，遍历 `Room.getDids()` / `Home.getDids()` 时按 `Set.contains`
筛一遍，筛过的才变成 `pcf`，再拼成 `_m_j.fff` 房间分组，最后 emit 进 `Oooo000.OooOoOO`（`MutableStateFlow`，
页面侧用只读字段 `OooOoo0` 收）。**

`OooO0o0` 就是 `batchCheckTCA` 本体 —— 它自己的日志串能对上：`"batchCheckTCA: total="`、
`", expired="`、`", mode="`、`"TCAFlow"`、`"batchCheckTCA expired by model: "`；调用方那句
`"batchCheckTCA filtered(no TCA capability): "` 只是把被滤掉的 did 打出来，**不影响后续流程**
（`035f` 判 `isEmpty` 后两条分支都落到 `0378`）。

### 为什么模块的 TCA 闸门在 601 上仍然有效

`OooOOOO#OooO0o0` 是状态机本体，模块挂的 `SpecSceneConfigRepository$batchCheckTCA$1#invokeSuspend` 是它的
**转发层**，字节码只有两句：

```
4f9362: invoke-virtual {v3, v0, v0, v1, v2}, OooOOOO.OooO0o0:(ArrayList;String;Z;ContinuationImpl;)Object
4f936a: return-object v3
```

这里有个容易误判的点：**外层类 `SpecSceneConfigRepository` 的 class_def 在 601 已经不存在**（被改名成
`OooOOOO`），但它的内层类名作为独立 class_def 原样留着 ——

```
Lcom/xiaomi/smarthome/specscene/manager/SpecSceneConfigRepository$batchCheckTCA$1;
Lcom/xiaomi/smarthome/specscene/manager/SpecSceneConfigRepository$batchCheckTCA$2;
Lcom/xiaomi/smarthome/specscene/manager/SpecSceneConfigRepository$batchCheckTCA$2$1$1$1;
```

所以 `findClass("…SpecSceneConfigRepository$batchCheckTCA$1")` **能成功**，闸门挂得上；而按外层类名去找
（`SpecSceneConfigRepository`）必然失败。**这就是「内层类名保留、外层被混淆」的又一个例子**，也是
附八开头那条方法论的来源。

挂得住的另一个前提是恢复路径：`OooO0o0` 挂起时 `invokeSuspend` 返回 `COROUTINE_SUSPENDED`
（`0312: if-ne v4, v6, 0317`），Kotlin 恢复时走 `BaseContinuationImpl.resumeWith` → 再次进
`invokeSuspend` → 那时才 `return-object` 真正的 Set，`AFTER_TCA_RESUME` 正好在这次拿到。它内部
`if (!(result instanceof Set)) return;` 也保证了挂起那次（`COROUTINE_SUSPENDED`）不会被误改。

### 三层防线，各管一段

| 层 | 挂点 | 管什么 | 版本 |
|---|---|---|---|
| ① TCA 闸门放行 | `SpecSceneConfigRepository$batchCheckTCA$1#invokeSuspend` | 把模拟 did 并进「具备 TCA 能力」集合，别在 `Set.contains` 那步被筛掉 | v589 起 |
| ② 按 did 解析设备 | `DeviceManagerImpl#getDeviceByDid` + `#o00Oo0` | did 过了筛之后要能解析出 `Device`，否则 `findDeviceById null: did=` 丢在这里 | v604（`o00Oo0` 是这次补的） |
| ③ 房间分组补写 | `_m_j.fff` 四参构造 | 前两层都没兜住时，在分组拼装那一刻直接把 `pcf` 追加进去 | v603 |

**排查顺序就按这三层来**：日志里先看有没有 `TCA 过滤放行 N 个模拟 did`（①在动），
再看有没有 `findDeviceById null: did=<模拟did>`（②没兜住），最后看有没有
`选设备名单补 N 台模拟设备（601 房间分组）`（走到③了）。三条都没有 → 说明宿主换了取数形状，
回到附八那条方法论重新反推类名。

## 附十一：场景卡片 / 定时器页的第三处漏挂（v605）

附九、附十解决的是「选设备页能不能看到」。还有一个独立的问题：**设备选进场景、保存、再回看时
场景卡片显示「设备缺失」**，以及定时器页列不出模拟设备。这两处踩的是同签名方法里的另外两个，
v605 补进放行表。

### `DeviceManagerImpl` 上 7 个 `(String) -> Device` 的真实语义

放行表的依据从「名字像」升级成「字节码里参数到底是不是 did」。逐个看下来是这样：

| 方法 | 参数语义 | 实现 | 是否放行 |
|---|---|---|---|
| `getDeviceByDid` | did | 主索引 | ✓ 一直放行 |
| `o00Oo0` | did | 按房间组的索引 | ✓ v604 |
| `OooOoo` | **did** | 三段回落，见下 | ✓ v605 |
| `Ooooo00` | **did** | 只有一句 `OooO.OooO(did)` 然后 return，是同一套内存查询的别名 | ✓ v605 |
| `OooO0o0` | **mac**（遍历 `OooO.OooO0oO()` 的 values 比对 `Device.mac`） | —— | ✗ 放行也无意义 |
| `o0ooOoO` | 未确认（`OooO.OooO0O0[...]` 与 `sd3.OooO00o` 拿到 map 后 `get(key)`） | 调用点仅 5 个 | ✗ 暂不动 |
| `OoooOo0` | 未确认 | —— | ✗ 暂不动 |

`OooO0o0` 那一行是个陷阱：`device.module.OooO.OooO0o0(String)` 是**按 did** 的 `Map.get`，
而 `DeviceManagerImpl.OooO0o0(String)` 是**按 mac** 的遍历。同名不同义，别混。正因为参数是 mac，
`Consts.isSimulatedDid(mac)` 恒为 false，所以放行它只是白挂一次 hook —— 无害但也无用。

### `OooOoo` 的三段回落

```
v0 = com.xiaomi.smarthome.device.module.OooO.OooO0o0(did)   // 内存索引 Map.get(did)
if (v0 == null) v0 = OooO.OooO(did)                        // 另两个 ConcurrentHashMap 兜底
if (v0 == null) v0 = DeviceRouterFactory.getBleManager().getDeviceByDid(did)  // BLE
return v0
```

`device.module.OooO` 是 601 新加的一层**设备内存索引**（静态 `Map<String, Device>`，外加两个
`ConcurrentHashMap` provider）。模块注入的假设备从来不在这个索引里，`BleManager`（`_m_j/ng7`，
模块没挂）也没有，于是三段全空 → 返回 null。**绕开它的唯一办法就是在 `DeviceManagerImpl#OooOoo`
入口直接把假设备交回去**（`BY_DID` 的 before `setResult`），不再进这三段。

### 调用点证据

601 dex 全量统计（`_m_j/ri7;.<method>:` 的 invoke 配对到宿主类）：

| 方法 | 次数 | 其中场景/自动化相关 |
|---|---|---|
| `getDeviceByDid` | 810 | 主力，已放行 |
| `OooOoo` | 45 | `scene.ui.list.OooO0OO`（场景卡片列表，5）、`scene.activity.SmarthomeCreateAutoSceneActivity`（6）、`specscene.OooOO0O`（6）、`scene.activity.DeviceSceneActivityNew` 等 |
| `Ooooo00` | 25 | `scene.timer.CommonTimerListActivity` / `CommonTimerListActivityV2` / `SetTimerCommonActivity` / `BaseSetTimerActivity`、`specscene.device.EditDurationDeviceList`、`scene.activity.o000OO00` 等 |
| `OooO0o0` | 17 | `scene.ui.rec.initdevice.InitDeviceRecSpecSceneActivity`（参数是 mac） |
| `o00Oo0` | 29 | 选设备页，v604 已放行 |

`OooOoo` 里没有一个调用点是「隐藏成员表」语义，全是从 did 拿设备对象做展示或后续动作，
所以放行不会引入附九里担心的那个副作用。

### 附十一补：`_m_j.fff` 的构造点只有 4 处，别去页面类里找

v603 挂的是房间分组的构造器。复核对的时候容易走偏 —— **选设备页 `EditControllableDeviceList`
自己并不 new `fff`**，它 collect 的是 ViewModel 的 `StateFlow`，分组是在 ViewModel 里拼好的。
全 12 个 dex 里 `new-instance L_m_j/fff;` 只出现这 4 次：

| 构造点 | 是谁 |
|---|---|
| `specscene.manager.Oooo000#OooO0o0`（两处） | 选设备页 ViewModel 的 `getAllData`，**这就是 v603 要命中的地方** |
| `specscene.device.EditDurationDeviceList#initPageByMode$default` | 编辑延时页，元素是 `ocf`（v603 不补、只打跳过日志） |
| `_m_j.fff#OooO00o` | `fff` 自己的复制构造 |
| `_m_j.icf#OooO00o` | 另一处复制（元素原样 copy，不做类型判断，对模拟设备中性） |

`Oooo000#OooO0o0` 里那两个构造分属「默认房间」和「其余房间」两条分支，
所以 `BEFORE_ROOM_GROUP_601` 在一次 `getAllData` 里会被调两次 —— 这是正常的，不是重复挂载。

### 三层在 601 上是怎么闭环的

```
RoomDidsHook 往 Room.getDids() 里塞假 did
   └→ Oooo000#OooO0o0 遍历 Room.getDids()，按 did 解析 DeviceInfo
        ├ 解析走 ri7.o00Oo0（v604 放行）—— 拿不到就丢在这里
        ├ TCA 闸门 Set.contains（v589 起放行）
        └ 拼成 _m_j.pcf 进 fff（v603 补写兜底）
             └→ StateFlow → EditControllableDeviceList 渲染
```

只要 did 进了 `Room.getDids()`，后三步都有对应的放行/兜底；`Room` 的字段名在 601 完整保留，
所以第一步也有据可依。

## 附十二：601 的能力列表链（TCA 三路查询）整条挂空

「选设备页能选到模拟设备」之后还有一关：点进**触发 / 条件 / 执行动作**详情页，要列出这台设备
能干哪些事。这条链由 `SceneTcaSeedHook` 管，它在 601 上**三个挂点全部挂空**。

### 为什么全挂空

`SceneTcaSeedHook` 写死了 501/623 的三个类名：

| 常量 | 501/623 的类名 | 601 是否存在 |
|---|---|---|
| `CL_REPO` | `specscene.manager.SpecSceneConfigRepository` | 不存在（→ `OooOOOO`） |
| `CL_LDR` | `scene.dao.LocalDataResource` | 不存在（→ `scene.dao.OooO`） |
| `CL_VM` | `specscene.manager.TcaDetailSelectViewModel` | 不存在（→ `o00oO0o`） |

`HookSniper.hook` 的兜底只在**类已找到**的前提下换方法名，类找不到就只记一条 skip
（交给侦察兵等类加载，但那个类名永远不会有东西加载）。所以三个挂点全是空的，
`RE_OBFUSCATED` 的形状兜底一点用都没有。

### 反推 601 类名的两步

第一步是老办法：**内层 lambda 类名保留原名，它的 `<init>` 第一个参数类型就是宿主**。

```
TcaDetailSelectViewModel$loadTriggerData$1.<init>(Lcom/xiaomi/smarthome/specscene/manager/o00oO0o;L_m_j/sm3;)V
                                                    └─ 宿主 = TcaDetailSelectViewModel  在 601 的真名
```

`o00oO0o` 里 5 个静态挂起方法各对应一个 load：

| 601 名字 | 原名 |
|---|---|
| `OooO0oo` | loadTriggerData |
| `OooO0o` | loadConditionData |
| `OooO0o0` | loadActionData |
| `OooO0oO` | loadConditionDelayData |
| `OooO` | loadTriggerDelayData |
| `OooOO0O()` | 构造尾部启动的 loadData |

第二步是这次新用的：**反查 `new-instance X$foo$1` 落在哪个类的哪个方法里**，那个方法就是
`foo` 在 601 的真名。

```
scene.dao.OooO#OooO(String, Continuation)  里 new-instance 了 LocalDataResource$isConfigExpired$1
  → isConfigExpired 在 601 = scene.dao.OooO#OooO
```

顺带也就确认了 `LocalDataResource` 这个类整体并进了 `scene.dao.OooO`（`$clearAllConfigs$1`、
`$getLastTsRequest$1`、`$updateTCADetails$1` 的内层类名都还在，但 `<init>` 首参已经是 `OooO`）。

### 601 仓库方法的对应关系

用「内层 lambda 类名 → 它 invoke 了仓库哪个方法」扫 `classes12.dex` 得到，不需要猜顺序：

| 601 名字 | 原名 | 形状 |
|---|---|---|
| `OooOO0` | getActionListCacheBy | `(String, Cont)` |
| `OooOOO` | getConditionListCacheBy | `(String, Cont)` |
| `OooOO0O` | getActionListRemote | `(String, String, Cont)` |
| `OooOOOO` | getConditionListRemote | `(String, String, Cont)` |
| `OooOoo` | getTriggerListRemote | `(String, String, Cont)` |

`getTriggerListCacheBy` 当时没定位到，理由是「`OooOOOO` 上 `(String, Cont)` 只数出两个」—— **这句是数错了**。
按形状重数，这个仓库上一共有**四个** `(String, Cont)Continuation`：

```
OooO0oo   inst  OooO0oo(String, Cont)Object   [classes12.dex]
OooOO0    inst  OooOO0(String, Cont)Object    = getActionListCacheBy
OooOOO    inst  OooOOO(String, Cont)Object    = getConditionListCacheBy
OooOoo0   inst  OooOoo0(String, Cont)Object   [classes12.dex]
```

`OooO0oo` 与 `OooOoo0` 仍未认领（哪个是 trigger 缓存、另一个是什么，没继续挖）。
**对功能没有影响**：601 这条链上模块只挂「过期判定」和「VM 补型号」两个点，三路缓存/远端一律不挂
（造数据那套依赖的是未混淆的 `SpecSceneConfigRepository`，601 上类名被改，本来就不命中），
所以四个名字里认领了几个都不改变行为。记在这里只是免得下次又按「只有两个」去推。

顺带一条工具侧的事实：这四行是用 `grep --sig ... --class ...` 一条命令数出来的，
以前 `--class` 只做精确匹配，连内部类都拿不到，才需要手动 `grep -F`（见附二十）。

（注意 `OooOoo` 与 `DeviceManagerImpl` 上那个按 did 查设备的方法**同名不同类**，见附九。）

### 这一版只补两处，第三处故意不挂

| 挂点 | 601 位置 | 改什么 | 为什么安全 |
|---|---|---|---|
| 过期判定 | `scene.dao.OooO#OooO(String, Cont)` | 假 did 且本地确有该型号配置 → 直接回 `false` | 只改返回值（Boolean），不构造宿主对象 |
| VM 补型号 | `o00oO0o#OooOO0O()` 之前 | 型号字段 `OooOooo`（初值空串）补成设备自己的型号 | 只是写一个 String 字段 |
| 三路缓存/远端 | `OooOOOO` 上表的 5 个 | **不挂** | 见下 |

**不挂三路的原因（已核实，不是「怕不定」）**：601 把仓库方法的返回载体整个换掉了 ——

```
501/623：返回 gxo$OooOO0O（und 包装）    ← SceneTcaDataHook.wrapResult 就是造这个
601    ：check-cast ArrayList / List     ← 裸列表，gxo 与 und 都不需要了
```

`_m_j.gxo` 及其所有内层类在 601 的 12 个 dex 里**一个都不存在**；`_m_j.und` 虽然还在，
但构造签名从 `(Object)V` 变成了 `(JI[B)V`，已经不是那个包装类。

所以「造数据」这一侧挡人的不再是包装层（601 反而不需要包装），而是**条目本身的类型**：
`synthesize` 产出的 trigger/condition/action 项依赖 `TCTplItem`、`aps`、`x38`、`oOO00000`、
`a94` 这一串类，601 上它们还在不在、字段还叫什么都没核对。塞错类型会在宿主的
`check-cast` 上抛 `ClassCastException`，直接把米家带崩 —— 这才是这次不挂的真实理由。

### 为什么「只补两处」就够

601 的能力缓存查询，字节码里就这几句（`OooOOOO#OooOO0` 方法体内）：

```
4fdda4: iget-object v4, v4, Lcom/xiaomi/smarthome/device/o00oO0o;.OooO0O0:L_m_j/ri7;
4fdda8: invoke-interface {v4, v1}, L_m_j/ri7;.getDeviceByDid:(Ljava/lang/String;)Lcom/xiaomi/smarthome/device/Device;
4fddb4: iget-object v4, v4, Lcom/xiaomi/smarthome/device/Device;.model:Ljava/lang/String;
```

**`getDeviceByDid(did).model` → 按 model 查 `device_config_v3_tca_simple`**。这正好落在
v604 已放行的 `getDeviceByDid` 上（模拟 did 返回模拟设备、model 是它自己的型号），
表名在 601 也没变（`classes12.dex` 里出现 6 次）。所以：

| 条件 | 601 上的结果 |
|---|---|
| 设备已启用 + 过期判定已改 + VM 型号已补 | 型号在本地 simple 表里有配置 → **能力列表正常** |
| 同上，但本地没有该型号的配置 | **能力列表是空的**（造不出来，见上） |

第二条是这个版本唯一的硬限制，已经写进 `MijiaCompat.sceneEditorNote` 的 601 文案里
（"换一个米家里已有配置的常见型号即可"）。

### 601 ViewModel 的字段

```
o00oO0o.<init>(String did, OooOOOO repo, e29 ???)：
  OooOo    ← 第 1 个 String 参数（前面 const-string "did"），是 did
  OooOoO0  ← 仓库
  OooOoOO  ← "TcaDetailSelectViewModel"（TAG）
  OooOooo  ← ""（初值空串）→ 这就是 model
```

空串会让 `loadData` 第一句直接发空状态，三路查询一次都不会被调用 —— 补型号是必须的。

## 附十三：米家的「执行场景」走云端 API，这是模块改不了的一条边界

前面附八到附十二做的都是「让界面认出模拟设备」。这里补一条必须说清的上限：
**场景建好之后，点执行不会真的下发到模拟设备。**

### 证据

`MiJiaControlServiceImpl#executeScene(String sceneId, int sceneType, String, ICallback)`
（`classes11.dex`）的方法体，第一件事是打日志 `"executeScene sceneId="` + `" sceneType="`，
核心调用是：

```
invoke-static {v1, v2, v3, v4, v5, v6, v7},
    Lcom/xiaomi/smarthome/scene/api/OooO00o;.OooO0o0:(String, b80, int, ...)
```

也就是交给 `scene.api` 包里的服务端接口 —— **整个场景的执行请求发给云端**，由云端拆解动作、
再通过云-设备通道下发。手机端在这一步只是发请求和收结果。

（顺带：`SceneManagerV2$1#onReceive` 只处理 `action_on_login_success` / `action_on_logout`，
是登录状态变化时重载场景配置，不是执行入口。）

### 这意味着什么

| 环节 | 模拟设备能不能走通 |
|---|---|
| 新建自动化时选到设备 | 能（v603/v604） |
| 选触发/条件/动作的具体能力 | 能，前提是该型号在米家本地有 TCA 配置（v605） |
| 保存场景 | 能（保存走配置落库，不校验 did 归属） |
| 回看场景卡片 | 能（v605 放行 `OooOoo` / `Ooooo00`） |
| **点执行 / 定时触发 / 条件触发** | **不能** —— 执行请求到云端，云端没有这台设备 |

所以「建」和「跑」是两件事。想让它真的动，得用 HA 侧自动化：模拟设备已经映射成 HA 实体，
HA 的自动化在本机执行，改状态后模块会把属性变化同步回米家（首页卡片、详情页都能看到）。

这条已经写进 `MijiaCompat.sceneEditorNote` 的 601 文案，体检页能直接看到。

### 如果以后想把执行也接上

那不是「补一个挂点」的量级：需要接管 `scene.api.OooO00o.OooO0o0` 这个执行请求，
在本地解析场景配置（触发/条件/动作三段 + did 映射），把动作逐条翻译成对模拟设备的
内部状态修改，并且只处理「全部动作都是模拟设备」的场景（混了真实设备就必须让云端去执行）。
属于新功能，不是修兼容。

---

## 附十四 · 放行表的跨版本回归核对

`core/DeviceLookupNames` 是**全版本共用**的一张白名单：它不区分米家版本，只按方法名放行。
v604 往里加了 `o00Oo0`，v605 又加了 `OooOoo`、`Ooooo00` —— 这三个名字都是从 601 的
`device.impl.OooO0O0` 上扒出来的，所以必须回头确认它们不会在别的版本上挂错。

### 501 实测（`hookapk/mijia-11.11.501.apk`，84 个 dex）

`com.xiaomi.smarthome.device.impl.DeviceManagerImpl` 上 `(String) -> Device` 一共 7 个：

| 方法名 | 是否在放行表 |
|---|---|
| `getDeviceByDid` | 是（原本就在） |
| `o00000oo` | 否 |
| `o0000o0O` | 否 |
| `o0000OO0` | 否 |
| `o0000oOo` | 否 |
| `o0000OoO` | 否 |
| `OooOO0` | 否 |

**`OooOoo` 与 `Ooooo00` 在 501 上根本不存在**，所以这两项对 501 是空转 ——
它们只是 601 的方法名，不会让老版本多挂一个 hook。`o00Oo0` 同理（501 的 7 个里没有它）。

单测 `DeviceLookupNamesTest#旧版同签名混淆名不能被误放行` 把这 6 个 501 名字钉成断言，
防止以后再来一轮「反正是按 did 查就加上」的扩大化。

### 623 没有安装包可核对

本机只有 501 和 601 两个 apk。但挂载侧本来就不是「名字对上就注」：

1. `isDeviceLookup(m)` 要求「恰好一个 `String` 参数 + 返回 Device-like」，
   名字撞上但签名不同（比如返回 `List`、参数是 `int`）的方法进不来；
2. `BY_DID` 的 `beforeHookedMethod` 只在 `Consts.isSimulatedDid(args[0])` 为真时
   `setResult`，真实 did 一律落回原实现。

所以最坏情况也只是「白挂一次 hook、从不生效」，不会改变真实设备的行为。
真正需要警惕的是另一种错法 —— 把「参数其实是 mac」的方法放进来（601 的
`OooO0o0(String)` 就是按 mac 遍历，放行无意义），这也是它一直没进放行表的原因。

---

## 附十五 · 编辑延时页为什么补不进去（`_m_j.ocf` 结案）

v603 起给 601 的房间分组补写模拟设备，命中处是 `_m_j.fff` 的构造器。全 12 个 dex 里
`new-instance L_m_j/fff;` 只有 4 处，其中两处真的在造「按房间分组的设备列表」：

| 构造点 | 页面 | `List` 元素类型 |
|---|---|---|
| `Oooo000#OooO0o0`（两处调用） | 新建自动化 → 选设备 | `_m_j.pcf` |
| `EditDurationDeviceList#initPageByMode$default` | 编辑延时 | `_m_j.ocf` |

v605 的补写只认 `pcf`，遇到 `ocf` 直接跳过，当时记的是「7 参语义没扒清，不敢硬塞」。
这一节把它扒完，结论是：**不是不敢，是不该 —— 补了也会被筛掉。**

### `_m_j.ocf` 的真实结构

构造 `(String, String, String, String, String, int, boolean)`，字段在 `<init>` 里一一落位：

| 字段 | 类型 | 来源 | 证据 |
|---|---|---|---|
| `OooO00o` | String | 参数 1 | `Preconditions.checkNotNull(v, "did")` |
| `OooO0O0` | String | 参数 2 | `checkNotNull(v, "model")` |
| `OooO0OO` | String | 参数 3 | 无校验 |
| `OooO0Oo` | String | 参数 4 | 无校验 |
| `OooO0o` | String | 参数 5 | `checkNotNull(v, "state")`；`flags & 32 != 0` 时强制为空串 |
| `OooO0o0` | boolean | 参数 7 | `flags & 16 != 0` 时强制 true |
| `OooO0oO` | String | 恒 `""` | 构造器里写死 |
| `OooO0oo` | String | 恒 `""` | 构造器里写死 |

所以形状上 `ocf` 和 `pcf` 并不冲突：第一个字段也是 did，第二个也是 model。
**硬塞一个 `ocf` 在字段层面是合法的** —— 这也是当时不敢下结论的原因。

### 但这一页拿到分组后还会再筛一道

`EditDurationDeviceList` 遍历 `fff.OooO0OO`（`List<ocf>`），对每一条：

```
ocf.OooO00o (did)
  → o0OOO0o.OooOO0.get(did)            // 静态 ConcurrentHashMap<did, List<r0g>>
  → 查空 / 列表为空        → 丢掉这一条
  → 列表里无 r0g.OooOo0O==true → 丢掉这一条
  → 全通过                → 保留
```

也就是说这一页**只列「云端模板里确认有可用动作模板」的设备**，不是「当前首页有的设备」。

### `OooOO0` 到底谁在写

`o0OOO0o` 是 `Tplv2Provider`（`OooO0O0(homeId)` 里 `new Tplv2Provider$getTplv2InJava$1` 可证）。
它是个静态缓存持有者（单例 + 10 个 `ConcurrentHashMap`：`OooO0O0`/`OooO0OO`/`OooO0Oo`/`OooO0o0`/
`OooO0o`/`OooO0oO`/`OooO0oo`/`OooO`/`OooOO0`/`OooOO0O`）。

全 dex 里 `OooOO0` 被碰到的 17 处，逐个归类后只有一处是**写**：

| 位置 | 动作 |
|---|---|
| `EntranceDisplayDataSource$updateData$1#invokeSuspend` | `JSONObject.optString(...)` 解析云端返回 → `OooOO0.put(did, 模板列表)` ← **唯一写入点** |
| `SceneListViewModel$3#invokeSuspend` | `clear()`（登出/刷新清缓存） |
| `_m_j.n95#invoke` | `size()`，诊断日志 |
| `EditDurationDeviceList` 内 5 处 | 读 |
| `o0OOO0o.<clinit>` | 初始化空表 |

数据源是云端模板接口，模拟 did 永远不会出现在里面。**补写 `ocf` 之后这道筛子会把条目全部丢掉，
用户看到的是「什么都没变」，反而更难排查。** 所以 v605 的跳过是对的，现在有了依据而不是猜想。

### 顺带得到的结论

这一页和 v605 那条「能力列表需要本地有 TCA 配置」同源：都卡在「米家只认云端下发的型号」。
区别是能力列表还有本地配置兜底，延时页连兜底都没有 —— 唯一的数据入口是云端 JSON。

要给延时项加动作，只能在已选模拟设备的那一步上挂动作，不要去延时页挑设备。
这条已经写进 `MijiaCompat.sceneEditorNote` 的 601 文案。

---

## 附十六 · 601 的条目类体系（为什么三路造数据不挂）

v605 一直记着「601 上三路造数据（`synthesize`）不挂，因为条目类型没核对」。
这轮核对完了，结论是**不能挂**，而且理由比「没查过」硬得多。

### 623 那套名字在 601 上全被重分配

`SceneTcaDataHook` 的构造链靠这批名字：`aps`（触发详情）、`x38`（触发项）、
`u2`/`oa7`（动作侧）、`oOO00000`（动作详情）、`a94`（包装）、`und`（列表包装）、`gxo`（结果包装）。
逐个在 601 的 84+ dex 索引里查：

| 名字 | 623 的用途 | 601 实际是什么 | 判据 |
|---|---|---|---|
| `_m_j.aps` | 触发详情 | **不存在** | 索引 0 条 |
| `_m_j.x38` | 触发项包装 | 文件过滤器 | `accept(File)Z`、`onAnimationEnd` |
| `_m_j.a94` | 动作项包装 | 动画监听 | `<init>(ViewGroup,View,boolean,Fragment,Fragment)` |
| `_m_j.oOO00000` | 动作详情 | 数值包装 | `<init>(BigInteger)` |
| `_m_j.und` | 列表包装 | 缓冲/编解码 | `<init>(long,int,byte[])` |
| `_m_j.gxo` | 结果包装 | **整个类族不存在** | 索引 0 条 |
| `_m_j.x38`/`a94`/`oOO00000`/`und` | — | 名字还在但语义全变 | 见上 |

这不是「找不到」，是「找到了但完全不是一回事」。按名字硬造，等于把对象塞进一个
文件过滤器或动画回调 —— 后果不是不生效，是类型校验失败。

### 601 的真实条目类型

`o00oO0o#OooOO0o(List, je6)` 是把仓库裸列表转成 UI 条目的地方，第一段就能看出形状：

```
for (t14 item : list)            // check-cast L_m_j/t14;
    wzf d = item.OooO0O0;        // iget-object
    if (d == null) continue;     // 为 null 直接跳过
    int x = d.OooO0o;            // iget，后续按它排序/分组
```

- **`_m_j.t14`**：普通 POJO（`extends Object`），`<init>(String)` 一键构造。
  字段：`OooO`/`OooO00o`/`OooO0O0(wzf)`/`OooO0OO(rbf)`/`OooO0Oo`,`OooO0o`,`OooO0o0`(ArrayList)/
  `OooO0oO(Z)`/`OooO0oo(String)`/`OooOO0(xd6)`/`OooOO0O(zhb)`/`OooOO0o`,`OooOOO0`(I)。
- **`_m_j.wzf`**：条目详情，15 个字段，构造
  `(String,String,String,int,Integer,int,String,m60,String,boolean,int,int,Integer,Integer)`
  —— 14 个参数，其中 `m60` 又是另一个对象。它带着 `isSameTcaItem(wzf)`、
  `OooO0o0(SpecDevice,String,String)` 这类**语义判定**方法，说明造出来的对象还要能通过匹配判定。

### 为什么不做

要自己造，得同时满足：

1. `wzf` 14 个参数的语义全部弄清（哪个是 sc_id、哪个是展示名、哪个是图标、哪个决定分组）；
2. `t14` 的 `rbf`/`xd6`/`zhb` 三个对象字段也造对（否则后续消费 NPE）；
3. 造出来的对象能过 `isSameTcaItem`、`OooO0o0(SpecDevice,...)` 的判定；
4. 过了 UI 转换后还要能被点击、被序列化回场景配置。

**这是重做一套 UI 数据模型，不是补一个挂点。** 而且没有真机可验（本机无 adb，VM 无设备）：
造错的后果是场景编辑页崩溃，比现在「列表为空、但设备能选能存」严重得多。风险不对等，
所以 601 明确不挂，能力列表只走米家自己的数据。

### 那 601 上怎么让能力列表有内容

唯一可行的路：**模拟设备的型号，选米家里已经配过 TCA 配置的真实型号**。

因为 `OooOOOO#OooOO0`（缓存版 `getActionListCacheBy`）的取数就是
`getDeviceByDid(did).model` → 按 model 查本地 `device_config_v3_tca_simple` 表。
模拟设备的 model 是模块配置里填的，填一个米家自己认识的型号，这一页就有内容；
填一个米家没见过的型号，就只能是空列表 —— 模块无法代劳。

这条已经写进 `MijiaCompat#sceneEditorNote` 和 skill 的排错表。

---

## 附十七 · 501 的挂点核对（"支持 501"到底支持到哪一步）

`MijiaCompat` 把 501 判为「可用」，601 起才是实验性。但 501 的三类场景钩子从来没有对着
501 的包逐个核过 —— 这轮补上了。本机有 `hookapk/mijia-11.11.501.apk`（84 个 dex）。

### 在位的（判定成立的部分）

| 目标 | 501 实际 | 结论 |
|---|---|---|
| `SpecSceneDeviceListViewModel` | 类在，18 条方法记录 | ✓ |
| 选设备列表出口 `M_COLLECT="OooOOO"` | **这个名字没有**，但有 `OooOOo0(): List`（无参、返回 List） | 兜底正则 `[Oo0]{6,9}` + `Shape.noArgs("List")` 接住 ✓ |
| 仓库三路缓存 `o0000o0`/`o000000`/`o0ooOO0` | 全在 | ✓ |
| 仓库三路远端 `o0000oO0`/`o00000O0`/`o0Oo0oo` | 全在 | ✓ |
| `LocalDataResource#OooOoo0`（过期判定） | 在 | ✓ |
| ViewModel 字段 `o0OOo0OO`(did) / `o0OOoO0`(model) | 都在（`classes19.dex`） | ✓ |
| `DeviceManagerImpl` 的 `(String)->Device` | 7 个，不含 `OooOoo`/`Ooooo00` | 见附十四 ✓ |

这里要说明一点：`M_COLLECT` 写的是 `OooOOO`，501 上没有。**这不是 bug** —— `HookSniper.resolve`
的逻辑是「先按名字找，名字找不到再用 shape + nameRegex 扫全类」，501 的 `OooOOo0()` 正好
落在 `[Oo0]{6,9}` 且无参返回 `List`，所以照常命中。名字常量只是「首选名」，兜底才是主力。

### 不在位的（能力列表那条路）

`SceneTcaDataHook` 的构造链（`newAps` → `wrapItem` → `wrapResult`）在 501 上**整套不成立**：

| 名字 | 623 用途 | 501 实际 |
|---|---|---|
| `_m_j.aps` | 触发详情 | 只有一个 `OooO00o(bxa)bxa` 转换函数，没有详情构造 |
| `_m_j.aps$OooO00o` | 详情工厂 | **不存在** |
| `_m_j.u2$OooO00o` | 动作详情工厂 | **不存在** |
| `_m_j.x38` | 触发项包装 | `OooO00o(JSONObject,List,pxa)` —— JSON 解析工具 |
| `_m_j.oa7` | 动作项包装 | 有 `<init>()` 和 List 字段，但是另一套东西 |
| `_m_j.und` / `_m_j.gxo` / `_m_j.oOO00000` | 包装 | 名字在，语义未逐一核（不影响结论） |

`factoryCall` 找不到类就返回 `null`，于是 `fromSpec` 里造出来的每一条都会被
`if (aps == null) continue;` 跳过 —— **501 上"本地没有该型号配置就按自身 spec 现造"这条路
不是没跑，是必然返回空列表。**

### 所以 501 的能力边界

- 能选到模拟设备、能建场景、能存、能回看 —— 这些靠选设备页与设备查询链，已核实 ✓
- 能力列表（触发/条件/动作的具体项）要有内容，**型号必须是米家本地已配过 TCA 的**
- 501 没有 601 那样的提示文案（`sceneEditorNote` 对 available 档返回 `null`），
  所以用户在这种情况下看不到任何解释 —— 这是已知的表述缺口，没有改判定，
  因为「能建能选」这个结论本身没错

这条限制和 601 是同一条根因：能力项的数据源只能是米家自己的库，模块造不出来
（601 是条目模型太深，501 是工厂类不在）。

---

## 附十八 · `_m_j.pcf` 的四个字段（补写参数顺序的实证）

v603 给 601 的房间分组补写模拟设备，用的是
`new pcf(did, model, name, icon)` 四参构造。这个顺序一直是从「第一个字段叫
`OooO00o`、第二个叫 `OooO0O0`」推出来的，没有直接证据。这轮补上了。

### 宿主自己怎么造这个类

`Oooo000`（选设备页 ViewModel）里有两处 `new-instance L_m_j/pcf;`，字节码是：

```
v5  = zef.Oooo0o0(Device)              // 设备别名；为空则
      兜底 Device.name
v3  = Device.did
v4  = Device.model
     checkNotNull(v3, "did")
     checkNotNull(v4, "model")
v14 = Device.getIcon()
new pcf(v3, v4, v5, v14)
```

即 **`(did, model, name, icon)`**，与模块的 `ctor.newInstance(d.did, model, name, iconOf(...))`
逐个位置一致。`getIcon()` 可能返回 null，所以模块的 `iconOf` 返回 null 也是合法的。

### 顺带把「补写的数据流向哪」串起来了

同一个方法后面还有一段把 `pcf` 转成 `ocf` 的：

```
new ocf(pcf.OooO00o,   // did
        pcf.OooO0O0,   // model
        pcf.OooO0OO,   // name
        pcf.OooO0Oo,   // icon
        …, 0, 240)
```

也就是说：**v603 补进房间分组的模拟设备，确实会被转成 `ocf` 送进「编辑延时」页**，
然后在附十五那道 `OooOO0`（云端模板缓存）筛选里被丢掉。两节的结论互相印证：
选设备页补写有效，延时页补写无效，且不是补写的姿势问题，是这一页的数据源只认云端模板。

---

## 附十九 · 501 的 ViewModel 把 did 当**入参**，不是字段

501 的 `TcaDetailSelectViewModel` 无参方法只有这四个：

```
<clinit>()V
OoooOOo()V
Oooo0o0()Ljava/lang/String;      // getter
Oooo0oO()Lkotlinx/coroutines/flow/StateFlow;   // getter
OooooOo()V
```

**没有 `OoooOO0()`** —— 而模块给 623 写的 `M_VM_LOAD` 正是这个名字。
首选名在 501 不存在，就落到「无参 + 不限返回类型」的形状兜底，于是挂到了那两个
getter 上。它们的 did / 型号从来不存在于字段里：

```
<init>(String did, SpecSceneConfigRepository, OooO0OO)
Oooo(String did, int, String model, Object)   // 两样都是入参
```

所以 501 上这个钩子每次触发都是「读 `o0OOo0OO` 字段 → null → return」，一次也没补过。
功能上无害（501 的 `getDeviceByDid` 已放行，型号本来就不是空串），但体检页会报
「ViewModel 补型号 3~4 个」，看着像生效了。

改法：挂之前先 `XposedHelpers.findFieldIfExists(vm, F_VM_DID)`，没有这个字段就整条不挂，
并在日志里写明是哪一版的哪种形态。兜底正则同时从 `null` 改成 `[Oo0]{6,9}`，
`getViewModel` 这类正常名不再进候选。

### 顺带确认的一件事：能力列表为空不是「必须现造数据」

`OooOOOO#OooOO0(String, Cont)`（getActionListCacheBy）只收一个 String，但方法体内部是

```
ri7.getDeviceByDid(did) → iget Device.model → 按 model 查 device_config_v3_tca_simple
```

**入参是 did，查表用的是 model**。所以只要用户本地有同型号真机的 TCA 配置
（在米家里打开过那台真机的自动化编辑页，云端配置就会落到这张表），
模拟设备走同一条路就能拿到同样的动作 / 条件列表，不需要模块现造条目。

能力页仍然为空的话，`本地配置=` 那条日志会直接给出归因：它是 `false`，
就说明这张表里没有该型号的行，跟模块挂点无关。

### 补型号那条分支现在也会报本地配置

两处 `SEED_VM*` 里「型号为空 → 补成自身型号」的分支，补完立刻打一条
`本地配置=true/false`。以前只打「补了」，用户看不到补完能不能用。

---

## 附二十 · `mijia_dex_index.py` 补两种查法

核对挂点时真正会问的两类问题，原来的 `grep --class` 一个都答不了：

| 想问的 | 原来的结果 | 现在 |
|---|---|---|
| 这个类连同内部类一起列出来 | 只有主类 | `--class 'com.x.OooOOOO*'`（结尾 `*` = 前缀） |
| 谁把这个类当参数 / 返回值用了 | 查不到（只看第一列） | `--contains 'OooOOOO;'`（整行子串） |

`--class` 的精确匹配是 `row_cls != cls` 直接跳过，所以 `L...OooOOOO$1;` 这种永远出不来。
前缀模式把规范化时补上的结尾分号去掉再 `startswith`，才同时命中主类和内部类：
`L.../OooOOOO$1;` 确实以 `L.../OooOOOO` 开头。

实测（601 索引）：

```
--class 'com.xiaomi.smarthome.specscene.manager.TcaDetailSelectViewModel'    → 1 行
--class 'com.xiaomi.smarthome.specscene.manager.TcaDetailSelectViewModel*'   → 15 行
```

多出来的 14 行是六个内层类，名字全是原样保留的：

```
TcaDetailSelectViewModel$loadActionData$1
TcaDetailSelectViewModel$loadConditionData$1
TcaDetailSelectViewModel$loadConditionDelayData$1
TcaDetailSelectViewModel$loadData$1
TcaDetailSelectViewModel$loadTriggerData$1
TcaDetailSelectViewModel$loadTriggerDelayData$1
```

这条链路正是附十二定位宿主混淆名用的「内层类名反推法」，以前每回都得手写 grep，
现在一条命令就能拿到全部六个入口。顺带也说明**延时页确实有独立的加载入口**
（`loadConditionDelayData` / `loadTriggerDelayData`），与附十五「延时页只认云端模板」并不矛盾 ——
入口在，但数据源那张 `Tplv2Provider.OooOO0` 表里没有模拟设备。

另外 `| head` 不再抛 `BrokenPipeError`：以前每回都得 `| head -3 || true`，
现在捕获后把 stdout 接到 `/dev/null` 并退 0。

---

## 附二十一 · 601 上「设备仓库」的类名判断一直是失效的

601 做了激进 R8，`device.impl.DeviceManagerImpl` **外层类整个被改名**：

```
grep -c "device/impl/DeviceManagerImpl" index.tsv   → 7
   DeviceManagerImpl$addHouseNewDevice$1$deviceList$1
   DeviceManagerImpl$delHuamiDevice$1
   DeviceManagerImpl$getUpdateStateFlow$$inlined$map$1$2$1
   DeviceManagerImpl$requestDelDeviceRemote$1
```

全是内部类（`$xxx$1` 保留了原名），**主类描述符
`Lcom/xiaomi/smarthome/device/impl/DeviceManagerImpl;` 一行都没有**。真实的仓库类叫
`com.xiaomi.smarthome.device.impl.OooO0O0`（`getDeviceByDid` / `o00Oo0` / `OooOoo` /
`Ooooo00` 的定义全落在这个类上）。

而 `DeviceListHook.isAuxTableLookup` 的判定是**字面比较**这个类名：

```java
"com.xiaomi.smarthome.device.impl.DeviceManagerImpl".equals(clazz.getName())
```

`HookRegistry.KNOWN_MANAGERS` 里两个名字都列了，所以 601 上 `hookDeviceManager(OooO0O0)`
**确实会被调用** —— 但 `isAuxTableLookup` 恒为 false，于是「附属表全跳过」这条收窄
在 601 上一次都没生效过。

### 后果有多大

先把一件事说清：真正被警告的「隐藏成员表」`o00Ooo(String) -> List` **返回 List**，
`isDeviceLookup` 要求返回 Device，本来就不在挂载分支里，所以它没有被污染。
`OoooOoo` / `o000000o` / `getSubDeviceByParentDid` 同理。

差别在 `(String) -> Device` 这一组。601 的 `OooO0O0` 上实测 7 个：

| 方法 | 放行 | 说明 |
|---|---|---|
| `getDeviceByDid` | ✔ | 主入口 |
| `o00Oo0` | ✔ | v604，选设备页另一半边 |
| `OooOoo` | ✔ | v605，场景卡片 / 定时器 |
| `Ooooo00` | ✔ | v605，`OooO.OooO` 别名 |
| `OooO0o0` | ✘ | 遍历 values 比 `Device.mac`，**参数是 mac** |
| `OoooOo0` | ✘ | 语义未确认 |
| `o0ooOoO` | ✘ | 语义未确认（`OooO.OooO0O0[...]` 与 `sd3.OooO00o` 的 map.get） |

收窄失效时**七个全挂**，多出三个。`OooO0o0` 因为 `BY_DID` 只在 did 落在保留段时才
`setResult`，而宿主传进来的是 mac，不会命中，属于白挂；真正不确定的是后两个 ——
它们被注入假设备后，宿主那边拿到的到底是「一台设备」还是「某个组的成员」没法从
签名上看出来。三个里有两个语义未确认，这个口子不该开着。

### 改法

把类名判定抽到 `core.DeviceLookupNames.isDeviceManagerClass`，名单收两个：

```java
"com.xiaomi.smarthome.device.impl.DeviceManagerImpl"   // 501 / 623 未混淆
"com.xiaomi.smarthome.device.impl.OooO0O0"             // 601 混淆名
```

安全性：唯一调用方 `hookDeviceManager` 是逐个方法判形状之后才决定挂不挂，无关类进不来；
即便某版本把 `impl.OooO0O0` 分给了别的类，这里判真也只会让它**少挂**，不会错挂。

补了三例单测：两个名字都认、别的包同名混淆类不认（`_m_j.OooO0O0`、
`scene.bridge.OooO00o`）、七个方法里恰好只有四个算主查询。

### 这条对 v605 的意义

v605 放的 `OooOoo` / `Ooooo00` 本来就在放行表里，与这次收窄不冲突 —— 收窄后它们**照样挂**，
只是把多出来的三个关掉。换句话说：v605 那两项以前在 601 上是「顺带被挂上的」
（因为根本没跳过任何东西），现在才是「被明确放行后挂上的」。行为上少了三个未确认的注入点。

---

## 附二十二 · 601 里哪些「未混淆类名」已经不存在了

附二十一那个问题（`isAuxTableLookup` 字面比类名，在 601 上恒 false）让人怀疑：
还有多少地方也是拿未混淆类名做判断、在 601 上悄悄失效？全量扫了一遍。

做法：把 `app/src/main/java` 里所有 `com.xiaomi.smarthome.*` 字面量抠出来（108 个），
逐个转成描述符去 `/tmp/t601/index.tsv` 里找主类。去掉包名前缀、广播 action、方法引用、
内部类之后，**真正缺失的类名 16 个**：

| 类名 | 在模块里的用途 | 601 上的表现 |
|---|---|---|
| `device.impl.DeviceManagerImpl` | 设备仓库类名判定 | **静默失效**，已修（附二十一） |
| `device.SmartHomeDeviceManager` | 首页房间列表解析 did 的主链 | 类不存在 → 锚点跳过；601 改走 `_m_j.ri7`（实现类 `impl.OooO0O0`），靠放行表已通 |
| `homeroom.HomeManager` | 房间 `getDids()` 逐台解析的出口兜底 | 同上，兜底不挂；主链已通，不影响 |
| `scene.dao.LocalDataResource` | 601 换 `scene.dao.OooO` | 已由 `SceneTcaSeedHook.install601` 处理 |
| `specscene.manager.SpecSceneConfigRepository` | 601 换 `specscene.manager.OooOOOO` | 同上 |
| `specscene.manager.SpecSceneDeviceListViewModel` | 601 选设备页换新出口 | 已由 `ScenePickerListHook.install601` 的房间分组补写处理 |
| `specscene.manager.TcaDetailSelectViewModel` | 601 换 `specscene.manager.o00oO0o` | 同上 |
| `scene.ui.list.SceneListViewModel` | 场景详情守卫 | `HookReport.skip` 有报告，不是静默 |
| `specscene.SceneOperationManager` | 场景保存回调 | 类不存在 → 走侦察兵，有 skip |
| `framework.plugin.standard.StdPluginConfig` | 11.11.601 已被 R8 合进 `standard.OooO0o` | 注释里早写过，代码走的是合并后的目标 |
| `newui.card.DeviceCardApi` | 601 起外层被合并 | 注释里早写过，有路线二 |
| `feature.vm.repository.CommonRoomRepository` | 频次设备仓库 | 603 起已换目标（`homeroom.OooO0o` 那条） |
| `framework.plugin.rn.RNRuntime` | RN 属性入口 | 走 `findClass`，找不到记 skip |
| `device.DeviceFactory` | 扫码页工厂 | 同上 |
| `control.ControlDataUtils` | 控制中心状态 | 同上 |
| `account.AccountManager` | 取当前登录 miId | `Class.forName` 在 try/catch 里，失败返回 null，有兜底 |

### 结论

**真正静默失效的只有一处**，就是附二十一那个。其余要么是「类没了但目标另有」，
要么走 `findClass` + `HookReport.skip`（能在体检页看到），要么有 `try/catch` 兜底。

顺带确认两处类名 `equals` 在 601 是活的：

```
wificonfig.ScanChooseBluetoothDeviceV2   40 行
state.StateHolderImpl                    22 行
```

`BleScanPageHook` 与 `CardPropSyncHook` 都靠在 before 里比 `param.thisObject.getClass().getName()`，
比错了就什么也不做 —— 这两处没比错。

### 以后加挂点时的规矩

601 这种激进 R8 的包里，**「类名相等」不能当成稳定判据**。要判「这个类是不是设备仓库」这类
身份问题，就去 `core` 里建一张名单（像 `DeviceLookupNames.isDeviceManagerClass`），
把混淆名一起写进去，并配单测钉住；只用来 `findClass` 的常量不必改 —— 找不到会有 skip 报告，
比静默失效容易发现得多。

## 附二十三 · 「601 起」是个开区间，但只有一个点被核过

体检页的场景编辑提示由 `MijiaCompat.sceneEditorNote` 给文案，分档靠 `sceneEditorExperimental`：

```java
return v[0] == 11 && v[1] == 11 && v[2] >= 601;
```

这是**开区间**：`11.11.601`、`11.11.700`、`11.11.703` 全部落进来。而实际拿到安装包、逐字节码
核对的只有 601 一个 —— 700/703 走同一段代码路径是因为它们属于同一批 R8 重构，但挂点是不是
还在 `OooOOOO` / `o00oO0o` / `ScenePickerListHook` 认的那几个位置上，**没有任何证据**。

原来的文案没分这一点，第一句写死「米家 601 把选设备页的取数换成了挂起函数」。
700 的用户读到会以为在说别人的事 —— 而他真正需要知道的是「模块在你这一版上也是猜的」。

**改法**：按 `v[2]` 分两种开头。

| 版本 | 开头 | 后续边界 |
|---|---|---|
| `11.11.601` | 「米家 11.11.601 把选设备页的取数换成了挂起函数……」 | 全部保留（TCA 型号限制、执行走云端、延时页列不出） |
| `11.11.700` 等 | 「你装的是米家 11.11.700，和 11.11.601 属于同一档（同一批 R8 重构），模块按在 601 上核出来的挂点处理，但这一版没有单独的安装包可核对，下面的边界按 601 的情况写，仅供参考」 | 同样保留 —— 边界大概率同源，但注明是「按 601 推的」 |

单测 `六百零一之后的版本不能说成是六百零一那一版` 钉住：700 的文案不得以 601 开头、
必须带自己的版本号、必须出现「没有单独的安装包可核对」。

**顺带清掉一个容易混的点**：`11.10.623`（用户主力版）**不落进这一档** —— `v[1]=10 ≠ 11`，
`sceneEditorSupported` 返回 true，`sceneEditorNote` 返回 null，体检页不显示任何提示。
623 是未混淆锚点那一版，601 这一套（改名的仓库类、裸 ArrayList 返回值）跟它没关系。
换句话说：**v603–v605 的修复全部服务于 601，对 623 不构成行为变化**，623 上「场景卡片回看
显示设备缺失」是不是还有别的原因，得等拿到 623 的包才能说。

## 附二十四 · 融合设备中心「一点开就离线」

现象：卡片在列表里正常（不显示离线），**点开展开之后**立刻写「设备离线」，所有模拟设备一致。

v585 当时把它归到 `toggleOnline`：`MiJiaControlViewHostService#onCreateViewByDeviceInfo` 拿到单台设备的
在线结果后会 `Device#toggleOnline(is_online != 0)`，把本地 DeviceBean 的在线标记改回去。于是挂了一个
guard，模拟设备一律按模块里的在线开关走。

那个 guard 本身没挂错（`Device#toggleOnline(Z)V` 在 501 / 601 都在），但它**不是这个现象的原因**。把
601 的副标题链读完之后，真正的位置是这样：

### 副标题是独立算的，不读 DeviceBean

`MiJiaControlViewHostService#OooOOo0(DeviceInfo, Device, View)` 就是 `updateSubTitle`（601 的混淆名），
方法体里只有一句 `TextView.setText`。它先把参数算出来，再交给一个纯函数拼字符串：

```java
// _m_j/s1a.OooO00o(ZZ String String Object String) —— Companion 的静态方法，全部逻辑 35 条指令
static v1a OooO00o(boolean hide, boolean useFirst, String a, String b, Object offline, String suffix) {
    if (hide) return EMPTY;                              // ← 短路
    String text = useFirst ? a : b;
    if (!Objects.equals(offline, Boolean.FALSE)) {       // ← 注意：严格等于 FALSE 才不加后缀
        text = join(text, " | ", suffix);                // suffix = "offlineSuffix"
    }
    return new u1a(text);
}
```

`hide` 就是那个短路开关，它在 `updateSubTitle` 里这样算出来：

```
v7 = DeviceInfo.getPrivateData() → JSONObject.optJSONObject("mijiaParams")
     → Pair(optString("h"), optLong("o"))
hide = (v7 != null)
```

**也就是说：`hide` 只表示「这个设备的 DeviceInfo 带不带云端下发的 `mijiaParams`」。**

真机都有这份数据，所以副标题一进函数就返回空 —— 用户看到的是「没有副标题」，而不是「判断为在线所以不显示」。
模拟设备的 `DeviceInfo` 是米家本地按假 did 拼的，没有云端 privateData，短路失效，下面那串判定就裸奔出来：

```
v0 = true（离线）
if (device == null)                     v0 = null
else if (!device.isOnlineAdvance())     v0 = true
else if (device.pid != 6)               v0 = true    ← pid 6 = PID_BLUETOOTH
else if (spec != null && card.xxx()==0) v0 = true
else if (v6.Oooo(model) != 0)           v0 = true    ← model 第二段 == "car"
else                                    v0 = false（在线）
```

再交给 `s1a` 时 `offline = Boolean.valueOf(v0)`，`v0=true` → 不等于 `Boolean.FALSE` → **拼上「 | 离线」**。

**`v6.Oooo(String)Z` 不是在线判定**（v612 勘误）。之前的文档把它当成「最后一个在线判定」，实际字节码是：

```
const-string "model" → Intrinsics.checkNotNullParameter(param, "model")   // 参数名就是 model
split(model, ".", 0, 6)                                                    // 按点最多切 6 段
getOrNull(1, parts)                                                        // 取 parts[1]
areEqual(parts[1], "car")                                                  // 判断是不是 "car"
```

即 `model.split(".")[1] == "car"` —— 判这设备是不是车类的。跟 did、在线状态都没有关系。

**这也说明整串判定是蓝牙卡片专用的分支。** 第一条 `pid != 6` 就把所有非蓝牙设备（模拟设备 pid=0）判成离线，
后面几条根本轮不到。所以「整体跳过副标题刷新」不是偷懒，是这串判定对非蓝牙设备本来就没有「在线」这个出口。

### 两个容易走偏的点

**`pid == 6` 是蓝牙，不是「米家设备」的通用值。** `Device` 的静态常量实测：

| 常量 | 值 |
|---|---|
| `PID_MIIO` | 0 |
| `PID_CAMERA` | 1 |
| `PID_CLOUD` | 2 |
| `PID_SUBDEVICE` | 3 |
| `PID_BLUETOOTH` | **6** |
| `PID_LOCK` | 8 |
| `PID_NBIOT` | 13 |
| `PID_THRID_DEVICE` | 14 |
| `PID_IR_CONTROL` | 15 |
| `PID_BLE_MESH` | 16 |

所以那整串判定是**蓝牙卡片专用**的副标题逻辑。非蓝牙类模拟设备（`pid=0`）在这里必然落进 `v0=true`，
跟在线开关一点关系都没有 —— 这就是「为什么改了在线标记也没用」。

**`isOnlineAdvance()` 这条路是断的。** 基类 `Device.isOnlineAdvance()` 只有三条指令：`return this.isOnline`；
`MiioDeviceV2` 走 `invoke-super` 同基类；而 `BleDevice.isOnlineAdvance()` 是**恒 `return true`**。
换句话说蓝牙设备永远过第一关，判定完全落在后面的 `pid` / `spec` / `model` 上。

### 修法

不去动那些判定（它们对真机是有意义的，动了会污染真设备），只在 `updateSubTitle` 入口判断：

```java
did = DeviceInfo.getId()
d   = 模块配置里按 did 查
if (d != null && d.enabled && d.online) param.setResult(null);   // 跳过这次副标题刷新
```

卡片保留空白副标题，照样能点、能控。用户主动把设备设成离线时 `d.online == false` → 放行 → 照常显示离线，
语义和米家一致。

**挂点必须用 `strictOf`。** `OooOOo0` 是个被反复复用的混淆名，同一个 dex 里就有：

| 类 | `OooOOo0` 的实际签名 | 是不是目标 |
|---|---|---|
| `fusion/MiJiaControlViewHostService`（601） | `(DeviceInfo, Device, View)V` | ✅ |
| `control/card/ControlViewHostService`（601） | `(I, View)V` | ❌ |
| `fusion/MiJiaControlViewHostService`（501） | `(AtomicBoolean, bxa, View)Unit` | ❌ |
| `control/card/ControlViewHostService`（501） | `(Throwable)V` | ❌ |

`HookSniper.hook` 默认是宽松兜底（名字在、形状全变也按名挂），挂到返回 `Unit` 的方法上再
`setResult(null)` 就是一次 NPE。这里用 `Shape.strictOf(null, "DeviceInfo", "Device", "View")`。

### 501 上是另一套挂点（v607）

`OooOOo0` 只对 601 有效。501 上同一个位置叫 **`o0000OOo(DeviceInfo, Device, View)V`** ——
签名和 601 逐字一致，只是混淆名换了；而 501 的控制中心卡片变体叫 **`o00000oO(DeviceInfo, View)V`**，
连 `Device` 参数都没有，是另一个形状。两个都接上，才能覆盖 501：

| 类 | 版本 | 副标题入口 | 签名 |
|---|---|---|---|
| `fusion/MiJiaControlViewHostService` | 601 | `OooOOo0` | `(DeviceInfo, Device, View)V` |
| `fusion/MiJiaControlViewHostService` | 501 | `o0000OOo` | `(DeviceInfo, Device, View)V` |
| `control/card/ControlViewHostService` | 601 | `OooOOo0` | `(DeviceInfo, Device, View)V` |
| `control/card/ControlViewHostService` | 501 | `o00000oO` | `(DeviceInfo, View)V` |

601 上 `o0000OOo` 只落在 `_m_j/*` 等无关类里，两个 host 上都没有，所以多挂这两个名字不会误伤 601。
623 没拿到 apk，结构未知，把三个名字都放进去等它自己命中。

副标题的纯函数在两边也是同一份逻辑、不同宿主：601 是独立 Companion `_m_j/s1a.OooO00o`，
501 是 host 的两个内部类（`MiJiaControlViewHostService$OooO0O0.OooO00o`、
`ControlViewHostService$OooO00o.OooO00o`），签名都是 `(ZZ String String Object String)` 返回内部结果类。
它们不带 did，做不了按设备过滤，所以挂点还是只能在 host 的副标题入口。

### 别认名字，认形状（v608）

v607 那三个名字是逐版本挖出来的，下一版再改一次就全落空 —— 623 没拿到包，这个风险是实的。
所以按名字挂完之后各再补一次「**空名字 + 纯形状**」：

```java
HookSniper.hookOptional(cl, GROUP, host, new String[0],   // 名字列表留空
        Shape.strictOf("void", "DeviceInfo", "Device", "View"), SKIP_SUBTITLE);
HookSniper.hookOptional(cl, GROUP, host, new String[0],
        Shape.strictOf("void", "DeviceInfo", "View"), SKIP_SUBTITLE);
```

`resolve()` 里名字一个都不中时会直接走 `else if (shape != null)` 分支，用 `allDeclared(clazz)`
逐个比形状。也就是说名字列表为空 = 纯按形状扫全类。

**为什么敢按形状扫**（这是关键证据，不能省）：

| 版本 | 融合面板 `(DeviceInfo, Device, View)V` | 卡片 host `(DeviceInfo, View)V` |
|---|---|---|
| 11.11.601 | 1 个（`OooOOo0`） | 0 个 |
| 11.11.501 | 1 个（`o0000OOo`） | 1 个（`o00000oO`） |

两个形状在每个 host 上最多只有 1 个方法，扫出来就是副标题入口本身，不存在误挂。
501 融合面板上还有个 `o00000oO(DeviceInfo, I, LogFrameLayout)V`，多了个 int 和 `LogFrameLayout`，
形状不匹配、自动排除。

**返回类型必须写 `"void"`，不能写 `null`。** `Shape` 里 `ret == null` 的语义是「不看返回值」，
`strictOf(null, ...)` 会把任何 `(DeviceInfo, Device, View)Xxx` 都算命中，再看 `setResult(null)`
就可能把有返回值的方法搞出 NPE。副标题就是设文本，必然是 void。

**最后一条走 `hookOptional`**：601 的卡片 host 压根没有 `(DeviceInfo, View)` 这个方法，
用 `hook` 会在体检页记一条 FAIL，用 `hookOptional` 只记 SKIP。

### did 从哪儿取（v609）

回调里要判断「这台是不是模拟设备」，需要一个 did 去查模块配置。原来的写法只认 `DeviceInfo.getId()`：

```java
Object did = XposedHelpers.callMethod(param.args[0], "getId");   // 只有这一路
```

`getId()` 的方法体只有三条指令 `iget-object v0, v1, DeviceInfo.id; return-object v0`，
而 `DeviceInfo` 是云端下发的卡片数据（Parcelable，`_m_j.qj4.createFromParcel` 里逐字段 readString），
`id` 就是设备 did —— 逻辑上必然如此，米家自己也得靠它把卡片和设备对上。

**但这是「必然」不是「已证」**。万一某版 `id` 语义变了，这条判断会静默失效：不报错、不崩溃，
就是永远不命中，用户看到的现象和没修一模一样 —— 这种 bug 最难查。所以改成两路：

```java
// 1. 融合面板 (DeviceInfo, Device, View) 有 Device，直接读它的 did（先字段、再 getDid()）
// 2. 卡片变体 (DeviceInfo, View) 没有 Device，退回 DeviceInfo.getId()
// 3. 两路都没有 → 返回 null → 放行
```

`Device` 上的 did 是模块全程在用的那个（`findDevice` 就按它查），比 `DeviceInfo.id` 更可信，
所以排在第一位。两路都取不到时宁可不动作 —— 拿个猜出来的 id 去 `setResult(null)`，
万一撞上真机就是「真机卡片没副标题」，比不修更糟。

### 601 的卡片 host 为什么一条没挂

601 的 `control/card/ControlViewHostService` 里**有** `computeSubtitleOutcome$control_cards_release`，
照着这个名字去找入口会以为漏了。实际上它是**死代码**：

```
$ grep -n "computeSubtitleOutcome\$control_cards_release" d10.txt
2458074:  name          : 'computeSubtitleOutcome$control_cards_release'      ← 方法表名字
2458082:  |[4cbea8] com.xiaomi...ControlViewHostService.computeSubtitleOutcome...  ← 定义
（没有第三行）
```

整个 classes10 里 `invoke-static` 到它的地方是 0 处。它是编译器把这个 Kotlin 顶层/伴生函数
内联后留下的孤儿 —— 逻辑已经被抄进调用点了，方法体本身没人用。所以 601 的控制中心卡片
**根本没有副标题刷新这条路径**，不需要挂。

对照 501：那边同类逻辑在 `ControlViewHostService$OooO00o.OooO00o(ZZ...)` 里，
`o00000oO(DeviceInfo, View)` 有 1 处真实调用（classes14 第 522811 行，在 `createCardRoot` 里），是活的，
所以才需要挂它。<sub>（行号与处数 v614 更正，原文写作 522599 / 528668 两处，见附二十六。）</sub>

**判断方法**：碰到「有名字没入口」的情况，先 grep 调用点，别急着按名字硬挂。
零调用的方法挂上去也永远不会触发，只会在体检页多一条 OK 的假象。

### 四条挂载全部 optional（v610）

四个组合本来就是「有的有、有的没有」：

| host | `(DeviceInfo, Device, View)` | `(DeviceInfo, View)` |
|---|---|---|
| 601 融合面板 | 有 | 无 |
| 601 卡片 | 无 | 无（死代码） |
| 501 融合面板 | 有 | 无 |
| 501 卡片 | 无 | 有 |

缺一个属于版本差异，不是故障。v608 里前两条用的是 `hook`（找不到就 FAIL），
会在体检页稳定刷出红条；v610 四条统一成 `hookOptional`，缺失只记 SKIP。

### 601 的完整调用链（v611 补齐）

前面几节一直在说「挂 `OooOOo0`」，但从没验证过它自己有没有被调用 —— 如果它也是死代码，
v606 之后所有版本都是空转。查 classes11 的结果是 4 个真实调用点：

| 行号 | 地址 | 所在方法 |
|---|---|---|
| 773520 | `2f1c4a` | `_m_j.m0a.run()V`（某个刷新 Runnable） |
| 2574167 | `4b72b2` | `MiJiaControlViewHostService.access$refreshSubTitle(host)V` |
| 2579639 | `4b604c` | `MiJiaControlViewHostService.createCardRoot(DeviceInfo, I, Z, Z)View` |
| 2579724 | `4b61a4` | 同上 |

**`createCardRoot` 就是「点开卡片、把卡片视图建出来」那一步。** 完整链条：

```
用户点开卡片
  → MiJiaControlViewHostService.createCardRoot(DeviceInfo, ...)View
  → OooOOo0(DeviceInfo, Device, View)            ← v606 起的 hook 点
  → _m_j.s1a.OooO00o(ZZ String String Object String)   ← 拼接纯函数
  → const-string "offlineSuffix" → 「xx | 设备离线」
  → TextView.setText(...)
```

这就解释了用户的原话「原本没检测到离线，只要点击展开卡片后才提示」：列表里那张卡走的是另一条
数据路径（不带这个副标题），只有 `createCardRoot` 建详情视图时才补副标题，而那一步必然写离线。

**501 对照**：`MiJiaControlViewHostService.o0000OOo` 在 classes20 里**有 3 处调用**
（`createCardRoot` × 2、`o000000o` × 1），和 601 完全同构；卡片 host 的 `o00000oO(DeviceInfo, View)`
有 1 处（classes14 522811，也在 `createCardRoot` 里）。所以 501 的融合面板**确实走这条链**，
v607 挂的两个入口都会触发。

<sub>（本段 v614 更正：v611 当时只 dump 了单个 dex，那份 classes20 的 dump 被截断成 36MB，
数出来是「零调用」，据此写了「501 融合面板不走这条」—— 结论反了。详见附二十六。）</sub>

两个形状都得挂，因为两个 host 只各自提供一个形状，这也是必须用 `hookOptional` 的理由。

**教训**：短混淆名（`o0000OOo` 这种 6 字符）在 84 个 dex 里几乎每个都有同名方法，
拿方法名字符串去 grep 二进制 dex 会得到 84 个假命中，必须按签名去 dexdump 里找调用点。

## 附二十五 · 挂点自检：怎么判断一个 hook 点是不是死的（v613）

附二十四那条「零调用的方法挂上去永远不会触发」是从一次出错里学来的：v611 之前连着几个版本
都在挂 `OooOOo0`，却从没确认过它自己被谁调用。顺着这个教训，把 175 处 `HookSniper.hook*`
调用点整体过了一遍。

### 工具

`tools/mijia_callgraph.py`：dump 每个 dex，抽出所有 `invoke-*` 的目标签名，统计出现次数。

```
$ python3 tools/mijia_callgraph.py build hookapk/mijia-11.11.601.apk /tmp/cg601
dex 12 个，调用目标 307547 个 -> /tmp/cg601/calls.tsv      # 14.8 秒 / 123M

$ python3 tools/mijia_callgraph.py count /tmp/cg601 com.xiaomi.smarthome.fusion.MiJiaControlViewHostService OooOOo0
     4  ...MiJiaControlViewHostService;.OooOOo0:(Lcom/miui/circulate/device/api/DeviceInfo;Lcom/xiaomi/smarthome/device/Device;Landroid/view/View;)V
```

`build` 默认不保留 dump（否则 1.8G），`--keep` 才留，方便按行号回查。

**`count` 返回 0 次时会自己给方向**（v624）。混淆名太容易记错一位 ——
`OooO0o` / `OooO0O0` / `OooOO0o` 是三个不同方法，而且漏写包名时 `count` 会把
`y4f` 拼成 `Ly4f;`，看起来就是「0 次调用」。v621 就栽在这上面：查 `y4f` 得到 0，
一度判成「没人调」，实际是 `_m_j.y4f`，正确调用 97 次。

现在三种情况都有提示：

| 输入 | 输出 |
|---|---|
| `count /tmp/cg601 y4f OooOO0` | `0 次` + 「类名里没有包名，可能需要全限定名」+ **同名候选 `_m_j.y4f` 97 次** |
| `count /tmp/cg601 _m_j.y4f OooOO9` | `0 次` + 列出该类上**真实有调用的 17 个方法**（按次数排） |
| `count /tmp/cg601 com.example.Nope` | `0 次` + 「apk 里没有与之同名的类，检查包名是否拼错」 |

第二条在混淆代码里尤其省事：与其对着 `OooO0o` / `OooO0O0` / `OooOO0o` 反复试，
不如让它把名单直接列出来。

### 601 上的结果

155 个 hook 调用块，能静态解析出「类名 + 方法名」的 110 个：

| 分类 | 数量 | 含义 |
|---|---|---|
| 方法存在且有直接调用 | 43 | 挂点是活的 |
| 方法存在但零直接调用 | 27 | **需要逐个判断**，见下 |
| 601 上根本没有该方法 | 146 | 大部分是提取误报（见末尾） |

### 零调用不等于死代码

27 个里**没有一个是真死挂**，全是静态调用图看不到的间接调用：

| 类型 | 例子 | 为什么查不到 |
|---|---|---|
| Activity 生命周期 | `ScanChooseBluetoothDeviceV2.onCreate` / `onResume` | 框架调的是基类 `Activity.onCreate`，dex 里没有对子类的 `invoke` |
| 定时回调 | `RescanWifiV2Activity.onTimeOut` | 由基类/Handler 派发 |
| RN native module | `MIOTSpecModule.getProperty`、`MIOTBluetoothModuleCore.encryptLockMessage` | JS bridge 按名字反射调用，`@ReactMethod` 不上 invoke 表 |
| 接口回调 | `PaymentCheckPasswordPresenter$CheckAuthCallback.onSuccess` | 实现类被动态分派，直接调用记在接口类型上 |
| 协程续体 | `SpecSceneConfigRepository$batchCheckTCA$1.invokeSuspend` | 由 `BaseContinuationImpl.resumeWith` 动态分派 |

最后一条正好落在场景线上，值得单独记一笔 —— 它差点被误判成死挂点。判据是看这个续体有没有
`create()` / `invoke()`：

```
$1：<init>(OooOOOO, sm3)             ← 只有这两个
     invokeSuspend(Object)Object
$2：<init>(Map, Semaphore, ...)
     create(Object, sm3)sm3          ← SuspendLambda 的特征
     invoke(Object, Object)Object
     invoke(CoroutineScope, sm3)Object
     invokeSuspend(Object)Object
```

`$1` 没有 `create`/`invoke`，它是 `ContinuationImpl`（`suspendCancellableCoroutine` 那一类），
`invokeSuspend` 由父类 `resumeWith` 调；`$2` 有 `create`/`invoke`，是 `SuspendLambda`，
所以它的 `invokeSuspend` 在调用表里直接记着 1 次。查一下父类就能定性：

```
$ grep "BaseContinuationImpl;.invokeSuspend" calls.tsv
      1  Lkotlin/coroutines/jvm/internal/BaseContinuationImpl;.invokeSuspend:(Ljava/lang/Object;)Ljava/lang/Object;
```

**结论**：`batchCheckTCA$1.invokeSuspend` 是活的，v603 那条挂点没问题。

### 一条通用判据

| 现象 | 判法 |
|---|---|
| 有直接调用 | 活的，放心挂 |
| 零调用，但名字是 `onCreate`/`onResume`/`onTimeOut`/`onReceive`/`onSuccess` 之类 | 框架/回调派发，正常 |
| 零调用，`@ReactMethod` / JS bridge 侧的 native module | 反射调用，正常 |
| 零调用，`invokeSuspend` | 看有没有 `create`/`invoke`：有 = 直接调过（查不到说明真没跑）；没有 = 父类 `resumeWith` 派发 |
| 零调用，普通业务方法，也没在任何注解/反射入口出现 | **可疑**，挂上去大概率空转 |

### 提取端还有噪音

「601 上根本没有该方法」的 146 条里混着正则串（`[oO0]{6,9}`）、GROUP 名（`std-plugin-route`、
`home-card-probe`）、类型名（`Device`/`Bundle`/`Context`/`JSONArray`/`Home`）。这是脚本按
「不含点的字符串 = 方法名」抓的副作用，不影响结论，但下次解析前该先过滤掉：类型白名单、
`std-`/`scene-`/`control-`/`ha-`/`lock-` 前缀、以及含 `[` 的正则。

### 一句话

**调用图能证明「有调用」，证明不了「没调用」。** 零调用必须落到上面那张表里逐个定性，
否则就会把「框架回调」当死代码砍掉，或者把「真死挂」当良民留着。

## 附二十六 · 501 的调用图，以及一次被截断的 dump 骗了什么（v614）

附二十五只算了 601。501 有 84 个 dex，用同一个工具补一遍：

```
$ python3 tools/mijia_callgraph.py build hookapk/mijia-11.11.501.apk /tmp/cg501
dex 84 个，调用目标 504740 个 -> /tmp/cg501/calls.tsv      # 30.7 秒 / 285M
```

### 501 的副标题两个入口都是活的

| 类 | 方法 | 调用次数 | 调用点 |
|---|---|---|---|
| `fusion.MiJiaControlViewHostService` | `o0000OOo(DeviceInfo, Device, View)` | 3 | `createCardRoot` × 2（classes20 187520 / 187578）、`o000000o` × 1（189903） |
| `control.card.ControlViewHostService` | `o00000oO(DeviceInfo, View)` | 1 | `createCardRoot`（classes14 522811） |

**结构和 601 完全同构** —— 601 那边 `OooOOo0` 也是 `createCardRoot` 两处加另外两处，都是
「点开卡片建视图时补副标题」这一下。所以 501 从 v607 起挂的那两个入口本来就会触发。

### 附二十四里关于 501 的那两段是错的

v611 写过「`MiJiaControlViewHostService.o0000OOo` 在 classes20 里**零调用**，501 的融合面板不走这条」，
v612 也沿用了「501 上真正活着的是卡片 host 的 `o00000oO`（classes14，522599 / 528668 两个调用点）」。

现在全量扫的结果是：`o0000OOo` 有 3 处、`o00000oO` 只有 1 处、行号是 522811 不是 522599。

原因很具体：当时只 dump 了单个 dex 去看，而那份 `d501_20.txt` 只有 36MB —— **写了一半就断了**。
拿一份截断的 dump 数调用点，只会得到「零调用」这种看起来很有说服力的错误答案，而且自洽
（一个文件里确实没有）。14 / 20 两个 dex 的行号也都跟我当时记的对不上，因为 dump 内容本身是残的。

### 教训：先验完整性，再数调用

单 dex 的 `dexdump -d` 输出量级：

| dex | 大概体量 |
|---|---|
| 601 classes10 / classes11 | 各 ~4 GB 文本量级（实测 4,020,138 / 4,389,902 行） |
| 501 classes20 | 应有 600 万行以上；36MB 那份明显不对 |

判断办法：`wc -l` 看行数是否在百万级；或者直接看文件末尾有没有正常收尾（截断时最后一行通常是半行
指令）。更稳的做法是用 `tools/mijia_callgraph.py` —— 它在同一个进程里 dump 完立刻统计，不会留下
半截文件给后面的人误读。

**一句话**：调用次数可以用来推翻「有调用」，也可以用来确认「零调用」，但前提是统计的那份 dump
是完整的。这次不是工具错，是看的人拿错了数据。

## 附二十七 · 601 卡片其实有第二条副标题路径，以及 `d:` 前缀（v615）

附二十五那套工具用在 501 上，牵出了两条更早的错误结论（v614 修了 501 那条）。继续往下查
「601 上到底有几个地方能写出「设备离线」」，又翻出两处：

### 一、`offlineSuffix` 在 601 上只有两份，不是一份

`offlineSuffix` 这个字符串常量在每个 dex 里只有一条记录，所以数它的 `const-string` 引用
就等于数「拼出设备离线的地方」：

| dex | 宿主 | 签名 | 调用次数 |
|---|---|---|---|
| classes11 | `_m_j.s1a` | `OooO00o(ZZ String String Object String)` | — （被 `OooOOo0` 调，v606 已覆盖） |
| classes10 | `_m_j.np3` | `OooO00o(ZZ String String Object String)` | 2 |

`_m_j.np3` 是 `ControlViewHostService` 的 Companion，和 classes11 那个逐条同构：

```
0005: if-eqz v1, 000a            ← hide
0007:   return op3.OooO00o       ← 直接给空
000e: sget-object v1, Boolean.FALSE
0010: v48.OooO(v5, FALSE)        ← areEqual(offline, Boolean.FALSE)
0014: if-nez v1, 0017            ← 不等就拼
0017: j52.OooO0oo(' ', text, suffix)
```

### 二、v610 说「601 卡片没有副标题路径」是只查了一个名字

当时的依据是 `computeSubtitleOutcome$control_cards_release` 零调用点 —— **那是真的**，
这个方法是编译器内联后的孤儿。错在于它把「这一个名字是死的」推广成了「这条链不存在」。

`np3.OooO00o` 的 2 处调用点都在 classes10：

| 行 | 方法 | 说明 |
|---|---|---|
| 2458085 | `computeSubtitleOutcome$control_cards_release` | 死代码，不执行 |
| 2459049 | **`OooO0o0(DeviceInfo, I, Z, Z)View`** | 活代码，`createCardRoot$default` 与 `OooO0o` 各调一次 |

**逻辑被内联进了 `OooO0o0`**，它自己就是那个「点开卡片建视图」的方法。完整链条：

```
点开卡片
  → ControlViewHostService.createCardRoot$default(DeviceInfo, I, Z, Z)
  → OooO0o0(DeviceInfo, I, Z, Z)View
      · did  = DeviceInfo.getId().removePrefix("d:")   ← 就是这里告诉我们前缀的事
      · online = y4f.OooOO0(did, "prop.online")        ← 模拟 did 查不到 → null
      · device = getDeviceByDid(did)                   ← 拿到是本版靠 SceneDeviceStateHook 造的 Device
      · np3.OooO00o(hide, useFirst, roomName, subtitle, online, getString(offlineSuffix))
  → TextView.setText(...)
  → 日志 "subtitle visible|hidden did=… hasDevice=… controlSubtitle=…"
```

`online` 是 `prop.online` 的 Provider 值，模拟 did 不在 Provider 里 → `null`
→ `!areEqual(null, Boolean.FALSE)` → 拼后缀。**和 fusion 侧是同一个病**，只是入口换了一个。

### 三、`DeviceInfo.getId()` 是 `d:<did>`，v609 那条兜底一直是空转

`OooO0o0` 的字节码里，拿到的 id 先过一次 `_m_j.urf.o000O(id, "d:", "")` 才交给
`getDeviceByDid`。查 `urf.o000O` 是 `takes(CharSequence, String, int, boolean, int)` 走
`indexOf` 再拼接，就是 Kotlin 的 `removePrefix` / `replace` 那一类。旁边还有一处
`urf.o000OO00(id, "c:env")`，实现是 `this.startsWith(prefix)`。

**所以 `getId()` 返回形如 `d:<did>`**，不是裸 did。

v609 写的兜底是「先读 `Device` 的 did，取不到就 `DeviceInfo.getId()`」。前半段没问题
（`Device.did` 就是模块一直在用的那个），**后半段把 `d:xxx` 直接丢给 `findDevice`，
永远查不到 → 永远放行**。后果：

- 融合面板 `(DeviceInfo, Device, View)`：走前半段，正常；
- 卡片 `(DeviceInfo, View)`（501）与 `OooO0o0`（601）：只有后半段，**修复整体没生效**，
  而且不报错、日志里也不会有人注意到 —— 正是 v609 自己写「静默失效最难查」的那种情况。

### 四、v615 的修法

两处都改了：

| 问题 | 改法 |
|---|---|
| `getId()` 带前缀 | 抽 `didOfInfo(DeviceInfo)`：`getId()` 后剥 `d:`，两处入口共用 |
| 601 卡片第二条路径 | `OooO0o0` 入口记 ThreadLocal（这次建卡是不是在线模拟设备），`np3.OooO00o` 的 before 把 `args[4]` 按成 `Boolean.FALSE` |

为什么不直接 hook `OooO0o0` 跳过：它返回 View，`setResult(null)` 会把卡片建崩。也不去改
View 树找副标题 TextView —— 纯函数只认「第 5 个参数严格等于 FALSE 才不加后缀」，把这个参数
按下去就等于让它自己拼出干净文本。

ThreadLocal 只在同线程同步调用链上有效，`OooO0o0 → np3.OooO00o` 是直接 `invoke-static`，
满足条件。两个挂点**必须同时挂上**，只挂一个等于半套：体检页因此对「只挂到一半」记 SKIP
而不是 OK，免得又出现「报告说修了、实际没修」。

### 五、顺带纠正一句 v610 的话

v610 / v610 的表写着「601 卡片：无 / 无（死代码）」。现在应当是：

| host | `(DeviceInfo, Device, View)` | `(DeviceInfo, View)` | `(DeviceInfo, I, Z, Z)View` |
|---|---|---|---|
| 601 融合面板 | 有 | 无 | 无 |
| 601 卡片 | 无 | 无 | **有**（v615 才挂上） |
| 501 融合面板 | 有 | 无 | 无 |
| 501 卡片 | 无 | 有 | 无 |

「有名字没入口」的判断从此要加一步：**查完一个名字是死的，还要确认逻辑有没有被内联到别处**。
办法就是数 `const-string "offlineSuffix"` 这类「只有一个」的常量引用，比按方法名猜靠谱。

### 六、v616 收口

- 前缀还原抽成 `logic/DeviceIds.stripDidPrefix`（纯 Java，无 Android 依赖），
  配 7 条用例：`d:123`→`123`、无前缀原样、`d:`→null、空串→null、null→null、
  `c:env` 不动、`d:d:9`→`d:9`。`verifyLogic` 因此从 24 条变 31 条。
- `OooO0o0` 再补一次「空名字 + 纯形状」兜底：601 的 card host 上
  `(DeviceInfo, int, boolean, boolean)View` 只此一个，方法名换了也还能命中。
- `_m_j.np3.OooO00o` **不**做形状兜底 —— `(ZZ String String Object String)` 这个形状
  在别处太常见，扫全库会误挂；换版本失效就让它记 SKIP，体检页能看见。


## 附二十八、形状兜底只在「按名全不中」时才跑（v617）

### 一、问题不是重复挂载，是重复记账

`HookSniper.hookOnce` 的去重键是「声明类名#方法名/参数数@回调.getClass().getName()」，
所以同一处方法被第二次 `hook` 会直接返回 false —— 不会真的挂两遍，这点一直是对的。
但 `HookSniper.hookOptional` 在「命中了、但全都被去重挡住」时会记一条
`skip("命中 N 个但都已经挂过")`。v610 起每张形状表都是「先按名字挂一遍，再无条件补一遍
空名字纯形状扫描」，于是 601 上的体检页每轮都要多冒 4 条这种 SKIP，看起来像在报问题。

### 二、改法

`ControlCenterStateHook.install()` 里三条形状表都改成：

```java
int byName = hookOptional(..., 名字数组, 形状, 回调);
if (byName == 0) {                       // 只有按名一个都没中，才走形状兜底
    byName = hookOptional(..., new String[0], 形状, 回调);
}
```

覆盖的三处：`CL_SUBTITLE_HOSTS` 的 `(DeviceInfo, Device, View)`、
同 loop 里的 `(DeviceInfo, View)`、以及 601 卡片入口 `OooO0o0` 的
`(DeviceInfo, int, boolean, boolean)View`。

### 三、为什么这样不漏

`HookSniper.resolve()` 的语义本来就是「名字全不中且 shape 非空」才 `allDeclared(clazz)`
扫全类。也就是说「名字一个都没中」恰恰是形状扫描唯一能带来新命中的情况；
名字已经挂上时再扫一遍，命中的必然是同一批方法，只可能被去重挡住。
所以这次改动是纯降噪，挂载范围一点没缩小 —— 623 换了混淆名照样能靠形状命中。

### 四、改完的效果

| 场景 | v616 | v617 |
|---|---|---|
| 601 融合面板 | 1 条 SKIP（补扫撞去重） | 0 条 |
| 601 卡片 host 的 `(DeviceInfo, Device, View)` + `(DeviceInfo, View)` | 2 条 SKIP | 0 条 |
| 601 卡片入口形状兜底 | 1 条 SKIP | 0 条 |
| 501 两张卡 | 各自按名命中，无变化 | 无变化 |

`verifyLogic` 31 条仍全绿，`lintDebug` 无新增。

## 附二十九、建卡标记必须是栈（v618）

### 一、v615 的单值标记怎么漏的

v615 接 601 卡片第二条副标题路径时，用一个 `ThreadLocal<Boolean>` 记「当前这次建卡
是不是在线模拟设备」：入口 `OooO0o0` 的 before `set(TRUE)`，after 无条件 `remove()`；
纯函数 `_m_j.np3.OooO00o` 看到 TRUE 就把 `args[4]` 按成 `Boolean.FALSE`，拼出来就没有
「设备离线」后缀。

问题在**入口会嵌套调自己**。601 上 `OooO0o0(DeviceInfo,IZZ)View` 的两个调用点分别是
`createCardRoot$default` 和 `OooO0o`，v615 当时判断两者在建一张卡的过程中可能再走一次这个入口

- 外层建在线模拟设备的卡 → 标记 TRUE
- 内层（同一线程）建别的卡 → before 先清、再按内层判定（可能是 FALSE）
- 内层 after `remove()` → **把外层的 TRUE 一起清掉了**
- 回到外层，纯函数那层看到的是空 → 不改参 → 副标题照样写「设备离线」

表现就是「大部分时候好了，偶尔还会闪一下离线」，而且日志里「卡片副标题已接管」
只打一次（`sCardSubtitleLogged` 是 CAS 单次），查起来很容易误判成挂点没生效。

> **勘误（v625）**：上面这条「嵌套」推断**经核实不成立**。
>
> 把 `createCardRoot$default` 的方法体整个读了一遍（69 行指令），它只调了
> `getResources()` 和 `OooO0o0`，**没有调 `OooO0o`**；`OooO0o0` 体内也没有调自己、
> 没调 `createCardRoot$default`。两条路径是并列的两个入口，互不嵌套：
>
> ```
> createCardRoot$default(3 次) ──┐
>                                ├──→ OooO0o0(2 次) ──→ np3.OooO00o(2 次)
> OooO0o(4 次) ──────────────────┘
> ```
>
> 所以单值 `ThreadLocal` 在这个结构下**不会丢值**，v618 的栈式改造解决的不是这个问题。
>
> 栈式实现仍然保留 —— 它在非嵌套场景下与单值行为完全等价（push/pop 必然配对），
> 而且万一以后某个版本真的嵌套了也不会出错，代价只是多一个 `ArrayList`。
> 但「时好时坏」的真正成因还没定位到，候选有两个：
>
> 1. `OooO0o0` 体内有 `View.post(Runnable)`（`L_m_j/l83` 三参 lambda）。如果那个
>    Runnable 在下一个消息里再取副标题，ThreadLocal 早已 pop —— 栈式也救不了，
>    得换成「按 did 记的 Map」。
> 2. 云端在线表的时序：`createCardRoot` 补副标题时 `Device.isOnline` 还没翻转（v606 那条说明）。
>
> **候选 1 基本可以排除**：读了 `_m_j.l83.run():()V`（classes10 `23cb80`，44 条指令），
> 它读的是 `DevicePushBindManager` + `JSONObject.optJSONArray("result")` +
> `notifyFindDevice`，日志串是「getIotDevices【路由器发现】 device size =」——
> 是路由器发现设备的回调，跟卡片副标题毫无关系。
>
> 所以现在只剩候选 2（云端在线表时序），而这个在 623 上没法静态确认。

### 二、改法：每层自己一份

```java
// before：本层判定一律入栈（不是模拟设备也入 FALSE），保证 push/pop 不错位
st.push(sim);
// after：只弹本层，栈空才 remove 整个 ThreadLocal
st.pop();
if (st.isEmpty()) sCardBuildStack.remove();
// 纯函数：只看栈顶
if (st == null || !st.topIsSimDevice()) return;
```

要点：

1. **不是模拟设备也要 push(FALSE)**。否则 after 的 pop 会弹掉外层那一层，栈直接错位。
2. **栈空才 `remove()`**。线程池会复用线程，留下空栈对象本身无害，但留着就多一份
   「这线程建过卡」的状态，清干净更省心。
3. 纯函数那层改成读栈顶，而不是读「有没有 TRUE」。原来只要 set 过就是 TRUE，
   嵌套时完全分不清是哪一层。

### 三、抽成纯函数后能测什么

`logic/BuildMarkStack` 是纯 Java（只依赖 `java.util.ArrayList`），单测直接在 JVM 跑：

| 用例 | 验的是 |
|---|---|
| 13a 空栈不当成模拟设备 | 没建卡时纯函数不动手 |
| 13b 空栈出栈不抛且仍为空 | 挂点漏 push 时不能炸 |
| 13c 入栈后栈顶生效 | 正常单层 |
| 13d 内层别的设备 → 栈顶不再生效 | 内层要盖住外层 |
| 13e 内层出栈后恢复外层标记 | **本条就是 v615 的 bug** |
| 13f 出到栈空且不再残留 | 不把状态带给下一台设备 |

`verifyLogic` 从 31 条涨到 37 条。

### 四、教训

>`ThreadLocal` 当「进入某段逻辑」的标记用，只要那段逻辑可能递归或间接重入，
>就一定是栈，不能是单值。`after` 里无条件 `remove()` 是最容易写、也最容易漏的那一行。

## 附三十、真正的总闸是属性读取（v619）

### 一、为什么前面几版都只是「逐条堵」

v606 跳 `updateSubTitle`、v607 补 501 的两个入口、v615 接 601 卡片的 `OooO0o0` → `np3`、
v618 修标记嵌套 —— 修的全是「谁去读在线状态」的这些**消费点**。
消费点每版都可能改名，改一次就得重查一遍，本质是在下游打补丁。

这一次往上游走了一步：**它们读的到底是什么**。

### 二、`_m_j.y4f#OooOO0(String did, String key)Object` 全文就 11 条指令

```
3349bc: invoke-virtual {v0, v1, v2}, L_m_j/y4f;.OooO0o:(String,String)Lcom/xiaomi/smarthome/state/ValueEntry;
3349c2: move-result-object v1
3349c4: if-eqz v1, 0009
3349c6: iget-object v1, v1, Lcom/xiaomi/smarthome/state/ValueEntry;.OooOo:Ljava/lang/Object;
3349cc: goto 000a
3349d0: (0009) const/4 v1, #int 0
3349e0: (000a) return-object v1
```

就是「查本地状态仓库 → 查到返回条目的值 / 查不到返回 null」。
`y4f` 是状态仓库的单例（`u0g.Oooo0oO()` 取，208 处调用），`OooOO0` 本身被调用 **97 次**。

**关键事实：模拟设备的 did 米家从没跟云端同步过，仓库里永远没有它的条目。**
所以 `OooOO0(did, "prop.online")` 对模拟设备恒为 null —— 这不是时序问题，是结构性的。
`OooO0o0` 里把它当 `p4` 传给 `np3.OooO00o`，那边只认「严格等于 `Boolean.FALSE` 才不拼后缀」，
null 自然被当成「不是 FALSE」，于是照拼「设备离线」。**这条链到此为止，闭环了。**

### 三、填 `TRUE` 为什么是安全的

不是猜的，是**真机在同一位置拿到的值就是 `Boolean.TRUE`**。
同一条代码路径真机天天在跑（真机 did 在仓库里有条目、条目里 `prop.online` 就是 TRUE），
所以 `TRUE` 是这个参数域里的合法取值，不是我们编的。

命中条件收得很紧，三条同时满足才动手：

1. did 是**配置里启用且在线的**模拟设备（关掉在线的模拟设备照原样走，用户手动设离线仍然生效）
2. key **严格等于** `"prop.online"`（`prop.power`、`prop.online ` 带空格、大小写不同都不动）
3. `_m_j.y4f` 上能找到 `(String,String)Object`（名字 `OooOO0` 优先，找不到就纯形状扫）

命中就 `setResult(Boolean.TRUE)` 并跳过原查询 —— 等价于「原方法返回 null 之后再填值」，
只是省掉一次必然失败的查表。任何异常都 `catch` 后放行。

### 四、为什么它比前两版稳

| | v606–v618 的路子 | v619 |
|---|---|---|
| 依赖 | 入口方法名 / 形状，逐个版本核对 | 一个属性读取方法 |
| 挂点数量 | 卡片要 2 处同时命中才算生效 | 1 处 |
| 状态载体 | ThreadLocal（v618 才改成栈） | 无 |
| 覆盖面 | 只有卡片 / 融合面板副标题 | **所有**读 `prop.online` 的地方（601 上 23 处字符串引用） |
| 623 换名风险 | 高（`np3` 换了就整条失效） | 低（`y4f` 是状态仓库，名字比 UI 层稳定；且仍留了纯形状兜底） |

前面那些挂在消费点的 hook 全部保留 —— 它们是第二道防线。v619 只是把根也接上了。

### 五、查这个问题的一般方法（可复用）

1. 找到症状里那个字符串常量（这里是 `offlineSuffix`），数它在哪些 dex 出现 —— 字符串常量每个 dex 只有一份。
2. 对每个出现点读方法体，判断是「判定」还是「拼接」。
3. **继续往上追一格**：判定用的那个值是哪个方法返回的？那个方法是不是一个通用读取入口？
4. 通用入口通常名字最稳定、调用点最多，也最适合下手。
5. 在通用入口改的时候，**只补空值、不动已有值**，并且要求「填进去的值必须是该位置的真实合法值」。

## 附三十一、在线属性有两个读取入口（v620）

### 一、`OooOO0` 不是唯一的

附三十说「`_m_j.y4f#OooOO0(did, key)` 是总闸」。这句话只对了一半 ——
同一个类上还有一个重载，方法体**逐条同构**：

```
33498c: invoke-static {v1}, L_m_j/v6;.Oooo0:(Lcom/xiaomi/smarthome/device/Device;)Ljava/lang/String;
3349a2: move-result-object v1              // did = v6.Oooo0(device)
3349a4: invoke-virtual {v0, v1, v2}, L_m_j/y4f;.OooO0o:(String,String)Lcom/xiaomi/smarthome/state/ValueEntry;
3349aa: move-result-object v1
3349ac: if-eqz v1, 000d
3349b0: iget-object v1, v1, Lcom/xiaomi/smarthome/state/ValueEntry;.OooOo:Object
3349b4: goto 000e
3349b6: (000d) const/4 v1, #int 0
3349b8: (000e) return-object v1
```

差别只有一处：入参是 `Device` 而不是 did 字符串，方法自己先 `v6.Oooo0(device)` 取 did。
**两条路查的是同一张表，所以模拟设备在两条路上都是 null。**

### 二、4 个调用点全是通用读取

| dex 位置 | 上下文 | key 来源 |
|---|---|---|
| classes11 `28cadc` | `PropertyDefinition.getIdKey()` 之后 | spec 属性 id |
| classes11 `683846` | `CardItem.isPropNull(...)` 之前，`parsePropValue:` 日志 | 卡片参数 |
| classes11 `683f74` | `ProfileCardType.sendRequest operation:` 日志附近 | 卡片参数 |

key 都是**调用方传进来的属性键**，不是写死的常量 —— 也就是说完全可能等于 `prop.online`。
只补 `OooOO0` 就等于只堵了「按 did 读」这一半。

### 三、改法与判定复用

`FILL_PROP_ONLINE_DEVICE` 和 `FILL_PROP_ONLINE` 共用同一个判定
`PropOnlineFill.shouldClaim(...)`，区别只在取 did：

```java
// 一条路入参就是 did
if (!(didArg instanceof String)) return;
// 另一条路入参是 Device，走既有的 readDid（先读 did 字段、再退回 getDid()）
Object didObj = readDid(param.args[0]);
if (!(didObj instanceof String)) return;
```

注意 `readDid` 返回的是 `Object`（字段类型不保证是 String），必须先 `instanceof` 再强转 ——
v620 第一次编译就是在这里报的 `Object cannot be converted to String`。

### 四、体检页的口径

```
两个都挂上  → ok   「两个读取入口都已接管」
只挂到一个  → ok   「已接管 N 个读取入口（另一个形状本版没找到）」
一个都没中  → 不报 propOnline 这一项
```

中间那档故意写「已接管 N 个」而不是 SKIP：它确实生效了一部分，但不是一个干净的 OK。
换成 623 之后如果只命中一个，这行字就是最早能看到的线索。

### 五、还没接的那个

`OooOO0o(String did)Map`（8 处调用）返回一台设备的**整张属性表**。
如果某个消费方拿这张表判在线，模拟设备拿到空 Map 同样会判离线。
但往里塞一条 `prop.online -> TRUE` 会污染所有遍历这张表的 UI（属性列表可能多出一行），
收益与风险不成比例，**本版不动**，先记在这里。

### 六、23 处 `prop.online` 消费点的全量归类（v620 后补）

前面几节一直在猜「还有没有别处」。这一节把它一次数清：601 上 `const-string "prop.online"`
一共 **23 处**（classes10 17 处 / classes11 3 处 / classes12 3 处），逐个看它所在方法里
调的是哪个 `_m_j.y4f` 入口。

| dex:行 | 所在方法 | 方法内调用的 y4f 入口 | 是否走 v619/v620 挂点 |
|---|---|---|---|
| classes10:60167 | `_m_j.ao3.onChanged` | `OooOO0` | ✅ 是 |
| classes10:413107 | `_m_j.jn3.invoke` | `OooOO0` | ✅ 是 |
| classes10:2436479 | `control.OooOO0O.OooO0OO(DeviceInfo…)` | （无 y4f 调用） | — |
| classes10:2436522 | 同上 | `Oooo0OO` | — |
| classes10:2436624 | 同上 | `Oooo0OO` + `OooOO0` | ✅ 是（读的那一半） |
| classes10:2436734 | 同上 | `Oooo0OO` | — |
| classes10:2449146 | `control.card.ControlCardRender.renderCard$lambda` | （无） | 推送回调，模拟设备不触发 |
| classes10:2449484 | `control.card.ControlCardRender.onStateChanged` | （无） | 推送回调，不触发 |
| classes10:2454655 | `control.card.ControlViewHostService$handleDeviceT…` | （无） | 转发 `RCTDeviceEventEmitter`，不触发 |
| classes10:2455462 | 同上 | （无） | 同上 |
| classes10:2458980 | `control.card.ControlViewHostService.OooO0o0` | `OooOO0` | ✅ 是（v615 那条卡片路径就读这里） |
| classes10:2504829 | `controls.MiControlsProviderService$3.lambda$onRea…` | （无） | 推送处理 |
| classes10:2509088 | `controls.MiControlsProviderService.updateOnlineState` | （无） | 推送处理，只改 `mCacheMap` |
| classes10:3614953 | `fragment.SingleDeviceFragment$openDevice$1$1$1$1$…` | （无） | — |
| classes10:3615741 | 同上 | （无） | — |
| classes10:3616619 | 同上 | `OooOO0` | ✅ 是 |
| classes10:3617944 | `fragment.SingleDeviceFragment.onCreateView` | `OooOO0` | ✅ 是 |
| classes11:2645409 | `fusion.data.FusionControlDataManager$stateUpdater$2$1` | （无） | `OnStateChangedListener` 推送回调，不触发 |
| classes11:2645440 | 同上 | （无） | 同上 |
| classes11:3987562 | `newui.card.OooO0O0.OooO0Oo` | `OooOO0` | ✅ 是 |
| classes12:2882610 | `state.StateHolderImpl#notifyPropChangedListener` | （无） | 状态变更通知的日志分支，不读值 |
| classes12:2999693 | `widget.ControlDeviceRender.renderCard$lambda$6` | （无） | 推送回调，不触发 |
| classes12:2999880 | `widget.ControlDeviceRender.onStateChanged` | （无） | 同上 |

结论：

- **凡是「主动读当前在线值」的地方，全部经 `OooOO0`** —— 也就是 v619 已经接管的那一个入口。
  没有第三套读法。
- 剩下那些「无 y4f 调用」的，基本都是 `onStateChanged` 这类**推送回调**：
  它们只在云端推 `event.dev_online` / `prop.online` 时才动，而模拟设备的 did 云端不存在、
  永远不会有推送。所以这些分支对模拟设备本来就是死的，不需要挂。
- `OooO0o0`（v615 那条卡片路径）在表里赫然在列，它读的就是 `OooOO0` ——
  这也反过来印证了附三十「v619 才是根」的判断。

### 七、`OooOO0o(String)Map` 为什么没动

`OooOO0o(did)` 返回一台设备的整张属性表，8 处调用。逐个看过，**没有一处拿它读在线**：

| 位置 | 上下文 | 用途 |
|---|---|---|
| classes11:391422 | 设备/房间数据组装（附近有 `roomID` / `isNewDevice` / `deviceStat`） | `Map.isEmpty()` 判空 |
| classes11:677420 / 6774a8（同一方法 `newui.card.o0ooOOo#o000O0o`） | 净水器滤芯 `event.pure_water_record` 解析 | `containsKey` + `get` 取指定 key |
| classes11:1b3576 | 净水器滤芯记录写入分支 | 取 `event.pure_water_record` 的值 |
| classes11:41c432 / 41cd00 | 属性列表组装 | `entrySet()` 遍历全部属性 |
| classes11:41d392 | miot-spec 接口响应解析（附近有 `code` / `message` / `result`） | 取缓存里的响应体 |
| classes11:68372e | `CardItem.isPropNull` 之前 | 取单个属性值做数值/颜色解析 |

68372e 那处最典型：`map == null` 直接返回 `false`，否则 `map.get(key)` 拿 `ValueEntry`。
它取的是**调用方指定的那一个属性**，不是在线判定。其余几处也都取的是具体 key 或整表遍历，
没有一处问「这台设备在线吗」。

往这张表里塞 `prop.online -> TRUE` 会让所有遍历它的 UI 多一行属性，
收益（无）和风险（属性列表多一项）不成比例，**保持不动**。

## 附三十二、属性仓库的类名跨版本不可移植（v621）

### 一、v619/v620 埋下的隐患

v619 找到了真正的总闸 —— 属性读取 —— 然后把挂点写成了：

```java
HookSniper.hookOptional(cl, GROUP, CL_PROP_STORE_601, ...)   // CL_PROP_STORE_601 = "_m_j.y4f"
```

v620 补第二个重载时沿用了同一个常量。两版都只在 601 上核对过，**从没回头看 501**。

### 二、回头看 501 发现的事实

501 上也有 `_m_j.y4f` 这个类，但它是个 **JSON 解析器**：

| 类 | dex | 方法 | 调用情况 |
|---|---|---|---|
| `_m_j.y4f`（501） | classes27 | 只有 `<init>()V` 和 `parse(String)Object` | `<init>` **1 次**、`parse` **0 次** |

也就是说 501 上这个同名类不是「名字被别的类占了」那么简单 ——
它连自己那个 `parse` 都没人调，整个类是死的。`count` 直接给出来：

```
$ python3 tools/mijia_callgraph.py count /tmp/cg501 _m_j.y4f
     1  L_m_j/y4f;.<init>:()V
```

501 上真正的属性仓库是**真名没混淆**的
`com.xiaomi.smarthome.state.SmartHomePropManager`（classes19）。方法序列与 601 的 `_m_j.y4f` 一一对应：

| 语义 | 501 | 601 |
|---|---|---|
| 读一条属性 | `Oooo00O(String,String)Object`（**106 处调用**） | `OooOO0(String,String)Object`（97 处） |
| 按 Device 读 | `OooOooo(Device,String)Object` | `OooO(Device,String)Object` |
| 取 ValueEntry | `OooOoOO(String,String)ValueEntry` | `OooO0o` |
| 整张表 | `Oooo0(String)Map` | `OooOO0o` |
| 写入 | `OooOo0O` / `OooOo0o(String,String,Object,J,B)V` | `Oooo0OO` / `Oooo00o` |
| 变更序列号 | `OooOoo` / `OooOooO(...,String)J` | `OooO0oO` |

**同一个类、同样的方法序列，两个版本两套完全不同的名字。** 601 被 R8 改名、方法名整套重分配；
501 上那个同样的混淆名反而是个无关的解析器。这正是「硬编码混淆名必死」的教科书案例：
v619/v620 的修复**只在 601 生效，在 501 上是空转**（而且不报错，因为 `hookOptional` 对「类存在、
方法名不在」只记 SKIP，形状兜底又恰好扫到了 `parse` 之外没有 `(String,String)Object`）。

### 三、找到了跨版本的线索：内部类名字没被改

601 上外部类 `com.xiaomi.smarthome.state.SmartHomePropManager` **不存在**（被改名了），
但它的**内部类名字保留了下来**，都在 classes12.dex：

| 内部类 | 构造函数签名 | 方法 |
|---|---|---|
| `SmartHomePropManager$onChanged$1` | `<init>(L_m_j/y4f;)V` | `OooO00o` / `OooO0O0(L_m_j/y4f;String;String;Object;JB)V`、`onStateChanged` |
| `SmartHomePropManager$1$1` | `<init>(L_m_j/y4f;)V` | `onPause` |

**内部类构造函数的第一个参数类型，就是改名后的外部类。** 这给了一条不依赖外部类名的推断路径。

两个版本都静态核实过，而且逐条同构：

| | 501（真名没混淆） | 601（R8 改名） |
|---|---|---|
| `$onChanged$1.<init>` | `(Lcom/xiaomi/smarthome/state/SmartHomePropManager;)V` | `(L_m_j/y4f;)V` |
| `$1$1.<init>` | `(Lcom/xiaomi/smarthome/state/SmartHomePropManager;)V` | `(L_m_j/y4f;)V` |
| 实例方法 | `onStateChanged` / `onTimeChanged`（同签名） | 同 |
| 合成静态 | `OooO00o` / `OooO0O0` + 两个 `$lambda$`（同签名） | 同 |

方法序列（`<init>` → `onStateChanged` / `onTimeChanged`，各带一个合成静态转发 + 一个 lambda）
在 501 和 601 上一模一样，只在**参数类型**上一个是真名、一个是混淆名 ——
也就是说这条线索不是「601 观察到、501 推测」，两版都是核实过的事实。

### 四、改法：候选逐个试、类存在才挂

```java
for (String store : propStoreCandidates(cl)) {          // 有序候选
    Class<?> storeCls = HookUtil.findClassQuiet(store, cl);
    if (storeCls == null) continue;                      // 不存在就别挂，免得刷一条 SKIP 噪音
    // 读一条属性：先按名 OooOO0，不中再纯形状 (String,String)Object
    // 按 Device 读：先按名 OooO，    不中再纯形状 (Device,String)Object
}
```

候选来源三路：

1. `_m_j.y4f`（601 已知混淆名）
2. `com.xiaomi.smarthome.state.SmartHomePropManager`（501 已知真名）
3. 读 `SmartHomePropManager$onChanged$1` / `$1$1` 的构造函数参数，用
   `PropStoreLocator.pickFromCtorParams` 取「第一个既不是基本类型、也不是值/字符串类型的引用类型」，
   得到 601 上的 `_m_j.y4f`、501 上的 `SmartHomePropManager`，以及 623 及以后的新名字。

用的是 `hookOnClassOptional(Class, ...)` 而不是 `hookOptional(ClassLoader, className, ...)`——
后者在类不存在时会走 `HookScout.await` 延迟挂并记一条 `skip("类尚未加载…")`，
在「候选逐个试」的循环里会白刷两条噪音。这里已经自己判过存在性，直接挂。

**误挂风险**：候选里可能挑到「类存在但没有读属性方法」的（501 的 `_m_j.y4f` 就是）。
两条形状都要求精确的 `(String,String)Object` / `(Device,String)Object`，
那种类上一条都命中不了，`hit == 0` 不计入命中、也不写进体检页的类名列表。

### 五、`PropStoreLocator` 单测（第 15 组，6 条）

| 用例 | 输入 | 期望 |
|---|---|---|
| 15a | `[_m_j.y4f, String, String, Object, long, byte]` | `_m_j.y4f` |
| 15b | `[com.xiaomi.smarthome.state.SmartHomePropManager]` | 自身 |
| 15c | `[String, Object, int]` | `null` |
| 15d | `null` / `[]` | `null` |
| 15e | `[null, "", _m_j.Abc, String]` | `_m_j.Abc` |
| 15f | `[boolean, long, _m_j.Abc]` | `_m_j.Abc` |

`verifyLogic` 44 → **50 条**。

### 六、教训

**「在某一版上验证通过」不等于「这个锚点是对的」。** v619 的正确性论证（真机在同一位置拿到的
就是 `Boolean.TRUE`）是可靠的、逻辑没问题；错的是「怎么找到那个位置」—— 用了混淆名。
判断一个挂点是否可移植，要问的不是「这一版挂上了吗」，而是「下一版它还叫这个名字吗」。
内部类、注解、字符串常量、方法**形状+序列**，这些通常比外部类名活得久。

**跨版本核对要趁早。** v619 找到总闸的当天就手上有 501 的包，但只核了 601。
如果 v619 当时顺手在 501 上 `count` 一次，会发现 `_m_j.y4f` 只有 `<init>` 和 `parse`，
这个坑当场就能避开。

## 附三十三、下拉磁贴的在线态不走属性读取（v622）

### 一、为什么要查这一条

v619–v621 把属性读取（`prop.online`）这条总闸接住了，601 上 23 处消费点全部归到
`OooOO0` / `OooO` 两个入口。但下拉控制中心的磁贴是**另一套数据模型** ——
`MiControlsProviderService` 维护自己的 `mCacheMap<String, DeviceShadowEntity>`，
查询走 `createPublisherFor` / `createPublisherForAllAvailable`，和融合面板的
`DeviceInfo` 完全是两条路。

悬着的问题是：磁贴上的在线态是不是也要接？如果不接，模拟设备在磁贴上会不会显示离线？

### 二、`DeviceShadowEntity` 的 4 个构造点

`DeviceShadowEntity` 是 Kotlin data class，11 个参数（9 个 String + `I` + `Z`），
最后一个 `Z` 就是 `online`。全量 `dexdump` 里 `invoke-direct … DeviceShadowEntity;.<init>` 只有 4 处：

| 位置 | 宿主 | online 从哪来 |
|---|---|---|
| classes10 `4da896` | `DeviceShadowEntity$Creator.createFromParcel` | `Parcel.readInt()` 非零即 true —— 反序列化，不是源头 |
| classes10 `4dabc8` | `DeviceShadowEntity.copy` | 形参原样传 —— `copy` 自身 |
| classes11 `217770` | 通用「Device → 影子实体」构造 | `iget-boolean v11, v3, Lcom/xiaomi/smarthome/device/Device;.isOnline` —— **读字段** |
| classes12 `1dd7c8` | `FreqScene` 快捷场景磁贴 | 常量 `""`，设备字段全空 —— 场景不是设备 |

classes11 那处的上下文一眼能认出是「把一台 `Device` 铺成影子实体」：附近依次是
`v6.Oooo0(Device)` 取 did、`OooOo0(Device)` 取 urn、`Device.model` / `Device.name` /
`Device.specUrn` 字段、`Device.getIsSetPinCode()`，以及
`iget-boolean v11, v3, Device.isOnline`。

**结论：磁贴的在线态来自 `Device.isOnline` 字段，不经过 `prop.online` 读取。**

### 三、所以这条线不用接

`Device.isOnline` 是模块一直在维护的字段（v585 的 `GUARD_ONLINE` 挂
`Device#toggleOnline`，就是防它被翻回 false）。属性读取那条 hook 管的是
`prop.online` 这个**属性 key**，磁贴根本不问这个 key。

这也解释了为什么从头到尾没人报过「磁贴显示设备离线」——
这条通道本来就是靠 `Device.isOnline`，而模块把这个字段是对的。

反过来也说明：**如果哪天磁贴上真的显示离线了，排查方向是 `Device.isOnline` 本身
（谁把它改成 false 了），不是去加属性 hook。**

### 四、`updateOnlineState` 是推送侧，不是构造侧

顺带把 `MiControlsProviderService#updateOnlineState(String,String,Object,LinkedList)` 读完
（103 条指令），它只处理三件事：

```
if (!"event.dev_online".equals(prop) && !"event.dev_offline".equals(prop)
    && !"prop.online".equals(prop)) return;          // 其它属性直接返回

if ("prop.online".equals(prop)) online = Boolean.TRUE.equals(value);   // 属性变更
else                            online = "event.dev_online".equals(prop); // 事件

for (String did : dids) {
    DeviceShadowEntity e = mCacheMap.get(did);
    if (e == null) continue;
    if (e.isOnline() == online) continue;
    mCacheMap.put(did, DeviceShadowEntity.copyOnline(e, online));
    log("updateOnlineState: … prop:" + prop + " online:" + online);
}
```

它是**收到推送后改缓存**，不构造实体；而且模拟 did 在云端不存在，永远不会收到
`event.dev_offline` / `prop.online` 的推送。唯一的入口是 v585 已经守住的
`toggleOnline`（本地调用），所以这条线也是闭环的。

### 五、体检页汇总（v622）

四道防线分散在三条文案里不好判断，v622 合成一条：

| 显示 | 含义 |
|---|---|
| `离线防线 4/4 已就位` | 副标题跳过 + 卡片改参 + 属性读取两个入口全中，这一版闭环 |
| `离线防线 N/4，缺：…` | 缺的那几处本版没命中，对应 UI 可能仍显示「设备离线」 |
| `离线防线 0/4` | 四条全不中 —— 这一版把这几个方法的形状都改了，需要重新定锚 |

用户实际跑的是 623，而这四道挂点全是拿 501 / 601 的字节码定的，
这条汇总就是给「623 上到底命中没有」这个问题准备的答案。

### 六、这四道不是同一等级（v623 修正口径）

v622 把四道合成一个「4/4」，口径糊了 —— 缺了「加强层」和缺了「核心层」完全不是一回事。

| 层 | 挂点 | 在哪拦 | 依赖什么 | 失效后果 |
|---|---|---|---|---|
| 核心 ① | `SKIP_SUBTITLE` | 融合面板 / 卡片 host 的 `updateSubTitle` 入口 | 形状 `(DeviceInfo,Device,View)V`、`(DeviceInfo,View)V` | 卡片直接写「设备离线」 |
| 核心 ② | `MARK_CARD_BUILDING` + `FORCE_CARD_ONLINE` | 601 卡片第二条路径：建卡入口 + 纯函数 `np3.OooO00o` | 形状 `(DeviceInfo,int,boolean,boolean)View` + ThreadLocal 栈 | 同上 |
| 加强 ③ | 属性读取 `(did,key)` | 属性仓库 | **属性仓库类名**（每版都变） | 详情页等处在线状态不同步 |
| 加强 ④ | 属性读取 `(Device,key)` | 属性仓库 | 同上 | 同上 |

核心层两条**都在 UI 入口处，不经过属性仓库**。所以即使 v619–v621 那层在 623 上完全没挂上，
只要 ①② 在，卡片就不会写「设备离线」。

现在报三档：

| 显示 | 含义 |
|---|---|
| `离线防线已完整就位（核心 2/2 · 加强 2/2）` | 全中 |
| `卡片副标题防线已就位（核心 2/2）；加强层 M/2 未命中（缺 …）` | **正常结果**：用户报的问题已修好，只是别处可能不同步 |
| `核心防线 N/2（缺 …）—— 卡片仍可能写「设备离线」` | 真问题，要重新定锚 |

### 七、为什么核心层抗改名

两条核心挂点认的都不是「类名 + 方法名」，而是**形状**：

- `(DeviceInfo, Device, View)V`、`(DeviceInfo, View)V` —— 参数里的 `DeviceInfo` 和 `Device`
  是跨包 API，501 到 601 都没被 R8 动过；`updateSubTitle` 这个名字 601 变成 `OooOOo0`、
  501 变成 `o0000OOo`，但形状没变。
- `(DeviceInfo, int, boolean, boolean)View` —— 同理。

核心 ② 涉及的四个方法在 601 上的实际调用次数（`count` 实测）：

| 方法 | 被调用 | 说明 |
|---|---|---|
| `ControlViewHostService.createCardRoot$default` | 3 次 | 建卡默认参数入口 |
| `ControlViewHostService.OooO0o` | 4 次 | 带 `Device` 的建卡入口（只有一个分支走 `OooO0o0`） |
| `ControlViewHostService.OooO0o0` | 2 次 | 上面两个各调一次 |
| `_m_j.np3.OooO00o` | 2 次 | 一次来自 `OooO0o0`（活），一次来自 `computeSubtitleOutcome`（v610 已判定为内联后的死方法） |

四处全部 > 0，说明核心 ② 的挂点链是活的 —— 这也是 v625 顺手核出来的。

另外还有一层天然保护：`FORCE_CARD_ONLINE` 的 `before` 第一步是
`if (st == null || !st.topIsSimDevice()) return;`。它的形状
`(boolean, boolean, String, String, Object, String)` 很通用，纯形状扫描可能误挂到别的类上，
但**不在建卡栈里就直接返回**，误挂也不会改参。这是「宽松挂、严格用」的一个正面例子：
挂载点可以容忍模糊，副作用必须在回调里自己把住。

---

## 附三十四：v626 离线防线判定口径修正 + 纯函数候选化

### 一、起因：501 上的体检页在骗人

v623 把离线防线分成核心/加强两层，判定写成：

```java
boolean coreSubtitle = subtitle > 0;              // 两个形状的命中数加在一起
boolean coreCard = cardMark > 0 && cardPure > 0;  // 只认「建卡标记 + 纯函数改参」
```

在 601 上这是对的，因为 601 的卡片 host 两个副标题形状都没有，只能靠兜底。
但 501 不是：它的卡片 host 上有一个 `(DeviceInfo, View)V`（`o00000oO`），
这个形状包含在 `CL_SUBTITLE_HOSTS` 的循环里，**入口就已经挡死了**。

结果 501 上实际状态是「融合面板挡住了、卡片也挡住了」，体检页却因为
`cardPure == 0`（501 没有 `_m_j.np3` 这个类）判成「核心 1/2，卡片仍可能写设备离线」。
一条纯误报 —— 而体检页的价值全在「说 OK 就真 OK」，误报比不报更糟。

### 二、修法：两条路占一条就算挡住

两个形状覆盖的是**两条不同的实现路径**，不是同一条路上的两道工序：

```
① 融合面板   (DeviceInfo, Device, View)  →  subtitleDev
② 卡片侧     (DeviceInfo, View)          →  subtitleCard     ← 501 走这条
             或 建卡标记 + 纯函数改参                      ← 601 走这条
```

判定抽到 `logic/OfflineGuardLevel`：

| 方法 | 作用 |
|---|---|
| `fusion(boolean)` | 融合面板那条 |
| `card(int cardEntry, int cardMark, int cardPure)` | `cardEntry > 0 \|\| (cardMark > 0 && cardPure > 0)` |
| `cardRoute(...)` | 返回「入口直挡」/「建卡 + 改参兜底」/「两条都不通」，进日志和体检页 |
| `core(...)` | 0/1/2 |
| `missing(...)` | 「融合面板副标题刷新、卡片副标题」这种清单 |

第 16 组 12 条单测盯着它（16a–16f），合计 62 条。特别覆盖了「只有建卡标记没有纯函数」
和「只有纯函数没有建卡标记」两种半套 —— 这两种都不算挡住，因为 601 上两者必须配对才有意义。

### 三、顺带：副标题纯函数改成候选列表

`CL_SUBTITLE_PURE_601 = "_m_j.np3"` 这个锚点跟 v621 修过的属性仓库是同一类问题：
**独立类名跨版本不可移植**。501 上这段拼接逻辑藏在两个 host 的内部类里：

| 版本 | 落点 | 返回类型 | 活调用来自 |
|---|---|---|---|
| 601 | `_m_j.np3` | `_m_j.qp3` | `OooO0o0`（1 次）、`computeSubtitleOutcome`（死） |
| 501 卡片 | `ControlViewHostService$OooO00o` | `OooO0O0` | `o00000oO`（1 次）、`computeSubtitleOutcome`（死） |
| 501 融合 | `MiJiaControlViewHostService$OooO0O0` | `OooO0OO` | 待核（`o0000OOo` 被 SKIP 挡住，实际调不到） |

所以改成 `CL_SUBTITLE_PURE_CANDIDATES` 数组，`for` 循环 + `findClassQuiet` 判在不在，
在就 `hookOnClassOptional`（不走 `hookOptional`，避免类不存在时刷 SKIP 噪音）。

501 上挂这条**功能上不是必需的**：`subtitleCard` 已经把 `o00000oO` 挡住了，
纯函数根本不会被调到。挂上不多余，因为 `FORCE_CARD_ONLINE` 的 `before` 第一步是栈判空。

### 四、新工具：`tools/mijia_offline_audit.py`

v606 到 v625 这二十版，每换一个米家版本都要手工做一遍
「dump dex → grep 类名 → 数调用次数 → 判断形状唯不唯一」，一轮几十分钟，
而且极易出错（v611 就因为只 dump 了单个被截断的 dex 得出了「501 零调用」的反向结论）。

现在一条命令：

```bash
python3 tools/mijia_offline_audit.py hookapk/mijia-11.11.601.apk --workdir /tmp/aud601
```

它建索引 + 调用图，然后按形状扫出四道防线的所有落点、每处的调用次数、属性仓库候选，
最后给出「这一版装上去体检页大概会显示什么」。两个版本的实测输出：

| | 601 | 501 |
|---|---|---|
| 核心① 融合面板 | `MiJiaControlViewHostService.OooOOo0` 4 次 | `o0000OOo` 3 次 |
| 核心② 卡片 | 入口形状 0 个 → 兜底：`ControlViewHostService.OooO0o0` 2 次 + `_m_j.np3.OooO00o` 2 次 | `o00000oO` 1 次 |
| 加强③④ | `_m_j.y4f`（`OooOO0` 97 / `OooO` 4） | `SmartHomePropManager`（`Oooo00O` 106 / `OooOooo` 4） |
| 体检页预测 | 核心 2/2 · 加强 2/2 | 核心 2/2 · 加强 2/2 |

拿到 623 的包之后，一条命令就能知道 v596–v605 那批场景改动和 v606–v626 这条离线线
在 623 上到底命中了几个 —— 不用再猜。

v629 又补了两块：

- **⑤ `toggleOnline` 守卫点**。用户最初那句「原本没检测到离线，一点开卡片就提示离线」，
  直接修复点是 `Device#toggleOnline(Z)V` 上的拦截（非 optional 挂点），而脚本原来只核四条形状、
  没核它 —— 等于漏掉了最贴症状的那一处。现在会打出方法在不在、被调多少次，并在体检页预测里
  补一行「在线态挂点：toggleOnline ✓/✗」。
- **自检**（见下）。

v629 起脚本开头还会先做一次**自检**：把 `LOOSE_POINTS` 里写的期望形状，和
`hook/ControlCenterStateHook.java` 里现役的 `Shape.looseOf/strictOf(...)` 逐条对一遍。
对不上就直接打 `✗ 脚本有、代码里没有 —— 这一行已经过期`。加这一节的原因是
脚本比代码更容易悄悄过期：改了代码忘了同步脚本，脚本会用旧形状给出一个「看起来很确定」的
错误结论，比不跑更糟。

### 五、这一版也核清了一件事：融合面板的建卡入口不需要接管

审计脚本把 `(DeviceInfo, IZZ)View` 这个形状全扫出来，发现它有两个类都有：

```
com.xiaomi.smarthome.control.card.ControlViewHostService.OooO0o0      2 次  ← 已挂
com.xiaomi.smarthome.fusion.MiJiaControlViewHostService.createCardRoot 2 次  ← 没挂
```

一开始看着像漏了一处。查了 `_m_j.s1a.OooO00o`（融合侧纯函数）的调用点，只有两个：
`computeSubtitleOutcome$fusion_control_service_release`（0 次 = 死）和
`OooOOo0`（就是 `updateSubTitle` 本身）。**融合侧建卡入口不拼副标题**，
它的副标题一律在 `OooOOo0` 里拼，而那里已经被 `SKIP_SUBTITLE` 挡住。

结论：现状安全。但这是**结构性的偶然**——如果哪天米家让融合面板卡片也走
「建卡 → 拼副标题」，`MiJiaControlViewHostService.createCardRoot` 就会变成一条没覆盖的活路。
留着这个记录，下次审计看到「非预期位置」命中时能立刻判断是真漏还是像这次一样虚惊。

---

## 附三十五：v627 第三条副标题路径 —— 融合面板的 JSON 渲染

### 一、怎么找到的：绕开「追方法」，改从字符串反查

v606 到 v626 一直是顺着「谁调了 `updateSubTitle`」往后追，这条路已经查到头了。
v627 换了个方向：**先问「「设备离线」这四个字是从哪取的」，再反查所有取它的地方。**

```bash
aapt2 dump resources hookapk/mijia-11.11.601.apk | grep 设备离线
```

拿到 5 个精确等于「设备离线」的 string id（`0x7f0c052d` / `0669` / `066f` / `09d8` / `1111`），
再去全量 dexdump 里找引用。**第一次 grep `0x7f0c052d` 是 0 命中** ——
因为 dexdump 把 `const` 里的 int 按浮点显示，真正的 hex 值在行尾注释里、且没有 `0x` 前缀：

```
4b8dec: 140d 2d05 0c7f   |00ba: const v13, #float 1.86119e+38 // #7f0c052d
```

按 `#7f0c052d` 重 grep，命中 5 处。这个坑值得记：**dexdump 的 `const` 行要看注释，不要按 `0x` 搜。**

### 二、5 个引用点里 3 个是新路径

| 引用点 | 状态 |
|---|---|
| `control.card.ControlViewHostService.OooO0o0(DeviceInfo,IZZ)View` | ✓ v615 已覆盖 |
| `fusion.MiJiaControlViewHostService.OooOOo0(DeviceInfo,Device,View)V` | ✓ v606 已覆盖 |
| `fusion.MiJiaControlViewHostService.OooOOo(View,JSONObject)V` | ✗ **新** |
| `fragment.SingleDeviceFragment$openDevice$1$1$1$2$1.invokeSuspend` | ✗ 详情页（不在卡片线上） |
| `_m_j.jm0.onClick(View)V` | ✗ 点击态（不在卡片线上） |
| `control.mico.RemoteSpeakerControlView.OooO0OO(e5a,Z)V` | ✗ 小爱音箱专用卡（另一条产品线） |

后三条都不在「融合设备中心展开卡片」这条线上，先不动。第二条之外真正的缺口是 `OooOOo`。

### 三、`OooOOo(View, JSONObject)` 读懂了

方法体 60 条指令，逻辑是：

```kotlin
fun OooOOo(root: View, data: JSONObject) {
    val subs = data.optJSONArray("subTitle") ?: return
    val tv = root.findViewById<TextView>(0x7f0b1ef5)      // 和 OooOOo0 同一个副标题控件
    if (subs.length() == 1) {
        val value  = subs.optJSONObject(0)?.optString("value")
        val online = data.optJSONObject("commonInfo")?.optBoolean("isOnline")
        if (!Objects.equals(online, Boolean.FALSE)) tv?.text = value
        else tv?.text = "$value | ${resources.getString(0x7f0c052d)}"   // ← 就是这里
    } else if (subs.length() >= 2) { /* 两段拼 " | " */ }
}
```

两个关键点：

1. **判离线的条件是 `!Objects.equals(online, Boolean.FALSE)`**，和 `s1a` 那套同构 —— 只有严格 `FALSE` 才拼。
   但 `online` 来自 **JSON 里的 `commonInfo.isOnline`**，不是 `Device.isOnline`、也不是 `prop.online`。
   `commonInfo` 不存在时 `online` 是 `null`，`!equals(null, FALSE)` = true，不拼 —— 所以缺字段反而安全。
2. **它没有 did 参数**。没法在这一层判「是不是模拟设备」。

### 四、调用链：只能靠外层打标记

```bash
python3 tools/mijia_callgraph.py count /tmp/cg601 com.xiaomi.smarthome.fusion.MiJiaControlViewHostService OooOOo
#    2   Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;.OooOOo:(Landroid/view/View;Lorg/json/JSONObject;)V
```

2 个调用点，都在同一个方法体内（`4b65d0` / `4b664e`）：

```
createCardRootFromJson$default ─┐
                                 ├→ OooO0OO(DeviceInfo, JSONObject, I, Z, Z)View
OooO0o0(DeviceInfo, JSONObject, Device, I, Z) ─┘       │
                                └→ OooOOo(View, JSONObject) ×2
```

`OooO0OO` **第一个参数就是 `DeviceInfo`**，所以可以复用已有的建卡栈：

- `OooO0OO` 挂 `MARK_CARD_BUILDING`（`didOfInfo(args[0])` 判模拟设备 + 在线，push ；after pop）
- `OooOOo` 挂 `FORCE_JSON_ONLINE`（栈顶 TRUE 才动 JSON）

注意融合面板的 `OooO0o0` 是 `(DeviceInfo, JSONObject, Device, I, Z)View`（6 参），
和卡片侧 `ControlViewHostService.OooO0o0(DeviceInfo,IZZ)`（4 参、不同类）**只是重名**，
`M_CARD_ROOT_601` 挂在 `control.card` 那个类上，不会误挂。

### 五、改法

```java
// 入口：+JSONObject 版本，同样打栈
HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
        new String[]{"OooO0OO"},
        Shape.strictOf("View", "DeviceInfo", "JSONObject", "int", "boolean", "boolean"),
        MARK_CARD_BUILDING);

// 副标题：栈顶是模拟设备才把 JSON 按成在线
HookSniper.hookOptional(cl, GROUP, CL_FUSION_HOST_601,
        new String[]{"OooOOo"},
        Shape.strictOf("void", "View", "JSONObject"),
        FORCE_JSON_ONLINE);
```

`FORCE_JSON_ONLINE` 只做一件事：

```java
BuildMarkStack st = sCardBuildStack.get();
if (st == null || !st.topIsSimDevice()) return;      // 不在建卡栈里，一行不动
JSONObject common = ((JSONObject) param.args[1]).optJSONObject("commonInfo");
if (common == null) return;                          // null 本来就不拼离线
common.put("isOnline", true);
```

**为什么用栈而不是直接改 JSON**：这条路径真机也走。不过滤就会把真离线设备的副标题也改成在线 ——
比不修更糟。「宽松挂、严格用」：挂载点可以模糊，副作用必须在回调里自己把住。

### 六、审计脚本加了第三项

`tools/mijia_offline_audit.py` 现在核三组形状：

| 项 | 形状 | 601 实测 |
|---|---|---|
| 核心① | `(DeviceInfo, Device, View)V` | `OooOOo0` 4 次 |
| 核心② | 卡片入口 / 建卡 + 纯函数 | 建卡 `OooO0o0` 2 次 + `_m_j.np3` 2 次 |
| 核心③ | `(DeviceInfo, JSONObject, I, Z, Z)View` + `(View, JSONObject)V` | `OooO0OO` 2 次 + `OooOOo` 2 次 |

顺手核出一件事：融合 host 上有**两个** `(View, JSONObject)V` ——
`OooOOo`（拼副标题）和 `OooOOoo`（不拼，正文里没有 `#7f0c052d`）。
按名挂 `OooOOo` 时只会命中一个；只有名字全没中、走纯形状扫描时才会两个都挂上。
那时 `OooOOoo` 也会被改 `commonInfo.isOnline` —— 它不读这个字段，改了没影响，但记在这里。

### 七、体检页

新增 report key `cardJson`，两层都挂上才报：

```
融合面板 JSON 渲染的副标题已接管（在线模拟设备不再拼「设备离线」）
```

只挂一半（比如入口改名但副标题没改）记 SKIP 并写明各几处 —— 和 `cardSubtitle` 同样的口径：
**半套不算生效**，宁可报 SKIP 也不要骗人。

### 八、这条路径什么时候才会走（v627 补证 + v628 勘误）

> **勘误（v628）**：下面最初写的「只有 `onConfigurationChanged` 重建才走」是**错的**。
> 后来补查 `createView` 与 `_m_j.p1a.onChanged` 才发现，tiny JSON 是**建卡主路径之一**，
> `onConfigurationChanged` 只是其中一个再入点。原来的判断只覆盖了两个调用者中的一个。
> 保留原文加更正，是因为「从调用者往上推场景」这个方法本身没错，错在没往上一层看是谁触发 `createView`。

`createCardRootFromJson$default` 被调用 2 次，两个调用者：

| 调用者 | 场景 |
|---|---|
| `$createCardDevice$2$2$1$1$1$onCreate$1.invokeSuspend` | tiny JSON 请求回来的回调（协程） |
| `OooOo0()V` | `onConfigurationChanged` 的重建 |

`OooOo0` 的三道门（`Ooooo00` = tinyJsonMode、缓存的 `Ooooo0o`、`d:` 前缀）确实成立，
但它只是**再入**路径。真正的首次进入在这里 ——

#### 分流点一：`createView` 按 `d:` 前缀分两条路

```
4b7866  control.getId()
4b7872  urf.o000OO00(id, "d:")
4b7884  if-not-startsWith → 0033
        0020: log "createView device cardId="   → createCardDevice(control, cardId, cb)
        0033: log "createView category cardId=" → 判 "c:camera" → AllReadyCallback / createCardCategory
```

`d:` 开头 = 一台具体设备；否则是品类聚合卡。**模拟设备的 did 就是 `d:`，所以必然走上面那条。**

#### 分流点二：`_m_j.p1a.onChanged` 决定这次建卡走 JSON 还是 native

```
2f6832  cardId / control / supportRemoteControl
2f67f2  OooO0o0(specUrn)              // 查 SpecDevice
2f680c  OooOOO.OooOOo0(model, spec, Platform.Fusion, pid) → Triple(三个 List)
2f6818  sget-boolean k20.OooOoO        // 全局开关
2f6842  if (!k20.OooOoO || triple == null) → 走 native
2f6856~2f688e  三个 List 全空也要走 native（needed: 至少一个非空）
2f6892  iput-boolean 1 → Ooooo00 = true
2f6896  log "createView From Tiny Json start cardId=" + " model="
2f68d2  cg6.OooO(device, OooOO0O(...))   // 发请求，回来就是上面那个 onCreate 协程
```

**判定条件合起来是三件事**：`specUrn` 能在本地 spec 库查到 `SpecDevice`、
`OooOOo0` 给出的三个 List 至少一个非空、全局开关 `k20.OooOoO` 为真。

#### 反向证据：native 路径明确把开关关掉

`renderNativeCard$1$1.invokeSuspend` 里两处 `access$setTinyJsonMode$p(host, false)`：

```
005f  const/4 v13, #0
0060  if-nez cardPair → 0062   分支 A: 关开关 → createEmptyView → checkViewReady
00a1  分支 B: 关开关 → createCardRoot$default(...)   // 普通卡片
```

它的日志是 `"renderNativeCard cardPair null -> empty view"`，也就是说
**`Ooooo00` 的语义是「这次建卡走 JSON 还是走 native」，不是「折叠态或展开态」**。
`onDestroy` 里也把它清 0。

#### 所以这条路径到底什么时候走

- 机型在 spec 库里有能力清单（`OooOOo0` 三个 List 非空 + 全局开关开）→ **走 tiny JSON**
- 机型查不到 spec（`SpecDevice == null`）→ **走 native**，副标题由 `OooOOo0` / `OooO0o0` 那两条（v606 / v615）负责

模拟设备的 model 是用户自己填的，所以同一批虚拟设备里**可能有的走 JSON、有的走 native** ——
这跟「有的掉离线、有的不掉」的差异是同一个来源，也说明 v627 挂这个点不是修边角。

**v627 的挂法不受影响**：栈式 `MARK_CARD_BUILDING` 挂在 `OooO0OO` 上，JSON 与 native 两条路
都会经过建卡；`FORCE_JSON_ONLINE` 只在栈顶为 TRUE 时改 `commonInfo.isOnline`，栈空不动。
换句话说这条路径**冷热都对**：热的时候是主力，冷的时候也不误伤真机。

### 九、「设备离线」全景表：五个引用点各是谁

`#7f0c052d` 就是主界面那四个字。601 上取它的地方一共 5 处，逐条读完方法体后的归属：

| 引用点 | 判什么 | 覆盖状态 |
|---|---|---|
| `fusion.MiJiaControlViewHostService.OooOOo0(DeviceInfo,Device,View)` | `s1a` 纯函数：`pid != 6` + `Objects.equals(offline, FALSE)` | ✓ v606 `SKIP_SUBTITLE`（整个方法跳过） |
| `fusion.MiJiaControlViewHostService.OooOOo(View,JSONObject)` | JSON 里 `commonInfo.isOnline` | ✓ v627（本文上一节） |
| `control.card.ControlViewHostService.OooO0o0(DeviceInfo,IZZ)` | `np3` 纯函数第 5 参 | ✓ v615 `FORCE_CARD_ONLINE` 改参 |
| `fragment.SingleDeviceFragment$openDevice$…invokeSuspend` | `y4f.OooOO0(did,"prop.online")` 是 Boolean 就用，否则兜底 `Device.isOnline` | ✓ v619 加强层③（`FILL_PROP_ONLINE`） |
| `control.mico.RemoteSpeakerControlView.OooO0OO(e5a,Z)` | 小爱音箱专用控制卡 | — 另一条产品线，不涉及模拟设备 |

**详情页那条值得说明**，因为它的判据是这两句：

```java
Object v = y4f.OooOO0(device.did, "prop.online");   // 属性仓库，key 就是字面量 "prop.online"
boolean online = v instanceof Boolean ? ((Boolean) v) : device.isOnline;
```

正好是 v619 那层的靶子 —— 也正好解释了 v623 为什么要把「加强层」单列：
**加强层缺了，融合卡片看不出来（核心层挡住了），但详情页会写离线。**
体检页那句「加强层未命中，详情页等处的在线状态可能不同步」不是猜的，指的就是这处。

顺带排除两条看着像、其实不是的：

- `_m_j.jm0.onClick` 里那个 `#7f0c09d8` 是 `MLAlertDialog.Builder.OooOo00(int)` 的消息文案 —— **弹窗**，不是副标题
- `#7f0c0669` / `066f` / `1111` 是另外几个同名的「设备离线」资源（mico SDK 错误码、路由器提示等），页面上跟卡片无关

这张表可以当**终局核对清单**用：以后换版本跑一遍 `mijia_offline_audit.py`，
再拿这张表对照「这五处是不是还在原来那几个方法里」，就不用每次从头挖。

## 附三十六、v628：让离线防线扛住签名漂移（宽松形状兜底）

### 一、为什么突然要改这个

前面几版一直在 501/601 的字节码里找路径，越找越细。但有个前提一直没解决：
**用户实际跑的是 11.10.623，本机根本没有这个包**。所有挂点都建立在
「623 的方法名和 501/601 一样」这个假设上。

而 `HookSniper.Shape.strictOf` 的行为是：**方法名在、形状不符 → 报 problem，不挂**。
对普通挂点这个取舍没问题（短混淆名满世界复用，硬挂会挂错）；
但对离线防线是致命的 —— 一旦 623 给 `OooOOo0` 加了个参数，结果是：

1. 卡片继续写「设备离线」
2. 体检页写着「核心防线 1/2（缺融合面板副标题刷新）」
3. 用户看到的是「新版本装上去还是坏的」，而模块自己知道坏了

也就是说：**严格模式在这种情况下等于什么都没做，还多欠一句解释。**

### 二、放宽的是参数，不是返回类型

新增 `logic/ShapeLoose`（纯函数）与 `Shape.looseOf(ret, params)`，规则三条：

1. 返回类型必须完全一致（`void` 就是 `void`，`View` 就是 `View`）
2. 期望参数按顺序在实参里都能找到 —— 允许中途插入新参数（不走连续子串匹配，要的是顺序包含）
3. 实参个数不得超过期望个数 + 2

第 1 条是关键：这些短名在别的类上多是返回 `Unit`/`int` 的同名方法，
返回类型这一关就能筛掉绝大部分误命中。第 3 条挡住「参数完全变了」——
那已经不是插参数，是换了一个方法。

第 2 条对比的是「按位置逐个相等」，所以 `(DeviceInfo, Device, View)` 不会认
`(Device, DeviceInfo, View)`（顺序反了），也不会认 `(DeviceInfo, Device, String)`
（`View` 被换掉了，而插入才是我们想容忍的那种漂移）。

### 三、改哪六个点

| 挂点 | 严格形状 |
|---|---|
| 融合面板副标题刷新 | `void (DeviceInfo, Device, View)` |
| 卡片侧副标题刷新 | `void (DeviceInfo, View)` |
| 卡片建卡入口 | `View (DeviceInfo, int, boolean, boolean)` |
| 卡片副标题纯函数 | `_ (boolean, boolean, String, String, Object, String)` |
| JSON 建卡入口 | `View (DeviceInfo, JSONObject, int, boolean, boolean)` |
| JSON 副标题刷新 | `void (View, JSONObject)` |

**属性仓库那两个读取入口维持 `strictOf`**，没跟着放宽。原因：它们的返回类型写的是
`Object`，而 `Shape` 里 `Object` 的语义是「不看返回类型」——把这一点带进宽松模式，
`(Object, String, String)` 就会连 `void (String, String)` 一起认，等于把属性读取挂到别的方法上。
加强层失效只是「详情页不同步」，误挂属性读取的代价更大，不值得换。

### 四、体检页要能看出来

```
离线防线已完整就位（核心 2/2 · 加强 2/2）；其中 1 处靠宽松形状兜底（方法名在、签名与 601 不一致，已按插参数规则挂上）
```

`HookSniper.looseHits()` 是个进程级计数，`install()` 开头取一次、判档位时再取一次，
差值就是这个版本靠宽松活下来的挂点数。**换版本时先看这句**：
出现「靠宽松形状兜底」就说明签名漂移了，该照着报告里的「实际 (…)，…」把 Shape 改准。

### 五、单测

`LogicSelfTest` 第 17 组 14 条（17a–17l），`verifyLogic` 62 → **76 条**：

- 认：形状一致、中途插参数、末尾多参数、无参期望+2 个实参、`null`=任意、`wantRet=Object`=不看返回
- 不认：返回 `Unit`、参数被换类型、参数顺序反了、多出 3 个、毫不相干

### 六、这条没解决什么

宽松兜底只是「别整条掉线」，不是「一定命中」。真正要确认 623 上到底什么形状，
还是得拿到那个包跑一遍：

```bash
python3 tools/mijia_offline_audit.py mijia-11.10.623.apk
```

扫描结果里如果六处形状与上表完全一致，那 v628 就是纯保险；哪一处不一致，
报告会直接把「实际形状」打出来，照着改 `Shape` 常量即可。

---

## 附三十七、v629：JSON 建卡里那两个同形状方法，谁写「离线」

### 一、起因

v628 的宽松兜底和审计脚本都留了一句话：「同形状 2 个，纯形状扫描会全挂」。
601 的 `MiJiaControlViewHostService` 上确实有一对：

```
OooOOo (View, JSONObject)V     ← 名字挂在 Hook 里
OooOOoo(View, JSONObject)V     ← 纯形状扫描会连带挂上
```

如果两个都往副标题写东西，双挂就是互相覆盖。查完（classes11）结论是：不会。

### 二、`OooOOo` 才是副标题，离线就在这儿拼

方法头 `[4b8eb4]`，指令摘要：

| 位置 | 动作 |
|---|---|
| `4b8ec4` | `const-string "subTitle"` → `optJSONArray` |
| `4b8ed4` | `length()`；`4b8ef6` `if-ne v1, 1 → 006e`（1 个取 `[0].value`，多个走拼接） |
| `4b8f12` | `const-string "commonInfo"` → `optJSONObject` |
| `4b8f1c` | **`move-result-object v10`** —— v10 原来存的是整份 json，这里被覆盖成 commonInfo |
| `4b8f1e` | `if-eqz v10, 0039` —— commonInfo 为 null 就不取 online（`Boolean` 保持 null） |
| `4b8f22` | `const-string "isOnline"` → **`v10.optBoolean`** → `Boolean.valueOf` |
| `4b8f46` | `v48.OooO(online, Boolean.FALSE)`，即 `Objects.equals(online, FALSE)` |
| `4b8f72` | 命中才 `getString(#7f0c052d)`（「 \| 设备离线」）→ `StringBuilder.append` |
| `4b8f36`/`4b8f56`/`4b8f8e` | `findViewById(#7f0b1ef5)` → TextView `setText` → 上色 `#7f070f95` |

**`4b8f1c` 那行是重点**：online 读的是 `json.commonInfo.isOnline`，不是根上的 `isOnline`。
这正好把 v627 的改键坐实 —— `FORCE_JSON_ONLINE` put 的就是 `commonInfo.isOnline`，位置对，
不是「改了根键所以没用」。

再补两个体感细节：

- `subTitle` 是**数组**。只有 1 个元素时直接取它的 `value`；多个时用 `" | "` 串起来。
  所以卡片上看到的是「书房中央空调 | 设备离线」这种两段式。
- `commonInfo` 为 null 时 online 是 null，`Objects.equals(null, FALSE)` 为 false —— **不拼**。
  也就是说「没有 commonInfo 的卡片」天生不会写离线，v627 里那句注释是对的。

### 三、`OooOOoo` 是标题，跟离线无关

方法体只有 21 个 code unit（`[4b9038]`）：

```
4b9048  const-string "title"  → optJSONObject
4b9058  const-string "value"  → optString
4b9068  const v0, #7f0b1e10    → view.findViewById
4b9076  check-cast TextView    → setText
4b9080  const v2, #7f070f97    → OooO00o.OooOOO0(TextView, int) 上色
```

全函数没有 `commonInfo`、没有 `np3`、没有 `#7f0c052d`。

**挂上去会发生什么**：`FORCE_JSON_ONLINE.before` 先看建卡栈标记（不在栈里直接返回），
再看 `param.args[1].optJSONObject("commonInfo")`。这个入口收到的是**卡片根 JSON**，
根上是有 `commonInfo` 的，于是会 `put("isOnline", true)`。
而紧接着 `OooOOo` 读的就是同一份根 json 的 `commonInfo.isOnline` —— **等于提前把值改好**，
不但无害，还正好是我们想要的效果。

### 四、为什么两个会被相邻调用

两个都只在 `OooO0OO(DeviceInfo, JSONObject, I, Z, Z)`（JSON 建卡入口）的
「复用已有外壳」分支里被调：

```
4b6584  log "createCardRootFromJson reuse shell cardId="
4b659c  findViewById(#7f0b0ef8) as ViewGroup → removeAllViews
4b65ae  findViewById(#7f0b0c24) as SimpleDraweeView → setImageURI(json.deviceIcon)
4b65ca  OooOOoo(view, json)     ← 标题
4b65d0  OooOOo (view, json)     ← 副标题（离线在这）
4b65d6  findViewById(#7f0b15af) as TextView → setVisibility
```

同一个方法体、相邻两条、吃同一份 json，一个写标题一个写副标题。
所以 v628 的纯形状扫描把两个都挂上，属于「多挂一个无害的」，
不需要为它单独加排除条件 —— 加排除反而会在别的版本上漏掉真正的那一个。

### 五、旁支：小爱音箱卡片自己拼离线，我们不覆盖

`com.xiaomi.smarthome.control.mico.RemoteSpeakerControlView.OooO0OO(L_m_j/e5a; Z)V`
（classes10 `4d106c`）里也有同一句 `getString(#7f0c052d)`：

```
4d10aa  iget-boolean v13, v12, L_m_j/e5a;.OooO0o0:Z   ← 判据是 bean 上的 boolean 字段
4d10ae  if-eqz v13, 0029                              ← 为 false 走拼离线
4d10e0  iget-object v3, e5a.OooOOoo:String            ← 设备名/副标题
4d10ee  append(" | ")
4d110a  getString(#7f0c052d) → append → setText(Oooo0O0)
```

三个和上面几节不同的地方：

1. 判据是 **`e5a` 这个 bean 上的 `OooO0o0` 字段**，不是 `prop.online` —— v619 的属性总闸管不到。
2. 目标也不是融合面板的副标题 TextView，而是 `RemoteSpeakerControlView` 自己的 `Oooo0O0`。
3. 类不在融合 host 里，六个挂点一个都不沾。

所以：**只有把模拟设备做成小爱音箱这类（走 RemoteSpeaker 卡片）才会看到这条**。
用户的空调/净化器/除醛仪都不走它，本版不覆盖，也不建议顺手挂 —— 挂它需要先确认
`e5a` 里哪个 String 是 did，而小爱音箱又是另一条产品线，收益不明、误伤面却更大。
真要处理，记下判据是 `e5a.OooO0o0`，别去找属性仓库。

### 六、这条结论的边界

- 只核了 601。501 上没有 `(View, JSONObject)V` 这一对（JSON 建卡这一套是 601 才有的），
  501 走的是入口直挡 + 属性仓库，别拿这节的结论往 501 上套。
- 623 未知。拿到包后先跑审计脚本，若「JSON 副标题刷新」一栏又出现 ≥2 处，
  照本节的办法在 dexdump 里看谁读 `commonInfo`、谁只读 `title`，就能分出主次。
- 静态结论，真机仍以体检页的「离线防线」为准。

### 七、要彻底结案，缺的只是 623 那个包

本机 `hookapk/` 只有 501 和 601。623 的包拿不到，六处挂点在 623 上的真实形状就永远是推断。
取包三条路（按省事排序）：

1. **手机上有 root**：`adb shell su -c 'cp "$(pm path com.xiaomi.smarthome | cut -d: -f2)" /sdcard/Download/mijia623.apk'`
   再 `adb pull /sdcard/Download/mijia623.apk`。
2. **不想开 adb**：手机上用 MT 管理器 / MiXplorer 进 `/data/app/~~…/com.xiaomi.smarthome-…/`，
   把 `base.apk` 复制到 `Download/`，再传到电脑。
3. **用系统备份**：小米备份 / 「应用管理 → 米家 → 分享」也能导出一份，但导出的可能是
   split 过的多个 apk，脚本只认单文件。

拿到之后放 `hookapk/mijia-11.11.623.apk`，跑：

```bash
python3 tools/mijia_offline_audit.py hookapk/mijia-11.11.623.apk --workdir /tmp/aud623
```

看「六处挂点在 v628 宽松规则下还认不认」那一节：全是 ✓ 就是纯保险；出现 `~` 就照它打印的
实际签名把 `looseOf` 改回 `strictOf`；出现 `✗` 才需要重新定锚。

---

## 附三十八、v629：体检页那条永远红的 FAIL，其实是 601 上本来就没有这个类

### 一、怎么发现的

给审计脚本补「在线态另外三个入口」这一节时才撞上：按代码里写死的
`com.xiaomi.smarthome.control.ControlDataUtils` 去 601 的索引里找，**一条都没有**。
不是「方法名变了」，是整个 descriptor 不在。

```
cut -f1 /tmp/aud601/index.tsv | grep -i ControlDataUtils
  Lcom/xiaomi/smarthome/control/ControlDataUtils$atomicInsertDeviceByCategory$1;
  Lcom/xiaomi/smarthome/control/ControlDataUtils$buildMore$1;
  Lcom/xiaomi/smarthome/control/ControlDataUtils$updateChangeDevice$1$1;
  …（全是内部类，没有一个是不带 $ 的外层类）
```

再拿 zipfile 直接扫 apk 里所有 `classes*.dex` 的二进制，`Lcom/xiaomi/smarthome/control/ControlDataUtils;`
同样零命中 —— 排除「索引漏建」。而 501 里它是齐的：

| | 501 | 601 |
|---|---|---|
| 外层类 `ControlDataUtils` | 在 | **不在**（R8 改名，内部类名没跟着改） |
| `OoooOOo(Context,List,Map,Map)V` | 在，3 次调用 | 不存在 |
| `DeviceApi.getDeviceOnline` | 在，3 次调用 | 在，3 次调用 |
| `MijiaStateRequest.call(String,Bundle)Bundle` | 在，2 次调用 | 在，2 次调用 |

### 二、这意味着什么

「加强层」里那条**控制中心在线表**（`PATCH`：把在线 Map 里补上假 did）在 601 上从来没挂上过。
601 的在线态一直是**云端批量查在线**那条（`DeviceApi.getDeviceOnline` 的入参回调）在兜 ——
它在 601 上名字、形状都没动，反而比类名可靠的这一条更稳。

代码里 `CL_DATA_UTILS` 的注释原来写的是「名字未混淆，Os4 也在这个类里」，这句话只对 501 成立。

注释错了不要紧，要紧的是它的后果 —— 但**后果不是红 FAIL**，是一条更隐蔽的 SKIP。
`HookSniper.hook(loader, group, className, ...)` 发现类取不到时走的是这段：

```java
Class<?> clazz = HookUtil.findClassQuiet(className, loader);
if (clazz == null) {
    HookScout.await(className, c -> { … });          // 登记一次侦察，等这个类名出现
    HookReport.skip(group, className, "类尚未加载，已交侦察兵等待（加载后自动挂）");
    return 0;
}
```

也就是说体检页上写的是「类尚未加载，等它加载后自动挂」—— 而 601 上这个类名**永远不会出现**
（R8 已经把它改掉了）。每个进程都登记一次侦察、每条都写一句不会兑现的承诺。
一条永远灰着的「马上就好」，比红 FAIL 更容易骗过人。

所以 v629 改的是这件事：

```java
int patched = 0;
if (HookUtil.findClassQuiet(CL_DATA_UTILS, cl) == null) {
    HookReport.skip(GROUP, "ctrlOnlineTable",
            "这一版没有 " + CL_DATA_UTILS + "（601 起被 R8 改名，只剩内部类带原前缀），"
          + "控制中心在线表这一层不参与，在线态由云端批量查在线接口接管");
} else {
    patched = HookSniper.hook(cl, GROUP, CL_DATA_UTILS, new String[]{M_UPDATE_DEVICE},
            HookSniper.Shape.of(null, "Context", "List", "Map", "Map"), PATCH);
}
```

只改报告口径，不改行为：类在就照旧挂（501 走这条），不在就记 SKIP 并把原因写在体检页上，
而且**不再登记侦察兵** —— 等一个不存在的类名没有意义。

### 三、为什么不是直接用 hookOptional

`hookOptional` 也会在类缺失时记 SKIP，文案是「可选挂点跳过：找不到类 …」，
看不出「这一版本来就没有」还是「这一版把名字改了」；而且它同样会登记侦察兵。
先探一次类、自己写 SKIP 文案，才能把「601 起被 R8 改名」这句结论留在体检页上。

### 三之二、顺手扫了全仓 143 处非可选挂点

一个脚本把 `app/src/main/java` 里所有 `HookSniper.hook / hookOnClass / hookDeferred /
hookResolved` 的类名参数（常量、候选数组都解析）拿去 501/601 的索引里对：

| 结论 | 数量 | 说明 |
|---|---|---|
| 两版类都在 | 108 | 正常 |
| 只在一版存在 | ~20 | 场景/插件那几条为主（`SceneOperationManager`、`CommonRoomRepository`、`LocalDataResource`、`MIUI10CardActivity$OooOO0`、`_m_j.nyr`、`PluginRNActivity$OooOOO` 等），一版真名、另一版混淆名 |
| 两版都没有 | 6 | 全是 `hookDeferred` 的插件 dex 类（`_m_j.lhr$OooO0O0`、`_m_j.a38$OooO00o`），设计如此，主 dex 里本来就取不到 |
| 解析不出类名（循环变量/拼接） | 45 | 未纳入统计 |

这 ~20 处每一处都会在「不属于自己的那一版」上留一条同样的「类尚未加载」SKIP。
本版不处理它们：那些挂点本身成对存在（一版真名、一版混淆名），两条一起试是**正确写法**，
只是报告口径没区分「等得到」和「等不到」。要彻底干净的话，得给这类成对挂点加一个
「本版另有同名目标」的标记 —— 那是另一件事，等真有人被这堆灰字烦到再说。

### 四、离线防线判定没受影响

这条不在 `offlineGuard` 的核心 2/2 里，也不在加强 2/2 里（加强层只算属性仓库那两个读取入口），
所以 `核心 2/2 · 加强 2/2` 那行文案不变；它只影响报告里的 `online` 那句走哪个分支
（`guard > upstream > patched`，`guard` 在就永远走第一句）。

### 五、脚本同步

`tools/mijia_offline_audit.py` 第 ⑥ 节现在核三条：云端批量查在线 / 控制中心在线表 /
控制中心取数打点，并把结论分成四种 —— `✓ 命中` / `~ 名字在形状变了` / `- 类整个不在（允许）`
/ `✗ 类在但方法没有`。501 实测 3/3，601 是 2/3，缺的那条会明说「属已知」。

顺带修掉一处口径错误：本附节初稿写的是「这条会报 FAIL」——实际 `hook()` 遇到类缺失是
SKIP + 侦察兵（见第二节源码），FAIL 只发生在「类在、但方法形状对不上」。

### 六、还没解释的一点

601 的内部类仍然叫 `ControlDataUtils$updateChangeDevice$1$1`，外层却找不到同名前缀的类。
正常 R8 会连内部类一起改名，这里只改外层，比较反常。可能是旧版遗留的 class 残留，
也可能是本包 dex 被拆分后的索引问题 —— 两种都不影响上面的结论（外层类确实取不到，
`findClassQuiet` 会返回 null），但如果以后要重新靠类名找它，别指望 `$` 前缀能定位。

---

## 附三十九、v630：501 的 JSON 建卡是漏的 —— 那一对方法参数顺序和 601 相反

### 一、怎么发现的

上一节把审计脚本的「体检页预测」口径对齐产品时，注意到 501 的 JSON 路径被算成
「建卡入口 ✓、副标题刷新 ✗」。当时按「501 没有这一对方法」写进结论，接着去核一件事：
501 那一支到底有没有自己的副标题刷写？于是 dump 501 的 classes20（融合 host 所在 dex），
按 `OoooOoO` 的字节码往下读。

### 二、501 的建卡入口里调了谁

`MiJiaControlViewHostService.OoooOoO(DeviceInfo, JSONObject, I, Z, Z)View` 的 reuse-shell 分支：

```
const-string "createCardRootFromJson reuse shell cardId="
findViewById(#7f0b0c24) → o0000OOO(JSONObject, SimpleDraweeView)   // 图
                         → o0000Oo (JSONObject, View)             // 标题
                         → o0000Oo0(JSONObject, View)             // 副标题
findViewById(#7f0b15af) → setVisibility
```

两个方法形状完全一样，靠体内内容才分得清：

| 方法 | 体里读了什么 | 结论 |
|---|---|---|
| `o0000Oo` | `json.optJSONObject("title")` → `.optString("value")` → `findViewById().setText` | 标题；日志串是 `MiJiaControlViewHostService->updateTitleFromJson` |
| `o0000Oo0` | `json.optJSONArray("subTitle")` → 按竖线分隔符串起来 → `json.optJSONObject("commonInfo")` → `optBoolean("isOnline")` → `Boolean.valueOf` | 副标题，且**判的还是 `commonInfo.isOnline`** |

和 601 的 `OooOOo(View, JSONObject)` 是同一段逻辑，**只是参数顺序反过来**：
601 是 `(View, JSONObject)`，501 是 `(JSONObject, View)`。

### 三、为什么这是个真漏洞

v627/v628 挂的 JSON 副标题刷新，形状写的是 `(View, JSONObject)`（严格或宽松都一样：
宽松只允许「实参比期望多」，不允许顺序变）。501 上这条形状一个都不命中 —— 而
**501 的 JSON 支路也不经过 `o00000oO(DeviceInfo, View)` 那个已被入口直挡的入口**，
它是 `OoooOoO` 自己调 `o0000Oo0` 刷的。

所以 501 上「入口直挡」在 JSON 这一支救不了：JSON 建卡的卡片仍旧会自己拼
「 | 设备离线」。体检页当时显示「JSON 渲染路径只挂到一半」，说的是实话。

### 四、v630 改了什么

1. 守卫不再假设 JSONObject 是第 2 个参数：

```java
for (Object raw : param.args) {
    if (!(raw instanceof JSONObject)) continue;
    JSONObject common = ((JSONObject) raw).optJSONObject("commonInfo");
    if (common == null) continue;
    try { common.put("isOnline", true); } catch (Throwable ignored) { }
}
```

改参数本身是幂等的（把 `isOnline` 写成 true），所以顺序无关、多挂一次也无害。

2. 每个版本各自补一对按名挂点，空名形状兜底只在前面的都没命中时才跑：

| 版本 | 建卡入口 | 副标题刷新 |
|---|---|---|
| 601 | `OooO0OO(DeviceInfo,JSONObject,I,Z,Z)View` | `OooOOo(View,JSONObject)V` |
| 501 | `OoooOoO(DeviceInfo,JSONObject,I,Z,Z)View` | `o0000Oo0(JSONObject,View)V` |

601 的 host 里没有 `(JSONObject, View)V`（classes11 核过），501 的 host 里没有
`(View, JSONObject)V`，两边的形状互不重叠，不会互相误挂。

3. 报告口径：`cardJson` 那条 ok 文案补上「建卡入口 N 处 / 副标题刷新 M 处」。

### 五、顺带纠正上一节的一个说法

附三十八末尾写过「501 的 JSON 路径没有这一对方法」，那是**没 dump 就下的结论**，是错的。
正确说法是：方法在，名字是 `o0000Oo`（标题）/ `o0000Oo0`（副标题），形状反着。
教训和 v611 那次一样 —— 单 dex dump 截断、或者干脆没 dump，得出的「不存在」都不可信。

### 六、审计脚本同步

- 核心 ③ 的副标题形状从一种变两种：`(View,JSONObject)V` 与 `(JSONObject,View)V`，
  两个都算「落在融合 host 上的副标题刷新」。
- 体检页预测口径改成和产品一致：**核心 2/2**（副标题刷新 + 卡片侧），JSON 建卡路径单列一行
  （对齐产品 `cardJson` 那条 ok/skip），不再当成「核心 ③」。早先的口径会把 501 预测成
  「核心 2/3 · 仍可能写设备离线」，而产品的实际输出是「核心 2/2 · 加强 2/2」——
  这正是 v626 在产品里修掉的同一个误报，不能在工具里重犯。

---

## 附四十、v630 附：「设备离线」到底有哪几处会写 —— 两个版本两套机制，一次扫全

### 一、为什么以前一查 501 就是 0 命中

601 是 R8 之后的产物，资源 id 被**内联成 32 位字面量**：

```
const v9, #int 2131627309 // #7f0c052d
invoke-virtual {v7, v9}, L...Fragment;.getString:(I)Ljava/lang/String;
```

所以 v627 只要 `grep '#7f0c052d'` 就能把 5 处全捞出来。

501 不是。它走 R 类的**静态字段**：

```
sget v3, Lcom/xiaomi/smarthome/fusion/OooO0OO$o00Ooo;.oO0oo00o:I
invoke-virtual {v2, v3}, Landroid/content/res/Resources;.getString:(I)Ljava/lang/String;
```

字面量压根不在字节码里 —— 资源 id 藏在 dex 的 `static_values`（编码数组）里，字段名还是混淆过的
`oO0oo00o`。所以「按字面量 grep」在 501 上必然 0 命中，而 0 命中很容易被当成「这一版没有这个功能」。
附三十八末尾那次「501 没有这一对方法」的错判，根子就在这里。

### 二、工具：tools/mijia_string_refs.py

两套机制都实现了，给 apk + 资源 id 就出清单：

```
aapt2 dump resources <apk> > /tmp/res.txt
grep -n "设备离线" /tmp/res.txt          # 拿行号
sed -n '1,<行号>p' /tmp/res.txt | grep -o "resource 0x7f[0-9a-f]* string/[a-z0-9_]*" | tail -1

python3 tools/mijia_string_refs.py hookapk/mijia-11.11.501.apk 0x7f0c052a
python3 tools/mijia_string_refs.py hookapk/mijia-11.11.601.apk 0x7f0c052d
```

实现要点：

- 静态字段那条：自己解析 dex（class_def → class_data → static_values），把
  「字段值 == 目标 id」的 (类, 字段) 找出来，再去 dexdump 输出里找 `sget` 引用它的指令。
- 字面量那条：直接 grep dexdump 的 `// #7f0cxxxx`，和 v627 手工做法一致。
- 只有「静态值里出现过目标 id」或「dex 里含有该 id 字面量」的 dex 才真的跑 dexdump，
  501 的 80+ 个 dex 跑一遍不到两分钟。

### 三、501 的结果（0x7f0c052a = string/a75，静态字段机制）

| 类 | 方法 | 签名 | 是否已覆盖 |
|---|---|---|---|
| `fusion.MiJiaControlViewHostService` | `o0000OOo` | `(DeviceInfo, Device, View)V` | ✓ 融合面板副标题（subtitleDev） |
| `fusion.MiJiaControlViewHostService` | `o0000Oo0` | `(JSONObject, View)V` | ✓ JSON 副标题（v630 刚补） |

**501 上会往 UI 写「设备离线」的只有这两处，都在融合 host，都已挂钩。**

同一个中文文案还有第二个 id（`0x7f0c110e`），另 2 处：`_m_j.c0b.OooO0oO(String,Device,DeviceInfo,Map)`
与 `_m_j.xou.o00oO0o(xou$OooO0OO,I)`。前者是融合面板埋点（体内 `put("page", "device_management")`、
`put("page_show", …)` 的那一套 FusionTrack），后者同样是上报；都不写 TextView，不用管。

### 四、601 的结果（0x7f0c052d = string/y6，字面量机制）

| 类 | 方法 | 签名 | 是否已覆盖 |
|---|---|---|---|
| `fusion.MiJiaControlViewHostService` | `OooOOo0` | `(DeviceInfo, Device, View)V` | ✓ 融合面板副标题 |
| `fusion.MiJiaControlViewHostService` | `OooOOo` | `(View, JSONObject)V` | ✓ JSON 副标题 |
| `control.card.ControlViewHostService` | `OooO0o0` | `(DeviceInfo, I, Z, Z)View` | ✓ 卡片建卡入口（cardMark） |
| `control.mico.RemoteSpeakerControlView` | `OooO0OO` | `(e5a, Z)V` | ✗ 小爱音箱旁支，已知不覆盖（附三十七第五节） |
| `fragment.SingleDeviceFragment$openDevice$1$1$1$2$1` | `invokeSuspend` | `(Object)Object` | ✗ **未覆盖**（见下） |

合计 5 处，与 v627 手工 grep 的结论一致 —— 说明 601 那边当时没漏。

### 五、新发现：详情页那段「设备离线」不在防线里

`SingleDeviceFragment$openDevice$1$1$1$2$1.invokeSuspend` 里是这么写的：

```
const v9, #int …          // #7f0c052d
invoke-virtual {v7, v9}, Landroidx/fragment/app/Fragment;.getString:(I)String
...
invoke-virtual {v5, v12}, Landroid/widget/TextView;.setText:(CharSequence)V
invoke-virtual {v8, v9}, Resources;.getColor:(I)I
invoke-virtual {v3, v9}, TextView;.setTextColor:(I)V
```

即：打开设备（`openDevice`）时，把某个 TextView 的文字设成「设备离线」并改颜色。它判的**不是**
`prop.online`、也不经过 `updateSubTitle`，所以六处副标题挂点、属性仓库两处、`toggleOnline` 都够不到。

为什么暂时不动：它是否出现取决于取到的 `Device` 的 `isOnline` 字段；而模拟设备的 `Device` 是模块
自己拼的，`toggleOnline` 已经守住「云端回包把在线改回离线」这一路，详情页这次实测也没报这个问题
（用户报的一直是融合卡片）。真机上如果出现「点进详情页顶部写设备离线」，第一个要看的就是这里。

### 六、顺带扫到的其它「设备离线」（0x7f0c0669 / 0x7f0c066f / 0x7f0c09d8 / 0x7f0c1111 / 0x7f0c0fc8）

601 上这五个 id 一共 43 处，集中在首页卡片模型（`_m_j.u04.OooOOO0`、`_m_j.qf9.OooO0O0`）、
列表绑定（`_m_j.yp2.onBindViewHolder`、`_m_j.my6.onBindViewHolder`）、桌面小组件
（`_m_j.jw4`、`MiniDeviceWidgetContentProvider`、`_m_j.ffh`）、房间分类标题（`_m_j.j07`）等。
这些走的是 `Device.isOnline` 读数与云端模型字段，不在「副标题」这条线上，也没法靠挂副标题解决 ——
它们属于加强层「别处不同步」的范围，文案本身不一定显示给用户（很多是统计上报的取值）。
需要时再按上表逐个查，不必现在动。

### 七、这条线的边界

- 工具只覆盖「静态 final int 字段」和「32 位字面量」两种取值。资源 id 若经
  `R.styleable` 数组、或从 `Resources.getIdentifier` 动态取，查不到。
- `getString(id)` 只是「取到文案」，不代表一定显示（可能拼进上报串）。要不要管，得看它后面
  接的是 `setText` 还是 `put`，这一点得逐个读字节码确认。

---

## 附四十一、发布前两步自检：版本一致性 + 离线防线

### 一、为什么需要「版本一致性」这一步

一版要手工改六处：`app/version.properties`、`app/src/main/assets/changelog.json` 首条（五字段）、
`README.md` 顶部版本行与「最近 5 版」表、`docs/CHANGELOG.md` 表首行与文件头时间戳、
`docs/HOOKS.md` 文件头时间戳、`.qoder/repowiki/zh/content/项目总览.md` 的当前版本行。

二十多版下来漏过几次，症状都很像：包内 `versionCode` 对了、README 还写着上一版；
或者 changelog 改了却忘了 `--rerun-tasks`，装上去「关于 → 更新日志」看不到这一版。
这种错不会被编译器和单测发现，只能靠脚本盯。

```
python3 tools/check_version_consistency.py
python3 tools/check_version_consistency.py --apk app/build/outputs/apk/debug/app-debug.apk
```

它核七件事：

1. `versionName` 里的 `-vN-` 与 `versionCode` 相等；
2. `changelog.json` 首条五个字段齐全、`version`/`versionName` 与 `version.properties` 一致、整体倒序；
3. `README.md` 含当前 `versionName`、表格首行是当前版、表格是倒序；
4. `docs/CHANGELOG.md` 表首行是当前版；
5. 两个 docs 的 `Last Modified At` 不早于本版日期；
6. repowiki 项目总览含当前 `versionName`；
7. 带 `--apk` 时再读包内 `assets/changelog.json` —— 这一条专治「忘记重新打包」。

退出码 0 全绿、1 有硬性不一致、2 只有提示级（比如表格不是 5 行、首条 items 太少）。
故意把 `versionCode` 拨到 631 试过：六处会一起报出来，一处不漏。

### 二、离线防线那一步

```
python3 tools/mijia_offline_audit.py hookapk/mijia-11.11.601.apk --workdir /tmp/aud601
python3 tools/mijia_offline_audit.py hookapk/mijia-11.11.623.apk --workdir /tmp/aud623   # 拿到 623 就跑这个
```

输出末尾「对照：这一版装上去，体检页大概会显示」那段，口径已经和产品对齐
（核心 2/2 · 加强 2/2，JSON 建卡路径单列）。换版本时先跑它，再上真机看体检页，
两边对不上就说明产品的报告逻辑或脚本的期望过时了 —— 两边都得改。

### 三、两步的顺序

1. 改代码 → `testDebugUnitTest verifyLogic` → `lintDebug` → `assembleDebug --rerun-tasks`（**一个个跑**）；
2. `check_version_consistency.py --apk …` 全绿；
3. `mijia_offline_audit.py` 的预测与预期一致；
4. 再 commit。

第 2、3 步加起来不到一分钟，能挡掉「包内版本不对」和「挂点形状漂移」这两类最贵的错。

---

## 附四十二、11.10.623 的包拿到了：六个挂点全在，但名字一个都对不上

### 一、包是怎么来的（附三十七第七节那三条取包办法，第三条成了）

豌豆荚的历史版本页直接给了 apk 直链，并且**页面上带 md5**，下完能自证清白：

```bash
curl -sSL -o /tmp/pp623.apk "https://android-apps.pp.cn/fs08/2026/11/23/10/106_2716e5359182e58430b1990f5fa66306.apk?..."
md5sum /tmp/pp623.apk   # 22862b4203cab1b11f470cefb57ef3f1 —— 与页面上的 md5= 完全一致
aapt2 dump badging /tmp/pp623.apk | head -1
# package: name='com.xiaomi.smarthome' versionCode='111016231' versionName='11.10.623'
```

存成 `hookapk/mijia-11.10.623.apk`（280,619,657 B）。**这条取包路值得记住**：
历史版本页的「普通下载」按钮跳转链里就藏着 `downloadUrl=`，把参数 URL-decode 出来即可，
而且页面同时给出 md5 / size / crc32，比第三方聚合站可靠得多。

### 二、审计脚本先说了一句错话（先修工具，再看结论）

v630 之后脚本的「六处挂点」一节只认 `(View, JSONObject)` 这一种 JSON 副标题形状，
于是 623 上直接报「严格、宽松都没有」，看起来像功能丢了。实际 623 是 **501 那种顺序**
（`(JSONObject, View)`），形状在、只是脚本没试。

修法：`LOOSE_POINTS` 允许一个挂点写**多套可接受形状**（第一层是 list 就是多套），
`shape_variants()` 展开后「任一命中即算」，六处挂点判定与「脚本 vs 代码」自检都用它。
这类错和 v626 那次是同一种：**把某一版的形状当成唯一真理**。

### 三、623 的实测形状（全部有调用点，不是只存在）

| 挂点 | 623 上的真身 | 与 601/501 的关系 |
|---|---|---|
| 融合面板副标题刷新 | `MiJiaControlViewHostService.o0000O(DeviceInfo, Device, View)V` | 名字又换了一个，形状不变 |
| 卡片侧副标题刷新 | `ControlViewHostService.o00000OO(DeviceInfo, View)V` | 与 501 同为 `(DeviceInfo,View)` |
| 卡片建卡入口 | `ControlViewHostService.createCardRoot(DeviceInfo, I, Z, Z)View` | **未混淆** |
| 卡片副标题纯函数 | 两个内部类 `ControlViewHostService$OooO00o` / `MiJiaControlViewHostService$OooO0O0` | 与 501 同构，同形状 2 个 |
| JSON 建卡入口 | `MiJiaControlViewHostService.OoooOOo(DeviceInfo, JSONObject, I, Z, Z)View` | 601 是 `OooO0OO`、501 是 `OoooOoO` |
| JSON 副标题刷新 | `MiJiaControlViewHostService.o0000OO0(JSONObject, View)V` | 501 是 `o0000Oo0`（差一个大小写） |

所以 623 上的真实情况是：**核心 2/2 · 加强 2/2，JSON 两条也在**，静态层面防线完整。

### 四、`0x7f0c051d` 的两处，和 601 数是同一件事

623 的「设备离线」是 `0x7f0c051d`（string/a6s，601 是 `0x7f0c052d`，id 往前挪了 16 个）：

```
python3 tools/mijia_string_refs.py hookapk/mijia-11.10.623.apk 0x7f0c051d
classes21.dex  0x7f0c051d 静态字段  MiJiaControlViewHostService o0000O  (DeviceInfo, Device, View)V
classes21.dex  0x7f0c051d 静态字段  MiJiaControlViewHostService o0000OO0 (JSONObject, View)V
合计 2 处（字面量 0 / 静态字段 2）。
```

只有这两处往 UI 写这句文案 —— 就是上面表里的第 1 行和第 6 行，两个挂点都覆盖了。
（`o0000OO` 是标题那一支，不写这句；所以按名挂 `o0000OO0` 比形状兜底连标题一起扫更准。）

### 五、v631 的改动：给 623 补两个名字

名字一个都不中的后果不算严重（会落到空名形状兜底，照样挂上），但兜底会把
`o0000OO`（标题）一起挂，而且每次启动都要把整个融合 host 扫一遍。所以按 501 的先例补两个常量：

```java
private static final String M_CARD_ROOT_JSON_623 = "OoooOOo";
private static final String M_FUSION_SUBTITLE_JSON_623 = "o0000OO0";
```

挂点顺序：601 名 → 空名形状 → 501 名 → **623 名** → 空名形状。前面任何一个命中就不再往下走。

### 六、还没核的

- 真机体检页仍是唯一真相：静态只能证明「形状在」，不能证明「挂上了」。
- 623 上 `ControlDataUtils` 是否存在没单独查（`ControlCenterStateHook` 已经改成探空就 SKIP，
  所以不管在不在，体检页都不会再挂一条假 FAIL）。
- 623 与 601 的其它挂点（属性仓库类名、纯函数落点）没有逐个重跑；要重跑就用
  `tools/mijia_offline_audit.py hookapk/mijia-11.10.623.apk --workdir /tmp/aud623`。

---

## 附四十三、两个悬案的结案：详情页不用接管，两个 `(String)Device` 不在场景链上

v630 附四十留了两条尾巴，这一节都用字节码结掉。

### 一、`SingleDeviceFragment` 的详情页状态文字：不用挂钩

`SingleDeviceFragment$openDevice$1$1$1$2$1.invokeSuspend`（classes10）里那段，逐条读下来是：

```
0090: if-eqz v6, 0212                         // getDeviceByDid 返回 null 就整段跳过
00d1: sget  L_m_j/y4f;.Oooo0o0
00d1: invoke L_m_j/y4f;.OooOO0(did, "prop.online") -> Object
00d5: instance-of Boolean?
00dc:   booleanValue()                        // 分支 A：属性仓库有这个键
00e1:   iget-boolean Device.isOnline          // 分支 B：没有就走 bean 字段（日志串 "fallback="）
0115: if-eqz v14, 0137                        // false 才走下面这段
0137: getString(0x7f0c052d)  → "设备离线"
0154: setText(...)  + setTextColor(红)
```

也就是 `online = 属性仓库(prop.online) 若是 Boolean 就用它，否则用 Device.isOnline`。
这两条我们都已经接管了：属性仓库 `(String,String)Object` 在 v619/v620 直接回答 TRUE；
`Device.isOnline` 由 `DeviceBeanFactory.fillCommonFields` 写成 `cfg.online`（`SimDevice.online` 默认 true）。

**结论：这段文字对模拟设备永远是「在线」，不需要第七个挂点。** 这也解释了为什么用户
从头到尾报的都是融合卡片 —— 详情页本来就没出过问题。

### 二、`_m_j.ri7.OoooOo0` / `o0ooOoO`：都是缓存取，不是仓库查

两个方法和 `getDeviceByDid` / `o00Oo0` / `OooOoo` / `Ooooo00` 挂在同一个接口 `_m_j.ri7` 上，
一直被当成「还有两条未知的查设备路」。读 `device.impl.OooO0O0` 的实现后语义确定：

| 方法 | 实现（字节码） | 语义 |
|---|---|---|
| `OoooOo0(String)` | `if (did == null) return null;` 然后 `OooO.OooO0O0[7]` → provider `OooOoO0` → `xd3.get(did)` → cast Device | **第 7 号缓存按 did 取**，不查仓库、不联网、不造对象 |
| `o0ooOoO(String)` | 同上，但取 `OooO0O0[5]` → provider `OooOo0O` → `get(did)`；`did == null` 时返回 null | **第 5 号缓存按 did 取** |

注意别被 `_m_j.tn4` 骗了：它那两行是 `return null` / `return new Device()`，是空实现（桩），
不是真仓库 —— 谁照着 `tn4` 判语义就会得出「这个方法返回空设备」的错结论。

调用点（classes11/12 全扫）：

| 方法 | 调用者 |
|---|---|
| `OoooOo0` | 只有 `BleOTAUpgradeActivity`（蓝牙 OTA 升级页） |
| `o0ooOoO` | `_m_j.rsg` 一处、`newui.widget.OooOO0O` 三处、`support.OooOo` 一处 |

**没有一个落在 `specscene`（场景/自动化）下**，所以：

- 它们不是「场景编辑页丢设备」的原因，不需要挂钩；
- 也不用担心模拟设备不在 5/7 号缓存里 —— 走到这些地方的是 OTA 升级、首页 widget、客服支持页，
  不是我们改的那条线。

### 三、场景编辑线还剩什么

`_m_j.ocf`（7 参值类）在 `EditDurationDeviceList` 里的消费语义、`OooO0oo` / `OooOoo0`
两个 `(String, Cont)` 仍未认领。这两条都不影响「编辑页认不认模拟设备」的结论
（附十五已经把那条链定死：按 did 查 `Tplv2Provider.OooOO0`，唯一写入点是云端 JSON 解析），
属于「将来要动编辑页时的背景资料」，不是待修缺陷。

---

## 附四十四、`_m_j.ocf` 是什么：编辑延时页的行视图模型，不是设备查询入口

附十五把「编辑延时页为什么补不进设备」定死在数据源上（按 did 查 `Tplv2Provider.OooOO0`，
唯一写入点是云端 JSON 解析）。这里补掉当时留下的一个名词：`_m_j.ocf` 反复出现在
`EditDurationDeviceList` 里，一直没有确认它是什么。

### 一、形状

`_m_j.ocf` 只有 4 个方法（`<init>` / `equals` / `hashCode` / `toString`），**没有 getter**：

```
<init>(String, String, String, String, String, int, boolean)
字段：OooO00o / OooO0O0 / OooO0OO / OooO0Oo / OooO0o（5 个 String）
      OooO0o0(boolean)  OooO0oO / OooO0oo（另外 2 个 String，构造时由入参算出来）
```

### 二、谁造它

classes12 里只有三处 `new-instance ocf`：

| 位置 | 场合 |
|---|---|
| `EditDurationDeviceList` ×2 | 编辑延时页自己的行数据 |
| `CarControllableDeviceList` | 车上可控设备列表（同一套行模型） |
| `specscene.manager.Oooo000` | 场景管理器里的另一处列表 |

`EditDurationDeviceList` 的构造点（偏移 0334 起）逐条是：

```
iget-object Device.did      → 第 1 个 String
iget-object Device.model    → 第 2 个 String
invoke-static zef.Oooo0o0(Device) → 图标串
iget-object Device.name     → 标题
invoke-static ni4.o00Oo0(Device, true) → 图片 URL
… 时长 int、是否选中 boolean
```

也就是说：**行模型是由「页面手上已经有的 Device 对象」拼出来的**，它自己不查仓库、不查缓存、
不查云端。消费端是同一批 `_m_j.n95` / `o95` / `p95`（ViewHolder，构造参数是
`EditDurationDeviceList` 与 position）。

### 三、所以这条线为什么改不动

页面渲染什么设备，取决于它拿到的那个 `Map<Device, 时长>` / `List<Device>` 从哪来 ——
那是 `Tplv2Provider` 给的云端模板。`ocf` 只是把已有 Device 摆成一行，
**在它这一层是「显示」不是「查询」**，挂钩不挂钩都一样：
没有进模板的模拟设备，永远不会走到 `new-instance ocf` 这一步。

这条与附四十三的结论是同一类：先把「这一层是查询还是显示」分清，再决定要不要动它。

---

## 附四十五、`OooOOOO.OooO0oo` / `OooOoo0`：场景 TCA 配置的读与同步，不是设备查询

场景线最后两个没认领的方法。它们都在 `com.xiaomi.smarthome.specscene.manager.OooOOOO` 上，
签名一模一样：`(String did, ContinuationImpl) Object`（suspend）。方向一度猜成「两条查设备的旁路」，
读完字节码是否定的 —— **设备那一半它们查的是 `ri7.getDeviceByDid`，也就是我们已经挂钩的那个入口**。

### 一、`OooO0oo(did)` —— 读这台设备的场景 TCA 配置

```
OooOo0()                      → com.xiaomi.smarthome.scene.dao.OooO（DB 访问器）
  .OooO0Oo()                  → scene.dao.OooO0O0
  .OooO0OO(did, …)            → 取该 did 的 TCA 配置字符串
new JSONObject(str)
c9a.Oooo0oO(did, json)        → _m_j.oOO000（配置模型）
```

一句话：**按 did 去本地「场景 TCA 配置」表读一行，解析成模型**。

### 二、`OooOoo0(did)` —— 同一条配置的同步 / 落库

```
OooOo0().OooO(did, cont)      → Boolean（这条配置在不在）
uxh.OooO(…) / i2a.OooOO0(…)   → 埋点与日志
ri7.getDeviceByDid(did)       → ★ 设备仓库（我们已挂钩）
OooOOo0()                     → DeviceTcaConfigDatabase
  .OooOo00() → scene.dao.OooOO0.OooO00o(ArrayList, …)   → DAO 查
new JSONArray(…).opt(i) → ArrayList
OooOOOO.OooOOoo(ArrayList, cont)   → 交给自己另一条批量处理
```

一句话：**判断有没有配置，然后走 DAO 查明细 + 批量处理**；顺带查一次设备对象，但那一步我们能兜住。

### 三、结论

- 这两个方法**不是丢设备的环节**：需要 Device 的地方走 `getDeviceByDid`，
  而它在 `core/DeviceLookupNames` 的放行表里（v4xx 起就是靠这个名字注入模拟设备的）。
- 真正缺的是数据：模拟设备在**场景 TCA 配置表**里没有行，云端模板也不会有它。
  表现就是「设备能查到、配置是空的、页面据此不显示或显示为不可用」。
- 所以这条线跟附十五、附四十四是同一个结论的三次复现：**卡在数据，不在查询**。
  往宿主 DB 里插伪造行属于另一类改动（要跟着它的表结构、字段语义、版本迁移走），
  风险与收益不对等，按现有决定不做。

### 四、顺带记一笔类结构

`OooOOOO` 是场景侧的静态门面（一堆 `OooOOOo()` 之类的 getter + 十几个 suspend 方法），
`OooO0oo` / `OooOoo0` 之外还有 `OooOO0` / `OooOOO` 等同形状方法，分别对应配置、模板、设备集合
这些不同数据源。以后要再看这页，先按「读哪个 DAO / 哪个数据库」分类，比按方法名猜快得多。

---

## 附四十六、`mijia_online_readers.py`：按「谁在读在线态」给整个包分类

前面几节都是逐个入口查（融合卡片、详情页、场景页）。这一节换了方向：
不问「哪个页面会显示离线」，而是问「整个包里到底有多少地方能拿到在线态，它们各自从哪儿拿」。

### 一、为什么不按文案 id 查

「设备离线」这段文字的 id 每版都在挪（501 `0x7f0c052a`、601 `0x7f0c052d`、623 `0x7f0c051d`），
而且同一个 id 会被十几处共用；反过来，决定「卡片显不显示离线」的是那段代码**从哪儿读在线态**。
所以分类轴换成读取方式，只有三条路：

| 标记 | 判据 | 我们的处理 |
|---|---|---|
| `FIELD` | `Lcom/xiaomi/smarthome/device/Device;.isOnline:Z` 字段读 | `DeviceBeanFactory.fillCommonFields` 写成 `cfg.online`（默认 true）→ 已兜 |
| `PROP` | 问属性仓库要在线态 | 属性仓库 `prop.online` 一律回答 `Boolean.TRUE` → 已兜 |
| `CLOUD` | 读云端下发对象（`DeviceInfo.online` / JSON `"online"`） | 没兜 |

`PROP` 再拆两条互补判据，因为两边各有盲区：

- `PROP_ANCHOR`：类里出现 `"prop.online"` 字面量。**跨版本稳定**，但只覆盖「明确要在线态」的地方。
- `PROP_STORE`：类里调用属性仓库本身。覆盖所有读属性的地方，但**类名要按版本给**——
  501 / 623 是真名 `com.xiaomi.smarthome.state.SmartHomePropManager`，601 被 R8 改成 `_m_j.y4f`。

### 二、实测数字（601 / 623）

| | 11.11.601 | 11.10.623 |
|---|---|---|
| dex / 方法 | 12 / 1,096,141 | 82 / 6,074,476 |
| 有在线态读法的类 | 219 | 226 |
| `FIELD` | 111 | 115 |
| `PROP` 合计 | 96 | 102 |
| ├ `PROP_ANCHOR` | 7 | 8 |
| └ `PROP_STORE` | 94 | 101 |
| `CLOUD` 独占 | 20 | 19 |
| 字段与云端都读 | 5 | 5 |

### 三、623 上顺手证到的一件事：属性仓库是**真名**

`SmartHomePropManager$onChanged$1` 的构造函数第一个参数类型就是外部类本身，
623 上它写着 `Lcom/xiaomi/smarthome/state/SmartHomePropManager;` —— 没有被改名。
所以「601 的 `_m_j.y4f`」不是版本演进的必然，而是那一版的 R8 恰好动了它。
这也解释了为什么运行时要用 `PropStoreLocator` 从内部类构造函数反推，而不是硬编码任何一版的名字。

623 上问 `prop.online` 的 8 个类里有几个值得记：

```
com/xiaomi/smarthome/control/card/ControlViewHostService     Oooo0o
com/xiaomi/smarthome/widget/ControlDeviceRender              renderCard$lambda$6
com/xiaomi/smarthome/control/card/ControlDeviceRender        renderCard$lambda$6
com/xiaomi/smarthome/controls/MiControlsProviderService      updateOnlineState
com/xiaomi/smarthome/fragment/SingleDeviceFragment           o0000O0, o0000OOo
com/xiaomi/smarthome/fusion/data/FusionControlDataManager$stateUpdater$2$1  onStateChanged
com/xiaomi/smarthome/newui/card/OooO0O0                      OooOO0O
_m_j/ne4                                                     OooO0Oo
```

即：融合卡片、卡片渲染、快捷控制开关（`MiControlsProviderService` 就是下拉快捷开关的 provider）、
详情页两处 —— 四条用户可见路径全在 `PROP` 里，也就是全被 `prop.online → TRUE` 兜住。

### 四、`CLOUD` 独占的 20 / 19 个类是什么

601：`_m_j/cy8`、`_m_j/df9`、`_m_j/gie`、`_m_j/gy8`、`_m_j/jn6`、`_m_j/jta`、`_m_j/o`、`_m_j/pvb`、
`_m_j/r6e`、`com/xiaomi/ai/...`、`com/xiaomi/mico/api/model/Admin$Mico`、
`DeviceRecord`、`DeviceLauncher2`、`MIOTDeviceModuleCore`、`MiJiaFusionDeviceRender`、
`SHGetuiIntentService`、`mainpage/env/OooO00o`、`mamlwidget/OooO00o`、`MiniDeviceWidgetContentProvider`。

623 多了 `MainCameraCardModel`、`mamlwidget/TinyMamlUiDataManagerImpl`、`RnCommonProviderImpl`、
`specscene/manager/SceneManagerV2$OooOo00` 等，少了 601 的 `ffh`。

形态很清楚：**桌面小组件（`MiniDeviceWidgetContentProvider` / mamlwidget / MAML）、
RN 容器、MIOT 设备模型、推送与三方 SDK**。它们读的是云端下发的那个对象里的 online 字段，
既不经过 `Device.isOnline` 也不问属性仓库 —— 属于「数据源本身就是云端快照」的一类，
和附十五 / 附四十四 / 附四十五 是同一个结论：这三条线卡在数据，不在查询。

要不要为桌面小组件单独兜一层（在它读的 MAML 数据里把 online 改掉），是可以做的，
但它改的是「渲染输入」而不是「仓库回答」，属于另一类改动，先不动。

### 五、怎么用

```
python3 tools/mijia_online_readers.py hookapk/mijia-11.10.623.apk
python3 tools/mijia_online_readers.py <apk> --prop-class <本版本属性仓库类名> --json out.json
```

`CLOUD_ONLY` 只是「静态上没被兜住」，不等于现在会显示离线 —— 它还要被走到才生效。
判缺口要看「有没有用户能看见的页面走到它」，不能只看分组。

## 附四十七、桌面小组件的在线态其实也走 `Device.isOnline`；字面量判据要加一道闸

附四十六 的分类里，`CLOUD` 的判据有一条是「类里出现 `"isOnline"` 字面量」。这一条误伤了
`MiniDeviceWidgetContentProvider` —— 它是桌面小组件的数据出口，`<init>` 里那个 `"isOnline"`
只是 MatrixCursor 的**列名**。顺着这条线查下去，反而把桌面小组件的整条在线态链核清了。

### 一、桌面小组件的在线态从哪来（623 实证）

```
MiniDeviceWidgetContentProvider.query(Cursor)          ← provider 给桌面宿主返回游标
  └ iget-boolean v5, v7, WidgetDeviceEntity;.isOnline:Z   （OooO0o 里还有一处，同一个字段）
        ↑ 谁写的
MiuiDeviceCacheManager.convertDeviceModel(Device)      ← 003e: invoke-static isWidgetDeviceOnline
  └ iput-boolean v4, v0, WidgetDeviceEntity;.isOnline:Z  （0005–003e，同方法内一堆 getDid/getModel）
MiuiDeviceCacheManager.migrateDeviceModel(...)         ← 007e→0080→0084，同一套写法
  └ iput-boolean v5, v0, WidgetDeviceEntity;.isOnline:Z
        ↑ 谁算的
MiuiDeviceCacheManager.isWidgetDeviceOnline(Device)    ← PRIVATE STATIC，只有 45 个 code unit
  0000 const/4 v0, #0
  0001 if-eqz device → return false
  000c invoke-virtual {device}, Device;.isOnlineAdvance:()Z
  0010 if-nez → 002b（= const/4 v0,#1 / return）        ← 不在线时并非直接返 false
  0012 iget device.pid ; 0015 if-eq pid,6 → 002b
  0019–0021 只有 pid==6 才看 spec 卡的 Card.OooO0OO() 与 y48.OooOOO0(model)
        ↑ 谁算的
Device.isOnlineAdvance()Z   ← 3 个 code unit：
  iget-boolean v0, v1, Device;.isOnline:Z ; return v0      ← 与 isOnline() 同一个字段
Device.isOnline()Z          ← 8 个 code unit（多一个 monitor-enter/exit），同样 iget 同一字段
```

三条结论：

1. `isOnlineAdvance()` 不是「另一套判断」，就是 `Device.isOnline` 字段的单行直读。
   我们 `DeviceBeanFactory.fillCommonFields` 填 `cfg.online`，这一路自动为 true。
2. `isWidgetDeviceOnline` 的语义是**对非 pid==6 的设备乐观**：`isOnlineAdvance()` 为 false 也会
   落到 `const/4 v0,#1`。所以桌面小组件的离线文字对绝大多数设备根本不该出现，出现就说明
   读的不是这条函数（更可能是 provider 读到了别的列，或者宿主自己缓存了旧 cursor）。
3. 因此 `WidgetDeviceEntity.isOnline` 属于**派生字段**，不算云端独有；把它算缺口是错判。

### 二、口径改了三处

| 改动 | 原因 |
|---|---|
| 字面量从「即时判」改成「先攒方法体再判」 | `"online"`/`"isOnline"` 一个字符串三种身份：JSON key、Cursor 列名、日志文案。逐行判必然把列名当云端读 |
| 字面量升 `CLOUD` 的条件：同方法内有 `Lorg/json/JSONObject;` 或 `String.equals/equalsIgnoreCase/contentEquals` | 前者是真的在 JSON 里取值；后者是拿字面量比一个字符串形态的状态（`Admin$Mico.isOnline` 就是这么写的：`const-string "online"` + `String.equalsIgnoreCase`） |
| 新增 `FIELD_GETTER`、`ENTITY_FIELD` 两节，`FIELD` 计数保持不变 | `isOnline()`/`isOnlineAdvance()` 是字段的读法之一；实体字段是派生。分开列，历史数字才能跨轮对比 |

`FIELD` 系合计（字段 + 两种 getter）才是「我们兜住了多少类」的真实口径，
单看 `FIELD` 一列会低估 —— 623 上合计比字段一列多出 38 个类。

### 三、新口径下的数字（同日复跑，同两个包）

| | 11.11.601 | 11.10.623 |
|---|---|---|
| dex / 方法 | 12 / 1,096,141 | 82 / 6,074,476 |
| 有在线态读法的类 | 274 | 279 |
| `FIELD`（字段） | 111 | 115 |
| `FIELD_GETTER`（getter） | 43 | 44 |
| **`FIELD` 系合计** | **150** | **153** |
| `PROP` 合计 | 96（7 + 94） | 102（8 + 101） |
| `ENTITY_FIELD`（派生实体） | 29 | 32 |
| `KEY_ONLY`（列名/写出/日志） | 16 | 15 |
| **`CLOUD_ONLY`（缺口）** | **20 → 8** | **19 → 7** |

退出的 14 / 14 个类逐个核过用法，分三类：

- **Cursor 列名**：`DeviceRecord.readCursor`（本地设备表 `getColumnIndex("isOnline")`）、
  `MiniDeviceWidgetContentProvider.<init>`（MatrixCursor 列定义）。
- **序列化字段名**：`_m_j/df9.<clinit>`（kotlinx `PluginGeneratedSerialDescriptor` 注册 `"isOnline"`）。
- **写出与日志**：`_m_j/jn6.OooO0oo`（`Intent.putExtra("isOnline", Z)`）、
  `SHGetuiIntentService.onReceiveOnlineState`（`String.concat` + 日志）、`Admin$Mico.expectOnlineAfterBind`。

### 四、剩下的 8 / 7 个，两类

| 类 | 读法 | 性质 |
|---|---|---|
| `MiJiaFusionDeviceRender.getOnline(JSONObject)` | `v48.OooOo0(json,"commonInfoData")` → `json.optBoolean("isOnline")` | 融合卡片的 JSON 数据，与附三十七 的 `OooOOo` 同源，属已接管的 JSON 路径 |
| `_m_j/cy8`、`_m_j/gy8`、`_m_j/pdf`、`_m_j/mvq` | `DeviceInfo.online` 直读 | 云端快照 |
| `DeviceLauncher2`、`mainpage/env/OooO00o`、`HomeEnvChartDataManager$Companion` | `DeviceInfo.online` 直读 | 启动器/首页环境图，非卡片文字 |
| `mamlwidget/OooO00o`、`TinyMamlUiDataManagerImpl`、`RnSceneProviderImpl` | JSON 或 `DeviceInfo` | 桌面小组件与 RN 容器 |
| `Admin$Mico`、`ai/android/core/a` | 字符串形态的在线态 | Mico 语音模型，不是设备卡片 |

`MiJiaFusionDeviceRender.getOnline` 值得记一笔：它读的是 JSON 子对象 `commonInfoData.isOnline`，
所以「能不能兜住」取决于**调用它的那个 JSON 是不是已经被我们在 `OoooOOo` / `OoooOOo` 下游改过**。
静态只到这一步，调用点顺序留到下一轮。

### 五、怎么用

```
python3 tools/mijia_online_readers.py hookapk/mijia-11.11.601.apk --json /tmp/r601.json
```

`--json` 现在多写三组：`entity_field`、`key_only`、`field_union`，跨轮对比时按
`cloud_only` / `entity_field` / `key_only` 三个集合分别比，不要只看总数。
口径变更后（2026-12-19）`CLOUD_ONLY` 的数字与附四十六 那张表不可直接比。


---

## 附四十八、`RE_CODE` 把十六进制偏移当十进制 —— 之前所有「在线态读取类」的统计都少算了四成

抓 `MiJiaFusionDeviceRender.getOnline(JSONObject)` 的时候先卡了一件事：脚本明明扫了
1,096,141 个方法，`RnSceneProviderImpl.o00o0oO` 里那行
`|005b: invoke-virtual {v4}, Lcom/xiaomi/smarthome/device/Device;.isOnlineAdvance:()Z`
就是不出现，于是这类被判成「只有 KEY_ONLY」。

根因在解析 dexdump 指令行的那条正则：

```
旧：RE_CODE = re.compile(r"\|\d{4}: ")     # \d 只认 0-9
行：2a7f86: 6e10 0b33 0400      |005b: invoke-virtual …
```

dexdump 的指令偏移是**十六进制**，`|005b:` 里有 `b`，`\d` 不匹配 → 整行被丢掉。
也就是说：凡是指令偏移落在含 `a`–`f` 的位置，该指令在统计里就不存在。方法体越长，
被吞的越多（长方法几乎必然踩到）。修正为 `\|[0-9a-f]{4,6}: `。

影响面（同一份 apk、同一份工具，只改这一条正则）：

| 口径 | 601 旧 | 601 新 | 623 旧 | 623 新 |
|---|---|---|---|---|
| 有在线态读法的类 | 274 | **361** | 279 | **365** |
| FIELD（读 `Device.isOnline` 字段） | 111 | **163** | 115 | **169** |
| FIELD_GETTER（`isOnline()` / `isOnlineAdvance()`） | 43 | **65** | 44 | **64** |
| FIELD 系合计 | 150 | **214** | 153 | **217** |
| PROP（属性仓库） | 96 | **115** | 102 | **120** |
| ├ 含 `prop.online` 字面量 | 7 | **17** | 8 | **16** |
| ENTITY_FIELD（派生实体字段） | 29 | **42** | 32 | **42** |
| CLOUD_ONLY | 6 | **7** | 6 | **5** |
| KEY_ONLY | 21 | **31** | 20 | **29** |
| INTENT_EXTRA | 3 | **5** | 1 | **4** |

结论：**附四十六、附四十七 的绝对数字一律作废**（它们是在残缺样本上算的），跨轮对比
只认 2026-12-19 00:5x 之后的数据。相对结论不受影响：四条用户可见路径仍在 FIELD/PROP，
桌面部件的链路仍闭合 —— 只是样本变全了，没有推翻任何定性判断。

顺手修掉的两个同类脆弱点：

1. `RE_CLASS` / `RE_METHOD` 从 `search` / `\s+` 改成锚定行首缩进（`^\s{2}Class descriptor`
   与 `^\s{6}name`）。原先代码里只要有一条 `const-string "Class descriptor  : '…'"`
   就会把后面的指令全部划给一个不存在的「新类」。
2. 行归属从「按方法 flush」改成「按类收集 + 方法名平行数组」。dexdump 对同一个方法偶尔
   分几段输出，按方法切会在段边界漏行。

### `--calls`：CLOUD_ONLY 到底有没有人调

`mijia_online_readers.py` 新增 `--calls <calls.tsv>`（`mijia_offline_audit.py --workdir`
的工作区里就有）。做法是把 CLOUD_ONLY 的命中方法与全包调用图交叉，逐类标「有入边 / UNREF」。

601 七个 CLOUD_ONLY：

| 类 | 入边 | 判定 |
|---|---|---|
| `_m_j/cy8.onReply` | 0 | UNREF，mtop 回复解析，走不到 |
| `com.xiaomi.smarthome.fusion.card.MiJiaFusionDeviceRender.getOnline(JSONObject)` | **0** | UNREF —— 见下 |
| `_m_j/gy8.OooO0O0` | 有 | 待下轮 |
| `com.xiaomi.mico.api.model.Admin$Mico.isOnline` | 有 | 读字符串形态状态（`equalsIgnoreCase`），非设备卡片 |
| `com.xiaomi.smarthome.fusion.carditem.BaseControlCardItem.OooOO0O()Z` | 有 | **新进，且贴着融合卡片，下轮优先** |
| `com.xiaomi.smarthome.mainpage.env.OooO00o.OooO` | 有 | 环境图表，非设备卡片 |
| `com.xiaomi.smarthome.mamlwidget.OooO00o.OooOoo` | 有 | maml 小组件 |

623 五个：`Admin$Mico`、`MiJiaFusionDeviceRender.getOnline`（同样 UNREF）、
`BaseControlCardItem`、`HomeEnvChartDataManager$Companion`、`_m_j/pdf`。

`MiJiaFusionDeviceRender.getOnline(JSONObject)Z` 结案：**全包零入边**。307,547 条调用边里
没有一条指向它，classes11 内也没有一处 `invoke-virtual … MiJiaFusionDeviceRender;.getOnline`。
它是留作兜底的取值方法（或被 R8 内联进调用方 —— 后一种情况下调用方自己也命中 CLOUD，
类级分类照样覆盖）。所以它不是缺口，不必再为它加钩子。

### 第三个身份：Intent 传参

`DeviceLauncher2.OooOOo0()` 里的 `"isOnline"` 一度被判成云端读，实际是：

```
const-string v3, "isOnline"
invoke-virtual {v1, v3, v2}, Landroid/content/Intent;.getBooleanExtra:(Ljava/lang/String;Z)Z
```

桌面小组件跳设备页时把在线态塞进 Intent，这里是**读 Intent 参数**。字面量判据补一档：
前后 3 条指令里出现 `Intent.get*Extra/put*Extra` 的，归 `INTENT_EXTRA`，不进缺口名单。

### 一轮的边界

只做本地 commit，不推送、不动 PR #28、不出包。下一轮建议：先把
`BaseControlCardItem.OooOO0O()Z`（601 classes11）的读取路径读到底 —— 它是新口径下唯一
既活跃、又直接长在融合卡片上的云端读点。

## 附四十九、`BaseControlCardItem.OooOO0O()Z` 读的是 `controlCardData.commonInfo.isOnline` —— 13 个调用点全是「离线置灰」，v631 已覆盖

上轮留下的唯一活跃云端读点，本轮读到底。结论：**不是缺口**，它的键正是 `FORCE_JSON_ONLINE`
在改的那一个。

### 方法体（601 classes11 / 623 classes21，两版同构）

```
invoke-virtual {v2}, BaseControlCardItem;.OooO0Oo()Lorg/json/JSONObject;   # controlCardData
const-string v1, "commonInfo"
invoke-virtual {v0, v1}, JSONObject;.optJSONObject(Ljava/lang/String;)      # v0
const-string v1, "isOnline"
if-eqz v0, 0013
  invoke-virtual {v0, v1}, JSONObject;.optBoolean(Ljava/lang/String;)Z      # 主路径
  goto 0018
0013: invoke-virtual {v2}, BaseControlCardItem;.OooO0OO()Lorg/json/JSONObject;  # commonInfoData
0017: goto 000e                                                             # 回到 optBoolean
0018: return v0
```

即：先读 `controlCardData.commonInfo.isOnline`；`commonInfo` 不存在时退回
`commonInfoData.isOnline`（顶层键）。整个方法 14 条指令，就是这两个开关。

### 两个 getter 的身份：异常消息自证

两个取值方法都是「字段为空就抛异常，异常消息写字段名」的写法，等于把字段身份写在了字节码里：

| 方法 | 读的字段 | 为空时抛的消息 | 623 对应 |
|---|---|---|---|
| 601 `OooO0Oo()` | `OooOoo0` | `"controlCardData"` | `OooO:()` → `o0OOo0oO` |
| 601 `OooO0OO()` | `OooOoOO` | `"commonInfoData"` | `OooO0oO()` → `o0OOo0o` |

所以这不是猜的字段归属，是宿主自己标的名字。

### 13 个调用点：全在「离线就把控件置灰/藏起来」

`calls.tsv` 记 13 条入边，逐条回溯，**全部落在 `fusion/carditem/widget/*CardItem.OooOOoo()V`**
（卡片绑定方法），一处例外是 `FusionMultiButtonCardItem.OooOo00(Z)Z`：

| 类 | 位置 | 用途 |
|---|---|---|
| `FusionGradientOneSlideCardItem` | `OooOOoo` ×2 | 滑块配色与拖动可用性 |
| `FusionLightSlideCardItem` | `OooOOoo` ×2 | 同上（灯光亮度） |
| `FusionMultiButtonCardItem` | `OooOOoo` ×1、`OooOo00(Z)Z` ×1 | 按钮组整体使能 |
| `FusionPlusMinusCardItem` | `OooOOoo` ×2、`OooOoO()V` ×1 | 离线时数值文案退成 `"--"` |
| `FusionShiftChooserCardItem` | `OooOOoo` ×3 | 档位条锚点/分割线 |
| `FusionToggleCardItem` | `OooOOoo` ×1 | `setVisibility(8)` 藏掉开关 |

典型片段（`FusionToggleCardItem.OooOOoo`）：

```
invoke-virtual {v15}, BaseControlCardItem;.OooOO0O()Z
move-result v2
if-nez v2, 0361                      # 不是在线 → 跳过
  OooOO0o().setVisibility(8)         # 在线时反而把某个 View 藏掉
```

### 与 v631 的关系：同一份 JSON、同一个键

`FORCE_JSON_ONLINE`（`ControlCenterStateHook` 795–821 行）干的正是
`commonInfo.put("isOnline", true)`，作用对象就是建卡时传进来的那份 JSON。也就是说：

- 副标题刷新读 `commonInfo.isOnline` → 已置 true → 不拼「设备离线」；
- 卡片控件置灰读 `controlCardData.commonInfo.isOnline` → **同一个键被置 true** → 控件不再置灰。

v631 实测「展开卡片不再掉离线」之所以两个表现一起好，原因就在这：它俩读的是同一个开关，
不是两条独立路径。

### 唯一没兜的是 fallback 分支

`commonInfo` 不存在时退回 `commonInfoData.isOnline`，而 `FORCE_JSON_ONLINE` 在
`common == null` 时是 `continue`（注释给的理由是副标题那边 `!Objects.equals(online,FALSE)`
不把 null 当离线）。两边口径其实不一致：

- 副标题：null → 不显示离线（**正常**）
- 控件置灰：`optBoolean` 默认 false → **判离线，控件变灰**

也就是「文字正常、按钮灰」这种组合，只可能出现在「卡片 JSON 没有 `commonInfo`」的型号上。
模拟设备的 JSON 是有 `commonInfo` 的（v631 修的就是它），所以当前走不到。

若真机出现「卡片文字正常但按钮发灰/点不动」，两个备选兜底点，按代价排序：

1. 不动 Java：在 `FORCE_JSON_ONLINE` 的 `common == null` 分支里补一句顶层
   `put("isOnline", true)` —— 三行，只影响模拟设备建卡栈内的 JSON。
2. 若要更硬：直接 hook `OooOO0O()Z` 对模拟设备返回 `true` —— 一处顶 13 个子类调用点，
   比逐个改控件省事；但 `BaseControlCardItem` 是父类，要判 did，得先拿到卡片项的设备身份。

### 顺带把手上的悬案补齐

上轮说 `MiJiaFusionDeviceRender.getOnline(JSONObject)` 零入边、是兜底取值 —— 现在能说清了：
它读的是 `commonInfoData` + `optBoolean("isOnline")`，正好是 `OooOO0O()` 的 fallback 那一份
数据。两处读同一份兜底 JSON，语义一致，更确认它不是缺口。

本轮没有改任何 Java 代码，也没碰脚本口径：三项自检数字与上一轮逐项一致
（601 类 361 / FIELD 系 214 / PROP 115 / CLOUD_ONLY 7；623 365 / 217 / 120 / 5，
`cloud_only` 名单逐个比对未变）。

## 附五十、`_m_j/gy8` + `_m_j/cy8` 是本地中枢直控通道 —— 读的 `online` 是「中枢网络在线」，不是设备在线态，第四类来源结案

上轮点名的 `_m_j/gy8.OooO0O0`（601 上 CLOUD_ONLY 里唯一还没看过的活跃点）读完了，
它是 `_m_j/gy8` 类里的一个**回报解析器**，整条链跟设备在线态无关。

### `_m_j/cy8.onReply(String, Object)`：`appMsg/getDevList` 的返回怎么用

方法是 `CentralClient$CallAPICallbacks` 实现（`<init>(gy8, Z)`，由 `gy8.OooO00o`
`invoke-direct` 构造，所以 `calls.tsv` 上入边记 0 —— 接口回调是动态调用）。344 code unit，主干：

```
clear gy8.OooO0Oo                       # CopyOnWriteArraySet<String> 可控 did 集
new JSONObject(v11)                     # v11 = onReply 的 String 参数
optJSONObject("devList")                # v0；null 直接 monitor-exit 返回
while (keys.hasNext()) {
    did = (String) next()
    obj = devList.optJSONObject(did)
    if (obj == null) continue
    specV2Access = obj.optBoolean("specV2Access")      # 0082
    online       = obj.optBoolean("online")            # 0088，默认 false
    if (!specV2Access || !online) continue             # 008c/008e 两道 if-eqz
    dids.append(did + ",")
    gy8.OooO0Oo.add(did)                               # 只收「新协议 + 在线」的
}
if (gy8.OooO0o0 != null)               # ILCCallback 在
    onSuccess({"type":"did","value":dids})
if (可控集非空) {
    sendBroadcast("com.xiaomi.smarthome.localcontrol.refresh_device_status")
    CentralClientPhone.callAPI("appMsg/getNetworkStatus", "{}", new dy8(gy8,Z), null, 5000)
}
```

判定：`online` 在这里的用途是**筛「能不能走局域网直控」**，既不参与任何 View 绑定，
也不写进 `Device`。而且它 default false —— 中枢没报的设备一律不进集合，方向是「宁缺勿滥」，
不会造成「模拟设备被判离线」。

### `_m_j/gy8.OooO0O0(JSONObject, Z)`：把中枢网络状态写进全局标志

`appMsg/getNetworkStatus` 回调走这条（调用点唯一，在 `gy8.OooO00o` 内 2bc994）。86 code unit：

```
const-string "online"
if (!json.has("online")) return                  # 0006 没这个键直接返回
b = json.optBoolean("online", true)              # 000a 注意默认值 TRUE
qk2.OooO0oO().OooO0o0 = b                        # 0012 写全局
if (ILCCallback != null) onSuccess({"type":"net","value":b})
new Intent("com.xiaomi.smarthome.localcontrol")
    .putExtra("isNetChanged", <ins2 参数>)
    .putExtra("online", b)
sendBroadcast(...)
```

`_m_j/qk2` 是 ApplicationLike 那类全局单例（`qk2.OooO00o:Context` 就是它持有的 Context）。
`OooO0o0:Z` 在 `qk2.<init>` 里被 `const/4 v1,#1` 初始化为 **true**。全包 6 处访问：

| 位置 | 动作 | 语义 |
|---|---|---|
| `qk2.<init>` | 写 `true` | 默认认为中枢在线 |
| `gy8.OooO0O0` | 写中枢回报值 | 唯一的真实更新点 |
| `gy8.OooO00o` | 读 | 请求前短路：`if (netChanged && qk2.OooO0o0 && 距上次 <30s) return` |
| `LocalServiceManager.setIDeviceCallback` | 读 | 塞进回给设备侧的 JSON `{"type":"net","value":…}` |
| `localcontrol/common/OooO0OO.OooO` | 读 + `return v0` | 就是 `isNetOnline()` 的实现 |
| `localcontrol/common/OooO0OO.OooO` | 读 | 日志里打印中枢在线状态 |

所以它是一条**通道级开关**：整个「本地中枢直控」以为自己在线还是离线，和某一台设备在线
不是一回事。模拟设备从来不在中枢上报的 `devList` 里，`cy8.onReply` 的可控集不含它，
`gy8.OooO00o` 也就不会为它发请求 —— 这条链对模拟设备整体不执行。

### 结论：在线态来源一共四条，前三条是设备级、第四条是通道级

1. `Device.isOnline:Z` 字段（+ `isOnline()` / `isOnlineAdvance()`）—— 已兜（模块自己填字段）；
2. `prop.online` 属性仓库（501 真名 / 601 `_m_j.y4f` / 623 真名）—— 已兜（总闸回答 TRUE）；
3. 云端下发对象（`DeviceInfo.*online`、卡片 JSON `commonInfo.isOnline`）—— 融合卡片线已兜（v631）；
4. **本地中枢通道 `qk2.OooO0o0`（`_m_j.gy8` 写入）—— 通道级、与具体设备无关，不需要兜。**

顺带把第 2 轮留下的一个尾巴收掉：`LocalControlBroadCastReceiver.onReceive` 里那几个
`"online"` / `"isNetChanged"` extra，发源地就是这里的 `gy8.OooO0O0` 和 `cy8.onReply`
（`com.xiaomi.smarthome.localcontrol` / `...localcontrol.refresh_device_status` 两支广播）。
它们接收的是「中枢网络状态变了」，不是「某台设备在线了」，之前归 `INTENT_EXTRA` 是对的。

### 为什么没给脚本加「全局在线标志」这一身份

考虑过给 `mijia_online_readers.py` 加 `GLOBAL_FLAG`（读某个单例的布尔字段当在线态），
没做，两个理由：字段名 `OooO0o0` 每版都被 R8 重排、跨版本认不出（只能靠「写点来自
`optBoolean("online")`」反推，等于给每个版本写死一条链）；而且这类字段是通道级状态，
认出来也只能记一条「无需兜」，收益低于它带来的假缺口风险。**结论落在文档，不进脚本口径。**

本轮同样没改 Java、没改脚本，三项自检数字与上一轮逐项一致。

## 附五十一、首页环境测量设备列表：`online` 来自云端接口，只用来把文字调成 0.3 透明度

601 的 CLOUD_ONLY 里最后一个「活跃但没看过」的点是
`com.xiaomi.smarthome.mainpage.env.OooO00o`，它其实是 **`HomeEnvChartDataManager` 被 R8 改了名**
（`HomeEnvChartDataManager$Companion$getCategoryInfo$1.<init>` 的第一个参数就是这个类型，
Kotlin 内部类持有外部引用，类名被抹掉、内部类名保留，可自证）。

### 唯一的 online 读取：`OooO(JSONObject) -> SelDevice`

public static，`insns size 65`，就是「云端返回的一台环境测量设备 JSON → 展示模型」的纯转换：

```
new SelDevice
  did         = json.optString("did")
  device_name = vu3.OooOOOo(optString("device_name"), …, "device_name", …)   # 空则回落
  room_id     = json.optLong("room_id")
  room_name   = json.optString("room_name")
  model       = vu3.OooOOOo(optString("model"), …, "model", …)
  isSelected  = Boolean.valueOf(json.optBoolean("selected"))
  value       = json.optString("value")
  online      = Boolean.valueOf(json.optBoolean("online"))    # ← 0034，就这一处
  <init>(did, device_name, room_id, room_name, model, isSelected, value, online)
```

`SelDevice` 是 `@Serializable` 数据类，字段名 `did` / `device_name` / `room_id` / `room_name` /
`model` / `isSelected` / `value` / `online` **全部没混淆**（序列化字段名要保留），所以这套结构
在 623 上同样认得出。

### 数据从哪来：云端接口，不是本地设备表

- `getEnvDeviceData`（`OooO0Oo`）= `new _m_j.sf5(home, type)` → `_m_j.j8a.OooO0OO(NetRequest)` →
  `_m_j.ss3.OooO0O0(NetRequest, Crypto, jb8, cont)`，失败打 `"Failed to get environment device data: "`；
- `setEnvDevice`（`OooO0oo`）= 把 `Map<String,String>` 逐条 `put` 进 JSONObject，再
  `new _m_j.bc2(ownerUid, homeId, …, JSONObject, 1)` → 同一个 `ss3.OooO0O0(..., Crypto.RC4, ...)` 上传；
- `setEnvCurveAlterRooms`（`OooO0oO`）同形。

也就是说：环境测量设备**先是用户选、再传云端、云端存 did、之后 getEnvDeviceData 原样带回
（`online` 由云端算）**。解析函数 `OooO0o(String, JSONObject)`（日志 tag `HomeEnvChartDataManager`，
`"parseDeviceList failed for device at index "`）只是把这份云端 JSON 拆成 `List<SelDevice>`。

### 全包唯一的 `getOnline()` 消费点：列表项置灰

`calls.tsv` 里 `SelDevice.getOnline()` 全包只被调 **1 次**，在
`_m_j/ljd.onBindViewHolder(ViewHolder, I)`（环境测量设备选择列表的 Adapter，ViewHolder 是 `_m_j/kjd`）：

```
dev = list.get(pos)                                    # SelDevice
Device d = DeviceManager.getDeviceByDid(dev.getDid())  # ← 图标走本地 Device
ni4.o0000Ooo(d, holder.OooOo)                          # 加载图标
boolean online = Objects.equals(dev.getOnline(), TRUE) # ← 置灰走云端 online
if (online) { nameTv.setAlpha(1f);   valTv.setAlpha(1f); }
else        { nameTv.setAlpha(0.3f); valTv.setAlpha(0.3f); }   # 离线 = 0.3
```

同一行里**图标查本地 `Device`、灰度看云端 `online`**，两个数据源混用。

### 判定：是数据问题，不是查询问题；模拟设备会「图标正常、文字发灰」

- 模拟设备的 did 只要被用户选进「环境测量设备」并上传过，就会出现在
  `getEnvDeviceData` 的返回里；
- 云端不认识这台设备，`online` 只能是 `false` → 该行文字 alpha 0.3；
- 它不经过 `Device.isOnline`、不经过 `prop.online`、也不经过融合卡片 JSON，我们现有的三条线
  一个都不管它 —— 这是**第四条设备级来源：云端接口自己带的 online 字段**。

因为是网络返回的 JSON，改数据要重造网络响应；性价比最高的是 hook 这一个纯函数
`env/OooO00o.OooO(JSONObject) -> SelDevice`（public static、全包唯一调用点、返回数据类），
入参 JSON 里有 `did`，可与模拟设备集合比对后把 `online` 置 true。623 侧对应
`HomeEnvChartDataManager$Companion.OoooOoo`（1 处）。

没动手的原因：① 用户报过的是融合卡片，首页环境卡这条没报过；② 这条一旦挂上就属于
「改宿主展示数据」，需要真机验证才敢动（当前无真机）。**先记档，等真出现「环境卡里模拟设备发灰」
再挂。**

顺带记一条工具口径的观察：`SelDevice.getOnline()` 这种「数据类 getter 只有 1 个调用点」的形状，
比按字段名猜可靠；以后遇到「云端 JSON → 数据类 → UI」的链，先数 getter 调用次数就能判断
字段到底有没有被消费。

## 附五十二、623 的 `_m_j/pdf` 就是 601 的 `gy8`+`cy8` 合并版（`CentralDeviceManager`），`online` 同样只是「可本地直控」白名单

第 5 轮把 601 的 `_m_j/gy8` + `_m_j/cy8` 结案成「本地中枢直控通道」。623 的 CLOUD_ONLY 里还剩
`_m_j/pdf` 没对过号，本轮补齐 —— **它就是 `gy8`+`cy8` 合并后的 `CentralDeviceManager`**，
结论与 601 一致：不是设备在线态来源，不需要兜。

### 类身份：日志 tag 直接写着 `Central-DevM`

```
static final String OooO0o  = "Central-DevM"    # 日志 tag
static final int    OooO0oO = 30000             # 30s 节流
OooO00o:J  上次请求时间    OooO0O0:J  上次刷新时间
OooO0OO:Z  内部标志        OooO0Oo:Set = CopyOnWriteArraySet   ← 可本地直控的 did 集合
OooO0o0:ILCCallback
```

623 把 601 拆在两处的逻辑并成一个类，回调改成内部类：

| 601（classes11.dex） | 623（classes29.dex） | 作用 |
|---|---|---|
| `_m_j/gy8.OooO00o(ZZ)V`（30s 短路 `dev last req < 30s`） | `_m_j/pdf.OooO0oO(String,Z)V` 前半段 | 节流 + 清集合 |
| `_m_j/cy8.onReply(String,Object)V`（遍历 devList） | 同上方法后半段 | 解析 `appMsg/getDevList` |
| `_m_j/gy8.OooO0O0(JSONObject,Z)V` | `_m_j/pdf.OooO0oo(JSONObject,Z)V` | 解析 `appMsg/getNetworkStatus` |
| `_m_j/qk2`（门面，`OooO0oO:Z` 网络在线） | `_m_j/tf4`（`OooO0oO:Z` 网络在线） | LocalServiceManager |
| `localcontrol/common/OooO0OO.OooO()` | `localcontrol/common/LocalControlCore.OoooO0()` | `isNetOnline()` |

注意 623 里也有一个 `L_m_j/qk2;`，但那是 `ColorFilter` 相关（classes12.dex），**与中枢无关**，
跨版本查类不能只按混淆名对号。

### `OooO0oO(String,Z)V`：274 code unit，assert 一次「specV2Access && online」

```
monitor-enter  ← synchronized（access flags 0x20001 DECLARED_SYNCHRONIZED）
OooO0O0 = now；若 OooO00o > 0 → log "GATEWAY_OUTPUT:time = "+(now-上次)，OooO00o = 0
OooO0Oo.clear()
devList = new JSONObject(json).optJSONObject("devList")；null 直接 return
遍历 devList.keys()：
    v4 = devList.optJSONObject(did)；null → continue
    if (v4.optBoolean("specV2Access") == false) continue        # 006c
    if (v4.optBoolean("online")        == false) continue        # 006e，默认 false
    buffer.append(did + ",")；OooO0Oo.add(did)
cb 非 null → onSuccess({"type":"did","value":"did1,did2,"})
若 OooO0Oo.size() > 0：
    OooO()      → sendBroadcast("com.xiaomi.smarthome.localcontrol.refresh_device_status")
    OooO0Oo(Z)  → callAPI("appMsg/getNetworkStatus")
log "解析本地中枢返回的数据：" + size、InjectUtils.d("Central-DevM", …)、
    "GATEWAY_OUTPUT: allDevices count= N && can be controled count = M && control dids = …"
```

「allDevices count」与「can be controled count」两个数并列打日志，**`online` 在这里的角色就是
「这台设备能不能被本地直控」的资格位**，不是用来显示在线/离线的。

### `OooO0oo(JSONObject,Z)V`：只有 `has("online")` 才写，默认 true

```
if (json == null) return
if (!json.has("online")) return
online = json.optBoolean("online", true)          # 默认 true
tf4.OooOo0o().OoooOO0(online)                     # → iput-boolean tf4.OooO0oO:Z
cb 非 null → onSuccess({"type":"net","value":online})
if (online && Z) → sendBroadcast("com.xiaomi.smarthome.localcontrol",
                                 isNetChanged=Z, online=online)
```

`tf4.OooO0oO:Z` 与 601 的 `qk2.OooO0o0:Z` 同角色：`<init>` 里 `const/4 v1,#1` 初值 true，
`sget` 单例 getter `tf4.OooOo0o()` 全包 63 处调用，读口 `tf4.OooOoO0()Z`。
**623 侧 `isNetOnline` 的唯一落点确认在 `LocalControlCore.OoooO0()Z`**（读 `tf4.OooOoO0()`），
与 601 的 `localcontrol/common/OooO0OO.OooO` 一字不差地对应。

### 调用面：`pdf` 只被 `tf4` 用，宿主其他类碰不到

二进制扫 29 个 dex，`L_m_j/pdf;` 只在 `classes29.dex` 出现；calls.tsv 里它所有入边
（`OooO0o()Z` 3 处、`OooO0o0(String)Z` 2 处、`OooO0OO()->Set` 2 处）逐条回溯，全部落在
`_m_j/tf4` 自己的门面方法里：

```
tf4.OooOo()Ljava/util/Set;      → getControlableDids()     包 pdf.OooO0OO()
tf4.Oooo0(String)Z              → 查 did 是否可本地直控       包 pdf.OooO0o0(String)
tf4.Oooo0O0(String)Z            → 同上，另有额外集合判断
tf4.OooOO0O()V / Oooo0o()V / Oooo0OO(ILCCallback;)V / Oooo0o0()Z  → 生命周期与查询门面
```

也就是说模拟设备的 did 永远不在 `OooO0Oo` 里，这整条链对它全程空转。

### 判定与结论

- **不是缺口**。`online` 在 `pdf` 里有两层用法：① devList 里筛「可本地直控」的 did；
  ② getNetworkStatus 的通道级网络开关。两者都不参与「设备显示在线/离线」。
- **跨版本一致**：501（无此链）/ 601（gy8+cy8）/ 623（pdf 合并）三版语义相同，只是 R8 的分包粒度变了。
  之前第 5 轮的 601 结论在 623 上成立，不用另加兜点。
- **方法学教训**：跨版本按混淆名对号会错（623 的 `qk2` 是 `ColorFilter`），必须靠
  「字符串 tag / 字段形状 / 调用面」三样交叉认，尤其是同一晚两版只差一个数字的包。

---

## 附五十三、`Admin$Mico.isOnline` 不是云端读：`presence` 是本类字符串枚举字段（工具口径补 ENUM_STRING）

第 7 轮收尾时，两版 `CLOUD_ONLY` 共同只剩 `Admin$Mico.isOnline`（601 23 处引用）与
601 的 `mamlwidget/OooO00o`（3 处，已判不动）。本轮把前者读透，结论是**工具误判，不是缺口**。

**类本身（601 `classes8.dex`，偏移 0x493b58）**

```
isOnline:()Z   9 code unit
  0000: const-string v0, "online"
  0002: iget-object v1, v2, Lcom/xiaomi/mico/api/model/Admin$Mico;.presence:Ljava/lang/String;
  0004: invoke-virtual {v0, v1}, Ljava/lang/String;.equalsIgnoreCase:(Ljava/lang/String;)Z
  0007: move-result v0
  0008: return v0
isOffline:()Z  同形，字面量 "offline"
```

- `presence` 是全包**唯一**被写一次、读两处的字段：写点在 `expectOnlineAfterBind:()V`
  （9 code unit）：`iget-boolean v0, v1, Admin$Mico;.current:Z` → `if-eqz v0, 0008`（current 为真就什么都不干）
  → 只有 `current == false` 时 `const-string v0, "online"` + `iput-object ... presence`。
  也就是「刚绑定完、还没拿到真实状态」时的乐观置位。
- `Admin$Mico.<init>:()V` 全包只有一个调用点，在 `com/xiaomi/mico/application/MicoManager.<clinit>`，
  即 Mico 侧的默认/原型实例，不来自设备列表。
- 读到 `presence` 的地方只有三处：上面两个 getter + `MicoBridge.getCurrentMicoDeviceInfo` 直接 `iget-object`。

**谁在调（修正后的偏移正则扫全包，30 个调用点）**

| dex | 调用点数 | 宿主 |
|---|---|---|
| classes8 | 22 | `mico/main/MicoItemViewHolder.bindView`、`mico/main/MicoHeaderViewHolder.bindView`、`MicoManager.{updateQueryDeviceId,getMicoOnlineList,autoSelectMico}`、`ApiHelper.{assignStereoDeviceData,assignPairedGroupData,assignMultiDeviceData,assignLanGroupData}`、`ApiHelper$82.lambda$onSuccess$0`、`ThirdPartyResponse$UpdateData.{needForceUpgrade,hasUpgrade}`、`UpdatePresenter.startCheck`、`UpdatePresenter$UpdateInfo.getOnlineStatus`、`UpdateAssistantActivity.checkConflict`、`StereoChannelSettingActivity$2.onSuccess`、`PlayerActivityV2.handlePlayStatus`、`MicoBridge.getCurrentMicoDeviceInfo` |
| classes12 | 8 | `MicoMainFragment.{setDeviceOnlineStatus,updateCurrentMicoInfo,checkOffline}` |
| classes7 / classes11 | 0 | — |

**全部落在 `com/xiaomi/mico/**`（小爱音箱的嵌入式页），没有一处是 `com/xiaomi/smarthome/**` 主壳**。
模拟设备是 `Device`/`DeviceBeanFactory` 造出来的 smarthome 设备，不会被 Mico 的 `Admin$Mico`
表达，因此这条链碰不到模拟设备，**不需要兜**。

**口径问题（本轮修的）**：`STRING_CMP`（`"online"` + `String.equalsIgnoreCase`）原来一律升 `CLOUD`。
但这条分支的语义是「读一个字符串形态的在线态」，这里面有两种东西被混在一起：
本类声明的字符串枚举字段（模型内部状态），和真从云端对象里取出来的字段。本轮加 `ENUM_STRING`：
窗口里有 `String.equals*`，且另一边是 `iget-object` 读**本类自己声明**的 `Ljava/lang/String;` 字段
→ 记 `ENUM_STRING`；跨类比较（`"online".equals(info.presence)` 这种）仍留在 `CLOUD`，防误伤。

**改后数字（两版同跑，除下列项外全部不动）**

| 指标 | 601 | 623 |
|---|---|---|
| CLOUD | 10 → **9** | 9 → **8** |
| CLOUD_ONLY | 7 → **6** | 5 → **4** |
| ENUM_STRING（新） | — → **1**（`Admin$Mico`） | — → **1**（同一个类） |
| 有在线态读法的类 | 361 | 365 |
| FIELD 系 / PROP / ENTITY / KEY_ONLY / INTENT | 214 / 115 / 42 / 31 / 5 | 217 / 120 / 42 / 29 / 4 |

只有 `Admin$Mico` 一个类换桶，再无连带变化 —— 说明新增限制条件足够紧。

**两版 `CLOUD_ONLY` 现状**

- 601（6）：`_m_j/cy8`（结案）、`_m_j/gy8`（结案）、`MiJiaFusionDeviceRender`（零入边，结案）、
  `BaseControlCardItem`（结案）、`mainpage/env/OooO00o`（结案）、`mamlwidget/OooO00o`（已判不动）。
- 623（4）：`_m_j/pdf`（结案）、`MiJiaFusionDeviceRender`（零入边）、`BaseControlCardItem`（结案）、
  `HomeEnvChartDataManager$Companion`（与 601 同链）。

即：**每一处 CLOUD_ONLY 都有结论了**，没有剩下「不知道是什么」的。

---

## 附五十四、桌面小组件的 `isOnline` 是**写侧**：输入就是 `Device.isOnline` 字段（`mamlwidget/OooO00o` = `TinyMamlUiDataManagerImpl`）

601 的 `CLOUD_ONLY` 最后一个「已判不动」的类 `com/xiaomi/smarthome/mamlwidget/OooO00o`
（`classes11.dex`）本轮读透了。它真名是 **`TinyMamlUiDataManagerImpl`**（同一类里有
`new-instance ... TinyMamlUiDataManagerImpl$3` 且 `$3` 的 `<init>` 收外部实例，Kotlin 内部类自证），
是桌面 MAML 小组件的数据管理器。结论：它**不读云端在线态，只是在写组件的本地缓存**。

**一、`OooOoo(String did, boolean online)`（PUBLIC STATIC，112 code unit，偏移 0x59a304）**

```
0002: MMKV.allKeys()                          → null/空 直接 return
001b: OooOo00(key) : TinyMamlEntity            遍历每个 key 反序列化
0021: iget-object entity.OooOoOO (String)      // 实体里存的 did
0023: TextUtils.equals(entityDid, did)         // 只处理 did 匹配的那一条
0029: entity.OooO00o() : JSONObject
002d: optJSONObject("deviceStat")              // 没有就跳过
0035: const-string "isOnline"
0037: optBoolean("isOnline") → v7              // 只为「和入参比一下」
003b: if-eq (入参 online, v7) → 相同就跳过       // 幂等短路，不是判在线
003d: put("isOnline", online)                  // 写进去
0040: InjectUtils.d("TinyMamlUi", "updateWidgetDeviceOnlineStatus did:"+did+"---newOnlineStatus:"+online)
005e: json.toString() → iput entity.OooOoO0     // 更新实体里的 JSON 串
0066: OooOo0o(key, entity)                     // 写回 MMKV（DECLARED_SYNCHRONIZED，did 空则直接 return）
0069: OooOoO(did)                              // 发广播 action.tiny.generator.device.info.change + extra "did"
```

也就是说：`optBoolean("isOnline")` 只是「值没变就不写」的短路，`put` 才是主要动作。
工具按「字面量附近有 `JSONObject.opt*`」把它算成 `CLOUD`，其实它是**写侧**。

**二、入参 `online` 的来源（唯一入边）**

`calls.tsv` 显示 `OooOoo:(Ljava/lang/String;Z)V` 只有 1 条入边，落在 `_m_j/q3g.run()V`
（R8 合并后的合成 lambda，`packed-switch` 派发几十个 case，`OooOo:I` 是 case 号）：

```
06a9: 循环 ArrayList<Device>（j8a.OoooOoo(Collection) 取 size）
06ba: check-cast Device
06c6: iget-object  v4, Device;.did
06c8: did.startsWith("blt.")  → 命中则跳过
06d2: did.startsWith("miwifi.") → 命中则跳过
06da: iget-object  v4, Device;.did
06dc: iget-boolean v5, Device;.isOnline:Z        ← 就是这里
06de: invoke-static {v4, v5}, mamlwidget/OooO00o;.OooOoo:(Ljava/lang/String;Z)V
```

**入参直接是 `Device.isOnline` 字段**（不是 `isOnline()`、不是云端 JSON），路由器 did（`blt.` / `miwifi.`）跳过。
我们 `DeviceBeanFactory` 填的就是这个字段，所以这条链**天然被覆盖**，不需要额外兜点。

**三、和附四十七 的关系**

附四十七 是从**读侧**倒推的：`WidgetDeviceEntity.isOnline` ← `MiuiDeviceCacheManager.convertDeviceModel`
← `isWidgetDeviceOnline(Device)` ← `Device.isOnlineAdvance()` ← 同一个字段。
本轮补上**写侧**的正向证据：组件缓存里的 `deviceStat.isOnline` 也是从 `Device.isOnline` 灌进去的。
两头都指向同一个字段，`mamlwidget/OooO00o` 从 `CLOUD_ONLY` 的「待判」变成「已结案：不是来源」。

**四、留给工具的一个口径候选（本轮未改）**

`CLOUD` 判据目前只看「窗口里有 `JSONObject.opt/get/has`」，区分不了「读来显示」和「读来比值再写」。
可加 `JSON_WRITE`：窗口里同一字面量寄存器还出现在 `JSONObject.put(Ljava/lang/String;Z)` 里 → 写出，不算云端读。
本轮只记档：改口径会让 601 的 `CLOUD_ONLY` 6→5，但 `mamlwidget` 这条已经有人工结论，
先不动分类，避免和附五十三 的口径变更叠在同一晚互相干扰。

---

## 附五十五、工具口径补 `JSON_WRITE`：同一个 key「读来判等再写回」是写侧，不是云端来源（601 CLOUD_ONLY 6→5）

附五十四 留了个口径候选：`CLOUD` 只看「字面量附近有 `JSONObject.opt/get/has`」，分不清
「读来显示」和「读来比值再写回」。本轮实现并两版验证。

**一、判据（三条同时成立才算，少一条不判）**

在一个方法体内，同一个 key 寄存器：

1. 被 `JSONObject.opt*/get*/has*` 读过（字面量后 4 条指令内，且寄存器列表含该 key 寄存器）；
2. 读出来的值紧接着（后 3 条指令内）被 `if-eq` / `if-ne` 消费 —— **只用来比一下**；
3. 同一个 key 寄存器随后（后 5 条指令内）出现在 `JSONObject.put(...)` 里写回。

三条齐 = 「值没变就不写」的幂等短路，归 `JSON_WRITE`，不计入 `CLOUD`。
第 2 条是关键：显示代码不会把 `optBoolean` 的结果喂给条件分支，只有幂等短路会。

**二、字节码证据（两版同形，跨版本互证）**

601 `com/xiaomi/smarthome/mamlwidget/OooO00o.OooOoo(String,Z)V`（classes11，偏移 0x59a304）：

```
0035: const-string v6, "isOnline"
0037: invoke-virtual {v5, v6}, JSONObject.optBoolean:(Ljava/lang/String;)Z
003a: move-result v7
003b: if-eq v9, v7, 006c        ← v9 是入参 online（registers 10 / ins 2 → p1=v9）
003d: invoke-virtual {v5, v6, v9}, JSONObject.put:(Ljava/lang/String;Z)   ← 写回入参
```

623 同类未混淆 `com/xiaomi/smarthome/mamlwidget/TinyMamlUiDataManagerImpl.OooO0o0(String,Z)V`
（classes30）指令序列逐条对应：`0036 const-string v6,"isOnline"` → `0038 optBoolean(v5,v6)`
→ `003b move-result v7` → `003c if-eq v10, v7` → `003e put(v5,v6,v10)`。
连寄存器号都只差一个 —— 同一份源码、同一支 R8 产物形状。

**三、影响（两版复跑，其余身份一个没动）**

| 项 | 601 | 623 |
|---|---|---|
| CLOUD | 9 → **8** | 8 → **7** |
| CLOUD_ONLY | 6 → **5** | 4 → **4** |
| JSON_WRITE（新增） | 1（`mamlwidget/OooO00o`） | 1（`mamlwidget/TinyMamlUiDataManagerImpl`） |
| FIELD / FIELD_GETTER / 系 | 163 / 65 / 214 | 169 / 64 / 217 |
| PROP（锚点 / 仓库） | 115（17 / 109） | 120（16 / 114） |
| ENTITY / INTENT / ENUM | 42 / 5 / 1 | 42 / 4 / 1 |

623 的 `TinyMamlUiDataManagerImpl` 之前是「字段与云端都读」（FIELD `OoooOO0` + CLOUD `OooO0o0`），
本来就不在 CLOUD_ONLY 里；本轮它换到 JSON_WRITE 后两版集合形状才对齐
（601 是 R8 把类改名成 `OooO00o`、方法名 `OooOoo`，623 保留真名）。

**四、同批修掉一个静默漏判：`const-string/jumbo`**

`JSON_KEY_CANDIDATE` 原来只认 `const-string`，字符串索引 > 65535 时 dexdump 输出的是
`const-string/jumbo v6, "isOnline"`，整行被跳过。补上后 **601 无变化**，
**623 多出 3 个类**（全在 `com/xiaomi/ai/android/{core,track}`：`onSetTrackData` / `createTrackData` /
`a`，是把 `online` 当埋点属性名，落 `KEY_ONLY`，不进缺口名单）—— 所以两版安全。
623 的 KEY_ONLY 因此 29→32、类数 365→368。

**五、CLOUD_ONLY 现状（本口径下）**

- 601（5）：`_m_j/cy8`、`_m_j/gy8`（本地中枢直控通道，附五十）、`MiJiaFusionDeviceRender`（零入边，附四十八）、
  `BaseControlCardItem`（卡片 item 的 `commonInfo.isOnline`，附四十九）、`mainpage/env/OooO00o`（云端环境测量，附五十一）
  —— 五处全部有结论。
- 623（4）：`_m_j/pdf`（附五十二）、`MiJiaFusionDeviceRender`、`BaseControlCardItem`、
  `HomeEnvChartDataManager$Companion` —— 同样全部有结论。

两版 CLOUD_ONLY 至此没有「待判」项，剩下的都是已定性的「不是缺口」或「已覆盖 / 记档未动手」。

---

## 附五十六、`commonInfo` 缺失时宿主换的是**另一条渲染路线**（`rebuildTinyFromCacheOnConfigChanged` 里的分流）

附四十九 留了个「`FORCE_JSON_ONLINE` 在 `common == null` 时 continue，算不算漏」的问题。本轮把
`com/xiaomi/smarthome/fusion/MiJiaControlViewHostService.OooOo0()V`（`classes11.dex`，PUBLIC FINAL，
235 code unit，`ins=1` 即无参）读透了 —— 它是 **`rebuildTinyFromCacheOnConfigChanged`**
（方法尾部的失败日志串 `"rebuildTinyFromCacheOnConfigChanged failed, fallback cardId="` 自证）。

**一、分流点（`json` 取自本地 tiny 卡片缓存）**

```
0005: iget-object v10, this, MiJiaControlViewHostService;.Oooo00o:DeviceInfo
0007: if-nez v10, 000a            // DeviceInfo 为 null 直接 return
0055: OooO0oO(json) : JSONArray   → v18   // titleAndChild
0059: json.optJSONObject("topComponent") → v16
005f: json.optJSONObject("commonInfo")   → v17
0086: if-nez v17, 009c            // ←←← 分流就在这里
```

- **路径 A（`commonInfo` 非空，0098 起）**：`008d OooO0o0(DeviceInfo, json, Device, cardId, 副标题布尔)`
  → `0006 OooO0OO(DeviceInfo, JSONObject, I, Z, Z) : View` 建卡 → `checkViewReady`。
  这正是 v631 的两个挂点（`(DeviceInfo,View)V` 直挡 / `(DeviceInfo,IZZ)V` 建卡改参）和
  `FORCE_JSON_ONLINE` 覆盖的那条；也说明 hook 在这个入口一定拿得到带 `commonInfo` 的 JSON。
- **路径 B（`commonInfo` 为空，009c 起）**：`00a6 createCardRootFromJson$default(...)` 建壳，
  `00b7 MiJiaFusionDeviceRender.renderCardFromJson(View, int, Device, JSONObject, JSONObject, JSONArray, Resources)`
  渲染 —— 换成了**旧 schema 的扁平三块**：`topComponent` / `commonInfoData` / `titleAndChild`。
  旁证：另一处调用点 `MiJiaControlViewHostService$createCardDevice$2$2$1$1$1$onCreate$1` 的 `resume` 里，
  同一签名的实参就是捕获字段 `$topComponent`、`$commonInfoData`、`$titleAndChild`（`iget-object` 三连），
  与 `renderCardFromJson` 的两个 JSONObject 形参一一对号。

**二、旧 schema 的在线态从哪来**

`MiJiaFusionDeviceRender.getOnline(JSONObject)Z`（12 code unit，偏移 4c0170）：

```
0000: const-string v0, "commonInfoData"
0002: v48.OooOo0(json, v0)        // checkNotNull 风格的入参断言
0005: const-string v0, "isOnline"
0007: invoke-virtual {v2, v0}, Lorg/json/JSONObject;.optBoolean:(Ljava/lang/String;)Z
```

即 `commonInfoData.isOnline`。这与 `BaseControlCardItem.OooOO0O()Z` 的**第二 fallback** 是同一份数据，
也和 `renderCardFromJson` 头部对 `commonInfoData` 入参做的非空断言一致 —— 旧路线里它是**必填**的。

**三、结论：`common == null → continue` 不是漏判，补法也不是造 `commonInfo`**

`commonInfo` 缺失在宿主自己眼里 = **这份 JSON 是旧 schema，要走 `renderCardFromJson`**。
所以：

- 若真要兜旧 schema，正确位置是 **`commonInfo == null` 时去改顶层 `commonInfoData.isOnline`**
  （`FORCE_JSON_ONLINE` 的同一段循环里加一个分支即可）；
- **不能**反过来给 JSON 造一个 `commonInfo` —— 宿主 `0086` 一旦看到非空就会从路径 B 切到路径 A，
  等于把渲染器换成卡片 item 那条，风险远大于收益。

**四、悬案状态：仍是「静态可补、无线索」**

v631 用户实测「副标题正常」**不能**证明模拟设备卡片 JSON 里有 `commonInfo` ——
副标题纯函数判的是 `!Objects.equals(online, FALSE)`，`commonInfo` 缺失时取到 `null` 同样不拼
「设备离线」，所以「文字正常 + 按钮/滑块灰」这个组合在旧 schema 下依然成立。
要不要补这条 fallback，取决于真机是否复现「文字正常、控件灰」，本轮只钉结论不动 Java。

**五、入边数字（601 classes11）**

- `OooOo0()V` 全包 **1** 条入边（配置变更时重建缓存卡片的那次）；
- `OooO0o0(DeviceInfo,JSONObject,Device,IZ)` 2 处调用（`OooOo0` 路径 A + 其 `$default` 合成）；
- `MiJiaFusionDeviceRender.renderCardFromJson(...)` 全包 **3** 处调用（`OooOo0` 路径 B、
  `createCardDevice$...onCreate$1.invokeSuspend`、另一处协程续体）。

---

## 附五十七、「`commonInfo` 缺失就换渲染路线」不止配置变更一处：主建卡路径同样分流，且 `tinyJsonMode` 两版都有 true 写点

附五十六 是在 `OooOo0()`（配置变更时按缓存重建）里看到 `commonInfo` 分流的。本轮把
`setLastTinyJson` / `tinyJsonMode` 这条缓存链的**写点全找齐**，结论有两点：分流不止一处；这条链也不是死代码。

### 一、主建卡路径（协程续体）里有一模一样的分流

`com/xiaomi/smarthome/fusion/MiJiaControlViewHostService$createCardDevice$2$2$1$1$1$onCreate$1`
`.invokeSuspend(Ljava/lang/Object;)Ljava/lang/Object;`（classes11，173 code unit）：

```
002e: iget-object v1, v0, ...;.this$0
0030: iget-object v3, v0, ...;.$result:Lorg/json/JSONObject;
0032: invoke-static {v1, v3}, MiJiaControlViewHostService;.access$setLastTinyJson$p:(...;Lorg/json/JSONObject;)V
0035: iget-object v1, v0, ...;.$commonInfoData:Lorg/json/JSONObject;
0037: if-nez v1, 0056
```

- **`$commonInfoData` 非空**（0039–0045）：`access$createEmptyViewFromJsom(this, control, result, device, cardId, supportRemoteControlFromJson)`
  → `checkViewReady` → 回调，即「有 commonInfo 就用空壳 + 后续 updateUi 填」。
- **`$commonInfoData` 为空**（0056–0085）：`createCardRootFromJson$default(...)`
  → `renderCardFromJson(view, cardId, device, $topComponent, $commonInfoData, $titleAndChild, res)`。

也就是附五十六 里那条「旧扁平 schema」路线，**在主建卡这一步就已经走过了**，不是只有配置变更重建才走。
顺带确认：`setLastTinyJson` 存进去的 `$result` 就是建卡入口收到的那份卡片 JSON 本体，不是另拼的。

### 二、`tinyJsonMode` 两版都能置 true（附五十六 的分流在运行期可达）

601 的 `tinyJsonMode` 字段（`MiJiaControlViewHostService.Ooooo00:Z`，field@53e3）在 classes11 全 dex 引用共 8 处：合成 getter/setter 各 1、`OooOo0` 读 1、`onDestroy` 读+写各 1、`_m_j/p1a.onChanged` 写 1，另有两处读在 `_m_j/m0a.run`（0488）与 `_m_j/r1a.invoke`（002b）——都是协程/回调续体里读一下做日志或分支，不写。
其中**唯一的 true 写点**在 `_m_j/p1a.onChanged(Ljava/lang/Object;)V`（packed-switch 分发，第二个 case 就是
`MiJiaControlViewHostService` 那条）：

```
prologue 0002: const/4 v1, #1            // v1 = true，0x45–0xd5 之间没有对 v1 的写
00d5: iput-boolean v1, v5, MiJiaControlViewHostService;.Ooooo00:Z
00d7: const-string v1, "createView From Tiny Json start cardId="
```

623 同形，只是类/方法名换了：`MiJiaControlViewHostService.OoooO0`（classes21）里

```
007a: const/4 v0, #1
007c: iput-boolean v0, v1, MiJiaControlViewHostService;.o0Oo0O00:Z
007e: const-string v0, "createView From Tiny Json start0"
```

清除点两版一致：`onDestroy`、`onCreateViewByDeviceInfo`、`onRemoteCardHidden` 各置 false（并顺手把 JSON 置 null）。
→ 附五十六 的 A/B 两路在两版运行期都**可达**，不是死代码；`OooOo0()` 里 `commonInfo` 为空时改走旧 schema 是真实会发生的分支。

### 三、对修复点的意义（重要）

既然「`commonInfo` 缺失 → 旧扁平 schema」在**主建卡**（`onCreate$1`）和**配置变更重建**（`OooOo0`）两处都分流，
那么补兜底就只能放在**更上游的一次性入口**——也就是 `FORCE_JSON_ONLINE` 所在的那个 JSON 建卡入口；
只改 `OooOo0` 会漏掉主建卡这一半。反过来说，只要入口处把 JSON 补好，两处分流会同时吃到。

### 四、本轮没读完的（留给下轮）

`commonInfo` 为空时，传给旧渲染器的 `commonInfoData` 形参就是捕获的 `$commonInfoData`（同一个 null）。
601 的 `MiJiaFusionDeviceRender` 里**没有**叫 `renderCardFromJson` 的方法（该名是 623 的叫法），
601 对应的混淆名本轮没定位到，所以「旧渲染器内部到底怎么处理 null 的 commonInfoData、在线态是否还有别的兜底」
仍无字节码结论 —— 下轮从 `MiJiaFusionDeviceRender` 的方法表按「7 个形参、View/int/Device/JSONObject/JSONObject/JSONArray/Resources」
的形状找入口再读。

---

## 附五十八、601 的旧渲染入口 `renderCardFromJson` 其实就在原地；它自己不读在线态，且要求 `commonInfo` 非空

第 12 轮留了个悬案：「601 的 `MiJiaFusionDeviceRender` 里好像没有 `renderCardFromJson`，那 623 的名字对不上」。
本轮按「7 形参」去 `index.tsv` 里查，**一条就命中**：

```
Lcom/xiaomi/smarthome/fusion/card/MiJiaFusionDeviceRender;
  renderCardFromJson  (Landroid/view/View;ILcom/xiaomi/smarthome/device/Device;
                       Lorg/json/JSONObject;Lorg/json/JSONObject;Lorg/json/JSONArray;
                       Landroid/content/res/Resources;)V   classes11.dex
```

第 12 轮之所以没找到，是当时按「方法名不在该类」下了结论，属于**查询问题不是数据问题**。该方法是
`PUBLIC FINAL`、`registers=27 / ins=8 / outs=10`、302 code unit，两处入边都在
`MiJiaControlViewHostService`：主建卡续体 `onCreate$1` 的 `0085`、配置变更重建 `OooOo0` 的 `00b7`。

### 一、它自己不读在线态

方法体里从头到尾没有 `isOnline` 字面量，也没有碰 `Device.isOnline`，只做三件事：

- `0011` 起是 `checkNotNullParameter` 五连（`rootView` / `device` / `commonInfoData` / `titleAndChild` / `resources`），
  然后打日志 `renderCardFromJson cardId=… model=… rows=…`（tag `FusionDeviceRender`）；
- `getLayoutData(titleAndChild)` 拆行 → 逐行 `buildLine(行号, valueList, 行类型表, 卡类型, 行 JSON, 组件 JSON, 两个 LinearLayout, resources)`；
- 收尾对每个 item 调 `attachItemSideEffects(item, device, cardId)`——里面只有埋点
  （`item_type`/`item_name`/`switch_multi_state`/`item_position`/`expose`，走 `getTrack().OooO0Oo(...)`）和
  `item.OooOOoo()`（也就是附四十九 说的那个「离线时配色/使能/`--`」统一刷新入口）。

也就是说旧线的在线态仍旧只在 **item 层**读：`BaseControlCardItem.OooOO0O()` → `commonInfo.isOnline`，
fallback `commonInfoData.isOnline`。同类的 `MiJiaFusionDeviceRender.getOnline(JSONObject)`
（`commonInfoData.optBoolean("isOnline")`，12 code unit）**依旧零入边**，是死方法。

### 二、旧线不需要新增兜底（`FORCE_JSON_ONLINE` 已经盖住）

item 层读的两个键，`FORCE_JSON_ONLINE` 改的正是 `commonInfo.isOnline`；
fallback 那半边只在 `commonInfo` 缺失时才会被读到——而下面这条证据说明那种情形根本渲染不出来。

### 三、关键新证据：`commonInfo` 缺失时旧线会在入口 NPE，不可能「渲染成旧 schema」

`renderCardFromJson` 的 prologue 对第 5 个形参做了 `checkNotNullParameter`：

```
0016: const-string v1, "commonInfoData"      // 形参名（= 调用方说的 commonInfo）
0018: move-object/from16 v15, v24
001a: invoke-static {v15, v1}, L_m_j/v48;.OooOo0:(Ljava/lang/Object;Ljava/lang/String;)V
```

`_m_j/v48` 就是被 R8 改名的 `kotlin.jvm.internal.Intrinsics`——同一个类里同时存在
`OooOo0(Object,String)V` 与 `OooOo00(Object,String)V` 两个同签名方法，正是
`checkNotNullParameter` 与 `checkNotNullExpressionValue` 这对。

而两处调用点传进去的第 5 实参，都是 `json.optJSONObject("commonInfo")`：

- 主建卡：`MiJiaControlViewHostService.createCardDevice` 里边先
  `access$getCommonInfoData(this, result)`（体内就一句 `result.optJSONObject("commonInfo")`），
  拿到 `v9` 之后还专门打了 `" commonInfoNull="` 日志，说明**源码层面认为它可能是 null**；
  然后 `move-object v6, v9` 塞进续体构造，续体里 `0035 iget $commonInfoData`、`0074` 原样当第 5 实参传给 `renderCardFromJson`。
- 配置变更重建：`OooOo0` 里 `005f optJSONObject("commonInfo")`，`00b7` 同样原样传入。

结论：**只要 `commonInfo` 为 null，`renderCardFromJson` 在第 0 条指令就会抛 NPE，根本走不到
`attachItemSideEffects`。** 所以：

1. 附五十六 / 五十七 说的「`commonInfo` 缺失 → 换旧扁平 schema 渲染」在字节码层面是**不成立的**——
   那条分支的落地动作会先崩，真正能渲染出卡片的只有 `commonInfo` 非空这一路；
2. 因此 `FORCE_JSON_ONLINE` 里 `common == null → continue` **不是缺口、也不是漏判，是无需处理**
   （宿主自己都渲染不了），不必补旧 schema fallback；
3. 「造一个 `commonInfo`」这个方向更该继续否决：造了会把宿主从「旧线」推到
   `createEmptyViewFromJsom` 新线，等于换渲染器；而且现在知道旧线本来就跑不通，造对象的收益是负的。
4. 遗留可写的疑问（不影响上面三条）：`$commonInfoData` 字段是可空的、被塞进声明非空的形参，
   这在 Kotlin 里本该编译不过——推测 `access$getCommonInfoData` 作为 Java 风格 synthetic 返回的是平台类型，
   让编译器放行了。若真机上偶尔见到融合卡片「一点开就崩」，第一个怀疑点就是这里。

> 修正（见附五十九）：本节「入边 2 处」是漏数，实际 **3 处**；第三处 `updateCardFromJson` 自己判空并补了个空
> `JSONObject`，所以「旧扁平 schema 路线跑不通」只对**首次建卡**那两条路成立，增量更新兜底是安全的。

## 附五十九、`renderCardFromJson` 的入边其实是 3 处：第三方是增量更新兜底、且它自己判空补空对象（附五十八 结论收窄）

起因是一次工具口径事故：`index.tsv` 里 `renderCardFromJson` 那行的第 2 列是 `0`，前几轮一直把这个 `0`
读成「入边数」，于是每次都说它「零入边」。本轮拿 `calls.tsv` 交叉核对，两版都记 **3** 次调用，对不上。

### 一、先纠正口径：`index.tsv` 第 2 列是 static 标志位，不是入边数

`mijia_dex_index.py` 写出的五列是 **类描述符 / static(1/0) / 方法名 / 描述符 / dex 文件名**。第 2 列来自
`access & ACC_STATIC`，`mijia_offline_audit.py` 的 `load_index()` 也是把它当 `access` 用（形状判定时看静态/实例）。

三条反证：

| 反证 | 实据 |
|---|---|
| 该列只有两个取值 | 601 全库 546,100 个方法里：`0` 434,314 个、`1` 111,786 个 —— 不可能是计数 |
| 实例方法正常也是 0 | `Device.isOnline()Z` 该列 `0`（实例方法），但 `calls.tsv` 里被调用 **67** 次 |
| 同列是 0 却有 3 次调用 | `MiJiaFusionDeviceRender.renderCardFromJson` 两版都是 `0` / 3 次 |

所以「有没有人调用 / 是不是死方法」**只能读 `calls.tsv`**（`mijia_callgraph.py` 产出，格式 `次数\t签名`）。
以前用第 2 列下过的「零入边」结论要逐个回 `calls.tsv` 复核 —— 已复核的两条都还站得住：
`MiJiaFusionDeviceRender.getOnline(JSONObject)Z` 在 601/623 的 `calls.tsv` 里都是 0（真死方法）。

### 二、3 处入边分别是谁

| 版本 | offset | 所在方法 | 备注 |
|---|---|---|---|
| 601 | `@0085` | `MiJiaControlViewHostService$createCardDevice$2$2$1$1$1$onCreate$1.invokeSuspend` | 主建卡协程，附五十七 那个 |
| 601 | `@00b7` | `MiJiaControlViewHostService.OooOo0()V`（`rebuildTinyFromCacheOnConfigChanged`） | 附五十六 那个 |
| 601 | `@00c4` | `MiJiaFusionDeviceRender.updateCardFromJson(JSONObject,JSONObject,JSONArray)V` | **本轮新增，之前漏掉** |
| 623 | `@0082` | 同名续体 `invokeSuspend` | 同形 |
| 623 | `@00a5` | `MiJiaControlViewHostService.o0ooOOo(DeviceInfo,int,_m_j/ewa)Z` | 同形 |
| 623 | `@00b3` | `MiJiaFusionDeviceRender.updateCardFromJson` | 同形 |

第三处属于**增量更新的整卡重建兜底**。`updateCardFromJson` 的流程（两版同形）：
`getLayoutData(titleAndChild)` → `computeRowComponentNames` → `isTopButtonRow` → `diffRows(旧 fusionLayoutItem, 新 layoutData, …)`
→ `applyOps(ops, rootView, cardId, device, topComponent, commonInfo, titleAndChild, layoutData, resources)`；
`applyOps` 抛异常时打 `updateCardFromJson diff failed, fallback to full rebuild`，再退回 `renderCardFromJson` 整卡重建。

### 三、关键：这条路自己判空，不踩非空形参

形参序是 `#4 topComponent` / `#5 commonInfoData` / `#6 titleAndChild`，只有 `#6` 做
`checkNotNullParameter`（两版都在 `0008`，用的是 `"titleAndChild"` 这个名字）。`#5` 是可空入参：

```
601 005b if-nez v25, 0065   →  005d new-instance JSONObject / 0062 move-object/from16 v16, v2
                             →  0065 move-object/from16 v16, v25（非空就直接用）
    0090/0095 → applyOps(…, v16, …)     00bf/00c4 → renderCardFromJson(…, v6=v16, …)
623 0045 if-nez v22, 004f   →  0047 new-instance JSONObject / 004c move-object/from16 v16, v1
    007b/0088 → applyOps(…, v16, …)     00ad/00b3 → renderCardFromJson(…, v6=v16, …)
```

也就是 `commonInfo` 为 null 时会**新造一个空 `JSONObject` 顶上去**，第 5 实参永远非空。

于是附五十八 那句「旧扁平 schema 渲染跑不通」需要收窄：**只对两条首次建卡路径成立**
（`onCreate$1` 与 `OooOo0`／`o0ooOOo` 都是把裸 `optJSONObject("commonInfo")` 直接塞进第 5 形参），
**增量更新兜底这条路是安全的**。对修复点的意义不变：`FORCE_JSON_ONLINE` 里 `common == null → continue`
仍然不是缺口，造 `commonInfo` 仍然收益为负。

### 四、623 侧跨版本互证（接手第 13 轮的遗留问题）

- `renderCardFromJson` 的 prologue 与 601 逐条同形：`rootView`/`device`/`commonInfoData`/`titleAndChild`/`resources`
  五连 `checkNotNullParameter`，第 5 形参名 `commonInfoData`（`const-string "commonInfoData"` string@2fe3 +
  `invoke-static {v14,v1}, L_m_j/n1e;.OooOOOo:(Ljava/lang/Object;Ljava/lang/String;)V`，`_m_j/n1e` = 623 的 `Intrinsics`）。
- `o0ooOOo` 旧线：`004a optJSONObject("commonInfo")` → `004d move-result-object v16` → `0068 if-nez v16, 007f`
  → `009f move-object/from16 v6, v16` 直接当第 5 实参。→ 附五十八 的 NPE 判定在 623 上成立，不是 601 独有。
- **623 独有的一道门**：分流之前先查 did 前缀 —— `0015 DeviceInfo.getId()` → `001d
  _m_j/ras.oOO00O(String,String,Z,I,Object)Z`（实参 `"d:"`）→ `0021 if-nez v2, 0024`，不满足直接 `return 0`。
  即 623 只在 did 以 `d:` 开头时才做这次缓存重建。模拟设备的 did 正是 `d:` 前缀，所以这条 NPE 风险
  **对模拟设备在 623 上同样活着**，不能按「分支不可达」放过。

### 五、顺带记一笔（无缺口）

623 的新建卡包装 `MiJiaControlViewHostService.Ooooo0o(DeviceInfo,JSONObject,Device,IZ)View`（= `createEmptyViewFromJsom`）
内部先 `0006` 调 `OoooOOo(DeviceInfo,JSONObject,IZZ)View`（模块挂的 JSON 建卡入口）拿到壳，再
`003e Device.isOnline()Z` 决定角标：离线盖 `grid_offline_unable`、在线但设了 PIN 盖 `grid_lock_unable`。
走的是 `Device` 字段，属 FIELD 系，已由字段填充覆盖 —— 这是「占位壳自带离线角标」的第三个读点，不是新缺口。

## 附六十、623 那道 `"d:"` 门就是 `startsWith(…, ignoreCase=false)`：`_m_j/ras.oOO00O` 是 Kotlin `$default` 桥，判的是 `getId()` 不是裸 did

附五十九 留了个尾巴：「623 `_m_j/ras.oOO00O(String,String,Z,I,Object)Z` 是不是 `startsWith$default`，两版对应关系未核」。
本轮把它读穿，顺带把一个**很容易反推成相反结论**的陷阱钉住。

### 一、身份：`startsWith` 的 `$default` 桥，不是别的

`_m_j/ras.oOO00O(String,String,Z,I,Object)Z`，classes57.dex，偏移 `0x21ac28`，PUBLIC STATIC SYNTHETIC，
`registers=5 / ins=5 / outs=3`，**10 条 code unit**：

```
21ac38: dd03 0302   |0000: and-int/lit8 v3, v3, #int 2      ← $mask & 2
21ac3c: 3803 0300   |0002: if-eqz v3, 0005                 ← mask 位没置就保留实参
21ac40: 1202        |0004: const/4 v2, #int 0              ← 置了就强制 ignoreCase=false
21ac42: 7130 f428 1002 |0005: invoke-static {v0, v1, v2}, L_m_j/ras;.o00O00:(Ljava/lang/String;Ljava/lang/String;Z)Z
21ac4a: 0f00        |0009: return v0
```

`$mask & 2` 对应第 3 个形参（`ignoreCase`）的默认值位 —— 这就是 Kotlin 编译 `fun startsWith(s: String, p: String, ignoreCase: Boolean = false)`
时生成的 `startsWith$default` 形状，`v4`（第 5 形参 `Ljava/lang/Object;`）只是 marker、不参与运算。

再往下 `o00O00(String,String,Z)Z`（偏移 `0x21ac70`，31 code unit）才是真实现：

```
21ac80: const-string v0, "<this>"   → 21ac84 invoke-static n1e.OooOOOo(Object,String)V   ← Intrinsics 参数名
21ac8a: const-string v0, "prefix"   → 21ac8e 同上
21ac94: 3908 0700  |000a: if-nez v8, 0011        ← ignoreCase == false 就走原生 String
21ac98: 6e20 2755 7600 |000c: invoke-virtual {v6, v7}, Ljava/lang/String;.startsWith:(Ljava/lang/String;)Z
21aca0: 0f06       |0010: return v6
      （ignoreCase == true 时）21acb4 invoke-static/range {v0,v1,v2,v3,v4,v5}, _m_j/ras;.o000oo0o:(Ljava/lang/String;ILjava/lang/String;IIZ)Z
```

所以「大小写敏感前缀判断」这一格是**直接调 JDK `String.startsWith(String)`**，不是 `org.apache.commons.lang3.StringUtils`
（后者自己带 null 容错和 `CharSequence` 重载，字节码里不会出现原生 `startsWith` 调用）。
顺带说明 `_m_j/ras` 是 623 的**通用字符串门面**、不是 DID 专用：`o000oooO`（三参 `replace$default`）144 处调用、
`o000o00`（`equals$default`）68 处、`oOO00O` 本身 317 处 —— 拿「名字短、调用多」当特异性线索会走偏。

### 二、调用点：`(getId(), "d:", false, 2, null)`

`MiJiaControlViewHostService.o0ooOOo(DeviceInfo,int,ewa)Z`（classes21，偏移 `0x125450`，201 code unit）：

```
12545c: const-string v11, "MiJiaControlViewHostService"
125460: const-string v1, "onConfigurationChanged rebuild tiny from cache cardId="   ← 自证方法身份
125464: iget-boolean v2, v9, MiJiaControlViewHostService;.o0Oo0O00:Z   → 000d if-nez → 000f return 0
125470: iget-object  v3, v9, MiJiaControlViewHostService;.o0Oo0O0:JSONObject → 0012 if-nez → 0014 return 0
12547a: 7401 2217 1300 |0015: invoke-virtual/range {v19}, Landroid…DeviceInfo;.getId:()Ljava/lang/String;
125482: const-string v4, "d:"                        |0019
125486: 1225          |001b: const/4 v5, #int 2       ← $mask = 2
125488: 1206          |001c: const/4 v6, #int 0       ← marker = null
12548a: 7156 eb0b 425c |001d: invoke-static {v2, v4, v12, v5, v6}, _m_j/ras;.oOO00O:(…)
125492: 3902 0300     |0021: if-nez v2, 0024          ← 不满足直接 return 0
```

`$mask = 2` → 上面那段 `and-int/lit8 … #2` 命中 → `ignoreCase` 被强制 `false`（同一寄存器 `v12` 既是这里的 false，
也是后面 `return 0` 的返回常量）。所以这一句就是：

```java
if (!info.getId().startsWith("d:")) return false;
```

### 三、陷阱：门判的是 `getId()`，不是裸 did —— 误读会得出相反结论

`DeviceInfo.getId()` 返回的是 **`d:<did>` 复合串**，不是裸 did。两条独立证据：

1. 本仓库 v616 的 `logic/DeviceIds.stripDidPrefix`（`ControlCenterStateHook.didOfInfo` 在用）注释写明：
   「601 的建卡字节码自己也要 `removePrefix("d:")` 才拿去 `getDeviceByDid`」，且 `c:env` 是另一类前缀；
2. 623 自己这条链：`0015 getId()` 的门之后，`002f` 把**同一个** `DeviceInfo` 交给
   `ControlDataUtils.Oooo00O(DeviceInfo)Ljava/lang/String;` 取 did，`0037` 再 `getDeviceByDid` —— 即 id 与 did 是两个不同层级的串。

而模块自造的 did 是 `9` 开头的 10 位数字（`Consts.SIM_DID_PREFIX = "9"`、`SIM_DID_LENGTH = 10`）。
于是有两种读法，结论完全相反：

| 读法 | 推论 | 对错 |
|---|---|---|
| 门判的是**裸 did** | 模拟设备 did 以 `9` 开头 → 被门挡住 → 重建路径不可达 → 附五十九 的 NPE 风险为零 | **错** |
| 门判的是 **`getId()`**（`d:` + did） | 模拟设备是 `d:9xxxxxxxxx` → 命中门 → 重建路径可达 → NPE 风险仍活着 | **对** |

所以附五十九 里「模拟设备正是 `d:`、NPE 风险对模拟设备在 623 上活着」这句话成立，但成立的理由要改：
不是「did 本身带 `d:`」，而是「`getId()` 给 did 加了类型前缀」。**下一轮别拿 `SIM_DID_PREFIX="9"` 去否它。**

### 四、顺带：历史「零入边」结论回 `calls.tsv` 复核（工具口径收尾）

附五十九 说「以前用 `index.tsv` 第 2 列下过的零入边结论要逐个复核」，本轮把能查的都查了（`/tmp/aud601|calls.tsv`、
`/tmp/aud623/calls.tsv`）：

| 被断言零入边的方法 | 601 `calls.tsv` | 623 `calls.tsv` | 结论 |
|---|---|---|---|
| `MiJiaFusionDeviceRender.getOnline(JSONObject)Z` | 不在表中（0） | 不在表中（0） | 仍成立，真死方法 |
| `computeSubtitleOutcome$control_cards_release` | 不在表中（0） | 不在表中（0） | 仍成立，v610 的「内联孤儿」判断没错 |
| `MiJiaControlViewHostService.o0000OOo`（501 侧） | 未复验（本轮没建 501 的 `calls.tsv`） | — | 该结论已在附二十六 自我推翻，不影响现行实现 |

### 五、留给下一轮的**最值得读的一处**

`ControlDataUtils.Oooo00O(DeviceInfo)Ljava/lang/String;` 到底剥不剥 `d:` —— 本轮没读它的字节码。
若它只是把 `getId()` 原样返回（或原样返回 id 而不剥前缀），那条 `getDeviceByDid("d:9xxx")` 必然查不到 →
`003b if-nez v13 → 003d return 0`，**重建路径对模拟设备静默空转**：不报错、不影响在线态，但「配置变更（旋转/深浅色）后重建融合卡片」
对模拟设备实际不生效。这是同一条链上唯一还没证伪的一环，比读别的悬案更值。

## 附六十一、601 直通、623 剥前缀：`ControlDataUtils.Oooo00O` = `getId().replaceFirst("d:", "")`，上一轮留的那条悬案闭合

附六十 末尾留下唯一没证伪的一环：623 `MiJiaControlViewHostService.o0ooOOo` 在 `0031` 把 `DeviceInfo` 交给
`ControlDataUtils.Oooo00O(DeviceInfo)String` 取 did，若它不剥 `d:` 前缀，`getDeviceByDid("d:9xxx")` 必查不到，
配置变更重建对模拟设备静默空转。本轮把它读穿：**它剥，且只剥一次前缀**。

### 1. 结论（一句话）

- `ControlDataUtils.Oooo00O(DeviceInfo)String` = `info.getId().replaceFirst("d:", "")`（`ignoreCase=false`）。
- 因此 623 `o0ooOOo` 那条链最后一跳拿到的是**裸 did**（`9xxxxxxxxx`），`getDeviceByDid` 能查到，配置变更重建对模拟设备**不空转**。
- 601 全库**没有** `com/xiaomi/smarthome/control/ControlDataUtils` 这个类（`index.tsv` 里 `control/` 下只有
  `CallerValidator`、`cache/*`、`card/*`、`ControlCenter*` 等 25 类），所以这条剥前缀逻辑是 623 独有；
  601 侧 `OooOo0` 本来就没有 `"d:"` 门（附五十六），两版不冲突。

### 2. 字节码证据（623 classes14.dex，偏移 `0x0cf690`）

`Oooo00O(DeviceInfo)String`：PUBLIC FINAL，`registers=9 / ins=2 / outs=6`，**21 条 code unit**：

```
0000 const-string v0, "control"                     // string@1bab
0002 invoke-static {v8,v0}, _m_j/n1e;.OooOOOo       // Intrinsics.checkNotNullParameter(info,"control") 风格
0005 invoke-virtual {v8}, DeviceInfo;.getId:()String
0008 move-result-object v1                          // v1 = "d:<did>"
0009 const/4 v5, #4                                 // $mask = 4
000b const-string v2, "d:"                          // string@1c25
000d const-string v3, ""                            // string@0000
000f const/4 v4, #0                                 // ignoreCase = false
0010 invoke-static/range {v1,v2,v3,v4,v5,v6}, _m_j/ras;.o0O0ooO:(String,String,String,Z,I,Object)String
0013 move-result-object v8
0014 return-object v8
```

`ras.o0O0ooO`（classes57，偏移 `0x21bab0`，PUBLIC STATIC SYNTHETIC，10 code unit）= `replaceFirst$default`：

```
0000 and-int/lit8 v4, v4, #4      // $mask bit2 = ignoreCase
0002 if-eqz v4, 0005
0004 const/4 v3, #0               // 默认 ignoreCase=false
0005 invoke-static {v0,v1,v2,v3}, _m_j/ras;.o00:(String,String,String,Z)String
```

`ras.o00`（偏移 `0x21bb28`，PUBLIC STATIC FINAL，`registers=11 / ins=4 / outs=6`，**42 code unit**）=
Kotlin `replaceFirst(oldValue,newValue,ignoreCase)`，与 stdlib 实现逐条同形：

```
0000 " <this> "      → n1e.OooOOOo  (checkNotNull)
0005 "oldValue"      → n1e.OooOOOo
000a "newValue"      → n1e.OooOOOo
000f const/4 v5,#2 ; 0010 const/4 v6,#0
0015 invoke-static/range {v1,v2,v3,v4,v5,v6}, _m_j/yas;.o00OOO:(CharSequence,String,I,Z,I,Object)I   // indexOf$default
0018 move-result v10 ; 0019 if-gez v10, 001c ; 001b goto 0029                                        // 找不到 → return this
001c invoke-virtual {v8}, String;.length:()I ; 0020 add-int/2addr v8, v10
0021 invoke-static {v7,v10,v8,v9}, _m_j/yas;.o00o0o0o:(CharSequence,I,I,CharSequence)CharSequence     // replaceRange
0025 invoke-virtual {v7}, Object;.toString:()String ; 0029 return-object
```

`_m_j/yas` = 混淆后的 `kotlin.text.StringsKt`（`o00OOO` = `indexOf$default`、`o00o0o0o` = `replaceRange`），
`_m_j/n1e` = 623 的 `kotlin.jvm.internal.Intrinsics`（附五十九 已证）。

### 3. 顺带钉住一个同名同签陷阱：`replace` 与 `replaceFirst` 的 `$default` 桥签名完全相同

`_m_j/ras` 里同时有两个 `(String,String,String,Z,I,Object)String` 的 `$default` 桥：

| 桥 | 送的实方法 | 语义 | 指令特征 |
|---|---|---|---|
| `o000oooO`（偏移 `0x21b91c`） | `ras.o000ooo0(String,String,String,Z)`，**93 code unit** | `String.replace` | `new-instance StringBuilder` + 回跳到 `indexOf` 的**循环** + `new-instance OutOfMemoryError` |
| `o0O0ooO`（偏移 `0x21bab0`） | `ras.o00(String,String,String,Z)`，**42 code unit** | `String.replaceFirst` | 单次 `indexOf` + 一次 `replaceRange`，**无循环、无 StringBuilder** |

两者的 `--json`/`index.tsv` 描述行完全一致（同签名同前缀 `o0…`），**只按签名对号会把「只替换一次」误当成「全部替换」**。
判别口径：含 `StringBuilder` + 循环 + `OutOfMemoryError` 的是 `replace`；只有 `indexOf` + `replaceRange` 的是 `replaceFirst`。
本条对结论无影响（`d:` 只出现一次），但记档防后人踩。

### 4. 副作用：`Oooo00O` 是热点方法，不是冷门工具

`calls.tsv` 记 **21 条入边**（`Lcom/xiaomi/smarthome/control/ControlDataUtils;.Oooo00O:(Lcom/miui/circulate/device/api/DeviceInfo;)Ljava/lang/String;`），
说明「DeviceInfo → 裸 did」在 623 里是被广泛复用的规范化动作，不是某个分支的私有小工具。
另有两条同族转换器在同一个类里（供对照，不涉及在线态）：

- `OooO00o(Device)String`（5 code unit）只是转发 `OooOoO0(Device)String`；
- `OooOoO0(Device)String`（21 code unit）走 `_m_j/pqk$OooO00o.OooO00o()` → `_m_j/pqk.OoooOO0(String)PluginDeviceInfo` → `PluginDeviceInfo.OooOOo0()` 取 did。

### 5. 对现行实现的影响

- 无需改 Java：上一轮担心的「623 配置变更重建对模拟设备空转」不成立。
- 若要真机验证，观察点是**旋转屏幕 / 切深浅色后融合卡片是否重建**（日志 tag `MiJiaControlViewHostService`，
  `onConfigurationChanged rebuild tiny from cache cardId=`）；这条链现在静态上通了。
- 「`d:` 前缀 ≠ 裸 did」这条仍然成立（附六十 的陷阱表不动），只是 623 在这一跳自己把前缀剥了，
  模块侧 `DeviceIds.stripDidPrefix` 面对的是**已剥过**的裸 did —— 两者不冲突，因为模块挂的是 `getDeviceByDid(String)` 本身，
  拿到什么就按什么查。附带说明：`stripDidPrefix` 对已经是裸 did 的入参是幂等的（不含 `d:` 直接原样返回）。

## 附六十二、那个 `replaceFirst` 是 `kotlin.text` 的字面版，不是 `java.lang.String.replaceFirst`（正则）；`_m_j/ras` 也不是纯字面门面

附六十一 说 `ControlDataUtils.Oooo00O` = `getId().replaceFirst("d:", "")`。同一个方法名在 Android 上有两套完全不同的语义：
`java.lang.String.replaceFirst(String regex, String replacement)` 走 **正则**，`kotlin.text.replaceFirst(oldValue, newValue, ignoreCase)`
走 **字面匹配**。本轮把这一跳钉死：**是后者**。同时钉住一个反向陷阱 —— `_m_j/ras` 里也有正则成员，不能当成「一律字面」的门面。

### 1. 字面版的证据：整条链零 `java/util/regex`

`ras.o00(String,String,String,Z)String`（classes57 `0x21bb28`，42 code unit）→ `_m_j/yas.o00OOO(CharSequence,String,I,Z,I,Object)I`
（classes57 `0x21cc2c`，16 code unit，`$mask` bit2 补 `startIndex=0`、bit4 补 `ignoreCase=false`）→ `_m_j/yas.o00OOO00(CharSequence,String,I,Z)I`
（`indexOf(CharSequence,String,startIndex,ignoreCase)`，体内 **0 处** `java/util/regex`）→ 命中后 `_m_j/yas.o00o0o0o(CharSequence,I,I,CharSequence)CharSequence`（`replaceRange`）。

若是 Java 的正则版，字节码里必然出现 `Ljava/util/regex/Pattern;.compile` + `Ljava/util/regex/Matcher;.replaceFirst`；这条链一处都没有。
`_m_j/yas` = 混淆的 `kotlin.text.StringsKt`（`indexOf$default` / `replaceRange` 两法自证），与 601 侧 `_m_j/v48`=`Intrinsics` 同类套路。

### 2. 反向陷阱：`_m_j/ras` 自己就带着正则成员

同一个类里有：

| 方法 | 签名 | 体内 |
|---|---|---|
| `o00O0OO0`（`0x21be16` 附近） | `(String,I)Ljava/util/regex/Pattern;` | `invoke-static Pattern.compile(String,I)` —— Kotlin `toRegex(option)` |
| `oo0o0O0`（`0x21bde8` 附近） | `(String,I,I,Object)Pattern` | 同上，`toRegex$default` |

所以「名字短 + 调用多 ⇒ 通用字符串字面量工具」这个直觉只对 `o00`/`o000ooo0`/`oOO00O` 这一批成立，**同一 facade 里混着字面语义与正则语义**，
要判某一个方法只能读它自己的方法体（或至少看它调的是 `yas.*` 字面系还是 `Pattern.compile`）。

### 3. 全包正则可区分性：623 只有 1 处 Java 正则版 `replaceFirst`

`grep "Ljava/lang/String;.replaceFirst:"` 在 classes57 命中 **1** 处（`0x254d38`，`invoke-virtual {v1,v7,v8}`
三参 `(String,String)String`）。签名形状不同即可分流：

- Java 正则版：`(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;`，2 个 String，receiver 是 String；
- Kotlin 字面版：实体 `(String,String,String,Z)`（4 参，第一个是 receiver 扩展）、`$default` 桥 `(String,String,String,Z,I,Object)`（6 参）。

即「查 `replaceFirst` 有没有走正则」不必读调用方，看它落在哪个签名上就能判。

### 4. 与模块自己的 `stripDidPrefix` 对齐（附六十一 §5 的断言已验证）

`app/src/main/java/com/mijia/devicesim/logic/DeviceIds.java`：

```java
String s = id.startsWith(DID_PREFIX) ? id.substring(DID_PREFIX.length()) : id;
return s.isEmpty() ? null : s;
```

用 `substring`（**只剥开头一处**），不是 `replace`/`replaceFirst`。`LogicSelfTest` 已覆盖的关键三点：
`12a` 剥前缀、`12b` **无前缀原样返回（幂等）**、`12g` **`"d:d:9"` → `"d:9"`（只剥一处）**。

与宿主 623 的 `replaceFirst("d:", "")` 逐项对比：

| 输入 | 模块 `stripDidPrefix` | 宿主 `Oooo00O` | 是否影响结论 |
|---|---|---|---|
| `"d:9123456789"` | `"9123456789"` | `"9123456789"` | 一致 |
| `"9123456789"`（裸 did） | 原样 | 原样 | 一致（幂等，`12b` 已覆盖） |
| `"d:d:9"` | `"d:9"` | `"d:9"` | 一致（都只剥一处，`12g` 已覆盖） |
| `"c:env"` | 原样 | 原样 | 一致（`12f` 已覆盖） |
| `"d:"`（只剩前缀） | `null` → 调用方放行 | `""` → `getDeviceByDid("")` 查不到 → 返 0 | **不一致但不可达**：623 那侧 `startsWith("d:")` 门先放行，而真实 `DeviceInfo.getId()` 不会只给一个前缀 |

结论：模块与宿主两套剥前缀在现实输入上完全等价，模块多一步「空值归一为 null 以便放行」的防御；
`getDeviceByDid` 的 hook 拿到什么就按什么查，两套语义不冲突。

## 附六十三、501 的「副标题刷新入口零调用」是工具误读：三版都有真实调用者，501 两处就在 `createCardRoot` 里

附二十六 曾自我推翻过「501 `o0000OOo` 零调用」，但一直没复验（501 从没建过 `calls.tsv`）。本轮补齐，结论是：
**三版的副标题刷新入口都不是死方法**，核心① 那个挂点每版都会真的被调用到。

### 1. 三版入边对照（全部来自 `calls.tsv`，不是 `index.tsv` 第 2 列）

| 版本 | 方法 | 入边数 |
|---|---|---|
| 501 | `MiJiaControlViewHostService.o0000OOo(DeviceInfo,Device,View)V` | **3** |
| 601 | `MiJiaControlViewHostService.OooOOo0(DeviceInfo,Device,View)V` | **4** |
| 623 | `MiJiaControlViewHostService.o0000O(DeviceInfo,Device,View)V` | **3** |

（501 索引规模：134,251 类 / 861,892 方法 / 504,740 条调用记录，classes20.dex 承载融合服务。）

### 2. 501 的三个调用点

| 调用点偏移 | 所属方法 | 位置含义 |
|---|---|---|
| `classes20 0d1eba`（`00f1`） | `MiJiaControlViewHostService.createCardRoot:(DeviceInfo,IZZ)View` | 标题 TextView（`OooO0OO$OooOo00.lP`）`setText` 之后紧接着刷副标题 |
| `classes20 0d1fac`（`016a`） | 同上 `createCardRoot` | 另一分支：**标题** TextView（`.DS`）—— `TextUtils.isEmpty(DeviceInfo.getTitle())` 为假且 View 非空时自己 `setMaxWidth(MAX)`+`setText` 并 goto，**标题为空（或 View 为 null）才落下来调 `o0000OOo(DeviceInfo, null, View)`**（此处原写作「副标题文本为空」，附六十七 已按字节码订正） |
| `classes20 0d688a`（`002d`） | `MiJiaControlViewHostService.o000000o:()V` | 就是 `refreshSubTitle`（见下） |

即首次建卡的**两条分支都会走到刷副标题**，与 601 `createCardRoot` 的两处（`4b604c`/`4b61a4`）同形。

### 3. `o000000o()V` = `refreshSubTitle`

17 条指令 + 慢方法埋点，日志串自证 `"com.xiaomi.smarthome.fusion.MiJiaControlViewHostService->refreshSubTitle"`：
读 `o0OOoO:DeviceInfo` → null 直接 `return-void`；读 `o0Oo00oo:Device` → null 直接返回；读 `o0OOoo0o:LogFrameLayout` → null 直接返回；
三者齐了才 `o0000OOo(DeviceInfo, Device, View)`。601 侧对应 `access$refreshSubTitle`（4 条入边），623 侧是外壳里的同形分支。

### 4. `o0000OOo` 自己算在线态的写法（被 hook 整方法替换后不再生效）

日志串 `"updateSubTitle deviceNull="` / `" onLine="` / `"->updateSubTitle"`，主体：

```
if-eqz device → 结果 null
else isOnlineAdvance() != 0            → TRUE（goto 003e）
else pid != 6                          → TRUE
else Card.OooO0OO() / model 判定        → 布尔
```

再 `getId()` + `const-string "c:env"` + `_m_j/gis.oOO00O(getId(),"c:env",false,2,null)`（`startsWith$default`，`$mask=2` → 大小写敏感）
→ 环境设备走 `TextView.setVisibility(8)` 隐藏副标题并打 `"env and has device subtitle gone"`；
其余交给 `Companion.OooO00o(Z,Z,String,String,Object,String)`（= 601 `_m_j/np3.OooO00o` 的 `computeSubtitleOutcome`）算完 `setText`。
模块在核心① 挂的是「命中就别让它跑」，所以上面这段 `isOnlineAdvance()` 实际不会被读到。

### 5. 两个跨版本坑

- **同一件东西三版三个名**：Kotlin `StringsKt` 在 501 是 `_m_j/gis`、623 是 `_m_j/yas`；`Intrinsics` 601 是 `_m_j/v48`、623 是 `_m_j/n1e`。按混淆名背版本会串。
- **`c:env` 与 `d:` 不是同一层**：501 这里的 `c:env` 判「环境设备不显示副标题」；623 附六十 那道 `d:` 门判「`getId()` 是否 `d:` 开头才允许配置变更重建」。两者字面相似、语义无关，别互相类推。
- **陌生类名调用 fusion 服务是正常的**：601 第 4 条入边来自 `newui/mainpage/devicepage/view/AbsMainGridItemHolder.OooOo0o(String,MainPageDeviceModel,CheckBox,View,I,o000O0O0)V`
  （`classes11 2f1c4a`）。那是 R8 合并 lambda 的 `packed-switch` 分发，本分支干的正是「三段字段判空 → `OooOOo0` → 查 `Ooooo00:Z`（tinyJsonMode）」，与 `refreshSubTitle` 等价。看到 `mainpage/**` 里出现 fusion 服务调用不该判为误配。

### 6. 口径

「零入边 / 死方法」只能读 `calls.tsv`（`次数\t签名`），`index.tsv` 第 2 列是 `access & ACC_STATIC` 标志位。
本附节的三个数字全部来自 `calls.tsv`，与 `dexdump` 逐调用点反查一致（501 3 处全在 classes20；601 4 处全在 classes11）。

## 附六十四、体检工具补「入边」判定：六处挂点每个命中点现在自带 `calls.tsv` 入边数，零入边显式告警

附二十六 那个「501 副标题刷新零调用」悬了两版才在附六十三 被推翻，根因不是判断错，而是
**工具只报「形状命中 ✓」，从不报「有几个调用者」**—— 命中即被认为已覆盖，死方法看起来和活方法一模一样。
本轮把 `offline_audit` 的六处挂点段补上入边口径，这类悬案以后一眼可见。

### 1. 口径变化（`tools/mijia_offline_audit.py`，纯工具改动，不进版本号）

- 每个命中点后追加 `← 入边 N`，数字取自同一份 `calls.tsv`（`desc.method:sig` 的计数）。
- `N == 0` 单独打 `⚠ 零入边`，段末再打一行「入边总账：命中 X 处，其中零入边 Y 处」。
- 宽松命中同样纳入统计；超过 3 处的分行只列前 3，后接「… 另 N 处（只列前 3）」。
- docstring 里写明：判零入边**只能**读 `calls.tsv`，`index.tsv` 第 2 列是 `access & ACC_STATIC`（呼应附五十九）。

### 2. 三版实测（本轮 601 / 623 复跑，501 未跑：`/tmp/aud501` 已清，286 MB 重建成本高、留待需要时补）

| 挂点 | 601 入边 | 623 入边 |
|---|---|---|
| 融合面板副标题刷新 | 4（`OooOOo0`） | 3（`o0000O`） |
| 卡片侧副标题刷新 | 形状不存在（走建卡+纯函数） | **1**（`o00000OO`） |
| 卡片建卡入口 | 2（`OooO0o0`） | 2（`createCardRoot`） |
| 卡片副标题纯函数 | 1（`_m_j.np3.OooO00o`） | 2（`ControlViewHostService$OooO00o` + `MiJiaControlViewHostService$OooO0O0`） |
| JSON 建卡入口 | 2（`OooO0OO`） | 2（`OoooOOo`） |
| JSON 副标题刷新 | 2 + 2（`OooOOo` / `OooOOoo`） | 2 + 2（`o0000OO` / `o0000OO0`） |
| 入边总账 | 6 处命中，零入边 0 | 8 处命中，零入边 0 |

结论与附三十三 的四道防线一致：**两版没有一个挂点是死方法**，体检页报「核心 2/2 · 加强 2/2」不是空口。

### 3. 顺带看到的一处薄弱点（不动 Java，只记档）

623 的「卡片侧副标题刷新」`ControlViewHostService.o00000OO(DeviceInfo,View)V` **只有 1 条入边**，
是全表里最薄的一环；601 干脆没有这个形状（靠「建卡 + 纯函数」兜），501 也没有。
也就是说 623 的卡片侧是靠这一处直挡撑着的 —— 若后续版本这一处被 R8 内联或改名，
`offline_audit` 会从「入口直挡」掉回「建卡 + 纯函数兜底」那一档，预测行会变，届时按预测行的变化去核即可。
这解释了为什么 623 的卡片侧在改版后容易「偶发一点开就离线」：单点、无冗余。

### 4. 已知限制

- 只数「被 invoke 的次数」，不区分同一方法里连调多次还是多处调用；判死活够用，判「几个入口」不够。
- 入边来自整包聚合的 `calls.tsv`（`mijia_callgraph.py` 只出 `次数\t签名`，无 caller）；
  要看「谁调的」仍得 `dexdump` 后按方法头回推（附六十三 的三处调用点就是这么找的）。
- 501 的 `calls.tsv` 是有 `--workdir` 缓存才省事；`/tmp` 清空后要重建索引（约数分钟）。

## 附六十五、623 卡片侧那条唯一入边就在 `createCardRoot`：方法体内已串起属性仓库与纯函数，「单点」不单薄

附六十四 记了 623 的卡片侧直挡 `ControlViewHostService.o00000OO(DeviceInfo,View)V` 只有 **1 条入边**，标为「全表最薄一环」。
本轮把它追到底：**入边 1 条不等于防线 1 层** —— 这一处自己就是三层兜底的汇合点。

### 1. 唯一入边的位置（`calls.tsv` → `dexdump` 反查，623 classes14）

`createCardRoot(DeviceInfo,int,boolean,boolean)View`（方法头 `0ddb48`，373 cu，PRIVATE FINAL）里：

```
|0039 invoke-virtual {v8}, DeviceInfo.getTitle()
|003d invoke-virtual {v1, v3}, TextView.setText
|0040 invoke-virtual {v7, v8, v11}, ControlViewHostService.o00000OO:(DeviceInfo,View)V   ← 唯一入边（0ddbd8）
```

即「标题 setText 完，紧接着刷副标题」，与 501 `createCardRoot` `0d1eba`、601 `4b604c` **三版同构**。
623 没有 601 那种「副标题文本为空再刷一次」的二次分支，也没有 `access$refreshSubTitle`，所以入边数才只有 1。

### 2. 这一处方法体（`0e0870`，194 cu / `ins=3` / regs=15，PUBLIC FINAL）里已经串起三重兜底

| 偏移 | 指令 | 含义 |
|---|---|---|
| `0000` | `ControlDataUtils.Oooo00O(DeviceInfo)String` | 取 did（= `getId().replaceFirst("d:","")`，附六十一） |
| `000e` | `SmartHomePropManager.Oooo00O(did,"prop.online")Object` | **加强③ 属性仓库读**——模块已回答 `TRUE` |
| `001d` | `getDeviceByDid(did)` | 本地 `Device` |
| `002c` | `ras.oOO00O(getId(),"c:env",…)Z` | 环境设备门（`c:env` 前缀） |
| `006b` | `ControlViewHostService$OooO00o.OooO00o(ZZString String Object String)` | **卡片副标题纯函数**——模块挂钩 |
| `0088` | `View.setVisibility(8)` + 日志 `"env and has device subtitle gone"` | 环境设备隐藏副标题 |
| `00b8` | `TextView.setText(result.OooO00o)` | 副标题落地 |

模块四个挂点里 **3 个**（属性仓库总闸 / 副标题纯函数 / 卡片侧直挡本身）都在这一条链上，
所以 623 即便少了两处入边，运行期仍是三重兜底；上一轮「最薄一环」的措辞按此修正为「入边最少，但内部最厚」。

### 3. 顺带排除一处误判风险：`createCardRoot` 里的 TextView 空分支不是副标题、更不是离线文案

`|0057–006a`：`findViewById(Yl)` → `instance-of TextView` → `getResources()` → `sget L_m_j/yxl$o00Ooo;.XB` → `getString` → `setText`。
`XB` 的静态值 2131498074 = `0x7f0c145a`，`aapt2 dump resources` 解析为 `string/d0c` = **"Turn on remote control"（开启遥控）**。
它既不是副标题，也不是「设备离线」（`0x7f0c051d`）—— 别因为「601 的 createCardRoot 有个副标题空分支」就推断 623 也有。

### 4. 口径备忘

- R 字段取值：`dexdump -d` 的 `value : 2131498074` 直接给十进制静态值 → `hex()` → `aapt2 dump resources` 查 `resource 0x7f0c145a`。
- `XB` 这种两字母字段名在每个 `R$xxx` 内部类里都存在（本包同级就有 `OooOO0O$XB`、`OooOOO0$XB`、`OooOo00$XB`），
  **必须按完整类描述符 + 数值双匹配**，只按字段名查会串到别的 R 分组的 id。
- 找某方法的调用者：`calls.tsv` 只有聚合次数没 caller → 先按 `index.tsv` 找承载 dex，`dexdump -d` 后
  `grep "invoke.*<类>;\.<方法名>:"`，再用「最近的 `[xxxxx] 完整签名` 行」回推所属方法。

## 附六十六、601 `createCardRoot` 的第一道门是 `getId().startsWith("d:")`：第二处副标题刷新的门是「标题为空」且刻意传 `Device=null`

附六十三 记了 601 `createCardRoot` 有两处入边（`4b604c` / `4b61a4`），但把第二处描述成「副标题 TextView 文本为空的分支」。
本轮逐条读 `fusion/MiJiaControlViewHostService.createCardRoot`（601 classes11，头 `4b5e84`，770 cu，`regs=21` / `ins=5`）后修正。

### 1. 方法骨架（偏移按方法内指令序号）

| 偏移 | 指令 | 作用 |
|---|---|---|
| `000c–0018` | `ActivityUtils.isPad()` → `iput Oooo0OO:Z` | 记「是否平板」，同一值后面用来改图标尺寸 |
| `0029` | `if-eqz ooOO(缓存壳 View), 0060` | 有缓存壳且 `o00O0O` 标志匹配 → 复用；否则往下 inflate |
| `0060–0070` | `inflate(7f030b7d / 7f030b7c)` | 平板/手机两套布局 |
| `007a–0083` | `getId()` + `const-string "d:"` + `urf.o000OO00(...)` | **第一道门：id 是否 `d:` 开头** |
| `0087` | `if-eqz v12, 00e1` | 非 `d:` → 跳创建分支；`d:` → 走 0089 复用分支 |

### 2. `d:` 分支（`0089–00df`）＝真实设备/模拟设备走的那条

```
008b getId() → 0091 urf.o000O(getId(),"d:","")   // = replaceFirst("d:","")
0095-009a o00oO0o.OooO0O0.getDeviceByDid(did)
009b-00bd 图标：DeviceInfo.getIcon() 非空优先，否则 hrf.OooOo00(Device.getIcon())
00c0-00d1 标题：TextUtils.isEmpty(getTitle()) ? Device.name : getTitle()
00d3-00d9 findViewById(7f0b1e10) → TextView.setText(title)
00dc      OooOOo0(DeviceInfo, Device, View)   ← 第一处副标题刷新（带真 Device）
00df      goto 018b
```

### 3. 非 `d:` 分支（`00e1` 起）＝融合/云端 `c:` 卡

```
00e5 vb8.OooooOo(getId())        // 剥 "c:" 再截第一个 ":" 之前 → 类型串
011b sparse-switch 类型串        // curtain→7f0c1587 / light→7f0c1589 / env→7f0c1588 / camera→7f0c043d
015d-0166 checkNotNull + findViewById(7f0b1e10).setText(类型串或该类型资源)   // 7f0b1e10 = 标题槽（附七十）
0169-0174 getTitle() → findViewById(7f0b1ef5) 副标题 TextView   // ⚠ 原记「标题」，附七十 按布局几何订正：7f0b1ef5 是副标题
0176-017a TextUtils.isEmpty(title) → if-nez ⇒ 0188（标题非空继续，为空跳 0188）
017c      if-eqz 标题 View ⇒ 0188（View 为 null 也跳）
017e-0184 setMaxWidth(0x7fffffff) + setText(title) → 0187 goto 018b（自己写完，跳过刷新）
0188      OooOOo0(DeviceInfo, v11=null, View)  ← 第二处副标题刷新，Device 传 null
```

`v11` 在本方法 `0028` 处就是 `const/4 v11, #0`（null 占位寄存器），`0188` 用的是同一个 `v11` ——
与 `OooOOo0` 体内 device 为空时打 `"env or no device show "` 的那条分支对上。

### 4. 修正与结论

- **附六十三 的「副标题 TextView 文本为空才落下来」不准确**：601 第二处的门是 **`TextUtils.isEmpty(DeviceInfo.getTitle())`**（外加「标题 View 为 null」），
  判的是**标题**不是副标题；命中后**刻意传 `Device = null`**，靠 `OooOOo0` 自己的空 device 分支刷副标题。
  ⚠（附七十 订正）：控件名反了 —— 布局里 `0x7f0b1e10` 是 18sp 加粗**标题**、`0x7f0b1ef5` 是 13sp `maxLines=1` **副标题**，
  所以这门判的是**副标题源文本**（`DeviceInfo.getTitle()` 被写进副标题槽）是否为空；`0x7f0b1e10` 也不是「类型标签」而是标题槽。
  501 的对应分支（`0d1fac` / `016a`）上一轮记的是「`.DS` TextView 文本为空」，`.DS` 很可能就是标题 TextView，措辞同样存疑，需要时复验 501 再改。
- **对模拟设备不可达**：模块的 `DeviceInfo.getId()` 恒为 `d:<did>` → 601 永远走 `0089` 复用分支、只经过 `4b604c` 这处刷新（带真 `Device`），`4b61a4` 那条对模拟设备走不到。
- **623 缺这一支不构成落差**：623 `control/card/ControlViewHostService.createCardRoot`（`0ddb48`，373 cu）根本没有 `d:` 分叉，
  `0039–003d` 直接 `getTitle()` → `setText`（无 `isEmpty` 兜底、不回落 `Device.name`），`0040` 无条件刷副标题一次。
  两版差别是「601 有标题空兜底与类型标签，623 没有」，属文案差异，不是在线态差异。

### 5. 口径备忘（新增门面名）

- 601 的 `kotlin.text.StringsKt` 门面 = **`_m_j/urf`**：`o000OO00(String,String)Z` = `String.startsWith`（原生）；`o000O(String,String,String)String` = `replaceFirst` **字面版**（`nrf.o000Ooo0` indexOf → `nrf.o000o0OO` replaceRange）。
  三版门面名各不同：501 = `_m_j/gis`、601 = `_m_j/urf`、623 = `_m_j/ras`（薄壳）+ `_m_j/yas`（本体）。
- `_m_j/vb8` 是**反射工具类**（静态字段类型是 `java.lang.reflect.Method`），`OooooOo(String fusionId)` 参数名就叫 `fusionId`：
  剥 `"c:"` 再取第一个 `":"` 前的一段 —— 反证非 `d:` 卡的 id 形态是 `c:<type>.<id>`。

## 附六十七、501 的 `createCardRoot` 与 601 完全同构：第一道门同为 `startsWith("d:")`，第二处刷新的门同为「标题为空」且传 `Device=null`

附六十六 订正了 601 的措辞，并留了「501 的 `0d1fac`/`016a` 是否同样判标题」的复验项。本轮重建 501 索引（84 dex / 861,892 方法）后逐条读完
`classes20` 的 `fusion/MiJiaControlViewHostService.createCardRoot:(DeviceInfo,IZZ)View`（727 cu / `regs=22` / `ins=5` / PUBLIC），**501 与 601 逐段同形**。

### 1. 第一道门（501 `0095–009c`）

```
0094 getId() 的等价取串（v11）
0095 const-string "d:"
0098 gis.oOO00O(id, "d:", false, 0, null)   // = startsWith$default（501 StringsKt 门面 _m_j/gis）
009c if-eqz v11, 00f6                       // 非 d: → 跳融合卡分支
```

- `d:` 分支（`00a3–00f3`）：icon 走 `ahs.oo000o(Device.getIcon())`（`00cc`），标题 `TextUtils.isEmpty` + `Device.name` 兜底（`00d7`/`00e0`）。
- 非 `d:` 分支（`00f6` 起）：`com.xiaomi.smarthome.utils.FusionIdUtils.OooO0O0(getId())`（`00fa`，**未混淆**）解出类型串 → `_m_j/te4` 门面：
  `OooO00o(String,Z)String` 出图标串、`OooO0O0(String)I` 出类型标签资源 id（`0134`）→ `getString` → `lP` TextView `setText`（`0141–0149`）。

### 2. 第二处刷新（501 `014c–016a`）

```
014c getTitle()
0150 sget fusion/OooO0OO$OooOo00.DS → findViewById(DS) → TextView
0158 TextUtils.isEmpty(getTitle())
015c if-nez v14, 016a      // 标题非空继续，为空跳 016a
015e if-eqz v12, 016a      // 标题 View 为 null 也跳 016a
0160 setMaxWidth(0x7fffffff)
0166 setText(title)
0169 goto 016d
016a o0000OOo(this, DeviceInfo, v10=null, View)   ← 第二处刷新，Device 传 null
```

`v10` 在 `010f` 处就是 null 占位寄存器，`016a` 复用它 —— 与 601 `0188` 用 `0028` 的 null 寄存器 `v11` 一模一样。

### 3. 结论

- **附六十三 的「副标题 TextView（`.DS`）文本为空」在 501 上同样是误述**：`.DS` 是**标题** TextView（类型标签走 `lP`），判的是 `DeviceInfo.getTitle()`，命中后**刻意传 `Device=null`** 交给 `o0000OOo` 的空 device 分支去刷副标题。已在附六十三 表格行内就地订正。
- **三版对照（建卡两处刷新的门）**：

| 版本 | 第一道门 | 第一处刷新（带真 Device） | 第二处刷新（Device=null） |
|---|---|---|---|
| 501 | `gis.oOO00O(getId(),"d:",…)` = `startsWith` | `0d1eba`（`00f1`） | `0d1fac`（`016a`），门 `isEmpty(getTitle())` |
| 601 | `urf.o000OO00(getId(),"d:")` = `String.startsWith` | `4b604c`（`00dc`） | `4b61a4`（`0188`），门 `isEmpty(getTitle())` |
| 623 | 无 `d:` 分叉 | `control/card/...createCardRoot` `|0040`（无条件一次） | 无 |

  模拟设备 id 恒为 `d:<did>` → 501/601 都只走「带真 Device」那处，第二处对模块不可达；623 压根没有这条分支。**三版都不缺兜底。**
- 跨版本对号补充：501 融合 id 解析是**未混淆**的 `utils/FusionIdUtils.OooO0O0`，601 被 R8 改成 `_m_j/vb8.OooooOo`（见附六十六），623 的剥离在 `ControlDataUtils.Oooo00O`（附六十一）—— 同一语义三个落点，按名背版本必错。

## 附六十八、第 2 轮遗留的「本地设备表 `isOnline` 列」结案：不是第三类在线态来源，601/623 两端整条链都不可达

附二 把 `DeviceRecord` 归进 `KEY_ONLY` 时留了一句「本地设备表 `isOnline` 列算不算第三类来源，定性未完成」。
本轮把 `DeviceRecord` 的读写侧与它的唯一上游读完，结论是**不算**，两端都没有活路径。

### 1. 601：DAO 入口全零入边（classes10）

`DeviceRecord.readCursor:(Landroid/database/Cursor;)` 方法头 `0x5116cc`，整段是「列索引缓存 + 逐列取值」：

```
0000 sget-boolean v0, DeviceRecord.indexInited:Z    // 一次性算列索引
0007 Cursor.getColumnIndex("index") … 逐列 …
0036 const-string "isOnline"
0038 Cursor.getColumnIndex → sput INDEX_isOnline:I
…
0183 sget INDEX_isOnline:I
0185 Cursor.getInt(I) → move-result v2
0189 iput v2, DeviceRecord.isOnline:I                // 注意是 int 不是 boolean
```

调用方只有 `queryAllByUserId`（`0x511c66` 的 `|0025`），而 `calls.tsv` 里：

| 方法 | 入边 |
|---|---|
| `DeviceRecord.readCursor` | 1（仅 `queryAllByUserId`） |
| `DeviceRecord.queryAllByUserId` | **0** |
| `DeviceRecord.insert` | **0** |
| `DeviceRecord.deleteByUserId` | **0** |
| `MiioDBHelper.getDeviceRecordDao` | 2，两处都在上面那两个死方法体内 |

也就是说整张 `device` 表在 601 上没有任何活入口 —— 连 `Dao.queryForAll()` 这种反射式用法也会落在
`getDeviceRecordDao` 上，而它同样只被死方法调。旁证：601 全 82 个 dex 里 `getLocalStoredDevicesFromDB`、
`getLocalStoredDevicesFromParcelFile`、`DeviceManagerStore` 三个串一个都没有。

### 2. 623：整条链还在，但唯一的入口是死方法（classes15）

| 层 | 符号 | 入边 |
|---|---|---|
| 入口（文件 / DB 二选一） | `_m_j/lp7.OooO0o:(Ljava/lang/String;)Ljava/util/List;`（`0x118cc0`） | **0** |
| DB 回落 | `_m_j/lp7.OooO0oO`（`0x118d1c`，日志 `"getLocalStoredDevicesFromDB "` + tag `DeviceManagerStore`） | 1（`OooO0o` 体内 `|001b`） |
| 表查询 | `DeviceRecord.queryAllByUserId`（`0x1c661c`） | 1（`OooO0oO` 体内 `|0008`） |
| 行解析 | `DeviceRecord.readCursor` | 1（`queryAllByUserId` 体内 `|0025`） |
| 行 → Device | `_m_j/lp7.OooO00o:(LDeviceRecord;)LDevice;`（`0x118aa8`） | 1（`OooO0oO` 循环体内 `|002e`） |

`OooO0o(String userId)` 的语义（`118cd0–118d18`）：`userId` 空 → 空表；否则拼
`<filesDir>/device/cache/<sdk>/device_list_<uid>`（`OooO0o0`，`0x118c50`），**文件存在走 `OooO0oo`（parcel 文件）**，
不存在才走 `OooO0oO`（DB 回落）。入口本身 0 入边 → 文件侧与 DB 侧一起死。

行 → Device 的在线态搬运（`118aec–118afe`）：

```
001a iget v1, DeviceRecord.isOnline:I
001c const/4 v2, #0
001d const/4 v3, #1
001e if-ne v1, v3, 0022      // != 1 就走 0022 置 false
0020 move v1, v3             // == 1 → true
0022 move v1, v2             // false
0023 invoke-virtual Device.toggleOnline(Z)
```

即便这条链真被走到，它写的也只是 `Device.isOnline` 字段，而模块 `toggleOnline` 钩子
（`ControlCenterStateHook` 883–896 行）对模拟 did 一律把 `param.args[0]` 改回模块状态；再者模拟设备从不往宿主 DB 插行，
本就不会出现在这张表里。

### 3. 结论与口径

- **`DeviceRecord.isOnline`（int 列）= 死链上的序列化字段，不是第三类在线态来源。**在线态仍是四条：`Device` 字段 / 属性仓库 / 云端 JSON / `HomeEnvChartDataManager`。
- 附二 把它归 `KEY_ONLY` 是对的，但更准确的说法是「死链写侧 + DB 持久化名」，不是「未判的读侧缺口」。
- 口径备忘：这类「这条链到底还活着吗」的问题只能看 `calls.tsv`；`index.tsv` 第 2 列是 `access & ACC_STATIC`，用它当入边数会把 `OooO0o` 这种真入口误判成活方法（附五十九 已钉过）。

---

## 附六十九、623 副标题的三处写点读透：`"设备离线"` 只在 `isOnline == FALSE` 时才拼，`commonInfo` 缺失反而默认在线

上一轮（附六十八）把在线态来源收干净了，这一轮回到融合卡片的渲染侧：`offline_audit` 每轮都打「JSON 副标题刷新 ✓ 同形状 2 个 —— 601 上这对已经核过：一个写标题、一个写副标题」，但那句是**从 601 结论平移过来的**，623 侧一直没字节码证据。这一轮把 623 `MiJiaControlViewHostService`（`classes21`）里三处写副标题的方法全读了，顺带把 `"设备离线"` 的拼接条件钉死。

### 1. 三个方法的位置与身份

| 方法 | 地址 | 规模 | 身份 |
|---|---|---|---|
| `o0000OO0(Lorg/json/JSONObject;Landroid/view/View;)V` | `128a90` | regs=10 / ins=3 / 187 cu，PUBLIC FINAL | **JSON 副标题刷新**（我们认知的那个名字，`M_FUSION_SUBTITLE_JSON_623`） |
| `o0000OO(Lorg/json/JSONObject;Landroid/view/View;)V` | `128c18` | regs=4 / ins=3 / 33 cu，PUBLIC FINAL | **JSON 标题刷新**（同形状的另一个） |
| `o0000O(Lcom/miui/circulate/device/api/DeviceInfo;Lcom/xiaomi/smarthome/device/Device;Landroid/view/View;)V` | `128888` | regs=20 / ins=4 / 252 cu，PUBLIC FINAL | **融合面板副标题刷新入口**（`M_FUSION_SUBTITLE`，与 501 `o0000OOo` / 601 `OooOOo0` 同角色） |

结论：附三十七「一个写标题、一个写副标题，多挂无害」在 **623 上同样成立**，这次是 623 自己的字节码，不是从 601 平移。

### 2. `o0000OO` 写的是标题（33 cu，一眼到底）

```
|0000: const-string v0, "title"                  // string@50f7
|0002: optJSONObject("title") → v2; |0006 if-eqz v2, 000f
|0008: const-string v0, "value"; |000a optString("value") → v2; |000e goto 0010
|000f: const/4 v2, #0                            // title 缺失 → null
|0010: sget v0, OooO0OO$OooOo00.DO:I            // field@8581
|0012: findViewById → |0016 check-cast TextView
|0018: setText(v2)
|001b: sget v2, OooO0OO$OooOO0.qh:I ; |001d ExtsKt.OooOoO(TextView, I)
```

`OooO0OO$OooOo00.DO` 就是标题 TextView（501 侧同位置叫 `.DS`，已被附六十七 定为**标题**而非类型标签），并且 `ExtsKt.OooOoO(tv, resId)` 在这一对里分别拿 `OooOO0.qh`（标题）/ `OooOO0.oh`（副标题）—— 同一个 helper，两种样式 id。

### 3. `o0000OO0` 写副标题：三条取值路 + 一个「等于 FALSE 才拼文案」的门

单元素路（`subTitle.length == 1`，`|0013 if-ne v1,v4,006b` 落空时走这条）：

```
|0000: const-string v0,"subTitle"; |0002 optJSONArray("subTitle") → v0; |0006 if-eqz v0,00ba
|0008: length() → v1; |000c " | "; |0013 if-ne v1,#1,006b        // 多于 1 个 → 006b
|0015: optJSONObject(0) → v0; |001b optString("value") → v0      // v0 = 副标题正文
|0021: const-string v1,"commonInfo"; |0023 optJSONObject → v8
|0027: if-eqz v8, 0033                                          // commonInfo 缺失 → 跳过，v6 保持 null
|0029: const-string v1,"isOnline"; |002b optBoolean("isOnline") → v8
|002e: move-result v8; |002f Boolean.valueOf(v8) → v6            // v6 = Boolean(在线态) 或 null
|0033: sget v8, OooO0OO$OooOo00.RR:I ; |0035 findViewById → TextView v8
|003b: sget-object v9, Boolean.FALSE
|003d: invoke-static {v6, v9}, L_m_j/n1e;.OooO0oO(Object,Object)Z   // Intrinsics.areEqual
|0041: if-nez v9, 0049                                          // ★ 非零（相等）才跳离线分支
|0043: if-eqz v8, 0063 ; |0045 setText(v0)                        // 在线：只写副标题正文
|0048: goto 0063
|0049: if-eqz v8, 0063
|004b: _m_j/tqg.OooO00o(v0, " | ") → StringBuilder
|0053: sget v1, OooO0OO$o00Ooo.oO0oOooo:I                        // ★ field@bfbc
|0055: Resources.getString(v1) → |0059 append → |005c toString → |0060 setText
|0065: sget v9, OooO0OO$OooOO0.oh:I ; |0067 ExtsKt.OooOoO(tv, v9)
```

多元素路（`006b`–`00ba`，仅当 `subTitle` 数组有 ≥2 个元素）：取 `[0].value` 与 `[1].value`，`TextUtils.isEmpty(第二个)` → 非空就 `setText(第一个)`，空则拼同一个离线文案，最后同样套 `OooOO0.oh` 样式。

资源锚：`Lcom/xiaomi/smarthome/fusion/OooO0OO$o00Ooo;.oO0oOooo` = **2131494173 = `0x7f0c051d` = 623 的「设备离线」**（与 KEY_FACTS 里那条已知 id 一致）。

**读法要点（本轮踩过的坑）**：`if-nez` 是「**非零**则跳」，`areEqual` 返回 **1 表示相等**，所以 `|0041` 跳 `0049` 的语义是「`isOnline` 就是 `Boolean.FALSE`」→ 才拼 `" | 设备离线"`。第一遍按 `if-eqz` 读会读成完全相反的门，靠下面这条反例纠正。

### 4. 真正有价值的一条：`commonInfo` 缺失是「默认在线」，不是「默认离线」

`commonInfo` 为 null 时 `v6 = null`，`areEqual(null, FALSE) = 0` → `if-nez` 不跳 → 走 `|0045` **只写纯副标题**，不会拼「设备离线」。

这与 `BaseControlCardItem.OooOo00()Z`（附四十九：先读 `controlCardData.commonInfo.isOnline`，主路径为 null 才回落 `commonInfoData.isOnline`）是**两种不同的兜底哲学**：

- 卡片侧：commonInfo 缺失 → 换一个来源再问一次（可能仍拿到 false）；
- JSON 副标题侧：commonInfo 缺失 → 直接按在线处理（防御性默认 true）。

也就是说 `$commonInfoData` 偶空这类真机症状，**不会**经这条路变成「设备离线」文案；它若真出问题，只可能落在 `BaseControlCardItem` 那条 fallback 上。这条把第 13 轮遗留的 `$commonInfoData` 悬案又收窄了一格（仍属需真机验证，不改 Java）。

### 5. `FORCE_JSON_ONLINE` 的生效点被精确定位

`ControlCenterStateHook.FORCE_JSON_ONLINE`（801–821 行）只在 `sCardBuildStack.topIsSimDevice()` 时把 `commonInfo.isOnline` 写成 `true`。放到上面这段字节码里看，它的唯一作用就是让 `|003d areEqual` 得到 0、`|0041` 不跳，从而走 `|0045` 的纯文本分支。**云端若下发 `false`，`|0049` 就会给副标题拼上「设备离线」** —— 这正是主线二（融合卡片一点开就离线）在 JSON 建卡路线上的最后一环，v631 的修复与这段字节码是吻合的。

### 6. `o0000O`（融合面板副标题刷新入口）把离线文案当第 6 个实参传进纯函数

```
|003f: new-instance StringBuilder; |0041 "device == null is "; |004e ", onLine = " ; |005a log tag "MiJiaControlViewHostService"
|0062: DeviceInfo.getId(); |0066 const-string "c:env"; |0069 _m_j/ras.oOO00O(id,"c:env",false,2,null)   // startsWith$default
|006d: if-eqz v8, 0083
|006f: ControlDataUtils.OooO00o; |0071 iget o0OOoO:DeviceInfo; |0075 getPrivateData(); |007b ControlDataUtils.Oooo00o(String) → Pair
|0089: if-eqz Device → skip; |008b HomeManager.o000OO00(); |008f Device.did; |0091 HomeManager.o000OoOo(did) → 房间名 v10
|0098: DeviceInfo.getSubtitle() → v11
|009c: sget OooO0OO$o00Ooo.oO0oOooo (0x7f0c051d) → |009e Context.getString → v13   // ★ 离线后缀
|00a8: MiJiaControlViewHostService$OooO0O0.OooO00o(Z,Z,String,String,Object,String) → 结果对象
|00ba: areEqual(结果, $OooO0OO$OooO00o.OooO00o /*单例*/)
|00be: if-eqz → 0049 分支：|00c2 setVisibility(8) + log "env and has device subtitle gone"
|00cd: instance-of $OooO0OO$OooO0O0 → |00f0 iget .OooO00o:String → |00f2 setText ; log "env or no device show "
```

即：**纯函数的第 6 个 String 形参就是「设备离线」后缀文案本体**，纯函数内部决定拼不拼，返回值是「隐藏（单例）」或「文本（数据类 `$OooO0O0`）」两种状态。这也解释了 `offline_audit` 为什么把 `OooO00o(ZZString;String;Object;String)` 判成纯函数兜底点：它对副标题有唯一决定权，且是 `static` 纯逻辑，可单测。

### 7. 口径备忘（下轮别再踩）

1. **R 字段值要先换算再查文案**：`aapt2 dump resources` 只认 `0x…`，本轮把十进制 `2131494173` 直接当 `0x7f0c0c1d` 查，命中 `string/bh7 = "Upload"`（错），换算后 `0x7f0c051d` 才是「设备离线」。
2. **`if-nez` / `if-eqz` 与 `areEqual` 的极性**：`areEqual` 相等返回 1，`if-nez` 跳的是「相等」那支。判「某个 nullable Boolean 是否等于 FALSE」时，先找 `sget Boolean.FALSE` + `areEqual` 这一对，再看跳转极性，并用「null 走哪支」做交叉验证。
3. 623 上 JSON 侧标题/副标题这一对的两个名字 `o0000OO` / `o0000OO0` 只差一个字符，**必须按 `.DO`（标题）/ `.RR`（副标题）两个 View id 区分**，不能按名字长度猜。

## 附七十、601 融合卡两个 TextView 按布局几何定案：`0x7f0b1e10` 是标题、`0x7f0b1ef5` 是副标题；`OooOOo0` 的在线门是「车机白名单」而不是 spec

附六十九 的结尾留了个「把同一套读法搬到 601」的活儿，本轮做完，另外顺手撞出两处历史标注反了。

### 1. 布局证据（比字节码更硬的定盘星）

601 `fusion/MiJiaControlViewHostService.createCardRoot` 只 inflate 两个变体（`|0062` = `0x7f030b7d`，`|006a` = `0x7f030b7c`），即 `layout/b34`（平板）/ `layout/b33`（手机）。两个布局里三个控件的几何完全对应：

| 控件 | id | b33 上的属性 | b34 上的属性 |
|---|---|---|---|
| 图标 | `0x7f0b0c24` | `SimpleDraweeView` | 同 |
| **标题** | `0x7f0b1e10` | `textSize=18dp` + `textStyle=0x1`（加粗），`layout_constraintBottom_toTopOf=0x7f0b1ef5`（压在上面） | 同（18dp + 加粗） |
| **副标题** | `0x7f0b1ef5` | `textSize=13dp` + `maxLines=1`，`layout_constraintTop_toBottomOf=0x7f0b1e10`（在下面） | `textSize=@0x7f0a171d` + `maxLines=1` |

上面的 18sp 加粗是标题、下面的 13sp 单行是副标题 —— 这条在 b33/b34 里一致，没有第二种解释。

### 2. 五处写点全部归位（四路都自洽）

| 写点 | 目标 id | 写进去的是什么 |
|---|---|---|
| `createCardRoot` `d:` 分支 `|00d3` | `0x7f0b1e10` | `TextUtils.isEmpty(getTitle()) ? Device.name : getTitle()` → **标题** |
| `createCardRoot` 非 `d:` 分支 `|015d` | `0x7f0b1e10` | 类型串（curtain/light/env/camera 的 string 资源）→ **标题槽** |
| `createCardRoot` 非 `d:` 分支 `|016d` | `0x7f0b1ef5` | `DeviceInfo.getTitle()` → **副标题槽** |
| `OooOOo0` `|00d2` | `0x7f0b1ef5` | 纯函数算出的副标题 → **副标题** |
| JSON `OooOOoo`("title") / `OooOOo`("subTitle") | `0x7f0b1e10` / `0x7f0b1ef5` | 标题 / 副标题 —— 与 623 的 `.DO` / `.RR` 同构（附六十九） |

**订正（已行内改附六十六）**：附六十六 §3 把 `|016d` 的 `0x7f0b1ef5` 记成「标题 TextView」是反的，`0x7f0b1e10` 也不是「类型标签」而就是标题槽（没有独立类型标签控件，融合卡把类型名当大标题用）。因此非 `d:` 分支第二处刷新的门，准确说法是「**副标题源文本**（`DeviceInfo.getTitle()`）为空」而不是「标题为空」——语义上仍然对（空 → 让 `OooOOo0` 去生成副标题），只是控件名写错，会让后续查 `.DS`/`.DO` 时对不上号。

### 3. 601 JSON 副标题门的极性与 623 完全一致（附六十九 复核通过）

- `_m_j/v48.OooO(Object,Object)Z`（601，`28447c`）与 `_m_j/n1e.OooO0oO`（623，`1d60c8`）是**同一份 13 code unit 的 `Intrinsics.areEqual`**：两参非空走 `Object.equals`、一空一非空回 0、双空回 1 —— **相等返回 1**。
- `OooOOo` `|003f–|0045`：`v10 = areEqual(v8, Boolean.FALSE)`，`|0045 if-nez v10, 004d`（**非零才跳**）→ **只有等于 FALSE 才跳去拼 `getString(0x7f0c052d)`（设备离线）**；TRUE 或 null 走 `|0047` 只写 subTitle。
- `commonInfo` 缺失：`|0018 const/4 v8, #0` 让 v8 停在 null → `areEqual(null, FALSE)=0` → 不拼 → **默认在线**，与 623 一字不差。
- 多元素路：`subTitle` 数组 `length >= 2` 走 `006e`，取 `[0].value` 与 `[1].value` 拼 `"[0] | [1]"`，**完全不看 `isOnline`**（`length < 2` 直接 `return`）。线上若下发两段副标题，在线态根本不参与这段渲染。

### 4. `OooOOo0` 的在线真值表 —— 是「车机白名单」，不是 spec

601 `fusion/MiJiaControlViewHostService.OooOOo0(DeviceInfo,Device,View)V`（封 `4b8c68`，286 cu，4 入边）：

```
0009 device == null            → 整段跳过，v0 = null（未知）
000b isOnlineAdvance()         → |000f if-nez（非零）→ 0030 ⇒ true
0011 pid == 6                  → |0014 if-eq(6) → 0030 ⇒ true
0016 rf9.OooO0oO(device) 得卡；卡非空且 Card.OooO0O0() 非零 → 0030 ⇒ true
0020 以上都不成立 → 看 model：v6.Oooo(model) 真 → true，假 → false
```

`_m_j/v6.Oooo(String)Z`（`1a1acc`，29 cu）的体内形态：

```
0002 checkNotNullParameter(model, "model")
000d nrf.o000o0o(model, ["."], 0, 6)   // = split(limit = 6)
0012 OooO00o.o00000Oo(1, list)         // 取第 2 段
0018 v48.OooO(第2段, "car")            // areEqual
```

即 **`model.split(".")[1] == "car"`**，纯车机型号白名单，与「本地 spec 库查不到」无关（不要按 `_m_j/v6` 这个名字猜它是 spec 工具类：它是 abstract + `<clinit>` 里 2642 cu 建大数组的混淆工具类）。

**结论**：模拟设备 model 里没有 `.car.` 段 → 这条链必落到 `false = 离线`，然后 `getSubtitle()` 与 `getString(0x7f0c052d)` 一起喂纯函数 `s1a.OooO00o(ZZString;String;Object;String)`（6 实参：mijiaParams 里有 Pair / device!=null / 房间名 / subtitle / `Boolean` 在线 / 离线文案），返回 `v1a`：单例 `t1a.OooO00o` → `setVisibility(8)` + 日志 `"env and has device subtitle gone"`，`u1a.OooO00o:String` → `setText` + 日志 `"env or no device show "`。

所以在 601 上，副标题门 hook **不是加强项而是必需项**：不拦它，模拟设备在融合卡上必然被拼成「… | 设备离线」。这和 v631 实测「副标题门 + 卡片侧缺一不可」的口径对上了。

### 5. 口径备忘（新增两条）

- **(l)** `_m_j/v6` 这类「abstract + 巨型 `<clinit>` 数组」的类是混淆工具类，`Oooo(String)Z` 别按名字猜成「spec 缺失」；判语义只能看体内形态（本例 = split + 比较 `"car"`）。
- **(m)** 定 TextView 语义不要按「谁先 findViewById」或历史标注猜：`$HOME/android-sdk/build-tools/36.0.0/aapt2 dump xmltree --file r/a2/b33.xml hookapk/mijia-11.11.601.apk`，看 `textSize` / `textStyle` / `maxLines` 与 `layout_constraintTop_toBottomOf` 谁压谁，5 秒定死。资源名在这种包里是混淆的（`id/ev_`、`id/f1g`），指望不上。

## 附七十一、623 `createCardRoot` 全图：`.DO`/`.RR` 经布局几何复核**没有记反**，另多出一条「复用旧壳」分支

附七十 用 `aapt2` 定了 601 的两个 TextView，顺带把 623 也按同一套办法核了，并补上 623 这张方法之前只记了半截的偏移图。

### 1. 623 资源 id 与几何（bc3 = 手机、bc4 = 平板）

字段常量取自 `classes21` 的 `OooO0OO$OooOo00` / `OooO0OO$Oooo0` 静态字段段（同名字段在 `OooO0OO$o00Ooo` 里是 string 资源，两字母名每个内部类都有，必须连同完整类描述符一起匹配）：

| 字段 | id / layout | 几何 |
|---|---|---|
| `OooOo00.DO` = `0x7f0b1d27`（`id/eoz`） | **标题** | `textSize=18dp` + `textStyle=0x1`；bc3 `constraintBottom_toTopOf=0x7f0b1e07`、`constraintTop_toBottomOf=0x7f0b0b9c` |
| `OooOo00.RR` = `0x7f0b1e07`（`id/ev1`） | **副标题** | `textSize=13dp`（bc4 为 `@0x7f0a1630`）+ `maxLines=1`；bc3 在 `.DO` 之下、`bottom_toTopOf=0x7f0b0fa8` |
| `OooOo00.cm` = `0x7f0b14f1`（`id/d60`） | 「遥控/添加」整条按钮 | `textSize=17dp`、`layout_height=48dp`、`layout_width=-1` |
| `OooOo00.oO0Oooo0` = `0x7f0b0e70` | 控制区容器 | `XLinearLayout`，在 `XNestedScrollView(0x7f0b1333)` 里 |
| `OooOo00.ooOO00oO` = `0x7f0b0b9c` | 图标 | `SimpleDraweeView` 140dp |
| `OooOo00.oO00o00` = `0x7f0b0581` | 根 ConstraintLayout | — |
| `Oooo0.ooOOo0O` / `.ooOOo0Oo` | `0x7f030b2b`=`layout/bc3`（手机）/ `0x7f030b2c`=`layout/bc4`（平板） | 两个变体里三个控件几何一致 |

**结论：623 的 `.DO` 确实是标题、`.RR` 确实是副标题，没有 601 那种历史标注记反的问题。** 601 = `0x7f0b1e10`/`0x7f0b1ef5`，623 = `0x7f0b1d27`/`0x7f0b1e07`，两版是同一套布局骨架。

### 2. `createCardRoot(DeviceInfo,int,boolean,boolean)View` 全图（`0ddb48`，698 cu / 240 条指令，regs=14 ins=5，PUBLIC）

```
0000 checkNotNullParameter(DeviceInfo, "control")
0007–0013 pad 标志：入参为 0 才调 ActivityUtils.isPad()，结果缓存进字段 o0OOoOo0
0015–0020 复用旧壳：字段 o0oOo000:View 非空 且 字段 o0Oo0OOO:Z == pad 标志 → 复用   // 附七十二 订正：读的是 iget-object / iget-boolean 字段，不是方法
0022      日志 "createCardRoot reuse shell"
002a      o00000O(shell)                        // 重刷控制区
002d–0035 findViewById(oO0Oooo0) as ViewGroup → removeAllViews()
0038–0040 findViewById(cm) as TextView → setVisibility(0)      // ← 旧记「|0040 无条件刷副标题」是错的，这里是显示按钮条
0043–0052 cm.setText(Z1 ? XB : oO0oo0O0) → return shell     // 附七十二 订正：按第一个 Z 形参 v12 选，不是 pad；XB = 0x7f0c145a "Turn on remote control"、oO0oo0O0 = 0x7f0c0526 "More operations"
0056–0064 inflate(isPad ? bc4 : bc3)             // v13 = pad 标志，已不是入参
0065–006b findViewById(ooOO00oO) as SimpleDraweeView
006d–0078 getId().startsWith("d:", 0, 2)        // _m_j/ras.oOO00O
007a–00d5 【d: 分支】ControlDataUtils.Oooo00O(info) 剥前缀 → getDeviceByDid
          图标：info.getIcon() 优先，否则 Device.getIcon() → _m_j/l9s.oo000o(Uri)
          标题：getTitle() 非空 ? getTitle() : Device.name  →  DO    // |00c7–|00cf
          |00d2 o0000O(info, device, root)  // 无条件刷副标题
00d7–014a 【非 d: 分支】FusionIdUtils.OooO0O0(getId()) 得类型串
          pad 时图标改 70dp（0x428C0000 = 70.0f，ExtsKt.OooO0oO 转 px，宽高都写）
          _m_j/ne4.OooO0O0(类型) → 类型名 string 资源，非 0 才 getString → DO   // |011f checkNotNull + |0122–|012a
          getTitle() → RR（|012d–|0137 先 findViewById + checkNotNull 前的 isEmpty）
          仅当「title 非空 且 RR 非 null」→ setMaxWidth(0x7fffffff) + setText   // |013f–|0147
          否则 |014b o0000O(info, null, root) 兜底
014e–0176 根容器内再取一次 cm，按同一个 Z1 形参写 XB / oO0oo0O0（与 0049 同一对资源；附七十二 订正：不是 isPad）
0179–01a9 风格与毛玻璃：_m_j/vza.OooOo00(root, res, OooOOO0.vu) + registerBlurView(MAIN_CARD)
          checkNotNull(cm) → vza.OooOOO0(cm, res, OooOOO0.tu) + registerBlurView(BUTTON)
          圆角 float 0x42100000 = 36.0f → setOutlineProvider(MiJiaControlViewHostService$OooOOO0) + setClipToOutline(false)
01b1–01b9 cm 点击 → _m_j/b8h(info, service, int)
01bc–02a4 高度重算：oO0Oooo0 / 图标 / cm / root 四份 MarginLayoutParams 联动，两次 sub-int 扣 top/bottom margin → height，再 setMinimumHeight(0)
02a9–02ae root 点击 → _m_j/c8h
02b1–02b6 MiJiaControlViewHostService$OooOO0（ViewCompat.OooO00o = OnApplyWindowInsetsListener）
02b9 return root
```

**订正（旧记作废）**：此前记的「`|0039–|003d` `getTitle()` 直接 setText、无空兜底」「`|0040` 无条件刷副标题」对不上 —— `|0040` 是 `cm.setVisibility(0)`，`getTitle()` 的写点其实在 `|00be–|00cf`（`d:` 分支，**有空兜底**：空则用 `Device.name`）。623 与 601 完全同构，不存在「623 少了兜底」。

另外 601 也有这条复用壳分支：`createCardRoot reuse shell` 字符串在 `classes11.dex` 与 623 `classes21.dex` 里各命中 1 次（本轮只逐段读了 623，601 未重排偏移图）。

### 3. 对模块的意义

- 模拟设备的 `DeviceInfo.getId()` 是 `d:<did>`，`startsWith("d:",0,2)` 为真 → **必走 `d:` 分支**：标题安全（`Device.name` 兜底），副标题由 `|00d2` 的 `o0000O(info, device, root)` **每张卡无条件刷一次**。这正是我们挂 `o0000O` 的地方（附六十九 已证 `.RR` 只在该方法里、且只有 `commonInfo.isOnline == FALSE` 才拼「设备离线」），所以 623 上「一点开就离线」没有静态残留缺口。
- 走「非 `d:`」的是云端下发的融合卡（`c:` 前缀，本地无 `Device`）——只有在 `getTitle()` 为空（或 `.RR` 取不到）时才靠 `o0000O(info, null, root)` 兜底刷新；这条路径与模拟设备无关，别为了它再加挂点。
- `cm` 那条 48dp 按钮是「遥控/添加设备」入口，不是副标题控件；`0x7f0c145a` 这类文案与在线态无关（附二十 已排除过同名误判）。

---

## 附七十二 601 `createCardRoot` 全图：与 623 逐段同构，并订正「按钮文案按 pad 选」

**方法身份**：`com.xiaomi.smarthome.fusion.MiJiaControlViewHostService.createCardRoot:(Lcom/miui/circulate/device/api/DeviceInfo;IZZ)Landroid/view/View;`，classes11 `4b5e84`，regs=21 / ins=5，`insns size = 770`（主体 `0x0000–0x02ef` = 752 cu，`0x02f0` 起 18 cu 为 `sparse-switch-data`），PUBLIC。

**形参 → 寄存器（两版一致）**：`v16`/`v10` = this、`v17`/`v11` = DeviceInfo、`v18` = int cardId、`v19`/`v12` = 第一个 Z、`v20`/`v13` = 第二个 Z。

### 1. 偏移图（601）

| 偏移 | 做的事 |
|---|---|
| `0000–0008` | `checkNotNullParameter("control")`（`_m_j/v48.OooOo0`） |
| `000b–0018` | 算 pad：`if-nez v20,0017` ⇒ **第二形参为 0 时 pad 直接 = true**，否则 `ActivityUtils.isPad()`；结果 `iput .Oooo0OO:Z`（与 623 `.o0OOoOo0` 同位） |
| `001a–0031` | 取壳 `iget-object .ooOO:View`；壳包建时的 pad `iget-boolean .o00O0O:Z`；`if-ne v12,v5,0030` ⇒ **pad 不等就把壳置 null 丢掉**（`if-ne` = 不等才跳） |
| `0033–005f` | **复用壳**：日志 `createCardRoot reuse shell cardId=`（`_m_j/dvd.OooOOo`, DEVICE_CONTROL）→ `OooOOO0(shell)` → `findViewById(0x7f0b0ef8 = id/c1g)` 转 ViewGroup `removeAllViews` → `findViewById(0x7f0b15af = id/da5)` 转 TextView `setVisibility(0)` + 重写按钮文案 → `return-object shell`。**此路径既不动标题也不动副标题** |
| `0060–0078` | inflate：pad 真 `0x7f030b7d` = layout/b34（平板）、否则 `0x7f030b7c` = layout/b33（手机）；图标 `0x7f0b0c24` = id/bhu 转 SimpleDraweeView |
| `007a–0087` | `getId().startsWith("d:")`（`_m_j/urf.o000OO00` 原生 `String.startsWith`）；为假跳 `00e1` |
| `0089–00df` | **`d:` 分支**：`urf.o000O`（replaceFirst 字面版）剥 `d:` → `o00oO0o.OooO0O0.getDeviceByDid` → 图标（`info.getIcon` 优先、兜 `Device.getIcon`，`_m_j/hrf.OooOo00` 拼 Uri）→ `getTitle()` 经 `TextUtils.isEmpty`：非空用 `info.getTitle()`、空则 `Device.name` → `findViewById(0x7f0b1e10)`（**标题**）setText → `00dc OooOOo0(info, device, root)` 刷副标题 → `goto/16 018b` |
| `00e1–0157` | **`c:` 分支前半**：`vb8.OooooOo(getId())` 得融合类型串 → `ohi.OooOoO0(类型,false)` 拼图标 Uri；`String.hashCode()` + sparse-switch 四键 `curtain`(0123) / `light`(0130) / `env`(013d) / `camera`(014a) → `getString(0x7f0c1587 / 1589 / 1588 / 043d)` |
| `015d–0187` | 类型串写 `0x7f0b1e10`（**标题**）→ `getTitle()` 写 `0x7f0b1ef5`（**副标题**），**仅当 title 非空且 view 非空**（`if-nez v13,0188` + `if-eqz v12,0188`），先 `setMaxWidth(0x7fffffff)`；否则 `0188 OooOOo0(info, null, root)` 兜底 |
| `018b–01a0` | 按钮文案：`findViewById(0x7f0b05d3 = id/ab2)` 内 `findViewById(0x7f0b15af)` 转 TextView，`if-nez v19,019e` → `_m_j/j52.OooOo0O(TextView,I)`（实读 `getResources().getString(id)` + `setText`，**不是套样式**） |
| `01a1–01d3` | 毛玻璃：`_m_j/hg6` Runnable 两次 `post`（主卡 `drawable/ap1`、按钮 `drawable/aoz`）+ `registerBlurView(MAIN_CARD / BUTTON)` |
| `01d6–01e5` | 按钮点击：`_m_j/kv9(3)` + `_m_j/j4h.OooOOo0`，`setOnClickListener(_m_j/n1a(info, this, cardId, 0))` |
| `01e8–02d4` | 高度重算：`id/ab2` 内 `XLinearLayout` 与图标/按钮/root 四份 MarginLayoutParams 求和 → `MaxHeightNestedScrollView 0x7f0b13dc` `setMaxHeight`；pad 走 `02a1`（宽 = `min(0.95*屏宽, 2*72dp)`、`ConstraintLayout.LayoutParams` 高 = `56dp - 上下 margin`），手机走 `025e`（竖屏 `0.95H`、否则 `0.8H`）→ `setMinimumHeight` |
| `02db–02ee` | root 点击 `_m_j/fz6(13)` + `_m_j/j4h`，`return-object root` |

### 2. 两版同位对照（名字全换、形状不变）

| 位置 | 601 | 623 |
|---|---|---|
| pad 字段 | `.Oooo0OO:Z` | `.o0OOoOo0:Z` |
| 壳 View 字段 | `.ooOO:View` | `.o0oOo000:View` |
| 壳 pad 字段 | `.o00O0O:Z` | `.o0Oo0OOO:Z` |
| 清壳 | `OooOOO0(View)` | `o00000O(View)` |
| 控制区容器 | `0x7f0b0ef8` = id/c1g | `0x7f0b0e70` = `.oO0Oooo0` |
| 按钮 TextView | `0x7f0b15af` = id/da5 | `0x7f0b14f1` = `.cm` |
| 滚动容器 | `0x7f0b13dc` = id/cyi | `0x7f0b1333` = XNestedScrollView |
| 图标 | `0x7f0b0c24` = id/bhu | `0x7f0b0b9c` = `.ooOO00oO` |
| 布局（手机 / 平板） | `0x7f030b7c` b33 / `0x7f030b7d` b34 | `0x7f030b2b` bc3 / `0x7f030b2c` bc4 |
| 标题 / 副标题 | `0x7f0b1e10` / `0x7f0b1ef5` | `0x7f0b1d27` `.DO` / `0x7f0b1e07` `.RR` |
| 按钮文案（Z1=0 / Z1≠0） | `0x7f0c0536` "More operations" / `0x7f0c14ab` "Turn on remote control" | `0x7f0c0526` "More operations" / `0x7f0c145a` "Turn on remote control" |

### 3. 两条订正（针对附七十一）

- **（a）不是方法调用，是字段读取**：623 复用壳条件是 `iget-object .o0oOo000:View` 非空 **且** `iget-boolean .o0Oo0OOO:Z` 与当前 pad 相等；附七十一 写成 `o0oOo000(View)` / `o0Oo0OOO(Z)` 的方法形状是笔误。601 的同位字段为 `.ooOO:View` / `.o00O0O:Z`。
- **（b）按钮文案选的是第一个 Z 形参，不是 pad**：623 的 `if-nez v12`（`v12` = 第一形参）与 601 的 `if-nez v19` 完全同构。极性两版一致：**Z1 == 0 → "More operations"；Z1 ≠ 0 → "Turn on remote control"**。pad 只由第二形参（`v20` / `v13`）算出来写进字段，用来选布局变体、决定壳能不能复用、算最大高度，与按钮文案无关。

### 4. 对模块的意义

- 601 与 623 的 `createCardRoot` 是**同一份逻辑**（连「pad 相同才复用壳；复用壳只清容器 + 重刷按钮文案就 `return`、不刷副标题」都一样），只有名字与资源 id 不同。因此附七十一 对 623 的结论可以直接迁移到 601，不必再按版本各记一套。
- 模拟设备（`d:` 前缀）两版都落「标题无条件写（`Device.name` 兜底）+ 副标题交给 `OooOOo0` / `o0000O`」那条，正是模块副标题挂点所在函数；`c:` 融合卡的「副标题条件写 + 兜底」与模拟设备无关。
- 复用壳分支不刷副标题这一点值得记：卡片被复用（同一 pad、壳还在）时，副标题保持上一次写入的文本，最终正确性完全依赖随后 `OooOOo0` / `o0000O` 的刷新调用——也就是我们挂住的那个函数。v631 实测已好，但将来若出现「某张卡副标题不刷新」，优先怀疑日志串 `createCardRoot reuse shell` 之后的刷新链是否被绕过。

## 附七十三：`Device` 在线态成员面收敛 —— 全包没有 `isOnline()` 覆写，字段填充对任何具体类都成立

### 1. 这一节要回答什么

模块不是永远造基类 `Device`：`hook/DeviceBeanFactory.pickDeviceClass`（150–161 行）按接入类型选类 —— **WiFi → `MiioDeviceV2`、BLE → `BleDevice`、其余（Zigbee 子设备/网关）→ 基类 `Device`**，并在注释里写「子类型自带更严格的 isOnline 逻辑，挂错类型会让首页直接判离线」。如果某个子类真的自己覆写了在线判定，模块只填 `Device.isOnline` 字段（`fillCommonFields` 第 190 行 `setIfPresent(bean, "isOnline", cfg.online)`）就不够用了。本节用字节码把这条可能性彻底关掉。

### 2. `Device` 类的在线态成员面：两版逐名逐签名相同（7 个）

| 成员 | 类型 | 601 | 623 |
|---|---|---|---|
| `isOnline` | `Z`（实例字段） | ✓ | ✓ |
| `lastOnline` | `J` | ✓ | ✓ |
| `getLastOnline` | `()J` | ✓ | ✓ |
| `isOnline` | `()Z` | ✓ | ✓ |
| `isOnlineAdvance` | `()Z` | ✓ | ✓ |
| `setLastOnline` | `(J)V` | ✓ | ✓ |
| `toggleOnline` | `(Z)V` | ✓ | ✓ |

两版**一个不多一个不少**，623 没有新加任何在线态访问器 —— 所以 `tools/mijia_online_readers.py` 里 `FIELD_GETTER` 只认 `isOnline|isOnlineAdvance` 这个名字集，在 623 上不存在漏判。

### 3. 两个访问器本体：都是「读同一个字段」

- 601：`Device.isOnline()Z` @ `5242e0`，623 @ `120510`。体是 **`synchronized`**：`|0000 monitor-enter v1` → `|0001 iget-boolean v0, v1, Lcom/xiaomi/smarthome/device/Device;.isOnline:Z`（field@8057 / 623 field@69ec）→ `|0003 monitor-exit` → `|0004 return v0`，另带 `move-exception / monitor-exit / throw` 的异常表分支。
- `Device.isOnlineAdvance()Z`：601 @ `524314`、623 @ `120544`，只有 `iget-boolean` + `return`（3 cu），**无 monitor、无其他判断**。

即：`isOnline()` 与 `isOnlineAdvance()` 在基类上是同一份字段读取，只是前者加了锁。模块填字段 ⇒ 两个方法同时生效，这也解释了为什么不必去 hook 这两个（尤其 `isOnline()` 带 monitor，动它风险更大）。

### 4. 全包扫「谁定义了这两个方法」：设备族里 `isOnline()` 只有 `Device` 一个定义者

按 `index.tsv` 全量筛 `isOnline()Z` / `isOnlineAdvance()Z` 的定义类，剔除与设备无关的同名方法后：

| 类 | 方法 | 601 | 623 | 父类 |
|---|---|---|---|---|
| `smarthome/device/Device` | `isOnline` / `isOnlineAdvance` | classes10 | classes16 | `Object` |
| `smarthome/device/MiioDeviceV2` | `isOnlineAdvance` | classes10 | classes16 | `Device` |
| `smarthome/device/BleDevice` | `isOnlineAdvance` | classes10 | classes16 | `Device` |
| `smarthome/device/BleMeshDevice` | `isOnlineAdvance` | classes10 | classes16 | **`MiioDeviceV2`** |

**`isOnline()` 在设备族里没有任何覆写**（全包唯一实现就是 `Device` 的 synchronized getter）。同名 `isOnline()Z` 的其他定义者是 `DeviceShadowEntity`、`SoloDeviceInfo`、`MainPageDeviceModel`、`StatusDeviceItem`、`MainCameraCardModel`、`PlayDevModel`、`_m_j/one`、`_m_j/vnh`、`_m_j/ysa`、`io.sentry.protocol.Device` —— 逐个核过 `Superclass` 全是 `Ljava/lang/Object;`，**都不是 `Device` 子类**，跟设备实例的在线判定无关。

### 5. 三处 `isOnlineAdvance` 覆写的去向（关键：只会变宽，不会变严）

| 类 | 601 偏移 | 体 | 字段为 true 时的结果 |
|---|---|---|---|
| `BleDevice` | `51a940` | `const/4 v0, #1` → `return v0` | **恒 true，压根不读字段** |
| `BleMeshDevice` | `51add4` | `iget-boolean … Device;.isOnline:Z` → `return`（跳过父类 `MiioDeviceV2` 的额外判断） | true |
| `MiioDeviceV2` | `528d14` | `_m_j/rgd.o00000Oo():L_m_j/li7;` → `iget-object model` → `li7.OooO0Oo(model)Z`；为真 `return true`，否则 `invoke-super Device.isOnlineAdvance()` | true（短路或回落都 true） |

623 完全同形：`BleDevice` @ `109434`（const 1）、`BleMeshDevice` @ `109944`（读 field@69ec）、`MiioDeviceV2` @ `1271a4`（`_m_j/yg7.OooO00o():L_m_j/txc;` → `txc.OooO0o0(model)Z`，否则 `invoke-super`）。

三条支路**没有一条会在字段为 true 时返回 false** —— 覆写只可能把「已经 true」再确认一次（或者干脆恒 true），不可能把 true 翻成 false。

### 6. 结论

- 模块「填 `Device.isOnline` 字段」这一招**对三种具体类（`Device` / `MiioDeviceV2` / `BleDevice`）都成立**：`isOnline()` 全包无覆写、`isOnlineAdvance()` 的覆写只增不减。`toggleOnline(Z)V` 钩子写的也是同一个字段，同样不受子类影响。**不存在「子类覆写绕过字段填充」这条缺口**，在线态来源仍然只有已定性的四条。
- 顺带订正 `DeviceBeanFactory.pickDeviceClass` 那句注释的方向：所谓「子类型自带更严格的 isOnline 逻辑」实际是**更宽**（BLE 恒 true），严格化只发生在 `isOnlineAdvance` 且不会判假。挂错类型的真实代价在别的方法面（miio / ble 各自的连接与能力字段、`SpecDevice` 匹配），不在在线判定上。
- 旧记「`isOnlineAdvance` 在 `pid != 6` 时直接返回 true」里的**恒 true 属于 `BleDevice`**，不是基类 `Device`；基类那 3 cu 就是一条 `iget` + `return`。
- 工具侧无需改动：`FIELD_GETTER` 已覆盖两版全部访问器名，`FIELD` 只认 `Device;.isOnline:Z` 也不会因为子类而漏（子类不声明自己的 `isOnline` 字段）。

## 附七十四：`MiioDeviceV2.isOnlineAdvance()` 那条 registry 分支判的是「插件设备类型 18」，不是云端在线

### 1. 问题

附七十三 只证到「`MiioDeviceV2.isOnlineAdvance()` 只会把 false 变 true」，留着一条没读透的尾巴：分支里先查的 `_m_j/rgd.o00000Oo():L_m_j/li7;`（623 是 `_m_j/yg7.OooO00o():L_m_j/txc;`）是什么。这一节把它读到常量级。

### 2. 服务定位器：`_m_j/k2a` + 31 进制哈希 → `ServiceInit_<base36>`

- `_m_j/k2a.OooO0O0(String key, Object[] args)`：`new StringBuilder("com.xiaomi.smarthome.generated.ServiceInit_")` → append `_m_j/lqe.OooOooO(key)` → `OooO00o(类名, "getImpl", args)`。
- `_m_j/k2a.OooO00o(String, String, Object[])`：`static HashMap` 先查缓存，未命中再反射调静态 `getImpl`。
- `_m_j/lqe.OooOooO(String)String`（classes11）：`getBytes()` 后逐字节 `h = h*31 + (b & 0xFF)`（`mul-int/lit8`，32 位回绕），末尾 `Math.abs` 再 `Integer.toString(h, 36)`。
- 自验：key `key.com.xiaomi.smarthome.device.impl` → 哈希 **1717697029** → base36 `seo7id` → 两版都真有 `Lcom/xiaomi/smarthome/generated/ServiceInit_seo7id;`（601 `classes11`、623 `classes21`），`getImpl()` 分别返回 `L_m_j/xi4;` 与 `L_m_j/wf7;`。包内共 260 个 `ServiceInit_*`，即使不注册也由 APK 自带，不依赖外部插件。
- 两版调用侧写法不同：601 `_m_j/rgd.o00000Oo()` 走 `k2a.OooO0O0(key, args)`（纯类名字符串）；623 `_m_j/yg7.OooO00o()` 走 `k2a.OooO00o(txc.class, key, args)`（带接口 Class），但落到同一个 key、同一个后缀。

### 3. 兜底实现 `_m_j/z54`（601，`li7` 的默认单例）

服务查不到（`k2a` 返回 null / `check-cast` 失败）时用 `sget-object L_m_j/z54;.OooO00o:L_m_j/z54;`，五个成员全是常量：

| 方法 | 体 | 值 |
|---|---|---|
| `OooO00o(String)Z` | `const/4 v1,#0` | false |
| `OooO0Oo(String)Z` | `const/4 v1,#0` | **false** |
| `OooO0o0(String)Z` | `const/4 v1,#1` | true |
| `OooO0OO(String)String` | `const-string v1,""` | `""` |
| `OooO0O0(Device)V` | `return-void` | no-op |

即「服务缺失」也只会得到 false / 空串，仍然不会把设备判离线。

### 4. 真实实现：`_m_j/xi4`（601）/ `_m_j/wf7`（623，classes16）

两版都实现同一接口（601 `li7`、623 `txc`，方法名换了位），`MiioDeviceV2` 调的那条是：

| 版本 | 方法 | 体 |
|---|---|---|
| 601 `xi4.OooO0Oo(model)Z` @ `264f3c` | 8 指令 | `o0000O00.OooOooO():o0000O00` → `.Oooo0oO(model)` → `PluginDeviceInfo`；`if-eqz v2,0012`（null → false）；否则 `iget PluginDeviceInfo.OooooO0:I`；`const/16 v0,#int 18`；`if-ne v2,v0,0012`（≠18 → false）；`const/4 v2,#1; return` |
| 623 `wf7.OooO0o0(model)Z` @ `0e4c14` | 8 指令 | `CoreApi.o00000()` → `.o0000O0(model)` → `PluginDeviceInfo`；`if-eqz` null → false；否则 `Oooo00o()I`（该 getter 读字段 `PluginDeviceInfo.o0Oo0O0O:I`，`iget`+`return`）；`const/16 #18`；`if-ne` → false；否则 true |

**同一常量 18**，只是 601 直接读字段 `OooooO0`、623 走 synchronized getter `Oooo00o()` 读 `o0Oo0O0O` —— 又一次「换名不换义」。其余成员：601 `OooO00o(model)` = `PluginDeviceInfo != null`、`OooO0OO(model)` = `_m_j/kbg.OooOo0O(model)`、`OooO0O0(Device)` = `_m_j/ni4.Oooooo(Device)`；623 对应 `OooO0OO(Device)` = `DeviceFactory.OooOOO(Device)`、`OooO00o(model)` = `_m_j/oe2.OooO0O0(model)`。

### 5. 结论与对模块的意义

- 这条分支的语义是「**该 model 是否属于插件设备分类 18**」，跟云端在线结果无关，也跟我们填的 `isOnline` 字段无关。
- 方向仍然是单向的：模拟设备 model 不是分类 18 → 返回 false → `invoke-super` 读字段 → 我们的填充生效；万一是分类 18 → 直接 true。**两条路都不会返回 false**，与附七十三 的结论一致，且现在连「万一」都定性了。
- 至此 `MiioDeviceV2`/`BleDevice`/`Device` 三种具体类的在线判定全部落到「同一个 `Device.isOnline` 字段」或「恒 true」，模块只填字段是充分且必要的；不需要为在线态额外 hook `isOnlineAdvance`。
- 记录点：`isPluginDevice(model)` 这类调用在设备侧只有这一处（`MiioDeviceV2`），若将来要按型号做行为分叉，这里是唯一现成的「型号→插件设备」判定入口。

## 附七十五：`pickDeviceClass` 三个候选类的真实差异面 —— `MiioDeviceV2` 极薄，`BleDevice` 重且把判等键从 did 扩到 did+mac+model

附七十三 只定了「字段填充对三种具体类都成立」，还剩一个问题没答：模块 `DeviceBeanFactory.pickDeviceClass` 把 `TYPE_WIFI` 造成 `MiioDeviceV2`、`TYPE_BLE` 造成 `BleDevice`，**这两种选择各自的代价**是什么 —— 会不会因为挂了某个具体类而引入「字段没填就崩」或「同一台设备被列表判成两台」。

方法：`dexdump -d` 单类块抽取（601 `/tmp/aud601/dex/classes10.dex`，623 `/tmp/aud623/dex/classes16.dex`），按 dexdump 的 `Class descriptor` 切块后逐方法读。

### 1. 成员面（两版同数，跨版本没漂）

| 类 | 601 成员数 | 623 成员数 | 模块用途 |
|---|---|---|---|
| `com.xiaomi.smarthome.device.Device` | 261 | 263 | 基类（`TYPE_*` 其余类型直接用） |
| `...device.MiioDeviceV2` | 9 | 9 | `TYPE_WIFI` |
| `...device.BleDevice` | 32 | 32 | `TYPE_BLE` |
| `...device.BleMeshDevice` | 5 | 5 | 未使用 |

### 2. `MiioDeviceV2` 只多一层壳（601 `@528d00–528e04`）

静态字段 `CREATOR`（`<clinit>` 里 `new-instance _m_j/jk9` + `const/16 #19`）；实例字段 `mIsFactory:Z`（三个构造函数各写一次 `const/4 0`）；三个构造函数：

- `<init>()`（7 cu）：`invoke-direct Device.<init>()` + `iput mIsFactory=0`
- `<init>(Parcel)`：`super(Parcel)`
- `<init>(String,String)`（11 cu）：只 `iput Device.did`、`iput Device.token`、`mIsFactory=0`

覆写只有三个：`getDid()` = `iget Device.did`（3 cu）、`getName()` = `iget Device.name`（3 cu）、`isOnlineAdvance()` = registry 判 18 否则 `invoke-super`（19 cu，附七十四）。**全类没有任何方法读 `mIsFactory`**，也不做 IO、不碰 DB。

⇒ 选 `MiioDeviceV2` 的代价 ≈ 0：唯一额外行为是那 19 cu，而它只可能把 false 变 true。

### 3. `BleDevice` 才是重子类（601 `@51a7xx–51abxx`）

32 个成员：字段 `isMatter:Z`、`isNetGateConnected:Z`、`mMatterPacket`、`mPacket`、`mScanRecord:[B`、`CREATOR`；方法 `cloneTo`、`equals`、`hashCode`、`toString()`、`toString(List)`、`writeToParcel`、`getPacket`/`setPacket`、`getScanRecord`/`setScanRecord`、`isMatter`/`setMatter`、`getmMatterPacket`/`setMatterPacket`、`isNetGateConnected`/`setNetGateConnected`、`isBeaconOnly`、`isMiioDevice`、`hasShortcut`、`setDid`、`setIsNew`、`getName`、`isOnlineAdvance`。

### 4. 关键契约：判等键被扩到 did+mac+model

- `Device.equals(Object)`（601 `@524008`）：`other instanceof Device` 后只比 `this.did != null && this.did.equals(other.did)`，**纯 did 驱动，不调 super**。
- `Device.hashCode()`（601 `@52491c`）：`TextUtils.isEmpty(did)` → `invoke-super Object.hashCode()`（身份哈希）；否则 `did.hashCode()`。
- `BleDevice.equals`（601 `@51a824` / 623 `@10932e`）：先 `super.equals`（= did），**通过后**再 `this.mac.equals(other.mac)`（接收者直调 `String.equals`，**mac 为 null 就 NPE**）+ `TextUtils.equals(model, model)`（null 安全）。
- `BleDevice.hashCode`（601 `@51a99c` / 623 `@1094a0`）：`super.hashCode()*31 + mac.hashCode() + model.hashCode()`，两个 `String.hashCode()` 都是直调，**任一为 null 就 NPE**。
- `BleDevice.toString()`（601 `@51aa28`，147 cu）：`name`/`model` 用 `if-eqz` 兜 `""`，`mac` 先 `TextUtils.isEmpty` 再判 `length()>2` 决定是否只打 `, mac=...` ⇒ 日志侧安全，不会因为 mac 空崩。

⇒ 同一 did 的两个 `BleDevice` **只有 mac 也相等才判等**；一旦放进 `HashSet`/`HashMap`/`List.contains`/diff，就要求 mac 与 model 非 null。

### 5. 模块侧核对（只核不改）

- mac 非空有兜底：`DeviceAcceptor.accept` 第 226 行 `if (d.mac == null || d.mac.isEmpty()) d.mac = SimDevice.newMac();`；另有 11 处显式 `newMac()`（`DeviceClone:59`、`RequestedModel:87`、`BleScanPageHook:322/504`、`ScanPageHook:309/488`、`DeviceEditActivity:3062`、`DeviceLibraryPage:1513`、`MainActivity:1189/2190`）。
- `SimDevice` 的 `did`/`model`/`name`/`mac` 默认值是**空串不是 null**（34–58 行），所以「没填」也走不到 NPE 分支。
- 同一台模拟设备会在多个 hook 里各自 `deviceFor(...)` 造**独立实例**（`DeviceListHook`、`FreqDeviceHook`、`HomeRoomDeviceHook`、`NormalRoomDeviceHook`…），但 did/mac/model 都读同一份 `SimConfig` ⇒ `equals`/`hashCode` 一致，列表 diff 与去重不会把一台模拟设备当成两台。

### 6. 结论与口径

- `pickDeviceClass` 那处注释可各补一句：附七十三 说的是「子类型在线判定更**宽**」，本节说的是「`BleDevice` 比 `MiioDeviceV2` 重**得多**，且把判等键从 did 扩到了 did+mac+model」。
- 由此得到一条硬约束：**今后新增 BLE 造实例路径必须同时写 mac**（否则同 did 两对象判不等，或 null 时 `hashCode` 抛 NPE）；WiFi 与其余类型没有这条约束。
- 本轮纯静态核对，未改 Java，也未改工具口径。

## 附七十六：订正附五十四 —— 小组件缓存 `isOnline` 写侧有 3 个入口，其中 2 个写的是常量

**一句话**：`OooOoo`/`OooO0o0` 的入边不是「唯一那条 lambda」，而是**每版 3 处**：一处读 `Device.isOnline` 字段（两版都因 `blt.`/`miwifi.` 串成 AND 而恒不执行），另两处是设备事件分支里直接传 **`const/4 1` / `const/4 0` 常量** —— 所以 `toggleOnline` 钩子守不住这份缓存，只是模拟设备不产这类事件、当前不触发。

### 订正缘由
附五十四 只追到合成 lambda `_m_j/q3g.run` 就收了。本轮按「引用该类的 dex」筛（601 命中 `classes6/9/10/11/12`），逐个 dump 后按 invoke 目标定位，`OooOoo:(Ljava/lang/String;Z)V` 在 601 有 **3 处** 调用（calls.tsv 同为 3）；623 侧对应方法改名 `OooO0o0:(Ljava/lang/String;Z)V`，同样 3 处。

| 版本 | 调用点 | 类 · 方法 | Z 的来源 |
|---|---|---|---|
| 601 | `classes11 @38ec80` | `_m_j/q3g`（R8 合并的 lambda 宿主，位于「不存在的设备 NotExist」清理循环里） | `iget-boolean Device;.isOnline:Z`（**字段**） |
| 601 | `classes12 @548668` / `@5486b6` | `tinygenerator/TinyGeneratorViewHolder.onStateChanged` | **`const/4 1` / `const/4 0` 常量** |
| 623 | `classes30 @0fcd74` | `TinyMamlUiDataManagerImpl.OoooOO0(Device)Z`（单设备 helper） | `iget-boolean Device;.isOnline:Z`（**字段**） |
| 623 | `classes31 @0af6ae` / `@0af6fe` | `tinygenerator/TinyGeneratorViewHolder.onStateChanged` | **`const/4 1` / `const/4 0` 常量** |

### 事件分支的形状（两版同构）
`onStateChanged(String,String,Object,JB)`：`"event.dev_online".equals(event)` → 日志 `"设备已在线:"` → `Device.toggleOnline(const/4 1)` → 刷新组件 → `OooOoo(did, const/4 1)` 后 `return`；`"event.dev_offline"` 对称走 `const/4 0`。第二个分支之后才是普通的 Spec 订阅转发（`buildJsonFromSpecData` + `deviceRecievedMessages_36621`）。**两份常量各自独立**：`toggleOnline` 的入参被我们的钩子改写，但接着传给写侧方法的是同一个常量寄存器，钩子影响不到。

### 写侧方法体（逐位对齐，语义一致）
601 `OooOoo:(String,Z)V` @ `59a304`（112 cu、`regs=10/ins=2`，`v8`=did、`v9`=online）；623 `OooO0o0:(String,Z)V` @ `0fdf68`（116 cu、`regs=11/ins=3`，`v9`=did、`v10`=online）。

| 步骤 | 601 | 623 |
|---|---|---|
| 取缓存 | `OooOOoo()` → `MMKV.allKeys()` | `OooOO0.OooO00o()` → `Oooo000()` → `allKeys()` |
| 载实体 | `OooOo00(String)` | `Oooo00O(String)` |
| did 比对 | `iget TinyMamlEntity.OooOoOO` + `TextUtils.equals` | `OooO0O0()`(getter) + `TextUtils.equals` |
| 取节点 | `OooO00o()` → `optJSONObject("deviceStat")`，null 跳过 | `OooO0OO()` → 同 |
| 判等短路 | `optBoolean("isOnline")` → `if-eq` 跳下一 key | 同（`if-eq v10,v7`） |
| 写回 | `put("isOnline", v9)` | `put("isOnline", v10)` |
| 日志 | `InjectUtils.d("TinyMamlUi", "updateWidgetDeviceOnlineStatus did:…---newOnlineStatus:")` | 同字面量 |
| 存 entity | `iput TinyMamlEntity.OooOoO0`（JSON 字符串字段） | `OooOO0o(String)` |
| 落缓存 | `OooOo0o(key, entity)` | `OooOOoo(key, entity)` |
| 通知 | `OooOoO(did)`：`Intent("action.tiny.generator.device.info.change")` + `putExtra("did")` | `OoooOOo(did)`：逐字节同形 |
| 异常 | `catch <any>` 跳到 `add-int/2addr` 继续下一 key | 同 |

差别只有「did 用字段还是 getter、JSON 用 `iput` 还是 setter」这一层，语义无差。

### 空壳门：`blt.` / `miwifi.` 串成 AND ⇒ 恒假
601 `@06c8–@06de` 与 623 `OoooOO0 @0006–@001c` 完全同形：

```
startsWith("blt.")    → if-nez v4, <跳过写点>
startsWith("miwifi.") → if-nez v4, <跳过写点>
iget-boolean Device;.isOnline:Z → OooOoo / OooO0o0(did, isOnline)
```

两个 `if-nez` 都跳到跳过分支，等价于 `startsWith("blt.") && startsWith("miwifi.")` —— 一个 did 不可能同时以两者开头，**这条字段驱动的写点在两版都是死分支**（原文应是 `||`，混淆/重构后成了 AND 形态）。附五十四 记的「`blt.`/`miwifi.` 跳过」由此升级为「整条分支恒不执行」。

### 结论
1. 小组件 MMKV 缓存里的 `deviceStat.isOnline`，实操上**只能**由 `event.dev_online` / `event.dev_offline` 写入，写的是事件常量，与 `Device.isOnline` 字段不同源；`toggleOnline` 钩子覆盖不到它。
2. 模拟设备没有真实云连接，不产 `PushMsg`/`dev_online`/`dev_offline`，两个事件写点不触发；缓存保留建卡时 `buildJsonFromSpecData` 的产物 ⇒ **不是现行缺口**，与附四十七 读侧结论闭环。
3. 反向用法：真机若报「桌面小组件里模拟设备显示离线、点进 App 却在线」，第一嫌疑是这份 MMKV 缓存 + `action.tiny.generator.device.info.change` 之后的 601/623 渲染，兜点应加在 `OooOoo`/`OooO0o0`（模拟 did 一律写 true），**不要**去改 `toggleOnline`。
4. 工具口径：`mijia_online_readers.py` 的 `JSON_WRITE` 命中（601 `mamlwidget/OooO00o`、623 `TinyMamlUiDataManagerImpl`）识别的正是本方法，判定正确，本轮不改脚本。

## 附七十七：`mainpage/env` 环境测量设备链的 `online` 是纯云端 JSON 直读（C 组两处 CLOUD_ONLY 结案）

上一轮留下的最后一条 C 组线索是「`env/OooO00o` 与 `HomeEnvChartDataManager$Companion` 到底谁喂 `online`」——附五十一 只记到消费点 `_m_j/ljd.onBindViewHolder`。本轮把写侧读到方法体，结论是**没有本地写侧**：这两个类都是「服务端下发 JSON → 值对象」的映射器。

**601 侧（用户测量设备）** `mainpage/env/OooO00o` 在 classes11，只有 4 个方法：

- `OooO:(Lorg/json/JSONObject;)Lcom/xiaomi/smarthome/mainpage/env/SelDevice;`（65 cu）：`new-instance SelDevice` → `optString("did")`、`_m_j/vu3.OooOOOo(v,"optString(...)",json,"device_name",...)`（带默认值的 optString 包装）、`optLong("room_id")`、`optString("room_name")`、`"model"`、`optBoolean("selected")`、`optString("value")`、`optBoolean("online")` → `<init>(String,String,J,String,String,Boolean,String,Boolean)`（`@574a0e`）。**`online` 就是这一步的 `optBoolean`，来源只可能是入参 JSON。**
- `OooO0o:(Ljava/lang/String;Lorg/json/JSONObject;)Ljava/util/List;`（88 cu）：`optJSONArray(key)` 为 null 直接 `EmptyList`；否则 `ArrayList` 逐元素 `optJSONObject(i)` → `OooO` → `add`；整段 `catch <any>`，日志 `"parseDeviceList failed for device at index "` / `"parseDeviceList failed for key "`，tag `HomeEnvChartDataManager`。
- `OooO0OO:(Ljava/util/List;Lcom/xiaomi/smarthome/mainpage/env/MeasurementType;)Ljava/util/ArrayList;` 与 `OooO00o:(Home,List,MeasurementType,Z,Continuation)Object`（suspend）负责按测量类型归并与取数。

调用面（按 dex 逐个查，`calls.tsv` 只给次数）：`OooO` 唯一调用点在 classes11 `@5753f2`（就在 `OooO0o` 循环里）；`OooO0o` 的 **5 个调用点全部落在 classes10 的 `_m_j/jg4.parse`**（`@25d7fe`/`@25d80c`/`@25d818`/`@25d824`/`@25d830`），key 依次 `pm25`、`temp`、`hum`、`hcho`、`co2`；`OooO0OO` 两处（classes10 `@5b26d2`、classes12 `@1bbf0c`）；suspend `OooO00o` 两处（classes10 `@625622`、`@649546`）。

`_m_j/jg4.parse:(Lorg/json/JSONObject;)Ljava/lang/Object;`（classes10 `@25d1ec`，2506 cu、regs=36）是**一个 method-id 分发器**：先把响应 `getString("content")` 取出来，再用 `com/xiaomi/smarthome/newui/mainpage/OooOOO.OooOoO0` 那个 `kotlinx.serialization.json.Json` 实例 `decodeFromString` 解出各子结构，`check-cast JSONObject` 后进各子解析器（日志串 `"setLightingManualSceneParser ,response: "`、`"lightRoomSceneParser ,response: "`…），tag `EightPointZeroApi`；常量池里同时有 `result`、`state_code`、`wifi`、`local`、`devices`、`room_devices`、`did`、`model`、`selected`。这是**服务端响应**的解析，不是本地拼装。

`SelDevice.online` 的类型是 `Ljava/lang/Boolean;`（不是基本类型 `Z`），两版都只在构造器里 `iput-object`（601 `@57ad38`、`@57ad3e`、`@57ad9e` 三个 `<init>` 变体），其余方法只有 `iget-object` 只读 —— **没有第二写点**，也没有任何路径把它和 `Device.isOnline` / 属性仓库对上游。

**623 侧**完全同构：`HomeEnvChartDataManager$Companion.OoooOoo:(Lorg/json/JSONObject;)Lcom/xiaomi/smarthome/mainpage/env/SelDevice;`（`@108518`，65 cu，连常量顺序都与 601 一致），唯一调用点 `OoooO0:(Lorg/json/JSONObject;Ljava/lang/String;)Ljava/util/List;`（`@1092e4`，87 cu）＝ 601 `OooO0o`；`OoooO0` 的 5 个调用点 `@1097c0`/`@1097cc`/`@1097d8`/`@1097e4`/`@1097f0` 同样是 `pm25`/`temp`/`hum`/`hcho`/`co2`，结果装进 `EnvDevices.<init>(List,List,List,List,List)`（`@109800`）。623 侧上游还多一层 `Map<MeasurementType,JSONObject>`（先读每项 `did`/`selected` 建映射），`EnvDevices`/`EnvRoomDevices`/`DeviceData`/`RoomEnvDevice` 都比 601 细分，但 `online` 的取值路径一字未变。

### 结论

1. 首页「环境测量设备」卡的在线态 = **云端下发 content 里的 `online` 布尔**，链路 服务端 content → `_m_j/jg4.parse` → `OooO0o`（5 种测量键）→ `OooO` → `optBoolean("online")` → `SelDevice.online`，与 Device 字段、属性仓库、`HomeEnvChartDataManager` 的缓存写入都无关。附五十一 的「第四条来源」定性正确，本轮把它从消费点补到了写侧起点。
2. 模块只接管本地 `DeviceManager`/设备列表与卡片渲染，**不伪造网络响应**，所以模拟设备不会出现在这份服务端名单里 ⇒ 这两处 CLOUD_ONLY **不是缺口，不挂兜底**（与「不往宿主数据库插伪造行」同一纪律）。C 组此条结案：601 的 `mainpage/env/OooO00o` 与 623 的 `HomeEnvChartDataManager$Companion`。
3. 反向用法：若哪天真机看到环境测量卡里出现模拟设备、且文字被压到 0.3 alpha，兜点应加在 `OooO`/`OoooOoo` 构造 `SelDevice` 之前（把 `online` 参数改 true），**不要**去 hook `Device.isOnline` 或属性仓库 —— 那条路根本不经过。
4. 残余风险记录：`SelDevice.online` 是**可空** `Boolean`，消费侧（`_m_j/ljd.onBindViewHolder`）若以 null 判离线就会出现「云端没给字段 = 离线」；但当前无写 null 的路径（构造参数直接来自 `optBoolean`，恒非 null），静态上不作为缺口。
5. 工具口径未变：`mijia_online_readers.py` 把这两个类归 `CLOUD_ONLY` 是正确分类（它们只读云端下发对象），本轮不改脚本。

## 附七十八：`s1a.OooO00o` 的第二处调用方是死副本 —— E 组「另一处调用方」结案

附七十 之后一直挂着一条 E 组未结项：`_m_j/s1a.OooO00o` 的「其余调用点未点清」，怀疑还有别的入口在算在线态、而模块只兜了 `OooOOo0`。本轮把它点清了，结论是**没有第二条活路径**。

**方法面**：`_m_j/s1a`、`_m_j/t1a`、`_m_j/u1a` 三个类都只在 601 classes11 定义；`_m_j/v1a` 在 index.tsv 里**没有定义行**（应是接口或已被 R8 内联掉，只作为返回类型出现）。`L_m_j/s1a;` 的引用方 dex 是 classes10 / classes11 / classes12 三个。

**调用面（按 dex 逐个 dexdump 再抓 invoke，`calls.tsv` 只给次数）**：`calls.tsv` 里 `L_m_j/s1a;.OooO00o:(ZZLjava/lang/String;Ljava/lang/String;Ljava/lang/Object;Ljava/lang/String;)L_m_j/v1a;` 记 **2 次**。两个点都在同一个类里：

- `Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;.OooOOo0(DeviceInfo,Device,View)V` @ `4b8e10` 的 `|00cc: invoke-static/range {v4..v9}` —— 就是附七十 那条已知活路径（`OooOOo0` 的在线真值链末端）。
- `Lcom/xiaomi/smarthome/fusion/MiJiaControlViewHostService;.computeSubtitleOutcome$fusion_control_service_release:(ZZLjava/lang/String;Ljava/lang/String;Ljava/lang/Object;Ljava/lang/String;)L_m_j/v1a;` @ `4b5d26` 的 `|0005: invoke-static/range {v1..v6}`；方法头 `4b5d0c`。

**第二处是死副本**，两条证据：① `calls.tsv` 里 `computeSubtitle` 前缀**没有任何条目**（对照 `_m_j/s1a.OooO00o` 有 2 次记录）⇒ 这个 helper 的调用数 = 0；② 它的方法体与 `OooOOo0` |00cc 处的内联片段同形（同一 6 参、同一返回 `v1a`），是 kotlin 私有 helper 被 R8/编译器在唯一调用点内联后留下的残体。`grep -la computeSubtitleOutcome` 命中 classes10/classes11 只是命中了**方法名字符串**（方法表里的 `name : '…'` 行），不是 invoke。

**顺带清出一个平行兄弟**：601 classes10 `4cbea8` 有 `com.xiaomi.smarthome.control.card.ControlViewHostService.computeSubtitleOutcome$control_cards_release:(ZZLjava/lang/String;Ljava/lang/String;Ljava/lang/Object;Ljava/lang/String;)L_m_j/qp3;` —— 六个形参逐字相同，**返回类型却是 `L_m_j/qp3;` 而不是 `v1a`**。说明卡片侧（`ControlViewHostService`）有一套自己的结果包装与自己的纯函数，不与融合侧共用 `s1a`。这不构成缺口：`offline_audit` 对 601 报「卡片侧走的是：建卡 + 纯函数兜底」、对 623 报「入口直挡（(DeviceInfo,View)V 命中）」，卡片侧入口本身已在钩子后面，它内部再算一遍在线态也改不了最终画面。

**623 侧**：`computeSubtitleOutcome` 名字面只出现在 classes14（卡片 host）与 classes21（融合 host），与已知的 dex 归属一致；`calls.tsv`（623）里 `computeSubtitle` 同样**无条目** ⇒ 两版这两个 helper 都是 0 调用者，内联模式一致。

### 结论

1. `_m_j/s1a.OooO00o` **只有 `OooOOo0` 一条活入口**；附七十 的「纯函数兜底」覆盖面已经完整，E 组「另一处调用方未点清」结案，不需要加挂点。
2. 卡片侧另有一套 `…$control_cards_release → _m_j/qp3` 的同参异返回实现，属**平行而非共用**；因为卡片侧入口已直挡，忽略它不会留洞。反向提醒：将来若把卡片侧钩子从「入口直挡」改成「只改参」，需要重新确认 `qp3` 这条路 —— 那时它才会暴露。
3. `_m_j/v1a` 无定义行属于正常（接口/返回值包装被内联），不作为异常记录。
4. 工具口径未变：本轮判定用的是「`calls.tsv` 次数 + 逐 dex dexdump 抓 invoke」，`mijia_online_readers.py` / `mijia_offline_audit.py` 都不需要改。

## 附七十九：`BleDevice.isBeaconOnly` / `isMiioDevice` 与在线态无关（E 组谓词清账）

上一轮的建议是「核 `isBeaconOnly` / `isMiioDevice` 对模拟型号的返回值，判断 `isOnlineAdvance` 是否还有第三条分支」。本轮把调用面与方法体都读了，结论是**这两个谓词根本不参与在线态判定**，返回值对模拟设备无关紧要。

**方法体**（601 classes10 `Lcom/xiaomi/smarthome/device/BleDevice;`）：

- `isBeaconOnly:()Z` @ `51a8ac`，3 cu：`|0000 iget-object v0, v2, Device.model` → `|0002 invoke-static {v0}, _m_j/u0g.Oooo0OO:(Ljava/lang/String;)I` → `|0007 if-ne v0, v1, +3`。
- `isMiioDevice:()Z` @ `51a90c`，同形：`|0000 iget Device.model` → `|0002 invoke-static u0g.Oooo0OO` → `|0007 if-ne v0, v1, +4`。

两者都是「把型号喂给同一个分类函数 `_m_j/u0g.Oooo0OO(String)I`，再与一个小常量比大小」，只是比对的常量不同 —— 属于**型号族判定**，方法体里没有 `iget Device.isOnline`、没有属性仓库调用、没有 JSON 读取。

**调用面**（`calls.tsv` 取次数，再对引用 dex 逐个 dexdump 抓 invoke）：`isBeaconOnly` 全包 **1 次**，唯一调用者 `_m_j/a41.o0000o`（classes10 `202ae2` |0031）；`isMiioDevice` 全包 **4 次**，三处在同一个 `_m_j/a41`（`o0000o` `202af6` |003b、`o0000oO0` `202c26` |0071、`o0000oOO` `202dc0` |0058），一处在 `com/smarthome/connect/bluetooth/MiConnectBleMatchActivity.onDeviceMatched`（classes8 `2d34a0` |0008，BLE 配对页）。

**是否碰在线态**：`_m_j/a41` 与 `MiConnectBleMatchActivity` 在 `mijia_online_readers.py` 的 FIELD（163）/GETTER（65）/PROP（115）三个名单里**全都 grep 不到** ⇒ 它们既不读 `Device.isOnline` 字段、也不调 `isOnline()/isOnlineAdvance()`、也不走属性仓库。因此这两个谓词的返回值不会被任何在线态读取路径消费。

### 结论

1. `BleDevice.isOnlineAdvance()` **没有第三条分支**：它就是附七十三 记的「恒 true 覆写」，`isBeaconOnly`/`isMiioDevice` 只是给 `_m_j/a41` 与 BLE 配对页做型号族判定的独立谓词。模拟设备即使被 `pickDeviceClass` 选成 `BleDevice`，在线态也是恒定 true，与型号字符串无关。
2. 因此**不需要**为这两个谓词加任何钩子；`DeviceBeanFactory.pickDeviceClass` 的选型也可以完全按「成员面/开销」决定，不必迁就型号分类。
3. 残余（未取值）：`_m_j/u0g.Oooo0OO` 的返回值域与两个比对常量的具体数值没有逐一定名 —— 本轮判定不需要它们（调用者不在在线路径上）；若将来要按型号族做行为分支再回头读。
4. E 组至此只剩「需真机验证」的两项（623 旋转/深浅色后卡片重建、`$commonInfoData` 偶空），静态侧无新线索，后续轮次不再重推。

## 附八十：模拟设备的首页卡片大小 —— 读、解析、写三处全断，v632 用模块档位接管

用户报的是「虚拟设备在米家不支持切换卡片大小」。601 字节码把这条链读完后，结论是三处断点叠在一起，任何一处不补都切不动。

### 一、读：`Device.getCardSize()` 只认内存里的两个位

`com/xiaomi/smarthome/device/Device.getCardSize:()I`（601 classes10，头 `@5246bc`，27 cu，regs=5）不读任何配置：

```
|0000 iget v0, p0, Device.comFlag:I
|0004 shr-int/lit8 v0, v0, #6      // bit6
|0008 and-int/lit8 v0, v0, #1
|000c shr-int/lit8 v1, p0, ... #0xb // bit11
|0010 and-int/lit8 v1, v1, #1
|0014 if-nez v0, 001c  → return 2  // 只有 bit6 = 大卡片
|0018 if-nez v1, ...   → return 1  // 只有 bit11 = 小卡片
                      → return 0   // 都没有 = 中卡片（默认）
```

模块侧 `grep -rn "comFlag|cardSize|card_size" app/src/main/java` **零命中** ⇒ 模拟设备的 `comFlag` 一直是构造时的原值 ⇒ `getCardSize()` 恒 0 ⇒ 米家永远认为它是中卡片。

### 二、解析：大卡片还要过一串云端能力门

`CardScale$Companion.OooO00o(Integer, Device, Z)`（601 classes11 `@6e1e3c`）的映射是 1→`Min`、0→`Middle`、2→`new Max(false)`；**只有 Max 分支继续往下走**：

```
|0031 if-eqz Device → 0129（退回 Middle）
|0033 homeroom/o00Ooo.OooOO0O(Device)Z          // 非 MijiaCard 平台
|0047 newui/mainpage/OooOOO.Oooo00o(model)Z      // 黑名单，日志 "isTinyMaxScaleAvailable fail in blacklist"
|0060 _m_j/v6.Oooo(model)Z                       // 车机白名单
|0073 newui/card/o000000.OooO0oo(did) → Pair.second:SpecDevice
|00xx newui/mainpage/OooOOO.OooOO0(model, spec, LargeDeviceConfig$Platform.MijiaCard, pid)
                                                  // 云端大卡机型配置，失败日志 "... fail  spec is null"
```

假 did 既拿不到 `SpecDevice`，也没有云端大卡机型配置，所以哪怕把 `cardSize` 写成 2，也会解析回 `Middle`。长按菜单（`newui/edit/EditMenuFactory$getEditAction$1.invokeSuspend`）正是拿这套解析结果做 `instance-of Min/Middle/Max` 统计来决定三档项，所以「大卡片」这一项根本不会出现。

### 三、写：`/v2/home/card_scale_set` 对假 did 必然失败

菜单点击后的写入口是 `com/xiaomi/smarthome/support/CardScaleApi`：
- 601：`OooO00o(Home, List<String> dids, int cardSize, Continuation):Object`（协程版，`classes12`）
- 623：`OooOOo(Home, int, List<String>, List<Device>, params):Unit` / `OooOOO0(Home, int, List<String>, params):Unit`（`classes21`）

请求体是 `homeId / owner_uid / card_size / dids`，打 `/v2/home/card_scale_set`（601 `classes12` `L_m_j/jg2;`，另一条 `/smh/set_modules_card_scale` 在 `L_m_j/kg2;`）。成功回调里才改 `comFlag`：

```
cardSize==0 → and-int #0xfffff7bf（清 bit6/bit11）
cardSize==1 → 清 bit6，or 0x800（bit11）
cardSize==2 → 清 bit11，or 0x40（bit6）
```

假 did 在云端返回的 `fail_list` 里，这段成功分支压根不跑 —— 就算菜单里点了，也不会留下任何本地状态。

### 四、v632 的做法

1. `SimDevice.cardSize`（0=中 / 1=小 / 2=大，默认 0；只在非 0 时写 JSON，老配置指纹不变），设备编辑页新增「首页卡片大小」三档下拉。
2. `CardSizeHook`（组 `card-size`）：
   - `Device.getCardSize()` → 模拟设备直接回记忆档位（`after` 里 `setResult`）；
   - `CardScale$Companion.OooO00o(Integer,Device,Z)` → 模拟设备按记忆档位直接给 `Min.INSTANCE` / `Middle.INSTANCE` / `new Max(false)`，**绕开上面的云端能力门**；
   - `CardScaleApi` 的写入口按形状挂两种签名（601 协程版、623 的 `(Home,int,List,...)` 两型）：假 did 的写落模块配置、顺手把该条 `Device.comFlag` 的两位改好，然后跳过网络；全部是假 did 时按成功返回（`kotlin.Unit` 由宿主 ClassLoader 反射取，模块自身不依赖 kotlin）。
3. 档位随配置走：米家重启/重建 `Device` 实例后依旧按配置回答，不依赖宿主内存态。

### 五、仍需真机确认的一点

`Max(false)` 与宿主自己走通时构造的实例一致（601 `@6e1e88` `invoke-direct {v8, v0}`，v0 即 `const/4 #0`），所以 `CardScale` 这一层是等价的；但**大卡布局本身**由宿主按 `CardScale` 选格子尺寸/内部排版，假设备缺少云端下发的部分字段时是否完整，静态判不了。若真机上出现大卡格子留白/错位，再按具体缺项补（不是这张钩子挂了，而是内容字段缺失）。

### 六、更正（2026-12-20 自检轮）：601 上这个类名不存在，见附八十五

本节第一段说「菜单点击后的写入口是 `com/xiaomi/smarthome/support/CardScaleApi`」，以及「四、v632 的做法」第 2 条里那个「601 协程版形状」——**对 601 不成立**，只对 623 成立：

- 601 的 dex 里没有 `com.xiaomi.smarthome.support.CardScaleApi` 这个类（`index.tsv` 零行），所以 v632 挂的三条 `CardScaleApi` 在 601 上必然 `SKIP`，不是类加载时机问题；
- 601 的真写入口是匿名实现 `com.xiaomi.smarthome.support.OooO00o`（`OooO00o:(Home;List;I;Continuation)` 入边 7 = `setCardScale`，`OooO0O0` 入边 2 = `setCategoryCardScale`），且先过 `Home.getPermitLevel() >= 9`，不足直接 `return Boolean.FALSE`，请求根本不发；通过才由 `_m_j/jg2` 组 `/v2/home/card_scale_set`；
- 结论不变：模块内设档位 → v634 改写 `UIModel$DeviceModel.scale` 仍是唯一稳的路径；上面那条「601 协程版」钩子若将来要补，目标类得换成 `support.OooO00o`，并处理 permitLevel 早退。

详细字节码证据（偏移、入边、请求组装）见附八十五。

## 附八十一：v632 装上去还切不动 —— 判定与 v633 的做法

### 一、先把两种失败分开

真机回执「卡片大小切换还是不生效」时，静态上三处挂点全在（附八十），所以只剩两类原因：

1. **钩子没命中**：米家版本里 `Device.getCardSize` / `CardScale$Companion.OooO00o` / `CardScaleApi` 换了类或形状；
2. **钩子命中了，但首页没重建**：宿主首页的 `CardScale` 不是在渲染时现算的，而是在
   `feature.vm.repository.NormalRoomRepository#getMemoryLatest` 建 `UIModel` 时算一次并挂进模型：
   601 `NormalRoomRepository$getMemoryLatest$uiModels$1.invokeSuspend` 里
   `|00a3 invoke-virtual Device.getCardSize()` → `|00ac` 取 `$useTiny` → `|00b1` `homeroom/o00Ooo.OooOO0O(Device)`
   → `CardScale$Companion.OooO00o(Integer, Device, Z)`，结果塞进 `UIModel.CameraModel` 或设备模型。
   模块侧（另一个进程）改 `SimDevice.cardSize` 只改配置文件，**不会让宿主这份内存模型重建**，
   所以本次首屏、乃至切回米家后的旧列表都还是老的档位。

`calls.tsv` 侧证据：601 里 `Device;.getCardSize:()I` 共 20 条入边，其中 `feature/vm/repository` 占了
10 条（`CarRoomRepository$getMemoryLatest$2` 4、`CommonRoomRepository$getMemoryLatest$4` 2、
`NormalRoomRepository$getMemoryLatest$uiModels$1` 2、`NormalRoomRepository.refresh` 1、
`HouseNormalRoomRepository$...$uiModels$1` 1），另外还有 `EditMenuFactory$getEditAction$1`（菜单）与
`_m_j/qf9/u60/l72/aw4` 几处零散读取 —— **首页这条路就是 `getMemoryLatest`，不是每帧重算**。

### 二、v633 做的三件事

1. **设备 Bean 也写 `comFlag`**：`DeviceBeanFactory.fillCommonFields` 末尾按 `cfg.cardSize` 改
   bit6/bit11（RMW，其它位不动）。以前只有 `CardSizeHook` 在拦写时才改，宿主自己那条
   `getCardSize()` 路径（长按菜单门控、旧版首页/别处的 `Device` 实例）始终读到 0。
2. **体检页给出可判读的数字**：新增一项「首页卡片大小 X 大 / Y 小 / Z 中」，说明里带
   `card-size` 组在钩子报告里的状态与细节（`读档位=1 解析=1 写入口=2` 这种），
   没上报就提示去「实时调试 → 重启作用域」。这样下一次回执能直接区分「钩子没命中」和「首页没重建」。
3. **文档口径**：改完档位要让米家重建首页（最近任务划掉再打开，或在长按菜单里重选一次档位），
   这句话同时写进体检说明和 changelog，避免再被当成「功能没生效」。

### 三、没做的事

- 没有去强行触发宿主首页刷新（跨进程让 `NormalRoomRepository` 重跑 `getMemoryLatest` 需要一个稳定入口，
  静态上没找到能安全调用的；硬调 `refresh` 容易把用户当前 tab/滚动位置打乱）。
- 大卡内部内容字段是否齐仍要真机看（同上节末尾）。

## 附八十二：诊断包显示钩子全挂上，卡片仍不变 —— 断点在 UIModel.scale

### 一、诊断包给出的确定事实（601 / v633 / 小米 23127PN0CC）

`hookReport.rows` 里 `card-size` 组：

- `com.xiaomi.smarthome.device.Device` → **OK**（`getCardSize` 名字+形状命中）；
- `com.xiaomi.smarthome.newui.v10.CardScale$Companion` → **OK**（解析链命中）；
- `com.xiaomi.smarthome.support.CardScaleApi` ×3 → SKIP「类尚未加载，已交侦察兵」；
- `install` → OK「读档位=1 解析=1 写入口=0 首页模型=0」。

也就是说：**读值与解析两处钩子都挂上了**，问题不在挂点。

另一条同样关键：诊断包里 15 台模拟设备的 JSON **全部没有 `cardSize` 键**（`toJson` 只在非 0 时写），
说明用户那次「切大卡片」根本没落到模块配置里 —— 走的是米家自己的长按菜单，而写入口
`CardScaleApi` 那一版是 SKIP，云端的 `fail_list` 把假 did 排除，宿主成功后改 `comFlag` 的分支没跑。

### 二、为什么读值钩子挂着也不管用

首页网格渲染时用的是 `UIModel$DeviceModel` 里那份 `CardScale`（字段名 `scale`，data class 的 val），
构造签名两种：

```
<init>(MainPageDeviceModel, List, CardScale, Z)V
<init>(MainPageDeviceModel, List, CardScale, Z, I, L_m_j/r54;)V
```

模型的 `scale` 是在 `NormalRoomRepository#getMemoryLatest` 相关协程里建模型时算好塞进去的；
渲染端（`DeviceMainGrid*ViewHolder.bind`）只读模型，不会再问 `Device.getCardSize()`。
所以模块侧改档位后，只要那份模型还在内存里，**读值钩子就算返回 2，网格也不会重排**。

### 三、v634 的做法

1. hook `UIModel$DeviceModel` 的两个构造（after）：从 `args[0]`（`MainPageDeviceModel`）读 `did`，
   命中模拟设备就把 `scale` 字段改成 `scaleFor(sim.cardSize)`（`Min` / `Middle` / `new Max(false)`）；
2. 模块侧给出自己的入口：设备列表长按菜单第二项「首页卡片大小：大/中/小」，
   选完立即落配置并提示「回米家首页若没变，划掉米家重开」；
3. 设备 Bean 注入时继续写 `comFlag` 位，宿主自己那条 `getCardSize` 路径也一致。

### 四、仍要真机看的一点

`Max(false)` 下大卡格子的内部内容（标题/副标题/按钮区）是否完整，静态判不了；
若出现大卡留白，属内容字段缺失，不是这条链的问题。

## 附八十三：设备编辑页底部两颗按钮为什么看着黏在一起（v635）

现象：真机截图里「取消 / 保存」两个药丸之间看不出缝。布局里 `btn_save` 本来就有
`layout_marginStart="@dimen/space_8"`，但屏幕是 3x，8dp≈24px，两个同色半透白药丸
在深绿背景上几乎并成一条。v635 把间距改成 `space_12`（12dp），v636 再加到 `space_16`（16dp），字号/高度/圆角/底色一律不动，
仍与型号库那套药丸同源；布局注释同步写清「为什么加宽」，免得以后又按「跟型号库同一档」改回去。

补充（v636）：同一页里「HA 映射设置」与「再次应用映射到同型号」是上下相邻的两颗药丸，
创建时 `topMargin` 为 0，比底部那对更像一条整块；v636 给后者补了 10dp 上间距。
其余药丸（真设备转发、HA 弹窗里的整机识别/编辑/校验、模板复制粘贴）本来就带 `SPACE_L`/`SPACE_M`，未动。

## 附八十四：语音页与「更多」页重复的三个入口（v637）

现象：语音指令表页面顶部有「导出 / 导入 / 回退到备份」三颗药丸，而「更多」页已经有
「导出配置（含语音指令表）」「导入配置」「恢复上一版」；两处各摆一套，用户要在两个地方
记同一件事。回退备份同样重复：语音表有 `voice.backup.json` / `voice.import-backup.json`
两份备份 + 撤销上次改动，而配置侧有 3 代 `devices.bak.json`。

做法（只动入口，不动数据）：

- 语音页撤掉那三颗，只留「刷新」「生成语音指令表」，原位置留一行说明指向「更多」；
- 「更多 → 导入」先选范围：`全部设备配置`（文件/剪贴板）或 `语音指令表`（转调
  `VoiceRulesPage.importFromCenter()`，即原来的 JSON / CSV / 多文件按序导入）；
- 「更多 → 恢复上一版」先选范围：`设备配置上一版`（3 代任选）或 `语音指令表上一版`
  （转调 `VoiceRulesPage.rollbackFromCenter()`，列出生成前/导入前/撤销上次改动）；
- 语音页内部的提示文案统一改成「更多 → 恢复备份」，按钮撤了不留悬空指路。

这样「导出/导入/回退」各只有一套实现，语音页顶部也少掉一排药丸。

## 附八十五：601 上 `CardScaleApi` 永远是 SKIP —— 那个类在 601 里根本不存在，写入口是匿名实现 `support.OooO00o`

v633 的诊断包里 `card-size` 组三条 `CardScaleApi` 全是 SKIP，当时的解释是「类未加载，交侦察兵」。本轮自检顺这条线回 `calls.tsv`，结论要改：**601 的 dex 里没有 `com.xiaomi.smarthome.support.CardScaleApi` 这个类**（`/tmp/aud601/index.tsv` 零行），`hookOptional` 记 SKIP 不是加载时机问题，是目标不存在，以后不必再按「等类加载」排查。

### 601 侧：只剩两个孤儿 continuation，名字是旧接口的残留

| 类 | 方法 | 入边 |
|---|---|---|
| `com.xiaomi.smarthome.support.CardScaleApi$setCardScale$1` | `<init>(Lcom/xiaomi/smarthome/support/OooO00o;L_m_j/sm3;)V` | 1 |
| `com.xiaomi.smarthome.support.CardScaleApi$setCategoryCardScale$1` | `<init>(Lcom/xiaomi/smarthome/support/OooO00o;L_m_j/sm3;)V` | 1 |

两个 continuation 的宿主参数都是 `Lcom/xiaomi/smarthome/support/OooO00o;`，说明 `CardScaleApi` 被 R8 收缩成一个匿名实现类 `support.OooO00o`，只有内部类名被保留了下来 —— 按名字找类会扑空。

### 真实写入口：`com.xiaomi.smarthome.support.OooO00o`（classes12）

| 方法 | 入边 | 对应 |
|---|---|---|
| `OooO00o:(Lcom/xiaomi/smarthome/homeroom/model/Home;Ljava/util/List;ILkotlin/coroutines/jvm/internal/ContinuationImpl;)Ljava/lang/Object;` | **7** | `setCardScale` |
| `OooO0O0:(Lcom/xiaomi/smarthome/homeroom/model/Home;Ljava/util/List;ILkotlin/coroutines/jvm/internal/ContinuationImpl;)Ljava/lang/Object;` | **2** | `setCategoryCardScale` |

`OooO00o` 的 `@5383xx` 段读下来是这样一条链：

1. `@538420 invoke-virtual {v10}, Lcom/xiaomi/smarthome/homeroom/model/Home;.getPermitLevel:()I` → `@538428 const/16 v4, #int 9` → `@53842c if-ge v13, v4`；
2. 不满足就 `@538430 sget-object Boolean.FALSE` + `@538434 return-object` —— **permitLevel < 9 直接返回 false，请求一个字节都不会发**；
3. 满足才 `@538436 new-instance L_m_j/jg2;` → `@53843a invoke-direct {v13, v10, v12, v11, v0}, L_m_j/jg2;.<init>:(Home;ILjava/util/List;I)V` → `@538440 invoke-static {v13}, L_m_j/j8a;.OooO0OO:(L_m_j/xd6;)Lcom/xiaomi/smarthome/core/entity/net/NetRequest;`，由 `j8a` 变成 `NetRequest` 发出。

请求体在 `_m_j/jg2.invoke(Object)Object` 里组装（`@2161xx`）：`Collection.isEmpty` → `new-instance JSONArray(Collection)` → `invoke-virtual L_m_j/gkb;.OooO00o:(Object,String)` 以 key `"dids"` 塞参；随后 `"$this$Request"` 走 `L_m_j/v48;.OooOo0` 非空校验，再 `const-string "/v2/home/card_scale_set"` / `"post"` 写进 `L_m_j/r8d;` 的 path 与 method 字段。`_m_j/jg2` 这个类只有两条入边：`@53843a`（上面这条）与 `@216246`（状态机自身重入），没有第三条旁路。

### 623 侧对照

623 是正常形态：`com.xiaomi.smarthome.support.CardScaleApi` 本尊在 dex 里，`OooOO0:(Home;Ljava/util/List;IL_m_j/cy5;)` **8** 条入边为最热，另有 `OooO0oo:(II)I` 4、`OooOOOO` 3、`OooOOo`/`OooOO0o`/`OooOOO0`/`OooOOo0` 各 2。∴ 同一个 `CardSizeHook` 目标在 623 能挂上、在 601 必然 SKIP，是两版混淆结果不同，不是版本新旧。

### 结论

1. 体检页 v633 起那条 `CardScaleApi=SKIP` 在 601 上**属预期**，不再算「交侦察兵待定」；
2. 若将来要让「米家长按菜单设卡片大小」在 601 上也生效，挂点应改成 `support.OooO00o.OooO00o`（顺带要处理 `permitLevel < 9` 的早退，否则连请求都组不出来），挂 `CardScaleApi` 永远挂不上。模拟设备所在家庭的 `permitLevel` 实际是多少，静态判不了，要真机取；
3. 用户当前走的「模块内设档位 → v634 改写 `UIModel$DeviceModel.scale`」不受这条影响，仍是唯一稳的入口；本附节只做归因，不动代码。

## 附八十六：`UIModel$DeviceModel` 的 3 个 `<init>` 形状里，钩子只覆盖 2 个

**问题**：v634 把档位改写挂在 `UIModel$DeviceModel.<init>` 上，靠的是「模型建好那一刻改 `scale` 字段」。可这个类到底有几个构造器形状？漏挂一个就是一条静默失效路径。

### 一、两版都是 3 个形状（`index.tsv` 逐字）

601 与 623 的 `Lcom/xiaomi/smarthome/newui/v10/UIModel$DeviceModel;.<init>` 都只有下面三条：

```
(ILcom/xiaomi/smarthome/mainpage/model/MainPageDeviceModel;Ljava/util/List;Lcom/xiaomi/smarthome/newui/v10/CardScale;Lkotlinx/serialization/internal/SerializationConstructorMarker;)V   ← 序列化构造器
(Lcom/xiaomi/smarthome/mainpage/model/MainPageDeviceModel;Ljava/util/List;Lcom/xiaomi/smarthome/newui/v10/CardScale;Z)V                                                                    ← 4 参正式构造器
(Lcom/xiaomi/smarthome/mainpage/model/MainPageDeviceModel;Ljava/util/List;Lcom/xiaomi/smarthome/newui/v10/CardScale;ZIL_m_j/r54;)V（623 为 L_m_j/rw6）                                    ← 6 参带 mask 合成构造器
```

`CardSizeHook.register()` 挂的是后两条（4 参一条、6 参用 `int`+`null` 通配一条），**第一条没挂**。

### 二、没挂的那条长什么样（601 classes11.dex，`@6e3800` 起）

```
000a: invoke-direct {v2, v3, v7}, UIModel.<init>:(ILkotlinx/serialization/internal/SerializationConstructorMarker;)V
000d: iput-object v4, v2, .data:MainPageDeviceModel
0019: iput-object v6, v2, .scale:CardScale      ← 直接落字段，不经过 4 参构造器
001b: const/4 v3, #int 0
001c: iput-boolean v3, v2, .nativeMaxFlag:Z    ← 恒 false
```

也就是说：走这条路的模型，`scale` 就是 JSON 里那个值，`nativeMaxFlag` 被强制 false，`CardSizeHook` 的 MODEL 处理器一条都不会执行。

入边同样只有 1 条，且唯一调用方是本类的序列化器：

```
1  Lcom/xiaomi/smarthome/newui/v10/UIModel$DeviceModel;.<init>:(I…SerializationConstructorMarker;)V   ← 来自 newui.v10.OooO0o;.deserialize
1  （623 同形，数值一致）
```

### 三、影响面：目前不构成「档位失效」，但它是唯一的漏点

- 首页正常刷新建模型走 4 参 / 6 参两条 → 已覆盖，这就是用户实测「大小可以改」的原因；
- `copy()`（601 `copy$default` 11 入边、`copy` 1 入边；623 10 / 1）内部调的是 6 参带 mask 那条 → 仍然覆盖；
- 只有「从 kotlinx JSON 还原出来的 `DeviceModel`」会带着序列化时的 scale 进来。序列化值若来自我们自己改过的模型，等于没影响；若来自更早的缓存快照，就会把档位退回去。

### 四、静态判不了的部分（如实记）

`newui.v10.OooO0o`（`UIModel` 的 `KSerializer` 实现）在 `calls.tsv` 里 **serialize / deserialize 都是零行** —— 它不是被直接调用，而是通过 `KSerializer` 接口分派、或从序列化器映射表里取出来用，静态调用图天然看不到。所以「decode 这条路在本机是否真的跑」没有静态证据可下结论，**不上真机不下判断**。

### 五、若将来要补

给 `CardSizeHook` 再加一个形状即可，注意 did 在 `args[1]`（`args[0]` 是 seen-bits 的 int）：

```java
HookSniper.hookOptional(cl, GROUP, CL_UI_DEVICE_MODEL, new String[]{"<init>"},
        HookSniper.Shape.of("void", "int", "MainPageDeviceModel", "List", "CardScale"),
        null, MODEL_SER);
```

本轮只记账不改代码：现有证据不足以证明这条路在跑，夜间时段不为了一个未证实的路径进位版本号。

## 附八十七：卡大小钩子五个形状 × 两版真实签名对照

**问题**：`CardSizeHook` 一共声明了 5 条形状（getCardSize 1 条、CardScale.Companion 1 条 + 兜底 1 条、CardScaleApi 3 条）。前两轮只查了 `UIModel$DeviceModel` 那条，剩下几条能不能落到真实方法上没系统对过。这一节把 5 条 × 两版列全。

### 一、`Device.getCardSize:()I`（`HookSniper.hook`，非可选）

| 版本 | 签名 | dex |
|---|---|---|
| 601 | `Lcom/xiaomi/smarthome/device/Device;.getCardSize:()I` | classes10.dex |
| 623 | 同上 | classes16.dex |

两版都在，`hook` 非可选也不会抛。

### 二、`CardScale$Companion` 的解析函数

601 的 Companion 一共只有 4 个方法，同形方法就一个：

```
OooO00o (Ljava/lang/Integer;Lcom/xiaomi/smarthome/device/Device;Z)Lcom/xiaomi/smarthome/newui/v10/CardScale;   ← 名字直接命中
OooO0O0 (Ljava/lang/String;Ljava/lang/String;)V
serializer ()Lkotlinx/serialization/KSerializer;  <init> ()V
```

623 没有 `OooO00o` 这个名字了，同形方法变成**两个**：

```
OooO0O0 (Integer,Device,Z)CardScale
OooO0oo (Integer,Device,Z)CardScale
```

两条都 7 个字符，落在兜底正则 `[oO0]{6,9}` 里；`mountOptional → resolve → hookHits` 的语义是「命中几个挂几个」，所以这两条会同时挂上，不存在「只挂到其中一个、另一条照样算错」的漏洞。

### 三、`support.CardScaleApi`（623 独有）

623 的这个类有 22 个方法，钩子三条形状的实际落点：

| 钩子形状 | 623 命中的真实方法 |
|---|---|
| `(Object, Home, List, int, Continuation)` | `OooOO0`、`OooOOOO`（`(Home,List,int,cy5)Object`，协程式） |
| `(Unit, Home, int, List, *)` | `OooO0Oo`、`OooOO0o`（`(Home,int,List,hkn)Unit`） |
| `(Unit, Home, int, List, List, *)` | `OooO0O0`、`OooOOo`、`OooO0o`、`OooOOo0`（带两个 List 的四个） |

合计 8 个写方法有钩子。601 侧这个类整个不存在（附八十五），三条形状全部 SKIP，属预期，不是漏挂。

### 四、结论与口径补充

1. 静态上 5 条形状在两版都能落到真实方法；601 上唯一的 SKIP 是 `CardScaleApi`，已知且已归因。
2. `UIModel$DeviceModel` 第 3 个构造器形状仍未挂（附八十六），那条不属于本节这 5 条，仍挂着「待真机证实是否在跑」。
3. **判定口径补充**：`newui.v10.OooO0o`（`UIModel` 的 `KSerializer` 实现）的 serialize / deserialize 在 `calls.tsv` 里是**零行**，因为它们走 `KSerializer` 接口分派，静态调用图看不到。以后遇到「序列化器方法 0 入边」不要直接判死代码；同理，一个方法的入边若只来自同类的序列化器（如附八十六 里那 1 条），也只说明「序列化解码会用到它」，不代表业务主路径在调它。

## 附八十八：623 的两个同形解析方法不是重载，是两条并行入口

**起因**：附八十七 记了「623 的 `CardScale$Companion` 有 `OooO0O0` / `OooO0oo` 两个同形方法，`hookHits` 全挂，不会漏」，但没回答「它俩是什么关系」。如果只是重载或一个转调另一个，挂两个就是冗余；如果各走一条路，那挂两个是**必需**。这一节把方法体逐指令和调用方族都摊开。

### 一、签名一样，函数体完全不一样

两个方法都在 `classes39.dex`，签名都是 `(Ljava/lang/Integer;Lcom/xiaomi/smarthome/device/Device;Z)Lcom/xiaomi/smarthome/newui/v10/CardScale;`。

| | `OooO0O0` | `OooO0oo` |
|---|---|---|
| `registers` / `ins` | 7 / 4（`v4`=Integer、`v5`=Device、`v6`=boolean） | 5 / 4（`v2`=Integer、`v3`=Device、`v4`=boolean） |
| `insns size` | 93 | 47 |
| 开头 | `const/4 v0,#0` / `const/4 v1,#1`，然后**读 Integer**：`intValue` → `if-ne v2,v1`（`==1`→`CardScale$Min.INSTANCE`）/ `if-nez v2`（`==0`→`CardScale$Middle.INSTANCE`）/ `==2`→`new-instance CardScale$Max` + `<init>(Z)V` 传 `v0`(=false) | `@0000 const/4 v2,#int 0` —— **第一条指令就把 Integer 形参那块寄存器覆盖成 0，之后全程没再读它** |
| 接着 | `instance-of CardScale$Max` → 不是 Max 直接 `return-object`；是 Max 再过门 | 无整数分支，直接进门 |
| 门谓词 | `MultiHomeDeviceManager.OooOOoo(Device)` → `Companion.OooO0Oo(Device)`（且 boolean 参数为真才走）→ `Companion.OooO0OO(Device)`，命中分别给 `Max(true)` / `Max(false)`，都不中给 `Middle` | `MultiHomeDeviceManager.OooOOoo(Device)` → `Companion.OooOO0(Device)` → `Companion.OooO(Device)`，同上给 `Max(true)` / `Max(false)` / `Middle` |
| 边界 | — | `if-eqz v3` 在 `@0001`：**device 为 null 直接 `new Max(false)` 返回**（不是 Middle） |

两套门谓词还是两组不同的方法（`OooO0Oo`/`OooO0OO` 对 `OooOO0`/`OooO`，都是 `(Lcom/xiaomi/smarthome/device/Device;)Z`），所以「换一组门」不是简单重构，是两套判定。

`OooO0oo` 的入参几乎全废：Integer 不用、boolean 只影响走不走 `OooOO0` 那道门。这基本可以断定它是**新版门驱动签名**——卡片档位在外面定，这个方法只负责「这个设备配不配大卡」。

### 二、调用方是两个互不相交的族

`OooO0O0`（23 处入边）：

```
feature/vm/repository/AssignRoomRepository.OooO0Oo ×2
feature/vm/repository/CarRoomRepository$getMemoryLatest$2.invokeSuspend ×4
feature/vm/repository/CommonRoomRepository$getMemoryLatest$4.invokeSuspend ×4
feature/vm/repository/NormalRoomRepository$getMemoryLatest$uiModels$1.invokeSuspend ×2
feature/vm/repository/NormalRoomRepository.refresh ×1
feature/vm/repository/RawRoomRepository.OooO / .OooO0o0 ×2
L_m_j/w31$OooO00o.OooOO0o / .OooOo0O ×2
L_m_j/aag.OooOO0 ×1
newui/widget/EditOperations.OooOOo0、EditOperations$OooO00o.OooO00o ×2
newui/edit/EditMenuFactory$OooO00o.OooOo00 ×1
L_m_j/n1f.o0OOO0o ×1
```

`OooO0oo`（1 处入边）：

```
data/HouseNormalRoomRepository$getMemoryLatest$uiModels$1.invokeSuspend  @107410 |00ae
```

一个在 `feature.vm.repository`，一个在 `data`，两族没有任何交集。

### 三、601 对照：只有一条，而且 `data` 包那条根本不解析 scale

601 的 `Companion` 同形方法只有 `OooO00o` 一个（22 处入边），`classes10.dex` 里的调用方类全在 `feature/vm/repository`（`CarRoomRepository$getMemoryLatest$2`、`CommonRoomRepository$getMemoryLatest$4`、`NormalRoomRepository`、`NormalRoomRepository$getMemoryLatest$uiModels$1`、`OooO00o`、`Oooo000`）加两个混淆类 `_m_j/aw4`、`_m_j/oq8`。

而 601 的 `data/HouseNormalRoomRepository$getMemoryLatest$uiModels$1.invokeSuspend` 只调了 `Companion.OooO0O0:(Ljava/lang/String;Ljava/lang/String;)V`（两字符串的日志函数，`@518e24` / `@518ea4` 两处），**没有调解析函数**。也就是说 623 才给 `data` 包这条老路径补上 scale 解析——这正是 623 上「必须挂两条」的来源。

### 四、对模块的影响

`CardSizeHook` 在这两条上都是 `before` 直给（按模拟设备的 `cardSize` 返回 `Min` / `Middle` / `Max(false)`），不依赖方法体内部逻辑，因此：

1. 两条都挂 = 两条都被短路，覆盖成立（附八十七 的结论不变，现在有了「为什么必须两条」的证据）。
2. `OooO0oo` 那套「device 为 null → `Max(false)`」的怪边界对我们无影响，`before` 不会走到它。
3. 反过来说：**如果哪天改成 after 改返回值而不是 before 直给**，两条必须分开写判定——`OooO0oo` 忽略档位整数，after 只能按我们的配置整体替换，`OooO0O0` 那条则在 Max 内部还带 boolean 分支。目前不改，记在这里防止以后走回头路。
4. `data` 包这条在 623 上只有 1 处入边、`<init>` 也只有 1 处，是否是热路径静态判不了（若是靠工厂/反射建出来的，`calls.tsv` 只会给 1）。不追加动作，真机验证时看首页有没有出现「同一屏一半大卡一半中卡」即可反推两条是否都在跑。

## 附八十九：`data` 包那条老路径是「子类覆写 + 父类虚调」，入边记在父签名上

**起因**：附八十八 留下「`OooO0oo` 只有 1 处入边，这条老路径到底活不活，静态判不了」。这一轮把它查穿了——答案是活，而且卡点正好是一个最容易误判的口径。

### 一、静态入边会骗人：子类那 1 条是协程自重

`data.HouseNormalRoomRepository` 整个类只有 3 个方法：

```
<clinit>           1 入边
<init>(String,String,HomeRoomFreqSceneRepository,vxn,ixn,FreqCameraRepository,ThirdDeviceRepository,List)V   1 入边（来自 Companion.get）
getMemoryLatest(cy5)Object                                                                                   1 入边（来自自己的 $getMemoryLatest$1.invokeSuspend）
```

看上去 `getMemoryLatest` 只被自己的续体回调，像死代码。问题出在**看的是子类签名**。

### 二、它是覆写，调用点写在父类类型上

`dexdump` 的类头：

```
Class descriptor : 'Lcom/xiaomi/smarthome/data/HouseNormalRoomRepository;'
Access flags     : 0x0011 (PUBLIC FINAL)
Superclass       : 'Lcom/xiaomi/smarthome/feature/vm/repository/NormalRoomRepository;'
```

`feature/vm/repository/NormalRoomRepository;.getMemoryLatest:(L_m_j/cy5;)Ljava/lang/Object;` 有 **2 条入边**，两个调用点都在协程里：

```
classes6.dex  feature/vm/NormalRoomViewModel$1$state$1.invokeSuspend   @247a30 |0020: invoke-virtual {v4, v3}, …NormalRoomRepository;.getMemoryLatest
classes6.dex  feature/vm/NormalRoomViewModel$2.invokeSuspend           @2481ac |0068: invoke-virtual {v8, v7}, …NormalRoomRepository;.getMemoryLatest
```

`invoke-virtual` 打在父类签名上，运行时落到实际对象的覆写实现。所以这 2 条入边同时代表「父类实现」和「所有子类覆写」的调用点。

### 三、实例链是通的，而且挂在真实 UI 上

```
fragment/HouseNormalRoomFragment.o00000O0()        → data/HouseNormalRoomViewModel      （7 条入边）
fragment/MultiDeviceFragmentV2.o000000o()          → data/HouseNormalRoomViewModel      （4 条入边）
data/HouseNormalRoomViewModel$Companion.obtain(…)  → 3 条入边
  └ $Companion$obtain$1.create  @1077ca |000d: invoke-virtual … Repository$Companion.get:(String,String,List)
      └ data/HouseNormalRoomRepository$Companion.get  @107186 |000f: new-instance
          @1071a6 |001f: invoke-direct/range {…}, HouseNormalRoomRepository;.<init>
data/HouseNormalRoomViewModel.<init>  @107952 |000f: invoke-direct {v1,v2,v3,v4,v5},
      feature/vm/NormalRoomViewModel;.<init>:(Ljava/lang/String;Ljava/lang/String;L…/NormalRoomRepository;…)
```

关键就是最后一行：data 版 ViewModel 的父类是 `feature/vm/NormalRoomViewModel`（`Access flags 0x0001 PUBLIC`，父类 `L_m_j/xsu;`），它构造时把 data 仓库**当父类引用**传进基类，基类那两个协程再虚调 `getMemoryLatest` → 命中覆写 → `$uiModels$1` → `Companion.OooO0oo`。

同理 `data.SingleDeviceMiddleCardRepository` 也是 `extends NormalRoomRepository`，`getMemoryLatest` 也只有 1 条自重入边。

### 四、判定口径（已写进 `tools/mijia_callgraph.py` docstring）

判一个**子类覆写**的方法死没死，三件都要看：

1. **父类签名的入边**（不是子类的）；
2. **父类/基类里那个字段的类型**（虚调是打在字段类型上的）；
3. **实例从哪构造**（谁 new 的、new 完传给谁）。

只看子类签名会得出「1 条自重 = 死」的错误结论。这和 docstring 里原有的「接口/抽象方法被动态分派」是同一类坑，只是这次覆写的是**具体父类方法**、不是接口方法，所以更容易漏。

### 五、对模块的结论

1. 623 上第二个 `CardScale$Companion` 挂点（`OooO0oo`）**不是挂了个空形状**：房间页（`HouseNormalRoomFragment` / `MultiDeviceFragmentV2`）这条链运行时会真的走到它，因此附八十七「两条都挂」是必要且有效的。
2. 601 同结构（`data.HouseNormalRoomViewModel extends feature/vm/NormalRoomViewModel`，父类 `getMemoryLatest` 同样 2 条入边），但 601 的 data 仓库覆写体内只调两字符串日志函数、不解析 scale —— 与附八十八 一致，601 只有一条入口。
3. 之前担心的「同一屏一半大卡一半中卡」不会出现：两条入口的档位都由同一个 `CardSizeHook` before 直给。

## 附九十：夜检提速 —— 审计产物挪出 `/tmp`，用软链接缓存

**起因**：夜检要求每轮都跑三项自检，其中两版离线审计是重活。云端 vm 的 `/tmp` 每轮之间都会被清空（本夜已实测多次），于是每轮都得重拆一遍 242MB / 280MB 的 apk —— 时间全花在重复劳动上，不是查案。

### 一、做法

新增 `tools/mijia_audit_cache.py`：

```
python3 tools/mijia_audit_cache.py ensure 601     # 有缓存：0.07s 建个软链接就完
python3 tools/mijia_audit_cache.py ensure 623
python3 tools/mijia_audit_cache.py status         # 看缓存体积 / stamp
python3 tools/mijia_audit_cache.py clean          # 换 apk 后手动清
```

- 审计目录落在 `~/.cache/mijia-audit/aud<ver>/`，跨 `/tmp` 清空存活；
- `/tmp/aud<ver>` 是**软链接**指过去，只存一份数据（601 303MB + 623 578MB ≈ 882MB，磁盘余量 8.9G 够）；
- 缓存键 `.stamp` = `apk 绝对路径 + 文件大小 + mtime`，三者任一变化即判过期、删了重建。不比内容摘要：夜检期间 apk 不会原地改，省几秒。

**脚本不解析、不改写任何审计产物**，只负责「放哪儿 / 要不要重建」。产物布局与 `--workdir /tmp/aud601` 完全一致，所以下游命令一个字都不用改。

### 二、实测

| 步骤 | 耗时 | 说明 |
|---|---|---|
| 首次 `ensure 601` | 35.2s | 含拆包 + 建索引（546,100 方法）+ 调用图（307,547 调用） |
| 首次 `ensure 623` | 61.3s | 82 个 dex、851,003 方法、445,749 调用 |
| 二次 `ensure 601/623` | 0.07s / 0.07s | 纯建软链接 |
| 601 在线态读取器（走软链） | 20.0s | 与直跑结果 `md5 339a1734…` 逐字节相同 |

也就是说：**一轮夜检的重复开销从「两版重拆」降到 0.14s**，剩下只有读取器本身那 20s 级。

### 三、口径（别和既有判定混）

1. 缓存只影响**存放位置**。`calls.tsv` 第 1 列仍是入边数，`index.tsv` 第 2 列仍是 static 标志位（不是入边数），判死活只看 `calls.tsv`；
2. 缓存**不会**让旧结论变对：apk 一换 stamp 就失效，重建走的是同一个 `mijia_offline_audit.py`；
3. 若 `/tmp/aud<ver>` 已存在且是**真目录**，`ensure` 会先重建到缓存、再把它删掉换成软链 —— 不「收养」来路不明的目录，避免用错 apk 的审计结果；
4. `~/.cache` 不在仓库里，`.gitignore` 不需要动。

### 四、仍然每轮必做（缓存替代不了）

- `check_version_consistency.py`（秒级）；
- 两版在线态读取器本身（601 ~20s、623 ~40s）—— 它读 `calls.tsv`，缓存只省掉上面的重建；
- 数字与基准逐字比对，CLOUD_ONLY 新增要逐条看读取路径。

## 附九十一：入口重复能不能机器查 —— 130 个入口的对号结果

**起因**：用户反复说「按钮太多、入口重复」。v637 收掉了语音页那三颗（导出/导入/回退收进「更多」页），但「还有没有」这种问题靠肉眼看 4000 行的 `MainActivity` 不现实，看着像没有、实际还藏着，或者反过来把一对正常开关误当重复。所以这轮不做新功能，做一把**能反复用的尺子**。

### 一、工具：`tools/mijia_entry_audit.py`

```
python3 tools/mijia_entry_audit.py                 # 扫全部 ui/*.java
python3 tools/mijia_entry_audit.py MainActivity    # 只看一个文件
python3 tools/mijia_entry_audit.py --verbose       # 连独占动作也打出来
```

口径（很粗，只看源码文本）：

1. 入口 = `xxx.setOnClickListener(v -> …)` / `…(this::method)`，`xxx` 最后一段当入口 id（`b.pageMore.rowExportConfig` → `rowExportConfig`）；
2. 动作 = 处理体里**最早**一个「真干活」标记，按位置取，不看先后优先级；
3. **提示类不算活**：`Toasts.show`、`setText/getText/setVisibility/setEnabled/addView/…`、`startActivity`（具体目标交给「打开 XxxActivity」那条接管）都在噪声表里；
4. 同一动作出现在 ≥2 个不同入口 id 上才记一条重复。

**括号配对而不是花括号配对**是这轮踩到的坑：表达式 lambda（`v -> doIt()`）没有花括号，按花括号截会把下一段代码吃进来。第一版正是这么错的 —— 结果 `Toasts.show` 被算成 18 个入口共用的动作、`打开 ShellCommandActivity` 冒出来 6 个入口，全是假的。改成「从 `setOnClickListener(` 起按圆括号配对（跳过字符串字面量）」之后噪声消失，`Toasts.show` 那 18 个入口降到 8 个、再去噪归零。

### 二、结果：37 个源文件 / 130 个入口 / 117 种动作 / 重复 9 组

| 动作 | 入口 | 判定 |
|---|---|---|
| `editThis` | 详情页 `statusHa` / `statusInitial` / `detailRoom` | 良性：三处都是「跳到编辑页」，只是从不同状态块点进去 |
| `setScope` | 设备库 `btnScopeAll` / `btnScopeFav` / `btnScopeRecent` | 良性：范围三选一，共用一个 setter |
| `copy` | 红外 `btnCopy` / 命令行 `btnCopyCall` / `btnCopyAm` | 良性：三页各自的「复制这条命令」，跨页同名不跨页重复 |
| `setSortField` | 设备库 `btnSortName` / `btnSortTime` | 良性：排序键二选一 |
| `toggleSort` | 首页 `btnSortName` / `btnSortTime` | 良性：同上（方向切换） |
| `batchEnable` | 批量栏 `batchOn` / `batchOff` | 良性：一个方法两个方向 |
| `refreshChips` | HA 总览 `t` / `reset` | 良性：改完筛选或重置后都要刷 chips |
| `打开 HealthActivity` | HA 总览 `toHealth` / 更多页 `rowHealth` | 良性：跨页快捷方式 |
| `打开 HaOverviewActivity` | 体检页 `toOverview` / 更多页 `rowHaOverview` | 良性：同上，互跳 |

**一句结论**：v637 收完之后，**导出 / 导入 / 回退 / 诊断包这四类「同一件事」在 `setOnClickListener` 形式下已经没有残留重复**。9 组重复全是一双开关共用方法、或者两页跳同一页，属于该有的。

### 三、工具的盲区（必须写清，否则会得出过强的结论）

> **更正（2026-12-20 第 49 轮）**：本节原写「动态拼的操作栏按钮它看不见」——**这句是错的**。`run` / `debug` / `dumpBtn` / `pickDir` / `resetDir` 都有 `.setOnClickListener`，第 49 轮实测全部被认出（`python3 tools/mijia_entry_audit.py HealthActivity --verbose` 能打出全部 10 个入口），详见附九十二。下面这张表保留，只当「动态按钮清单」用，**不当盲区**。

真正的盲区是 holder 写成调用表达式的那一批（`view.findViewById(R.id.xxx)` / `dlg.getButton(...)`），第 49 轮已补，见附九十二。动态按钮当前这些是：

| 页面 | 动态按钮 | 位置 |
|---|---|---|
| 体检页 | 运行体检 / 调试 / 导出诊断包 | `bar.addView(run|debug|dumpBtn)` HealthActivity:160/164/167 |
| 语音页 | 刷新 / 生成语音指令表（v637 后只剩这两颗） | VoiceRulesPage:295/296 |
| HA 总览 | 复制 / 撤销 / 筛选 chips | HaOverviewActivity:147/154/242 |
| 设备库 | 分页 tab | DeviceLibraryPage:1097 |
| 编辑页 | 批量栏（文本框 + 一个动作按钮） | DeviceEditActivity:1488/1517 |

也就是说「导出诊断包」在体检页只有一颗（`dumpBtn` → `onExportClick`），`HealthActivity:613` 那句「正在生成诊断包，请稍候…」是 `writeDump` 里的并发守卫（`exporting.compareAndSet` 失败时提示），**不是第二个入口**。之前记的「更多页 vs 体检页同名入口」在 更多页里其实只有 `rowHealth` 这一行跳转，没有第二个生成入口。

### 四、仍属「范围决策」的两处（脚本判不了，要用户拍板）

1. 行菜单「导出此设备配置」vs 批量栏「导出」：范围不同（单台 / 选中若干台），技术上都是 `Ui.redactChoice` → `Ui.list("导出到哪里")`，但**合并会让单台导出多两步**，不合并就一直是两套入口；
2. 「更多」页的「实时调试」（`rowShellCommand` → `ShellCommandActivity`）与体检页的「调试」（`debug` → `DebugActivity`）：**不是同一个页面**，只是名字像，用户观感上会当成重复。

这两条都不在这轮的改动范围里，等用户定。

## 附九十二：入口审计口径修正 —— 「动态按钮看不见」是错的

**起因**：第 48 轮把「动态 `addView` 操作栏看不见」写进了附九十一 §三。这轮先自己验一遍再谈别的：`HealthActivity` 那三颗按钮是 `Button run = button("重新体检"); run.setOnClickListener(v -> startCheck());`（源码 150–153 行），**它们有 `.setOnClickListener`**，按第 48 轮的正则本该被认出。实测 `--verbose` 打出 10 个入口，`run` / `debug` / `dumpBtn` / `pickDir` / `resetDir` 全在 —— 所谓「看不见」纯属我上一轮没跑就写。

工具本身的错确实有一处，但不在那儿。

### 一、真正的漏认：146 处点击，只认出 130

逐文件对齐 `grep -o "\.setOnClickListener" | wc -l` 与脚本认出的条数，四类写法全部漏：

1. **holder 是调用表达式**。旧正则要求 `.setOnClickListener` 前面紧跟一个标识符，于是
   `view.findViewById(R.id.about_close).setOnClickListener(…)`（AboutSheet 3 处、GlobalSwitches 2 处、HaSettingsSheet 2 处）、
   `dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(…)`（DeviceEditActivity 911/936）、
   `chips.get(i).setOnClickListener(…)`（DeviceEditActivity 2261）、
   `i.getRoot().setOnClickListener(…)`（DeviceLibraryPage 1571、MainActivity 3642）全被跳过。
   修法：不再拿 holder 当匹配条件，改为扫每一处 `.setOnClickListener(`，再**回头看前缀**：
   前缀以 `)` 结尾就取最近的 `R.id.xxx`，没有就退化成最后一个标识符（`getButton(...BUTTON_POSITIVE)` → `BUTTON_POSITIVE`、
   `i.getRoot()` → `getRoot`）。标识符 holder 的行为与旧版逐字一致。
2. **数组调用不在动作表里**。设备编辑页领域 chips 的处理体是 `picked[0] = d; render[0].run();`，
   `render[0].run()` 既不匹配 `Xxx.yyy(` 也不匹配本类方法，整条入口被判「无动作」。
   补 `ARRAY_CALL`（`name[...].method(` → `name.method`）。
3. **噪声表少两条**：`isChecked`（`if (sw.isChecked())` 是条件不是动作）、`setTextColor`（只改颜色）。
   不加它们，`GlobalSwitches.row` 的动作会记成 `sw.isChecked`、`HaSettingsSheet.btnTest` 记成 `testResult.setTextColor`。

### 二、修完的数字

| 指标 | 第 48 轮（有漏） | 第 49 轮（修后） |
|---|---|---|
| 认出的入口 | 130 | **142**（总 146 处点击） |
| 动作种数 | 117 | 124 |
| 重复组 | 9 | **12** |

新增三组，逐条看过全是该有的：

- `dlg.dismiss` × 4（AboutSheet `about_close`、DeviceHistoryDialog `close`、GlobalSwitches `switch_cancel`、HaSettingsSheet `settings_cancel`）—— 各弹窗自己的取消/关闭；
- `openUrl` × 2（AboutSheet `about_repo_row` / `about_upstream_row`）—— 关于页两行分别开仓库和上游；
- `applyFields` × 2（HaSettingsSheet `btnSync` / `settings_save`）—— 见下一节，**复合按钮，不是重复**。

### 三、复合按钮：只取第一个动作会误报

`HaSettingsSheet` 里「立即同步 HA 设备状态」和「保存」都先调 `applyFields(on, url, token, poll)`，
按「最早动作」口径必然判成重复。看处理体就清楚不是一回事（154–170 行）：`btnSync` 落盘后还要
`saveQuiet.run()` → `ConfigRepository.requestHaSync(act)` → `refresh.run()` → `awaitHaSyncResult`，
而 `settings_save` 只有 `applyFields` + `persist.run` + `dlg.dismiss`。

所以加了 `action_seq()`：处理体里所有动作按位置排序（同名去重保序），重复组里把每个入口的**后续动作**打成
`↳ 后续: …` 一行。现在 `applyFields` 那组长这样，一眼能分：

```
  applyFields    ← 2 个入口
      btnSync                      HaSettingsSheet.java
                                     ↳ 后续: saveQuiet.run, ConfigRepository.requestHaSync, refresh.run
      settings_save                HaSettingsSheet.java
```

**判读规则**：组里只有一方带 `↳ 后续` ⇒ 复合按钮，不是重复入口；双方后续也相同 ⇒ 才需要人工看一眼。

### 四、剩下 4 个「无动作」入口，逐条核过是应该的

| 入口 | 处理体实际做的事 | 判定 |
|---|---|---|
| DeviceEditActivity `i`（2261，领域 chips） | `picked[0]=d; render[0].run()` | 已由 `ARRAY_CALL` 归位成 `render.run` |
| MainActivity `undoClose` | `undoBar.setVisibility(GONE)` | 纯收条，无动作正确 |
| Ui `clear`（搜索框清空） | `box.setText("")` | 纯清空，无动作正确 |
| VoiceRulesPage `head`（状态块折叠头） | 切 `mStatusExpanded` + 三个 view 可见性/文字 | 纯折叠，无动作正确 |

### 五、仍然不覆盖的部分（如实记）

- `setOnLongClickListener` 没扫（长按菜单入口不在统计里；MainActivity 的长按菜单是 `showRowMenu`，走的是长按，不在这 142 里面）；
- 只扫 `app/.../ui/*.java`，`hook/`、`core/` 下的点击不扫（那里本来没有界面）；
- RecyclerView 里的 `i.getRoot().setOnClickListener` 会以 `getRoot` 为入口 id，两个 adapter 都这么写就会并成一组 —— 目前只有 1 组，未误报；
- 只认源码文本，不做 AST：注释里写 `xxx.setOnClickListener(` 也会被算一个（现无此情况，`grep` 已核）。

### 六、口径固定后的结论

修完仍是那句：**v637 之后 12 组重复里没有一组是「同一件事挂了两处入口」**——三组是开关/范围的正反两面，
四组是两页跳同一页的快捷方式，两组是各弹窗自己的关闭/复制，`editThis` 是详情页三个状态块跳同一编辑页，
`applyFields` 是复合按钮。导出 / 导入 / 回退 / 诊断包依旧零重复。

## 附九十三：长按也是入口 —— 6 处长按补进来，动作开始带类名

**起因**：附九十二末尾留的下一步。用户嫌「入口重复」，但长按菜单一直是统计外的：`MainActivity` 的 `showRowMenu`（导出此设备 / 卡片大小 / 删除…）就是长按弹出来的，跟按钮里的同名动作天然是两条路。不把它算进来，任何「重复入口」结论都不完整。

### 一、口径三处扩展

1. **长按进统计**：`PRESS_CALL` 从 `\.setOnClickListener(` 放宽成 `\.set(OnClickListener|OnLongClickListener)(`，输出里多一列 `点击 / 长按`。全 `ui/` 目录一共 6 处长按（`grep -rn setOnLongClickListener` 可核）：

| 文件 | 位置 | 处理体第一句 |
|---|---|---|
| MainActivity | 3617（房间头 `t`） | `MainActivity.renameRoom` |
| MainActivity | 3649（设备行 root） | `MainActivity.toggleSelect`（选中态）/ `showRowMenu`（普通态） |
| DeviceDetailActivity | 819、854（用法行 root） | `DeviceDetailActivity.copyValue` |
| DeviceHistoryDialog | 121（属性行） | `Ui.confirm:写回这台设备？` |
| DeviceLibraryPage | 1574（型号行 root） | `DeviceLibraryPage.showRowMenu` |

2. **本类动作带类名**：原来 `yyy(` 只记方法名，于是 `MainActivity.showRowMenu` 与 `DeviceLibraryPage.showRowMenu` 被并成一组「重复」——其实一个是首页设备行菜单、一个是型号库行菜单，八竿子打不着。改成 `类名.yyy` 后这一组自动消失，`IrShellCommandActivity.copy` 与 `ShellCommandActivity.copy` 也正确分开（跨页同名不再合并，与附九十一那条「跨页同名不跨页重复」的结论终于由工具自己保证）。
3. **`Ui.*` 接收者放宽**：`UI_LIST` 原来只认 `Ui.confirm(this, "标题"`。属性历史行长按走的是 `Ui.confirm(act, "写回这台设备？"…)`，接收者是 `act`，于是掉到 `QUAL_CALL` 变成光秃秃的 `Ui.confirm`，和语音页那颗 `fix` 按钮的确认框混成一组假重复。接收者改成 `this|act|ctx|getActivity()` 后，动作是 `Ui.confirm:写回这台设备？`，假重复消失。

### 二、数字

| 指标 | 第 49 轮 | 第 50 轮 |
|---|---|---|
| 入口 | 142 | **148**（+6 长按） |
| 动作种数 | 124 | 130 |
| 重复组 | 12 | **13** |
| 按钮↔长按同动作 | 未统计 | **1 组** |

13 组重复里 12 组与上一轮同性质（开关两向 / 两页跳同一页 / 各弹窗自己的关闭），新增的一组就是长按带来的：

```
  MainActivity.toggleSelect    ← 2 个入口
      getRoot    点击   ↳ 后续: MainActivity.openEditor
      getRoot    长按   ↳ 后续: MainActivity.showRowMenu
```

同一行、同一 `getRoot`：选中态下点一下和长按都调 `toggleSelect`（长按兜底，怕误触），普通态下点进编辑页、长按弹菜单。**良性**，`↳ 后续` 里两边的分叉一眼可见。

### 三、长按带出来的真实观察（不进代码，记账）

- **首页设备行：`showRowMenu` 有两条入口** —— 长按整行、点右侧 `deviceMore`。功能完全等价，前者是快捷、后者是可发现性。这是用户「入口重复」抱怨里最典型的一种形态：**一个菜单两个手势入口**。要收只能收掉一个（去掉长按会丢快捷，去掉 ⋮ 会让菜单不可发现），属产品取舍，**这轮不动**。
- **设备库型号行不同**：长按进 `DeviceLibraryPage.showRowMenu`（建/刷/匹配/删），右侧 `modelMore` 进 `showQuickMenu`（另一个方法、另一套项）。两个名字像但不是同一个菜单，别再当成重复。
- **详情页属性行**：点 = `UiKit.copy`（复制这一项），长按 = `Ui.confirm`（写回这台设备）。两条路动作不同，正确。
- **首页房间头**：点 = `selectRoom`，长按 = `renameRoom`。正确。
- **拖拽手势不在统计内**：`MainActivity.i.dragHandle.setOnTouchListener`（3636）与设备库分页条 `bar.setOnTouchListener`（1099）是手势面，不是入口；`registerForContextMenu` 全仓 0 处。

### 四、仍然不覆盖

`setOnTouchListener`（拖拽，两个 `ACTION_DOWN` 起手）、`registerForContextMenu`（0 处）、非 `ui/` 目录（`hook/`、`core/` 无界面）；注释里写的 `.setOnClickListener(` 也会被算一个（当前 0 处，`grep` 已核）。

### 五、结论

把长按算进来之后，**「一个动作挂两处入口」的清单仍是 13 组、仍然无一需要合并**，唯一值得注意的是首页行那个「长按 + ⋮ 同开一个菜单」的产品取舍，已单列。入口审计这把尺子到此**口径稳定**：点击 + 长按都算、动作带类名、复合按钮看 `↳ 后续`。

## 附九十四：入口审计补「列表项 / 勾选」两种注册面 —— 157 入口 / 141 动作 / 13 组

**起因**：附九十三只把长按补进来，`grep` 一遍还剩两类真正在用的注册面在统计外：`setOnItemClickListener` / `setOnItemLongClickListener`（列表项）与 `setOnCheckedChangeListener`（开关类）。这两类都是用户真会点的地方 —— HA 实体选择器是 `ListView`、设备行在线开关是 `Switch`，漏掉就等于把「选择器里点一行」和「拨一下开关」从入口清单里抹了。

### 一、全 `ui/` 的注册面清点（`grep -rn`）

| 注册面 | 处数 | 位置 |
|---|---|---|
| `setOnClickListener` | 142 | 各页按钮 / 行 / chip |
| `setOnLongClickListener` | 6 | 首页房间头、首页设备行、详情页用法行×2、属性行、型号行（附九十三已收） |
| `setOnItemClickListener` | 3 | DeviceEditActivity 1577（HA 实体选择器）、2398（选源选择器）、2398 同批 |
| `setOnItemLongClickListener` | 1 | DeviceEditActivity 1588（同一选择器长按勾选） |
| `setOnCheckedChangeListener` | 11 | 其中 **2 处是 `(null)` 解绑**（MainActivity 3712 复用设备行、PropRows 68 复用属性行），不算入口 |
| `setOnItemSelectedListener` | 9 | Spinner 选中回调，**本轮未收**，留下轮 |
| `setOnTouchListener` | 2 | 拖拽手势（首页 `dragHandle`、设备库分页条），不是「点一下就干活」 |
| `registerForContextMenu` | 0 | — |

两个 `(null)` 解绑必须跳过：它们是 `holder` 复用时先摘监听（`i.deviceSwitch.setOnCheckedChangeListener(null);` 紧跟一句重挂），当成入口会多出两个「什么也不做」的假入口。

### 二、口径又补三条

1. **本地接收者带「类.所属方法」**：原来 `dlg.dismiss()` 直接记成 `dlg.dismiss`，于是 AboutSheet / DeviceHistoryDialog / GlobalSwitches / HaSettingsSheet 四个类的关闭按钮 **加上** DeviceEditActivity 两处选择器收尾，全被并成「`dlg.dismiss` 有 5 个入口」的假重复 —— 其实是 5 个互不相干的弹窗各自关闭。接收者是小写标识符 = 本地变量，一律补成 `类.方法.dlg.dismiss` 后这组自动散开。判断「哪个方法」用缩进 4 空格的 `public|private|protected` 方法签名往前找，跳过 `if/for/while/switch`。
2. **取值与边界判断不是动作**：`if (position >= list.size()) return;`、`Entity hit = list.get(position);`、`getString(R.string.x)`、`findViewById(R.id.x)` 全进 `NOISE_METHOD`。不加之前，DeviceEditActivity 三个列表项入口的第一动作都算成 `shown.size`（其实是越界判断），凭空多出一组「3 个入口共用 shown.size」。
3. **`setOnCheckedChangeListener(null)` 跳过**：处理体以 `null` 开头即解绑，直接丢。

### 三、数字

| 指标 | 第 49 轮 | 第 50 轮 | 第 51 轮 |
|---|---|---|---|
| 入口 | 142 | 148 | **157** |
| 动作种数 | 124 | 130 | **141** |
| 重复组 | 12 | 13 | **13** |
| 按钮↔长按同动作 | — | 1 组 | **2 组** |

入口 +9 = 列表项 3（`lv`×3）+ 勾选 6（`haSwitch` / `fwdSwitch` / `deviceSwitch` / `switchInject` / `switchUpdateAuto` / `propSwitch`）。另外两处勾选（DeviceDetailActivity 367 `statusEnable`、GlobalSwitches 90 `sw`）**只有字段赋值没有方法调用**，按口径算「无动作」不计 —— 它们确实是纯状态搬运（`state[index] = checked`），下一次读状态时才生效，不是漏判。

重复组仍是 13：旧的 `dlg.dismiss`×5 假组散掉（−1），新增 1 组 `DeviceEditActivity.togglePick`。

### 四、新发现：HA 实体选择器里「点」和「长按」都勾选

```
  DeviceEditActivity.togglePick    ← 2 个入口
      lv    列表项      ↳ 后续: rememberRecent, showProposalDialog, chooseSourceEntity.dlg.dismiss
      lv    列表项长按
```

`wirePicker`（HA 实体选择器，DeviceEditActivity 1577/1588）：

- **单选态**点一行：`rememberRecent(hit.id)` → `showProposalDialog(…)` → 关弹窗（选完就往下走）；
- **多选态**点一行：`togglePick` 勾上，不关窗口；
- **长按**任何态：直接 `togglePick`，返回 `true` 吃掉这次手势。

所以「点」与「长按」只在多选态重合到 `togglePick`，单选态分工完全不同。**良性**，且是本模块里少见的「两手势一套代码」正确写法（长按兜的是「多选态下不想关窗口」）。这也解释了 `chooseSourceEntity`（2398 那个选择器）为什么只有「点」没有长按 —— 它是单选选源，没有多选态。

### 五、仍不覆盖

`setOnItemSelectedListener`（Spinner，9 处，选中即生效但没有「按钮」形态，下一轮评估要不要收）、`setOnTouchListener`（2 处拖拽）、`registerForContextMenu`（0 处）、非 `ui/` 目录。

### 六、结论

入口清单从「按钮 + 长按」扩到「按钮 + 长按 + 列表项 + 勾选」共 **157 个**，重复仍然只有 13 组且全部良性；这一轮新增的唯一一组是 HA 实体选择器的「点/长按都勾选」，属正确设计。审计口径到这儿已经覆盖 `ui/` 里所有「点一下会干活」的注册面（Spinner 选中除外）。

## 附九十五：入口审计补下拉（Spinner）—— 165 入口 / 148 动作 / 14 组，顺手修两处匿名类误判

**起因**：附九十四留的「`setOnItemSelectedListener` 9 处要不要算入口」。答案是**要算** —— 下拉选中就立即生效（改类型、改卡片大小、改属性值、切设备/函数），跟点一下按钮没有区别，只是触发方式不同。不收进来，入口清单会漏掉一整类「改值」入口。

### 一、9 处 Spinner，8 处有效

| 位置 | holder | 选中后干的事 |
|---|---|---|
| DeviceEditActivity 374 | `spinnerType` | `Labels.typeFromIndex` → 改设备类型，再 `updateParentRowVisibility` |
| DeviceEditActivity 404 | `spinnerCardSize` | `Labels.cardSizeFromIndex` → 改 `dev.cardSize` |
| DeviceHistoryDialog 161 | `spinner` | `rebuild.run()` 重建属性列表 |
| IrShellCommandActivity 93 | `spCap` | `showSelected()`（`if (!filling)` 守卫） |
| PropRows 90 | `propSpinner` | `commit.onCommit(prop, spec.coerce(...))` → 写回这条属性 |
| ShellCommandActivity 172 | `spDevice` | `fillDevice(d)` |
| ShellCommandActivity 181 | `spKey` | `fillFunction(f)` |
| ShellCommandActivity 192 | `spValue` | `refreshOutput()`（`if (!filling)` 守卫） |
| PropRows 69 | `propSpinner` | **`(null)` 解绑**，不算入口（holder 复用时先摘监听） |

注意这 8 处全是**匿名内部类**（`new AdapterView.OnItemSelectedListener() { public void onItemSelected(...) {…} }`）而不是 lambda，所以顺带暴露了工具的两处误判。

### 二、两处误判（已修）

1. **`new XxxListener()` 被当成调用**：处理体第一行 `new AdapterView.OnItemSelectedListener()` 里的 `AdapterView.OnItemSelectedListener(` 命中 `QUAL_CALL`，于是 5 个下拉入口的第一动作都算成 `AdapterView.OnItemSelectedListener`，冒出一组「5 个入口共用」的假重复。修法：`QUAL_CALL` 命中处前面是 `new ` 就跳过（构造不是动作）。
2. **重写方法声明被当成调用**：`public void onItemSelected(AdapterView<?> parent, …)` 命中 `LOCAL_CALL`，动作变成 `ShellCommandActivity.onItemSelected`，三个下拉变一组假重复；同理 `onNothingSelected`。修法：`LOCAL_CALL` 命中处前面是 `void ` 就跳过（声明不是调用）。

修完这两处，8 个下拉入口各自落到自己的真实动作（`Labels.cardSizeFromIndex` / `rebuild.run` / `fillDevice` / `fillFunction` / `refreshOutput` / `commit.onCommit` / `Labels.typeFromIndex` / `showSelected`）。

### 三、数字

| 指标 | 第 50 轮 | 第 51 轮 | 第 52 轮 |
|---|---|---|---|
| 入口 | 148 | 157 | **165** |
| 动作种数 | 130 | 141 | **148** |
| 重复组 | 13 | 13 | **14** |
| 两种交互方式同动作 | 1 组 | 2 组 | **3 组** |

新增的 1 组只有一条，且是**正确设计**：

```
  commit.onCommit    ← 2 个入口（PropRows 一行属性）
      propSwitch   勾选   ↳ 后续: spec.coerce
      propSpinner  下拉   ↳ 后续: spec.coerce
```

属性行同一个位置，布尔属性摆 `Switch`、枚举属性摆 `Spinner`，两个控件的选中/切换最后都调 `commit.onCommit(prop, coerce(...))` —— **一种写入口、两种控件形态**，正是该有的样子（写回逻辑没有分叉）。`↳ 后续` 两边完全一致，一眼可判是「同一条写入口」。

### 四、顺带实测一条口径：字段写入侧没有重复

既然用户抱怨的是「一件事好几处入口」，这轮先试一条粗口径探针：把每个入口处理体里的 `对象.字段 = …` 赋值抽出来，按字段名分组看有没有「同一个字段被 2 个以上入口直接写」。结果：**166 个注册点里只有 28 处直接赋值、涉及 23 个字段，全部是单入口**（`online`→`switchOnline`、`type`→`spinnerType`、`cardSize`→`spinnerCardSize`、`propValue`→`lv` 等）。也就是说：

- **底层写入是收敛的**，每个字段只有一处直接赋值点在入口处理体里；
- **重复发生在面板/菜单层**，不是赋值层 —— 例如「首页卡片大小」既能从编辑页下拉（`spinnerCardSize` → `dev.cardSize`）改，也能从首页设备行长按菜单（`MainActivity.showCardSizeMenu` → `Ui.list` 三选一 → 保存 → `adapter.reload`）改；「在线态」在编辑页 `switchOnline`、首页行 `deviceSwitch`、详情页 `statusEnable`（走 `setEnabled`）、批量栏 `batchOn`/`batchOff` 共 5 个入口。

工具按「动作」分组抓不到这种重复，因为一处直接赋值、一处走「弹菜单 → 确认 → 保存」两个不同动作。这条**只记账不改口径**：按「同一目标状态」分组需要语义理解，静态串名不可靠，硬做会出大量误判，等真机验收有明确诉求再说。

### 五、入口面清点（收口）

| 注册面 | 处数 | 是否算入口 |
|---|---|---|
| `setOnClickListener` | 142 | 算 |
| `setOnLongClickListener` | 6 | 算（附九十三） |
| `setOnItemClickListener` / `...LongClick` | 3 + 1 | 算（附九十四） |
| `setOnCheckedChangeListener` | 11（2 处 `(null)` 解绑） | 算（附九十四） |
| `setOnItemSelectedListener` | 9（1 处 `(null)` 解绑） | 算（本节） |
| `setOnTouchListener` | 2 | 不算（拖拽手势，不是「点一下就干活」） |
| `registerForContextMenu` | 0 | — |

`ui/` 里的交互注册面到此**全部进清单**：165 个入口 / 148 种动作 / 14 组重复，其中 3 组是「两种交互方式同动作」，全部良性。

## 附九十六：在线态「别的 key 写法」全集核查 —— 首页链路没有第二套 key，读取器口径不需扩

**起因**：`mijia_online_readers.py` 的 `JSON_KEY_CANDIDATE` 只认 `const-string "online"` 和 `const-string "isOnline"` 两种写法。这是个明显的可疑点：如果 601 还有别的 key 拼法在首页/卡片链路上读在线态，那 CLOUD 数字会系统性偏小，CLOUD_ONLY 名单也会漏。本轮把这个怀疑逐条证伪。

### 一、先把「可能的写法」都找一遍（字节层，601）

| 字面量 | 命中 dex 数 | 结论 |
|---|---|---|
| `is_online` | 5 | **有实质用途**，见下 |
| `online_status` | 4 | 统计上报（`_m_j/vka.accept`：读 `DeviceStat.isOnline` → `HashMap.put("online_status", …)`） |
| `deviceOnline` | 2 | 只是日志文案（`" deviceOnline="`、`", isDeviceOnline:"`）和更长的标识符（`BackScreenCameraPlayActivity$checkDeviceOnlineStatus$1`、`DeviceDetailCache$updateDeviceOnlineStatus$1`），没有 `const-string` 用它 |
| `onlineStatus` | 1 | 只是更长的类名（`ThreadOnlineStatus`、`UpdatePresenter$OnlineStatus`、`SMsgAVIoctrlOnlineStatusResp`，摄像头 SDK），没有 `const-string` 用它 |
| `online_state` / `is_device_online` / `online_flag` / `onlineFlag` | 0 | 不存在 |

口径说明：dex 的字符串表里「类名/方法名/签名/`const-string` 字面量」共用一个池，所以 `grep` 命中 ≠ 被当 key 用。上表第 3、4 行就是命中但只有 `const-string` 之外的引用；判定必须看 `dexdump` 里 `const-string` 的实际用法。

### 二、`is_online` 的三条实质用途（`const-string` 共 8 处）

**① 背屏相机（`_m_j/vo2`，与首页无关）**

```
L_m_j/vo2;.Oooo0oo:(Lorg/json/JSONObject;)Lcom/xiaomi/smarthome/device/Device;
  003d: const-string v1, "is_online"
  003f: JSONObject;->optBoolean(String)Z
  0043: iput-boolean v1, v0, Lcom/xiaomi/smarthome/device/Device;.isOnline:Z
```

同一个方法里连着读 `did` / `name` / `model` / `uid` / `pid` / `permitLevel` / `show_mode` / `is_online` / `spec_type` / `is_set_pincode` / `extra` / `home_id` / `home_name` / `room_id` / `room_name` —— 就是一坨 `{code:0, result:[…]}` 云端设备列表的解析器，**直接 `new-instance Device` 后 `iput` 字段**，不经过任何 bean 填充。

谁调它：只有两个入口，`calls.tsv` 与反查一致 ——

- `Lcom/xiaomi/smarthome/feature/backscreen/BackScreenCameraPlayActivity;.parseDeviceFromApiResponse$main_page_common_release(JSONObject)Device`（2 入边之一）
- `L_m_j/vo2;.Oooo0oO(List, JSONObject)LinkedHashMap`（2 入边之二；该方法 `optInt("code")`→`optJSONArray("result")`→逐项调 `Oooo0oo`，按 `did` 塞 `LinkedHashMap`+`HashSet`），而 `Oooo0oO` 的唯一调用方是 `Lcom/xiaomi/smarthome/feature/backscreen/OooO;.onSuccess(Object)`。

两条链的终点**全在 `feature/backscreen`（背屏相机）**，跟首页网格、控制中心卡片都不搭。

**② 控制中心在线表（已结案那条，key 是 `is_online` 而不是 `online`）**

```
Lcom/xiaomi/smarthome/control/card/OooO;.onSuccess(Object)
  003d: const-string v3, "ControlViewHostSrv"        # 日志 tag
  0046: JSONObject;->optJSONArray("list")
  … 逐项 optString("did") + const-string "is_online" → 建 HashMap
```

`control/OooOo00.onSuccess`（同一族的非卡片侧）同形：`optString("did")` + `const-string "is_online"`。这正是附三十八 那条「`ControlDataUtils` 601 被 R8 改名 ⇒ 控制中心在线表这一层永远挂不上，靠 `DeviceApi.getDeviceOnline` 兜住」——现在补一条证据：**就算挂上，它的 key 也是 `is_online`，而读取器不认这个 key**。两件事不冲突（这一层本来就没兜），但文档必须写清，免得以后有人拿 CLOUD 数字去对这一层。

**③ 云端设备列表项模型 `_m_j/wn3`（消费方仍是控制中心）**

```
L_m_j/bie;.Oooooo:(Lorg/json/JSONObject;)L_m_j/wn3;
  0064: const-string v2, "is_online"  →  optBoolean  →  v10
  …
  007d: new-instance v0, L_m_j/wn3;   # 13 参构造：[did, uid, name, model, home_id, pid(I), isOnline(Z), spec_type, connect_type, home_name, room_id, room_name, …]
```

- `wn3` 是个纯 data class（只有 `<init>` / `equals` / `hashCode` / `toString`，字段直接 `iget`），唯一构造点是 `bie.Oooooo`，而 `bie.Oooooo` 的**唯一调用方**是 `L_m_j/bv4;.onSuccess(Object)`（通用云回调，`packed-switch` 按请求类型分派 + `_m_j/xbf.OooO0oo(JSONObject)` 解 家/设备 数据）。
- `wn3` 的**唯一消费者**是 `Lcom/xiaomi/smarthome/control/OooOO0O;.OooOO0(Context, wn3, DeviceInfo, ContinuationImpl)Object` —— 拿云端列表项和 `DeviceInfo` 对照，`iget-boolean wn3.OooO0oO` 就是那个在线位。
- 结论：`is_online` 在这条链上只服务**控制中心**，首页网格不来这里。

### 三、`fields` 与 `CLOUD` 数字为什么不受影响

`online_readers` 的 CLOUD 组统计的是「读云端下发对象里的在线态」。本轮查完可以确认：

- 首页/卡片链路上的在线态来源仍是已结案的四条（字段 / 属性仓库 / 云端对象 / 通道级开关），key 只有 `online` 一种；
- 601 上 `is_online` 的三条链分别落在 `feature/backscreen`（背屏相机）、`control`（控制中心，本就挂不上）、`control.OooOO0O`（同上）；
- 因此 **`JSON_KEY_CANDIDATE` 不加 `is_online` 是对的**：加了会把背屏相机一堆类塞进 CLOUD，数字虚增，还会把人引去背屏那条无关链。

### 四、顺手记一条反查手法（这轮踩过）

想反查「谁调了 `Lx/y;.Oooo`」，**不能拿 `"Lx/y;.Oooo"` 去做 dex 字节级预筛**：dex 字符串表里类描述符、方法名、签名是三份独立字符串，拼起来的串根本不存在，预筛会 0 命中（第一次跑就是这么空手回来的）。正确做法是先用**类描述符** `"Lx/y;"` 筛出候选 dex，再 `dexdump -d` 里匹配 `Lx/y;.Oooo:`（`dexdump` 用 `;.` 连接）。另注意 R8 会把大量不相关小方法合并进同一个类（`_m_j/vo2`、`_m_j/bie` 都是几十个无关方法的垃圾场），**类级共现完全没有意义，只能按方法看**。

## 附九十七：11.10.623 的同一件事 —— 四种拼法全部同构，首页链路同样没有第二套 key

**起因**：附九十六 只在 601 上做了全集核查，623 没验。如果 623 在首页/卡片链路上多出一套 key，那 623 的 CLOUD 数字就是系统性偏小的（623 CLOUD 是 7，比 601 的 8 少 1，本来就该问一句为什么少）。本轮把 623 按同样口径重扫一遍，收口这条线。

### 一、字节层：先把可能写法找全（623，82 dex）

| 字面量 | 命中 dex 数 | 收敛到 `const-string` 后 |
|---|---|---|
| `is_online` | 7 | 7 处 / 7 个方法，见 §二 |
| `online_status` | 10 | 3 处 / 3 个方法，见 §二 |
| `deviceOnline` | 2 | **0 处**（只是 `BackScreenCameraPlayActivity$checkDeviceOnlineStatus$1` 这类更长类名的子串） |
| `onlineStatus` | 1 | **0 处**（`ThreadOnlineStatus`、`UpdatePresenter$OnlineStatus` 等类名子串） |
| `online_state` / `is_device_online` / `online_flag` / `onlineFlag` | 0 | 不存在 |

**口径提醒**：`grep -l '<literal>' *.dex` 是**子串**匹配，dex 字符串表里类名/方法名/签名与 `const-string` 字面量共用一个池，所以「命中 dex 数」只能当上界（`deviceOnline` 命中 2 个 dex 却 0 处 `const-string`，全是类名子串）。判定必须回 `dexdump -d` 看 `const-string` 的实际用法 —— 这条在附九十六 说过一次，本轮在 623 上又被复现了一次。

### 二、收敛后只有 8 个方法，四类归属，没有一条在首页

**① 背屏相机（与 601 `_m_j/vo2.Oooo0oo` 逐条同构，只是类名换了）**

`_m_j/fo1.OooO0O0:(Lorg/json/JSONObject;)Lcom/xiaomi/smarthome/device/Device;` —— `optBoolean("is_online")` 之后直写 `Device` 字段（前一条是 `iput … showMode`），**2 条入边**：`_m_j/fo1.OooO00o`（同类里按 did 塞 map 的版本）与 `com.xiaomi.smarthome.feature.backscreen.BackScreenCameraPlayActivity.parseDeviceFromApiResponse$main_page_common_release`。两个调用点与 601 的两个调用方（`vo2.Oooo0oO` / `BackScreenCameraPlayActivity.parseDeviceFromApiResponse$main_page_common_release`）严格对应。

**② 控制中心（4 处）**

| 方法 | 形态 |
|---|---|
| `control.MijiaStateRequest$OooO0O0.onSuccess` | `optInt("is_online")`（601 对应 `control/OooOo00.onSuccess`） |
| `control.card.ControlViewHostService$onCreateViewByDeviceInfo$2$2$1.onSuccess` | `optInt("is_online")`（601 对应 `control/card/OooO.onSuccess`） |
| `_m_j/tlt.OooO0o:(Lorg/json/JSONObject;)Lcom/xiaomi/smarthome/control/ControlDataUtils$OooO00o;` | 1 条入边，返回控制中心在线表的项类型 —— 601 上这一层因 `ControlDataUtils` 改名永远挂不上（附三十八），623 名字在，但这仍是控制中心而非首页 |
| `fusion.MiJiaControlViewHostService$o000oOoO.onSuccess` | 控制中心 `optInt("is_online")` |

**③ 音箱 widget（623 新增一处，601 没有）**

`com.xiaomi.smarthome.assistant.model.SpeakerDeviceInfoEntity.parseFromJson` —— `optBoolean("is_online")` 写实体字段。音箱卡片，与首页设备网格无关。

**④ 统计上报 / 日志**

| 方法 | 形态 |
|---|---|
| `_m_j/fsr.Oooo0o:(Ljava/lang/String;ZZILjava/lang/String;)V` | 2 条入边，组上报 JSON（`device_model` / `source` / `online_status` / `pid` 一起塞） |
| `framework.plugin.rn.report.OooO0OO.OooO0oO` | `HashMap.put("online_status", DeviceStat.isOnline)`，RN 上报（601 对应 `_m_j/vka.accept`） |
| `_m_j/zrr.o00o0O0` | **0 条入边**（`calls.tsv`），上报残留死方法，与在线态无关 |
| `_m_j/vfo.OooO0OO:(IZ)V` | 1 条入边，`filled-new-array {"model_quantity", …, "is_online", "0"}` 纯日志占位，不读数据 |

### 三、结论

- **623 与 601 完全同构**：背屏相机 / 控制中心 / 音箱 / 统计上报四类，首页网格与卡片渲染**都不读**这些拼法。
- 623 的 CLOUD 是 7 而 601 是 8，**与在线 key 无关**：差在 CLOUD_ONLY 名单本身（601 有 `_m_j/cy8`、`_m_j/gy8`，623 换成 `_m_j/pdf`、`mainpage/env/HomeEnvChartDataManager$Companion`），这两版名单附五十 一带已逐条结案。
- 所以 `JSON_KEY_CANDIDATE` **两版都不扩**。这条线到此**收口**：两版、四种拼法全查过，首页链路都没有第二套 key，不再作为待查缺口。

### 四、顺手记两条工具手法

- **`dexdump` 别落盘**。623 有 82 个 dex，全量落盘要几 GB。本轮改成 `dexdump -d x.dex | python3 探针.py -`，按 `|<偏移>: <opcode>` 切指令行流式扫，峰值磁盘 0，14 个候选 dex 并行 8 路两分钟内扫完。
- **管道进 Python 必须先 `sys.stdin.reconfigure(errors='replace')`**。dex 里 MUTF-8 的代理对会被 `dexdump` 吐成非法 UTF-8，默认严格解码会在半路抛 `UnicodeDecodeError`，整条流白跑（本轮 `classes2`、`classes67` 因此重跑了一次）。同理，只认 `^\s*[0-9a-f]{6}:` 行还要再匹配 `|0000: opcode` 段，光抓 `|` 后面的第一个 token 会把 `0000:` 当成 opcode，`const-string` 一个都认不出来（第一版探针就是这么 0 命中的）。

## 附九十八：`docs/HOOKS.md` 的索引一直在悄悄漂移 —— 三节正文没有索引行，附一 还和标题对不上号

**起因**：这份文档的写法是「正文末尾追加 `## 附X：…`，再回顶部索引表补一行」，两件事分开做。十三轮夜检连着往末尾追加，从没人回顶部核过「是不是每节都补了行」。本轮拿脚本对了一遍，发现有漏。

### 一、漏了什么

| 附 | 正文位置 | 现状 |
|---|---|---|
| 附四十一 | `附四十一、发布前两步自检：版本一致性 + 离线防线` | 正文有、索引里**一个字都没有**；正是现在每版发布前都要走的那两步 |
| 附八十三 | `附八十三：设备编辑页底部两颗按钮为什么看着黏在一起（v635）` | 同上。这节解释了 v635/v636 的药丸间距，用户问过两次的点，索引里查不到 |
| 附八十四 | `附八十四：语音页与「更多」页重复的三个入口（v637）` | 同上。v637 入口收敛的完整记录 |

另外一处不是漏行，是**标题与索引对不上号**：索引行写 `| 附一 | 模块侧 hook 类索引（v471） |`，正文标题却是 `## 附：模块侧 hook 类索引（v471）` —— 标题里没有编号。按标题搜「附一」搜不到，按正文搜「附：」会撞上一堆。本轮把标题改成 `## 附一：…`。

处理：三节索引行补齐（附八十三/附八十四 归新开的 **G. UI 收口（v635–v637）** 组，附四十一 归 D. 工具与早期记录），附一 标题带上编号。

### 二、为什么要做成脚本，而不是「以后记得」

手工核对的坑很具体：

- **编号不是纯数字**，是「附三十七」「附八十三」这种中文数字，`sort`/`diff` 直接比字符串会把 `附三十` 和 `附三十（工具口径半节）` 当成两回事；
- **一行索引可以挂多个编号**（`| 附二 / 附三 |`、`| 附五十三（工具口径半节） / 附五十五（工具口径半节） |`），只认第一列第一个编号会误报「附三 没有索引」；
- **正文顺序不等于编号顺序**（正文按时间追加，索引按主题分组），所以只能查「有没有」，不能查「先后对不对」；
- 断号是**正常**的（`附七十三`～`附七十九` 这几号根本没用过），不能当缺陷报。

新增 `tools/check_hooks_index.py`：

```
python3 tools/check_hooks_index.py             # 查 docs/HOOKS.md
python3 tools/check_hooks_index.py --strict-gaps   # 连断号也报错
```

口径写在脚本 docstring 里：`## / ###` 开头、带中文数字的才算附节（`## 附录索引`、`## 附：…` 跳过）；索引行取行内**所有**编号的并集；中文数字回读成整数比较；断号默认只提示。退出码 1 表示「正文有节没索引行」「索引有行没正文」「同号两节」任一成立，可以直接挂进 CI。

### 三、这条线到此为止的部分与没解决的部分

- **解决了**：索引与正文的「有无」对齐，一条命令可查，本轮已清零（97 节 / 98 个索引编号，多出来的 1 个是 `附二 / 附三` 这种一行两号）。
- **没解决**：索引行的**结论摘要**和正文内容会不会脱节 —— 这个机器判不了（摘要是一句话人话，不是可从正文推导的字段）。历史上真出过一次：附八十 断言「写入口是 `CardScaleApi`」，与附八十五 冲突（第 42 轮发现并在附八十 尾部加了更正节）。所以「结论级矛盾」仍靠人读，工具只能保证你找得到那一节。

## 附九十九：一页里到底有几种药丸高度 —— 用脚本数，别靠截图肉眼比（v640 之后，v641 补两处漏判）

v638–v640 连着三轮都在改「按钮高度不齐」：顶部两颗 44dp 跟状态卡「一键补齐缺失口令」40dp 对不上 → 压到 40dp；接着「测试匹配 / 编辑默认指令 / 编辑别名」因为写的是 `wrap_content`、落回 `Ui.pillButton` 的 44dp 最小高，又比 40dp 高一截 → 再压。这类问题的共同点是：**编译能过、单测测不到、只能靠人拿真机截图一行行比**。

新增 `tools/pill_height_audit.py`：

```
python3 tools/pill_height_audit.py                 # 扫 app/src/main/java/com/mijia/devicesim/ui
python3 tools/pill_height_audit.py --dir <ui 目录>
```

### 一、口径（故意写窄，宁可漏报不误报）

1. 只认 `Button x = button("标签")` 这种工厂调用，字符串标签直接当报告里的名字 —— 五份各写一遍的按钮工厂已经收口到 `Ui.pillButton`，所以这一条能覆盖页面级药丸。
2. 在声明行之后 60 行窗口内找挂法：自己 `setLayoutParams(...)`、父容器 `addView(x, lp)` 都算；取**锚点之前最后一个** `new LinearLayout.LayoutParams(A, B)` 的 B 当高度（括号做深度计数，`dp(host, 40)` 这种嵌套括号不会切错）。
3. 高度归一成三档：`40dp`（v639 起的页面标准）、`44dp` / `H_CONTROL`（`pillButton` 最小高，历史默认）、`wrap_content`（会落回 44dp，肉眼排查时最容易漏的一种）。
4. 认不出来就照实写「未设（继承 44dp 最小高）」或「weight() 助手（高度 wrap→44dp）」，不猜成 40dp。

### 二、本轮跑出来的清单

| 文件 | 按钮 | 高度 |
|---|---|---|
| VoiceRulesPage | 刷新 / 生成语音指令表 / 一键补齐缺失口令 / 改 / 删 / 测试匹配（6 颗） | 全部 `Ui.dp(host, 40)` —— v639–v640 收口结果，工具复核一致 |
| HealthActivity | 重新体检、实时调试 | v640 时 `weight() 助手` → wrap → 44dp；**v641 后助手返回 `Ui.dp(this, 40)`** |
| HealthActivity | 指定目录、默认、打开 HA 映射总览 | v640 时未设 / `wrap_content` → 44dp；**v641 后走新的 `pillLp()` 助手，全 40dp** |
| HealthActivity | 一键迁移选中的转发目标、清理 N 条失效… | 只 `addView(b)` 不设 LP；**v641 后靠工厂里的 `setMinimumHeight(40dp)` 兜住** |

结论分两层：

- **语音页这条线真的收干净了**：6 颗全 40dp，不是「改完几颗、剩下几颗看着差不多」。
- **体检页第 58 轮当时仍是 44dp**（v584 写下的选择：整行宽、热区大），当轮按「不擅自改有意设定」留着，并把「跨页统一要不做」留给用户拍板。
- **v641 用户拍板要做**，于是本页 9 个药丸调用点一次收干净（6 个静态 + 3 个动态）：`weight()` 助手改成返回 40dp、新增 `pillLp(width)` 助手给行内两颗与通栏那颗、「导出位置」标签单独用 `0dp + weight 1` 的 wrap 高（避免被助手一起钉成 40dp）、工厂 `button()` 里 `setMinimumHeight(Ui.dp(this, 40))` 把 44dp 最小高一起改掉 —— 这样只 `addView(b)`、没有自己 LP 的动态按钮也不会一页两种高度。

### 三、v641 顺手补掉的两处漏判

v641 改完体检页后先跑了一次工具，6 颗仍报 44dp —— 代码明明已经 40dp，说明**是工具看不见，不是改漏了**。两处都补在「认不出具体 LP」时的兜底层：

1. **工厂最小高**：`Button x = button("…")` 之后完全没有 LayoutParams 的，以前一律写「继承 44dp 最小高」。但工厂自己可能已经改过最小高（`HealthActivity.button()` 就是 `setMinimumHeight(Ui.dp(this, 40))`）。现在先从文件里正则读出工厂体的最小高，没写 LP 的按它归一到 `40dp`，标签写「未设(工厂最小高 40dp)」。
2. **LP 助手**：`LinearLayout.LayoutParams rp = weight(1f)` / `= pillLp(MATCH_PARENT)` 把高度藏在同类私有助手的返回值里，以前认不出。现在解析本类所有「返回 `new LinearLayout.LayoutParams(…)`」的私有方法，取第二个参数当该助手的高度；`addView(x, lpVar)` 时按 `lpVar = 助手(...)` 反查，标签写「40dp (助手名() 助手)」。

补完重跑：`HealthActivity` 6 条全 40dp（`weight()` 2 条、`pillLp()` 3 条、工厂最小高 1 条），`VoiceRulesPage` 6 条仍是写死的 `Ui.dp(host, 40)` —— 两页 12 颗药丸终于同高，且这次是工具数出来的，不是肉眼比的。

### 四、工具的盲区（写在这里，免得下次误当全覆盖）

- 只判高度，**不判宽度、不判间距**：v638 的统一宽度上限（屏宽 − 2×28dp）和 v635/v636 的间距收缩，它一点都看不出来。
- LP 助手已能反查（见第三节），但**只在「同一文件内私有助手 + `addView(var, lpVar)` 相邻」这种形态成立**；跨类助手（`Ui.weight`）、或先把 LP 存进字段再在几十行外挂上去的，仍会退回兜底档。
- 兜底档读到的是「工厂最小高」，不是真实撑起的高度：动态按钮若在别处又 `setMinimumHeight` 覆盖，工具看不出来。
- 它数的是**源码里写了什么**，不是运行时撑出来多高：`TextView` 的最小高、按钮自带 `minHeight`、字号放大（系统字体 1.3x）都会让实际高度变，最终仍以真机截图为准。


---

## 附一百：XML 侧的药丸高度 —— 型号库「搜索」那颗一直是 44dp，注释写着 40dp（v641 之后）

附九十九 只扫 Java 工厂，`res/layout` 里的药丸一律看不见。可用户最早抱怨「型号库页面按钮样式太多了」的那页，九颗按钮全写在 `activity_model_library.xml` 里 —— 也就是说，工具当时对这一页是**全盲**，v639 的「全页统一 40dp」只能靠肉眼截图验收。

### 一、先补工具：XML 侧怎么认

`tools/pill_height_audit.py` 新增 `--res`（默认 `app/src/main/res`），按两条认出药丸、一条解析高度：

1. 认药丸：标签是 `Button` / `AppCompatButton` / `TextView`，且属性串里出现 `style="@style/Widget.MijiaSim.Button.Pill"` 或 `android:background="@drawable/bg_glass_pill"`。只认这两条是因为 v532 收口后代码侧统一走 `Ui.pillButton`，XML 侧统一走这个 style / drawable，其余控件不该算。
2. 高度：取 `android:layout_height`；`@dimen/control_h` 这类引用会去 `values/dimens.xml` 解析真值（`control_h = 44dp`），**不把 dimen 名当答案照抄** —— 上一轮就是吃了「写得像 40dp」的亏，这次不重复。
3. 宽度只作参考输出（`match_parent` / `wrap_content` / `0dp+weight=N`），不做判定。

跑出来 39 颗：`40dp` 8 颗、`44dp` 18 颗、`wrap_content` 13 颗。

### 二、发现的这处：型号库搜索行三处都是 `control_h`

`activity_model_library.xml` 的搜索条是「输入药丸 + 搜索药丸」两颗并排，v638 的注释原文写着「两颗同高 40dp、同圆角的药丸并排」。但三处 `android:layout_height` 实际全是 `@dimen/control_h`：

| 行 | 元素 | v641 前 | 说明 |
|---|---|---|---|
| 33 | 外层 `LinearLayout`（整行） | `@dimen/control_h` = 44dp | 决定这一行多高 |
| 38 | 输入药丸 `LinearLayout`（`0dp + weight=1`） | `@dimen/control_h` = 44dp | 玻璃底、`addStatesFromChildren` |
| 78/75 | `btn_search_online`（搜索药丸 `TextView`） | `@dimen/control_h` = 44dp | — |

同一页下面 8 颗（三档范围 / 品牌 / 类型 / 子类 / 名称 / 时间）是 `40dp`。于是这一页真实长相是「8 颗 40dp + 1 颗 44dp 且外面还套一根 44dp 的通栏」，比筛选区那排整体高 4dp —— 视觉上就是用户说的「样式太多」里最扎眼的一层，但因为滤镜区改完后没人再截图对比搜索行，一直留着。

**判定：是代码与注释不一致（数据问题），不是查询问题。** 证据就是注释写 40dp、属性写 `@dimen/control_h`（=44dp），v639 的改动只落在筛选区那 8 颗上。

### 三、修法

三处高度一起从 `@dimen/control_h` 改成写死的 `40dp`，`control_h` 本身不动 —— 批量栏（`page_devices.xml` 7 颗）、设备编辑页（9 颗）、详情页规格折叠（1 颗）仍用它，那是另一批「页面级主操作按钮」，改不改要单独拍板，不在这一轮顺手做。改完 XML 侧该页 9 颗全是 `40dp`。

### 四、还没动的 18 颗 44dp（下轮候选，不要无脑全改）

| 文件 | 数量 | 是什么 |
|---|---|---|
| `activity_device_edit.xml` | 9 | 选型号 / 上级设备 / 所在房间 / 家庭 / token / mac / 拉 spec / 重置状态 / 取消（底部等分那颗） |
| `page_devices.xml` | 7 | 批量栏：房间 / 型号 / 开 / 关 / 重置 / 导出 / 删除 |
| `activity_device_detail.xml` | 1 | 规格折叠 `spec_toggle`（`match_parent` 通栏） |
| `activity_model_library.xml` | 1 | 已在本轮改成 40dp |

这批 44dp 是 v532 起「页面级主操作键 44dp、卡片内药丸 40dp」的旧分层，**不是笔误**；要不要跟着压到 40dp 得看点击热区（44dp 是 Android 无障碍推荐的最小触控尺寸，40dp 已经贴着下限）。用户上一轮已经把体检页压到 40dp，说明他倾向统一，但编辑页和批量栏是高频操作区，建议单独一轮、连着真机截图一起做。

### 五、盲区（XML 侧）

- 认的是**声明值**，不是运行时高度：`android:minHeight`、style 里的 `minHeight 44dp`（`Widget.MijiaSim.Button.Pill` 自带）都可能把 40dp 撑回 44dp —— `TextView` 的 `layout_height="40dp"` 是 EXACTLY，撑不回去；写 `wrap_content` 的会。
- 默认只在 `values/dimens.xml` 里解析 dimen，`values-land` / `values-sw600dp` 之类的覆盖值看不见。
- 不判圆角、不判左右内边距、不判同页宽度是否一致（v638 的「宽度上限 = 屏宽 − 2×28dp」它一点也验不了）。

---

## 附一百零一：XML 药丸里那 13 颗 `wrap_content`，运行时其实是 44dp —— 生效高度要算 style 的 `minHeight`

附一百 把 XML 侧扫出来了，报的是「39 颗 = 40dp 8 / 44dp 18 / wrap_content 13」。那个 `wrap_content` 分组是**假的待定**：这 13 颗全都套着 `style="@style/Widget.MijiaSim.Button.Pill"`，而这个 style 在 `values/themes.xml` 里写着

```xml
<style name="Widget.MijiaSim.Button.Pill" parent="Widget.AppCompat.Button.Borderless">
    ...
    <item name="android:minHeight">44dp</item>
```

`minHeight` 对 `wrap_content`（测量上是 AT_MOST）是**下限**，对写死的 `40dp`（EXACTLY）则不起作用 —— 所以那 13 颗渲染出来就是 44dp，一颗也不会矮。上一版工具把它们单独列成一组，等于把「已定 44dp」写成了「未知」。

### 一、口径补丁（`tools/pill_height_audit.py`）

1. 新增 `load_pill_style_min_height(res_dir)`：在 `values/styles.xml` + `values/themes.xml` 里找 `Widget.MijiaSim.Button.Pill`，取 `android:minHeight`；本 style 没写就沿 `parent` 往上找（最多 8 层），`@dimen/xxx` 会去 `dimens.xml` 解析真值。当前解析结果 `44dp`。
2. XML 侧每颗药丸多算一个**生效高度**：
   - `layout_height` 是具体 dp → 生效高度就是它（EXACTLY 压得住 minHeight）；
   - `wrap_content` → 取「元素自带 `android:minHeight`」优先，否则用 style 的 `44dp`，报告写成 `wrap_content→44dp`；
   - 分组统计改用生效高度，不再有「wrap_content」这一档。
3. 报告开头多打一行 `药丸 style 最小高（Widget.MijiaSim.Button.Pill）：44dp`，提醒看数字的人这层存在。

### 二、重跑后的真相

XML 侧 39 颗，**只有两种高度**：

| 生效高度 | 数量 | 分布 |
|---|---|---|
| `40dp` | 9 | 全在 `activity_model_library.xml`（v639 的 8 颗 + 附一百 补的搜索行那 1 处并排两颗算 2 处 → 该页 9 处） |
| `44dp` | 30 | 写死 `44dp` / `@dimen/control_h` 的 17 颗 + 原本报 `wrap_content` 的 13 颗 |

那 13 颗 `wrap_content→44dp`：

- `activity_debug.xml`：`btn_refresh`、`btn_clear_log`
- `activity_ir_shell_command.xml`：`btn_open_remote`、`btn_refresh`、`btn_clear`、`btn_copy`、`btn_test`
- `activity_shell_command.xml`：`btn_copy_call`、`btn_copy_am`、`btn_send`、`btn_describe`
- `page_devices.xml`：`btn_add`、`btn_open_mijia`（首页「添加设备 / 打开米家」两颗）

也就是说 XML 侧从来没有「高度未定」这回事，一直是 9 : 30 的 40 vs 44。

### 三、真正值得记的一条：药丸有两个「地板」

同一个「药丸」概念现在有两个最小高来源，改一处不够：

| 侧 | 最小高来源 | 现值 | 想改 40 的效果 |
|---|---|---|---|
| Java | `Ui.pillButton` 里 `setMinimumHeight(Ui.dp(host, 44))`（HealthActivity 工厂自己改 40） | 44dp | 改 `Ui.java` 一处，全 Java 侧生效 |
| XML | `Widget.MijiaSim.Button.Pill` 的 `android:minHeight` | 44dp | 改 `themes.xml` 一处，全部用这个 style 的药丸生效 |
| 页面级通栏 | `@dimen/control_h`（`values/dimens.xml`） | 44dp | 改 `dimens.xml` 一处，编辑页 9 / 批量栏 7 / 详情页 1 一起变 |

所以「全 App 药丸统一 40dp」的真正杠杆是这三行（`Ui.pillButton` 的 44、`themes.xml` 的 44、`dimens.xml` 的 44），而不是继续一页一页改 `layout_height`。但注意这会把 13 颗 `wrap_content` 的调试页 / 红外页 / 首页两颗入口键一起压矮，且 44dp 是 Android 无障碍推荐的最小触控尺寸 —— **要不要动这三行必须先拍板，本轮只把口径和事实写清，不改。**

### 四、顺带撞出来的一个校验器误判：`check_hooks_index.py` 读不懂「一百零一」

写本节的索引行时，`check_hooks_index.py` 直接报「同一编号出现在多节」：`附100` 同时对应「附一百」和「附一百零一」。查下去是它自己的毛病，不是文档写错：

```python
if '百' in s:
    head, _, tail = s.partition('百')
    return (DIGITS.get(head, 1) if head else 1) * 100 + (cn2int(tail) or 0 if tail else 0)
```

`附一百零一` 走 `百` 分支后，尾巴 `零一` 交给递归 —— 递归只认「十/百/单个字」，`零一` 长度 2 且不含十百，返回 `None`，被 `or 0` 兜成 0，于是 **101 被算成 100**。后果比「报错」更糟：

- 任何新写的 `附一百零一` 都会被判成与「附一百」重复，校验红着；
- 而**真正**的重复（两节都写 `附一百`）也会以同样的话术报出来 —— 两种情况的输出一模一样，人分不清是工具笨还是文档错。这跟附九十八记的「索引悄悄漂移」是同一类：校验器自己不可信时，红/绿都不作数。

修法（只改 `cn2int`）：竖 `百` 时先剥掉尾巴开头的 `零` 再递归，`一百零一`→101、`一百一十`→110、`一百二十三`→123，`一百`→100 不变。手验十例：`一/十/十二/二十/三十七/九十九/一百/一百零一/一百一十/一百二十三` 全部对上；复校 `docs/HOOKS.md` → 正文 101 节 / 索引 101 编号 / 最大 附101，`✓ 索引与正文全部对齐`。

**教训**：跨过一百号之后，「中文数字回读」这种看着无聊的工具必须先补测试样例再信它的红绿 —— 十例里有六例在百位以上，旧版只有 `一百` 一例能过。

### 五、盲区（仍在）

- 只解析 `values/`，`values-land` / `values-sw600dp` / `values-night` 里的同名 dimen 与 style 覆盖看不见。
- `values/` 解析 `@dimen` 时只认 `control_h` / `space_*` / `text_*` 三类名字（`DIMEN_RE` 的口径），别的 dimen 名会原样输出 `@dimen/xxx`。
- 认的是声明与 style，不认代码里 `post { ... setHeight(...) }` 这种运行期改高的写法。
- 宽度仍只作参考输出，不判「同页宽度是否一致」。

---

## 附一百零二：`Ui.pillButton` 直接构造的那 19 颗药丸，工具从来没数过 —— Java 侧真实是 31 颗三档

附九十九～附一百零一 一路在数药丸，可工具只认一种写法：`Button x = button("标签")`（工厂调用）。而全仓 `pillButton(` 一共 **28** 处，工厂体内那种只有 9 处，剩下 19 处是**直接构造**：

- `Ui.pillButton(this, "复制成文本")` —— HaOverviewActivity、DeviceDetailActivity、Ui.java 定义处；
- 文件内局部包装 `pillButton("选择真设备")` —— DeviceEditActivity 自己有 `private Button pillButton(String label)`，转手调 `Ui.pillButton`。

所以前三轮报的「Java 侧 12 颗全 40dp」只对**看得见的那 12 颗**成立 —— 体检页 6 + 语音页 6。另外 19 颗从未进过报告。

### 一、口径补丁（`tools/pill_height_audit.py` 第二轮扫描）

- 认两种写法：`Ui.pillButton(<ctx>, "…")` 与 `(?<![\w.])pillButton("…")`（局部包装），报告里标 `[pillButton]` / `[pillButton(局部)]`。
- 高度仍按老规矩在 60 行窗口里找最后一个 `setLayoutParams` / `addView(var, lp)`；找不到就记 `未设(继承 Ui 44dp 最小高)` —— 依据是 `Ui.pillButton` 内部 `setMinimumHeight(44dp)`。
- **只认带引号字面量或带括号的实参**：工厂体内的 `return Ui.pillButton(this, label)` 是裸标识符，跳过，否则工厂算一处、体内又算一处，同一颗报两遍。
- 变量名取同一行 `Button x = …`；函数式重建（`Button chip = pillButton(domainLabel(d))`）实参是调用表达式、不是字面量，本轮不猜标签、也不计入（少算，不会多算）。

### 二、重跑后的 Java 侧全谱（31 颗）

| 高度 | 颗数 | 在哪 |
|---|---|---|
| `40dp` | 12 | VoiceRulesPage 6（刷新 / 生成 / 一键补齐 / 改 / 停用·启用 / 删）+ HealthActivity 6（重新体检 / 实时调试 / 指定目录 / 默认 / 打开 HA 映射总览 / 一键迁移选中） |
| `44dp`（含 `wrap_content→44`） | 16 | DeviceEditActivity 9、HaOverviewActivity 6、HaSettingsSheet 1 |
| `38dp` | 3 | DeviceEditActivity 映射行内的「校验这条规则 / 改挂实体… / 选择实体…」 |

### 三、三处值得记的具体事实

1. **DeviceEditActivity 一页里两种高度并存**：9 颗主操作药丸是 `@dimen/control_h`（44dp），而映射提案行里 3 颗缩进小药丸是 38dp —— 38dp 是 v514/v516/v533 有意做的「行内次级动作」，左缩进 `INDENT_SUB`、底部 `SPACE_S`，比主键矮一档是对的，**不建议拍平**。
2. **HaOverviewActivity 5 颗是 `wrap_content`**（撤销上次批量复制 / 清除筛选 / 加载更多 / 校验映射 / 复制到同型号）：传给 `addView` 的 LP 是 `WRAP_CONTENT × WRAP_CONTENT`，但 `Ui.pillButton` 的最小高 44dp 会把它顶住 ⇒ 实际仍是 44dp。跟附一百零一 里 XML 那 13 颗同一个道理：`wrap_content` 在药丸身上永远不是「自然高度」。
3. **HaSettingsSheet 的「测试连接」连 LP 都没设**（`bar.addView(btnTest)`），等于完全吃 44dp 最小高 —— 它是底部弹层里唯一那颗，和弹层里其它控件（文本框、下拉）是不同族的，看着会偏高。

### 四、结论：40dp 的覆盖率其实只有 12/31

之前几轮说的「Java 侧收干净了」是口径错觉 —— 收干净的只是**走工厂的那两个页面**。真正要「全 App 统一 40dp」，得同时动三处杠杆（附一百零一 已记：`Ui.pillButton` 的 44、`themes.xml` 的 `minHeight` 44、`dimens.xml` 的 `control_h` 44），而这一压会连带影响 16 颗 44dp（编辑页主键、HA 总览工具条、HA 设置弹层）与 XML 侧 30 颗。**仍然等拍板，本轮只把谱面补齐、不动代码。**

### 五、盲区（Java 侧）

- 只认**字面量标签**：`pillButton(domainLabel(d))`、`Ui.pillButton(ctx, someVar)` 这类实参是表达式的不计入（少算不多算）。
- 只扫 `ui/` 目录一层 `.java`，子包里的构造点不在视野内。
- 60 行窗口是经验值：药丸构造与 `addView` 之间夹了长段逻辑的会漏，报成「未设」而不是漏行。
- 不判宽度、不判间距、不判是否同一行内并排。

---

## 附一百零三：44 这个数字在四个地方各写一份，谁也不知道另外三个存在 —— 现在有脚本守同步

附一百～附一百零二 数清了「药丸到底多高」，结论是：想把全 App 统一到 40dp，真正要动的是几个**数字**，而不是一页页改 `layout_height`。这一轮把「这几个数字到底在哪」查实了 —— 除了预期中的三处，还有一处一直在自己抄一份。

### 一、四个来源（今天全是 44dp）

| # | 来源 | 位置 | 谁在用 | 形式 |
|---|---|---|---|---|
| 1 | `Ui.H_CONTROL` | `ui/Ui.java:44` | 编辑页 / 详情页 / 批量栏的动态按钮：`Ui.dp(this, Ui.H_CONTROL)`，全仓 16 处引用 | Java `int 常量` |
| 2 | `dimens.control_h` | `res/values/dimens.xml` | XML 布局 `android:layout_height="@dimen/control_h"`（编辑页 9 / 批量栏 7 / 详情页 1） | `44dp` |
| 3 | `dimens.topbar_h` | `res/values/dimens.xml` | 顶栏（同文件注释约定「顶栏与主按钮统一 44」） | `44dp` |
| 4 | `Widget.MijiaSim.Button.Pill` 的 `android:minHeight` | `res/values/themes.xml` | 药丸的**最小高**，所有 `wrap_content` 药丸靠它定高（附一百零一：13 颗） | **原本是字面量 `44dp`** |

第 4 处是真问题：它不是引用 dimen，而是**又把 44 抄了一遍**。今天数值相同所以看不出任何症状，但它是「主操作高度」的第四个副本 —— 将来按附一百零一 的杠杆把 `control_h` 改成 40，改三处漏这一处，结果就是：写死 `40dp` 的药丸变矮、`wrap_content` 的药丸还停在 44dp，同页出现两种高度，而这个差异 4dp 在截图上几乎看不出来。

### 二、本轮两件事

**(1) `themes.xml` 的药丸 minHeight 改成引用 dimen**

```xml
<item name="android:minHeight">@dimen/control_h</item>
```

今天仍是 44dp，**视觉零变化**（`pill_height_audit.py` 复跑，XML 侧仍报 `药丸 style 最小高：44dp`、39 颗的分布不变）。意义是把副本从 4 个减到 3 个，并且药丸高度从此跟着 `control_h` 走。

**(2) 新工具 `tools/check_control_height.py`（只读、只判同步）**

- 读四个来源：`dimens.xml` 的 `control_h`（基准）/ `topbar_h`、`Ui.java` 的 `H_CONTROL`、`themes.xml` 里药丸 style 的 `minHeight`（`@dimen` 会解析成真值再比）。
- 全一致 → 打印四行现值并 `✓`，exit 0；任一不一致 → `✗` 逐条列出并 exit 1。
- 药丸 minHeight 若**写回字面量**，即使数值碰巧相同也额外给一条 `!` 提示 —— 防止有人「顺手改回 44dp」把这个副本又造出来。
- 故意不做：不改值、不建议「应该 40 还是 44」（那是产品与无障碍取舍，要人拍板）；不扫布局里写死的 `40dp`（那是 `pill_height_audit.py` 的活）；不解析 `values-land` / `values-sw600dp` 覆盖。

首跑输出（改完 themes 之后）：

```
  44dp       dimens.control_h（基准）   [values/dimens.xml]
  44dp       dimens.topbar_h（顶栏）   [values/dimens.xml]
  44dp       Ui.H_CONTROL（Java 常量）   [ui/Ui.java]
  44dp       Widget.MijiaSim.Button.Pill 的 minHeight   [values/themes.xml]

✓ 主操作控件高度四处一致（44dp）
```

### 三、为什么这值得单独一轮

前三轮的自查一直在「发现某页还是 44dp → 改那一页」，本质是在**追副本**。附一百 的型号库搜索行、附一百零一的 13 颗 wrap 药丸、附一百零二的 19 颗没数过的药丸，都是同一件事的不同表现：同一个数字散在四处，任何一次改动漏掉其中一处，就要靠人拿截图重新发现一遍。脚本不解决「40 还是 44」这个决定，但它保证**决定之后不会改漏**。

顺带说清一件容易误判的事：`Ui.H_CONTROL` 是 Java 常量，不能引用 `@dimen`；`:app` 里要让它跟着 `dimens.xml` 走，得改成 `getResources().getDimensionPixelSize(R.dimen.control_h)` 的调用点写法（16 处引用全要动）。本轮**没做**这层重构 —— 它属于「合并常量」类改动，收益是少一个副本、风险是 16 处调用点，权衡下来留到真有 40dp 决定时一起做更划算。

### 四、盲区

- 只校验这四个来源的**数值**，不校验「谁真的用了谁」：某个布局若绕过 `control_h` 直接写 `44dp`，本脚本看不见（归 `pill_height_audit.py`）。
- `Ui.H_CONTROL_SM = 30`、`INDENT_SUB = 30`、`ICON_MD = 48` 这三个同族常量不在校验范围（30/48 没有 XML 侧对应物，暂无漂移风险）。
- 不解析主题继承链：药丸 style 若改成继承某个带 minHeight 的父样式，本脚本不会跟上去（写法变了要改脚本）。

---

## 附一百零四：基线上那个「CLOUD 8」，工具其实从来没打印过 —— 每轮都在凭记忆核对一项

第 10 轮起，每轮三项自检都要「逐项比对」十二个数：类 / FIELD / GETTER / PROP(锚点+仓库) / ENTITY / KEY_ONLY / INTENT / ENUM / **CLOUD** / JSON_WRITE / CLOUD_ONLY。这一轮把每个数挨个回工具输出对位时发现：**只有 CLOUD 这一项，`mijia_online_readers.py` 根本不打**。

### 一、先判定：这是查询问题，不是数据问题

判据很简单 —— 如果云端读的类真的多出一个，补印之后总数会**大于**基线；如果只是工具不打印，补印之后应**恰好等于**基线，且子桶能凑齐。

补印（不改任何判据，只在 `只读云端下发对象` 之前加一行）后首跑：

| apk | CLOUD 合计 | = 只读云端（CLOUD_ONLY） | + 字段与云端都读 | + 其它另有已知读法 |
|---|---|---|---|---|
| 601 | **8** | 5 | 1 | 2 |
| 623 | **7** | 4 | 2 | 1 |

与基线 8 / 7 完全吻合。**基线数字是对的，错的是「它不可复核」** —— 这一项每轮其实是拿上一轮的日志在自我确认，挡不住真实漂移。

### 二、「其它另有已知读法」那两个是谁（这也是以前没写下来的）

| apk | 类 | 还命中哪些桶 | 为什么不算缺口 |
|---|---|---|---|
| 601 / 623 | `com/xiaomi/smarthome/device/Device` | FIELD + KEY_ONLY | 云端读的正是 `Device.isOnline` 这个字段本身（它既是我们的注入点，也是宿主读云端结果落地的地方），字段这条路已兜 |
| 601 / 623 | `device/api/XmPluginHostApi$1` | ENTITY_FIELD | 读的是派生实体的 `isOnline` 字段，写点来自 `Device`，属已兜的派生链（附四十二 一带） |
| 623 | `fusion/MiJiaControlViewHostService` | FIELD（字段与云端都读） | 字段与云端都读，字段那条已覆盖 |

所以三版 CLOUD 全集里**没有第四个「纯云端、无兜法」的类**，`CLOUD_ONLY` 5 / 4 就是全部缺口候选，与附五十五 之后的结论一致。

### 三、为什么值得单独一轮（自查机制本身的问题）

前三轮在追「同一个数字写在几处」（附九十九～一百零三：药丸高度、44 的四个副本），这一轮追的是**另一类副本**：基线数字写在日志里、可由工具复现的与不可复现的混在一起，人眼比较时不会区分。一个不可复核的基线项，比没有这一项更危险 —— 它给人一种「十二项都核过了」的错觉。

改法刻意只做输出面：

- 新增一行 `CLOUD 合计 N（= 只读云端 a + 字段与云端都读 b + 其它另有已知读法 c）`，三个子项都能在同一份 stdout 里对位；
- `--json` 增 `cloud` 键（全部命中 CLOUD 的类名，不只是两个子桶），以后要比类名清单可直接 diff JSON；
- 判据一行未动，所以两版其余十一个数复跑不变（本节表格之外不再重复列）。

### 四、盲区

- 只补了 CLOUD 这一项。`FIELD 系合计`、`PROP 合计` 本来就有打印；若以后再加身份桶，记得同步补「合计」行，否则又会出现不可复核项。
- 补印不改 `CLOUD_ONLY` 的入边核查逻辑，「活跃 3 / 零入边 2」这类数字仍依赖 `--calls`，没传 `--calls` 时不会出现。

---

## 附一百零五：设备图标是「一串 URL」，所以换图标不需要挂任何图片加载 —— v642 只动了写 URL 那一行

> **v643 更正（见 附一百零六）**：本节「宿主走 Picasso、content:// 直接能读」的判断是错的。宿主画设备图走 Fresco 的 `SimpleDraweeView.setImageURI`，且在它之前有两道只放行 http/https 前缀的门，v642 的 `content://` 会被换成清空或 `res://` 占位图。下面「实现四段」仍然有效，只有「不用挂加载」这一条已被推翻。

用户拿一个「米家设备图标助手」的 APK 来问能不能并进模块。先看那包是什么：1602 张 PNG 按 `model.png` 命名放在 `assets/icons`，`xposed_init` 指向 `com.example.mihomecustomicon.HookEntry`，**但 classes.dex 只有 1888 字节、只有 5 个 `R$` 类，HookEntry 根本不在里面** —— 它是个空壳图标包，装上去什么也不做。所以要做只能自己实现。

### 一、为什么这件事比看起来简单：米家画设备图只认一个字符串

模板块早已在这条链上：`MijiaIcons`（12147 条型号 → product-center 图片 URL）由 `DeviceBeanFactory.ensureIcon` 写进 `Device.icon` 与 `Device.deviceIconReal`。换句话说 **「设备图标」在宿主眼里就是一串 URL**，画图的事它自己会做。

那宿主的加载器认不认本地图？查两版：601 / 623 都打包了**未混淆的 fork Picasso**（`com/squareup/picasso/mishop`，601 在 classes8、623 在 classes82），类清单里 `ContentStreamRequestHandler`、`AssetRequestHandler`、`FileRequestHandler` 一个不少。也就是说 `content://` 本来就在它的处理范围内。

反过来，全包按 `(String,ImageView)` 精确签名只搜到 **1 个**方法（`com/xiaomi/mico/music/MusicHelper.loadSectionCover`，音乐封面），设备图根本没有「逐点调用某个 load 方法」的形态 —— 这也解释了为什么去找「挂哪个 ImageView 设置点」是条死路：78 个 `Device.getIcon()` 调用点全都只是在拼参数，真正取图全在 Picasso 内部。

### 二、v642 的实现（四段，全在模块侧）

| 段 | 位置 | 做了什么 |
|---|---|---|
| 存储 | 新增 `core/IconStore` | 内置包列目录（`assets/icons`，id = 型号名）；选中后复制到 `files/icons/<id>.webp`；相册图缩到最长边 512 再存 `custom_<时间戳>`；缩略图按 px 采样解码 |
| 出口 | `ConfigProvider#openFile` / `openAssetFile` | 认 `content://com.mijia.devicesim.provider/icon/<id>`，把 `files/icons/<id>.webp` 以只读 fd 递给米家；沿用原有 callingUid 白名单，写模式直接拒 |
| 写入口 | `DeviceBeanFactory.ensureIcon` | `cfg.iconId` 非空时把 URL 换成上面那条（末尾 `?v=<hash>`）；缓存键从 `did→model` 改成 `did→model\|iconId` |
| 界面 | 编辑页「设备图标」行 + `IconPickerActivity` | 三态显示（跟随型号 / 内置某型号 / 自定义图片）；选择页 4 列网格 + 按型号搜索 + 从相册选择 + 恢复跟随型号 |

关键取舍：

- **不走 `file://`**：米家读的是它自己 uid 能到的路径，模块私有目录它进不去（SELinux），只有跨进程 fd 这条路通。Provider 是现成的（本来就 exported + uid 白名单），加一个只读分支即可，不用新增组件。
- **缓存键必须带 iconId**：旧键只比型号，同一型号下换图时 `ensureIcon` 会直接命中缓存返回，字段不重写，界面上等于没改。
- **URL 带 `?v=<hash>`**：宿主 Picasso 有内存/磁盘缓存，URL 不变就一直给旧图。
- **内置包转 WebP(q88)**：原包 1602 张 PNG 共 16MB，模块本身才 6MB；转完 3.2MB，设备图这个尺寸看不出差别。这条写在这里，免得以后有人「顺手换回 PNG」把体积再撑起来。

### 三、盲区（写清，不假装修好了）

- 宿主若有第二套加载器（插件页/RN 页可能走 Fresco 之类）不认 `content://`，那些页面的图标会退成占位图 —— 首页卡片、设备列表、自动化选择页走的是 Picasso，属已覆盖范围。
- 没验证宿主是否对 `icon` 字段做 URL 形态校验（如必须以 `http` 开头）。静态上看 `getIcon()` 只是 `return this.icon`，没有校验点，但这条要真机才敢签字。
- Provider 白名单依赖调用方 uid 落在米家包里；若某个进程换了 uid，会看到占位图而不是错误提示。
- 图标只影响「画什么图」，不参与控制、在线态、卡片大小任何一条链路。

### 四、顺带记下那包 APK 的结论

`米家设备图标助手-1.0`：`assets/icons/*.png` 1602 张（按型号命名）、`xposed_init` = `com.example.mihomecustomicon.HookEntry`、dex 里只有 `R$array/R$mipmap/R$string/R$style/R` 五个类 —— **钩子类缺失，功能是空的**。它唯一有价值的部分就是那 1602 张图，已经按用户要求内置进模块（转 WebP 后 3.2MB）。

---

## 附一百零六：设备图标那串 URL，宿主到底认什么 —— v642 的 `content://` 两道门都过不了

上一节（附一百零五）的结论是「设备图标只是一串 URL，宿主自带的图片加载器（当时以为的 Picasso）认 content://，所以不用挂任何加载」。v642 就是按这个结论出的包。这一轮把 601 全部 12 个 dex 反汇编落地（`dexdump -d` 共 34,379,953 行），按「当前类 + 当前方法」统计 **78 个 `Device.getIcon()` 调用点**，逐方法扫图片加载痕迹，结论与上一节相反。

### 一、宿主画设备图走的是 Fresco，不是 Picasso

- 57 个能定位到具体类的调用点里，**47 个本身没有加载痕迹**（只是把字符串转手给下一层），剩下 10 个里凡是真正落图的，全是 `Lcom/facebook/drawee/view/SimpleDraweeView;.setImageURI:(Ljava/lang/String;)V` / `.setActualImageResource:(I)V` 这一族 —— 也就是 Fresco 的 Drawee。
- 名单：`_m_j/b2`、`_m_j/if5`、`_m_j/jia`、`_m_j/q5f`、`_m_j/w41`、`MiJiaControlViewHostService.createCardRoot`、`mainpage/network/adapters/OooOO0O`、`BleGatewayActivity`、`DevicePushSettingAdpater`。
- Picasso（`com/squareup/picasso/mishop`）确实在包里，但它在本条链路上没有被任何一个 `getIcon()` 调用点用到 —— 上一节把「包里有 Picasso」当成了「设备图走 Picasso」，这是把类清单当调用图读的典型错误。

### 二、两道门：只放行 http / https 前缀

**门 1 —— 中央助手 `_m_j/ni4.o0000oo(SimpleDraweeView, String, int)`**（`0x2640a0` 起，40 条指令，逐条读完）：

```
000d: TextUtils.isEmpty(v2)          → v3
0011: if-nez v3, 0023                // 空串 → 走 else
0013: const-string v3, "http"
0015: String.startsWith("http")      → v3
0019: if-eqz v3, 0023                // 不是 http 开头 → 走 else
001b: Uri.parse(v2) → v2
001f: ni4.o0000oO(view, v2)          // 真正设图（内部 SimpleDraweeView.setImageURI(Uri)）
0023: const/4 v2, 0                  // else 分支：null
0024: ni4.o0000oO(view, null)        // ⇒ setImageURI(null)：把图清掉
```

**门 2 —— 列表行 `_m_j/w41.onBindViewHolder`**（`0x1c4968` 一带）：

```
0082: iget-object v5, v0, L_m_j/ocf;.OooO0Oo   // v5 = 行模型里的图标串
0084: TextUtils.isEmpty(v5) → v7
0088: if-nez v7, 0095                          // 空串 → 走占位
008d: const-string v7, "https://"
008f: L_m_j/urf;.o000OO00(v5, "https://")      // Kotlin 的 startsWith（该函数体 0x26695c 就是一条 String.startsWith）
0093: if-nez v7, 009d                          // 不是 https 开头 → 走占位
0095: sget-object v5, L_m_j/aff;.OooO00o       // 占位资源一侧
0097: sget v5, L_m_j/lr7;.OooO00o
0099: L_m_j/de4;.OooOOOo(I)                    // "res://" + 包名 + "/" + 资源 id（该函数体 0x2598e4 实证）
009d: SimpleDraweeView.setImageURI(v5)
```

`_m_j/jia.onBindViewHolder`（`0x2a0274`–`0x2a02a8`）形状相同：`isEmpty` → `getIcon()` → `urf.o000OO00(icon, "https://")` → 不满足就 `move-object v11, v4`（null），再交给 `ni4.o0000O00` / `ni4.o0000oo`，最后还是被门 1 再挡一次。

`Device.getLogo()`（`0x524d36` 起）只是回退链：`devPicInfo.logo` →（空则）`getCarImageUri("OBLIQUE_VIEW_HALF")` →（空则）`getIcon()`，本身不做形态校验。

### 三、判定：这是「结论错误」，不是查询问题

字节码是自明的：字符串只要不是 `http` 开头，宿主就不会把它交给加载器。v642 交给宿主的 `content://com.mijia.devicesim.provider/icon/<id>`：
- 门 2 不过（不是 `https://`）→ 被换成 `res://…` 占位图；
- 就算门 2 过了，门 1 也不过（不是 `http`）→ `setImageURI(null)` 清空。
所以 **v642 的自定义图标在宿主侧画不出来**（模块自己的编辑页是用 `IconStore.load` 直接解位图，不受影响，这也是当时自测没露馅的原因）。这不是「工具漏判」，是上一节的架构判断错了，必须改代码。

### 四、v643 的修法：先过门，再在加载口换成本地图

| 步骤 | 位置 | 做法 |
|---|---|---|
| 1 | `Consts.ICON_URL_HOST` = `icon.mijia-sim.local` | 交上去的 URL 改成 `https://icon.mijia-sim.local/<id>?v=<hash>` —— 域名不解析、永不联网，但两道门都放行 |
| 2 | 新增 `hook/IconDrawHook` | 挂 `com.facebook.drawee.view.SimpleDraweeView#setImageURI` 的全部重载（`HookUtil.hookAllByName`）；命中自家域名就 `setResult(null)` 跳过原方法，改调 `setImageURI(content://…/icon/<id>)` |
| 3 | 重入 | 第二次进来 scheme 是 `content://`，`Consts.isIconUrl` 为 false → 原样放行给 Fresco，由 `LocalContentUriFetchProducer` 走 `ConfigProvider#openFile` 拿字节 |
| 4 | `IconStore.url` / `contentUrl` | 前者给宿主（假 https），后者只给本挂点（真 content）；两者都带同一个 `?v=<hash>`，换图后 URL 变、宿主缓存不复用 |

为什么挂在 Fresco 而不挂 `_m_j.ni4` / `w41` / `jia`：那三个是混淆名，每版都换；Drawee 是库类名，601/623 都不变。一个挂点覆盖首页卡片、自动化选设备页、多设备列表 —— 因为所有路径最后都要落 `setImageURI`。

### 五、盲区（照实写）

- **Fresco 是否真的打包了本地 content 取图器**：601 有 `com/facebook/drawee/*`，但 `LocalContentUriFetchProducer` 的类名未逐一核对；若它被裁掉，第 3 步会退成占位图（`?v=` 与 provider 都已就绪，属可修）。
- **RN / 插件页可能另有一套加载器**（不走 Drawee）：那些页面即使拿到假 https 地址也不会进本挂点，会尝试真去联网，结果是占位图。
- **宿主若对 `icon` 字段另有主机名白名单**（静态没看到，只有前缀判断），假域名仍会被拦；这条要真机。
- 挂点用 `hookAllByName` 会连 `setImageURI(String, Object)` 一类重载一起挂上，属预期；只对自家域名生效，其它调用只是一次字符串前缀比较。

## 附一百零七：「点重启」报成功、米家却还是旧样子 —— 重启到底有没有杀掉进程

来自用户回执（v643 装机后）：「每次对设备编辑后重启米家进程，实际上对米家的修改好像不起作用，只有杀掉米家后台、重新启动米家后才起作用。」

### 一、先把两种可能分开

| 可能 | 现象 | 判别 |
|---|---|---|
| A 配置没写进去 | 无论怎么重启都是旧值；Provider 里 `files/config.json` 也还是旧值 | 编辑页保存走 `ConfigRepository.saveAsync` → Provider `insert/update` → `notifyChange`，与「怎么重启」无关 |
| B 进程没死 | 配置是新的，但米家老进程里 `DeviceListHook` 早就把 bean 建完了，不会再读 | **「划掉重开」有效而「点重启」无效，只有 B 能解释**：两条路面对的是同一份配置、同一次 Hook 安装，唯一的差别就是进程到底死没死 |

Hook 的生命周期只跟进程绑定，`XposedEntry` 里没有任何跨进程常驻状态；所以「划掉重开」能生效 = 配置与 Hook 都没问题 = 「点重启」那条路上的 `am force-stop` 没落地。

### 二、旧命令为什么必然「假成功」

```sh
mkdir -p /data/local/tmp/...; date +%s%3N > <flag>; for p in <包名...>; do am force-stop $p; done; echo __DS_RESTART_DONE__
```

- `am` 的报错只进 stderr（`Error: ...` / `am: not found` / 权限被拒），而循环之间是 `;`，**不会中断**；
- 结尾哨兵 `echo` 无条件执行 ⇒ `out.contains(DONE)` 恒真 ⇒ `Result.success("")` ⇒ 界面「已重启作用域，下次打开生效」；
- 失败路径只把 stderr 塞进 `detail`，而 `detail` 只在「哨兵没出现」时才被用上 —— 等于永远看不到。

于是「报成功但没杀」，用户只会怀疑配置没写进去。

### 三、v644 的改法

| 步骤 | 命令 | 目的 |
|---|---|---|
| 1 | `pm path $p` | 没装的包直接 `MISSING`，不拿它当失败 |
| 2 | `am force-stop $p` + `sleep 0.4` | 正常路径 |
| 3 | `pidof $p` | **复查**，这一步是整条修法的核心 |
| 4 | `pm list users` → `am force-stop --user $u $p` | 双开 / 分身 / 工作资料里跑的是另一个 user 的实例，默认 user 0 杀不到 |
| 5 | `kill -9 $ids` | 厂商保活、前台服务、锁定的最近任务，force-stop 不认就硬杀 |
| 6 | 再 `pidof` | 三步都过不去才 `ALIVE`，连 pid 一起报出来 |

结论汇总：`ALIVE` → 直接失败并点名（「这些应用杀不掉：com.xiaomi.smarthome(pid 12345)」）；一条 `DEAD` 都没有 → 提示确认 LSPosed 作用域与包名；成功则带「已停止 N 个应用进程，跳过未安装 M 个」。

### 四、盲区

- 到底哪一步救回来的、本机是不是双开环境，静态看不出来 —— 要等这版在真机上点一次「重启作用域」看提示里的数字；
- `pidof` 在极老 ROM（Android 6 以下）不一定有，此时复查恒空、会退回「假成功」；本模块最低 API 28，可接受；
- 若 米家 被系统「锁定」且 root 也不允许 `kill -9`（SELinux 域限制），会稳定报 `ALIVE` —— 那时只能引导用户手动划掉，文案已经这么写了。

## 附一百零八：设备列表页同时装两种设备 —— 真实设备的数据从哪来

### 一、两边的数据源不同，这才是能不能放同一页的关键

| | 模拟设备 | 真实设备 |
|---|---|---|
| 谁产生 | 本模块 `files/config.json`，由 `DeviceListHook` 注入宿主列表 | 米家账号里的真机，模块不持有 |
| 模块能读到什么 | 全部字段（型号、房间、属性、映射、图标…） | 只有 `files/realdevs.json`：`did` / `name` / `model` / `homeId` / `shared` |
| 写回 | 直接改 config 再 notifyChange | **不改**：名称、型号、开关都归米家管；只有换图标这类「宿主的显示层」才由 Hook 侧另接 |
| 门控 | 总开关「向米家注入模拟设备」 | 「绑定真实设备」`SimConfig.realDeviceBinding`，关着时采集整链空转，清单就是空的 |

`realdevs.json` 由米家进程写（`DeviceListHook` 的采集段），模块界面读；`ConfigChannel.readRealDevs` 带短 TTL 缓存 + ContentObserver，
所以米家在首页刷一次列表，切回模块这一页就能看到新的。

### 二、v645 的结构改动

- 底部首个 tab `tab_devices` 文案「模拟设备」→「设备列表」（`lbl_devices` 同步；`usage_text` 里的说法后续按需再校）；
- `page_devices.xml`：顶部一颗两段药丸（`seg_sim` / `seg_real`，34dp，选中段吃 `bg_seg_action` + `on_accent` 字，另一段 `bg_pill_ripple`）；
  原来那一整坨（功能栏 / 筛选 / 搜索 / 批量栏 / 列表 / 空态）收进 `sim_panel`，`layout_weight=1`；
  新起 `real_panel`（`real_count` + `real_list` + `real_empty`），互斥切换只动 `visibility`；
- `MainActivity.setDeviceScope(boolean)`：切段 → `styleScopeSegments()` + 真实段重读清单；模拟段回来只是 `adapter.reload()`，筛选与选中态不动；
- `ui/RealDeviceAdapter`：只读行 `item_real_device`（昵称粗体 + 「型号 · did · 共享」小字），刻意不带拖拽条/三点菜单/开关；
- 空表分两种原因：`cfg.realDeviceBinding` 关 → 指路「更多 → 更多开关」；开着但为空 → 指路回米家刷一次。

### 三、留给下一步的接口

真实设备要「换图标」，差的就是在这份清单上落一张 `did → 图标` 的映射（`IconStore` 已有图标文件与 Provider `openFile`），
再在 Hook 侧把该 did 的 `Device.getIcon()` 返回值换成假 https 地址 —— 与模拟设备走同一条 `IconDrawHook` 转换链，
不写宿主数据库。入口就挂在这一页的真实设备行上即可，改动不需要动真实设备面板的结构。

---

## 附一百零九：真实设备列表要和模拟设备长一样 —— 样式靠什么对齐、房间从哪来

### 一、行样式「不像」是两套 XML 各写各的

v645 的 `item_real_device.xml` 是照着「一行名称 + 一行型号」自己写的，`item_device.xml` 是另一套骨架（`minHeight`、内边距、字号、第二行标签）。
同一个 `RecyclerView` 里两套骨架并排看，落差就在这几处。v646 直接把 `item_real_device.xml` 重写成 `item_device` 同构：
`minHeight` 64dp、`paddingStart=space_6` / `paddingEnd=space_14`，名称 `text_16` 粗体主色，第二行一颗「真机」标签（`text_13` 粗体 `accent_deep`）+
`real_meta`（`text_13` `ink_muted`，拼「型号 · 房间 · 家庭」）。**没有新增视觉语言**，就是把模拟设备那套搬过来。

### 二、房间筛选卡在数据上：`realdevs.json` 原来没写 `roomId`

采集段（`DeviceListHook.captureRealDevices`）一直能读到设备的 `roomId`，但只在 `homeId` 为空时借它反查家庭，**不落盘**。
所以 v645 的真机清单只有 `homeId`，房间无处可来。v646 改为把 `roomId` 一并 `row.put("roomId", …)` 写进 `realdevs.json`。

> **v648 更正**：这一步在真机上写进去的其实是空串 —— `Device` 类根本没有 `roomId` 字段（见附一百一十一），
> `firstNonEmpty(o, "roomId", …)` 恒为 null。真正可用的房间归属在 `Room.dids` 上，v648 才补上。

两点必须讲清：

1. **旧清单没有这个字段**。真机上要先装 v646、再回米家刷一次列表（`realDeviceBinding` 开关打开），`realdevs.json` 才会带 `roomId`。
   在此之前房间 chip 只剩「全部房间」，每台设备的房间名为空 —— 不报错，但也筛不动。
2. **`homes.json` 里没有设备映射**。它只有 `[{id,name,rooms:[{id,name}]}]`，房间与设备的对应关系只在 `realdevs.json` 的 `roomId` 里。
   所以房间筛选是「按设备自己的 `roomId` 分组」，不是读 `homes.json` 推断。

### 三、筛选 chip 的取舍

- 家庭按 `homes.json` 的顺序排（和米家在米家里看到的顺序一致），房间跟着所选家庭走；一个家庭都没有时家庭行整行收起（`View.GONE`），避免出现只有一颗「全部家庭」的空条。
- chip 32dp，选中吃 `bg_seg_action` + 白字，未选 `bg_glass_pill` + `ink_muted` —— 与两段药丸同一套配色，只是小一号，不抢主切换的视觉。
- 计数改「N / M 台真实设备」，`N` 是当前范围、`M` 是总数；范围里空了给 `hint_no_real_in_scope`（换个范围），与「开关没开」「列表还没刷」两条空态文案分开。

### 四、模拟设备顶部两颗按钮压到 34dp

`btn_add` / `btn_open_mijia` 原来是 `Widget.MijiaSim.Button.Pill` 的 44dp。v646 显式 `layout_height=34dp` + `minHeight/minWidth=0dp` +
上下 `padding=0` + `text_13`，与上方 `seg_sim/seg_real` 同高。**注意**：这里是就地覆盖 style，不是改 style 本身 ——
`check_control_height.py` 守的 44 处药丸语义不变，其他页面的按钮高度不受影响。

---

## 附一百一十：型号库的四排药丸压成两颗 —— 范围靠循环、维度靠先问再选

### 一、三颗范围药丸为什么能变一颗

原来「全部 / 收藏 / 最近」是三颗等宽药丸，占一行但每颗只有两个字，左右全是空白。v647 改成一颗：
点击 `setScope((scope + 1) % 3)` 顺序换档（全部 → 收藏 → 最近 → 全部），文案固定为「全部 / 收藏 / 最近」，
当前那一档用 `SpannableStringBuilder` + `ForegroundColorSpan(accent)` + `StyleSpan(BOLD)` 上色，其余段保持 `ink` 常规。
**条数从按钮上撤掉了** —— 原来写「收藏 12」「最近 8」，数字一变按钮里的字宽就抖；现在条数只在空态提示行里出现。

### 二、三颗筛选药丸变成「先选维度、再选值」

品牌 / 类型 / 子类原本各一颗下拉按钮，点开直接是那一维的多选弹窗。合并后只剩一颗，点击先弹三项：
`品牌 · <当前摘要>` / `类型 · <当前摘要>` / `子类 · <当前摘要>`，选哪一项就进哪个老弹窗
（`showBrandPicker` / `pickCategory` / `pickSubcategory` 一个都没改，只是入口换了）。
这样做的取舍是「多点一次」，换来的是筛选区从四行降到一行；三个维度各自的多选、清除、搜索逻辑零改动，回归风险最低。
按钮文案在有筛选时挂 `· N`（N = 三集合总数）并转 accent —— 面板收起后也能看出这页被筛过；`catalog == null`（目录坏了退回旧清单）时整颗置灰。

### 三、布局与收放动画不受影响

`filter_panel` 里只剩下「型号数量 + 同步日期 + 排序」那一行，`setFilterExpanded` / `animateFilter` 用的还是 `measureHeight`，
面板变矮只是动画终值变小；两颗新药丸在 `filter_panel` 之外，下滑收面板时不会被一起收走。

---

## 附一百一十一：「全部家庭有设备、点进家庭全空」—— 归属到底从哪读

### 一、先证伪：宿主 `Device` 类没有任何家庭/房间字段

601 的 `classes10.dex` 里 `Lcom/xiaomi/smarthome/device/Device;`（`dexdump -d`，类块起始行 2524039）：

- `Superclass : 'Ljava/lang/Object;'`
- 字段表里只有 `accessType`、`CARD_SIZE_*`、`COM_*`、`PERMISSION_*`、`PID_*`、`TAG`、`VOICE*` 这些；
- 整个类块 `grep -ci "roomId"` = **0**，`homeId` 也是 0，更没有 `getRoomId()` / `getHomeId()`。

也就是说 v646 写的 `firstNonEmpty(o, "homeId", "homeID", "houseId")` 与 `firstNonEmpty(o, "roomId", "roomID")` 永远返回 null：
`realdevs.json` 那两个键一直是 `""`。界面按家庭筛选时拿空串去比家庭 id，一台也对不上 ——
表现正是「全部家庭能看全部设备，点进任何一个家庭都是空」。

### 二、正解：`Room.dids`

`Lcom/xiaomi/smarthome/homeroom/model/Room;`（`classes11.dex`，类块起始行 2807051）字段表里有 **`dids`**，
并带 `getDids()` / `setDids()` / `mergeDids()`。这份名单就是米家自己「按房间看设备」用的数据，
来源是 `Home.getRoomList()` —— 恰是我们已经在挂的那个点。

v648 做法：

1. `roomsArray()` 给每个房间多写一个 `dids`（`HookUtil.readFieldQuiet(room, "dids")`，元素可以是 did 字符串或带 `did` 字段的 bean；`Consts.isSimulatedDid` 过滤假 did）。名单为空时不写这个键，`homes.json` / `rooms.json` 格式向后兼容。
2. 界面侧 `parseRealHomes()` 顺手建两张表：`realRoomByDid`（did → roomId）、`realHomeOfRoom`（roomId → homeId）。
3. `applyRoomDids()` 在渲染前补齐：`roomId` 空就用 did 反查的房间；`homeId` 为空、或该值在 `homes.json` 里根本不认识（旧批次写下的 id）就用房间所属家庭覆盖。
4. 空态分流：`realWithScope` 统计「带归属的设备数」，选中范围却筛空时，若为 0 提示「这批设备还没带归属，回米家刷一次房间列表」，否则才是「范围内确实没有」。

**为什么不在 Hook 侧直接写进 realdevs**：`realdevs` 采集发生在设备列表/映射被读时，`Room.dids` 发生在房间列表被读时，
时序不保证；先在界面侧按 did 反查，等于把「最后知道的那份归属」用起来，且不改宿主任何数据、不新增文件。

## 附一百一十二：`Room.dids` 真有数据吗 —— 解析路径与活跃度核对

### 一、`Room.parse` 一定填 `dids`

601 `classes11.dex` 的 `Room.parse(Lorg/json/JSONObject;)Lcom/xiaomi/smarthome/homeroom/model/Room;`（入口 `0x4ff078`，197 个指令单元）第一条就是 `const-string v0, "dids"`（string@9970）。`0x008b` 起：

```
0x008b  invoke-virtual {v12, v0}, JSONObject.isNull:(Ljava/lang/String;)Z
0x0091  invoke-virtual {v12, v0}, JSONObject.optJSONArray:(Ljava/lang/String;)Lorg/json/JSONArray;
0x0097  new-instance v0, L_m_j/grg;                        // CopyOnWriteArrayList 包装
0x009e  invoke-direct {v0, v1}, L_m_j/grg;.<init>:(Ljava/util/concurrent/CopyOnWriteArrayList;)V
0x00a1  iput-object v0, v10, Room;.dids:Ljava/util/List;    // field@58db
0x00a4  invoke-virtual {v12}, JSONArray;.length:()I
0x00aa  invoke-virtual {v12, v0}, JSONArray;.optString:(I)Ljava/lang/String;   // 逐个元素
```

即 JSON 里的 `dids` 是**字符串数组**（did 列表），解析后落进 `Room.dids`，类型 `java.util.List`、实现是 `_m_j/grg`（`CopyOnWriteArrayList` 子类）。`Room.<init>()`（`0x4ff4c4`）里 `dids` 也初始化成同类空表 —— 所以「字段非 null 但空」是正常状态，v648 的 `didsOf()` 空表时直接不写键，口径没问题。

### 二、活跃度：`parse` 很冷，`getDids` 很热

`/tmp/aud601/calls.tsv`（601 全 dex 的调用边计数）里：

| 目标方法 | 入边调用点数 |
|---|---|
| `Room;.parse:(Lorg/json/JSONObject;)Lcom/xiaomi/smarthome/homeroom/model/Room;` | **3** |
| `Room;.setDids:(Ljava/util/List;)V` | **27** |
| `Room;.getDids:()Ljava/util/List;` | **84** |

`parse` 只有 3 处，说明房间对象多数不是从这段 JSON 解析来的（更可能来自 DB/DAO 或其它构造），但 `getDids` 有 84 处读取、`setDids` 有 27 处写入 —— 宿主自己就靠这个字段做「按房间看设备」，因此 `getRoomList()` 交出来的 Room 在真机上是带名单的，v648 取 `Room.dids` 的方向成立。

### 三、残余风险与兜底

唯一没被静态证死的分支：某次 `getRoomList()` 返回的 Room 来自「早期写库时没落 dids」的行，此时 `dids` 是空表，界面侧反查不到归属 —— 表现仍是点进家庭为空。兜底不变：先在米家里把设备重新归一次位（触发宿主写 `dids`），再回模块刷新；`homes.json` 整份都没有 `dids` 键即可判定是这一种。

## 附一百一十三：v649 两颗按钮的收口 —— 维度丸只写一个词、真实设备行去掉「真机」

### 一、维度丸只写「上次用的那一个维度」

v647 把三颗维度丸压成一颗后，按钮正文是固定全称「品牌 / 类型 / 子类」，7 个字 + 分隔符在右半幅里明显比左边「全部 / 收藏 / 最近」长，两侧视觉不平衡。v649 改成：

- 新增 `filterDim`（0 品牌 / 1 类型 / 2 子类，默认 0），记住上次选的维度；
- 正文 = `filterDimName(filterDim)`，即 `dim_brand` / `dim_cat` / `dim_sub` 之一；
- 有筛选时挂 ` · N`，`filter_dimension_count` 由「全称 · %1$d」改为 `%1$s · %2$d`（先名字后条数，名字来自当前维度）；
- 点开仍弹 `title_pick_dimension` 三项，选完先回写 `filterDim` 再进老的 `showBrandPicker` / `pickCategory` / `pickSubcategory`，并 `buildFilterBar()` 重画按钮 —— 所以「换维度」这件事从按钮文案变成了按钮文案 + 弹窗两项行为合一；
- 布局里 `btn_filter_cycle` 的默认 `android:text` 从 `filter_dimension_label`（已删除）换成 `dim_brand`，首次绘制（目录未就绪、按钮置灰）也不会出现空白。

### 二、真实设备行去掉「真机」标签

`item_real_device.xml` 自 v646 起第二行是「真机」+ `型号 · 房间 · 家庭`，但这一段本来就只列真机，标签是冗余信息。v649 删掉 `real_type` 这个 `TextView`（和 `real_device_tag` 文案），第二行直接是 `real_meta`，与 `item_device` 的信息行一一对应；`RealDeviceAdapter` 本来就没绑定 `real_type`，代码侧无需改动。

### 三、口径不变的边界

- 模拟设备那段的 44dp 药丸、真实设备顶部 34dp 按钮高度、家庭/房间 chip 的 32dp 都没动（`check_control_height.py` 与 `pill_height_audit.py` 仍按原口径跑）。
- 型号库「全部 / 收藏 / 最近」那颗的逻辑（`setScope((scope+1)%3)` + 分段着色）没动，只改了旁边那颗的文案口径。

> **v650 回退**：这一段里「维度丸只写一个词」是理解偏差 —— 用户要精简的是**点开后的选项**。v650 已把按钮正文恢复成「品牌 / 类型 / 子类」全称（有筛选挂 ` · N`），改的是弹窗形态，见附一百一十四；`filterDim` 只留作小卡标当前行。

## 附一百一十四：v650 维度选择换形态 —— 按钮下三行小卡，而不是系统列表

### 一、v649 做错了哪一半

用户原话是「『品牌、子类、类型』这个选项精简显示」，v649 理解成按钮正文 —— 把 `btn_filter_cycle` 上的「品牌 / 类型 / 子类」换成「上次用的那一个维度」。实际要看的是**点开之后**：

- 旧实现 `AlertDialog.setTitle("要筛哪一类？").setItems(...)`，三项文案由 `dim_item_fmt`（`%1$s · %2$s`）拼成「品牌 · 全部品牌」「类型 · 全部类型」「子类 · 全部子类」；
- 弹窗自带标题、取消按钮、全屏遮罩，三项挤在中间，信息密度和「只是换个维度」这个动作不匹配。

v650 回退按钮文案（`filter_dimension_label` 复原，有筛选仍是 ` · N`），改弹窗形态。

### 二、改成锚在按钮下沿的 `PopupWindow`

新布局 `res/layout/popup_dimension_menu.xml`：垂直三行 `TextView`（`dim_row_brand` / `dim_row_cat` / `dim_row_sub`），行高 40dp、左右 `space_10` 内边距、文字 14sp、底是既有 `bg_glass_popup`（与顶栏三点菜单同一张玻璃卡）。

代码侧：

```java
PopupWindow popup = new PopupWindow(card, b.btnFilterCycle.getWidth(),
        ViewGroup.LayoutParams.WRAP_CONTENT, true);
popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT)); // 否则外部点击不关
popup.setOutsideTouchable(true);
popup.setElevation(Ui.dp(this, 8));
popup.showAsDropDown(b.btnFilterCycle, 0, Ui.dp(this, 6));
```

- 宽度直接取按钮当前宽度 ⇒ 小卡与药丸左右对齐，视觉上就是这颗按钮「展开」；
- 当前维度（`filterDim`）那行 `accent_deep` + BOLD，其余 `ink` 常规 —— 换维度前先能看出现在筛的是哪一类；
- 点行先 `dismiss()` 再进 `showBrandPicker` / `pickCategory` / `pickSubcategory`，避免新弹窗压在还开着的小卡上；
- `ColorDrawable(Color.TRANSPARENT)` 不能省：`PopupWindow` 没有背景时点外面不会关。

### 三、连带清理

- `filterDimName()` 删除（按钮不再写单词维度）；
- `title_pick_dimension`（「要筛哪一类？」）与 `dim_item_fmt`（`%1$s · %2$s`）两条文案删除 —— 小卡里只有三个词，没有标题、没有摘要尾巴；
- `filterDim` 字段保留，作用从「决定按钮正文」降级为「只给小卡标当前行」。


## 附一百一十五：真实设备房间多了划不动、一划就跳型号库 —— 横向手势被整页滑动抢走

### 一、抢手势的是我们自己写的 `TabSwipeLayout`

四个 tab 页不是 `ViewPager`，而是同一 `FrameLayout` 里叠着、外面套一层 `ui/TabSwipeLayout` 实现「左右滑切页」。它的 `onInterceptTouchEvent`：

```java
case MotionEvent.ACTION_MOVE:
    if (!dragging && e.getPointerCount() == 1) {
        float dx = e.getX() - downX, dy = e.getY() - downY;
        if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.6f) {
            dragging = true;
            return true;   // 从这里起整条手势归外层
        }
    }
```

真实设备的家庭 / 房间 chip 放在 `HorizontalScrollView`（`real_home_bar`、`real_room_bar`）里，房间一多就溢出。但手指在那一行往左划时：

1. `HorizontalScrollView` 还没越过自己的 slop、没开始滚；
2. 外层 `TabSwipeLayout` 先看到横向位移超过 slop，直接 `return true` 接管；
3. 抬手时按位移方向回调 `onSwipeLeft/onSwipeRight` —— 往右划就是回上一个 tab，即型号库。

AOSP 的 `HorizontalScrollView` 只在内部滚起来之后才处理事件，它**不会**像 `RecyclerView` 那样主动 `requestDisallowInterceptTouchEvent`，所以必须由我们用的人补这一步。

### 二、v651 的补法

`MainActivity.freeHorizontalRows(View root)`：递归遍历整棵页面树，遇到 `HorizontalScrollView` 就挂一条 `OnTouchListener`：

```java
root.setOnTouchListener((v, e) -> {
    if (e.getActionMasked() == MotionEvent.ACTION_DOWN
            && (v.canScrollHorizontally(1) || v.canScrollHorizontally(-1))) {
        ViewParent p = v.getParent();
        if (p != null) p.requestDisallowInterceptTouchEvent(true);
    }
    return false;
});
```

- `ACTION_DOWN` 时就声明，才能让外层在后续 `ACTION_MOVE` 里跳过 `onInterceptTouchEvent`（该标志会在下一个 DOWN 自动清掉，不需要手动复位）；
- `return false` 表示不消费，事件照常交给 `HorizontalScrollView` 自己滚；
- 只有 `canScrollHorizontally` 为真（内容确实溢出）才声明 —— 内容一眼能看全的行仍然允许整页左右滑切 tab，不至于把切页手势废掉半屏；
- 调用点三处：`setContentView` 之后对 `shell`（覆盖已建好的设备页 / 更多页）、`ensureLibrary()` 与 `ensureVoice()` 在把新页 `addView` 之后各跑一次（懒加载页当时还不存在）。

### 三、踩到的编译坑

`requestDisallowInterceptTouchEvent` 定义在 `ViewGroup` 上，`View` 没有 —— `v.requestDisallowInterceptTouchEvent(true)` 直接 `cannot find symbol`。要写成 `v.getParent().requestDisallowInterceptTouchEvent(true)`（`ViewParent` 接口里有这个方法），并 `import android.view.ViewParent`。

## 附一百一十六：v652 横向手势改在拦截层判定 —— v651 的 `OnTouchListener` 为何一场空

### 一、v651 的声明从来没发出去

v651 的假设是：`HorizontalScrollView` 收到 `ACTION_DOWN` 时会走自己的 `OnTouchListener`，在那里 `getParent().requestDisallowInterceptTouchEvent(true)`，父链（含 `TabSwipeLayout`）就会被打上 `FLAG_DISALLOW_INTERCEPT`，`onInterceptTouchEvent` 不再被调用。

实际分发路径（`ViewGroup.dispatchTouchEvent`）：

1. `ACTION_DOWN` 先进 `TabSwipeLayout`，`resetTouchState()` 清掉 `FLAG_DISALLOW_INTERCEPT`，`onInterceptTouchEvent(DOWN)` 返回 false，事件继续下发；
2. 进 `HorizontalScrollView.dispatchTouchEvent` → 先给孩子（chip 行 `LinearLayout` → 那颗 `TextView`）；
3. chip 挂了 `OnClickListener` ⇒ `clickable=true`，`TextView.onTouchEvent(DOWN)` 返回 true，**事件被子 View 消费**；
4. `HorizontalScrollView` 因此不会再调 `super.dispatchTouchEvent` → 它的 `mOnTouchListener` 不执行。

结论：只要手指落在 chip 上（用户要滑的就是 chip 行，必然落在 chip 上），v651 的声明一次都不会发出，`TabSwipeLayout` 在接着的 MOVE 里照旧按 `|dx| > slop && |dx| > 1.6|dy|` 接管，抬手切到型号库 —— 与用户回执完全吻合。`requestDisallowInterceptTouchEvent` 本身没坏，是调用点根本没被执行。

### 二、v652 的改法：在拦截层做命中判定

`TabSwipeLayout` 新增字段 `blocked` 与递归命中函数：

```java
case MotionEvent.ACTION_DOWN:
    downX = e.getX();
    downY = e.getY();
    dragging = false;
    blocked = hitsHorizontalScroller(this, e.getX(), e.getY());
    break;
case MotionEvent.ACTION_MOVE:
    if (blocked) break;          // 整段手势让给子树
    ...
```

`hitsHorizontalScroller` 从自己往下逐层算子 View 在本层坐标里的矩形（`child.getX() - parent.getScrollX()` 起算），只有落点在矩形内才继续：

- 该 View 自身 `canScrollHorizontally(1) || canScrollHorizontally(-1)` 为真 ⇒ 判定命中（`HorizontalScrollView`、横向 `RecyclerView` 都算）；
- 否则若是 `ViewGroup` 就带着「落点在本层里的相对坐标」递归下去。

`getVisibility() != VISIBLE` 的分支直接跳过 —— 四个 tab 页是叠在同一个 `FrameLayout` 里靠可见性切换的，隐藏页里的横向行不能误拦。

### 三、为什么判定放在 `ACTION_DOWN` 而不是 MOVE

`canScrollHorizontally` 只反映「当前还能不能往这个方向滚」。若等到 MOVE 再判，行已经被子 View 滚到边界时判定会翻成 false，同一段手势中途从「滚行」切成「切页」，手感发飘。`ACTION_DOWN` 判一次、整段沿用，语义是「起手压在可横滚的行上，这一下就归行」。

### 四、`freeHorizontalRows` 为什么还留着

它挂在行自身的 `OnTouchListener` 上，只有手指按在**行内空白**（chip 之间、行尾留白）时才走到，那时子 View 不消费 DOWN、行自己拿到事件。分工：空白处由它声明，chip 上由拦截层命中判定兜住，两条路互不冲突。代码注释已写明这一点，避免下一轮又把它当成主修法。

## 附一百一十七：真实设备可编辑（v653）—— 在取值处回答，不写宿主库

### 一、为什么不在真机 Device 上写字段

模拟设备的图标是 `DeviceBeanFactory` 造 bean 时直接写字段（v642），因为那颗 bean 是我们自己造的。真实设备的 `Device` 是米家从自己库里读出来的对象，改它的 `icon` 字段等于在宿主内存里伪造状态：既不持久（下次从库里重建就没了），也踩了「不往宿主数据库插伪造行」这条否决线。

所以 v653 只做两件事：**在取值处回答**（图标）和**在读侧压过**（卡片大小），两处都在 `config.json` 里落自己的映射，米家账号、云端、设备本身一概不动。

### 二、图标：`Device.getIcon()` / `getLogo()` 处 `setResult`

601 反汇编（`classes10.dex`，`Device` 类块）：

- `getDid()Ljava/lang/String;`
- `getIcon()Ljava/lang/String;`（`PUBLIC DECLARED_SYNCHRONIZED`，56 个 code unit、4 段 catch —— 说明它自己会去查库/回退，不是纯字段读）
- `getLogo()Ljava/lang/String;`
- `setIcon(Ljava/lang/String;)V`

`RealIconHook` 用 `HookUtil.hookAllByName` 把这两个名字的全部重载都挂上，`before` 里：

1. 只处理无参重载（带参的不碰）；
2. `did = readFieldQuiet(dev, "did")`，空就直接放行；
3. `Consts.isSimulatedDid(did)` 为真也放行 —— 假设备的图标在造 bean 时已写进字段，这里再改会绕开 `DeviceBeanFactory` 的缓存口径（`model|iconId`）；
4. 读 `cfg.realIcon(did)`，没设过放行；设过就把结果换成 `IconStore.url(iconId)` 那串假 https。

后面这一段完全复用 v643 的链路：假 https 过宿主两道 `startsWith("http"/"https://")` 门 → `IconDrawHook` 在 `SimpleDraweeView.setImageURI` 处换成 `content://…/icon/<id>` → `ConfigProvider#openFile` 递字节。**真实设备与模拟设备从此共用同一条图片链**，不用新写任何加载代码。

### 三、卡片大小：读侧三处改口径

`CardSizeHook` 原来三处读点都走 `simOf(did)`（先 `isSimulatedDid` 再 `findByDid`），所以真机一律放行。v653 把它们统一换成 `cardSizeOverride(did)`：

| 读点 | 位置 | 语义 |
|---|---|---|
| `Device.getCardSize()` | `GET_CARD_SIZE` after | 宿主问「这条设备几档」 |
| `CardScale$Companion.OooO00o(Integer, Device, Z)` | `RESOLVE` before | 解析成 Min/Middle/Max |
| 首页 `UIModel` 构造（两处分片重载） | `MODEL` after | 写进模型 `scale` 字段 |

口径：先 `findByDid`（模拟设备，`cardSize` 的 0 也是权威档位，直接返回）；否则若不是假 did，读 `realCardSizes`，**缺键返回哨兵 `NO_OVERRIDE = Integer.MIN_VALUE`**。这里不能用 0 当空值 —— 宿主档位语义是 0 中 / 1 小 / 2 大，0 是合法档位（中卡片），用 0 表示「没设过」会让「显式设成中卡片」和「跟随米家」无法区分。

写侧不动：米家自己的「設為大卡片」对真机本来就跑得通（云端认识真 did），模块不去拦 `CardScaleApi` 的真 did 分支。用户在模块里设过本地档位时，读侧本地值压过 `comFlag` —— 这是「本地覆盖」，选「跟随米家」即删键还原。

### 四、UI 与落库

- `RealDeviceAdapter`：行加 40dp 缩略图（只在设过图标时 `VISIBLE`，否则整块 `GONE` 保持原来的两行骨架），行点击/长按都回调 `OnRowAction`；
- `MainActivity.showRealRowMenu`：菜单项按当前状态拼（已换图标才出现「恢复米家原图」），加「卡片大小」四档（跟随 / 中 / 小 / 大）；
- 写入一律 `cfg.putRealIcon` / `cfg.putRealCardSize` + `UiBackend.save(this, cfg)` → `ConfigRepository.save` → Provider 通知 → 米家进程 `ContentObserver` 重载配置，不需要重启进程；
- 生效观感：图标/卡片大小都在宿主下一次绑定时体现（回米家刷新一次列表），模块自己的清单会立刻更新缩略图。

## 附一百一十八：模拟设备也按「家庭 / 房间」筛（v654）—— 纯 UI，与真实设备同规则

用户要的是「真实设备那套 chip 搬到模拟设备这边」。真实设备面板的两排 chip（v646/v648）数据来自 `realdevs.json` 与 `homes.json`；模拟设备的一切都在本模块自己的配置里，所以这次没有任何注入层改动，全部落在 UI 与配置读取上。

### 一、数据与顺序

| 项 | 来源 | 说明 |
|---|---|---|
| 家庭列表 | `cfg.devices[].homeId`（只算 `enabled`） | 去重；空串 = 未归属，不生成 chip，但与「全部家庭」一起看得到那批设备 |
| 家庭顺序 / 名字 | `DeviceOrder.Layout#homeRank` / `#homeName` | 与「房间视图」组头同一套依据（`homes.json` 里米家自己的顺序） |
| 房间列表 | `Consts.effectiveRoom(roomName)` | 选了家庭就只列该家庭下的房间，没选则跨家庭并集去重 |
| 房间顺序 | `DeviceOrder.Layout#roomRank(homeId, room)` | 同上 |

两排顺序与「房间视图」的分组顺序同源，所以不会出现「chip 排第一、组头排第三」这种打架。

### 二、收起规则

- 「只有一个真家庭」时家庭行整行 `GONE`（此时选家庭没有筛选意义），`simHomeId` 一并清空；
- 房间只剩一个时房间行 `GONE`，`simRoomId` 清空；
- 当前选中的家庭/房间从清单里消失（改房间、删设备）后，下一次 `bindSimScopeChips` 自动退回「全部」再重绘。

### 三、过滤与刷新

`DeviceAdapter.matches` 里把两级筛选放在搜索词之前：

```java
if (!simHomeId.isEmpty() && !simHomeId.equals(home)) return false;
if (!simRoomId.isEmpty() && !simRoomId.equals(Consts.effectiveRoom(d.roomName))) return false;
```

`reloadKey()` 末尾追加 `|simHomeId|simRoomId` —— 这份指纹决定「要不要整表重建」，不带上的话点 chip 只会重画同一批行。切 chip 后额外调一次 `refreshStatus()`，让计数行跟着变。

### 四、与「房间视图」的关系

两者不冲突也不互相替代：房间视图是把列表**分组**（组头 + 组内可拖），两级 chip 是把列表**筛小**。开着房间视图时筛完只剩一个家庭，组头会自动不写家庭名（`homesSeen.size() > 1` 的既有口径）。

## 附一百一十九：图标签名链在体检页没有专属项 —— 静态自查结论（第 77 轮，只记录不改码）

v642 起图标签名是两段接力：`IconDrawHook`（组 `icon-draw`，挂 `SimpleDraweeView#setImageURI`，把自家假 https 换回本地 `content://`）与 v653 的 `RealIconHook`（组 `real-icon`，在 `Device#getIcon/#getLogo` 的 `before` 里交出假 https）。两段都会 `HookReport.ok/fail`，所以米家进程里的「钩子命中」页看得到；缺的是**体检页**这一层。

### 一、体检为什么看不到这两组

体检页里唯一按 group 名取数的地方只有一处：

```java
// HealthCheck.java:754  ——  卡片大小那条（⑧c，v633）
if (row == null || !"card-size".equals(row.optString("group"))) continue;
```

也就是说 `icon-draw` / `real-icon` 只被 ⑧「钩子报告里有没有 FAIL」这条泛判罩着。后果分两种，只有第一种能被发现：

| 情况 | 体检能否发现 | 说明 |
|---|---|---|
| 类名漂移 / 一个重载都没挂上 | 能 | `HookReport.fail` → ⑧ 直接黄/红 |
| 挂上了，但一次都没命中 | 不能 | 命中只进日志（`RealIconHook.sHits` 只用于「前 8 次打日志」），不进 `HookReport`，体检无从判断「映射存了却没生效」 |

这正是 v653 上线后最可能被问到的一句话——「我换了图标怎么没变」。列表侧还有自己的兜底（`RealDeviceAdapter` 缩略图直接读 `IconStore`，不依赖宿主渲染），所以模块清单里会变、米家里不一定变；没有体检项时只能让用户去翻「钩子命中」页。

### 二、顺带复核：`RealIconHook` 读 `did` 这个字段名对不对

`RealIconHook.before` 里用 `HookUtil.readFieldQuiet(dev, "did")` 取 did（不走 `getDid()`，省一次虚调用，也避开 601 上那个 `DECLARED_SYNCHRONIZED`）。风险是字段名纯靠猜，猜错就静默不生效。601 字段表可查证：

- `dexdump classes10.dex` 的 plain dump 里 `com.xiaomi.smarthome.device.Device` 类块从第 1783180 行起；
- 类字段表里 `name : 'did'`（`type : 'Ljava/lang/String;'`）与 `name : 'icon'` 都在，同类还有 `model` / `name` / `comFlag` / `isOnline`；
- ∴ 反射读 `did` 在 601 成立，不需要退回 `getDid()`；623 的 `Device` 同样带 `did` 字段（离线审计八处命中里 `Device` 类形状一致）。

### 三、结论与下轮口径

- 这不是功能缺口，是**可见性缺口**：钩子挂没挂上能看，生效没生效看不出。
- 本轮**只记录、不改代码**（定时任务轮次不出包；且真机回执未到，先别把体检项定型）。
- 若下轮要做，最小改动是加一条体检项：读 `icon-draw` 与 `real-icon` 两个 group 的 ok 行，再叠一句「本轮命中 N 次」（需要让 `RealIconHook` 把 `sHits` 写进 `HookReport`，目前它只在日志里）。


## 附一百二十：设备行行首图标与「筛选过的维度不再重复」（v655）

用户真机回执四条：① v653 的换图标、改卡片大小**都生效**；② 两个列表的行首能否加一张当前设备图；③ 模拟设备行右侧的在线提示没用，去掉；④ 行内第二行的家庭/房间要跟着 chip 筛选走。

### 一、行首图标：三级取值，本地优先

新增 `ui/RowIcon`，两段列表共用一套。取值顺序刻意「先近后远」：

| 级 | 来源 | 何时命中 | 代价 |
|---|---|---|---|
| 1 | `IconStore.load(iconId)` | 用户换过图标（`SimDevice.iconId` / `cfg.realIcons`） | 本地文件解码 |
| 2 | `IconStore.load(model)` | 没换过、但型号在 `assets/icons` 的 1602 张里 | 本地 assets 解码 |
| 3 | `MijiaIcons.iconFor(model)` → `ModelIconLoader` | 前两级都没有 | 一次联网，之后走 `cacheDir/model_icons` 磁盘缓存 |

为什么第 2 级要放在云端前面：内置图标包的命名就是型号（`<model>.webp`，与型号库同源），本地命中率很高，命中就省掉一次网络与 `LruCache` 之外的 IO；云端那张是「与米家首页完全一样」的图，只作兜底。

几个实现约束：

- **解码在后台**（2 线程、`NORM_PRIORITY-1`），结果回主线程前按 `iv.getTag()` 核对自己那一份 key，复用的 View 不会串图。
- **内存 4MB `LruCache`**，键是 `i:<iconId>@px` 或 `m:<model>@px`（带尺寸，避免 40dp 与别处大图互占）。
- **取不到不 GONE 而是 INVISIBLE**：行高与文字起始位置不随「有没有图」跳动；只有 id 与 model 都为空时才 GONE。
- 交给云端兜底这一步在主线程调 `ModelIconLoader.load`，它自己排线程、自己按 tag 核对，与我们这层的 tag 规则兼容（新一帧 bind 会覆盖 tag）。

布局：`item_device.xml` 新增 `device_icon`（40dp、`bg_model_icon` 玻璃砖、4dp 内缩、`fitCenter`），放在行首（勾选框与拖拽把手之前）；`item_real_device.xml` 的 `real_icon` 从「换过才显示」改成同一套样式并恒显示 —— v653 那种「一半行有图一半没图」的对齐问题顺带消掉。

### 二、在线提示：删掉模拟设备行的 `online_badge`

用户判断对：`online` 在模拟设备上只是「注入层认为它在不在线」的推断，真值取决于米家侧；行内真正要看的开关（enabled）就在右边。`item_device.xml` 删视图，`RowHolder.bind` 删对应两行 `setText/setTextColor`。真实设备那段本来就没有这一列。

### 三、第二行自适应：筛到具体值的维度不再重复写

口径来自用户四条，归并成一句：**哪个维度被筛到具体值，哪个维度就从第二行消失。**

| 家庭 chip | 房间 chip | 行内第二行 |
|---|---|---|
| 具体 | 全部 | 型号 · 房间 |
| 具体 | 具体 | 型号 |
| 全部 | 全部 | 型号 · 家庭 X · 房间（旧行为） |
| 全部 | 具体 | 型号 · 家庭 X |

落地：

- 模拟设备：`Labels.meta(ctx, d, showHome, showRoom)`，旧两参版本保留（转调全 true），`RowHolder.bind` 传 `simHomeId.isEmpty()` / `simRoomId.isEmpty()`。
- 真实设备：`RealDeviceAdapter.setScope(homeFiltered, roomFiltered)`，`loadRealDevices` 里在 `submit` 之前按 `realHomeId/realRoomId` 是否为空置位；`metaOf` 里 `!roomFiltered` 才写房间、`!homeFiltered` 才写家庭。

注意这里**只改显示**：chip 的筛选逻辑、`matches`、`reloadKey` 一字未动，所以切 chip 仍然走 `adapter.reload()` 重建；`setScope` 跟着 `loadRealDevices` 每次重算，不会出现「chip 全选但行里少一项」的错位。

### 四、真机回执更新

附一百一十七 的两项（`real-icon` 在 `Device#getIcon/#getLogo` 取值处回答、`card-size` 三处读点走 `cardSizeOverride`）**已由用户真机确认生效**，可以按已结案处理；附一百一十九 记的「体检页看不出图标链是否命中」仍然成立（这次没动体检页）。


## 附一百二十一：真实设备的「本地排序 + 本地重命名」（v656）

用户在 v655 收到了行首图标之后，提出两件事：① 模拟设备行里「排序把手 / 设备图」换位；② 真实设备也加同样的排序把手，顺序要与改后的模拟设备行一致。顺带把上一轮列出的「移动设备（排序）、重命名」补上。

### 一、版式统一

左起固定 `排序把手 → 设备图 → 名称`：

- `item_device.xml`：把 v655 插在 `check` 后面的 `device_icon` 挪到 `drag_handle` 之后，并补 `layout_marginStart`（把手 28dp 宽，不加会贴死）。
- `item_real_device.xml`：新增 `real_drag`，尺寸/字形/颜色与模拟设备那把完全一样（28×48dp、`drag_handle_glyph`、`@color/drag_handle`、`importantForAccessibility=no`）。

### 二、真实设备的本地顺序：`realOrder`

真实设备的排列原本是「`realdevs.json` 里米家写下的先后」，模块无从改也无法预知。v656 让用户自己排，但**只排本模块这一段**：

- 存储：`SimConfig.realOrder`（did 列表，按拖出来的先后）。`toJson` 只在非空时写、`fromJson` 缺键即空表，老配置照常可读。
- 排序：`RealDeviceAdapter.load` 末尾用 `Collections.sort(out, comparing(realRank))`。**稳定排序**是关键 —— 没排过的设备 `realRank` 都是 `Integer.MAX_VALUE`，彼此保持米家原顺序，不会因为「新采到一台」就整表重排。
- 拖拽：`MainActivity` 给 `realList` 挂 `RealReorderCallback`；`SimpleCallback(UP|DOWN, 0)` + `isLongPressDragEnabled=false`，只有按住行首把手才 `startDrag`（与模拟列表同一套手势习惯：点行=菜单、按住把手=拖）。
- 落库：`clearView` 时取 `realAdapter.dids()`（当前可见顺序），交 `mergeRealOrder` 并回全序，再 `UiBackend.save`。

`mergeRealOrder` 为什么不能直接写可见顺序：筛着「主卧」拖三台，可见集只是全量的一小撮；直接落库会把没显示的几百台全丢掉。做法是先按 `realAll`（上次加载的全量）铺一遍，记下可见 did 所占的槽位下标（仍按全序升序），再把这些槽位依次填成用户拖出来的先后。效果是「可见的互相换位、不可见的各就各位」。

### 三、本地重命名：`realNames`

真实设备的名字在米家账号侧，模块没有合法入口改（与图标同一条推理链：真实设备 bean 是米家自己造的，写它等于往宿主内存里塞伪造数据 —— 属已否决方向）。

所以 v656 只做**显示名**：

- 存储 `SimConfig.realNames`（did → 别名），`putRealName(did, "")` 即删除、恢复米家原名。
- 显示：`RealDeviceAdapter.onBindViewHolder` 用 `realName` 非空则覆盖 `r.name`；行菜单标题同步用别名。
- 入口：真实设备行菜单新增「重命名（只改本模块显示）」，有别名时再多一项「恢复米家名称」。
- 弹窗里明写「米家首页、卡片、通知与语音里仍是原名」，避免用户以为改了真机。

### 四、边界与未做

- 排序**只影响**「设备列表 → 真实设备」这一段，不影响米家、不影响 HA 桥接、不影响注入层。
- 重命名的别名**只**用于本模块列表与行菜单标题；详情/日志仍用米家原名，避免排障时对不上号。
- 上一轮列的三项里还剩：**移动设备（改到别的房间）** 需要写真机归属（高风险，必须单独确认）、**真机转发**入口要从编辑页搬到真实设备行（涉及转发开关的语义，等用户点头）。


## 附一百二十二：`mergeRealOrder` 的基底选错 —— 第二次拖拽会撤销第一次（v657）

### 一、怎么暴露的

第 78 轮自查通读了 v656 新增的两百来行（`realOrder`/`realNames`/`RealReorderCallback`/`mergeRealOrder`），在「落库口径」这一支发现一处时序问题，不需要真机就能判定。

### 二、原缺陷

v656 的合并是：

```java
// v656（错）
for (RealDeviceAdapter.Row r : realAll) { ... }   // ← 基底 = 本次加载的原始顺序
// 找出可见 did 在 full 里的槽位，把 visible 依次填进去
```

`realAll` 是 `loadRealDevices()` 时铺下的全量清单，只在这一刻刷新；拖完只写 `cfg.realOrder`、**不重新加载**（以免列表跳动）。于是：

1. 在「全部家庭 / 全部房间」把 A、B 对调 → 落库 `realOrder = …B…A…`，`realAll` 仍是 `…A…B…`；
2. 筛到「主卧」，拖 C、D → `mergeRealOrder` 拿 `realAll`（`…A…B…`）当基底，只是把 C、D 的槽位换成新先后；
3. 结果 A、B 又按加载时顺序写回 ⇒ **第 1 步被静默撤销**，用户会以为「拖完过一会儿又变回去了」。

因为落库成功、界面也没提示，这个 bug 只在「同一会话里换过筛选再拖」时出现，属于最难被相信的那类「我拖过啊」。

### 三、修法

基底换成**当前已有的全序**：

```java
// v657
List<String> present = realAll 里仍存在的 did（去重保序）;
List<String> full = cfg.realOrder 中 present 里的那些（去重保序）;
for (String did : present) if (!full.contains(did)) full.add(did);   // 没排过的新 did 补末尾
// 之后照旧：slots = full 里属于 visible 的下标（升序），逐槽填 visible
```

三个性质值得记下来：

- **不会丢新设备**：`realOrder` 里没有、`realAll` 里有的 did，按原始顺序补到末尾，不会因为「没排过」被吞掉。
- **不会留死 did**：`realOrder` 里已被米家删掉的 did 在这一步被滤掉（只保留 `present`）。
- **仍与筛选无关**：可见集只决定「哪几个槽位被改写」，不可见的设备彼此相对位置不变。

### 四、下一轮口径

- 这个修法只在 `MainActivity` 内部，没动 `SimConfig`、没动适配器、没动注入层；v657 只跑 `assembleDebug` 与单测校验，按定时轮红线不出包。
- 剩下两项仍等用户点头：真实设备「改到别的房间」（要写真机归属）与「真机转发入口搬到真实设备行」。


## 附一百二十三：真实设备页三件事的证据链（v658）

### 一、按键为什么是「一台设备」

问题来自用户回执：一个四开开关的四个按键（主卧吊灯 / 主卧全关 / 浪漫模式…）在模块列表里各占一行，
型号还都一样。静态上一查就清楚：

`classes10.dex` 里 `Lcom/xiaomi/smarthome/device/Device;`（plain dump 第 1783179 行起）实例字段 59 个，其中：

```
parentId, parentModel, comFlag, meshId, pid, sn, ownerId, ...
```

方法表 160 个里带：

```
isSubDevice()Z
getParentId()Ljava/lang/String;
getParentModel()Ljava/lang/String;
getKeyId() / getNewKeyId() / setKeyId() / setNewKeyId()
```

也就是说**米家自己就把按键当独立设备对象**（独立 did、带 parentId），房间的 `dids` 名单里自然也带着它们。
模块这边只是「如实摊开」，所以以前会出现同一台开关四五行的观感 —— 不是采集出错，是没做折叠。

v658 的判定顺序：`parentId` 字段 → `getParentId()` → `isSubDevice()` 兜底；
只要 `parentId` 非空就算子设备（宿主某些 bean 上 `isSubDevice()` 恒 false，靠字段更稳）。

### 二、挪房间用哪个接口

在 601 的索引里按语义搜，命中三条候选：

| 类 | 方法 | 用途 |
|---|---|---|
| `com.xiaomi.smarthome.device.api.XmPluginHostApi` | `moveDevicesToRoom(String, List, Callback)` | **给第三方插件的公开 API**，正是我们要的 |
| `com.xiaomi.smarthome.framework.plugin.mpk.PluginHostApiImpl` | 同上 | 上面的实现类（classes11.dex） |
| `com.xiaomi.mico.setting.mijia.MijiaCacheManager` | `setDeviceRoom(String,String,String)` | 小爱音箱侧的缓存管理，不是设备归属 |

再核 `XmPluginHostApi` 的字节码（plain dump 2001205 起，块长 3791 行）：

```
instance() : LXmPluginHostApi;                                  PUBLIC STATIC，有 code
moveDevicesToRoom(String, List, Callback) : void                PUBLIC，有 code（非 abstract）
```

`Callback` 只有两个方法：`onSuccess(Ljava/lang/Object;)V`、`onFailure(ILjava/lang/String;)V`。
所以做法是 `Proxy.newProxyInstance` 造一个回调、`CountDownLatch` 最多等 4s，把
「成功 / 宿主原文错误 / 超时」三种结局原样回给界面 —— 不猜、不吞。

**跨家庭不做**：这条接口只收一个 `roomId`，房间挂在家庭下，把设备搬到另一个家庭在米家里是
「重新绑定 / 重新分享」，没有给插件的入口。模块里如实提示「只能在同一个家庭内换房间」，
比做一个看起来成功的假动作好。

### 三、「恢复原图后筛选消失」的真因

用户回执：「更改真实设备图标后，选择恢复原图，真实设备界面的家庭房间筛选功能消失了」。

顺着 `applyRealIcon` 的路径走：`putRealIcon → UiBackend.save → loadRealDevices() → parseRealHomes()`。
`parseRealHomes` 以前是**先 clear 六张表再读**：

```java
realHomeOrder.clear(); realHomeNames.clear(); ... // 先清
String json = ConfigChannel.readHomes(this);
if (json == null || json.isEmpty()) return;      // 读不到 → 就停在「全清空」这个状态
```

而 `readHomes` 走 `cachedList`，`cachedList` 在 loader 返回 null 时**既不写缓存也不回退**。
于是只要那一次 `readHomes` 落空（米家进程被冻结、Provider 800ms 超时、`homes.json` 正被重写），
家庭表就空了 → `bindRealHomeChips` 的 `realHomeOrder.size() <= 1` 成立 → 整排 GONE、房间排也没有。
点上「恢复原图」只是恰好把 `loadRealDevices()` 又跑了一遍，撞上了这个窗口。

两处一起改：

1. `ConfigChannel.cachedList`：loader 返回 null 时回退上一次成功读到的那份（不看 TTL）；
   真要写成空表仍走 `writeHomes → invalidateList`，缓存被删，不会把旧值复活。
2. `parseRealHomes`：改为解析到临时结构，一份家庭都没解析出来就**保留上一次结果**，不再先 clear 再读。

这条修法对三份清单（homes / rooms / realdevs）同时生效 —— 三份都是「米家写、模块读」，
都怕同一类抖动。


## 附一百二十四：家庭/房间筛选整排消失的真因（v659）

### 一、现象

用户装完 v658 打开真实设备页：`105 台真实设备`、设备照常列出，但**家庭与房间两排 chip 整块不见了**，也没有任何说明。

### 二、链路

两排 chip 只有一个数据源：`parseRealHomes()` 读 `homes.json`。

```
homes.json  →  realHomeOrder / realHomeNames / realRoomsByHome / realRoomByDid
            →  bindRealHomeChips()：realHomeOrder.size() <= 1 就整排 GONE
            →  bindRealRoomChips()：rooms 为空就 GONE
```

而 `homes.json` 不是常驻文件，是**米家进程在归属扫描过程中写出来的**：

- 采集/归属侧：`HomeScope.homeIdOfDevice`、`HomeAutoScanHook`（切家庭、扫全部家庭 did 名单）
- 落盘侧：`ConfigProvider.CALL_PUT_HOMES` → `write(FILE_HOMES)`

装模块必须重启米家（宿主进程要重新加载 LSPosed 模块），重启到扫描跑完之间 `homes.json` 还没有内容。这段时间里
`parseRealHomes` 只能拿到 null，`realHomeOrder` 保持空，两排 chip 就都 GONE 了。

### 三、为什么以前没这么明显

`realEmpty` 那句「回米家刷一次房间」只在**筛选后为空**时显示（`shown.isEmpty()`），而不带筛选时清单照常有 105 台，
`realEmpty` 是 GONE 的。于是「没采到归属」这件事在界面上完全不可见 —— 只有两排 chip 悄悄消失，用户只会说「筛选没了」。

同时也解释了行内第二行为什么从 `… · 1101` 退化成只剩型号：`metaOf` 里的家庭名要走 `realHomeNames`，
那份表空了就查不到名字，宁可不写也不写一串 id。

### 四、v659 的两层兜底

1. **反推一层**：`buildScopeFromDevices(rows)` 在 `realHomeOrder` 为空时，用设备清单自带的 `homeId`/`roomId`
   造出家庭与房间（顺序按清单出现顺序，名字先用 id），同时把 `realRoomNames` / `realHomeOfRoom` /
   `realRoomByDid` 一起填上 —— 只要设备带归属，筛选就能用。
2. **说清原因**：`realHomeOrder` 为空且 `realWithScope == 0`（连一台带归属的都没有）时，计数行追加
   `hint_real_scope_missing`，直接告诉用户「重启米家后进一次设备列表再回来」。

`parseRealHomes` 真读到清单时整体覆盖这一层，兜底值不会残留。

### 五、留给下一轮的判断

- 这套兜底的前提是 `realdevs.json` 里还留着 `homeId`/`roomId`。若连它也被重采成空（扫描前 `captureRealDevices` 已经跑过一轮），
  两排 chip 仍然没有 —— 那时只能靠提示，不能靠反推。
- 更彻底的办法是让模块自己主动触发一次归属扫描（`HomeAutoScanHook` 已有入口），但那是往米家进程里推动作，属于要单独确认的改动。

## 附一百二十五：`realCardSize` 的 -1 漏进读侧（v660）

### 一、现象

用户装模块后报「米家里调不动卡片大小」：长按卡片点「設為大卡片 / 設為小卡片」，回来还是原样。

### 二、真因：两套「没设过」的哨兵对不上

| 位置 | 没设过的表示 |
|---|---|
| `SimConfig.realCardSize(String)`（v653） | 返回 `-1`，注释写明「= 跟随米家」 |
| `CardSizeHook.cardSizeOverride(Object)`（v632） | `NO_OVERRIDE = Integer.MIN_VALUE` |

`cardSizeOverride` 对真实设备是**直接返回** `cfg.realCardSize(did)`：

```java
if (Consts.isSimulatedDid(did)) return NO_OVERRIDE;
return cfg.realCardSize(did);          // ← 没设过时返回 -1
```

三个挂点全部照单全收：

- `GET_CARD_SIZE`（`Device.getCardSize()` after）只挡 `size == NO_OVERRIDE`，
  `-1` 直接 `param.setResult(-1)` —— 宿主拿到的档位既不是 0（中）也不是 1/2；
- `RESOLVE`（`CardScale$Companion.OooO00o(Integer,Device,Z) → CardScale`）走 `scaleFor(-1)`，
  落到末尾的 Middle 分支，所有真机都被判成中卡片；
- `MODEL`（`UIModel$DeviceModel.<init>` 后写 `scale` 字段）同理。

于是米家自己的写侧（`CardScaleApi` → 云端成功 → 改 `comFlag` bit6/bit11）即使生效，
读侧也会被模块压回 `-1`/Middle，用户看到的就是「怎么调都不变」。

### 三、修法

```java
int real = cfg.realCardSize(did);
return real < 0 ? NO_OVERRIDE : real;
```

哨兵只在 `cardSizeOverride` 这一处转换：模拟设备走 `SimDevice.cardSize`（0 就是合法档位，
不能当空值），真实设备缺键才返回 `NO_OVERRIDE`，其余一律放行给宿主。

### 四、为什么自检没抓到

`check_version_consistency` / `check_hooks_index` / `check_control_height` 都不看语义；
`mijia_offline_audit` / `mijia_online_readers` 只看宿主字节码里的读点，不看模块侧返回值。
这类「两个常量代表同一件事却没对齐」只能靠读模块代码 —— 第 79 轮自查正卡在这一步时被用户回执点出来。

## 附一百二十六：多实体设备只占一行 + 图标联动（v660）

### 一、为什么米家里按键各占一行，模块里要收成一台

601 的 `Device` 自带 `parentId`/`isSubDevice()`（附一百二十三），多键开关的按键、情景面板的
情景开关都是**独立 did 的虚拟设备**，所以 `realdevs.json` 里它们与主设备平铺。用户要的是
「列表只见一台，点进去逐键维护」，于是：

- `loadRealDevices` 折叠时把子行按父 did 收进 `MainActivity.realSubsByParent`；
- 主设备行菜单第一项 `action_manage_entities`「按键/情景开关（共 N 个）」→ `showEntityPanel`；
- `showEntityActions` 只给四项：换图标 / 恢复原图 / 重命名 / 恢复名称 ——
  **卡片大小刻意不出现**，它属于整台设备（写 `realCardSizes[父 did]`），按键不是卡片单位。

### 二、「改多实体设备图标不生效」的真因

`RealIconHook` 挂的是 `Device#getIcon()`/`#getLogo()`，**按 did 回答**。用户在主设备行换图时
只写了父 did，而米家列表里那些按键行各自用自己的 did 取图 —— 所以米家侧按键行当然不变，
看起来就是「不生效」。

修法（`MainActivity.applyRealIcon`）：给主设备换图时，遍历 `realSubsByParent[父 did]`，
把 `cfg.realIcon(subDid)` 仍为空的按键一起写上同一图标：

- 逐个设过图的按键不动（尊重用户单独的选择）；
- 恢复原图只清主设备，不连带清子设备（避免把逐键设置误删）；
- 文案区分：联动到 N 个按键时用 `msg_real_icon_saved_with_subs`。

### 三、命中可观测性（`HookReport.once`）

`real-icon` / `icon-draw` 两组原来只有「挂载结果」，挂上了却没命中时体检页仍是绿的。
v660 补：

- `HookReport.once(group, target, detail)`：同 group+target 只记一条，target 带 `#hit` 后缀；
- `RealIconHook` 首次真覆盖、`IconDrawHook` 首次把假域名换成本地图，各上报一条并 `publish`；
- 体检页 ⑧d「真实设备换图标 N 台」（`HealthCheck.iconHookLine`）按「挂没挂 → 有没有真命中」
  两段说：没命中就提示「宿主没来取这些设备的图」，而不是让人对着绿字猜。

注意：这两条 `#hit` 只在 `realIcons` 非空时才有意义；夹具/无配置时体检不显示 ⑧d。

## 附一百二十七：三件「改了还是不行」的真因（v661）

用户回执三条：卡片大小仍调不动、多实体设备仍每台一行、移动到房间弹窗只有「取消」。
三件各有一个根因，而且都不是上一版改的那一层 —— 记下来，免得下次再从同一个方向重推。

### 一、卡片大小：v660 只修了哨兵，没修「谁说了算」

v660 把 `realCardSize` 的 `-1` 转成 `NO_OVERRIDE`，只解决「从没设过」的情形。
真机上依旧调不动，是因为 v653 允许给**真实设备**存一份本地档位，读侧一压就把米家的写盖掉：

```
米家长按 → CardScaleApi → 云端 /v2/home/card_scale_set 成功 → 写 Device.comFlag(bit6/bit11)
模块读侧 → Device.getCardSize() 返回 cfg.realCardSize(did)   ← 米家的写在这层被无视
```

米家的值是真的、也真写进了 `comFlag`，但界面读的是模块存的那份，所以「怎么调都不变」。
用户的优先级说得很直接：**米家的修改动作大于模块的设定**。所以这一版：

| 设备 | 口径 |
|---|---|
| 真实设备 | 完全不管。`cardSizeOverride` 对非模拟 did 直接 `NO_OVERRIDE`；`realCardSizes` 旧值失效（不删库，回滚还能看见）；行菜单撤掉「卡片大小」 |
| 模拟设备 | 继续接管（假 did 米家永远设不成），但加 `hostVerdict(Device)`：`comFlag` 的 bit6 = 大、bit11 = 小，**任一位被置起就说明宿主已表态**，`GET_CARD_SIZE` 与 `RESOLVE` 都让路 |

`hostVerdict` 返回 `NO_OVERRIDE` 的语义要留意：**两位都清 = 中卡片 = 默认**，不算「宿主表态」——
所以「米家把它调回中卡」这一动作仍然会被模块的旧档位压住。真实设备整条不覆盖之后
这个缺口只影响模拟设备，而模拟设备的 `comFlag` 本来就只能由模块写，不会自己变成中卡位。

### 二、移动到房间：`setMessage` + `setItems` 第三次咬人

`Ui.list(act, title, msg, items, onClick)` 原来是 `setMessage(msg)` 与 `setItems(items)` 同时设。
v633 在导出弹窗上已经踩过一次（当时的结论写在 `redactChoice` 的注释里：**部分机型只渲染说明、
列表项整块消失，只剩一个取消**），那次是改成两个按钮绕开的 —— 只绕开了那一个调用点，
共用的 `Ui.list` 没动。v658 的「移动到房间」正好走这个重载，于是用户看到的就是
「说明 + 取消」，一个房间都选不到。

这一版改在 `Ui.list` 里，一次修好全部调用点：说明不再进 `setMessage`，而是并成
`setAdapter` 的第 0 行（`HeaderListAdapter`：次要色、13sp、`isEnabled(0) = false`），
点表头不关窗，回调里 `which - 1` 还原成真实下标。`setItems` 那条路（msg 为空）保持原样。

### 三、多实体设备：不是折叠逻辑错，是数据里根本没有 `parentId`

v658 的折叠、v660 的逐键面板都依赖 `realdevs.json` 里的 `parentId`/`isSub`。
这两个字段由 `DeviceListHook.captureRealDevices` 采集，而那条链的第一行是：

```java
if (!bindingEnabled()) return;      // 真设备转发开关，默认关
```

`bindingEnabled()` 是**转发业务**的开关（v353 为治卡顿加的）。用户不开转发时，
清单永远停在第一次采到的那份老数据上 —— v658 才加的列自然永远补不进去，
界面于是照旧「按键各占一行」，而且计数行连「收起 N 个按键」都不会出现。
采集是只读旁路，跟转发业务无关，所以这一版给它开一个受控的口子：

- `DeviceListHook.forceCaptureOnce()` 置 `sForceCapture`，`captureRealDevices` 的门控改成
  `if (!bindingEnabled() && !sForceCapture) return;`，真正开跑时把标记清掉 —— **只放行一轮**，
  不会把 v353 的「常开就卡」问题带回来；
- 桥接层新增 `op=pingRealList`（`CmdExecutor.exec` 里最早分流，不需要 did / key）；
- 界面每次铺真实设备清单时 ping 一次（15 秒节流），回执 ok 后 1.2 秒再刷一次，让新字段当场显出来。

兜底第二手：`MainActivity.parentOfDid(did, present)` —— 米家给按键造的 did 常是
「父 did + `.序号`」（`12345678.2`）。父 did **必须出现在当前清单里**才认，所以普通带点的
设备 did 不会被误判；认到之后写回 `r.parentId` 并置 `r.sub`，折叠与逐键面板照常工作。

### 四、这一版没能确定的部分

- 宿主那个 `Device` bean 到底有没有 `parentId`：采集侧读字段→读 `getParentId()`→读 `isSubDevice()`
  三级都试过，但只在真机能看到结果。补采之后如果按键仍未折叠，说明三级都为空，
  届时只能靠 did 形状那一条（或让用户手动指定），不要再往字节码里找。
- 米家的改名：`XmPluginHostApi` 没有对外暴露改名入口，模块只能改自己的显示名
  （`realNames`）。这一条不是 bug，是宿主不给。

## 附一百二十八：带说明的弹窗，表头样式会被回收给选项（v662）

### 一、v661 的写法为什么不够

v661 把「说明 + 选项」改成一条 `ArrayAdapter`，只在 `getView` 里给第 0 项改样式：

```java
if (position == 0) {
    tv.setTextColor(DIM_COLOR);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
    int pad = dp(ctx, 20);
    tv.setPadding(pad, pad, pad, dp(ctx, 8));
}
```

`ListView` 的回收池是**按 view type** 分的，不覆写时全列表只有一个 type，于是：

1. 表头滚出可见区 → 这个 `TextView` 进池；
2. 后面的某个选项行滚进来 → 直接拿这个还带着 13sp 灰字与 20dp 内边距的视图；
3. `getView` 对非 0 位置什么都不做，脏样式就留在了选项上。

弹窗一屏放得下时（「移动到房间」通常只有 4–6 个房间）表头根本不会被回收，所以真机上
看着是对的 —— 这类 bug 只在设备/房间多的账号里出现，靠「我这台没事」验证不出来。

### 二、修法：让两种行各用各的回收池

```java
@Override public int getViewTypeCount()  { return 2; }
@Override public int getItemViewType(int p) { return p == 0 ? 0 : 1; }
```

`ArrayAdapter` 支持这两个覆写，`ListView` 据此建两个回收池，表头永远只会被表头复用。
比「在 else 分支里把 padding / 颜色 / 字号显式还原」稳：后者要记住每一处默认值
（`simple_list_item_1` 的 padding 来自布局、颜色来自主题、字号来自 style），
任何一处漏还原就又是同一个症状。

### 三、可推广的判定

凡是**同一个 adapter 里给某一行单独改外观**（表头、分组标题、「查看更多」脚注），
都要同时覆写 `getViewTypeCount` / `getItemViewType`。
只改 `getView` 的写法在短列表里永远是绿的，属于「静态能判、真机难复现」的一类 ——
以后看到 `position == 0` 分支就该顺手查一眼这两个方法在不在。

## 附一百二十九：卡片大小「两边都能设」、移动房间 no-ack、按键手动归属（v663）

### 一、卡片大小：v661 的「整条让路」是过头了

用户这次把口径说全了：**模块要能改，米家的修改动作也要生效，且米家改完模块跟着变**。
v661 为了止住「模块设定压住米家动作」，把真实设备整条交回米家（`cardSizeOverride` 直接
`NO_OVERRIDE`），代价是模块再也改不了真机档位 —— 一半需求被砍掉。

v663 的做法是「双向同步」，冲突在写侧消掉，而不是在读侧让路：

| 时机 | 动作 |
|---|---|
| 模块设档位 | 写 `realCardSizes[did]`，读侧（`Device.getCardSize` / `CardScale$Companion` / `UIModel$DeviceModel.scale`）照旧覆盖 |
| 米家设档位（`CardScaleApi` 写入口被 `WRITE` 钩到） | 把**同一个值**写进 `realCardSizes[did]` —— 之后读侧给出的就是米家刚设的那档 |
| 读档位时发现 `Device.comFlag` 与本地不一致 | 以 `comFlag` 为准（`adoptHostSize`），异步回写本地；这条是给「写没被钩到」兜底的 |

`comFlag` 的位语义是 601 字节码实测的（bit6 大 / bit11 小 / 两位都清 = 中），所以只要米家
设过大或小，读侧一眼就能看出「宿主已经表过态」，不可能再把旧值顶回去；设成中卡片那段靠
`WRITE` 落库，两条加起来覆盖三档。

### 二、移动房间 no-ack：两层原因，第二层才是真因

1. **显示层把原因吞了。** `ConfigChannel.controlWait` 返回的是信封
   `{"seq","accepted","matched","ok","ack":{...}}`，真正的 `error` 在**嵌套的 `ack`** 里。
   v661 在 UI 里读 `envelope.optString("error")`，永远是空串，于是任何失败都被统一成
   `no-ack` —— 米家明明回了 `no such room` / `plugin service not connected`，用户也看不到。
2. **执行层占着宿主的观察者线程。** `CmdExecutor.once()` 跑在 ContentObserver 的回调线程上，
   而 `RoomMover` 要在里面等宿主回调最多 4 秒，且全程持着 `LOCK`。v663 把 `moveRoom`
   整体挪到工作线程（`runMoveRoom` 自己写回执），等待期间不再堵住其它命令。

顺带补了**第二条通道**。601 字节码（classes11.dex）把插件 API 的调用链读通了：

```
PluginHostApiImpl.moveDevicesToRoom(roomId, dids, cb)     ← 只是转发给 plugin service 进程
  └─ IPluginRequest.moveDevicesToRoom → PluginService$1.moveDevicesToRoom
       roomId 空 → "roomId is empty"
       i37.OooOOOO(roomId) → null → "no such room"
       Room.getParentid() 查 Home → null → "no such home"
       OooOo00.o0000oo().o0ooOO0(Room, dids, Collections.emptyList(), q07)   ← 真正搬运
```

`q07` 只有两个方法：`onSuccess()` 与 `OooO00o(int, ek5)`。最后那一步在**米家主进程**里
也能直接调（homeroom 单例与房间缓存主进程就有，首页房间 chip 就是它给的），所以插件通道
失败时按同样的顺序反射调一次。两版形状不同，按形状各走一条：

| 版本 | 单例 | 取 Room | 搬运 |
|---|---|---|---|
| 601（11.11.x） | `homeroom.OooOo00.o0000oo()` | 字段 `OooOoOO`（`i37`）的 `(String)→Room` 方法 | `(Room, List, List, iface) → void` |
| 623（11.10.x） | `homeroom.HomeManager.o000OO00()` | `(String)→Room` 方法 | `(Home, Room, List, iface) → void` |

623 这一版 `homeroom/OooOo00` 根本不存在（`grep -ac` 82 个 dex 全零），改叫 `HomeManager`；
它的回调接口 `_m_j/eyb$o00Ooo` 与 601 的 `q07` 形状一致。两条路都用动态代理接回调，
失败原因两边一起回给界面（`插件: …；直连: …`）。

### 三、按键折叠：第三条兜底变成「手动指定」

附一百二十七 第四节留的判定是「`parentId` / `getParentId()` / `isSubDevice()` 三级都空、
did 也不带 `.序号` 时，只能靠用户手动指定」。v663 就补这一条：

- 存储：`config.json#realParents`（子 did → 父 did）；
- 读取优先级：宿主 `parentId` → **手动指定** → did 形状（`parentOfDid`）——手动排在形状前面，
  因为形状那层是猜的，用户点的不是；
- 入口：真实设备行菜单「归到父设备…／取消归属」，候选清单里剔掉自己和自己的子设备（避免两层互指）。

### 四、撤掉真实设备重命名

`realNames` 仍留在配置里（旧数据不删），但**不再被任何显示路径读**：列表、逐键面板、
弹窗标题一律用米家原名。理由是用户的原话 —— 米家那边的名字改不了，只在模块里改个名
对不上米家任何一处显示，留着反而让人以为改成功了。

## 附一百三十：623 的 `(String)→Room` 有三个同形状，只有一个是按房间 id 的（v664）

### 一、v663 的挑法：按「第一个同形状」，等于抽签

v663 的直连通道在 `RoomMover.moveDirect623` 里这么取房间：

```java
for (Method m : mgrCls.getMethods()) {
    if (m.getParameterTypes().length != 1) continue;
    if (!String.class.equals(m.getParameterTypes()[0])) continue;
    Class<?> rt = m.getReturnType();
    if (rt == null || !ROOM.equals(rt.getName())) continue;
    findRoom = m;  break;          // ← 第一个 (String)→Room 就认
}
Object room = findRoom.invoke(mgr, roomId.trim());
if (room == null) return "no such room（缓存里查不到）";
```

`Class.getMethods()` 的顺序**不保证**（javac 按源码顺序、dex 按方法表顺序，
JVM 规范都没承诺）。于是「挑到哪个」完全看宿主的编译结果。

### 二、623 上到底有几个：三个，且只有一个是按 id

`classes25.dex` 里 `com.xiaomi.smarthome.homeroom.HomeManager` 声明了三个
PUBLIC、同形状 `(Ljava/lang/String;)Lcom/xiaomi/smarthome/homeroom/model/Room;`：

| 方法 | access | 实际做的事 | 比的是什么 |
|---|---|---|---|
| `o000OOO` | 0x0001 PUBLIC | `this.o0OOoO00.Oooo0oo(arg)` | `Room.getId()` |
| `OoooOo0` | 0x0001 PUBLIC | `this.o0OOoO00.OooOo0o(arg)` | `Room.getName()` |
| `OoooOoO` | 0x0001 PUBLIC | `this.o0OOoO00.o0OOO0o(arg)` | `Room.getName()` |

证据（`dexdump -d classes25.dex`，行号为反汇编文本行）：

- `0fcf7c`（`HomeManager.OoooOo0`）：`iget-object v0, v1, HomeManager.o0OOoO00`
  → `invoke-virtual {v0, v2}, L_m_j/eyb;.OooOo0o:(Ljava/lang/String;)Room`
- `0fcfa0`（`HomeManager.OoooOoO`）：同字段 → `HomeManager$OooOOOO.o0OOO0o(String)Room`
- `0fcfe0`（`HomeManager.o000OOO`）：同字段 → `L_m_j/eyb;.Oooo0oo(String)Room`
- `0c2204`（`_m_j/eyb.OooOo0o`）：`Room.getName()` + `TextUtils.equals(参数, 名字)`
- `0fbaba`（`HomeManager$OooOOOO.o0OOO0o`）：遍历 `Home.getRoomList()`，
  同样 `Room.getName()` + `TextUtils.equals(参数, 名字)`
- `0c2400`（`_m_j/eyb.Oooo0oo`）：遍历 `_m_j/eyb.OooO0o0`（Map）的 values，
  `Room.getId()` + `TextUtils.equals(参数, id)` ← **这才是按 id 的那个**

对照 601 侧（`classes11.dex`）：`_m_j/i37.OooOOOO(String)` 在 `291488` 调的
是 `Room.getId()`，所以 601 那条直连一直是对的 —— 这也解释了为什么这个坑
只在 623 上出现。

### 三、结论：房间 id 传进按名字的方法，恒为 null

`homes.json` / 房间 chip 用的是房间 **id**。v663 若挑到 `OoooOo0` 或
`OoooOoO`，`TextUtils.equals(roomId, 房间名)` 永远 false → 返回 null →
直连恒报「no such room（缓存里查不到）」，而且**叠加在插件通道失败之后**，
用户看到的就是「两条都不成」。

### 四、v664 的改法：调用后回验，不信顺序、不信名字

- `roomById(owner, roomId)`：遍历所有 `(String)→Room`，**调完拿返回值的
  `Room.getId()` 与 roomId 比对**，对上了才采用；对不上就继续下一个。
  这样 `o000OOO` 自然胜出，601 的 `OooOOOO` 也照样能用，不需要写死混淆名。
- `roomInHome(home, roomId)`：还找不到就遍历当前家庭的
  `Home.getRoomList()`，按 `Room.getId()` 找 —— 完全不依赖「有没有一个按 id
  取房间的方法」，跨版本最稳。
- `currentHome(mgr)`：0 参、返回类型以 `model.Home` 结尾的方法（623 是
  `OooO0OO()`）；`homeOfRoom(mgr, room)`：`Room.getParentid()` →
  `(String)→Home`，并用 `Home.getId()` 回验，取不到再退回当前家庭。
- 601 侧同一套：`roomById(repo, …)` 再 `roomById(mgr, …)` 兜底。

失败提示也随之变准：`不存在的房间` 与 `拿不到家庭对象`、`找不到 OoooO 形状的
搬运方法` 分开报，不再一律「缓存里查不到」。

### 五、可推广的判定（同类）

凡是「按形状扫方法」的反射，只要**返回对象带 id/主键**，都应该**调用后回验**，
而不是「形状对上就认」。`HomeManager` 这个例子说明：同一版本里可以同时存在
多个签名完全一致、语义相反（按 id / 按名字）的方法，`getMethods()` 的顺序
又没有任何规范保证 —— 形状扫描 + 回验，才是不随宿主更新翻车的写法。

### 六、这一版没能确定的部分

- 真正发出「移动到房间」网络请求后，宿主回调是走 `onSuccess()` 还是
  `OooO00o(int, X)` 的 0 参数重载（`eyb$o00Ooo` 的方法表在 623 上是
  `OooO00o()` 无参 + `OooO00o(int, ek5)` 失败两条，`Reply` 的兜底把无参
  非 success 当成功）。仍需真机回执确认，静态不再重推。
- `HomeManager.OoooO(Home, Room, List, cb)` 的 `List` 到底是 `List<String> did`
  还是 `List<Device>`：参数擦除后只剩 `List`，只能等真机回执（若报类型错，
  再按 `Oooooo(Room, List, List, cb)` 或 `OoooO00(String, List, String, cb)`
  换路）。

## 附一百三十一：「移动到房间」失败的真因是 `op` 大小写，不是米家收不到命令（v665）

### 现象与误导

v663 交付后用户回执：「移动还是失败」。界面 Toast 是 `err_move_no_ack`
（「米家没回执：命令没被米家进程收走（进程没运行 / 模块没加载 / 被系统冻结）」），
按这条文案排查会一路往「宿主进程没起来 / 模块没加载 / 被冻结」走 —— 本轮实测证明
那三个方向和 bug 无关：命令压根没被写进 `cmd.json`。

### 一条链上的三处死分支

三处都是同一个写法错误：**先把 `op` 归一成小写，再拿驼峰字面量去比**。

| 位置 | 归一 | 比较（改前） | 结果 |
|---|---|---|---|
| `ConfigProvider.control()` | `o.optString("op","set").trim().toLowerCase(Locale.ROOT)` | `if ("moveRoom".equals(op))` | 恒 false |
| `CmdExecutor.once()` | 同样 `toLowerCase` | 第 126 行 `if ("moveRoom".equals(op))` 分流工作线程 | 恒 false |
| `CmdExecutor.exec()` | 同上 | 第 178 行兜底 `if ("moveRoom".equals(op))` | 恒 false |
| `CmdExecutor.exec()` | 同上 | `if ("pingRealList".equals(op))` | 恒 false |

`moveRoom` 在 Provider 里没进专属分支，就落到后面按「普通控制命令」的校验：
`did` 为空（搬房间只带 `roomId` + `dids`）→ `return cmdErr(r,"no-did")`，
返回体 `{accepted:false,error:"no-did"}` **没有 seq**。界面 `moveRealDeviceTo` 的写法是
`long seq = ...optLong("seq",0)`、`wait = seq > 0 ? controlWait(...) : null`，
于是 `wait == null` → 直接取 `err_move_no_ack`。整条链上没有任何一步在看真因，
v663 加的「读嵌套 ack」也就永远读不到东西。

`pingRealList` 更彻底：它连 did 都没有，在 Provider 里同样撞 `no-did`，
所以 v661 声称的「打开真实设备页就请宿主补采一次」从来没有发生过 ——
这解释了为什么 `realdevs.json` 里的 `parentId`/`isSub` 长期为空、按键一直每台一行。

### 第三个坑：`optBoolean("ok")`

`MainActivity.pingRealListCapture` 判成功用的是 `optBoolean("ok")`，
而 `ConfigProvider.control()` 的返回体从来只有 `{accepted, seq[, error]}`。
即便 `ping` 通道修好，这一步也会把成功判成失败、跳过「采完刷一次列表」。
v665 改成 `accepted || seq > 0`。

### 改法与可推广判定

1. 三处一律比小写（`moveroom` / `pingreallist`），并在 `ConfigProvider.control()` 里
   把这两类「系统命令」提到 `did`/`key` 校验**之前**，写 `cmd.json` + `notify` +
   `maybeLaunchHome` 再回 `seq`。
2. 界面新增 `err_move_rejected`（「命令没写进队列（%1$s）」）：Provider 当场拒收时把它的
   `error` 原样带出。以后同类问题第一眼就能看到 `no-did` / `write-failed`，
   不用再从 no-ack 反推。
3. 判定口径（可推广）：**任何 `toLowerCase` 之后参与 equals 的字面量必须也是小写**。
   本轮之后 `grep -n 'toLowerCase' ` 附近若再出现驼峰字面量，直接按 bug 处理。

### 归到父设备的「自动合并」与「撤回」

用户要求两件事：合并要和米家一致（自动），且手动归并后能撤。v665 之后：

- **自动**：`pingRealList` 复活 → 宿主 `parentId` 能补进 `realdevs.json`，折叠的第一条
  来源（宿主 parentId）终于有数据；原来的两条兜底（`realParents` 手动、`parentOfDid`
  的「父 did + .序号」形状）不变。
- **撤回**：新增 `SimConfig.realSplit`（did 集合，写 `config.json`）。
  只清 `realParents` 挡不住宿主 parentId 与 did 形状这两条自动来源 ——
  拆开的下一次刷新又被吸回父设备行，用户感受到的就是「撤回无效」。
  所以拆开 = 记一笔 `realSplit`，折叠时三条来源一起让路；
  重新「归到父设备」时清掉这一笔。
- **入口位置**：按键一旦被折叠，它那一行在列表里就不存在了，行菜单的「取消归属」摸不到。
  所以撤回入口必须放进逐键面板（长按父设备行 → 管理 N 个按键 → 选按键 →
  「拆成独立一行（不参与自动合并）」）；「取消归属」也同时写 `realSplit`。

## 附一百三十二：搬房间的命令没错，错在它被 `:plugin0` 消费了（v667）

### 回执长什么样

v665 装机后用户的 Toast 变成了「移动失败：插件: no-host-api；直连: no such room（缓…」。
这两个错误码分别出自 `RoomMover`：
- `no-host-api` —— `XmPluginHostApi.instance()` 返回 null（`moveViaPlugin`）；
- `no such room` —— `roomById()` + `roomInHome()` 都查不到那个 roomId（`moveDirect*`）。

两条通道用的是**完全不同**的机制，却同时说「我不认识这东西」，说明不是房间 id 传错，
而是这两样东西在当前进程里根本没有。

### 判据：执行进程

`homeroom` 的房间缓存（`OooOo00.o0000oo()` / `HomeManager`）、
`XmPluginHostApi.instance()` 的单例，都活在 `com.xiaomi.smarthome` **主进程**。
模块被 LSPosed 装进 `:plugin0`（用户「更多」页上报的正是 `进程=com.xiaomi.smarthome:plugin0`）时：

| 通道 | 在子进程的结果 |
|---|---|
| 插件 API | `instance()` 为 null → `no-host-api` |
| 直连 homeroom | 单例能拿到但缓存是空的 → `no such room` |

所以 v665 修的大小写、v664 修的按 id 认房间都没白费（命令这次真的进了 `cmd.json`、
真的被 `CmdExecutor` 读到了），只是**执行地点**错了。

### 改法：子进程让路，主进程执行

`CmdExecutor.inHostMainProcess()`：反射 `ActivityThread.currentProcessName()`，
**名字里没有冒号**即主进程（`com.xiaomi.smarthome` 是主；`:plugin0` / `:push` 是子）。
判断不出来时返回 true —— 宁可维持现状，也不要把功能锁死。

- `moveroom`：子进程命中就 `Log.w` 后直接 `return`，**不写回执**。`cmd.json` 原样留着，
  主进程 bootstrap 时 `install() → onCmd()` 会读同一条（`acked < seq` 才执行），执行完写 ack。
- `pingreallist`：`sForceCapture` 是进程内静态位，落在子进程等于没设。子进程回
  `defer-main`，主进程起来再采。
- 界面侧 `controlWait` 15000ms → **35000ms**：命令要等主进程冷启动 + 钩子装配 +
  搬房间本身（`WAIT_PLUGIN_MS` 5s / `WAIT_DIRECT_MS` 6s），15 秒不够。
  `ConfigProvider.control()` 在这两条 op 上本来就会 `maybeLaunchHome()`，所以这段时间里
  米家会被拉起，主进程能自己把命令领走。

### 按键自动归并：名字形状

用户要「和米家一致地自动合并」。三条原有来源分别是宿主 `parentId`、手动 `realParents`、
did 形状（`父 did.序号`）。采集不到 `parentId` 的机型（`giot.switch.v54ksm` 就是这样）
三条都落空，只能手动归。

米家自己的显示名给了第四条线索：多键开关的按键被摊成独立设备，名字形如
**「按键2-离家传感器」**，父设备就叫「离家传感器」。于是新增 `keyBaseName()`：

```
^(按键|情景|开关|子键|键)\s*\d+\s*[-－—_]\s*(.+)$
```

命中就用 group(2) 去同清单里找同名设备当父，并且**要求同房间**（跨房间同名的
「客厅」灯与「客厅」开关不能乱并）。优先级排在三条原有来源之后，
`realSplit` 仍然让所有自动来源一起让路（拆开的不会被吸回去）。

### 顺带的界面收口（同一版）

真实设备页与模拟设备页一起改：家庭/房间两排 chip → 两颗下拉胶囊；名称/时间/房间/搜索
四段 → 一条「排序：xxx ▾ + 搜索」白横条（房间视图并入排序菜单）；撤销条的关闭 ×
换成 `ic_close_min` 灰图标；底栏撤掉 `tab_indicator` 选中胶囊（改为只把图标文字转绿），
米家入口从顶栏药丸改为浮条右侧独立的 64dp 圆钮（`ic_mijia_logo`），
两者同装 `bottom_dock`，一起被 `BottomTabs.hide()/show()` 收放。

## 附一百三十三：整份备份的「完整性」是假的 —— `voicecmd` 不是语音表（v670）

### 起因：用户问「备份能完整备份所有设置吗」

按存储点逐项对了一遍，`config.json` 本身是干净的（`SimDevice.toJson` 十九个键全序列化，
`extra` 里的 haMap / 转发规则也跟着走），问题全在 `extras` 那一层。

### 病根一：`extras.voicecmd` 根本不是语音指令表

| 文件 | 谁写 | 是什么 |
|---|---|---|
| `voice.json` | `VoiceRuleStore.write()`（语音页生成/维护） | **语音指令表**：phrase → service/entityId，用户几个月调出来的那张表 |
| `voicecmd.json` | `LocalForwardDispatcher`（小爱进程） | 口令命中后**待执行的转发命令**，米家进程读完即消费，随时可能为空 |

v555 打包 extras 时写的是 `putExtra(ex, "voicecmd", CALL_GET_VOICECMD)`，
还原时又 `putVoicecmd` —— 于是「完整备份」里从来没有语音表；
`applyExtras` 还弹「同时替换了 3 份附属数据（语音指令表 / 房间 / 真设备绑定）」，
`strings.xml` 的用法第 ⑨ 条也写着「完整备份含语音表」。**数据与文案双双说谎。**

### 病根二：五类设置压根不在任何包里

| 设置 | 存放 | 换机后果 |
|---|---|---|
| 自定义图标 `custom_*.webp` | `files/icons/` | 配置里 `iconId` 还在，图片没了 → 设备图空白（读侧无存在性检查） |
| 型号库收藏 / 最近 20 | `files/model-fav.json` | 清零 |
| 设备库源 / 启动自动检查 / 上次来源 | prefs `catalog_updater` | 回到默认源，需重设 |
| 手动导入的型号规格 | `specs/<model>.json`（Provider 根目录） | 云端拉不到的型号就没了 spec |
| 界面偏好 / 更新检查开关 | prefs `main_view` / `update_check` / `ha_picker` | 排序、房间视图、HA 最近实体重置（无关紧要，但也是「设置」） |

`rooms.json` 与 `realdevs.json` 本来就在包里，这次不动；`homes.json` 无写入者（遗留），不打包。

### 改法：`core/ConfigBundle`，extras 升到 schema=2

键位：`voice` / `voicecmd`（保留旧键，老版本仍能读）/ `rooms` / `realdevs` / `modelfav` /
`catalog` / `icons` / `specs` / `prefs` / `meta`。三条纪律：

1. **有就写、没有就不动**：老包缺哪个键跳过哪个，绝不用「空」去清用户现有数据。
2. **旧包降级**：只有 `voicecmd` 的包按「转发命令」还原，并把 `legacyVoice` 带出来，
   提示语必须写「旧格式，不含语音表」—— 不再谎报。
3. **图标/规格是文件，走 base64 进 JSON**，保持「一个 JSON 文件拖回去就能导」的体验；
   图标只写 `custom_*`，内置图来自 assets 不重复打包；同大小已存在就跳过。

`IconStore` 新增 `listCustom` / `readBytes` / `saveCustom`（写入先落 `.tmp` 再改名，
与 `ModelFavStore.save` 同一套防半截文件写法）。

### 撤销快照只收字符串域

导入的撤销（v547/v548）要把附属数据也退回去，但图标与规格是「增量写文件」：
图标 id 带时间戳、重复的不会互相覆盖；spec 按型号覆盖且与型号库同源。
所以 `ConfigBundle.snapshot` 只收 `voice/voicecmd/rooms/realdevs/modelfav/catalog` 六个字符串域，
撤销时不做文件回滚 —— 多出来的图标无害，这一点写在这里免得下轮又当成 bug 查。

### 顺带的文案修正

- 导入确认框改成按包内实际内容列举（`ConfigBundle.describe`），老包直接写「不含语音表」；
- 恢复完成的 Toast 按实际写入项报数（`Restored.summary`）；
- 「只导语音表」那一档真的写 `voice.json` 了（以前写的是 `voicecmd.json`）；
- `strings.xml` 用法第 ⑨ 条重写，把「脱敏版不带你什么」也说清楚。

## 附一百三十四：真实设备页整段下线 —— 只删「改写入口」，不碰数据（v670）

用户原话：「这个真实设备使用场景太小了，还是把这个真实设备界面的相关修改功能全部去掉吧」。
那页从 v645 起长出来的东西太多：只读清单（`realdevs.json`）+ 换图标（`realIcons`）+
卡片大小（`realCardSizes`）+ 别名（`realNames`，v663 已撤）+ 父子归并（`realParents`）+
拆成独立行（`realSplit`）+ 移动到房间（`homeroom` 命令）。这些东西全是我方「改米家侧显示」
的通道，一年用不上一次，留在界面上只会占位置、还会被当成模块的主要能力。

删掉的：

- `layout/page_devices.xml`：顶栏「模拟设备 / 真实设备」两段药丸、`real_panel` 整块
  （`real_count` / `real_home_drop` / `real_room_drop` / `real_list` / `real_empty`）；
- `ui/RealDeviceAdapter.java`：整文件（259 行）；
- `MainActivity`：字段 `realScope`/`realAdapter`/`realTouchHelper`/`realAll`/`lastRealListPing`/
  `realSubsByParent`/`realHomeId`/`realRoomId`/`realRoomByDid`/`realRoomLocalOverride`/
  `realHomeOfRoom`/`realWithScope`/`realHomeOrder`/`realHomeNames`/`realRoomNames`/
  `realRoomsByHome`/`pendingRealIconDid`/`realIconLauncher`；方法 `setDeviceScope`/
  `styleScopeSegments`/`pingRealListCapture`/`loadRealDevices`/`buildScopeFromDevices`/`countSubs`/
  `toggleRealSubKeys`/`parseRealHomes`/`applyRoomDids`/`bindRealHomeChips`/`bindRealRoomChips`/
  `showEntityPanel`/`showEntityActions`/`displayNameOf`/`applyRealIcon`/`showRealRowMenu`/
  `showMoveRealDeviceDialog`/`showMoveRoomPick`/`moveRealDeviceTo`/`showRealCardSizeMenu`/
  `showRealParentPicker`/`roomNameOf`/`RealReorderCallback`/`mergeRealOrder`、内类 `RealReorderCallback`。

保留的（重要，别顺手删）：

- **转发真机**：编辑页 `realDeviceBinding` 那一套照旧 —— 模拟设备接管某台真机的上报，
  这是模块的核心用法之一，和「真实设备清单页」是两件事；
- 配置读取：`SimConfig` 里 `realIcons`/`realCardSizes`/`realParents`/`realOrder`/`realNames`
  仍会被 `fromJson` 读进来、`toJson` 写回去。老用户的数据不会因为这一版丢掉字段
  （界面上没有入口，但钩子侧 `RealIconHook` / `CardSizeHook` 还在按这些字段回话）；
- 钩子侧：`RealIconHook`、`CardSizeHook` 对真实设备的读点、`DeviceListHook` 的 `parentId` 采集、
  `CmdExecutor` 的 `moveroom` 分支都没删 —— 它们服务于「转发真机」和既有数据兼容。
  这一版下线的是**界面入口**，不是钩子。

教训（写下来免得下次再踩）：这次用脚本按「方法签名 + 花括号配对」批量删方法，
配对器把字符串里的花括号也算进去了，结果连带吃掉了旁边 8 个无关成员
（`restoreViewState`、`bindScopeDrop`、`ScopePick`、`parentOfDid`、`keyBaseName`、
`confirmResetState`、`confirmDelete`、`ReorderCallback`）。**批量删代码之后一定要
拿编译错误当清单逐个核对，不能只看「编译过了」** —— 那 8 个是被 `git show HEAD:` 逐个
取回来才补上的。以后再删整段功能，先删调用点，再让编译器报孤儿方法，一次删一个。

## 附一百三十五：为什么「配置会突然全没了」（v670 写保护）

现象：17:55 打开模块，「共 0 台」，一台不剩。

链路上没有任何一步「删设备」，真相是：

1. 配置主通道是 `ConfigProvider`，它跑在**米家进程**里（`root()` = 米家自己的 `getFilesDir()`）；
   模块进程只是通过 Binder 去读。米家进程没起、模块被冻结、Provider 没注册上，
   这趟读就失败；
2. 读失败时 `ConfigRepository.reloadLocked()` 不会报错，它把内存置成**空配置**
   （`sLoaded=false`），界面于是显示「0 台」—— 看起来像被清空了，其实只是没看见；
3. 这时候用户随手一个动作（拖排序、调一个开关、批量启停、改房间）都会走 `save()`：
   它把**内存里的空配置**序列化写回 Provider —— 真数据被「0 台」盖掉；
4. 更糟的是 `backupAsync(ctx, sLastWritten, json)`：`sLastWritten` 只在这台进程成功读到过
   配置时才有值，`null` 就直接跳过备份 —— 连「恢复上一版」都没得恢复。

修法（v670）：

- `ConfigRepository` 新增 `sBlind`（上次读是不是一次都没读到）与 `isBlindEmptyWrite()`：
  `save()` / `saveAsync()` 在「盲读 + 要写的配置是空的」时**直接拒绝**，日志写
  「拒写空配置」，界面照常弹保存失败；
- `sLoaded` 与 `sBlind` 分开：`saveAsync` 会乐观地把 `sLoaded` 置 true（界面立刻看到新值），
  写保护只看 `sBlind`，不会被这个乐观赋值骗过去；
- 保存成功后 `sBlind=false` —— 盘上已经是内存这一份，没有「未知数据」需要保护了；
- 首页空态不再一律说「还没有设备」：`cfg.size()==0 && blindRead()` 时换成
  「这里显示 0 台不是被删空，是这个进程一次都没读到配置」，并直接给出去
  「更多 → 恢复上一版配置」/导入备份 json 的路。

真正的恢复手段（数据在米家 files 目录里的 `config.json` 与 3 代 `config.bak.*`）：
在米家活着的时候打开一次模块界面让它读到配置；或用「更多 → 恢复上一版配置」；
或导入用户手上的导出 json。

## 附一百三十六：配置只住在米家进程里 —— 写失败就「什么都没存」，读空串就把镜像跳过（v671）

用户回执：「我导入配置后，仍为空白」。导入动作本身没错，错在两处单点：

1. **写**：`ConfigChannel.writeConfig` 只有一句 `providerPut(ctx, CALL_PUT_CONFIG, null, json)`。
   Provider 跑在米家进程里，米家没起 / Provider 没注册 / 米家的 `files` 被清过 —— 写就失败，
   `ConfigRepository.save()` 返回 false，而模块自己一个字节都没留。用户看到的现象
   就是「导入提示成功了，列表还是空的」。
2. **读**：`readConfigWithSource` 里是
   `if (viaProvider != null) return new Payload(SOURCE_PROVIDER, viaProvider);`。
   Provider 在文件缺失时回的是**空串**而不是 null，于是这一趟被当成「读到了一份 0 台配置」：
   `sLoaded = true`、`sConfig = 空`，本地镜像那条分支永远走不到。界面于是稳定地显示 0 台，
   且因为 `sLoaded` 为真，v670 的写保护也不会触发（它只拦「盲读 + 空配置」）。

改法：

- `writeConfig` 双写：Provider 那份照旧，同时 `mirrorWrite(ctx, MIRROR_CONFIG, json)`
  （`.tmp` + rename，保证镜像永远是一份完整 JSON）；返回「任一成功」。
  Provider 没收单时记一条 `Provider 未收单，配置只写进了本地镜像`。
- `readConfigWithSource`：`viaProvider != null && !viaProvider.trim().isEmpty()` 才算读到；
  空串记日志「Provider 返回了空配置，改读本地镜像」后继续往下落。
- `ConfigRepository.reloadLocked`：`source == SOURCE_MIRROR` 且内容非空时，后台把这份
  **回灌**给 Provider —— 米家进程下次起来配置自己补回去，不用用户再导一遍。
  回灌走 `BACKUP_EXEC`，失败只记日志，不阻塞读路径。

顺带解释了「为什么以前偶尔也会自己好」：米家活着的时候 Provider 读得到，镜像从没被需要过；
一旦米家那边被清，单点就露出来了。现在模块自己的 `files/config.json.mirror`（即
`MIRROR_CONFIG`）是一份独立的、能立刻被界面读到的副本。

## 附一百三十七：一句「不是合法 JSON」把三种失败盖住了（v672）

用户回执：「我的历史备份的配置提示非法」。先验文件本身：把它喂给同一套
`SimConfig.parse`（JVM 单测里带真 `org.json`），15 台设备、型号、名字全都解析出来 ——
文件是好的。所以问题在**识别层**：

`doImport` 里只有一条失败出口：

```java
if (parsed == null || parsed.kind == ClipCandidate.NONE) {
    Toasts.show(this, getString(R.string.msg_import_failed));   // 「不是合法 JSON 或写入被拒」
    return;
}
```

而 `parsed` 可能是这三种情况之一，用户看到的却一模一样：

1. `text == null` —— `UiBackend.readImportText` 没读出来（SAF 没给读权限、选到别的应用私有目录、超体积上限）；
2. `new JSONObject(json)` 抛异常 —— JSON 真坏了；
3. 结构不像本模块配置 —— 缺 `devices` / 缺 `version|haEnabled|injectEnabled` 标记，或 `devices` 存在但一条都读不出。

改法：

- `ClipCandidate` 加 `problem`（null = 认出来了）。`doImport` 先单独判 `text == null`
  （提示换「从剪贴板导入」或换目录），再按 `problem` 出具体那句话；JSON 抛异常时把
  `t` 拼进提示并记日志；
- 整份 `SimConfig.parse` 出 0 台时，用 `SimDevice.listFromJson(o.optJSONArray("devices"))`
  逐条再解一遍 —— 某个字段被别的工具改坏时，能救几台是几台，不再整份判死；
- 写入侧再补一句人话：`ConfigChannel.writeConfig` 记 `sLastPutReachedProvider`
  （v671 起写不进去也会落本地镜像，所以「保存成功」不再等于「米家收到了」），
  导入完成后若为 false，追加提示「已存到本机，米家进程没收到，注入还不会生效」，
  并指向 LSPosed 作用域。

顺带把用法里的「顶栏切到『模拟设备』那段」删掉 —— v670 起顶栏没有两段了。

## 附一百三十八：读配置这条路的三处暗礁（v673）

用户回执：v669 之后「配置突然全没了」，导入 15 台也看不见。写路径 v671 已修（双写 + 镜像），
但**读路径**还有三个静默失败点，任何一个复现都表现为「共 0 台」：

1. **根兜底抢戏**：`readConfigWithSource` 第一行是
   `String root = rootFile("config.json"); if (root != null) return ...`。
   `/data/local/tmp/mijia_devicesim/config.json` 是给 root/adb 用户播种用的，
   但只要那个目录里留着一份空的或很旧的 JSON（比如某次 `adb push` 留下的），
   它就会盖住 Provider 里那份真配置，而且优先级最高、永远轮不到后面两条。
   改法：`SimConfig.parse(root).size() > 0` 才采用，否则记日志跳过。
2. **整份解析崩掉 → 空配置照收**：`SimConfig.parse` 的兜底是 `return empty()`，
   `reloadLocked` 不看「原文非空但解出 0 台」这个矛盾信号，界面就 0 台 ——
   盘上 15 台、导出里 15 台、导入也认 15 台，唯独列表空。
   改法：原文含 `"devices"` 且 parse 出 0 台时，按 `SimDevice.listFromJson` 逐条再解；
   还解不出就记 `长度=…，开头=…`，至少能看出是不是被别的工具改坏了。
3. **写完不回读**：`commitImport` 只管 `save()` 的返回值，不管「读回来几台」。
   改法：写盘 + `loadAndRefresh()` 之后再看一眼 `cfg.size()`，
   为 0 就明确说「配置写进去了，但读回来是 0 台 —— 读取侧的问题」，并指向诊断包。

三处的共同点：都在「静默」——没有异常、没有失败返回，只是结果为空。这类问题只能靠
「拿矛盾信号当断言」（原文非空 vs 解析为 0、写成功 vs 回读为 0）主动暴露。

## 附一百三十九：四个通道 + 一次探针 —— 先把「写坏」和「读错」分开（v675）

用户回执连续四版都是「导入识别出 15 台，列表还是 0 台」。到这一版不再猜，
把「配置可能存在的地方」和「到底能不能落盘」一次性摊到界面上：

- **四个通道各列一份**：Provider 的 `config.json`、本进程 `files/mijia_devicesim_config.json`
  镜像、`/data/local/tmp/mijia_devicesim/config.json` 兜底文件、`devices.bak.1..3` 三代备份。
  每份都报「字节数 + 能解析出几台」——这组数字本身就是断言：
  盘上有 40KB / 15 台，界面却 0 台，问题必然在读路径，跟导入无关。
- **落盘探针**（`CALL_PUT_PROBE`，只写几十字节的 `probe.json`）：成功 = Provider 侧文件系统没问题，
  失败就把异常类名、消息、目标路径原样带回界面。以前这类失败只在 logcat 里，
  用户看到的永远只有一句「保存失败」。
- **一键修复**：取台数最多的那一份，写 Provider + 写镜像 + `reload()`，再报「重读几台、来源是什么」。
  写不进 Provider 时用 `ConfigRepository.adoptInMemory` 把这份配置挂到内存里先显示出来，
  并明确说「没落盘成功前别关应用」——先让用户能把数据「导出配置」捞出来，
  而不是对着一个空白列表继续试。
- **失败原因上桌面**：`providerPut` 改成 `providerPutError` 的包装（返回 null 才算成功），
  错误文本挂在 `ConfigChannel.lastPutError()`，`ConfigRepository.save()` 存进 `lastSaveError()`，
  导入失败与普通保存失败都把它拼进提示。

教训：这类「数据其实还在、界面却是空」的问题，缺的从来不是修法，而是**观测**。
把候选来源与写盘能力做成一个可点的面板，比再改一版读逻辑有效得多。

## 附一百四十：写入失败要能说人话 —— 两头的原文、剩余空间、64KB 探针（v676）

v675 之后现象变成「列表 15 台回来了，但删除说『配置通道不可用』」。这句提示本身就是 bug：
`Ui.saveFail` 固定塞 `fail_channel`，而真正的原因（Provider 拒写 / 镜像写不进 / 序列化炸了）
只有 logcat 知道。用户侧等于没有信息。

这一版把「写盘」这一条路彻底照亮：

- `ConfigChannel.providerPutError` 的原文 → `lastPutError()`；
  `mirrorWrite` 每个失败分支都记一句（目录建不出、旧文件删不掉、改名失败、异常 + 路径）→ `lastMirrorError()`；
  `ConfigRepository.save()` 把两段拼成 `lastSaveError()`，`Ui.saveFail()` 直接把它拼进 Toast。
- **剩余空间**：`ConfigChannel.freeBytes()`（StatFs）。写 30KB 失败但写 300 字节成功，就是空间问题。
- **探针升到 64KB**：配置本体就是这个量级，十几字节的探针测不出来。`CALL_PUT_PROBE` 现在收调用方给的载荷。
- **序列化闸门**：`SimConfig.toJsonString()` 的兜底是 `"{}"` —— 序列化真炸了会把「一片空」写进盘，
  米家随即读到 0 台，而界面因为内存里对象还是新的而毫无察觉。现在 `save()` 先比
  「内存 N 台 vs 序列化后 parse 出几台」，不一致直接判失败并说明，宁可这次不存也不覆盖。

顺带一个判读经验：`保存时间` 是 `updatedAt`，**保存失败也会被刷新**，不能拿它当「写成功」的证据；
真正可靠的判据是「重读回来的台数」和米家侧那份 `注入设备=N`。

## 附一百四十一：Provider 0 台 + 镜像更新时改读镜像 —— 写盘失败不再让 15 台消失（v677）

**现象链条**。v675/v676 之后列表能显示 15 台（导入后 `ConfigRepository` 内存里有），但删除、改名这类要写盘的操作全部报「保存失败」。读盘成功、写盘失败时，Provider 里被留下的不是空串，而是一份**结构合法、`devices` 为空**的旧配置 —— v671 只把「Provider 返回空串」当成没读到，管不了这种「合法的 0 台」。

**为什么镜像里是完整的**。`writeConfig` 从 v671 起双写：Provider + 模块自己 `filesDir` 下的 `mijia_devicesim_config.json`。Provider 走跨进程 `ContentProvider.call`，米家进程没起、Provider 没注册、插件域被禁用时直接失败；镜像那条是本进程文件写入，同一个失败原因一般不会同时命中。于是出现「Provider 0 台 / 镜像 15 台」这种半成功状态，而 `readConfigWithSource` 里 `if (viaProvider != null) return ...` 把它挡住了。

**判定规则（只有两条，都偏保守）**。`ConfigPreference.preferMirror(providerJson, mirrorJson)`：

1. Provider 解出 >0 台 —— 无条件以 Provider 为准，不去猜；
2. Provider 解出 0 台、镜像解出 >0 台、且镜像 `updatedAt` 严格更晚 —— 用镜像。

反过来「镜像更旧」坚决不用：那是上次成功读取的快照，拿它复活用户已经删掉的设备属于更严重的错误。两边都 0 台时也不切，保持原来源。

**为什么不加「设备数更多就赢」**。用户主动删设备时 Provider 会变成更少的台数，按台数取胜负会把删掉的设备还回来。`updatedAt` 是写入方在 `save/saveAsync` 里刷新的真实时间戳，比台数可靠。

**入口**。`ConfigChannel.readConfigWithSource`：Provider 非空时先 `deviceCount>0` 快判直接返回（顺带省掉每次读配置多读一遍镜像文件的开销），只有 0 台才去读镜像比时间；命中时记一条 `CallLog.OP_EVENT` 事件 `CONFIG_FROM_MIRROR`（detail `provider=0` / `mirror=N` / result `provider-empty-mirror-newer`），诊断包里能直接看到这次是走镜像读的。

**配套两笔**。①`ConfigRepository.memoryOnly()`：`adoptInMemory` 之后界面有设备、盘上没有，状态卡在「保存时间」后面追加「（未落盘：N 台只在内存里，关掉应用就没了）」，保存成功后清除 —— 以前这一段和正常状态长得一模一样，用户以为已经存住了。②`ConfigDoctor.repair`：修复前先比「当前内存台数」，内存更多时拒绝用备份覆盖（备份可能是更早的一份），把台数差距写出来，避免自检顺手把刚改的东西回滚。

**边界**。仲裁只解决「读得到哪一份」，不解决「为什么写不进 Provider」—— 后者仍要看 `lastPutError` / 64KB 探针 / 剩余空间这三样。写盘彻底失败时这份镜像就是唯一真源，卸载应用或清数据会连同镜像一起消失，所以「未落盘」提示必须显眼。

## 附一百四十二：删除失败不是通道坏了 —— 对象身份查找、宿主整份回写、0 台覆盖（v678）

**现象**。列表显示 14 台，点删除弹「删除失败：配置通道不可用（模块未生效或被禁用）」；用「配置自检与修复」把配置写回去一切正常，过一会儿又删不掉。写盘通道本身一直没坏：`配置自检` 的探针能过，导入能成功。

**真因一：按对象身份找设备**。`DeviceActions.deleteMany` 用 `cfg.devices.indexOf(d)` 定位要删的那台，而 `SimDevice` **没有实现 `equals`** —— `indexOf` 比的是「同一个对象」。自检修复走 `adoptInMemory` / `reload` 会整份替换 `SimConfig`，列表适配器里攥着的仍是旧实例，于是 `indexOf` 全部返回 -1，`gone.isEmpty()` → `return null` → 上层按 `Ui.saveFail` 报错。**一次写盘都没发生**，`lastSaveError` 是空的，于是掉进 `fail_channel` 那句「模块未生效或被禁用」——把「没找到」说成了「通道坏了」。改法：`indexOf` 落空时按 `did` 再找一遍，并把找到的当前实例回填；仍然没有时用 `ConfigRepository.noteUiFailure` 明说「这几台已经不在当前清单里了（列表数据过期），下拉刷新后再删」。

**真因二：宿主进程有整份写入权**。`com.xiaomi.smarthome` 在 Provider 的 `TRUSTED_PACKAGES` 里，`CALL_PUT_CONFIG` 对它放行。米家进程冷启动读不到配置时内存里是 0 台，而 `CardSizeHook`（卡片尺寸同步）只看「值变了没」，变的就 `ConfigRepository.save(ctx, cfg)` —— 那份 0 台整份写进 Provider，顺手把镜像也盖成 0 台。用户侧看到的就是「进米家 → 下滑刷新（卡片重绘）→ 回模块，设备和配置全清空」。改法：`ConfigRepository.save` 先判进程，非 `com.mijia.devicesim` 一律走新的 `CALL_MERGE_CONFIG`：载荷只有 `upsert`（宿主改过的设备，Provider 侧同 did 只覆盖 `cardSize`、没有的追加）与 `realCardSizes`，**不删任何设备**。合并在 Provider 进程内以盘上那份为基底读-改-写，宿主连「写少」的窗口都没有。

**真因三：0 台覆盖没有闸**。补齐两道：`ConfigProvider` 的 `CALL_PUT_CONFIG` 在 `Consts.EXTRA_FORCE_EMPTY` 为假时，若来的是 0 台而盘上 >0 台，直接拒写并在 reply 里带 `blocked-empty:N`（`ConfigChannel.notePutBlockedEmpty` 计数 + 记一条 `PUT_BLOCKED_EMPTY` 事件）；`ConfigChannel.writeConfig` 同样拒绝用 0 台覆盖非空镜像（`mirrorKeptCount`）。只有模块自己的界面在用户真删空时传 `allowEmpty=true`，这条路径带 force 标记。

**配套：冷启动补读**。`reloadLocked` 读到「没读到」或「0 台但本进程刚才还有设备」时，退避 120ms / 320ms 再读两趟（最多两趟）。米家进程比 Provider 先起来的窗口里，这一步把「注入 0 台」压掉大半；用户真删空时不触发（内存里已经是 0 台）。

**边界**。合并写不做删除，所以「同步删除米家侧已删」这类动作仍必须在模块界面里做（`DeviceActions.deleteMany`）。`indexOf` 的 did 兜底只影响删除定位，不改 `SimDevice` 的相等语义 —— 给它加 `equals` 会波及 `HashSet`/`contains` 的既有用法，风险不值得。

## 附一百四十三：模拟设备卡片档位「模块优先」—— comFlag 自证循环（v679）

**现象**。在模块里给模拟设备改「大卡片 / 小卡片 / 中卡片」，米家首页纹丝不动，改回中卡片也还是大。

**链路**。三条钩子同时参与：`Device.getCardSize()` 读档位、`CardScale$Companion.OooO00o` 把档位解析成 `CardScale`、`UIModel$DeviceModel` 构造时兜一次。v663 给前两条定了优先级：**米家那条 `Device` 的 `comFlag` 只要带了 bit6/bit11（= 米家表过态），就以 comFlag 为准**，并通过 `adoptHostSize` 把米家的值反写进模块配置。

**为什么会自证循环**。v632 的写入口（`CardScaleApi` 的三个形状）在拦下假 did 的请求时，会「落模块配置 + 顺手把这条 Device 的 comFlag 位改好」。于是用户在米家里设过一次大卡片之后，comFlag 就永久带着 bit6；此后模块里改成中/小，读取侧仍然认为「米家有话说」，`hostVerdict` 返回 2，直接放行宿主值 —— 用户看到的设置完全不生效；更糟的是 `adoptHostSize` 会把刚才那个值写回配置，把用户的修改抹掉。

**为什么宿主那份表态对假 did 本来就不算数**。`CardScale$Companion` 的 Max 分支要过 `isTinyMaxScaleAvailable`（黑名单、车机、`SpecDevice`、云端大卡机型配置），假 did 一律落不进去；`CardScaleApi` 的请求发到云端也必然进 `fail_list`。宿主对假 did 的档位没有任何权威来源，它的 comFlag 只是被我们写进去的回声。

**改法**。按 did 分流，不再按「谁先表态」：

- `Consts.isSimulatedDid(did)` 为真 → 只认 `SimDevice.cardSize`：`GET_CARD_SIZE` 直接 `setResult`，`RESOLVE` 直接给 `scaleFor(size)`，不查 `hostVerdict`、不调 `adoptHostSize`；
- 真实 did → 保持 v663 的「米家优先 + 反写本地」，这条是对的，真实设备的 comFlag 有云端依据。

顺带把 `CALL_MERGE_CONFIG` 的 upsert 准入从 `SimDevice.isValid()` 放宽到「`did` 非空」：`isValid` 还要求 token/型号齐全，缺一样整台被跳过，卡在合并里的 `cardSize` 就跟着丢。

**边界**。米家里给模拟设备设卡片大小仍然可用：写入口照旧落模块配置（现在这份就是权威），首页立刻按模块值渲染。真设备不受影响 —— 它们在米家里的档位依旧跟随米家。

## 附一百四十四：导出前确认「真的有设备」—— 空备份比没有备份更糟（v680）

**问题**。`exportJson` 的底座是 `UiBackend.config()`，也就是本进程内存里那份。前面那串「读配置读到 0 台」的问题里，界面会显示「共 0 台」，此时点导出，`toJson()` 照样生成一份**结构完整、`devices` 为空**的文件，`extras` 也照采（语音表、房间、图标、偏好都在），提示还是「已导出（完整备份）」。

**为什么这比不导出更糟**。用户会把这份当保底：换机或出问题时先导入它 —— 结果设备一台不剩，而 `extras` 全在，看起来「恢复成功，只是设备没了」，反而把注意力从真问题（读通道）上引开。

**改法**。`MainActivity.exportGuardOk()`，在 `doExport` 拿到 uri 之后、拼装之前：

1. 内存台数 > 0 → 放行；
2. 0 台 → `ConfigRepository.reload()`（内部带冷启动补读）再判一次；
3. 仍 0 台 → `ConfigDoctor.scan()`，取 `best`（四通道里台数最多的一份）：
   - `best.devices > 0`：拦下，提示「盘上还有一份 N 台（来源），去『配置自检与修复』点一下修复，再回来」；
   - 否则：拦下并说明「盘上也没有能救的」，指向 LSPosed 作用域 / 米家进程 / 通道自检。

**边界**。这条只管「整份导出」。批量导出（选中设备）不拦：用户选的是列表里看得见的行，本来就是 0 台就没得选。也**不自动**把 `best` 挂内存再导出 —— 导出的必须是用户此刻看到的那份，自动切换来源会让「我导出的到底是哪一份」变得不可说。

## 附一百四十五：spec 负缓存 —— 补全型号库却仍说「没有规格」（v681）

**现象**。设备详情 →「HA 映射设置」里点「从 HA 选实体」「整机自动识别」「编辑当前配置」，一律弹「这台设备还没有规格，先去型号库补全 xiaomi.airp.ua3 的 spec」。用户按提示去型号库补了 spec，回来还是同一句。

**真因**。`SpecRepository.forModel` 为了不让设备列表每帧跨进程查一遍，设了负缓存：型号取不到就记进 `sMissing`，此后同进程内直接返回 null，连盘都不读。而「补全」的两条写路径：

- `SpecRepository.importSpec`（型号库导入 / 在线取回）以前只做 `sCache.remove(model)`；
- `deleteSpec` 同样只清正缓存。

于是出现一个很别扭的状态：**spec 已经在盘上、`knownModels` 里也看得见、型号卡片摘要显示「服务 N 个」，但映射页就是取不到**。只有杀进程（或触发 `clearCache`）才恢复 —— 用户体感就是「补全了也没用」。

**改法**。

1. `importSpec` / `deleteSpec` 成功后统一走 `invalidate(model)`：正缓存、`sMissing`、`sFetchTried` 三个集合一起清（`invalidate` 本来就是这个语义，v681 之前只有 `SpecFetcher` 和 adb 脚本在用）。
2. `ConfigBundle` 还原整份备份时，每写进一份 spec 就 `invalidate`，恢复完立刻可用。
3. 新增 `SpecRepository.forModelRefresh(ctx, model)` = `invalidate` + `forModel`，用在三个**点击入口**（从 HA 选实体 / 整机自动识别 / 编辑当前配置）。热路径仍然走原 `forModel`，负缓存的意义保留。
4. 提示文案改成「去型号库补全 X 的 spec，回来再点一次即可」，把「需要重开」这个误解去掉。

**为什么不在 `forModel` 里直接取消负缓存**。设备列表 `specOf()` 是每帧都在调的，一次没取到就会变成每帧一次 IPC——那正是负缓存要挡的东西。按点击作废一次（代价一次读盘）是这段代码里性价比最高的折中。

**判据**。以后再遇到「说没规格但型号库里有」，先看型号卡片摘要：摘要能显示「服务 N 个」说明 `forModel` 通、问题在调用方用的缓存副本；摘要也是「无 spec」才是真没有。

## 附一百四十六：映射入口自己把 spec 取回来（v682）

v681 只解决了「补全了但缓存不认」。用户接着回执：真正管用的是设备详情页那个「在线取 spec」按钮 —— 也就是说，补全型号库这条路对他们并不成立，提示语再准也没用。

**改法：把那条管用的路内联进入口。**

1. `SpecRepository.forModelClick(ctx, model)`：先 `invalidate` + 本地取；本地空就带 `allowFetch` 再取一次 —— 钩子侧那套「本地没有就顺手在线取」的逻辑，界面点击时也用上。
2. `DeviceEditActivity.fetchSpecThenRetry(Runnable retry)`：入口取不到时不 return，而是 `SpecFetcher.importByModel` 拉一份，成功则 `invalidate` + `reloadSpec` + **重跑刚才那步**（自动识别 / 编辑当前配置 / 选实体）。重跑前用 `hasLocal` 把住，避免「取回失败 → 重跑 → 又去取」的循环。
3. 只有在线取也失败，才弹框说原因（`payload` 原文）并给「去型号库」直达 `ModelLibraryActivity`。
4. 顺带修一个隐蔽误判：`loadJson` 先按原字符串找 Provider、再找内置 asset，都对不上时按 `equalsIgnoreCase` 在所有已知型号里找一遍同一个型号。型号在导入时被大小写/空格弄歪，以前就是一个静默的「没有规格」；这仍然只认同一个型号，不违反「不拿同族 spec 顶替」的铁律。

**取舍**。为什么不干脆把负缓存删掉、每次点击都直接联网：`forModel` 在设备列表 `specOf()` 里是每帧调用，联网必须由「用户明确点了某个按钮」触发。`forModelClick` 只挂在三个点击入口上，正好是这个边界。

## 附一百四十七：复制之后要提醒改实体，同型号也能各配各的（v683）

**现象**。设备详情页「再次应用映射到同型号的 8 台」→ 勾选 8 台 → 复制，回来后每台还是老映射；而且即便写进去也没意义：八台空调全指向同一个 `climate.1104ke_ting_wen_kong_qi`，动一台全体跟着动。用户的原话是「这个功能并不生效，而且不会自动匹配相关实体，还是需要手动进入对应的设备详情页更改实体重新配置」。

**为什么原设计注定不好用**。「复制」的语义是「同一份 haMap 抄八遍」，而 haMap 里写死的是实体 id。同型号只保证 **spec 相同**（属性结构一样），不保证**实体相同**——恰恰相反，客厅、主卧、次卧、书房在 HA 里是四路不同的 `climate`。抄同一份，等于把三台设备的手脚接到第四台的神经上。

**用户的定调**：复制留着，但必须提醒去改各自的实体。所以这一版做的是两件事 —— 复制后给可点的清单，另加一条「各配各的」次选。

**复制之后：可点清单。** `HaCopySection.remindChangeEntities`：复制成功后弹一张「复制完成，还差一步：改各自实体」，正文列出这次用到的实体（最多 3 个，其余折成「等 N 个」）并说明「同型号只说明属性结构一样，HA 里每台是各自独立的实体」；列表就是被覆盖的设备，点哪台就 `startActivity(DeviceEditActivity, EXTRA_DID)` 直接进那一台去改。只提醒、不阻断 —— 「就是要联动」的场景照旧复制。

**次选：同型号 → 同 spec → 各算一遍。**

1. `bridge/SameModelRemap.planAll(spec, 实体全集, 目标设备, 已被目标之外设备占用的实体)`：对每个目标，先构造候选池 —— 摘掉别人占着的、摘掉本轮前面几台已经分到的；如果名字/房间跟这台对得上的实体 ≥1 批，就只留最像的那批（`nameScore` 数共有 2 字块，英文按下划线切段再比）。
2. 池子喂 `HaAutoMapper.proposeDevice`（v510 起的整机识别，本来就是「一个属性只留一条、一个实体可承载多条」的全局分配）。规则不足 2 条时放宽一次（允许与别的设备共享同一实体），仍不足就**不动这台**——保留原配置比写一半强。
3. 写入：`HaMapBulk.applyManyAsync(act, Map<did, json>)`，和单份覆盖同一套后果（改内存 → 一次落盘 → 失败整批回滚 → `notifyConfigChanged`）。
4. **读盘核对**：`save` 回调 ok 只代表「写请求发出去了」，v675–v678 那一串事故的教训是它可能没落盘。所以写完 `ConfigRepository.reload()` 再逐台比对 haMap 原文，只报核对通过的台数；不一致就直接说「只写入 M/N 台，写盘没生效」。原样复制那条路径也补了同一步。

**UI 取舍**。「自动匹配」提为正按钮、「原样复制」降为次按钮：这个入口的高频用途是「新加了几台同款，别让我一台台调」，而不是「我要让八台联动」。真要联动的场景仍然留着原样复制。

**单测**。`SameModelRemapTest` 四条：两台的实体集合不相交、名字对得上时优先自己那路、别人占着的不去抢、没有可用实体时不产出（＝不动原配置）。

## 附一百四十八：完整备份补齐全量（v685）

**现象**。「完整备份」导出成功、提示「已备份」，换机恢复后有三样东西不在：智能 tab 里自建的本地场景全没了、已经删掉的模拟设备又出现在列表里、详情页的属性历史是空的。上一版（v670）把 extras 做成了全量域，但漏的正是这三样，而且漏得没有声音 —— 界面不会说「这份少带了什么」。

**为什么场景一直没进去**。本地场景登记表（`hook/LocalSceneStore`）存在**米家进程自己的 SharedPreferences** 里（`mijia_devicesim_local_scenes`），而备份跑在模块界面进程：跨包、跨进程，界面读不到那份 prefs。原设计是刻意的（不碰 SELinux、不走 Provider），代价就是备份天然漏项。

**改法一：场景多一份 Provider 镜像。**

1. `Consts.CALL_GET_SCENES`/`CALL_PUT_SCENES` + `ConfigProvider.FILE_SCENES`（`scenes.json`）——和 `rooms`/`realdevs` 同一套读写形状，`notify(PATH_SCENES)` 也接进了路径映射。
2. `LocalSceneStore` 每次落盘（新增/改名/删除）在写完本地之后，`Bg.io` 异步把同一份内容镜像到 Provider，失败只记日志（备份少一条，不影响本地功能）。
3. 老机器升级上来时镜像还是空的：第一次加载发现有本地记录但镜像为空，就补写一次，否则「升级后第一次完整备份」依旧不带场景。

**改法二：还原要能立刻生效，且不能盖掉本地新数据。**

镜像写入带 `at`（写入时刻）。米家进程加载时按 `core/SceneTable.choose` 三条规则选：镜像空 → 用本地；镜像 `at` 更大 → 用镜像；否则用本地。还原写的是「当前时刻」，所以米家下次解析场景列表就采纳，不必重启米家；而用户刚在米家里新建一条（同时推高了本地 `at`）不会被旧镜像盖回去。`snapshot()` 里节流 3 秒，避免每次列表解析都跨进程读一遍。

**改法三：墓碑与历史。**

1. 墓碑走现成的 `CALL_GET_REMOVED`/`CALL_PUT_REMOVED`，进 extras 的 `removed` 键；还原覆盖写。
2. 历史按台采集（`collectHistory`：从 `config.json` 拿 did 清单，逐台 `readHistory(did)`）—— 不读「一次全量」是因为那个大对象会撞 Binder 1MB 事务上限；单台最多 1000 点，几十 KB 稳稳的。总量上限 2 万点。
3. 还原按台 `appendHistory`，追加前用 `core/HistoryLog.filterNew` 剔掉「时刻 + 属性」已存在的点：同一份备份导两次，曲线不会翻倍。

**兼容与回执**。`SCHEMA` 升到 3，只加键、不改既有键形状，旧版本读到不认识的键直接忽略。`ConfigBundle.describe` 与 `Restored.summary` 把三域逐项列出来（「本地场景 N 条 / 已删设备墓碑 / 属性历史 N 点」），导入确认框不用另改 —— 它本来就渲染 `describe` 的返回值。撤销导入的快照也补了场景与墓碑，避免「设备退回去了、场景留在导入后」的半截撤销。

**单测**。`SceneTableTest` 12 条（老格式裸数组、同 id 后者覆盖、空 id/坏输入不抛、编码往返、还原更新→采纳、本地更新→不被旧镜像盖、镜像空→用本地、两边空）；`HistoryLogTest` 7 条（全新增、重复剔、同一份导两次为 0、同刻不同属性算两点、缺 t/k 跳过、坏输入、空备份）；`ConfigBundleExtrasTest` 5 条（三域都能被描述出来、空值不算有、schema=3、回执计数、什么都没恢复不吹成功）。
