# 宿主与 MIoT 协议对照

<cite>
**本文档引用的文件**
- [OFFICIAL_API_MAP.md](file://docs/OFFICIAL_API_MAP.md)
- [THIRD_PARTY_POSSESSION.md](file://docs/THIRD_PARTY_POSSESSION.md)
- [MiioCode.java](file://app/src/main/java/com/mijia/devicesim/core/MiioCode.java)
- [MiotSpec.java](file://app/src/main/java/com/mijia/devicesim/core/MiotSpec.java)
- [SpecRepository.java](file://app/src/main/java/com/mijia/devicesim/core/SpecRepository.java)
- [HaAutoMapper.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java)
- [HostApiPanelHook.java](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java)
- [DeviceListHook.java](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java)
- [README.md](file://README.md)
</cite>

## 目录

1. [引言](#引言)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [详细组件分析](#详细组件分析)
6. [依赖分析](#依赖分析)
7. [性能考量](#性能考量)
8. [故障排查指南](#故障排查指南)
9. [结论](#结论)
10. [附录：对照表](#附录对照表)

## 引言

本文档是「宿主与 MIoT 协议对照」专项说明，目标是把小米 IoT 开发者文档里的公开能力、米家 App（宿主）内部实现，以及本模块的 Hook/本地替代三者一一对齐。核心动机是：**当米家升级导致宿主 API 变更时，能按这张表逐项回归，避免「哪条链路挂了全靠猜」**。

需要理解的关键前提有三点：

- **「宿主」**指 `com.xiaomi.smarthome` 里的真实类或方法，其混淆名随版本变化，因此本模块不写死类名，而是用「形状指纹」（方法名 + 参数个数 + 返回类型）定位挂点。
- **`caseMap` / `enumMap` / `autoDetectFromEntities`** 属于 HA 桥接侧的规则表达面：前者负责「哪个实体 → 哪些 did/model 规则」，后者负责枚举值双向翻译。它们最终由 `HaBridge` 消费，并产出可直接落盘的 `haMap` JSON。
- **「本地替代」**指官方云端不存在的能力（例如属性历史 SDS、固件检查、设备百科），本模块用 `state.json` 或本地状态机就地实现官方语义，界面行为看起来和真设备一致。

## 项目结构

本模块以包为单位分层组织，与「官方 API → 宿主 → 模块」的三层关系严格对应：

| 包 | 职责 | 对应层级 |
| --- | --- | --- |
| `core` | 协议常量（`MiioCode`）、MIoT spec 解析（`MiotSpec`）、spec 仓库（`SpecRepository`）、设备状态存储、日志与配置通道 | 协议层 / 数据层 |
| `hook` | Xposed Hook 挂点：Host API、RN 插件、设备列表、房间、自动化、蓝牙/WiFi 扫描页等 | 注入层 |
| `bridge` | `HaBridge` / `HaAutoMapper` / `ForwardBridge` 等桥接逻辑 | 协议转换层 |
| `logic` | 纯逻辑：风扇档位计划、门铃 IR 命令、错误码、序列生成器等 | 业务逻辑层 |
| `ui` | 调试面板、设备编辑、型号库、语音规则 | 界面层 |
| `voice` | 小爱口令识别、别名消歧、语音规则持久化 | 扩展能力层 |
| `provider` | ContentProvider 提供 spec/清单给宿主进程读取 | 跨进程通信 |

```mermaid
graph TB
    subgraph "外部"
        Mijia["米家 App<br/>com.xiaomi.smarthome"]
        Cloud["小米云网关"]
        HA["Home Assistant"]
    end

    subgraph "模块注入层"
        Hooks["hook/*<br/>Xposed 钩子集合"]
        HostApi["HostApiPanelHook<br/>Host API 层应答"]
        RnStub["RnCloudStub / RnDeviceCallStub<br/>RN 插件桥"]
    end

    subgraph "协议转换层"
        Bridge["bridge/*<br/>HaBridge / HaAutoMapper"]
        Mapper["HaAutoMapper<br/>entity→did/model 映射"]
    end

    subgraph "数据与协议层"
        Miio["MiioCode<br/>miIO 应答码"]
        Spec["MiotSpec<br/>离线 catalog/specs 解析"]
        Store["DeviceStateStore / DeviceHistory<br/>本地状态与历史"]
        Repo["SpecRepository<br/>model→spec 查询"]
    end

    Mijia --> HostApi
    Mijia --> RnStub
    Mijia --> Hooks
    Hooks --> Bridge
    Bridge --> Mapper
    Bridge --> Store
    Store --> Spec
    Repo --> Spec
    Miio --> RnStub
    Cloud --> RnStub
    HA --> Bridge
```

**图表来源**
- [HostApiPanelHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L1-L200)
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)
- [MiioCode.java:1-75](file://app/src/main/java/com/mijia/devicesim/core/MiioCode.java#L1-L75)
- [SpecRepository.java:1-180](file://app/src/main/java/com/mijia/devicesim/core/SpecRepository.java#L1-L180)

**章节来源**
- [README.md:1-120](file://README.md#L1-L120)
- [OFFICIAL_API_MAP.md:1-94](file://docs/OFFICIAL_API_MAP.md#L1-L94)

## 核心组件

### 《OFFICIAL_API_MAP.md》整体结构解读

该表是本模块所有 Hook 的「回归主索引」，共分为 10 个区块（设备生命周期、房间/家庭、属性读写/事件、定时/自动化、网络配置、固件/耗材/百科、安全/密码、方言/应答规范、本轮 15 点落地状态）。每一行遵循统一约定：

| 列 | 含义 |
| --- | --- |
| 官方能力 | 小米 IoT 开发者文档里的公开能力名，如 `miIO.restore`、`getPropertyValues`、`on_time` |
| 宿主实现（已知） | 米家内对应的类/方法；括号内注明易变字段（如 `(名字随版本)`、`(11.10.703 固件接口改成 void + Callback)`） |
| 模块 Hook / 实现 | 本模块的 Hook 类名与文件名，指向具体挂点或本地实现 |
| 说明 | 关键行为备注，含「本地替代」标记、默认开关策略、节流参数等 |

**「本地替代」的含义**：当某功能在云端无实时能力（例如设备百科详情、SDS 属性历史、OTA 检查），模块就地实现官方语义——读从 `DeviceStateStore` / catalog 取数，写写入本地状态机，回标准成功码。页面看到的体验与真设备无异，但实际数据不经过云。

**逐列细节**：

- **官方能力列**：以米家公开 API 命名，部分条目标注了语义（如 `miIO.restore` 代表「删除/解绑设备」语义），这决定了本模块必须覆盖的请求形态。
- **宿主实现列**：包含大量版本号注释，例如 `11.10.623`、`11.10.703`、`11.9.705`、`11.11.501`。这些注释是后续定位兼容性问题的第一手线索——如果 Hook 失败，先看这一列的方法名或签名是否被改过。
- **模块 Hook 列**：每个条目都精确到类 + 文件路径（通过 markdown link 指向源码），方便升级后直接打开对比 diff。
- **说明列**：集中记录了「默认关」「需显式开关」「只观测不拦截」「降级策略」等运行期行为，是判断某条链路是否生效的关键。

**章节来源**
- [OFFICIAL_API_MAP.md:1-94](file://docs/OFFICIAL_API_MAP.md#L1-L94)

## 架构总览

下图展示一次典型的「假设备属性控制」请求，在宿主的 Host API 层如何被本模块接管：

```mermaid
sequenceDiagram
    participant UI as "米家详情页 UI"
    participant Panel as "HostApiPanelHook"
    participant Store as "DeviceStateStore"
    participant Code as "MiioCode"
    participant RN as "RnCloudStub"

    UI->>Panel: getPropertyValues(did)
    Panel->>Store: 查询本地状态
    Store-->>Panel: {siid:piid: value}
    Panel-->>UI: 原回调返回
    Note over Panel: 命中 simDid → 本地取值，非假设备放行

    UI->>Panel: setPropertyValue(did, siid=2, piid=1, value=true)
    Panel->>Store: write() 落状态 + 落盘
    Store->>Store: 合并去抖 400ms
    Store-->>Panel: 成功
    Panel-->>UI: code=0（MiioCode.OK）

    UI->>RN: batchdevicedatas / prop.set (callSmartHomeAPI)
    RN->>Code: 拼装应答码
    Code-->>RN: -70xxx 失败码 或 OK
    RN-->>UI: RN 通道统一码
```

**图表来源**
- [HostApiPanelHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L1-L200)
- [MiioCode.java:1-75](file://app/src/main/java/com/mijia/devicesim/core/MiioCode.java#L1-L75)
- [OFFICIAL_API_MAP.md:40-75](file://docs/OFFICIAL_API_MAP.md#L40-L75)

## 详细组件分析

### `MiioCode` 协议字对照

`MiioCode` 是本模块统一使用的 miIO 应答码工厂，它把散落在各 Hook 里的字面量收敛为一处。**任何新出现的错误码都应优先加到此处**，而不是在各 Hook 里手写负数。

常用字段及其在本模块中的解析位置与用途：

| miIO 字段 | 解析位置 | 用途 |
| --- | --- | --- |
| `miotDID` | `MiioCode.echoDid` + RN 两条通道 | 应答 did 必须与请求 did 一字不差地回显；不一致时退化为请求 did，防止跨设备泄漏 |
| `code` | `isFailure(code)`、`failure()` | 成功 `0` / 已接受 `1` / 失败 `-70xxxyzzz` |
| `dps` | 各 Hook 的入参对象（`PropertyParam` / `ActionParam`） | 属性键与值载体，本模块只校验键合法性，值交给 `MiotSpec.coerce` 归一 |
| `manufacturer` | `DeviceCatalog.detailFields` / 百科走 catalog | 作为百科详情回退键的一部分 |
| `product` | 同上 | 同上 |
| `key` | `SpecKeys` + `ForwardAligner` | 转发/HA 对齐统一用语义键，不按私有枚举 |
| `version` | 版本探测 / `Consts` | 与米家版本号比对，决定兼容分支 |
| `siid` | `validId(siid)`、`validProp/sAction` | 必须是数字且非负，范围 `0 ~ 1_000_000` |
| `piid` | 同上 | 同上，字符串形式一律视为非法 |
| `aiid` | `validAction(siid, aiid)` | 动作 id，同样受 `1_000_000` 上界约束 |

**驱动离线 catalog/specs 匹配与 spec 下发的流程**：

```mermaid
flowchart TD
    Start(["收到 dps 请求"]) --> CheckDid["checkDid 判定是否为本模块设备"]
    CheckDid -->|否| PassThrough["原样放行到米家原生链路"]
    CheckDid -->|是| ParseSiidPiid["解析 siid/piid/aiid"]
    ParseSiidPiid --> IdValid{"siid/piid/aiid 均为数字且<=1M ?"}
    IdValid -->|否| BuildFail["MiioCode.failure() 构造 -70xxxyzzz"]
    IdValid -->|是| FetchSpec["SpecRepository.forModel(model)"]
    FetchSpec --> SpecFound{"找到本型号 spec ?"}
    SpecFound -->|否| OfflineFallback["按缺失处理：页面空白而非假控件"]
    SpecFound -->|是| Coerce["MiotSpec.coerce 按 type/value-range 归一值"]
    Coerce --> WriteStore["DeviceStateStore.write 落本地状态机"]
    WriteStore --> ReturnOk["回 MiioCode.OK = 0"]
    BuildFail --> ReturnFail["返回失败码"]
    OfflineFallback --> ReturnFail
    PassThrough --> End(["结束"])
    ReturnOk --> End
    ReturnFail --> End
```

**图表来源**
- [MiioCode.java:1-75](file://app/src/main/java/com/mijia/devicesim/core/MiioCode.java#L1-L75)
- [MiotSpec.java:1-200](file://app/src/main/java/com/mijia/devicesim/core/MiotSpec.java#L1-L200)
- [SpecRepository.java:1-180](file://app/src/main/java/com/mijia/devicesim/core/SpecRepository.java#L1-L180)

**章节来源**
- [MiioCode.java:1-75](file://app/src/main/java/com/mijia/devicesim/core/MiioCode.java#L1-L75)
- [MiotSpec.java:1-200](file://app/src/main/java/com/mijia/devicesim/core/MiotSpec.java#L1-L200)
- [SpecRepository.java:1-180](file://app/src/main/java/com/mijia/devicesim/core/SpecRepository.java#L1-L180)
- [OFFICIAL_API_MAP.md:78-94](file://docs/OFFICIAL_API_MAP.md#L78-L94)

### `HaAutoMapper` 到宿主属性的映射面

`HaAutoMapper` 是「HA 实体能力 → 米家属性」的反向映射器，纯逻辑、不碰网络和 Android，便于单测覆盖。

#### `caseMap`：实体 → did/model 规则

`caseMap` 在源码中体现为 `HaEntity` + `Proposal` 的组合：

- `matchModel`：按 `extra.model` 字段精确匹配目标模型，命中才把该实体的能力下放到对应 `did/model`。
- `matchName` / `matchRoom` / `matchHome`：依次按设备名、房间名、家庭名做条件过滤；多条件之间是「全部满足」关系。
- `matchDid`：限定只在特定 did 的设备上生效，适合一台机器有多台同型号子设备的场景。
- 每条规则最终落盘为 `haMap[]` 中的一条，字段包括 `prop`、`entity`、`attr`、`on`/`off`、`numService`+`numAttr`、`actionService`+`actionPayload`、`enumMap`、`numScale`、`numOffset`、`read` 等。

这些规则由 `HaBridge` 在收到属性写/动作调用时逐项尝试匹配，**第一条命中即生效**。

#### `enumMap`：枚举类型属性处理

枚举通过 `Slot` 一行一行的「米家值 ↔ HA 值」对照表来表达：

| Slot 字段 | 含义 |
| --- | --- |
| `mi` | 米家侧数值（spec 枚举值的原始序号） |
| `miLabel` | 人类可读标签 |
| `options` | 该实体中可作为映射目标的 HA 值集合（如 `hvac_modes` / `fan_modes` / `swing_modes`） |
| `ha` | 当前选中的 HA 值（空串 = 未选） |
| `ignored` | 该条被用户忽略 |
| `inferred` | HA 值是推断出来的，不是从 spec 文本直接匹配到的 |
| `tier` | 这条是「比例折算」出的档位（无极值反投到 HA 离散档） |

`Proposal.enumMapOfSlots()` 会把这些选中项拼成 `"米家值:HA值,..."` 字符串写入 JSON。当枚举双向对不上时，`round` 开关启用最近一档兜底。

#### `autoDetectFromEntities` 整机识别流程与 `syncGuard` 限流

`autoDetectFromEntities` 的核心入口是 `proposeDevice(MiotSpec spec, List<HaEntity> all)`：

1. 先筛出 spec 中可读/可写的属性，排除电池电量与连接态。
2. 用 `candidateDomains(spec)` 粗筛 HA 实体域（`light` / `climate` / `fan` / `select` / `lock` / `cover` / `media_player` / `sensor`），把 2000 多条压到几十条。
3. 对池子里的实体取「最常见实体 id 前缀」（`sharedPrefix`），优先匹配同一台设备下的多个实体，避免把邻居设备的电源配进来。
4. 两两计算契合分 `pairScore` = domainFit + nameScore，分数 ≥ 10 的进入候选集，再按分数降序排序。
5. 贪心分配：**一个属性只留一条、一个实体只用一次**，解决净化器这类「一个设备被拆成七八个实体」的冲突。
6. 对没有现成分支的规则走 `fallbackRule`，仅读/布尔/枚举/数值四类分别生成只读规则、`turn_on`/`turn_off`、`select_option`、`set_value` 规则。
7. 输出 `DevicePlan`，含可直接写进 `haMap` 的 JSON 与「没认出对应实体」的注意事项。

关于限流：模块在多个位置使用 `syncGuard` / 防抖机制（如 `DeviceListHook` 的 `refreshRealDevsFamilyDebounced` 用 `ScheduledFuture` 取消上一次任务，延迟 1500ms；启动推迟 3000ms），确保不会在米家主线程上做重活，也不会因频繁 did 名单变化反复同步重算。

**章节来源**
- [HaAutoMapper.java:1-200](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1-L200)
- [HaAutoMapper.java:1500-1837](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1500-L1837)
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)

### 权限补充（三方拥有者契约）

`THIRD_PARTY_POSSESSION.md` 描述的是第三方应用持有权限与本模块的关系，核心是「假设备夺舍真设备」场景：**操作假设备时，把米家参数对象里的 `did` 改成真设备的值，然后放行米家原生链路**——因为此时 did 已是真 did，其余 Hook 的「是不是假设备」判断一律为否，自动放行，不会递归、也不会被本地状态机吞掉。

与本模块关系最密切的三类权限/能力：

| 权限/能力 | 与本模块的关系 | 缺失影响 |
| --- | --- | --- |
| `android.permission.INTERACT_ACROSS_USERS_FULL` | 模块与宿主跨进程通信、跨用户访问 Provider 所需；诊断包/配置/清单均走此能力 | 无 root 环境下配置通道不可用，模块功能大面积退化 |
| 语音相关广播 | `VoiceBridge` / `DelayedVoiceRunner` / `VoiceCmdExecutor` 接收 ASR 结果并下发 HA 或本地米家指令 | 小爱语音控制完全失效，仅保留界面手动控制 |
| 无障碍辅助类能力 | 抓取系统级文本（如小爱 `TextView.setText` / `append`），用于命中本地口令表 | 无法通过系统弹窗抓词，只能靠已配置的口令表 |

**Hook 依赖关系**：

- `HaBridge` / `HaAutoMapper` 的转发链**不需要**上述权限即可工作（纯内存逻辑）；只有「真设备转发」在最终放行时需要宿主本身具备相应权限。
- 语音链路依赖无障碍能力抓取文本，若权限被回收，语音命中率为 0，但其他 Hook 不受影响。
- 移除或降级后的总体影响是**降级而非崩溃**：模块设计原则是「任何 Hook 失效只降级」，失败组在「实时调试」中标红，真实设备绝对不受影响。

**章节来源**
- [THIRD_PARTY_POSSESSION.md:1-112](file://docs/THIRD_PARTY_POSSESSION.md#L1-L112)

## 依赖分析

本模块对宿主的依赖集中在两处：**Host API 层**（`XmPluginHostApi` 及其实现类）与 **RN 插件层**（`MIOTServiceModuleCore.callSmartHomeAPI`）。两者都是弱依赖——找不到类就记一条 `SKIP`，不影响真设备。

```mermaid
classDiagram
    class HostApiPanelHook {
        +install(lpparam) void
        +hookClass(impl) void
        +hookMethodSafe(clazz, name, callback) void
        -OTA_NONE XC_MethodHook
        -DESC XC_MethodHook
        -GET_VALUES XC_MethodHook
        -SET_VALUE XC_MethodHook
        -DO_ACTION XC_MethodHook
    }

    class DeviceListHook {
        +install(lpparam) void
        +reseedAndRefresh() void
        +refreshRealDevsFamilyDebounced() void
        -scheduleStartupRealDevsWork() void
        -restoreRealDevsFromDisk() void
        -seedForwardDidFromConfig() void
    }

    class HaAutoMapper {
        +candidateDomains(spec) Set~String~
        +proposeDevice(spec, entities) DevicePlan
        +propose(spec, entity) List~Proposal~
        +fallbackRule(entity, prop) Proposal
    }

    class MiioCode {
        +OK int
        +ACCEPTED int
        +validId(id) boolean
        +validProp(siid, piid) boolean
        +validAction(siid, aiid) boolean
        +failure(siid, piid, code) int
        +isFailure(code) boolean
        +echoDid(requestDid, responseDid) String
    }

    class MiotSpec {
        +urn String
        +model String
        +services List~Service~
        +findProp(siid, piid) Prop
        +findAction(siid, aiid) Action
        +allProps() List~Prop~
        +coerce(prop, input) Object
        +clampFloat(prop, v) double
        +defaultValue(prop) Object
    }

    class SpecRepository {
        +forModel(ctx, model) MiotSpec
        +forModelOnline(ctx, model) MiotSpec
        +hasLocal(ctx, model) boolean
        +describe(ctx, model) String
        +importSpec(ctx, model, json) boolean
        +deleteSpec(ctx, model) boolean
    }

    HostApiPanelHook --> MiioCode : "使用应答码"
    HostApiPanelHook --> DeviceStateStore : "读写本地状态"
    DeviceListHook --> SpecRepository : "查询 spec"
    HaAutoMapper --> MiotSpec : "按 type/评论识别米家属性"
    HaAutoMapper --> Proposal : "产出 haMap 条目"
    MiotSpec --> SpecRepository : "spec 仓库"
    SpecRepository --> MiioCode : "错误码校验"
```

**图表来源**
- [HostApiPanelHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L1-L200)
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)
- [HaAutoMapper.java:1-200](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1-L200)
- [MiioCode.java:1-75](file://app/src/main/java/com/mijia/devicesim/core/MiioCode.java#L1-L75)
- [MiotSpec.java:1-200](file://app/src/main/java/com/mijia/devicesim/core/MiotSpec.java#L1-L200)
- [SpecRepository.java:1-180](file://app/src/main/java/com/mijia/devicesim/core/SpecRepository.java#L1-L180)

**章节来源**
- [OFFICIAL_API_MAP.md:1-94](file://docs/OFFICIAL_API_MAP.md#L1-L94)
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)

## 性能考量

本模块在多个维度做了针对性优化，直接影响稳定性：

| 优化点 | 实现方式 | 收益 |
| --- | --- | --- |
| 冷启动推迟 | `REALDEV_STARTUP_DELAY_MS = 3000ms`，首帧之后才跑真设备恢复 | 避免开屏卡顿 |
| 切家庭防抖 | `REALDEV_REFRESH_DEBOUNCE_MS = 1500ms`，用 `ScheduledFuture` 取消上一次任务 | 一次切家庭几十次 did 名单变化只算一次 |
| 属性写合并 | `HaBridge.onPropertyWritten` 180ms 合并，`DeviceStateStore` 400ms 落盘 | 滑条连发只发最后一次 |
| 历史采样 | 按秒采样，上限 1000 条/185 天 | 避免 IO 风暴 |
| spec 负缓存 | `sMissing` 记录确认没有的型号，不再重复 IPC | 设备列表 getter 每帧调也不放大开销 |
| spec 并发缓存 | `ConcurrentHashMap` 缓存 model→spec | 避免重复解析 |
| 真设备串行队列 | `SingleThreadScheduledExecutor` 保证恢复/重算/回写串行 | 不会出现写竞态 |

**章节来源**
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)
- [SpecRepository.java:1-180](file://app/src/main/java/com/mijia/devicesim/core/SpecRepository.java#L1-L180)
- [OFFICIAL_API_MAP.md:78-94](file://docs/OFFICIAL_API_MAP.md#L78-L94)

## 故障排查指南

**Hook 定位原则**：模块把所有 Hook 分组管理，`GROUP` 常量（如 `"device-list"`、`"home-dids"`、`"hostapi"`、`"plugin-api"`）是调试时的第一入口。`HookReport` 会记录每个组的挂载数量与跳过原因。

**常见症状与对策**：

| 现象 | 可能原因 | 排查位置 |
| --- | --- | --- |
| 详情页点击无反应 | Host API 层 Hook 未命中（类名被改） | `HostApiPanelHook.install` 的 SKIP 日志 |
| OTA 红点仍存在 | `checkFirmwareUpdate` 等方法签名已变 | `OTA_NONE` 挂点数量报告 |
| 百科详情空白 | catalog 缺少该型号的 `detailFields` | `HostApiPanelHook.DESC` |
| 真设备列表中看不到射频控制器 | 未在首次首页刷新时被采到，或 did 段冲突 | `DeviceListHook.restoreRealDevsFromDisk` |
| 转发未生效 | `forwardDid` 填错，或用了 9 开头的假 did | 调用流水 `op=EVENT note=forward-bridge` |
| 属性值不更新 | 被 `syncGuard` 防抖拦截，或 `enumMap` 未配对 | 实时调试 > 调用流水 |
| 语音无反应 | 无障碍权限被回收或口令表未生成 | `VoiceBridge` 调试结论 |

**排查步骤**：

1. 打开「实时调试」，查看 Hook 命中/跳过/失败统计，失败组会标红并附带 `HookUtil.shortMsg(t)`。
2. 导出诊断包（配置 + 钩子报告 + 调用流水 + 语音规则 + 真设备清单 + 环境信息），发给维护者。
3. 检查 `CallLog` 中 `op=EVENT note=forward-bridge` 的行：有记录说明已下发到真设备，问题在真设备侧；没记录则检查 `forwardDid` 格式和目标 did。

**章节来源**
- [THIRD_PARTY_POSSESSION.md:60-112](file://docs/THIRD_PARTY_POSSESSION.md#L60-L112)
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)
- [HostApiPanelHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L1-L200)

## 结论

本文档建立了三层对照体系：**官方能力**（小米公开 API）→ **宿主实现**（米家 `com.xiaomi.smarthome` 内部类/方法）→ **模块 Hook / 本地替代**。三条执行路线（HA 桥接、真设备转发、本地状态机）互斥，排查任何问题第一步永远是判断它走了哪条。

关键结论：

- `MiioCode` 是唯一统一的 miIO 应答码入口，所有新错误码都应加在这里，而不是在各 Hook 手写负数。
- `HaAutoMapper.caseMap` 通过 `matchModel`/`matchName`/`matchRoom`/`matchHome` 把 HA 实体落到具体 did/model，`enumMap` 用 `Slot` 表格完成枚举双向翻译，`autoDetectFromEntities` 用全局贪心分配解决「一个属性只留一条、一个实体只用一次」。
- 三方权限（跨用户交互、语音广播、无障碍辅助）主要影响语音与转发能力；移除后模块整体降级而不崩溃。
- 兼容性原则是「按形状指纹定位、失败只降级」——Hook 偏移时用 `GROUP` + 方法名 + 参数个数三件套定位，补丁只需替换返回值/入参解析逻辑，无需重写整个类。

## 附录：对照表

下表汇总关键条目的「宿主 API / 所属进程 / 本模块 Hook 位置 / 数据流向 / 备注」五列信息。

| 宿主 API | 所属进程 | 本模块 Hook 位置 | 数据流向 | 备注 |
| --- | --- | --- | --- | --- |
| `getPropertyValues` / `setPropertyValue` / `doAction` | 米家宿主 `XmPluginHostApi` | `HostApiPanelHook`（`getPropertyValues`、`setPropertyValue`、`doAction`、`batchGetDeviceProps`、`getDeviceProp`、`callMethod`） | 读→`DeviceStateStore` 取数；写→落状态机→HA 合并下发→历史采样 | 稳定（方法名混淆不动），无需 root |
| `batchGetDeviceProps` | 同上 | `HostApiPanelHook` | 批量属性读 → 本地状态机 | 属性批量聚合 |
| `getDeviceProp` | 同上 | `HostApiPanelHook` | 单属性读 → 本地状态机 | 详情页同步缓存 |
| `callMethod` | 同上 | `HostApiPanelHook` | 动作/设置 → 本地接受 | 插件方法派发 |
| `checkFirmwareUpdate` / `checkOTA` / `getNewFirmware` / `getFirmwareUpdateInfo` / `queryFirmwareUpdate` | 同上 | `HostApiPanelHook.OTA_NONE` | 统一回 null（无新固件） | 稳定，按可选挂点，签名变仍可用 |
| `getDeviceDesc` / `getDeviceDescription` / `getDeviceIntroduction` / `getDeviceWiki` | 同上 | `HostApiPanelHook.DESC` | 本地 catalog 详情字段 → 页面 | 缺省回「名字（型号）」 |
| `removeDevice`（`Home#removeDevice` / `DeviceManager#removeDevice`） | 米家宿主 | `DeviceRemovalHook` + `MainActivity.confirmDelete` | 写墓碑 → 确认后清本地配置 | 带「关联自动化会失效」提示 |
| `resetDevice`（`StateBridge`） | 模块自实现 | `StateBridge.resetDevice` / `DeviceStateStore.resetDevice` | 清状态 + 采样节流表 | 本地替代 |
| `Home#getDids` / `getDeviceList` / `getAllDevices` / `getDevices` / `getDeviceListV2` / `getSmartHomeDevices` | 米家宿主 | `DeviceListHook` | 真设备行不过滤；假 did 追加进集合 | **稳定**（按方法名 + 结构特征定位，不写死混淆类名） |
| `Home#getRoomList()` | 同上 | `HomeRoomDeviceHook` / `HomeScope.captureHome` | 推 homes.json 给界面选房间 | — |
| `Room#getDids()` | 同上 | `RoomDidsHook` | roomId 优先匹配，roomName 兜底 | 房间改名不断链 |
| `RescanWifiV2Activity` 网格适配器 | 同上 | `ScanPageHook` | SSID = 型号(`.`→`-`) + `_miap` + MAC末4位 | 本地替代 |
| `ScanChooseBluetoothDeviceV2` | 同上 | `BleScanPageHook` | 注入 `BleDeviceGroup` + authType（锁=1、Mesh=5、普通 BLE=3） | 本地替代 |
| `MIOTServiceModuleCore.callSmartHomeAPI`（`batchdevicedatas` / `prop.get` / `prop.set` / `action`） | RN 插件层 | `RnCloudStub` | 统一 `MiioCode` 应答码 | 稳定（RN 固定调用名） |
| `verifyLockPassword`（`MIOTServiceModuleCore#verifyLockPassword`） | 米家宿主 | `LockPasswordBypass` | 仅模拟 did | **默认关闭**，需开关 `persist.mijia.lockpw=1` |
| `PaymentCheckPasswordActivity` 失败回调 | 米家宿主 | `SecurityPasswordBypass` | 安全密码弹窗 bypass | **默认关闭**，需 `persist.mijia.secpwd=1` |
| `on_time`（云端定时任务） | 小米云网关 | `LocalTimers` + `LocalTimerRunner` | 北京时间、分钟精度，存 `SimDevice.extra["timer.n"]` | **本地替代** |
| 自动化场景保存（`t5n.OooOooo` / `x0p.OooO0OO`） | 米家宿主 | `SceneCreateLocalHook` / `SceneListLocalHook` / `SceneMenuLocalHook` | 就地判成功并在列表补行 | 本地替代 |
| 自动化能力 2.0 元数据 | 控制台「自动化配置」 | `SceneTcaSeedHook` / `SceneTcaDataHook.synthesize` | 按设备自身 spec 现造触发/条件/动作条目 | did/sa_id/payload_json 均为模拟设备自己的 |
| `miIO.restore` 语义（删除/解绑设备） | 小米云网关 / 宿主 | `DeviceRemovalHook` + `syncRemovedFromHost` | 墓碑 → 反向同步清理 | 双向联动 |
| 属性历史（SDS） | 小米云网关 | `DeviceHistory.java` + Provider `/history` | 按秒采样，单设备 1000 条/185 天 | **本地替代** |
| 小爱 `TextView.setText` / `append` | 安卓系统 + 小爱宿主 | `XiaoaiTextHook` + `VoiceBridge` | 抓 ASR 文本 → 匹配口令 → 下发 HA 或本地米家 | 依赖无障碍辅助能力 |

**稳定性标注说明**：

- **稳定**：使用 `XposedHelpers.findMethodByReflect` 的形状匹配（方法名 + 参数个数 + 返回类型），或按 `instance()` 动态发现实现类；即使类名混淆也能命中。
- **无需 root**：Host API 与 RN 插件层均在宿主进程内运行，Hook 由 LSPosed 注入，不要求 root。
- **是否需要 root**：读取 `/data/user_de/0/com.xiaomi.smarthode...` 等宿主私有目录、写入 Provider 外部的文件需要 root；模块通过 ContentProvider 封装了必要读写。
- **是否与云端冲突**：本地替代（OTA 检查、百科、定时、属性历史）会**替代**云端响应，因此这些能力在云端无数据时仍可正常显示；但若同时开启「云同步隔离」开关，则假设备不会被上报为家庭成员，避免与云端账号数据冲突。

**迁移与兼容性提示**：

当米家升级导致某宿主 API 变更时，建议按以下步骤定位与打补丁：

1. **定位挂点**：查看 `HookReport` 中对应 `GROUP` 的挂载数量与 `SKIP` 原因。`HostApiPanelHook`、`DeviceListHook` 都会在挂载失败时输出具体类名与方法名。
2. **确认变更**：对照 `OFFICIAL_API_MAP.md` 的「宿主实现（已知）」列的版本注释，确认是该方法名被改名、还是签名（参数个数/返回类型）被改动。
3. **调整形状指纹**：若方法名变了，修改 `hookOnClass(...)` 中的名称数组；若签名变了，调整 `HookSniper.Shape.of(...)` 的占位参数。
4. **验证**：重新运行，确认 `HookReport` 中该组数量为预期值，且 `实时调试` 里该 Hook 不再标红。
5. **打补丁原则**：优先不改逻辑、只改定位。如果方法签名彻底改变（例如 `void + Callback` 变成普通返回），优先沿用「可选挂点」模式（`hookOnClassOptional`），有就挂、没有只记 SKIP。

**官方 API 与三方拥有者之间的取舍原则**：

- **优先保真设备**：任何 Hook 的失败不得影响真设备的添加与展示，真设备数据行永远不被删除、过滤或隐藏。
- **优先保用户体验**：云端无能力的地方用本地替代补齐，让假设备界面与真设备一致（百科、OTA、属性历史、定时）。
- **优先保转发正确性**：「真设备转发」一旦开启，操作不再写本地状态机、不走 HA 下发；转发链路与 HA 桥接是两条独立通道，二者不能同时生效于同一台设备。
- **高敏感能力默认关闭**：门锁密码绕过、账号安全密码绕过默认关闭，必须由用户在设置中显式开启。这是为了降低误操作造成的物理后果风险。
- **迁移时优先向下兼容**：旧配置（`devices.bak.1.json`~`devices.bak.3.json` 保留 3 代）可一键回滚；新增字段尽量有默认值，避免出现「加载失败整份配置丢失」的情况。

**章节来源**
- [OFFICIAL_API_MAP.md:1-94](file://docs/OFFICIAL_API_MAP.md#L1-L94)
- [THIRD_PARTY_POSSESSION.md:1-112](file://docs/THIRD_PARTY_POSSESSION.md#L1-L112)
- [HostApiPanelHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L1-L200)
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)
- [MiioCode.java:1-75](file://app/src/main/java/com/mijia/devicesim/core/MiioCode.java#L1-L75)