# Home Assistant 深度对接指南

<cite>
**本文引用的文件**
- [HA_BRIDGE.md](file://HA_BRIDGE.md)
- [ha.json.example](file://ha.json.example)
- [bridge/HaBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java)
- [bridge/HaAutoMapper.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java)
- [core/HaHttp.java](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java)
- [core/SimConfig.java](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java)
- [core/DeviceStateStore.java](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java)
- [bridge/ForwardAligner.java](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardAligner.java)
- [assets/voice.example.json](file://app/src/main/assets/voice.example.json)
- [skill/ha-map-example.json](file://skill/mijia-sim-ha-bridge/assets/ha-map-example.json)
- [skill/forward-map-example.json](file://skill/mijia-sim-ha-bridge/assets/forward-map-example.json)
- [references/ha-bridge-mapping.md](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md)
- [references/device-matching.md](file://skill/mijia-sim-ha-bridge/references/device-matching.md)
- [references/troubleshooting.md](file://skill/mijia-sim-ha-bridge/references/troubleshooting.md)
</cite>

## 目录

1. [文档用途与边界](#文档用途与边界)
2. [项目结构定位](#项目结构定位)
3. [连接设置与鉴权](#连接设置与鉴权)
4. [haMap 字段全集](#hamap-字段全集)
5. [值不一致的处理：caseMap 与 enumMap](#值不一致的处理casemap-与-enummap)
6. [无标准 action 的实体适配](#无标准-action-的实体适配)
7. [设备匹配](#设备匹配)
8. [整机自动识别与去抖合并](#整机自动识别与去抖合并)
9. [回读与双向同步](#回读与双向同步)
10. [可粘贴示例与逐字段解释](#可粘贴示例与逐字段解释)
11. [排障步骤](#排障步骤)
12. [性能与限制](#性能与限制)
13. [结论](#结论)

---

### 文档用途与边界

这份指南面向「让米家模拟设备与 Home Assistant 精准联动」的使用者，重点回答以下问题：

| 使用问题 | 本文给出的答案位置 |
| --- | --- |
| 怎么填 HA 地址、端口和 token？连不上怎么办？ | 连接设置与鉴权 |
| haMap 有哪些字段，哪个字段决定属性映射？ | haMap 字段全集 |
| 米家的整数档位和 HA 的布尔、百分比、字符串选项对不上怎么办？ | caseMap 与 enumMap |
| 没有 on/off、只有动作或参数的实体怎么写？ | 无标准 action 的实体适配 |
| 假设备按 name / model / type / family 怎么被选中？ | 设备匹配 |
| 能不能一次配完整台设备？哪些结果要手动确认？ | 整机自动识别与去抖合并 |
| HA 改状态后，状态怎么回到 state.json？ | 回读与双向同步 |
| 报 401、404、entity 没出现、状态不同步怎么办？ | 排障步骤 |

本模块桥接的语义是：米家面板写入 → HA REST 调用；HA 状态轮询 → 假设备内存状态机。它不是长连接推送，因此 HA → 米家是准双向、有轮询延迟；米家 → HA 的多次连续下发会在短时间内合并，避免把 HA 打满。语音入口不走这条线，语音触发 HA service 需要单独的 `voice.json`。

```mermaid
flowchart TD
    Start["用户操作"] --> Which{"控制路径"}
    Which -->|在米家面板点开关| Bridge["HaBridge 路由 haMap"]
    Which -->|小爱语音| Voice["VoiceRuleStore 查 voice.json"]
    Bridge --> Http["HaHttp 发 Bearer 请求"]
    Http --> Ha["Home Assistant"]
    Voice --> Ha
    Ha --> Poll["pollThrottled 拉取 /api/states"]
    Poll --> Store["DeviceStateStore.applyRemote()"]
    Store --> Panel["设备状态机与面板 UI"]
```

[此图为概念工作流，不直接映射具体源码行，因此不附图表来源]

### 项目结构定位

HA 桥接能力分布在 Android 应用包内的几个层次中：配置数据、网络出口、桥接路由、自动映射器、对齐引擎、状态存储与语音规则。

```mermaid
graph TB
    subgraph "配置层"
        SimConfig["SimConfig<br/>haEnabled / haBaseUrl / haToken / haPollMs"]
        HaJson["ha.json.example<br/>旧版兜底格式"]
    end
    subgraph "桥接层"
        HaBridge["HaBridge<br/>haMap 解析、枚举转换、批量识别"]
        AutoMapper["HaAutoMapper<br/>整机候选映射"]
        Aligner["ForwardAligner<br/>语义 key 对齐"]
    end
    subgraph "执行层"
        Http["HaHttp<br/>Authorization / 超时"]
        StateStore["DeviceStateStore<br/>applyRemote / 去抖重载"]
    end
    subgraph "语音层"
        VoiceJson["voice.example.json<br/>phrase → service"]
    end
    SimConfig --> HaBridge
    HaJson --> HaBridge
    HaBridge --> Http
    AutoMapper --> StateStore
    Aligner --> StateStore
    VoiceJson --> Http
    Http --> StateStore
```

**图表来源**
- [bridge/HaBridge.java:1-70](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1-L70)
- [core/SimConfig.java:100-170](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L100-L170)
- [bridge/HaAutoMapper.java:1-40](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1-L40)
- [bridge/ForwardAligner.java:1-30](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardAligner.java#L1-L30)
- [core/HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [core/DeviceStateStore.java:1-40](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L1-L40)

#### 核心数据结构

| 组件 | 职责 | 关键成员 |
| --- | --- | --- |
| `SimConfig` | 全局 HA 开关、地址、token、轮询间隔与 Provider 热重载入口 | `haEnabled`、`haBaseUrl`、`haToken`、`haPollMs`、`haSyncReq` |
| `HaBridge.Rule` | 单条 `haMap` 的规则对象 | `prop`、`entity`、`attr`、`on`、`off`、`numService`、`numAttr`、`actionService`、`actionPayload`、`enumMap`、`caseMap`、`numOffset`、`numScale`、`read`、`enumRound`、`modeResetFan`、`modeResetFanValue` |
| `HaBridge.Case` | `caseMap` 的一项 | `miValue`、`entity`、`on`、`off`、`params` |
| `HaHttp` | 统一的 HA REST 连接构造器 | `CONNECT_TIMEOUT_MS`、`READ_TIMEOUT_MS`、`TEST_TIMEOUT_MS`、`open(...)` |
| `HaAutoMapper.Proposal` | 自动生成的一条候选映射 | `prop`、`entity`、`attr`、`on`、`off`、`numService`、`numAttr`、`enumMap`、`round`、`readOnly` |
| `ForwardAligner.Line` | 一次属性或动作的对齐结果 | `kind`、`from`、`to`、`fakeLabel`、`realLabel`、`note` |
| `DeviceStateStore` | 假设备属性状态机与持久化 | `sState`、`sDirtyKeys`、`reloadFromSource()`、`applyRemote()` |
| `voice.example.json` | 语音触发 HA service 的示例 | `enabled`、`minLen`、`maxLen`、`dedupMs`、`rules[].phrase/service/entityId/payload` |

**章节来源**
- [core/SimConfig.java:100-170](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L100-L170)
- [bridge/HaBridge.java:70-160](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L70-L160)
- [core/HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [bridge/HaAutoMapper.java:60-170](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L60-L170)
- [bridge/ForwardAligner.java:30-90](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardAligner.java#L30-L90)
- [core/DeviceStateStore.java:30-80](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L30-L80)
- [assets/voice.example.json:1-26](file://app/src/main/assets/voice.example.json#L1-L26)

### 连接设置与鉴权

#### 配置来源优先级

HA 连接的权威来源有两处：

1. **App 内配置**：通过模块管理界面的「HA 连接设置」保存到 `config.json`。这是优先路径，保存后经 ContentProvider 通知，无需重启米家即可热重载。
2. **文件兜底**：老版本 push 到 `/data/local/tmp/mijia_devicesim/ha.json` 的文件仍会被读取，但一旦 App 内填写了 HA 地址，就以 App 配置为准。界面上的「清空」可以让配置切回该兜底来源。

App 配置键位于 `SimConfig`：`haEnabled`、`haBaseUrl`、`haToken`、`haPollMs`。这些字段会随 `config.json` 一起经 Provider 通道传递，并由 `SimConfig.toJson()` 序列化输出。

| 配置项 | 类型 | 默认值 | 约束 |
| --- | --- | --- | --- |
| `enabled` | 布尔 | 默认为 `true`（仅在走文件路径时生效） | 总开关 |
| `baseUrl` | 字符串 | — | `http://IP:8123`，末尾斜杠自动去除 |
| `token` | 字符串 | 空串表示未配置 | 长期访问令牌 |
| `pollMs` | 数值 | `1500` | 最小 `500`，更小会被抬高 |

**章节来源**
- [core/SimConfig.java:110-165](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L110-L165)
- [ha.json.example:1-6](file://ha.json.example#L1-L6)

#### 测试连接与错误码语义

点击「测试连接」会发送 `GET /api/`，并使用当前输入框中的值直测，而不是必须保存。HTTP 超时由 `HaHttp` 统一管理：常规请求连接超时与读取超时分开，测试连接使用更大的超时窗口，这样不会误判慢网络的正常响应。

| 返回结果 | 含义 | 处置 |
| --- | --- | --- |
| 连接成功 · 令牌有效 | 地址与令牌都对 | 保存配置 |
| `401` / `403` | 令牌错误、过期或被撤销 | 重新生成令牌，检查首尾空格 |
| `404` | 地址指向的不是 HA | 通常是端口写成 `80` 或 `443`，应改为 `8123` |
| 网络连接失败 | 设备不在同一网段、HA 未运行或地址写错 | 检查 IP、端口、防火墙和 HA 是否在线 |

`HaHttp.open()` 在每次请求时都会设置 `Authorization: Bearer <token>`、`Accept: application/json`，并为带 body 的请求附加 `Content-Type: application/json; charset=utf-8`。如果请求体为空，则按 GET / 无 body 语义处理，这对 `GET /api/states` 和测试连接都适用。

```mermaid
flowchart TD
    Test["点击测试连接"] --> BuildUrl["拼接 baseUrl + /api/"]
    BuildUrl --> Connect["HaHttp.open<br/>设置 Bearer Token"]
    Connect --> Response{"HTTP 状态"}
    Response -->|"200"| Ok["令牌有效，可保存"]
    Response -->|"401/403"| Unauthorized["令牌错误"]
    Response -->|"404"| NotFound["端口或服务名不对"]
    Response -->|"无法连接"| Network["检查局域网与 HA 进程"]
```

**图表来源**
- [core/HaHttp.java:20-60](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L20-L60)
- [bridge/HaBridge.java:430-515](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L430-L515)

**章节来源**
- [core/HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [bridge/HaBridge.java:400-520](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L400-L520)
- [references/ha-bridge-mapping.md:1-30](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L1-L30)

### haMap 字段全集

`haMap` 是每台假设备的 `extra` 字段中的 JSON 数组。每项只负责一个米家属性 `prop`，多个属性需要多条规则。保存后还需要打开编辑页里的「HA 映射」开关，再保存一次才会真正生效。

| 字段 | 必填 | 作用 | 典型取值 |
| --- | --- | --- | --- |
| `prop` | 是 | 米家属性，格式 `siid:piid` | `"2:1"` |
| `entity` | 是 | HA 实体 id | `"light.living_room"` |
| `attr` | 否 | 从 `attributes` 取值的键；不填则读 `state` | `"brightness"` |
| `on` / `off` | 否 | 布尔服务；留空按实体 domain 拼 `turn_on` / `turn_off` | `"light.turn_on"` |
| `numService` | 否 | 数值下发服务 | `"climate.set_temperature"` |
| `numAttr` | 否 | 数值参数名，需与服务文档一致 | `"temperature"` |
| `actionService` | 否 | 动作下发服务；留空回退到 `on`，再回退到 `domain.turn_on` | `"script.turn_on"` |
| `actionPayload` | 否 | 动作额外参数，是 **JSON 对象字符串** | `"{\"entity_id\":\"script.movie\"}"` |
| `read` | 否 | 写 `"false"` 表示 HA→米家不回写；默认回写 | `"false"` |
| `enumMap` | 否 | 米家整数到 HA 字符串的转换表 | `"2:cool,3:dry,4:fan_only,5:heat,6:auto"` |
| `enumRound` | 否 | 写 `"true"` 时对不上就按最近值吸附 | `"true"` |
| `caseMap` | 否 | 一个米家枚举分发到多个 HA 实体互斥组 | `"3=switch.sleep,5=switch.baby,0=switch.auto"` |
| `numOffset` | 否 | 数值偏移；下发 `value + offset`，回写 `value - offset` | `2` |
| `numScale` | 否 | 数值缩放；必须大于 0，否则退化为 `1` | `2.55` |
| `modeResetFan` | 否 | 默认 `true`；切换模式或开机时重置同设备风速 | `"false"` |
| `modeResetFanValue` | 否 | 指定重置用的米家风速整数 | `"0"` |

#### prop 与 entity、attr 的关系

`prop` 是**米家侧属性键**，是第一条匹配键：规则按 `prop` 精确查找；若找不到，再匹配空的 `prop` 或 `"*"`，作为兜底规则。`entity` 是目标 HA 实体；`attr` 只在 HA → 米家方向起作用，指定读取哪个 attribute 键。

注意：**一条 rule 只能对应一个 `prop`，同一个 `prop` 出现两条时，数组中靠前的那条生效**。这是排查「改了 haMap 没生效」的重要前提。

#### attr 与 kind 的协同关系

严格来说，当前实现里并没有 `kind` 字段参与 `haMap` 匹配：`haMap` 本身没有 `kind` 字段，也不区分 property/action，`kind` 的概念主要出现在转发通道的 `forwardMap` 中。理解二者关系时，建议把它们放在各自的通道里看：

- `haMap` 的语义由 `prop`、`on/off`、`numService`、`actionService`、`enumMap`、`caseMap` 等字段表达；它同时承担「布尔」「数值」「动作」三种方向的分支判断。
- `forwardMap` 的 `kind = "property"` 或 `"action"` 用于说明这条规则的编号来源：`kind=property` 时 `from` 是 piid，`kind=action` 时 `from` 是 aiid。

也就是说，`haMap` 用业务字段表达方向，`forwardMap` 用 `kind` 声明编号语义。两者不要混用。

**章节来源**
- [bridge/HaBridge.java:115-175](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L115-L175)
- [bridge/HaBridge.java:215-270](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L215-L270)
- [references/ha-bridge-mapping.md:30-90](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L30-L90)
- [skill/forward-map-example.json:1-24](file://skill/mijia-sim-ha-bridge/assets/forward-map-example.json#L1-L24)

### 值不一致的处理：caseMap 与 enumMap

很多集成不把值域对齐给使用者。HA 可能用布尔值、字符串、百分比或独立开关，而米家 spec 给出的是 `0/1`、`0/1/2/3` 之类的整数枚举。这时需要 `enumMap` 或 `caseMap`。

#### enumMap：一对一或一对多到字符串

`enumMap` 的语法是「米家整数:HA字符串, ...」。它承担两个方向：

| 方向 | 行为 |
| --- | --- |
| 米家 → HA | 把整数查到右侧，得到字符串下发 |
| HA → 米家 | 用传入的 HA 字符串反查左侧整数 |

当存在量纲差异时，配合 `enumRound = "true"`，双向都得不到精确匹配的结果就按**数值最近的一档**取。这主要用于「固定挡位 ↔ HA 0–100 百分比」的折算：例如 7 挡可以映射到 14/29/43/57/71/86/100，回读时若收到 57%，就命中对应那档。

需要注意的是：`enumRound` 只把 `enumMap` 右侧值能解析成数字的行视为百分比落点；像 `自动`、`关` 这类纯文本不参与折返，超出 0–100 的值（某些集成编码成 `102`）也不会算作百分比，而是单独绑到自动档。

#### caseMap：一个枚举管多个开关

`caseMap` 适合「米家只有一个模式枚举，HA 却是多个互斥开关」的场景。它的条目格式为：

`米家值=目标实体[|开服务][|关服务][|第4段参数]`

| 段落 | 含义 |
| --- | --- |
| 第 1 段 | 目标实体 id |
| 第 2 段 | 可选的目标 `on` 服务 |
| 第 3 段 | 可选的目标 `off` 服务 |
| 第 4 段 | `k=v&k2=v2` 形式的 payload 参数 |

解析时按逗号拆分多条条目，再按 `=` 拆米家值与主体，主体再用竖线拆最多四段。只有 `miValue` 和 `entity` 同时非空时才会加入候选列表。

| 场景 | 行为 |
| --- | --- |
| 米家写入某值 | 打开该值对应实体，其余 case 实体关闭 |
| 回读 | 找哪个 case 实体处于 on，就把它的米家值回写 |
| 带第 4 段的项 | 不发“关”，只在命中的那个项上把参数原样合并进 payload |
| 读回比较 | 带参数段的项拿实体 `state` 与该参数整串比较；不带参数的项仍按 on/off 判定 |

对于没有 on/off 的 select 类实体，第 4 段尤为重要。例如 `select.select_option(option="睡眠")` 就是「实体 | numService | 空 on/off | option=睡眠」。

**章节来源**
- [bridge/HaBridge.java:125-215](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L125-L215)
- [HA_BRIDGE.md:40-140](file://HA_BRIDGE.md#L40-L140)
- [references/ha-bridge-mapping.md:70-160](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L70-L160)

#### 数值换算：numScale、numOffset 与方向

数值下发的方向是：

- 米家 → HA：`value * numScale + numOffset`
- HA → 米家：`(ha - numOffset) / numScale`

`numScale` 必须大于 0，否则退回 `1`。若只需加个固定偏移，用 `numOffset`；若要做比例换算，用 `numScale`；两者同时存在时先缩放后偏移。

#### 门 lock 的特殊约定

HA 的锁服务 `lock.lock` / `lock.unlock` 不带参数，所以不能只配 `on` / `off`。正确的写法是把 `enumMap` 的第一个值设为 `unlocked`，让它对应 `on`：

| 需求 | 字段组合 |
| --- | --- |
| 按下开门 | `on = "lock.unlock"`，`enumMap` 首位 `0:unlocked` |
| 按下上锁 | `off = "lock.lock"` |
| 面板显示锁定状态 | 必须补 `enumMap`，否则 HA 的 `locked`/`unlocked` 无法反查为 0/1 |

**章节来源**
- [HA_BRIDGE.md:60-130](file://HA_BRIDGE.md#L60-L130)
- [references/ha-bridge-mapping.md:150-173](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L150-L173)

### 无标准 action 的实体适配

有些 HA 实体根本没有标准的 on/off 二元语义，比如 select、input_select、number、script 或其他自定义域。桥接层通过四条字段把它纳入统一模型：

| 方法 | 字段 | 语义 |
| --- | --- | --- |
| 读取属性 | `numService` + `numAttr` | 把数值当作可回写的属性 |
| 调用动作 | `actionService` + `actionPayload` | 当作按钮型动作下发 |
| 选择具体服务 | `on` / `off` | 布尔动作明确指定 turn_on / turn_off |
| 选择具体参数 | `numAttr` | 告诉系统调用服务的哪个参数 |

#### 读取属性的两种表达方式

- `attr`：从 HA 的 `attributes` 取某个键回读。
- `numService` + `numAttr`：把这条规则当作「数值属性」，既支持 `numScale` / `numOffset`，也受 `read` 控制是否允许 HA → 米家回写。

对于温度、亮度、档位这类值，推荐用 `numService` + `numAttr`，并搭配 `enumMap` 或 `enumRound`。例如空调温度绑定 `climate.set_temperature`，参数名为 `temperature`；风量绑定 `fan.set_percentage`，参数名为 `percentage`。

#### actionService 与 actionPayload

`actionService` 用于「这个属性就是个按钮」的情况。解析顺序是：

1. `actionService`
2. `on`
3. `domain.turn_on`

`actionPayload` 必须是 **JSON 对象字符串**，会与 `entity_id` 合并后下发。如果实体 id 不在 payload 内，代码会从 `entity` 注入，否则会因缺少 `entity_id` 导致调用异常。

#### 服务名的书写约定

- `light.turn_on` 和 `light/turn_on` 都可以，实现会把**第一个点**换成斜杠。
- 只写 `turn_on` 会变成 `/api/services/turn_on`，HA 通常会返回 404。

```mermaid
flowchart TD
    Rule["haMap 规则"] --> Kind{"哪类动作"}
    Kind -->|"on/off"| OnOff["service(domain).turn_on / turn_off"]
    Kind -->|"数值"| Num["numService(numAttr, scale, offset)"]
    Kind -->|"纯动作"| Action["actionService(actionPayload)"]
    Kind -->|"无 on/off 但有参数"| Select["caseMap 第 4 段合并参数"]
    Action --> Service["解析首个点为斜杠"]
    Num --> Transform["value × scale + offset"]
    Select --> Case["按 miValue 分发实体"]
```

**图表来源**
- [bridge/HaBridge.java:115-215](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L115-L215)
- [references/ha-bridge-mapping.md:70-145](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L70-L145)

**章节来源**
- [bridge/HaBridge.java:115-215](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L115-L215)
- [HA_BRIDGE.md:80-140](file://HA_BRIDGE.md#L80-L140)

### 设备匹配

设备匹配不是 `haMap` 内部的字段逻辑，而是让「这台真实型号的米家设备长出正确面板」的前置步骤。如果选错型号，spec 里没有对应的属性或动作，后面 haMap 再准也没有按钮可点。

选型的核心原则是「功能覆盖 × 面板可渲染 × 无云端依赖服务」，而不是属性数量越多越好。官方推荐的五步流程如下：

| 步骤 | 目标 |
| --- | --- |
| ① 盘清目标侧 | 列出需要接入的 HA 写能力，一般 3–6 个 |
| ② 定 MIoT 品类 | 按用户认知选品类，例如射频控制器想当窗帘就选 curtain |
| ③ 拉 spec 比对 | 核对 siid、取值域、动作、是否有云端依赖服务 |
| ④ 审查面板可渲染性 | 内置面板 > 插件面板；无地图/摄像头 > 有这些的 |
| ⑤ 覆盖不全就拆多台 | 一台假设备专注一项更稳定 |

| 常见换型问题 | 原因 | 处置 |
| --- | --- | --- |
| 扫地机选带地图旗舰型号 | 地图/摄像头服务依赖云端 | 换无地图型号 |
| 门锁选带摄像头的型号 | 摄像头缺失导致面板异常 | 换无摄像头型号 |
| 油烟机选烟灶套装 | 套装联动服务在假设备上不存在 | 换纯烟机型号 |
| 空气净化器选第三方品牌 | 第三方面板需下载插件 | 换小米自家型号 |

落配置时应只改三样：`model`、`props`、`haMap`。`did`、设备名和房间归属必须保留，改了 did 会连带改变位置、自动化和语音别名。

| 匹配置信度 | 说明 |
| --- | --- |
| 小米自家型号 | 通常最高 |
| 第三方品牌 | 第三方面板可能要求下载插件 |
| 内置通用面板 | 优于需要插件的专属面板 |
| 无地图/摄像头 | 优于带这些能力的型号 |

**章节来源**
- [references/device-matching.md:1-84](file://skill/mijia-sim-ha-bridge/references/device-matching.md#L1-L84)
- [HA_BRIDGE.md:10-30](file://HA_BRIDGE.md#L10-L30)

### 整机自动识别与去抖合并

「整机自动识别」一次性读取 HA 全部实体，根据当前型号的 spec 提出一套 haMap。它不是无条件生成最终配置，而是输出一组候选，并把无法确定的项标记为「需确认」。

```mermaid
flowchart TD
    Spec["MIoT spec"] --> Domain["推断 candidateDomains"]
    Spec --> Props["收集所有 property / action"]
    EntityList["HA 全部实体"] --> Match{"按领域 + 名称匹配"}
    Match --> Score["domain 契合 + 最长公共子串 + entity 前缀加成"]
    Score --> Assign["全局分配：一个属性只留一条、一个实体只用一次"]
    Assign --> Proposal["Proposal 产出：OK / NEEDS_CHOICE / UNSUPPORTED"]
    Proposal --> Check{"supported?"}
    Check -->|"true"| Accept["可勾选生成"]
    Check -->|"false"| ShowReason["展示原因，不静默写坏规则"]
    Accept --> Final["写入 haMap"]
```

**图表来源**
- [bridge/HaAutoMapper.java:35-170](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L35-L170)

#### 候选状态

| Status | 含义 | 界面行为 |
| --- | --- | --- |
| `OK` | spec 与 HA 能力可对应 | 可直接用 |
| `NEEDS_CHOICE` | 枚举有缺口、档位靠推断或实体需要更换 | 用户确认后生成 |
| `UNSUPPORTED` | HA 完全没这个能力 | 只展示原因 |

`Proposal.toJson()` 会根据槽位生成 `enumMap`，只有在 `round` 为真且枚举非空时才写出 `enumRound`。只读同步规则不设 `read`，因此会回写。预览行会显示「仅读取 state」「attributes.x」「主状态 state」以及下发服务信息。

#### 重复上报过滤与限制

整机识别的全局分配有两个硬性约束：

1. **一个属性只保留一条规则。** 如果同一 `prop` 被多个实体命中，只会留下一条。
2. **一个实体只能用一次。** 避免邻居设备的实体抢走本机最重要的 `2:1` 电源映射。

批量识别还有几类限制需要注意：

| 现象 | 原因 | 处置 |
| --- | --- | --- |
| 同型号有多台设备 | entity 前缀加成失效 | 人工核对结果 |
| 集成命名毫无共性 | 前缀加成失效 | 人工调整 |
| 只读传感器 | 无下发能力 | 只做 HA → 米家单向 |
| 名称翻译差 | 选项按顺序补齐并标「需确认」 | 核对后再勾选 |
| 数量不一致 | 如「设备位置」类选择器 | 不生成候选 |

自动生成的 `number` 档位偏移按 `HA min − 米家 range 起点` 计算，所以 `0/1/2` 对应 `2/3/4` 这种场景不需要手写 `numOffset`。剔掉无效顶档后，剩余档位会按剩下的个数重算百分比落点。

**章节来源**
- [bridge/HaAutoMapper.java:35-170](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L35-L170)
- [HA_BRIDGE.md:130-170](file://HA_BRIDGE.md#L130-L170)

### 回读与双向同步

#### 方向一：米家 → HA

当米家面板接受一条控制命令后，桥接层调用 HaBridge 的属性写入或 action 入口，再把结果 POST 到 HA 的服务接口。这个方向是实时触发的，但网络失败始终被吞掉，不会阻塞米家。

为了避免滑条拖动时把 HA 打满，同一属性的多次下发在 **180ms 内合并**，只发最后一次。

#### 方向二：HA → 米家

HA → 米家不是长连接，而是通过 `pollThrottled()` 轮询 `GET /api/states`。触发点是米家读取设备列表的路径，因此轮询跑在米家进程里，不会因为 MIUI 杀掉模块进程而消失。

轮询具备以下保护：

| 保护 | 作用 |
| --- | --- |
| 时间戳节流 | 默认 1500ms，下限 500ms |
| 并发锁 | 同一个 HA 拉取只允许一个在飞 |
| 重复触发合并 | 首页恢复与详情页返回等触发点在 700ms 内只拉一次 |
| 指数退避 | 连续失败按 3s / 10s / 30s / 60s 拉长间隔 |
| 失败摘要去重 | 相同失败不再刷屏打印诊断日志 |

轮询成功后清零 `sFailStreak`，恢复正常间隔；失败时记录连续次数。

#### applyRemote 为何不回调 HA

HA 回写的值是 `applyRemote()` 直接落到 `DeviceStateStore` 的状态机，而不是通过普通的写入路径。普通写入路径会触发向 HA 的反写，这会形成回环。因此回读只改状态机、不调回 HA。

状态机还会维护本地写入保护：如果刚由本端发起写入，短周期内不允许 HA 的旧值把它盖回去。这解决的是「点开详情页 → HA 还没更新 → 轮询读到旧的 off → 本地被改回 off → 再次显示关」这类时序问题。硬上限最初设计为 4 秒，后来收紧到 15 秒，并在 30 秒兜底条件满足时撤牌。

#### state.json 的落盘与去抖重载

`DeviceStateStore.reloadFromSource()` 不是简单地替换整个状态表，而是在进入同步块之前先把本进程尚未落盘的脏键先写一遍。如果落盘失败，就放弃这次重载、保留内存中的新值——这比显示错误的旧值更安全。

重载期间如果本进程又写了新值（写序列号变化），就直接跳过这次整表替换。这是一个针对 TOCTOU 窗口的保护：多进程副本交错写入时，不会因为“最后落盘者”覆盖掉别的进程刚刚写入的数据。

状态文件变更由 ContentObserver 观察，但连续通知会进 `scheduleReload()` 去抖，**250ms 内的多次通知合并为一次后台重载**。真正的解析和替换发生在 `mijia-state-io` 后台线程，避免在米家主线程上解析整份 JSON。重载完成后，还会在主线程刷新所有已存在的设备 Bean，使卡片和详情页跟随最新的 `state.json`。

```mermaid
sequenceDiagram
    participant HA as "Home Assistant"
    participant Bridge as "HaBridge"
    participant HTTP as "HaHttp"
    participant Store as "DeviceStateStore"
    participant UI as "米家 UI"

    Bridge->>HTTP: "GET /api/states"
    HTTP-->>Bridge: "实体快照"
    Bridge->>Store: "applyRemote(state)"
    Store->>Store: "合并 dirtyKeys 并持久化"
    Store->>UI: "异步刷新设备 Bean"
    Note over Bridge,HTTP: "failStreak 连续失败时指数退避"
    Note over Store,UI: "250ms 去抖合并重载通知"
```

**图表来源**
- [bridge/HaBridge.java:430-515](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L430-L515)
- [core/DeviceStateStore.java:130-220](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L130-L220)

**章节来源**
- [bridge/HaBridge.java:400-520](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L400-L520)
- [core/DeviceStateStore.java:80-220](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L80-L220)
- [references/troubleshooting.md:70-100](file://skill/mijia-sim-ha-bridge/references/troubleshooting.md#L70-L100)

### 可粘贴示例与逐字段解释

#### 示例一：haMap

`ha-map-example.json` 提供的是一个合法的 JSON 数组，包含开关、亮度、空调模式、风扇档位、门锁等样例。

| 项 | 关键字段 | 说明 |
| --- | --- | --- |
| 第 1 条 | `prop`、`entity`、`on`、`off` | 最基础的灯开关 |
| 第 2 条 | `attr`、`numService`、`numAttr`、`numScale` | 亮度从 0–100 换算到 0–255 |
| 第 3 条 | `attr`、`enumMap` | 空调模式：米家整数 ↔ HA 字符串 |
| 第 4 条 | `attr`、`numService`、`numAttr`、`enumMap`、`enumRound` | 7 档风扇折算为 14/29/43/.../100，回读就近匹配 |
| 第 5 条 | `on`、`off`、`enumMap` | 门锁配对：`unlocked` 必须排第一 |

实际使用中，这一数组可以复制到编辑器的「HA 映射」弹窗中保存。如果某条规则只是复制示例，记得把 `entity` 改成自己 HA 里的真实实体 id。

**章节来源**
- [skill/ha-map-example.json:1-38](file://skill/mijia-sim-ha-bridge/assets/ha-map-example.json#L1-L38)
- [references/ha-bridge-mapping.md:30-120](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L30-L120)

#### 示例二：forwardMap

`forward-map-example.json` 演示了「假设备 → 真设备」的转发，其中同时包含透传与改写两类规则。

| 项 | 关键字段 | 语义 |
| --- | --- | --- |
| 第 1 条 | `from`、`to`、`kind` | `kind=property`，把假设备的 `2:1` 透传给真设备 `2:1` |
| 第 2 条 | `from`、`to`、`kind` | `kind=action`，假设备 `2:3` 的动作转到真设备 `3:1` |
| 第 3 条 | `from`、`value`、`toAction`、`toDid`、`args` | 只在下发值为 `"1"` 时命中，并改写动作、did 与参数 |

| 字段 | 是否必填 | 说明 |
| --- | --- | --- |
| `from` | 是 | 假设备侧的 `siid:编号` |
| `to` | 否 | 真设备侧编号，缺省等于 `from` |
| `kind` | 是 | `property` 或 `action` |
| `toDid` | 否 | 目标真设备；缺省使用 `forwardDid` |
| `value` | 否 | 命中条件；动作模式下只作命中条件 |
| `toProperty` | 否 | 转为 `setPropertyValue` |
| `toAction` | 否 | 转为 `doAction`，与 `toProperty` 同时存在时动作优先 |
| `args` | 否 | `[{"name":"key","value":值}]` |

值得注意的是：`from` 的类型意义取决于 `kind`，`kind` 不是装饰字段。此外，`value` 在属性模式下既是命中条件也是写入值，而在动作模式下只是命中条件，留空代表不限制。

**章节来源**
- [skill/forward-map-example.json:1-24](file://skill/mijia-sim-ha-bridge/assets/forward-map-example.json#L1-L24)
- [references/real-device-forward.md:35-75](file://skill/mijia-sim-ha-bridge/references/real-device-forward.md#L35-L75)

#### 示例三：voice.json 触发 HA service

`voice.example.json` 是语音规则示例，它把中文短语映射到 HA 的 service 调用。

| 顶层字段 | 含义 |
| --- | --- |
| `enabled` | 是否启用语音规则集 |
| `minLen` | 口令最短长度 |
| `maxLen` | 口令最长长度 |
| `dedupMs` | 重复口令去抖毫秒数 |
| `rules` | 每条规则一个 `phrase` → `service` 的映射 |

每条规则至少包含：

| 字段 | 作用 |
| --- | --- |
| `phrase` | 用户说的中文短语 |
| `service` | 要调用的 HA service，如 `switch.turn_on` |
| `entityId` | 目标 HA 实体 id |
| `payload` | 扩展参数，温度例子传入 `{ "temperature": 26 }` |

注意事项：

- `service` 和服务名解析的约定与 haMap 一致，最好带上域，例如 `switch.turn_on`。
- `entityId` 要与 HA 开发者工具中的实体 id 一致。
- `dedupMs` 控制短时间内的重复口令是否被过滤，避免喊两遍就执行两次。
- 语音路线与 haMap 是两条独立通道；语音只负责“说一句话就调 HA service”，不负责设备状态回读。

**章节来源**
- [assets/voice.example.json:1-26](file://app/src/main/assets/voice.example.json#L1-L26)
- [HA_BRIDGE.md:165-170](file://HA_BRIDGE.md#L165-L170)

### 排障步骤

#### HA 报 401 或 403

| 检查项 | 操作 |
| --- | --- |
| 令牌是否存在 | 去 HA 个人资料 → 安全 → 长期访问令牌查看 |
| 是否过期或被撤销 | 重新创建，重新粘贴 |
| 是否多出空格 | 检查复制时是否带入首尾空格 |
| 测试连接返回什么 | 在 HA 连接设置中直接测，看是 401 还是连不上 |

#### HA 报 404

404 最常见的原因是地址不是 HA 服务端点：

| 可能原因 | 正确形式 |
| --- | --- |
| 端口写成 `80` 或 `443` | `http://IP:8123` |
| 带了 Lovelace 路径 | 不要写 `/lovelace` 之类的页面路径 |
| 只写了服务名没写域 | 写 `light.turn_on`，而不是 `turn_on` |
| 地址后缀多了一个斜杠 | 程序会自动去掉末尾斜杠，但不要故意多写 |

#### entity 未出现

| 症状 | 原因 | 处置 |
| --- | --- | --- |
| HA 里有实体但面板不动 | 实体拼错或未创建 | 先在 HA 开发者工具确认实体 id |
| `entity` 存在但 `attr` 没有对应键 | `attr` 写错 | 核对 attributes 实际键名 |
| 用了 select 但未用第 4 段 | 没有 on/off | 用 `caseMap` 或 `actionPayload` 传 option |
| 自动识别没生成这条 | spec 和 HA 能力对不上 | 查看 `UNSUPPORTED` 的原因 |
| 只看到 HA 面板没反应 | 忘记打开编辑页的 HA 映射开关 | 打开开关并重新保存 |

#### 状态不同步

| 现象 | 原因 | 处置 |
| --- | --- | --- |
| HA 改了，米家面板不动 | `read:"false"` | 删除该字段 |
| 轮询间隔太长 | 实体很多或间隔过大 | 调到 3000–5000ms，减少规则 |
| 属性键名不符 | `attr` 与 HA attributes 不一致 | 对照开发者工具核对 |
| 切模式后风速自己变 | `modeResetFan` 默认 true | 写成 `"false"` |
| 改了 haMap 不生效 | root 兜底文件或同一 prop 多条 | 用 `getReport` 看 `configSource`，去重 |
| 数值差固定值 | 只配了 `numScale` 没配 `numOffset` | 按 `mi*scale+offset` 补偏移 |
| 色温不准 | mired 到开尔文是非线性换算 | 米家侧只映射开关与亮度，色温交给 HA 模板 |
| 同一属性两条规则 | 后面的被忽略 | 删掉重复项，靠前那条生效 |

#### 诊断工具速查

| 工具 | 位置 | 主要用途 |
| --- | --- | --- |
| 一键体检 | 体检与调试 | 判断根/作用域/连通性等基础健康 |
| 实时调试 | 体检与调试 | 看 Hook 命中、属性读写、`op=` / `out=` |
| 诊断包 | 体检与调试 | 导出脱敏配置与流水 |
| Provider 报告 | adb | 用 `configSource` 判断配置真实来源 |

诊断包的常用命令形式为读取模块的配置内容，输出里的 `configSource` 如果是 `provider`，说明读的是界面保存的 config；如果是 `file`，说明被 root 兜底文件接管。不要把 root 目录下的文件内容直接当成生效证据，因为米家进程不一定读它。

**章节来源**
- [references/troubleshooting.md:1-116](file://skill/mijia-sim-ha-bridge/references/troubleshooting.md#L1-L116)
- [references/ha-bridge-mapping.md:120-173](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L120-L173)
- [HA_BRIDGE.md:140-174](file://HA_BRIDGE.md#L140-L174)

### 性能与限制

| 类别 | 约束 |
| --- | --- |
| 轮询方式 | REST 拉取，不支持 WebSocket 推送与模板渲染 |
| 最低轮询间隔 | 500ms |
| 大量实体 | 建议把间隔调到 3000–5000ms |
| 连续滑条 | 同一属性 180ms 内合并为一次下发 |
| 失败后退避 | 3s / 10s / 30s / 60s，成功一次即恢复 |
| 并发拉取 | 同一时刻只允许一个 `/api/states` |
| HA → 米家延迟 | 轮询粒度，通常约 1–2 秒 |
| 语音 | 不走 haMap 通道，需使用语音规则 |
| HA → 米家回写 | 只写状态机，不回调 HA，避免回环 |
| 网络失败 | 一律被吞掉，不阻断真实设备 |

整体性能的关键不在单次 HTTP 请求，而在于三个高频路径：

1. **设备列表上的轮询入口**：`pollThrottled()` 每次都会判断节流与配置指纹，因此节流必须在重载之前做。
2. **状态落盘与重载**：`DeviceStateStore` 把落盘与重载放到 `mijia-state-io` 线程，并用 250ms 去抖。
3. **禁用启停清单缓存**：`enabledDevices()` 会按 `devices.size()`、`updatedAt`、`injectEnabled` 做校验码复用结果，只在设备清单真正变化时重新排序和冻结。

**章节来源**
- [bridge/HaBridge.java:400-520](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L400-L520)
- [core/DeviceStateStore.java:130-220](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L130-L220)
- [core/SimConfig.java:155-210](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L155-L210)
- [references/troubleshooting.md:85-110](file://skill/mijia-sim-ha-bridge/references/troubleshooting.md#L85-L110)

### 结论

HA 桥接的设计目标是让「假设备 ↔ HA」在有限范围内双向可用：米家侧的动作尽量准确下达到 HA，HA 的状态尽可能在下一个轮询周期回写到状态机。它牺牲了部分理想特性换取稳定性——不使用长连接、失败不抛给米家、回读不产生回环，并把连接、超时、鉴权和状态重载收敛到少量核心类中。

对使用者来说，最容易出错的三点通常是：

1. **连接层**：`401`/`403` 多半来自令牌，`404` 多半来自端口或服务名。
2. **映射层**：`prop` 唯一生效、`attr` 只影响读、`enumMap` 大小写敏感，服务名要带域。
3. **回写层**：`read:false`、`attr` 写错或本轮还没轮训到，是「HA 变了面板不动」最常见的三种原因。

完成配置后的最小验收是：面板开关能影响 HA，HA 状态能在几个轮询周期内反映到面板；滑动亮度按 scale/offset 换算正确；断网时不会出现卡死米家。

## v510 修订：v502–v510 的增补（2026-12-10 手工补写）

> 本节由维护者手工补写，不是 Qoder 自动导出内容。导出基准为 `ba9275b`（v499），此处按 v510 代码现状补齐 v502–v510 的缺口。引用行号以提交 `459fcac` 为准。

两个入口的分工没变，但 v510 起行为有两处变化：

| 入口 | 位置 | v510 变化 |
| --- | --- | --- |
| 整机自动识别（一台设备一次配完） | [DeviceEditActivity.java:840](file://app/src/main/java/com/mijia/devicesim/ui/DeviceEditActivity.java#L840) | 结果与现有 `haMap` **合并**：本次生成覆盖同名 `prop`，其余旧条目保留，弹窗提示「保留原有 N 条手工规则（同名属性以本次为准）」 |
| 从 HA 选实体（单条反向映射） | [DeviceEditActivity.java:953](file://app/src/main/java/com/mijia/devicesim/ui/DeviceEditActivity.java#L953) / [DeviceEditActivity.java:1353](file://app/src/main/java/com/mijia/devicesim/ui/DeviceEditActivity.java#L1353) | 开关实体按名字落位（童锁 → 童锁属性，不再抢总电源）；没有 device_class 的 binary_sensor 也能生成只读规则 |

建议的操作顺序：

1. 先跑「整机自动识别」，读提示里「没认出的属性」——现在每条后面带 `候选：实体(分数)`，分数 ≥10 就是算法认为够得上匹配线的实体，照着补一条最快。
2. 逐值要核对的（风速档位、模式枚举、门锁状态）走「从 HA 选实体」单条确认；`待确认` 的默认不勾选。
3. 风速这类「米家 9 档 / HA 只有 6 个百分比值」的，v510 生成时就并档并把被并的档标「忽略」；面板真能选到被并的档，就把下拉改回原档位再重算一次，两处 `refitPercent` 会给出同样结论。

`haMap` 的字段口径没变：`prop` / `entity` / `attr` / `on` / `off` / `numService` / `numAttr` / `enumMap` / `numScale` / `numOffset` / `read`，字段语义见本页前面各节的表。

**v510 增补来源**
- [DeviceEditActivity.java:840](file://app/src/main/java/com/mijia/devicesim/ui/DeviceEditActivity.java#L840)
- [HaAutoMapper.java:2277](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L2277)
- [HaAutoMapper.java:2014](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L2014)
- [HaAutoMapper.java:1167](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1167)

## v519 修订：v511–v519 的增补（2026-12-10 手工补写）

> 与前一处「v510 修订」相同，本节为手工补写。引用文件以 v519（`c586cf2` + v519 文档提交）为准。

这一段补齐 v511–v519 对「映射可配置性」的改动，字段口径未变：

| 能力 | 版本 | 行为 |
| --- | --- | --- |
| 模式跨实体分发 | v511–v513 | `caseMap` 从一个米家值落到多个 HA 实体（select 选项 + 互斥 switch），覆盖 climate `hvac_mode`、fan `preset_mode`、humidifier `mode`、water_heater `operation_mode`、media_player `source`；一个实体最多承载 6 条规则 |
| 档位逐档手选 | v514 | HA 档数多于米家时按等距挑（3 档 ↔ 4 档 → 1/3/4），确认行常显下拉；只读数值按量纲自动换算（µg/m³↔mg/m³=1000、Pa↔kPa=0.001、L/min↔ml/min=0.001），可手填倍数 |
| 编辑当前配置 | v515 | `planFromHaMap` 把 `extra.haMap` 反向展开成同一张确认表（`enumMap`/`caseMap` 还原为逐档、只读数值沿用 `numScale`），写入只覆盖同名 `prop` |
| 改挂实体 | v516–v518 | 开关类候选 `switch`/`input_boolean`/`fan`/`light`/`climate`（选中后 `on`/`off` 换新域）；只读数值候选 `sensor`/`number`/`input_number` 及带数值属性的 `climate`/`weather`（`numericAttrOf` 取 `current_temperature`、`current_humidity`）；下发型数值仅同域换 |
| 候选可筛可搜 | v517 | 改挂弹窗按候选实际存在的 domain 生成类型 chip，支持关键词过滤、匹配计数、当前生效项标记 |
| 两套入口口径统一 | v518 | `readOnly` 改为「没有任何下发服务」，旧配置的 `read:true` 不再把带 `on`/`off` 的规则降级成只读；编辑态复用首次识别的标题与说明 |
| 弹窗提速 | v519 | 实体清单进程内缓存（20 秒秒开、2 分钟内先给旧清单再后台刷新），编辑页与映射弹窗预取；整机识别打分移到后台线程，`kindOf` 与名称索引按属性缓存 |

对应实现：`HaAutoMapper.repointCandidates` / `filterRepoints` / `numericAttrOf` / `planFromHaMap`、`DeviceEditActivity.showRepointPicker` / `applyRepoint`、`HaBridge.prefetchEntities`。

**v519 增补来源**
- [HaAutoMapper.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java)
- [DeviceEditActivity.java](file://app/src/main/java/com/mijia/devicesim/ui/DeviceEditActivity.java)
- [HaBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java)
