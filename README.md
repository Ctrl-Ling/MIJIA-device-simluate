<!--
  Author: Ctrl-Ling
  Last Modified By: Ctrl-Ling
  Last Modified At: 2026-12-20 09:05:00 +08:00
-->

# 米家设备模拟 / MIJIA Device Simulator

一个 LSPosed 模块：把**任意米家认证型号**做成「假设备」塞进米家 App，让它在首页、房间、详情页、自动化、添加流程里表现成一台真设备——读数、开关、动作、卡片、自动化能力全部由本地状态机与本地登记表应答，不联网、不改账号、不碰 token 校验。

本 fork 在原版之上加了七块能力：**HA 双向桥接**、**小爱语音控制**、**真设备转发（夺舍）**、**门锁模拟**、**红外抓码 → service call**、**一键体检 + 诊断包**、**系统控制中心在线态**。

当前版本 **v656**（`1.26.12210010-v656-release`）｜Android 9.0（API 28）及以上｜实测 HyperOS + 米家 11.11.501 / 11.11.601 / 11.10.623。

| 米家首页里的模拟设备 | 模块主界面 | 设备详情页（可控制） |
|---|---|---|
| <img src="docs/screenshots/01-mijia-home.png" width="260"> | <img src="docs/screenshots/03-module-home.png" width="260"> | <img src="docs/screenshots/07-mijia-detail.png" width="260"> |

> 截图取自较早版本，具体文案以当前版本为准。

## 能做什么

### 一、把任意型号做成米家设备

- 内置米家认证型号库 **12,000+ 条**（中文名、品牌、型号、类型、子类、认证时间、设备图），支持边打边搜、按类型/子类/品牌筛选、按名称或时间三态排序。
- **离线可用 + 能跟进更新**：APK 内永远打包一份目录兜底；型号库页「从仓库更新型号库」按数据时间戳增量更新，下载失败或文件损坏只影响这次更新，旧目录照用。更新源可换自己的镜像地址（保存前先拉头部验一遍数据时间戳）。
- 设备字段按真设备填：did（`9` 开头的保留段，和真设备一眼分开）、型号、名称、房间、家庭、接入类型（WiFi / BLE / Mesh 子设备 / Zigbee 子设备 / 网关本体）、在线状态、token、MAC。
- 型号 spec 可在线拉取，也可用打包在 APK 里的本地副本；属性初值按 spec 自动生成编辑器（开关 / 数值范围 / 枚举），属性多时标题可折叠。

### 二、在米家里「像真的」

- **首页与房间视图**：模拟设备出现在「全屋」和所属房间，带真实设备图，卡片开关直接可控、点得开。计数行按房间分组（组标题带台数、按台数降序、组内按名称排），点组头整组进批量态，长按改名（改成已有房间名即合并两组）。
- **批量操作**：一次改房间、启用/停用、导出、删除（级联清理），改完弹撤销条按 did 还原；拖拽调序也能撤销。
- **详情页与控制面板**：Host API 层直接应答 `getPropertyValues` / `setPropertyValue` / `doAction`；RN 插件详情页本地应答 `callSmartHomeAPI`（`batchdevicedatas` / `prop.get` / `prop.set` / `action` / `getsettingv2`），不再报「数据获取异常」。
- **自动化**：创建自动化时能选到模拟设备，触发条件页、执行动作页按设备**自身 spec** 生成可选项；「不在当前家庭」黄条/灰行/保存失败已放行。
- **系统控制中心也能用**：下拉控制中心点开「融合设备中心」，模拟设备按模块里的在线开关显示，展开卡片不会被云端在线表翻成「设备离线」；离线开关关掉的那台，这里也照样显示离线（与米家 App 语义一致）。原理：融合面板走的是 `control_state` Provider + 云端批量在线接口，模块在这两处补假 did，并守住 `Device#toggleOnline`。防线口径已抽成「核心 2/2（副标题刷新跳过 + 卡片侧改参）· 加强 2/2（属性仓库的两个 `prop.online` 入口）」，体检页按这两栏分别报；501/601/623 三版逐字节码核过，在线态只有四条来源（`Device` 字段 / 属性仓库 / 云端下发 JSON / 首页环境测量的云端 content），本地设备表的 `isOnline` 列不参与，结论与证据在 [`docs/HOOKS.md`](docs/HOOKS.md) 附四十六–附七十九。
- **配置可回滚**：每次保存前自动留一版（保留 3 代，内容没变不刷新），菜单「恢复上一版配置」按时间列出版本整表回滚，恢复后自动重启作用域。

### 三、走米家自己的添加流程

- 「添加设备」页的「发现的设备」用米家原生 `PushBindEntity` 造卡，点进去就是正常的配网向导。
- Wi-Fi 扫描页注入合成结果（SSID 伪装成 `型号点号换横杠_miap_MAC末4`），蓝牙扫描页注入合成 BLE 广播条目，与真设备摆在一起。
- 该能力默认关（全局开关「扫描结果注入」），关掉后已注入的卡片会被撤回。

### 四、不破坏真实设备

- **云同步隔离**：米家下发的设备列表不会冲掉假设备，假 did 也不会被当成家庭成员上报（走保留段并打 `mijiaSimulated` 标记）。
- **钩子失效只降级**：失败的那一组在「实时调试」里标红，真实设备照常可用、可添加，数据行永远不会被删除、过滤或隐藏。

### 五、HA 双向桥接

- 假设备 ↔ Home Assistant 实体**双向同步**：米家面板点开关 → HA 真实设备动作；HA 改实体状态 → 米家面板约 1.5 秒刷新。
- **三个映射入口**：整机自动识别（按型号 spec 一次配齐电源/模式/档位/风速/浓度/童锁）、从 HA 选实体（先选米家属性，再搜实体，自动生成 `entity` 与服务名）、编辑当前配置（把已有 `haMap` 反向展开逐条改）。
- **配完还能改**：档位逐档手选（HA 4 档 ↔ 米家 3 档默认等距挑 1/3/4）；某条实体选错就「改挂实体」，弹窗带类型筛选与搜索；只读数值按量纲自动换算，也能手填倍数。
- 「测试连接」用输入框当前值验证，不必先保存：绿字=通、401=令牌错、404=地址不是 HA、连不上=网络问题。
- 下发按 180ms 合并去抖，连续拖滑条不会把 HA 打爆。
- 多台设备配完想统一核对：更多 → **HA 映射总览**，逐台列出「属性 → 实体」，标出结构有问题的条目（`prop` 要写 `siid:piid`、实体要写 `domain.object_id`、同一台里 `prop` 不能重复），并单独警示被两台设备共用的实体；点任意一行直达那台设备的编辑页。

> 字段全表与写法样例见 [`HA_BRIDGE.md`](HA_BRIDGE.md)。

### 六、小爱语音控制

- Hook 小爱的 `TextView.setText` / `append` 抓 ASR 文本，命中本地口令表后经 `VoiceBridge` 下发 HA service（`switch.turn_on`、`climate.set_temperature` 等）；也支持「本地米家」路线：通过跨进程命令队列让米家借宿主 API 驱动真设备。
- **口令表可生成、可增量维护**：菜单「生成语音指令表」从 HA 实体与中文名生成 `voice.json`；「补齐缺失口令」保留手调过的说法、只追加新目标；「导出可读表」摊成 CSV，改完「导入可读表」导回来，导入前先弹「新增/修改/删除」差异确认。
- **冲突自动消歧**：同一条字面口令落到多台设备时，按「全名补足 → 实体功能词 → 序号」自动改名，生成后还会自检每条口令能否命中自己。
- **模糊匹配**（默认开）：同音近音（除醛仪→除全仪）、中文数字（二十六度→26 度）、全角、空格标点、少量漏字都能命中；动词前置后置等价（「打开除醛仪」＝「除醛仪打开」）。
- **保护闸**：温度数字必须一致、开/关与制冷/制热严格区分、疑问句与否定的不触发、同句出现互斥动作整句放弃。
- **可诊断**：页面实时读调用流水，给出「没抓到语音 / 抓到没命中 / 已下发 2xx」三档结论，并统计模糊命中次数。

### 七、真设备转发（夺舍）

- 场景：米家里已有一台真设备（射频控制器 / 情景开关 / 智能插座…），想再建一台**假的**拿更贴切的界面（比如电动窗帘），操作假设备时把命令转给真设备执行。
- 实现：把 `PropertyParam` / `ActionParam` 里的 did（及可选 siid/piid/aiid）改成真设备的值后放行原方法，走米家自己原生链路下发，不会递归、不被本地状态机吞掉。
- 配置 `extra.forwardDid`（必填）+ 可选 `forwardMap` 数组；留空映射 = 整台透传，只换 did、编号原样。编辑页「选择真设备」按两台设备的 MIoT spec 自动对齐动作编号并填入草稿，逐条核对、可手改。
- **预检与迁移**：保存前校验编号与目标 did（写反、格式错、目标失效当场红字）；真设备重建导致 did 漂移时，按型号+房间找疑似新设备，一键批量替换转发目标。
- 全局开关「绑定真实设备」默认关；关闭时详情页不显示转发选项、真设备采集链整体空转。

### 八、门锁模拟

- 型号设成 `lumi.lock.mcn01` 这类门锁，**没有锁硬件也能把流程走完**：蓝牙已连接应答、虚拟 BLE 外设应答层、添加密码/指纹后跳「添加成功」、用户管理页正常、长按开锁回「解锁成功」。
- 双服务族兼容：小米锁 `0000FF60…`（FF61 写 / FF62 通知 / FF63-FF64 OTA）与老架构 `00000100…`（0101/0102），按通知特征值双族广播。
- 读锁信息按 7 字节布局回「已上锁、电量 100%」；开关锁成功后主动上报锁状态（开锁 `8115 06`、关锁 `8115 05`），不依赖定时器。

### 九、可观测

- **一键体检**：模块生效、配置通道、设备清单、HA 连接、转发目标、别名冲突、动作映射格式、钩子报告、语音口令失效、型号库落后、did 漂移；绿/黄/红分级，红色项点一下直达修复入口。
- **诊断包**：配置 + 钩子报告 + 调用流水 + 语音规则 + 真设备清单 + 环境信息打成一个 JSON；文件、剪贴板、诊断包导出默认脱敏。
- **实时调试**：挂上/跳过/失败统计与失败原因、每台设备每属性的实时值（点一行直接改值）、最近控制调用流水（INJECT / GET / SET / ACTION，入参出参耗时）。

## 怎么用

### 一、安装与首次配置

1. 安装 `米家设备模拟-*.apk`（v390 及以后可原地覆盖升级，更早的安装包需先卸载）。
2. LSPosed → 模块 → 启用「米家设备模拟」。
3. 作用域按需勾选：只用模拟设备勾 **米家**；用小爱语音再加 **超级小爱**（`com.miui.voiceassist`）与 **超级小爱 Proxy**（`com.miui.voiceassistProxy`）；要抓红外码再加 **万能遥控**。
4. 改完点模块菜单 **「重启作用域」**（或手动完全退出这些 App 再打开），下次启动才加载新 Hook。
5. 模块主页状态卡显示三路状态：LSPosed 生效 / 米家注入 / 小爱语音。

> 冷启动米家后整场空白 = MIUI 自启动管控拦住了模块进程。先打开一次模块界面（会广播配置变更），或到安全中心放开本模块的自启动。

### 二、加一台模拟设备

首页「新增设备」→ 型号一栏点「型号库」挑型号（也可手输）→ 选接入类型（Mesh / Zigbee 子设备要选父网关）→ 填家庭与房间 → token / MAC 可点「随机」→ spec 没加载就「在线取 spec」→ 属性初值按 spec 逐项填 → 保存 → 回米家下拉刷新。

首页每行右侧：拖拽条 `≡` 调顺序、开关单独停用、行尾 `⋮` 低频操作（详情 / 复制 / 导出此设备配置 / 属性历史 / 重置状态 / 多选批量操作 / 删除）。

### 三、四个常用场景

- **HA 桥接**：HA → 个人资料 → 安全 → 长期访问令牌；模块 → 更多 → 「HA 连接设置」填 `http://IP:8123`、令牌、轮询间隔（默认 1500ms）→ 测试连接 → 保存；编辑页 → 「HA 映射设置」→ 整机自动识别 → 逐条核对。
- **小爱语音**：先配好 HA 或转发 → 菜单「生成语音指令表」→「查看语音指令表」看口令与效果、配设备别名 → 对小爱说口令（如「打开除醛仪」「主卧空调26度」）→ 回页面看诊断结论。
- **真设备转发**：更多开关里打开「绑定真实设备」→ 打开一次米家首页等 1~2 秒采全设备 → 编辑假设备 → 「三方设备映射」→ 选择真设备 → 核对自动对齐的编号。
- **门锁**：新增设备，型号填门锁型号、接入类型选蓝牙 → 进米家点开这台锁 → 添加密码 / 指纹 → 长按开锁。

### 四、六个全局开关

| 开关 | 作用 |
|---|---|
| 云同步隔离 | 米家下发列表不冲掉假设备（**建议常开**） |
| 扫描结果注入 | 添加设备页 / Wi-Fi 扫描页 / 蓝牙扫描页出现模拟设备（默认关） |
| 面板控制回写并持久化状态 | 详情页操作写入状态机并落盘，重启米家后保持 |
| 绑定真实设备 | 打开后详情页显示「三方设备映射」；默认关，关闭时真设备采集链空转 |
| 详细日志 | 钩子失效时打开，便于定位类名变化 |
| 密码绕过 | 账号安全密码判断层旁路，默认关 |

开关保存后不需要重启米家：配置走 Provider + `notifyChange`，米家各进程会自己热重载。

## 出问题先看这里

1. **更多 → 体检与调试**：先看红项（点一下直达对应设置页）；「挂上 / 跳过 / 失败」全空 = 米家进程没加载模块；「属性实时状态」确认状态机里的值；「最近控制调用」有记录说明米家走到了控制层。
2. 按现象查原因：设备不出现、不联动、语音没反应、保存失败、卡顿、属性空白 → [`docs/FAQ.md`](docs/FAQ.md)。
3. 命令行速查：

```bash
# 米家侧当前读到了什么
adb shell content call --uri content://com.mijia.devicesim.provider/config --method getReport

# 模块自己保留的诊断文件
adb shell run-as com.mijia.devicesim cat files/report.json
adb shell run-as com.mijia.devicesim cat files/calllog.json
```

## 已知边界

- **米家版本**：11.11.501 实测通过；**11.11.601 是逐字节码核过的实验性一档**（v603 起接管，未真机验证全流程）；**11.10.623 属于未混淆锚点那一版，v603–v605 针对 601 的修复对它没有行为变化** —— 在 623 上如果仍遇到场景相关的问题，那不是这几版能修的，需要单独的包来核；钩子按「形状指纹」定位而不是写死混淆类名，小版本升级大概率仍有效，改名后「实时调试」会标出失败组，按 [`docs/HOOKS.md`](docs/HOOKS.md) 补候选。
- **小爱走云端按 did 找设备**，模拟设备没有合法云端 did，所以语音落点只能是 HA 或转发到的真设备；小爱 TTS 改不了，模块成功另用 toast 告知。
- **语音口令表要先生成**：新装或更换 HA 实体后必须点一次「生成语音指令表」，否则喊口令不会命中。
- **门锁安全密码是账号级**：弹的是账号校验页，当前是判断层旁路，不是伪造账号凭证；门锁状态只在长按开锁/关锁成功后上报一次，重读 `0107` 回到「已关门」是设备侧语义。
- **品类限制**：扫地机「设备连接中」是品类级行为，换型号救不了；洗衣机 RN 详情页仍白屏（布局来自云端 DSL，本地没有这份 layout）。
- **融合设备中心控制区实测为准**：v585–v588 已让卡片不再误报离线，并把卡片下发改接到模块状态机（开关、模式键能落状态并同步 HA）；滑条类控件的回显仍以实机表现为准。
- **HA 需可达**：手机要能访问 HA 地址（同局域网或 Tailscale 之类）；转发目标需在线，did 漂移用体检的「漂移迁移」修。
- **扫描注入依赖米家扫描调度被真正触发**；「添加设备」首页那一栏米家自己只渲染第一条（注入的多条在向导页会精确显示当前型号）。
- 不联网伪造云端绑定、不改账号、不碰 token 校验：全部依赖米家本地的列表读取与控制入口。

## 文档

| 文档 | 给谁看 | 内容 |
|---|---|---|
| [`docs/USAGE.md`](docs/USAGE.md) | 使用者 | 更细的使用说明、配置字段、导出格式 |
| [`HA_BRIDGE.md`](HA_BRIDGE.md) | 使用者 | HA 双向桥接字段表与常见映射写法 |
| [`docs/FAQ.md`](docs/FAQ.md) | 使用者 / 排查 | 按现象找原因 |
| [`docs/PRIVACY.md`](docs/PRIVACY.md) | 在意权限的人 | 只申请哪两个权限、数据存哪、网络只去哪、令牌怎么保护 |
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | 改代码的人 | 双进程模型、数据落点、线程模型、热路径缓存、关键不变量、源码地图 |
| [`docs/HOOKS.md`](docs/HOOKS.md) | 改 Hook 的人 | 钩子点清单与形状指纹 |
| [`docs/CHANGELOG.md`](docs/CHANGELOG.md) | 所有人 | 完整版本记录 |
| [`docs/night-check-log.md`](docs/night-check-log.md) | 改 Hook 的人 | 静态自查窗口的逐轮记录（跑了什么、关键数字、结论、下轮建议） |
| [`.qoder/repowiki/`](.qoder/repowiki/zh/content/项目总览.md) | 想一次看全的人 | 仓库 wiki：总览、架构、Hook 挂点、子系统逐层说明（Qoder 生成，随版本手动同步） |
| [`docs/OFFICIAL_API_MAP.md`](docs/OFFICIAL_API_MAP.md)<br>[`docs/VOICE_NLU_RESEARCH.md`](docs/VOICE_NLU_RESEARCH.md)<br>[`docs/THIRD_PARTY_POSSESSION.md`](docs/THIRD_PARTY_POSSESSION.md) | 设计参考 | 官方 API 对齐表、语音模糊指令调研、第三方设备夺舍可行性 |

## 版本历史（本 fork）

最近 5 版；完整记录见 [`docs/CHANGELOG.md`](docs/CHANGELOG.md)，App 内「关于 → 更新日志」读 `app/src/main/assets/changelog.json`。

### 分支与上游 PR

- 开发主线在 `feat/v433-order`；**提交到上游的 PR 用 head 分支 `feat/v558-upstream`**（快进推送，PR [#28](https://github.com/Ctrl-Ling/MIJIA-device-simluate/pull/28) 从 v602 一路覆盖到当前版本）。
- 两条分支的关系：`feat/v558-upstream` 是主线的祖先快照，推送用 `git push origin HEAD:feat/v558-upstream`。fork 上的同名 `feat/v433-order` 早已与本地分叉（远端停在 v587 一带），**不强推**，保持原样。
- 每个版本先在本地出 release 包验收（签名、`check_version_consistency --apk`、单测、`check_hooks_index`），PR 里只推进源码与文档，不带 APK 产物（`app/build/` 已在 `.gitignore`）。

| 版本 | 日期 | 内容 |
|---|---|---|
| v656 | 2026-12-21 | 行首顺序统一成「排序把手 → 设备图 → 名称」（`item_device.xml` 换位、`item_real_device.xml` 新增 `real_drag`）；真实设备也能拖：`SimConfig` 增 `realOrder`/`realNames`（空表不写、缺键即空表），`RealDeviceAdapter` 按 `realRank` 稳定排序并暴露 `moveRow/dids`，`MainActivity.RealReorderCallback` 拖完把「可见顺序」用 `mergeRealOrder` 并回全序后落库，筛着家庭/房间拖也不会挤乱别的房间；真实设备行菜单新增「重命名 / 恢复米家名称」，只改模块显示名 |
| v655 | 2026-12-20 | 两个列表的行首都有设备图了：新增 `ui/RowIcon`（后台解码 + 4MB `LruCache`，取值顺序 换过的图标 → `assets/icons/<model>.webp` 内置包 → `MijiaIcons.iconFor` 云端产品图交 `ModelIconLoader`），`item_device.xml` 加 `device_icon`、`item_real_device.xml` 的 `real_icon` 由「换过才显示」改为恒显示并统一成同一套玻璃砖 + 4dp 内缩；模拟设备行右侧 `online_badge` 整块删掉；`Labels.meta` 增 `showHome/showRoom` 两参、`RealDeviceAdapter.setScope` 同步筛选深度，筛到具体值的那一维不再重复写进第二行 |
| v654 | 2026-12-20 | 模拟设备列表也能按「家庭 / 房间」筛：`page_devices.xml` 的 `sim_panel` 加 `sim_home_scroll`/`sim_room_bar` 两排 chip（复用真实设备的 `realChip` 与 32dp 玻璃丸），`MainActivity.bindSimScopeChips` 从 `cfg.devices` 去重取家庭与房间、按 `DeviceOrder.Layout` 的 `homeRank`/`roomRank` 排序，`DeviceAdapter.matches` 前置两级过滤，`reloadKey` 带上两个 id；只有一个家庭 / 一个房间时对应行自动收起 |
| v653 | 2026-12-20 | 真实设备可编辑（只改本地显示）：真实设备行点击弹菜单，`RealIconHook` 挂 `Device#getIcon()`/`#getLogo()` 在取值处回答 did→图标映射（假 https → `IconDrawHook` → 本地 `content://`），`CardSizeHook` 的读侧改走 `cardSizeOverride` 让 `realCardSizes` 压过真机 comFlag；两套映射都存 `config.json` 的 `realIcons`/`realCardSizes`，不写宿主库与云端 |
| v652 | 2026-12-20 | 修「v651 之后房间多时还是划不动」：v651 依赖 `HorizontalScrollView` 的 `OnTouchListener` 在 `ACTION_DOWN` 里 `requestDisallowInterceptTouchEvent(true)`，但 chip 行里每颗 chip 都是可点的 `TextView`，DOWN 先被子 View 消费，行自己的 `onTouch` 从不执行，监听等于没挂。改为在 `TabSwipeLayout.onInterceptTouchEvent` 的 `ACTION_DOWN` 做命中判定：`hitsHorizontalScroller` 递归遍历可见子树，落点落在 `canScrollHorizontally(±1)` 的 View（含 `HorizontalScrollView`、横向列表）上就置 `blocked`，整段手势不接管、不跟手 |

## 环境与兼容性

| 项 | 要求 / 实测 |
|---|---|
| 系统 | Android 9.0（API 28）及以上；实测 HyperOS（Android 17） |
| 框架 | LSPosed；作用域要勾米家，语音还要勾超级小爱相关进程 |
| 米家 | 11.11.501 实测通过（11.10.623 / 11.9.705 也验证过） |
| Home Assistant | 任意 2023 之后的版本，只需 REST API + 长期访问令牌 |
| 编译 | JDK 17 + Gradle 8.2（AGP 8.2.0），离线依赖，仓库不带 `gradlew` |

## 构建与发版

```bash
export JAVA_HOME=<你的 JDK 17 目录>
export MIJIA_SIM_KS_PASS='<签名口令>'

gradle :app:bumpVersion -Psuffix=release --offline --no-daemon   # 版本进位（与 assemble 分开跑）
gradle :app:assembleRelease --offline --no-daemon                # 产物：build/release/米家设备模拟-<versionName>.apk
```

- **签名**：本机 `keystore/mijia-sim-release.p12`（alias `mijia-sim`，RSA 4096），该目录已被 `.gitignore` 排除，干净 clone 需自行放入，否则 `assembleRelease` 会失败；口令只从环境变量 `MIJIA_SIM_KS_PASS` 或 `-PksPass` 传入，不入库。
- **证书指纹**：`30de2d8612a847920d76c373fdd3a52fd418c17ce00a297a5ed5e765579c37d6`，装包前可用 `apksigner verify --print-certs` 核对。
- **版本号**：只在 `app/version.properties`，由 `bumpVersion` 自动进位，不要手改 `build.gradle`。
- **编译坑**：`res/values`、`res/menu` 下不要留 `.bak` 文件（AAPT2 会报错）；`tools/gen_catalog.mjs`、`gen_names.mjs` 依赖被忽略的 `hookapk/` 目录，重跑型号库生成时需自行放入米家 APK。

## 开源署名

基于 [Ctrl-Ling/MIJIA-device-simluate](https://github.com/Ctrl-Ling/MIJIA-device-simluate) fork，保留原作者署名与开源许可；HA 桥接、小爱语音 Hook、真设备转发、门锁模拟、体检与诊断包为本 fork 新增。