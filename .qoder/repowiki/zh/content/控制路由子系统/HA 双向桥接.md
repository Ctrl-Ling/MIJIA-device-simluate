# HA 双向桥接

<cite>
**本文引用的文件 **
- [HaBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java)
- [HaAutoMapper.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java)
- [HaEntity.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaEntity.java)
- [HaHttp.java](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java)
- [SimConfig.java](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java)
- [DeviceStateStore.java](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java)
- [XposedEntry.java](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java)
- [HostApiPanelHook.java](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java)
- [DeviceListHook.java](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java)
- [EchoGate.java](file://app/src/main/java/com/mijia/devicesim/logic/EchoGate.java)
- [HA_BRIDGE.md](file://HA_BRIDGE.md)
- [ha.json.example](file://ha.json.example)
</cite>

## 目录
1. [引言](#引言)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [关键组件详解](#关键组件详解)
6. [依赖关系分析](#依赖关系分析)
7. [性能考量](#性能考量)
8. [故障排查指南](#故障排查指南)
9. [结论](#结论)

## 引言

「HA 双向桥接」把米家 App 里的模拟设备与 Home Assistant 的实体串成一条双向通道：在 HA 里改状态，约 1.5 秒内米家面板能刷新；在米家面板点开关，HA 里的真实设备跟着动作。该桥接是纯旁路逻辑，所有网络失败都被吞掉，绝不阻断米家的真设备链路。

这条通道由三层拼装而成：配置与 HTTP 出口（`SimConfig` + `HaHttp`）、两条数据路径的主调度器（`HaBridge`），以及自动映射器（`HaAutoMapper`）。接入点集中在 `XposedEntry` 的模块启动阶段、设备详情页的 Host API 层、以及米家读设备列表时。

## 项目结构

桥接相关代码按职责分为四个包：

| 包 | 职责 |
|---|---|
| `bridge` | `HaBridge` 调度器、`HaAutoMapper` 整机识别、`HaEntity` 实体快照 |
| `core` | `HaHttp` HTTP 唯一出口、`SimConfig` 全局配置、`DeviceStateStore` 状态机 |
| `hook` | `XposedEntry` 启动入口、`HostApiPanelHook` 属性写/动作触发、`DeviceListHook` 轮询挂载点 |
| `logic` | `EchoGate` 回环防护纯函数 |

```mermaid
graph TB
    X["XposedEntry<br/>bootstrap()"] --> HB["HaBridge.init()"]
    HB --> SC["SimConfig<br/>config.json"]
    HB --> HH["HaHttp.open()"]
    HB --> DS["DeviceStateStore<br/>applyRemote()"]
    HB --> AG["EchoGate<br/>回环防护"]
    HP["HostApiPanelHook<br/>onPropertyWritten / onAction"] --> HB
    DL["DeviceListHook<br/>pollThrottled()"] --> HB
    AM["HaAutoMapper<br/>整机识别"] --> HB
    HB --> HE["HaEntity"]
    HB --> AM
```

**图表来源 **
- [XposedEntry.java:120-150](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L120-L150)
- [HaBridge.java:505-520](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L505-L520)
- [HostApiPanelHook.java:350-450](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L350-L450)
- [DeviceListHook.java:1-40](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L40)

**本节来源**
- [HaBridge.java:1-100](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1-L100)
- [XposedEntry.java:1-80](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L1-L80)

## 核心组件

### 连接初始化：`HaBridge.init()`

`init(ctx)` 只在进程生命周期中被调用一次，内部先查 `sInited` 防止重复加载，再走 `reloadConfigIfChanged()` 把全局配置拉进静态字段。这个方法是 `XposedEntry.bootstrap()` 的第一个桥接调用点。

配置解析优先级为：**App 内配置 > `ha.json` 兜底**。判定逻辑是：

1. 从 `ConfigRepository.current()` 取 `SimConfig`；若 `haEnabled == true` 且 `haBaseUrl` 非空，则视为「来自 app」。
2. 若来自 app：把 `haToken`、`haPollMs` 写入 `sEnabled`、`sBaseUrl`、`sToken`、`sPollMs`，并把最小轮询间隔钳制到 500ms，默认 1500ms。
3. 否则读 `/data/local/tmp/mijia_devicesim/ha.json`，读取 `enabled`、`baseUrl`、`token`、`pollMs` 四个键，未命中即关闭同步。
4. 用指纹字符串 `fromApp|url|token|pollMs` 或 `file|lastModified|none` 做去重，同值不反复重载。
5. 重载完成后清空 `sLastPoll` 并清零退避计数，避免带着旧失败状态继续等。

`ha.json.example` 展示了兜底文件的标准形状：`enabled`、`baseUrl`、`token`、`pollMs`。

| 配置项 | 来源位置 | 说明 |
|---|---|---|
| `haEnabled` | `config.json` 顶层 | 总开关，false 时 `HaBridge` 完全静默 |
| `haBaseUrl` | `config.json` 顶层 | 如 `http://192.168.1.10:8123`，空串表示未配置 |
| `haToken` | `config.json` 顶层 | 长期访问令牌 |
| `haPollMs` | `config.json` 顶层 | 轮询间隔毫秒，最小 500，默认 1500 |
| `enabled` | `ha.json` | 兜底开关 |
| `baseUrl` | `ha.json` | 兜底地址 |
| `token` | `ha.json` | 兜底令牌 |
| `pollMs` | `ha.json` | 兜底间隔，默认 1500 |

**本节来源**
- [HaBridge.java:505-595](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L505-L595)
- [SimConfig.java:110-150](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L110-L150)
- [ha.json.example:1-6](file://ha.json.example#L1-L6)

### `onPropertyWritten()` 与 `onAction()` 调用链

这两个方法是由 `HostApiPanelHook` 在米家侧接受一次本地控制后调用的下行入口。

- `HostApiPanelHook.SET_VALUE` 拦截 `setPropertyValue(...)`：对假设备写成功、回显 `stored` 值之后，把 `siid:piid` 和 value 交给 `HaBridge.onPropertyWritten(ctx, did, siid, piid, value)`。
- `HostApiPanelHook.DO_ACTION` 拦截 `doAction(...)`：对假设备写成功后，直接调 `HaBridge.onAction(ctx, did, siid, aiid)`。

```mermaid
sequenceDiagram
    participant HP as "HostApiPanelHook"
    participant DSS as "DeviceStateStore"
    participant HB as "HaBridge"
    participant HH as "HaHttp"
    participant HA as "Home Assistant"

    HP->>DSS: write(dev, siid, piid, value)
    DSS-->>HP: stored
    HP->>HB: onPropertyWritten(did, siid, piid, value)
    Note over HB: 180ms 主线程延迟 + generation 覆盖
    HB->>HB: ruleFor(dev, siid:piid)
    alt caseMap
        HB->>HA: 打开命中的实体、关闭其余 case
    else bool / enum / number
        HB->>HH: POST /api/services/...
        HH-->>HB: HTTP code
        HB->>DS: applyRemote() 不回写 HA
    end
    HB-->>HP: 回调 success
```

**图表来源 **
- [HostApiPanelHook.java:350-450](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L350-L450)
- [HaBridge.java:848-915](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L848-L915)
- [HaBridge.java:1244-1275](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1244-L1275)

#### `onPropertyWritten()` 的 180ms 去抖合并

这是整条路径上的关键节流点：

1. 以 `did|siid:piid` 作为槽位，每次写入生成递增 `gen` 并存入 `sWriteGen`。
2. 通过 `sWriteHandler` 在主线程上 `postDelayed(..., 180)` 排队，窗口期内再次写入只会升级 `gen`。
3. 回调执行时比较当前 `gen` 是否仍等于自己：若已被新值覆盖则直接丢弃，只保留最后一次有效值。
4. 真正下发前才调用 `markLocalWrite()` 立牌，早退分支不会留下永不失效的防抖牌。

这样做的好处是 RGB / 色温滑条拖动一次会连续发几十次写命令，逐条 POST 会把 HA 和米家主线程拖慢，中间值也没有意义；180ms 内合并后只发一条最接近用户最终意图的值。

**本节来源**
- [HaBridge.java:848-890](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L848-L890)
- [HostApiPanelHook.java:350-420](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L350-L420)

#### `onAction()` 的动作下发

`onAction()` 处理的是按钮类动作（翻转、模式切换）：

1. `reloadConfigIfChanged()` + `ready()` 双重校验。
2. 优先取 `siid:aiidN` 对应规则，其次取 `prop=*` 默认规则，最后回退旧单映射字段 `haActionService` / `haOn`。
3. 服务名缺省时回落到 `domainOf(eid) + ".turn_on"`。
4. `actionPayload` 按 JSON 原样展开合并进 `entity_id` 所在 payload。
5. 最终统一走 `postService()` 拼接 `/api/services/` 路径。

**本节来源**
- [HaBridge.java:1200-1250](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1200-L1250)
- [HostApiPanelHook.java:430-480](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L430-L480)

### Rule 规则与 `simDevice.extra.haMap` 数组

每条规则是一个 `Rule` 对象，解析自设备 `extra.haMap` 字段（一个 JSON 数组字符串）。解析过程对每个可选字段设置明确默认值，缺失字段的规则会被跳过。

| 字段 | 类型 | 必填 | 默认值 | 语义 |
|---|---|---|---|---|
| `prop` | String | 是 | — | 假设备属性 `siid:piid`，如 `2:1`、`2:4`、`4:7` |
| `entity` | String | 是 | — | HA 实体 id |
| `attr` | String | 否 | `""` | 从 HA attributes 取值，不填则读 `state` |
| `on` / `off` | String | 否 | `""` | 布尔服务；留空则按 entity domain 自动拼 `turn_on`/`turn_off` |
| `numService` | String | 否 | `""` | 数值下发服务，如 `climate.set_temperature` |
| `numAttr` | String | 否 | `""` | 数值下发参数名 |
| `actionService` | String | 否 | `""` | 动作服务名 |
| `actionPayload` | String | 否 | `""` | 额外参数的 JSON 字符串 |
| `enumMap` | String | 否 | `""` | `米家整数:HA字符串,...` |
| `caseMap` | String | 否 | `""` | 米家枚举 → 多 HA 开关互斥组 |
| `numOffset` | double | 否 | `0d` | 数值偏移 |
| `numScale` | double | 否 | `1d` | 数值缩放，≤0 时按 1 |
| `read` | boolean | 否 | `true` | `false` 表示 HA→米家不回写这条 |
| `enumRound` | boolean | 否 | `false` | 枚举↔百分比最近档吸附 |
| `modeResetFan` | boolean | 否 | `true` | 切模式/开机重置风速 |
| `modeResetFanValue` | String | 否 | `""` | 指定复位用的米家档位整数 |

`ruleFor(SimDevice dev, String propKey)` 先做精确匹配 `siid:piid`，找不到再返回 `prop` 为空或 `*` 的默认规则，保证一条设备可以有一条公共降级规则。

**enumMap 的关键约定：第一条 = on 对应值**

`EnumOnOff.serviceOf()` 与门锁场景共用这一约定：当同时配了 `on` / `off` 而没配 `numService` / `numAttr` 时，`enumMap` 中匹配到的第一项对应 `on` 服务，其余全部走 `off`。因此门锁必须把期望回写的 `unlocked` 放在最前（米家 0 = 未锁）。

**caseMap 的互斥编排**

`casesOf(map)` 把 `值=实体[|开服务][|关服务],...` 拆成 `Case` 列表。写入时查找命中的 `miValue`，对该 Case 发开、对其余 Case 发关；未命中的值则把整个组全关。带第 4 段参数的 Case（如 select 没有 turn_off）在别档位命中时不发关，避免向 `select` 发不存在的 `select.turn_off` 被 HA 拒收。

**本节来源**
- [HaBridge.java:100-210](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L100-L210)
- [HaBridge.java:210-260](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L210-L260)

### 米家→HA 的值分发路径

`onPropertyWrittenNow()` 拿到 Rule 后按以下顺序分派：

1. **caseMap 分支**：`value instanceof Number` 且 `caseMap` 非空，按 `Math.round()` 得到的米家整值查找 Case，命中则发其 `on` 服务、其余发 `off`；未命中则把组内全部关断。
2. **布尔归一化**：支持 Boolean、String 的 `on/off/true/false/1/0`、Number 的 0/1。仅对「映射为该属性」且确实有 on/off 服务、或目标 domain 属于 on/off 家族、且没有 `numService` 的情况才当作布尔值转换。
3. **布尔下发**：`bool ? onService : offService`，缺省自动补 `domain + .turn_on/.turn_off`，payload 只包含 `entity_id`。
4. **枚举下发**：`isEnum && value instanceof Number`，经 `haEnum()` 转成 HA 字符串；若没配 `numService` / `numAttr` 但配了 `on` / `off`，走 `EnumOnOff.serviceOf()` 按第一项命中选择 `on` 或 `off`，否则跳过并清牌。
5. **数值下发**：`mi * numScale + numOffset`，结果是整数就压成 long，否则保持 double。
6. 每一步失败都走 `clearLocalWrite()`，保证不会因为早退留下永不过期的防抖牌。

```mermaid
flowchart TD
    Start(["onPropertyWrittenNow"]) --> LoadRule["ruleFor(dev, siid:piid)"]
    LoadRule --> HasMapping{"有映射？"}
    HasMapping -->|否| Clear1["clearLocalWrite()"] --> End([结束])
    HasMapping -->|是| Mark["markLocalWrite()"]
    Mark --> CaseCheck{"caseMap 且为数字？"}
    CaseCheck -->|是| CaseDispatch["按 miValue 开/关互斥组"]
    CaseCheck -->|否| BoolTry["尝试归一为布尔"]
    BoolTry --> IsBool{"是布尔？"}
    IsBool -->|是| PostBool["POST turn_on / turn_off"]
    IsBool -->|否| IsEnum{"enumMap 且为数字？"}
    IsEnum -->|是| EnumDispatch["haEnum() 转字符串<br/>numService 或 on/off"]
    IsEnum -->|否| IsNum{"值为 Number？"}
    IsNum -->|是| NumDispatch["value*scale+offset"]
    IsNum -->|否| Clear2["clearLocalWrite()"]
    PostBool --> ModeFan["模式联动测风速重置"]
    EnumDispatch --> ModeFan
    NumDispatch --> ModeFan
    ModeFan --> End
    CaseDispatch --> End
    Clear1 --> End
    Clear2 --> End
```

**图表来源 **
- [HaBridge.java:876-1060](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L876-L1060)

**本节来源**
- [HaBridge.java:876-1060](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L876-L1060)

### HA→米家 轮询路径与去重

`pollThrottled(ctx)` 挂在 `DeviceListHook` 上，只要米家在读设备列表就会被调，因此轮询跑在米家进程内，不怕 MIUI 杀掉模块进程。

流程要点：

1. 先用 `effectivePollGap()` 判断距上次轮询的时间；不足间隔直接返回，从而让节流真正生效。
2. 进入后才 `reloadConfigIfChanged()`，避免每次 getter 都做一次配置指纹比对。
3. `ready()` 不通过则直接放弃。
4. `sLastPoll = now`，然后 `doPoll(ctx, "poll", false)`。
5. `doPoll()` 用 `AtomicBoolean sPolling` 串行化：已有请求在飞时，手动触发会置 `sRefreshQueued`，回来后再补一次；`manual=true` 的请求无论成功失败都记诊断行。
6. 指数退避：`sFailStreak <= 0` 用 `sPollMs`；失败后依次 3s、10s、30s、60s；成功一次立即清零恢复常速。
7. 手动触发另有 `refreshNow()`，忽略 `sPollMs` 但自身有 700ms 合并。

```mermaid
flowchart TD
    Start(["pollThrottled(ctx)"]) --> Now{"now - sLastPoll < gap?"}
    Now -->|是| Return([直接返回])
    Now -->|否| Reload["reloadConfigIfChanged()"]
    Reload --> Ready{"ready()?"}
    Ready -->|否| Return
    Ready --> Tick["sLastPoll = now"]
    Tick --> Poll["doPoll(reason=poll, manual=false)"]
    Poll --> Lock{"sPolling CAS(OK)?"}
    Lock -->|否| CheckManual{"manual?<br/>queue refresh"} --> Exit([结束])
    Lock -->|是| GET["GET /api/states"]
    GET --> Code{"code == 200?"}
    Code -->|否| Fail["markHaFail()<br/>recordHa()"] --> Exit
    Code -->|是| Build["byId(entity_id)<br/>遍历启用设备 rulesOf()"]
    Build --> Loop{"每条约 r.read?"}
    Loop -->|否| Next([下一条规则])
    Loop -->|是| Apply["valueFromState()"]
    Apply --> Stale{"staleEcho()?"}
    Stale -->|是| Skip([跳过回写])
    Stale -->|否| Write["DeviceStateStore.applyRemote()"]
    Write --> Changed("changed++")
    Changed --> Next
    Next --> Done["记录 Bean 刷新"]
    Done --> Exit
```

**图表来源 **
- [HaBridge.java:596-690](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L596-L690)
- [HaBridge.java:690-840](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L690-L840)

**本节来源**
- [HaBridge.java:596-700](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L596-L700)
- [HaBridge.java:690-840](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L690-L840)

### 回环防护：`EchoGate` 与 `applyRemote()`

同一 `did|key` 可能产生两条冲突写入：用户在米家改完，随后 HA 还没更新，轮询读到旧的 off 就会盖掉用户的操作。`EchoGate` 用纯函数描述这张防抖牌应如何落、何时撤。

`shouldGuard(hasHaMapping, haEnabled)` 只在既配置了 HA 映射、又启用了 HA 时才参与拦截——纯模拟设备永不拦，避免误伤。

`decide(guardValue, guardCreatedAt, haValue, haChangedMs, nowMs, maxAgeMs)` 的核心语义：

- **硬上限最先**：牌过期即 RELEASE，杜绝无映射 / 下发失败 / 实体永不更新时牌永久挂着导致用户第二次被拦截。
- **有时间戳**：若 `haChangedMs` 晚于牌的建立时间，说明 HA 已确认更新，RELEASE；更早则为 BLOCK。
- **没有时间戳**：退回值比较，相等则 RELEASE，不等则 BLOCK。

`sameValue()` 做了布尔/数值/字符串三类归一：Boolean 直比；Number 差值小于 0.0001 视为相等；其余走 `equalsIgnoreCase` 的字符串比较。`asBoolean()` 兼容 `on/off/true/false/1/0` 以及 0/1 转布尔。

`applyRemoteSafe()` 是 `pollNow()` 写入状态机的统一入口，先过 `staleEcho()`，放行才调 `DeviceStateStore.applyRemote()`。由于 `applyRemote()` 本身不回调 HA，所以不会产生二级回声。

**本节来源**
- [EchoGate.java:1-72](file://app/src/main/java/com/mijia/devicesim/logic/EchoGate.java#L1-L72)
- [HaBridge.java:596-650](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L596-L650)
- [HaBridge.java:730-780](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L730-L780)
- [DeviceStateStore.java:1-80](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L1-L80)

### 选实体与服务名生成、枚举转换与特殊 domain

**实体域提取**：`domainOf(entityId)` 按第一个 `.` 截取，找不到则回退到 `homeassistant`。

**服务路径拼接**：HA REST 的服务端点是 `/api/services/domain/service`，而配置里填的是点分隔的 `domain.service`。`servicePath()` 把第一个点换成斜杠；如果已经带斜杠就不重复转换。

**数值与枚举转换**：

- `haEnum(map, value, round)`：把米家整数转成 HA 字符串，`round=true` 时对精确值匹配的条目找不到时回退数值最近的一档。
- `miEnum(map, value, round)`：反向，把 HA 字符串反查成米家整数；同样支持最近档。

**select / input_select 特殊处理**：

- `select.*` / `input_select.*` 没有 `turn_on` / `turn_off`，主状态就是选项字符串。这类属性靠 `enumMap` 双向对值 + `numService = select.select_option` / `numAttr = option` 实现。
- `enumMap` 中的字符串必须和 HA 的 `options` 一字不差（大小写不敏感、整串比较）。
- `input_select.*` 自动使用 `input_select.select_option`。

**lock 特殊处理**：`lock.lock` / `lock.unlock` 不带参数，只能靠 `enumMap` 第一条命中 `on`、其余走 `off`。只配 `on`/`off` 不配 `enumMap` 虽然能开锁，但状态不会回显。

**caseMap 互斥组的多实体开关编排**：同一个 `prop` 可把多个 HA 开关编排成互斥组，选中哪一项就开该项、其余关闭。选中的实体同时负责提供时间戳（命中的 case 实体而非规则主实体）。

**本节来源**
- [HaBridge.java:1060-1160](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1060-L1160)
- [HaBridge.java:1160-1198](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1160-L1198)

### 整机自动识别器 `HaAutoMapper`

`HaAutoMapper` 的目标是让用户只需选一次 HA 实体，就能一次性产出整套 `haMap`。它不碰网络和 Android，是一个纯逻辑模块，因此有完整的单元测试覆盖。

**输入与输出**：

- 输入：当前型号的 MIoT spec + 一条 HA 实体（attributes 完整带回）。
- 输出：一组 `Proposal`，可直接序列化进 `haMap`，字段与 `HaBridge.Rule` 一一对应。

**识别原则**：

- 按 spec 的 type 语义段（property 后面那段）+ comment 识别米家属性，不按 `siid:iid` 硬编码，因为不同型号的 `siid` 排布不一样。
- 按 HA domain + attributes 识别能力，服务名与参数名按 domain 固定表生成。
- 枚举用 spec 的 value-list 与 HA 的 `hvac_modes` / `fan_modes` / `swing_modes` 对表，中英文按同义词归一。
- 数值按 spec 的 value-range 与 HA 的量纲折算：亮度用 `brightness_pct` 避开 0-255，音量用 0.01，温度 1:1 并夹在温区内。
- 识别不了的能力不静默生成错规则，标成 NEEDS_CHOICE 由界面默认不勾选。

**候选状态 `Status`**：

| 状态 | 含义 |
|---|---|
| `OK` | spec 与 HA 能力一一对应，可直接用 |
| `NEEDS_CHOICE` | 枚举有缺口 / 档位靠推断 / 需要换实体，必须用户确认 |
| `UNSUPPORTED` | HA 完全没这个能力，只展示原因 |

**候选模型 `Proposal` 关键字段**：

| 字段 | 说明 |
|---|---|
| `prop` | 源 `siid:piid` |
| `entity` | 源实体 |
| `propName` | 属性名 |
| `attr` | 读 attributes 键 |
| `on` / `off` | 开关服务 |
| `numService` / `numAttr` | 数值下发 |
| `enumMap` | 枚举对照结果 |
| `numScale` / `numOffset` | 数值折算 |
| `round` | 比例折算时写 `enumRound=true` |
| `readOnly` | 只读同步 |
| `supported` | false = 能力对不上 / 缺字段 |
| `status` | OK / NEEDS_CHOICE / UNSUPPORTED |
| `slots` | 枚举对照表 |
| `title` / `detail` / `warning` | 界面对话文案 |

**`candidateDomains(spec)` 预筛**：根据 spec 中出现过的属性种类粗筛可能需要的 domain，目的是一次把两千多条实体压到几十条，能否对上仍由 `propose` 逐条算，宁可多放几个 domain 也不漏掉有用的。

**枚举槽位 `Slot`**：记录 `mi`、`miLabel`、HA 可用值集合 `options`、当前选中 `ha`，以及这条是否推断出来 (`inferred`)、是否是比例折算出的档位 (`tier`)、是否被忽略 (`ignored`)。`enumMapOfSlots()` 按未忽略槽位组装成 `米家值:HA值,...`。

**本节来源**
- [HaAutoMapper.java:1-160](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1-L160)
- [HaAutoMapper.java:160-200](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L160-L200)

### 请求示例与错误码

#### HA→米家 单向（读方向）

HA 状态通过 `GET /api/states` 全量拉回，由 `pollNow()` 按 `entity_id` 建索引后逐项回写。示例形态如下：

| 场景 | 方向 | 说明 |
|---|---|---|
| `climate.set_hvac_mode` | 米家→HA | 枚举规则，`numService` + `numAttr=hvac_mode` |
| `climate.set_fan_mode` | 米家→HA | 模式联动后的自动风重置 |
| `fan.turn_on` / `fan.turn_off` | 米家→HA | 风扇域自动拼 |
| `select.select_option(option=智能)` | 米家→HA | `select.*` 下拉，`numService` + `numAttr=option` |
| `select.select_option(option=睡眠)` | 米家→HA | 同上，字符串必须与 `options` 一字不差 |
| `number.set_value(value=N)` | 米家→HA | `numService` + `numAttr=value` |
| `switch.turn_on` | 米家→HA | 布尔域自动拼 |
| `lock.unlock` / `lock.lock` | 米家→HA | 依靠 `enumMap` 第一项定 `on`，其余定 `off` |
| `input_select.select_option(option=X)` | 米家→HA | 同理，自动用 `input_select.select_option` |
| HA 改 lock | HA→米家 | state 为 `locked`/`unlocked` 反查成 1/0 |

#### HA→米家 双向示例

| 请求 | 路径 | 正文片段 | 预期行为 |
|---|---|---|---|
| `GET` | `/api/states` | 空 body | 返回实体数组，`state` 或 `attributes` 驱动状态机 |
| `POST` | `/api/services/climate/set_hvac_mode` | `{"entity_id":"climate.xxx","hvac_mode":"heat"}` | 枚举规则把 `"heat"` 反查为整数写状态机 |
| `POST` | `/api/services/fan/turn_on` | `{"entity_id":"fan.xxx"}` | 自动补 `domain + .turn_on` |
| `POST` | `/api/services/select/select_option` | `{"entity_id":"select.xxx","option":"智能"}` | `enumMap` 双向对值，字符串严格相等 |

#### 错误码

| 状态码 | 含义 | 出现位置 | 建议处理 |
|---|---|---|---|
| `401` | 未授权，令牌无效 | `testConnection()` / `loadEntities()` 返回令牌错误提示 | 重新生成持久访问令牌 |
| `403` | 令牌被拒绝 | 同上 | 同上 |
| `404` | 无 service / 地址不是 HA | `servicePath()` 把点换成斜杠后仍 404，或探测 `/api/` 时 | 检查端口是否为 8123，检查 service 名拼写 |
| `400` | 参数无效 | HA 对 `select` 发 `select.turn_off`、对已 off 的 climate 发 `set_fan_mode` 等情况 | 不要给 select 发关、不要关机时联动风速 |
| 其他非 2xx | 服务不存在 | `pollNow()` 与 `postService()` 都会标记连续失败 | 查看调用流水 `ha-bridge` 一行中的实际 path |

`testConnection(baseUrl, token)` 把上述语义转成友好的 `TestResult` 消息：2xx 报连通，401/403 报错令，404 报错地址，其它报 HTTP 码。`loadEntities(baseUrl, token)` 也会区分令牌无效、地址不对、其他非 200、连不上四类错误，并以字符串形式透传给 UI。

**本节来源**
- [HaBridge.java:1290-1390](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1290-L1390)
- [HaBridge.java:1390-1460](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1390-L1460)
- [HaBridge.java:596-690](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L596-L690)
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)

## 架构总览

整体数据流可拆成三条子链：初始化配置链、米家→HA 写链路、HA→米家 读链路。

```mermaid
graph LR
    subgraph "启动期"
        XE["XposedEntry.handleLoadPackage()"] --> BE["bootstrap(ctx)"]
        BE --> BI["HaBridge.init()"]
        BI --> RC["reloadConfigIfChanged()"]
        RC --> CFG["ConfigRepository.current() / data/local/tmp/mijia_devicesim/ha.json"]
    end

    subgraph "米家 -> Home Assistant"
        HP["HostApiPanelHook<br/>setPropertyValue / doAction"] --> OPW["HaBridge.onPropertyWritten()"]
        HP --> OA["HaBridge.onAction()"]
        OPW --> OW["onPropertyWrittenNow()"]
        OW --> RUL["ruleFor(dev, siid:piid)"]
        RUL --> DSTR["按布尔/枚举/数值/numserv/numattr/caseMap 分发"]
        DSTR --> PS["postService()"]
        PS --> HH["HaHttp.open()"]
        HH --> HAPI["HA REST /api/services/..."]
    end

    subgraph "Home Assistant -> 米家"
        DL["DeviceListHook.appendDevices()"] --> PT["HaBridge.pollThrottled()"]
        PT --> DP["doPoll()"]
        DP --> API["GET /api/states"]
        API --> IDX["byId(entity_id)"]
        IDX --> PNL["per-rule 回写"]
        PNL --> ECHO["EchoGate 回环拦截"]
        ECHO --> APM["DeviceStateStore.applyRemote()"]
        APM --> MUI["米家面板 & 卡片可见"]
    end
```

**图表来源 **
- [XposedEntry.java:120-150](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L120-L150)
- [HostApiPanelHook.java:350-480](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L350-L480)
- [HaBridge.java:596-700](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L596-L700)
- [HaBridge.java:848-1060](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L848-L1060)

**本节来源**
- [HA_BRIDGE.md:1-40](file://HA_BRIDGE.md#L1-L40)

## 关键组件详解

### `HaBridge` 调度器

`HaBridge` 是一个工具类，构造函数私有，所有接口都是静态方法。它把配置装载、HTTP 收发、Rule 解析、枚举转换、回环防护、指数退避、手动同步、连接测试、实体发现统一收敛在一处。

外部暴露的方法清单：

| 方法 | 调用方 | 作用 |
|---|---|---|
| `init(Context)` | `XposedEntry.bootstrap()` | 单次载入配置 |
| `pollThrottled(Context)` | `DeviceListHook` | 米家读列表时轮询 HA |
| `refreshNow(Context, reason)` | 页面生命周期 | 立即同步、700ms 去重 |
| `onPropertyWritten(Context, did, siid, piid, value)` | `HostApiPanelHook` | 180ms 合并后下发 |
| `onAction(Context, did, siid, aiid)` | `HostApiPanelHook` | 动作下发 |
| `fetchEntities(Context, EntityCb)` | UI 实体选择器 | 后台拉实体清单 |
| `testConnection(String, String)` | 管理界面 | 同步探针 |
| `hasHaMapping`, `pendingLocalValue`, `sameValue` | 内部 / 防回流场景 | 防丢保护辅助 |

静态字段包括：

| 字段 | 语义 |
|---|---|
| `CONFIG_PATH` | `/data/local/tmp/mijia_devicesim/ha.json` |
| `K_MAP` | `haMap`，设备级数组映射 |
| `K_ENTITY/K_PROP/K_ATTR/K_ON/K_OFF` | 旧版单映射 key，向后兼容 |
| `POOL` | 2 线程池，`mijia-sim-ha-*` 命名 |
| `sEnabled/sBaseUrl/sToken/sPollMs` | 运行时配置 |
| `sConfigSig` | 配置指纹，相同不重载 |
| `sFailStreak/sLastFailOutcome` | 连续失败次数与摘要 |
| `sLocalWrites` | `did\|key → EchoGuard` 本地写入牌 |
| `ECHO_GUARD_MAX_MS` | 硬上限 15000ms |
| `MANUAL_GAP_MS` | 手动触发合并 700ms |
| `sPolling` / `sRefreshQueued` | 单次请求串行与排队 |

**本节来源**
- [HaBridge.java:100-200](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L100-L200)
- [HaBridge.java:505-700](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L505-L700)

### `HaHttp` HTTP 唯一出口

`HaHttp.open(baseUrl, token, method, path, body)` 是唯一的 HTTP 构造点，统一设置超时、禁用缓存、开启输入、写入 `Authorization: Bearer ...` 与 `Accept: application/json`；body 非空时才设 `DoOutput`、`Content-Type: application/json; charset=utf-8` 并写出 UTF-8 字节。

超时常量：连接 2000ms、读取 2500ms、测试 3500ms。`close(HttpURLConnection)` 空指针安全且吞异常。这种收敛使 `HaBridge`、`VoiceBridge`、`HaBridge.testConnection()` 三个原来几乎逐行重复的网络代码保持一致。

**本节来源**
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)

### `SimConfig` 配置模型

`SimConfig` 是配置的权威模型，`version` 与 `schemaVersion` 都指向 `CURRENT_VERSION = 2`。`fromJson()` 先调用私有 `migrate()` 做就地迁移，删废弃键、补齐老版本缺失的字段，再解析业务字段。HA 四字段通过 `opt` 系列安全取值：

- `haEnabled` 默认 `false`
- `haBaseUrl` 默认 `""`
- `haToken` 默认 `""`
- `haPollMs` 默认 `1500L`

`toJson()` 只写当前值，`haSyncReq` 只在大于 0 时写入，避免普通保存产生 diff 噪音。`parse(json)` 解析失败返回 `empty()` 而不是抛异常，保证 Hook 层拿到异常也不会崩溃。

`migrate()` 会把 v1 配置里的 `haEnabled`、`haBaseUrl`、`haToken`、`haPollMs`、`updatedAt` 全部补齐，使 Provider、镜像、导出三份拿到一致形状。

**本节来源**
- [SimConfig.java:110-220](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L110-L220)

### `DeviceStateStore` 状态机与 `applyRemote()`

状态机以 `did → (siid:piid → value)` 表存储，取值优先级是运行态状态 → 配置初值 → spec 默认值。`reloadFromSource()` 先把脏键落盘，再在后台线程解析新的 Provider 快照，替换前先对比 `sWriteSeq`，防止重载期间被新的写入覆盖。

关键点在于 `applyRemote()` 的职责边界：它只改内存状态机并触发 CardBean 刷新，**不回写 HA**。这是回环防护的最后一道门——即使上游链路有意外分支，状态改变也不会再回到 HA 造成循环。

**本节来源**
- [DeviceStateStore.java:1-160](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L1-L160)

### `XposedEntry` 启动入口

`handleLoadPackage()` 按包名分流：本模块包走 `hookSelf()`，IR 遥控包走 `IrCaptureHook.install`，小爱包走 `XiaoaiTextHook.install`，其余包若是目标包才继续安装钩子。

安装顺序上，先 `SimContextHolder.install(lpparam)` 取得 Context，再用 `bootstrap(ctx)` 完成桥接初始化；若 Context 是 `android.app.Application` 则安装 `HaUiSyncTrigger`；随后依次挂 `HookScout`、`HookRegistry`、`DeviceListHook`、各类页面钩子与 Host API 钩子。`HostApiPanelHook.install(lpparam)` 是面板写属性的入口。

**本节来源**
- [XposedEntry.java:60-200](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L60-L200)

### `HostApiPanelHook` 面板钩子

`install()` 先用已知实现类加速挂载，再拿 `instance()` 的单例现场发现真身类，并用 `hookMethodSafe` 挂 `instance()` 以保证延迟初始化的类也被挂上。`sHooked` 保证同一类只挂一次。

挂的方法包括：`getPropertyValues`、`setPropertyValue`、`doAction`、`batchGetDeviceProps`、`getDeviceProp`、`callMethod`，外加 OTA 检查和百科介绍这些可选挂点。`OTA_NONE` 与 `DESC` 对假设备一律原地应答，避免发云端。

写属性路径中最重要的分支：转发命中优先消费、同构转发改写 did/编号后放行原方法、否则 `DeviceStateStore.write()` + 回填 stored + 调 `HaBridge.onPropertyWritten()`。动作路径则是转发优先、同构改写放行、否则 `SpecPanelHook.applyActionEffect()` + `HaBridge.onAction()`。

**本节来源**
- [HostApiPanelHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L1-L120)
- [HostApiPanelHook.java:120-260](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L120-L260)
- [HostApiPanelHook.java:320-480](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L320-L480)

### `DeviceListHook` 列表注入与轮询挂载点

`DeviceListHook` 有两套注入：对象列表（`getDeviceList`、`getAllDevices`、`getDevices`、`getDeviceListV2`、`getSmartHomeDevices`）与 did 列表（`getDids`、`getAllDids`、`getDidsExcludeStatus`、`getDefDids`）。`captureRealDevices()` 在列表遍历后顺手采集真设备元信息。

轮询挂载点体现在它对配置就绪后的重播与 `appendDevices()` 入口的配合：只要米家读设备列表就触达 `HaBridge.pollThrottled()`，从而让 HA 轮询存活在米家进程中。此外它还维护 `sRealDevsByDid` 累积表、归属纠正与 `bindingEnabled()` 总闸门，用于控制整条高频旁路链是否空转。

**本节来源**
- [DeviceListHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L120)
- [DeviceListHook.java:1100-1200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1100-L1200)
- [DeviceListHook.java:1400-1456](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1400-L1456)

### 配置迁移要点：优先 `haMap`，旧键仅兼容读取

文档明确强调：**新增配置请用 `haMap` 数组**，旧版 `haEntityId` / `haProp` / `haOn` / `haOff` / `haNumService` / `haNumAttr` / `haActionService` / `haActionPayload` / `haAttr` 仍然会在 `rulesOf()` 之后作为 fallback 路径被读取，但不鼓励继续使用。

原因有三：

1. `haMap` 支持一台设备多实体映射，旧键只能描述单一属性。
2. 旧键缺少 `read`、`enumRound`、`modeResetFan`、`modeResetFanValue`、`numScale` 等现代能力。
3. 新版 UI 的「添加一条或多条规则」直接写入 `haMap` 数组，清理映射也是把 `K_MAP` 移除，不再碰旧键。

因此，迁移策略是：先用「从 HA 选实体」或「整机自动识别」生成 `haMap`，验证正常后删除遗留的旧键，让 `ruleFor()` 始终走 `haMap` 路径，避免双写导致的行为漂移。

**本节来源**
- [HaBridge.java:210-260](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L210-L260)
- [HA_BRIDGE.md:80-130](file://HA_BRIDGE.md#L80-L130)

## 依赖关系分析

```mermaid
classDiagram
    class XposedEntry {
        +handleLoadPackage(lpparam)
        +bootstrap(ctx)
    }
    class HaBridge {
        +init(ctx)
        +pollThrottled(ctx)
        +refreshNow(ctx, reason)
        +onPropertyWritten(ctx, did, siid, piid, value)
        +onAction(ctx, did, siid, aiid)
        +testConnection(base, token)
        +fetchEntities(ctx, cb)
        +rulesOf(dev)
        +ruleFor(dev, propKey)
    }
    class HostApiPanelHook {
        +install(lpparam)
        +SET_VALUE
        +DO_ACTION
    }
    class DeviceListHook {
        +install(lpparam)
        +pollThrottled(...)
        +captureRealDevices(...)
    }
    class SimConfig {
        +haEnabled
        +haBaseUrl
        +haToken
        +haPollMs
        +fromJson(o)
    }
    class HaHttp {
        +open(baseUrl, token, method, path, body)
        +close(conn)
    }
    class DeviceStateStore {
        +applyRemote(ctx, did, key, value)
        +scheduleReload(ctx)
    }
    class EchoGate {
        +shouldGuard(hasHaMapping, haEnabled)
        +decide(...)
        +sameValue(a, b)
    }
    class HaAutoMapper {
        +candidateDomains(spec)
        +propose(...)
    }
    class HaEntity {
        +entity_id
        +state
        +attributes
    }

    XposedEntry --> HaBridge : "bootstrap 时 init()"
    HostApiPanelHook --> HaBridge : "写属性 / 动作"
    DeviceListHook --> HaBridge : "pollThrottled()"
    HaBridge --> SimConfig : "读取配置"
    HaBridge --> HaHttp : "统一 HTTP 出口"
    HaBridge --> DeviceStateStore : "applyRemote()"
    HaBridge --> EchoGate : "回环判定"
    HaBridge --> HaAutoMapper : "枚举/档位推断"
    HaBridge --> HaEntity : "实体快照"
```

**图表来源 **
- [XposedEntry.java:60-150](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L60-L150)
- [HaBridge.java:505-700](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L505-L700)
- [HostApiPanelHook.java:120-200](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L120-L200)
- [DeviceListHook.java:60-110](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L60-L110)
- [SimConfig.java:110-150](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L110-L150)

**耦合度小结**

- `HaBridge` 是中心枢纽，直接依赖 `SimConfig`、`HaHttp`、`DeviceStateStore`、`EchoGate`、`HaAutoMapper`。
- `HostApiPanelHook` 与 `DeviceListHook` 是两条外部触点，二者对 `HaBridge` 的依赖是单向的，不存在反向调用，避免环形依赖。
- `EchoGate` 是纯 Java 函数，无 Android 依赖，可独立单测。
- `HaHttp` 是网络层的唯一汇点，被 `HaBridge` 与测试/语音通道复用。
- `SimConfig` 承担配置的唯一模型，`HaBridge` 通过 `ConfigRepository.current()` 取引用，避免了多处重复解析 JSON。

**潜在风险点**

- `HaBridge` 内聚了大量静态字段，首次 `init()` 前的任何访问都会先走 `reloadConfigIfChanged()`；当前实现用 `sInited` 保证只加载一次。
- `pollThrottled()` 与 `refreshNow()` 共享 `sLastPoll`，前者用 `effectivePollGap()`、后者直接忽略间隔，组合使用时注意日志里出现的 `poll` / `manual` / `cmd` / `queued` 四类 reason。
- `postService()` 的成功分支会重置 `sLastPoll`，这使「命令下发」也会触发下一次轮询，有利于快速看到反馈，但也意味着频繁下发会推动轮询。

**本节来源**
- [HaBridge.java:505-700](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L505-L700)
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [SimConfig.java:110-220](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L110-L220)

## 性能考量

| 瓶颈 | 措施 | 参数 |
|---|---|---|
| 属性写风暴 | 主线程 180ms 合并，generation 覆盖 | `onPropertyWritten` 的 `postDelayed` |
| HA 状态轮询风暴 | `pollThrottled()` 最低 `pollMs` 与指数退避 | 默认 1500ms，最小 500ms；失败后 3/10/30/60s |
| 并发刷 HA | `AtomicBoolean sPolling` 串行化 + `sRefreshQueued` 排队 | 前台与首页两个触发点只保一次 |
| 页面生命周期抖动 | 手动触发 700ms 合并 | `refreshNow()` |
| 网络不可用空打 | 连续失败计数 + 摘要去重 | `sFailStreak` / `sLastFailOutcome` |
| 配置频繁重载 | 指纹 `fromApp|url|token|pollMs` 或 `file|lastModified|none` | `sConfigSig` |
| 主机内存占用 | 2 线程池 + 守护线程 | `mijia-sim-ha-*` |
| 状态重载耗时 | 250ms 合并、后台线程解析、只有整表替换进锁 | `DeviceStateStore.scheduleReload()` |
| 真设备采集卡顿 | `bindingEnabled()` 闸门 + 首帧后 3s 启动 + 1500ms 归属纠正防抖 | `DeviceListHook` |
| 长链路超时 | 连接 2s / 读取 2.5s / 测试 3.5s | `HaHttp` |

`EchoGate` 的 15s 硬上限也属于性能保护的一部分：HA 永久不确认时防抖牌一定会撤掉，不会让后续所有回读长期处于 BLOCK 分支。

**本节来源**
- [HaBridge.java:596-700](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L596-L700)
- [DeviceStateStore.java:120-160](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L120-L160)
- [HaHttp.java:1-35](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L35)

## 故障排查指南

### 常见现象与根因

| 现象 | 可能根因 | 定位手段 |
|---|---|---|
| 面板点了 HA 没反应 | `haEnabled` 为 false、base/url/token 未命中 app 配置、`ruleFor` 无匹配、或 `enumMap` 里没有目标值 | LSPosed 日志搜 `HaBridge init` 与 `HA 命令失败` |
| HA 改了面板不变 | `read="false"`、实体不在 `/api/states` 返回里、`attr` 指定后取不到、`staleEcho` 命中 | 检查 `ha-config-reload` 一行中的 base/fromApp/ready |
| 开关状态来回跳 | 本地刚写完 HA 还是旧值，`EchoGate` 正在拦截；牌可能 15s 后强制释放 | 观察 `last_changed` / `last_updated` 时间戳是否解析 |
| 空调模式切了风速被推回 auto | `modeResetFan` 生效，`resetFanOnModeChange` 查到 fan 规则里的 auto 并写了状态机 | 看「模式切换重置自动风」日志 |
| 门锁关了开不了 | `enumMap` 没把 `unlocked` 放第一，或未配 `on` / `off` | 第一条必须是期望回写值 |
| `select` 下拉不生效 | `enumMap` 字符串与 HA `options` 不一致 | 严格照实体 options 原串填写 |
| 发了 `select.turn_off` 被拒 400 | 对 select 的 case 在非命中档位发了关 | 带参数段的 case 不发关 |
| 对 climate 发风速被拒 400 | 关机时联动风速 | `isOff(enumMap, newValue)` 分支已拦截 |
| 轮询越来越慢 | HA 离线导致的指数退避 | `HA 连续失败 N 次` 日志 |
| HA 一直不回写 | 时间戳解析失败退回值比较，或值相等直接 RELEASE | 累计 `HA 时间戳解析失败` 次数 |

### 调试导出字段

`CallLog.record()` 在所有 HA 分支都会被调，分类为：

- `CONFIG`：`ha-config-reload`，含 `enabled`、`base=`、`fromApp=`、`ready=`。
- `GET /api/states`：轮询成功时记录实体个数，失败时记录 outcome。
- `/api/services/...`：`postService` 的 `outcome` + 耗时 + 实际 path，例如 `HTTP 404`、`HTTP 401`、`异常 ...`。
- `REFRESH/*`：手动同步 reason，如 `REFRESH/APP_RESUME`。
- `REFRESH/*`：失败时记录 `HA 未配置或未启用`。

导出包中搜索 `ha-bridge` 即可看到命令是否真的发到正确的 URL、以及 HA 侧返回的具体 HTTP 码。

### 连接诊断三步

1. **先测连接**：在界面点「测试连接」，它直接用输入框的 base/token 发 `GET /api/`，2xx 通、401/403 令牌错、404 不是 HA、其它返回 HTTP 码。
2. **再看配置来源**：导出里 `ha-config-reload` 的 `fromApp=true` 表示走了 app 配置，此时 `ha.json` 即使存在也会被忽略。
3. **最后看 path**：`postService` 的 call-log 一行会打印实际发起的 `/api/services/...`，可立刻看出点是否被正确替换成了斜杠。

**本节来源**
- [HaBridge.java:1275-1390](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1275-L1390)
- [HaBridge.java:1244-1275](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1244-L1275)
- [HA_BRIDGE.md:120-174](file://HA_BRIDGE.md#L120-L174)

## 结论

「HA 双向桥接」的核心设计是三条互不破坏的边界：

1. **启动期边界面**：`XposedEntry.bootstrap()` 调 `HaBridge.init()`，从 `config.json` 的 `haEnabled` / `haBaseUrl` / `haToken` / `haPollMs` 取权，取不到再退回到 `ha.json`。
2. **米家→HA 写边界面**：`HostApiPanelHook` 在面板写属性与触发动作之后分别调 `onPropertyWritten()` 与 `onAction()`，其中属性写被 180ms 主线程合并、再经 Rule 的布尔/枚举/数值/numserv/numsattr/caseMap 五条分支分发出去。
3. **HA→米家 读边界面**：`DeviceListHook` 挂住轮询，`pollThrottled()` 用 `pollMs` 下限与指数退避节流，`doPoll()` 串行化一次 GET `/api/states`，逐规则用 `applyRemote()` 写回状态机。

回环防护由两层组成：`EchoGate.shouldGuard()` 决定是否需要防抖牌，`applyRemote()` 确保回写只改状态机不回发 HA。配置迁移的统一结论是把 `haMap` 数组作为主力写法，旧版 `haEntityId` / `haProp` / `haOn` 只保留读取兼容。整机的「从 HA 选实体」与「整机自动识别」分别是人工核对与半自动生产的两种落地方式，识别结果统一收敛进同一条 `haMap`。

**本节来源**
- [HA_BRIDGE.md:1-40](file://HA_BRIDGE.md#L1-L40)
- [HA_BRIDGE.md:60-120](file://HA_BRIDGE.md#L60-L120)
- [HaBridge.java:505-700](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L505-L700)

## v510 修订：v502–v510 的增补（2026-12-10 手工补写）

> 本节由维护者手工补写，不是 Qoder 自动导出内容。导出基准为 `ba9275b`（v499），此处按 v510 代码现状补齐 v502–v510 的缺口。引用行号以提交 `459fcac` 为准。

### 品类覆盖（v502）

`candidateDomains()` 除了按属性语义推域，还会按「服务类型」认三个品类：`service:vacuum` → `vacuum`、`service:humidifier` → `humidifier`（并带上 `climate`，让目标湿度落到 `set_humidity`）、`water-heater|waterheater|water_heater` → `water_heater`（[HaAutoMapper.java:173](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L173)）。只看属性会把它们筛进 `switch` / `fan`，于是永远走不到专用分支。

三条专用分支：

- `proposeVacuum`（[HaAutoMapper.java:540](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L540)）：只接「清扫模式 ↔ `vacuum.set_fan_speed(fan_speed)`」。主状态（docked / cleaning / returning）故意不接——米家 1–8 是工作状态、101–106 才是档位，硬拼 `enumMap` 会把状态机写坏，所以留一条 `supported=false` 的说明项。
- `proposeHumidifier`（[HaAutoMapper.java:586](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L586)）：开关 + `humidifier.set_humidity`，百分比口径两边一致直接 1:1；只有 `current_humidity` 时绝不拿实测值顶设定值。
- `proposeWaterHeater`（[HaAutoMapper.java:623](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L623)）：开关 + `water_heater.set_temperature`，另接 `current_temperature` 只读回写。

### 整机自动识别（v462 起，v510 改行为）

`proposeDevice`（[HaAutoMapper.java:1946](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1946)）做的是「一个属性只留一条、一个实体只用一次」的全局贪心分配：分数 = 域契合 + 实体名与属性名最长公共子串（≥2 字）+ 同前缀加分，并对「名字像童锁却落到非锁属性」扣 14 分。

v510 的三处改动：

1. **不再覆盖手工规则**：`mergeJson(existing, generated)`（[HaAutoMapper.java:2277](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L2277)）按 `prop` 合并——本次生成的覆盖同名属性，旧文本里其它条目原样保留；`DeviceEditActivity.startAutoMap`（[DeviceEditActivity.java:840](file://app/src/main/java/com/mijia/devicesim/ui/DeviceEditActivity.java#L840)）把保留条数写进提示。
2. **未识别属性带候选**：`topCandidates`（[HaAutoMapper.java:2014](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L2014)）从还没被占用的实体里按同一套 `pairScore` 取分数 ≥10 的前两条，附进 `notes`（形如 `没认出对应实体：2:6 童锁　候选：switch.x(24)`）。门槛取 10 的原因：≥10 的未占用实体理论上已被匹配，能出现在候选里的正是「看着像但生成失败」的（如 `select` 缺 `enumMap`）。
3. **预筛补 `input_*`**：有可写布尔属性（非总电源）时把 `switch` + `input_boolean` 放进候选域，有可写区间时补 `input_number`，有模式枚举时补 `input_select`——这三类实体原来整机识别根本看不到。

### 单实体流程的属性落位（v510）

原来 `take()` 只取「第一个同类属性」，档位 / 选项这类属性会串味：净化器的 number 档位可能配成 spec 里排在前面的音量，选中的「童锁」开关会被配成总电源。

- `takeNamed`（[HaAutoMapper.java:1750](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1750)）/ `takeModeWithValues`（[HaAutoMapper.java:1774](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1774)）：按实体名与属性名的公共子串择优，一个都不像才退回第一个；
- `pickSwitchProp`（[HaAutoMapper.java:1801](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1801)）：开关实体的落位打分 = 名称重合 + 电源 8 分 + 锁类 14 分（名字像锁却落到别的属性扣 14），`proposePowerOnly`（[HaAutoMapper.java:656](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L656)）改用它，`title` / `detail` 按实际落位属性写；
- `takeBoolBy`（[HaAutoMapper.java:1827](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1827)）：`binary_sensor` 没有 device_class 时（甲醛超标、滤芯状态等），按名字找只读布尔或两值枚举属性；值表类写 `enumMap = "0:off,1:on"` 保证回读能反查（`proposeSensor`，[HaAutoMapper.java:918](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L918)）。名字完全不像就不猜。

### 档位 ↔ 百分比（v464 起，v510 提前并档）

`fillGearPercentSlots`（[HaAutoMapper.java:1351](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1351)）把米家固定挡位按 `i*100/N` 折算到 HA 的百分比枚举上，落点只能取 `fan_modes` 里最近的值。HA 的百分比值比档位少时（9 档塞 6 个值），「最近值」必然撞车：两档落同一个百分比，回读永远命靠前那档，米家面板于是自己跳档。

v510 在生成阶段就调 `refitPercent`（[HaAutoMapper.java:1167](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1167)）按 `GearSlots.groups / representatives` 并档：同组只留第一个代表，其余标「忽略」，最高档保满值，warning 写明哪几档并到了相邻档。确认页里用户剔档后仍会再跑一次 `refitPercent`，两处共用同一套规则。

**v510 增补来源**
- [HaAutoMapper.java:1946](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1946)
- [HaAutoMapper.java:2277](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L2277)
- [DeviceEditActivity.java:840](file://app/src/main/java/com/mijia/devicesim/ui/DeviceEditActivity.java#L840)
- [HaAutoMapper.java:2014](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L2014)
- [HaAutoMapper.java:1750](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1750)
- [HaAutoMapper.java:1167](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1167)
