<!--
  Author: Ctrl-Ling
  Last Modified By: Ctrl-Ling
  Last Modified At: 2026-12-16 07:55:00 +08:00
-->

# 架构说明

写给要改这个模块的人。看完应该能回答三个问题：**代码跑在哪两个进程里**、**配置和状态到底存在哪**、**改一处会不会踩到别的约定**。

## 一句话架构

LSPosed 把模块注入米家进程，拦米家的「设备列表 / 详情面板 / 属性读写 / 语音 / 扫描」入口，用本地登记表 + 本地状态机应答；模块自己的界面进程只做编辑与诊断，两边靠一个 `ContentProvider` 读写同一批 JSON 文件通信，**没有常驻服务、没有 socket、没有数据库**。

## 两个进程

| | 米家进程（被注入） | 模块界面进程 |
|---|---|---|
| 包名 | `com.xiaomi.smarthome` | `com.mijia.devicesim` |
| 职责 | 应答设备列表/卡片/面板/语音/扫描注入/门锁流程；跑 HA 轮询与真设备转发 | 配置增删改查、HA 映射编辑、语音口令生成、体检与诊断包导出 |
| 关键代码 | `hook/`（58 个 Hook）、`bridge/`（HA 与转发）、`voice/`、`core/DeviceStateStore`（进程内状态缓存） | `ui/`（37 个界面类）、`core/ConfigRepository`（配置缓存） |
| 何时启动 | 米家启动即注入，随米家退出 | 用户打开模块 App |
| 状态缓存 | `DeviceStateStore.sState`（属性实时值，本进程权威） | 不持有状态，需要就读 Provider |

两条硬规矩：

1. **界面进程绝不自持一份状态**。它读写 `state.json` 原文再写回，写完由 Provider `notifyChange`，米家进程自己重载。历史上两份缓存各自改各自的，导致「卡片开了详情页没开」。
2. **米家进程里的任何 Hook 都必须能安全失败**。所有 `hook/*` 的入口都是 try/catch 包住、失败只记日志，绝不把异常抛回米家，否则整个 App 崩。

## 数据落点

Provider 的根目录是**模块 App 的私有目录** `getFilesDir()`（不是米家目录），文件名与用途：

| 文件 | 内容 | 写方 | 读方 |
|---|---|---|---|
| `config.json` | 设备清单 + 全局开关 + HA 地址/令牌（唯一数据源） | 界面（`ConfigRepository`） | 两边 |
| `state.json` | 每台假设备的属性实时值 | 界面、米家进程 | 两边 |
| `calllog.json` | 最近控制调用流水（谁在什么时候写了什么） | 米家进程 | 界面「实时调试」 |
| `history.log` | 属性历史，append-only 一行一个采样点 | 米家进程 | 界面回放 |
| `rooms.json` / `homes.json` | 米家侧房间与家庭登记（30 秒缓存 + ContentObserver 失效） | 米家进程 | 界面 |
| `realdevs.json` | 米家账号里的真设备清单（转发目标来源） | 米家进程 | 界面 |
| `voice.json` / `voicecmd.json` | 语音别名、口令表 | 界面 | 小爱进程 |
| `report.json` | 最近一次体检结果 | 界面 | 界面 |
| `specs/` | 型号 spec 缓存（按型号一文件） | 两边 | 两边 |
| `ircap.json` | 万能遥控抓到的红外波形 | 万能遥控进程 | 界面 |
| `cmd.json` / `cmdack.json` | adb 控制命令与回执 | shell / 米家进程 | shell |

另外每个进程自己的 `files/` 下还有一份**镜像文件**（`mijia_devicesim_config.json` / `mijia_devicesim_state.json`），只在读不到 Provider 时兜底使用。镜像永远只反映「确实从 Provider 读到过的值」——写失败的值不许进镜像，否则界面和列表会读到两代不同的快照。

## 进程间协议

- 入口：`provider/ConfigProvider`，`exported="true"`（米家、小爱、万能遥控都在各自进程里调）。
- 鉴权：按 `getCallingUid()` 校验包名白名单（模块自身、米家、四个小爱相关包、万能遥控、`com.android.shell`）。白名单外的 App 读写一律拒绝——因为 `config.json` 里带 HA 长期令牌。
- 脱敏：system uid（1000）读配置时令牌被抹成空串，导出的诊断包同样打码。
- 变更通知：写成功 `notifyChange`，米家侧的 watchdog 300ms 内重载，这是「改完配置米家立刻生效」的唯一通道。

## 两条典型链路

**面板上点一下开关**

1. 米家详情页/卡片走 `HostApiPanelHook` / `SpecPanelHook` / RN 属性 hook，最终都落到 `DeviceStateStore.write()`。
2. `write()` 更新进程内状态 → 按需记脏键并调度落盘 → 记一条调用流水 → 调 `HaBridge.onPropertyWritten()`。
3. `onPropertyWritten()` 按该属性的映射决定下发：布尔量（开关/模式）**0ms** 直接下发，数值量留在 180ms 合并窗里取最后一次（拖亮度不会打十几条命令）；没有映射就早退，不留「立牌」。
4. 首页卡片同步靠 `CardPropSyncHook` 把值写回米家卡片 bean。

**HA 状态变化回到米家**

1. 轮询线程 `POLL_QUEUE`（独占单线程，不和命令抢）按「映射用到的实体集合」取状态：实体少就逐个取 `/api/states/<id>`，多才退回全量 `/api/states`。
2. 连接读完响应体后交回 JDK keep-alive 池（不 `disconnect`），下一轮省掉 TCP/TLS 握手。
3. 值比对后写 `state.json` 并 notify，米家进程重载；卡片刷新时 `CardPropSyncHook` 用「版本闸 + 值身份缓存」判断要不要扫属性表。

## 线程模型

| 池 / 线程 | 用途 | 约束 |
|---|---|---|
| `HaBridge.POOL`（2 线程） | HA 命令、实体清单、探针 | 不要在里做 UI 等待 |
| `HaBridge.POLL_QUEUE`（1 线程） | 状态轮询 | 独占，避免命令把轮询堵住 |
| `HaBridge.sWriteHandler` | 属性下发合并窗 | 布尔 0ms，数值 180ms |
| `ConfigRepository.SAVE_QUEUE`（1 线程） | 配置落盘 | 串行保序；调用方用 `saveAsync` + 回调 |
| `Bg`（`core/Bg`） | 界面侧零散后台 IO | 界面里不要再裸 `new Thread` |
| 主线程 | 只允许：改控件、改内存模型、读已缓存的数据 | 跨进程读整份 state/config 一律不许 |

## 热路径与缓存

这些缓存都是「按身份/按版本失效」，不是按时间过期，所以不会读到旧值：

| 场景 | 缓存 | 失效方式 |
|---|---|---|
| 每帧读卡片设备 did | `DeviceListHook.didOfBean`（弱引用表） | bean 被回收即失效 |
| 每帧扫卡片属性表 | `CardPropSyncHook.needSweep`（写序号 + map 身份） | 状态机写一次就变 |
| 属性键 `3:1` ↔ `prop.3.1` | `Consts.propKey` / `parseKey` | 键空间有限，超 512 清空重建 |
| spec 属性/动作查找 | `MiotSpec` 索引 | spec 对象生命周期内不变 |
| haMap 规则解析 | 按设备实例缓存 | 设备对象替换即失效 |
| 房间/家庭/真设备清单 | 30 秒缓存 + ContentObserver | 配置变更即时失效 |
| 语音口令表 | 2 秒短缓存 | 生成/编辑后主动作废 |

## 关键不变量

1. 写 `state.json` 只走 Provider，写成功才更新镜像。
2. 路由互斥：一台设备开了真设备转发就不走 HA，也不写本地状态机。
3. 保存失败必须让用户看见；内存态不回滚，但要让用户知道「米家那边没生效」。
4. 界面线程不做跨进程整文件读写（v571–v582 陆续收口的重点）。
5. 所有 Hook 入口 try/catch，失败只记日志。
6. 诊断流水「一条命令一条记录」，但高频只读路径（每帧）只在详细日志开启时记。
7. 配置 schema 变更必须写迁移（`SimConfig` 的 `version` 字段 + `ConfigRepository` 迁移分支），老用户升级不能丢设备。
8. `versionCode` / `versionName` 只在 `app/version.properties`，由 `bumpVersion` 生成。

## 源码地图

| 包 | 文件数 | 行数 | 放什么 |
|---|---|---|---|
| `hook/` | 58 | ~23k | 米家侧全部注入点：列表、卡片、面板、语音、扫描、门锁、红外 |
| `ui/` | 37 | ~20k | 模块界面：首页、编辑页、型号库、语音页、体检页、调试页 |
| `core/` | 51 | ~11k | 配置、状态机、spec、Channel、常量、日志、工具 |
| `bridge/` | 15 | ~7.9k | HA 桥接（`HaBridge`）、真设备转发、自动映射 |
| `voice/` | 13 | ~4.2k | 小爱语音解析、口令匹配、NLU 兜底 |
| `provider/` | 1 | ~1.2k | 跨进程唯一的读写入口 |
| `logic/` | 13 | ~0.8k | 纯函数（可 JVM 单测）：匹配、分组、冲突消歧 |

## 加一个新 Hook 的检查单

1. 用**形状指纹**定位（类名/参数类型/返回值），不要写死混淆名，见 [`HOOKS.md`](HOOKS.md)。
2. 入口 `try/catch(Throwable)`，失败只在「实时调试」里留痕。
3. 需要读配置 → `ConfigRepository.current()`；需要读状态 → `DeviceStateStore`；**不要**直接读文件。
4. 涉及主线程高频调用：先掂量有没有缓存可加（见上表）。
5. 新增可观测点 → 用 `CallLog.record`，别自己拼日志文件。
6. 补一条 JVM 单测（能抽纯函数就抽到 `logic/`），跑 `gradle :app:testDebugUnitTest :app:verifyLogic`。