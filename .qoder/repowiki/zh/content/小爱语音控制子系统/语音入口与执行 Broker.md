# 语音入口与执行 Broker

<cite>
**本文引用的文件**
- [XiaoaiTextHook.java](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java)
- [VoiceMatcher.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java)
- [VoiceBridge.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java)
- [VoiceRuleStore.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java)
- [DelayedVoiceTasks.java](file://app/src/main/java/com/mijia/devicesim/voice/DelayedVoiceTasks.java)
- [CallLog.java](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java)
- [ConfigChannel.java](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java)
- [HaHttp.java](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java)
- [LocalForwardDispatcher.java](file://app/src/main/java/com/mijia/devicesim/bridge/LocalForwardDispatcher.java)
- [HaBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java)
</cite>

## 目录

1. [简介](#简介)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [详细组件分析](#详细组件分析)
6. [依赖关系分析](#依赖关系分析)
7. [性能考虑](#性能考虑)
8. [故障排查指南](#故障排查指南)
9. [结论](#结论)
10. [附录：完整用例与 CallLog 输出](#附录完整用例与-calllog-输出)

## 简介

本节说明小爱同学手机端的「语音入口到 Home Assistant REST」完整链路。整个过程分为四个阶段：文本捕获、口令归一化与命中、执行桥接和日志落盘。

入口由 `XiaoaiTextHook` 承担，它不依赖小爱内部混淆类，只挂系统 `TextView.setText` 与 `append`；拿到用户显示在对话气泡中的文本后，交给 `VoiceMatcher` 做四层匹配，命中后再由 `VoiceBridge.fire` 把 `entity_id` 与服务名称发到 HA；结果统一通过 `CallLog.record` 记录 outcome。延时任务、多设备消歧、拒绝话术提示和 Toast 收敛都属于这一条链路的配套机制。

该链路需要与面板控制路由区分：`HaBridge` 绑定米家进程的设备属性写入路径，用于把「用户在米家面板操作」同步到 HA；而 Voice 入口是独立的语音业务通道，有自己的规则表、去重策略和失败容忍策略。

## 项目结构

语音入口与执行 Broker 分布在三个命名空间：

| 包 | 职责 |
|---|---|
| `hook` | 通过 Xposed 挂载 `TextView.setText` / `append`，负责安装时机、进程判断、防重入、过滤反馈文本、消歧窗口、延时登记和拒绝话术提示 |
| `voice` | 口令解析（`VoiceRuleStore.Config`）、模糊匹配（`VoiceMatcher`）、HA 执行（`VoiceBridge`）与延迟任务（`DelayedVoiceTasks`） |
| `core` | 配置通道（`ConfigChannel`）、HTTP 统一出口（`HaHttp`）和调用流水（`CallLog`） |
| `bridge` | 面板侧的 `HaBridge` 以及小爱侧本地转发调度器 `LocalForwardDispatcher` |

```mermaid
graph TB
    ASR["小爱 ASR<br/>用户语音"] --> Hook["XiaoaiTextHook<br/>setText / append"]
    Hook --> RuleCfg["VoiceRuleStore.Config<br/>enabled / dedupMs"]
    RuleCfg --> Matcher["VoiceMatcher<br/>四层匹配 + 三道闸"]
    Matcher --> Match{"命中?"}
    Match -->|否| Miss["候选文本或冲突拦截"]
    Match -->|是| Bridge["VoiceBridge.fire"]
    Match -->|延时| Delay["DelayedVoiceTasks.enqueue"]
    Bridge --> HTTP["HaHttp.open"]
    HTTP --> HA["Home Assistant REST"]
    Bridge --> CallLog["CallLog.record"]
    Hook --> Reject["拒答窗口 toast"]
    Hook --> Disambig["v407 消歧窗口"]
    Hook --> LocalFwd["LocalForwardDispatcher"]
```

**图表来源**
- [XiaoaiTextHook.java:110-360](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L110-L360)
- [VoiceMatcher.java:25-200](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L25-L200)
- [VoiceBridge.java:105-190](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L105-L190)
- [HaHttp.java:20-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L20-L69)

## 核心组件

### XiaoaiTextHook：文本捕获入口

`XiaoaiTextHook` 是语音链路的唯一外部切入点，所有公共状态都以静态字段维护，供 `install`、`onText`、消歧处理和 Toast 共用。

关键状态包括：

| 字段 | 含义 |
|---|---|
| `sCtx` | `Application` 生命周期里拿到的 `Context` |
| `sLastText` / `sLastFire` | 最近文本和最近下发时间，用于 `dedupMs` 去抖 |
| `sConfig` / `sConfigMtime` | 口令表缓存及其 mtime 判新逻辑 |
| `sLastHitPhrase` / `sLastHitTs` | 最近命中的口令及时间戳，作为拒绝话术窗口基准 |
| `sRewriting` | 防止反馈改写引发 setText 二次命中 |
| `REWRITE_WINDOW_MS` | 10 秒内的小爱拒绝话术窗口 |
| `DISAMBIG_WINDOW_MS` | v407 的 15 秒消歧窗口 |
| `ORDINAL` | 「第 N 个」序号正则 |
| `sLastFiredSig` / `sLastDelaySig` | 已执行默认指令签名和已登记的延时任务签名 |
| `TOAST_DEDUP_MS` | v408 的 2500 ms Toast 文案去重 |

安装过程包含三部分安全设计：

1. `Application.onCreate` 只在 `sCtx` 为空时赋值，避免后续被替换覆盖。
2. `setText` 成功后打印 `TextView.setText 已挂载`；`append` 挂载抛异常时改为降级跳过，不中断安装流程。
3. 两套 hook 都先判断 `sRewriting`，再检查参数非空，再跳过以 `✓` 开头的反馈文本，最后才走 `onText` 和 `maybeRewriteReject`。

```mermaid
flowchart TD
    Install["install(lpparam)"] --> Ctx["尝试从 ActivityThread 取 Application"]
    Ctx --> SetOnCreate["hook Application.onCreate"]
    SetOnCreate --> TrySetText["try catch 挂载 setText"]
    TrySetText --> TryAppend["try catch 挂载 append"]
    TryAppend --> Done["安装完成：setText 成功，append 失败可降级"]

    onText["onText(text)"] --> NullEmpty{"为空?"}
    NullEmpty -->|是| Exit["直接返回"]
    NullEmpty -->|否| LoadCfg["读取 VoiceRuleStore.Config"]
    LoadCfg --> Enabled{"启用且 rules 非空?"}
    Enabled -->|否| Exit
    Enabled -->|是| LenCheck{"minLen/maxLen"}
    LenCheck --> Dedup{"重复文本 &lt; dedupMs?"}
    Dedup -->|是| Exit
    Dedup -->|否| DisambigCheck["v407 多设备消歧检查"]
    DisambigCheck --> CancelCheck{"取消延时口令?"}
    CancelCheck -->|是| ClearTasks["清延时并登记记录"]
    CancelCheck -->|否| DelayParse["解析句首时长"]
    DelayParse --> Resolve["VoiceMatcher.resolve"]
    Resolve --> Hit{"HIT / CONFLICT / MISS"}
```

**图表来源**
- [XiaoaiTextHook.java:115-180](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L115-L180)
- [XiaoaiTextHook.java:236-360](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L236-L360)

#### 去抖、长度限制与防重入

去抖条件是「当前 trim 文本等于 `sLastText` 且距离上次下发小于 `dedupMs`」。`dedupMs` 默认 1200 ms，最小值 200 ms，来自 `VoiceRuleStore.read` 解析后的 `config.dedupMs`。

防重入靠两件事：

- 反射改写回调中再次进入时跳过，避免模块内部写 UI 触发新的 setText。
- 反馈文案统一以 `✓` 开头；`set`/`append` 钩子遇到这种文本立即返回，保证不会因含「打开」「关闭」等词形成自环。

#### 拒绝话术窗口

小爱在命中后会回一句「暂不支持这个操作」之类的话术，其 TTS 由系统合成、无法直接修改。代码的策略是不改气泡文字，而是在命中窗口内弹一条短 toast，让用户把 AI 回复与模块实际动作分开看。判定条件是：

1. 不在 `sRewriting` 分支中。
2. 文本经 trim 后包含任一 `REJECT_MARKERS` 片段。
3. `sLastHitPhrase` 非空且距 `sLastHitTs` 不超过 `REWRITE_WINDOW_MS`。
4. 同一拒绝字符串在 `REWRITE_WINDOW_MS` 内只显示一次。

Toast 本身使用单例实例，`sToast` 为 null 时创建，否则用 `setText` 覆盖；同文案在 `TOAST_DEDUP_MS` 内直接跳过。

#### 多设备消歧窗口 v407

当多个同名虚拟设备同时存在时，小爱会弹出选卡片。此时卡片按钮的 `setText` 也经过同一钩子，如果逐条命中就会把两个开关全打开。`maybeHandleDisambiguation` 的处理顺序是：

| 步骤 | 判断条件 | 行为 |
|---|---|---|
| ① | 问句包含「你想操作第几个」「你想控制哪个」「你想开哪个」「你想执行哪个」「你有...第几个」 | 按原文出现位置抽出候选规则，数量少于两条则退回冲突逻辑 |
| ② | 窗口期内收到「第 N 个」序号 | 按序号选取规则，若尚未自动执行过就 `fireRule` |
| ③ | 窗口期内文本等于候选规则 `phrase` | 视为 UI 选项，打日志后吞掉 |
| ④ | 默认指令目标位于候选集合内 | 未提前下发且不重叠在待执行延时任务时自动选定目标 |

默认指令的自动选择还会检查 `sLastDelaySig`；若 30 分钟内已有相同目标的延时任务，就不再点击卡片，让定时器决定何时执行。

已经执行的默认指令签名和延时任务签名分别记录在 `sLastFiredSig`/`sLastFiredTs` 与 `sLastDelaySig`/`sLastDelayTs`，两者都在 `fireRule` 和延时登记时更新，从而避免「用户原话命中」与「随后卡片自动选定」对同一条服务重复下发。

#### 延迟口令处理

延时语法形如「30分钟后关闭次卧空调」，由 `DelayedVoiceTasks.parse` 提取分钟数，再拿剩余口令走 `VoiceMatcher.resolve`。命中则调用 `enqueue` 写入 `delayedtasks.json`，并把 `service`、`entityId`、payload 与 phrase 保存起来；登记成功时记录 `sLastDelaySig`，失败时记录延时登记失败 outcome。取消延时语句优先于普通延时解析，清除计数通过 `DelayedVoiceTasks.clear` 返回。

#### 匹配与本地转发

真实命中使用 `VoiceMatcher.resolve(t, cfg.rules, cfg.aliases, cfg.defaults)`。返回结果为：

| Probe.kind | 处理方式 |
|---|---|
| `HIT` | 记录 `sLastHitPhrase/sLastHitTs`，日志 output 为 rule.service；模糊命中额外弹 toast 告知实际识别的目标；然后发 `VoiceBridge`，并在带 `localForward` 时调用 `LocalForwardDispatcher.enqueue` |
| `CONFLICT` | 记录 `口令冲突·已拦下`，不再下发 |
| `MISS` | 记录 `候选文本`，供真机确认是否走到 `setText` |

模糊命中会被静默执行，Toast 只做提示，避免用户在小爱气泡之外产生第二套反馈。

#### 异常兜底

`onText` 整体放在 try-catch 中；发生异常时写入 `CallLog`，op 固定为 `ASR`，outcome 是 `解析异常` 加异常信息，note 是 `asr-error`。这条兜底保证 hook 层异常不会影响宿主应用。

**小节来源**
- [XiaoaiTextHook.java:115-180](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L115-L180)
- [XiaoaiTextHook.java:180-245](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L180-L245)
- [XiaoaiTextHook.java:236-360](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L236-L360)
- [XiaoaiTextHook.java:360-550](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L360-L550)

### VoiceMatcher：归一化与命中

`VoiceMatcher` 不参与持久化，也不接触 HTTP。它接收 `VoiceRuleStore.Rule` 列表、别名表和默认指令映射，返回 `Probe`。

匹配层次：

| 层级 | 说明 |
|---|---|
| 精确包含 | 最高优先级 |
| 语序颠倒 | 要求动作词位于口令首尾且与主体相邻 |
| 归一化包含 | 去除空格标点、全角转半角、中文数字转阿拉伯、同音字归一并包含 |
| 受限编辑距离 | 滑窗比较允许 1~2 字差异 |

保护闸门包括：

| 闸门 | 作用 |
|---|---|
| 数字序列必须完全一致 | 26 度不会误认为 24 度 |
| 反义词对必须一致 | 打开 / 关闭、制冷 / 制热、开始 / 停止、强 / 弱 |
| 疑问句或否定句不做模糊触发 | 明确阻断 |
| 并列最佳候选时放弃 | 有歧义宁可不触发 |
| 同长口令指向不同动作时放弃 | 避免静默选择第一条 |

`resolve` 在 `defaults` 非空时先拿默认指令 key 做一次虚拟匹配；key 命中后以目标口令重新走完整匹配，匹配成功才标记 `via` 为目标口令。这样「打开除醛仪」这类泛化口令即使字面撞车也不会被早期冲突检测直接拦死。

`Match.fuzzy()` 返回 true 的条件是 `distance > 0` 或 `way` 为 `归一化`，供入口层决定是否弹识别提示。

**小节来源**
- [VoiceMatcher.java:25-200](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L25-L200)

### VoiceRuleStore：口令表与配置

`read(Context)` 采用三条读取路径：

1. root 文件的 `voice.json`。
2. Provider 调用返回 `CALL_GET_VOICE` 的内容，并镜像到本进程的 `mijia_devicesim_voice.json`。
3. 本地镜像文件。

任一阶段读取成功都会镜像一份，解决 MIUI 阻止跨应用 Provider 后冷启动无配置的问题。解析失败时退化为 `enabled = false` 的空配置，不会抛出异常影响上层。

`Config` 暴露的关键字段包括：

| 字段 | 类型 | 默认语义 |
|---|---|---|
| `enabled` | boolean | false 时整条入口短路 |
| `minLen` | int | 至少 2，不大于 `maxLen` |
| `maxLen` | int | 最大 60，不小于 `minLen` |
| `dedupMs` | long | 至少 200，默认 1200 |
| `rules` | List&lt;Rule&gt; | 空列表时入口直接返回 |
| `source` | String | 表明最终来源 |
| `aliases` | Map | 设备名到其它叫法 |
| `defaults` | Map | 泛化口令到目标口令 |

`Rule.valid()` 要求 `phrase` 非空；`valid()` 还允许只有 `localForward` 的规则独立成立，但语音 BRIDGE 下发仍需 `service` 与 `entityId`。

**小节来源**
- [VoiceRuleStore.java:56-200](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L56-L200)

### VoiceBridge：REST 执行桥

`VoiceBridge` 是「语音 → HA REST」的唯一实现端点，与 `HaBridge` 解耦：它有自己的线程池、配置装载逻辑、路径转换和诊断流水。

配置装载 `reloadIfChanged` 使用三级兜底：

| 层级 | 读取方式 | 键名与来源 |
|---|---|---|
| 第一级 | `ConfigChannel.readConfigWithSource(ctx)` | `haBaseUrl`、`haToken`、`haEnabled` |
| 第二级 | `/data/local/tmp/mijia_devicesim/ha.json` | `baseUrl`、`token` |
| 第三级 | 仍为空则保持旧值 | 不重启请求线程 |

首次从 Provider 或 root 读到配置时，若 source 不是 `SOURCE_MIRROR`，会把完整 JSON 镜像到 `Consts.MIRROR_CONFIG`，使小爱进程在 Provider 不可用时也能读到底层地址。载入后的 `sig` 形如 `cfg|source|url|token` 或 `file|url|token`，只有 sig 变化才更新 `sBaseUrl` 与 `sToken`，这是热重载去抖的基本手段。

`fire` 负责规则校验、配置重载、`entity_id` 组装以及 payload 复制，然后通过 `fireRaw` 提交给线程池。`fireRaw` 负责：

1. 校验 `service` 与 `entityId` 非空。
2. 再次 `reloadIfChanged`。
3. 基址为空时直接记 outcome `未配置 HA` 并返回 false。
4. 把 point service 中的点号换成斜杠，拼成 `/api/services/<domain>/<service>`。
5. 放入单线程 daemon pool 执行 POST。
6. 根据响应码设置 outcome。
7. 在 finally 里写 `CallLog.record`。

HTTP 连接通过 `HaHttp.open`，连接超时 2000 ms、读超时 2500 ms，自动携带 `Authorization: Bearer <token>`、Accept 为 JSON、Content-Type 为 UTF-8 JSON。请求体为空时不设置 `DoOutput` 和 Content-Type，兼容 GET 场景。

**小节来源**
- [VoiceBridge.java:35-190](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L35-L190)
- [HaHttp.java:20-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L20-L69)

### DelayedVoiceTasks：延迟触发载体

`DelayedVoiceTasks` 负责把延时口令登记到共享配置，由米家进程中的延迟执行器到点消费。

- `parse` 支持小时、分钟、半小时、一刻钟等中文表达，返回值包含分钟数和剩余口令。
- `enqueue` 对相同 actionPhrase 且在 5 秒内的到期时间做去重，最多保留 50 条，写入时先用 `.tmp` 再替换，失败时仅记录日志。
- `read` 先走 Provider 主通道，再用 root 文件兜底，只保留 `executeAt > 0` 的有效项。

注意此处职责边界：`DelayedVoiceTasks` 本身负责任务登记与读取；真正的延时触发与 `FireRaw` 调用由外部的 `DelayedVoiceRunner` 完成，本模块以短语作为诊断输入传进任务。

**小节来源**
- [DelayedVoiceTasks.java:30-160](file://app/src/main/java/com/mijia/devicesim/voice/DelayedVoiceTasks.java#L30-L160)
- [DelayedVoiceTasks.java:160-217](file://app/src/main/java/com/mijia/devicesim/voice/DelayedVoiceTasks.java#L160-L217)

### CallLog：统一诊断流水

`CallLog.record` 的第一个字段 `op` 标识业务方向，语音链路主要使用 `OP_VOICE`；hook 自身使用 `ASR`。record 的 input/output/cost/note 分别来自各调用点的 phrase、如何命中、耗时和 note 标签。

GET 类条目会通过内部去重，1 秒内同一 did/key 只留第一条，减少面板刷新造成的冗余写入。flush 走专用后台线程，并以 `FLUSH_DELAY_MS = 800 ms` 合并突发。`recordQuiet` 不触发 flush，专门用于 provider 读超时等可能触发自激的场景。

**小节来源**
- [CallLog.java:40-200](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L40-L200)

## 架构总览

下图展示从用户说出口令到 HA REST 返回的全链路。

```mermaid
sequenceDiagram
    participant User as "小爱用户"
    participant App as "小爱对话框"
    participant Hook as "XiaoaiTextHook"
    participant Store as "VoiceRuleStore"
    participant Matcher as "VoiceMatcher"
    participant Task as "DelayedVoiceTasks"
    participant Bridge as "VoiceBridge"
    participant HTTP as "HaHttp"
    participant HA as "Home Assistant"
    participant Log as "CallLog"

    User->>App: 说出指令
    App->>Hook: TextView.setText(用户文本)
    Hook->>Hook: sRewriting / ✓ 前缀 / 去抖
    Hook->>Store: read(ctx) 取 Config
    Store-->>Hook: enabled / dedupMs / rules
    Hook->>Matcher: resolve(text, rules, aliases, defaults)
    Matcher-->>Hook: HIT / CONFLICT / MISS
    Hook->>Hook: sLastHitPhrase / sLastHitTs
    alt 命中且是延时格式
        Hook->>Task: enqueue(phrase, service, entityId, payload, minutes)
        Task-->>Hook: ok / failed
    else 命中且立即执行
        Hook->>Bridge: fire(ctx, rule, text)
        Bridge->>Bridge: reloadIfChanged
        Bridge->>HTTP: open(POST, /api/services/...)
        HTTP->>HA: 带 Authorization / entity_id
        HA-->>HTTP: 2xx / 4xx / 网络异常
        HTTP-->>Bridge: response code 或异常
        Bridge->>Log: record(op=VOICE, outcome)
        Hook->>Log: record(op=ASR, outcome, note)
    end
```

**图表来源**
- [XiaoaiTextHook.java:115-360](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L115-L360)
- [VoiceBridge.java:105-190](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L105-L190)
- [HaHttp.java:20-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L20-L69)
- [DelayedVoiceTasks.java:105-160](file://app/src/main/java/com/mijia/devicesim/voice/DelayedVoiceTasks.java#L105-L160)

## 详细组件分析

### VOICE 与 HA 面板两条路由的区别

| 维度 | VOICE 入口 | 面板路由 HaBridge |
|---|---|---|
| 触发方 | 小爱界面 `TextView.setText` / `append` | 米家面板接受后的属性写入或动作 |
| 配置来源 | 根文件 → Provider → 本机镜像 + `/data/local/tmp/mijia_devicesim/ha.json` | 设备 extra map 与 `ha.json` |
| 匹配对象 | `voice.json` 中的 `phrase` / `service` / `entityId` | 每条 SimDevice 的 `siid:piid`、`haEntityId`、`haProp` 等 |
| 容错策略 | 失败仍可被诊断；面板控制不允许失败传播给用户 | 文档明确要求失败总是被吞掉，绝不能崩溃米家 |
| 复用接口 | `fire` 与 `fireRaw` | 内部 `open` / `close` 配合 `HaHttp` |
| 日志 | OP_VOICE，input 与 output 均包含 phrase，note 标注 stage | OP_HA，记录米家 did、model、key、input、output |
| 主要风险 | 误触会真正向 HA 下发 | 误触会真正写入米家属性并反向同步 HA |

两条路径都最终可能访问同一个 HA base URL，但 VOICE 不关心米家设备的 siid/piid，也不参与设备元数据与属性回写循环。

**小节来源**
- [HaBridge.java:45-200](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L45-L200)
- [VoiceBridge.java:35-120](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L35-L120)

### 执行流程图

```mermaid
flowchart TD
    Enter["TEXT 进入 onText"] --> Trim["trim 并做空检查"]
    Trim --> Cfg["VoiceRuleStore.read(ctx)"]
    Cfg --> Check{"enabled / minLen / maxLen"}
    Check -->|拒绝| RecordMiss["记录 候选文本"]
    Check -->|通过| Dedup{"重复 & lt; dedupMs"}
    Dedup -->|拒绝| Return1["返回"]
    Dedup -->|通过| Disambig{"窗口内消歧?"}
    Disambig -->|是| HandleD["候选序号 / 默认目标 / 按钮文本"]
    Disambig -->|否| Cancel{"取消延时?"}
    Cancel -->|是| Clear["clear 定时任务"]
    Cancel -->|否| Delay{"有句首时长?"}
    Delay -->|是| Enqueue["登记 delayedtasks.json"]
    Delay -->|否| Resolve["VoiceMatcher.resolve"]
    Resolve --> MatchType{"Kind"}
    MatchType -->|HIT| Fire["sLastHitPhrase / ts + maybeRewriteReject"]
    MatchType -->|CONFLICT| Conflict["记录 口令冲突"]
    MatchType -->|MISS| RecordMiss
    Fire --> Local{"localForward?"}
    Local -->|是| Fwd["LocalForwardDispatcher.enqueue"]
    Local -->|否| End["结束"]
    Fwd --> End
```

**图表来源**
- [XiaoaiTextHook.java:236-360](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L236-L360)
- [XiaoaiTextHook.java:360-490](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L360-L490)

### VOICE 配置热载流程

```mermaid
flowchart TD
    Start["火前 reloadIfChanged"] --> ReadCfg["ConfigChannel.readConfigWithSource"]
    ReadCfg --> HasPayload{"有 json 且 haEnabled?"}
    HasPayload -->|是| Mirror["mirrorWrite 本机镜像"]
    HasPayload -->|否| ReadFile["读 /data/local/tmp/mijia_devicesim/ha.json"]
    Mirror --> Sig["构造 cfg|source|url|token"]
    ReadFile --> FileSig["构造 file|url|token"]
    Sig --> Changed{"sig != sConfigSig?"}
    FileSig --> Changed
    Changed -->|是| Apply["更新 baseUrl / token / sig"]
    Changed -->|否| End["直接返回"]
    Apply --> End
```

**图表来源**
- [VoiceBridge.java:70-135](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L70-L135)

### VOICE 去抖与签名去重

```mermaid
flowchart TD
    A["onText 或消歧"] --> B["更新时间与 sLastText"]
    B --> C{"是否为延时口令登记?"}
    C -->|是| D["sLastDelaySig = ruleSig(rule)"]
    C -->|否| E["sLastFiredSig = ruleSig(rule)"]
    D --> F["下次同样 service/entityId/phrase 会在窗口内被挡住"]
    E --> F
```

**图表来源**
- [XiaoaiTextHook.java:331-345](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L331-L345)
- [XiaoaiTextHook.java:486-500](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L486-L500)

### HTTP 请求时序

```mermaid
sequenceDiagram
    participant Caller as "调用方"
    participant Bridge as "VoiceBridge"
    participant Pool as "单线程语音线程池"
    participant Http as "HaHttp"
    participant Conn as "HttpURLConnection"
    participant HA as "HomeAssistant"
    participant Log as "CallLog"

    Caller->>Bridge: fireRaw(service, entityId, payload, phrase)
    Bridge->>Bridge: reloadIfChanged
    alt 无 base URL
        Bridge->>Log: outcome=未配置 HA
        Bridge-->>Caller: false
    else 有 base URL
        Bridge->>Pool: execute(runner)
        Pool->>Conn: open POST /api/services/...
        Conn->>Http: open(baseUrl, token, method, path, body)
        Http->>HA: Bearer token + entity_id
        alt 2xx
            HA-->>Conn: 2xx
            Conn-->>Pool: code
            Pool->>Log: outcome=HTTP 2xx 或具体状态码
        else 其他 HTTP
            HA-->>Conn: 4xx / 5xx
            Conn-->>Pool: code
            Pool->>Log: outcome=HTTP 错误码
        else 网络异常
            Conn-->>Pool: Exception
            Pool->>Log: outcome=异常 xxx
        end
        Pool->>Http: close
        Pool->>Log: record in all cases
    end
```

**图表来源**
- [VoiceBridge.java:125-195](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L125-L195)
- [HaHttp.java:33-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L33-L69)

### Toast 收敛流程

```mermaid
flowchart TD
    Need["feedbackToast(msg)"] --> Dup{"msg == sLastToastText<br/>且差值小于 TOAST_DEDUP_MS?"}
    Dup -->|是| Skip["直接跳过"]
    Dup -->|否| Save["更新 sLastToastText / sLastToastTs"]
    Save --> MainLoop["post 主线程"]
    MainLoop --> Exists{"sToast 为空?"}
    Exists -->|是| Create["makeText 创建"]
    Exists -->|否| Replace["setText + setDuration"]
    Create --> Show["show"]
    Replace --> Show
    Show --> Done["等待 Android 队列替换上一条"]
```

**图表来源**
- [XiaoaiTextHook.java:201-235](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L201-L235)

## 依赖关系分析

```mermaid
graph LR
    Xiaoai["XiaoaiTextHook"] --> VRS["VoiceRuleStore"]
    Xiaoai --> VM["VoiceMatcher"]
    Xiaoai --> VB["VoiceBridge"]
    Xiaoai --> DVT["DelayedVoiceTasks"]
    Xiaoai --> LFD["LocalForwardDispatcher"]
    Xiaoai --> CL["CallLog"]
    Xiaoai --> CC["ConfigChannel"]
    VoiceBridge --> HaHttp
    VoiceBridge --> ConfigChannel
    VoiceBridge --> CallLog
    DelayedVoiceTasks --> ConfigChannel
    LocalForwardDispatcher --> ConfigChannel
    LocalForwardDispatcher --> CallLog
```

**图表来源**
- [XiaoaiTextHook.java:9-20](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L9-L20)
- [VoiceBridge.java:10-20](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L10-L20)
- [DelayedVoiceTasks.java:5-15](file://app/src/main/java/com/mijia/devicesim/voice/DelayedVoiceTasks.java#L5-L15)
- [LocalForwardDispatcher.java:8-15](file://app/src/main/java/com/mijia/devicesim/bridge/LocalForwardDispatcher.java#L8-L15)

耦合特征如下：

| 依赖方向 | 松紧程度 | 说明 |
|---|---|---|
| `XiaoaiTextHook` → `VoiceRuleStore` | 低 | 只读 `Config`、`Rule`，不持有对象 |
| `XiaoaiTextHook` → `VoiceMatcher` | 低 | 只调用 `resolve`，不解析匹配细节 |
| `XiaoaiTextHook` → `VoiceBridge` | 中 | 传入 `Rule` 和 phrase，不感知 HTTP 实现 |
| `XiaoaiTextHook` → `DelayedVoiceTasks` | 低 | 只传原始 phrase 与解析后的 service/entityId |
| `VoiceBridge` → `ConfigChannel` | 中 | 读写 Provider、root 和本机镜像 |
| `VoiceBridge` → `HaHttp` | 高 | 完全复用超时、鉴权、body 写入与 close |
| `VoiceBridge` → `CallLog` | 高 | 每次请求或空配置都必须落一条 |
| `ConfigChannel` → 各模块 | 低 | 失败返回 null/false，不向上抛异常 |

未发现反向依赖导致的循环：`ConfigChannel`、`HaHttp` 和 `CallLog` 处于最底层，其余模块只单向引用它们。

## 性能考虑

| 环节 | 优化措施 | 目的 |
|---|---|---|
| 文本匹配 | `VoiceMatcher` 分层短路 | 先做最快且最可信的精确包含 |
| 入口去抖 | `dedupMs` 对比 `sLastText` | 防止同一条流式刷新反复匹配 |
| 配置缓存 | `sConfig` / `sConfigMtime` 与 2 秒软刷新 | 降低频繁 Provider/root 读取 |
| VOICE 配置热载 | `sig` 比较 | 避免 base URL 未变时反复下载、解析、写镜像 |
| HTTP 发送 | 单线程 daemon executor | 保证顺序、避免并发耗尽连接 |
| Toast | 单例 + 文案去重 | 避免 Android 把多次 show 排成一列 |
| CallLog | 专用 flush 线程 + 800 ms 合并 | 防止主线程掉帧 |
| CallLog GET | 1 秒内同一 key 去重 | 面板翻页刷属性时降采样 |
| 异常路径 | hook/bridge 大量 try-catch | 确保失败不导致宿主崩溃或卡死 |
| Provider 读 | 800 ms 超时 + daemon Future | 防止 Binder 同步调用阻塞退出 |

## 故障排查指南

### 文本完全没有进入 `onText`

优先确认三件事：

1. LSPosed 是否对「小爱同学」生效，模块的 loadPackage 是否被执行。
2. `Xiaoaivoice` 的 install 日志是否打印 `TextView.setText 已挂载`。
3. 若只打印 `TextView.append 挂载跳过`，说明只挂了 `setText`；某些输入法组合会补调 `append`，但该分支属于可降级能力。

如果没有任何 `setText` 相关日志，小爱可能使用了 Compose 或自绘文本绕过 `TextView`。此时入口层会直接丢字，但不会产生 crash，因为所有 hook 注册都在 try-catch 内。

**小节来源**
- [XiaoaiTextHook.java:115-180](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L115-L180)

### 命中了但没有任何 action

排查顺序如下：

| 现象 | 查看的 CallLog 行 | 含义 |
|---|---|---|
| op=`ASR`，outcome=`候选文本` | hook 层记录 | 文本已进入 but 未命中规则，通常是 `phone`、`entityId` 或服务名不对 |
| op=`ASR`，outcome=`口令冲突·已拦下` | hook 层记录 | 多条规则能同时匹配或同长但动作不同 |
| op=`VOICE`，outcome=`未配置 HA` | bridge 层记录 | `reloadIfChanged` 未拿到启用的 base URL |
| op=`VOICE`，outcome=`HTTP 401` | bridge 线程记录 | token 无效或过期 |
| op=`VOICE`，outcome=`异常 xxx` | bridge 线程记录 | DNS、SSL、超时或网络中断 |

如果 outcome 是 `未配置 HA`，还要检查 `ha.json` 的键名是否与 `config.json` 的 `haBaseUrl`、`haToken`、`haEnabled` 混用。`readConfigWithSource` 使用第一个键集，而本地镜像使用的是第二个键集，二者不一致时会出现在界面上「已配置」、语音却报 `未配置 HA`。

**小节来源**
- [XiaoaiTextHook.java:318-360](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L318-L360)
- [VoiceBridge.java:90-195](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L90-L195)

### 多设备同时被打开

检查消歧窗口是否工作：

1. 小爱弹窗是否出现「你想操作第几个」。
2. 后续每个按钮文本是否被识别为候选 `phrase`。
3. 是否在 15 秒窗口内把按钮文本当作非口令吞掉。
4. 是否命中默认指令的目标口令。
5. 是否存在 pending 延时任务导致自动选择被跳过。

若发现两台设备都被打开，应优先检查是否有规则与卡片选项 `phrase` 严格相等，并确认消歧分支没有提前 return。`findRulesInOrder` 按原文中出现索引排序，因此顺序依赖选项文案在问句里的排列。

**小节来源**
- [XiaoaiTextHook.java:360-490](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L360-L490)
- [XiaoaiTextHook.java:490-550](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L490-L550)

### Toast 连弹或文案太长

问题通常不是逻辑重复，而是 Android 多次 `show()` 排队。v408 已经改用单例实例并在 2500 ms 内跳过相同文案；若仍看到多条，说明进入了不同分支，例如“模糊识别成…”和“已执行”两条。排查时应同时查看 `asr-conflict`、`asr-disambig-*`、`voice-delay-*` 等 note 标签。

**小节来源**
- [XiaoaiTextHook.java:201-235](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L201-L235)

## 结论

语音入口与执行 Broker 的设计重心在于稳定、可诊断且不影响宿主。入口层不碰小爱内部类，只挂在稳定的系统 `setText` 上，并用 `sRewriting` 与 `✓` 前缀切断自身反馈文本的回环；匹配层把模糊归一化和保护闸门集中在 `VoiceMatcher`，使入口逻辑保持简单；执行层把 HA 配置、线程池、路径转换和 outcome 全部收敛到 `VoiceBridge`，并通过 `record` 落到 `CallLog`，最终让面板控制路由与语音路由各自拥有清晰的行为边界。

面对三种典型失败，系统给出的是可区分的 outcome：未配置 HA 表示本地连接仍未就绪，HTTP 401 表示 HA 凭据或权限有问题，网络异常表示请求甚至没有到达服务。三者都需要不同的下一步动作——补全 ha.json、刷新或更换 token、检查局域网连通性——而这正是 outcome 与 note 协同的价值所在。

## 附录：完整用例与 CallLog 输出

### 成功用例

| 阶段 | 输入 | 内部动作 | 关键状态 | CallLog 输出 |
|---|---|---|---|---|
| 捕获 | 「打开次卧空调」 | `setText` 命中 | `sLastText` 更新 | 暂无 |
| 去抖 | 连续两次相同文本 | 第二次在 `dedupMs` 内被丢弃 | `sLastFire` 不变 | op=`ASR`，outcome=`候选文本`（取决于匹配结果），note 来自下一层 |
| 配置 | voice.json 加载 | root → Provider → 镜像 | `sConfig.enabled` 为 true | 解析日志仅写到模块 Log |
| 匹配 | `VoiceMatcher.resolve` | 四层 + 三道闸 | `Probe.Kind.HIT` | op=`ASR`，outcome=`命中 打开次卧空调`，note=`switch.turn_on` |
| 签名 | 命中后 | `sLastHitPhrase`、`sLastHitTs`、`sLastFiredSig` | 窗口期拒绝重复 | 同上 |
| 下发 | `VoiceBridge.fire` | 组装 `entity_id` 与 payload | 提交到单线程池 | 由 fireRaw 线程写入 |
| 网络 | HA 返回 200 | `HaHttp` 设置 connection | code 在 `[200,300)` | op=`VOICE`，outcome=`HTTP 200`，note=`switch/turn_on` |
| 可选 | `localForward` 非空 | `LocalForwardDispatcher.enqueue` | 写入 voicecmd | op=`EVENT`，output=`did/key`，note=`local-forward-enqueue-ok` |

### 未配置 HA 的用例

| 阶段 | 输入 | 内部动作 | CallLog 输出 |
|---|---|---|---|
| 捕获 | 「打开次卧空调」 | 正常走到 `VoiceMatcher` 并命中 | op=`ASR`，outcome=`命中 打开次卧空调` |
| 下发 | `VoiceBridge.fire` | `reloadIfChanged` 未获取可用 base URL | op=`VOICE`，outcome=`未配置 HA` |
| 返回 | `fire` 返回 false | `hasLocalForward` 分支仍可能被触发 | 若有 localForward，单独记录一次 `local-forward-enqueue-fail` |
| 恢复 | 之后 push ha.json | sig 变化后重新载入 | 后续请求才会继续写 HTTP status |

需要注意：`未配置 HA` 发生在 `fire` 中，因此在本次 call 上不会到达 `finally` 里的 `record(ctx, phrase, outcome, path)`；诊断主要依赖 `fire` 内的日志和上述记录。

**小节来源**
- [VoiceBridge.java:105-160](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L105-L160)

### HTTP 401 的用例

| 阶段 | 输入 | 内部动作 | CallLog 输出 |
|---|---|---|---|
| 匹配 | 口令正确 | 命中后进入 `fireRaw` | — |
| 网络 | HA 返回 401 | `getResponseCode` 返回 401 | op=`VOICE`，outcome=`HTTP 401` |
| 日志 | thread pool finally | `close(conn)` | note=`/api/services/<domain>/<service>` |

401 意味着连接和目标地址都能打通，只是鉴权失败。排查应关注：

- `ha.json` 与 `config.json` 中的 token 是否来自同一账号。
- 域名是否被代理或追加了后缀。
- `trim` 后是否残留换行。
- 是否需要重新登录 Home Assistant 授权。

**小节来源**
- [VoiceBridge.java:135-190](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L135-L190)

### 网络异常的用例

| 阶段 | 输入 | 内部动作 | CallLog 输出 |
|---|---|---|---|
| 匹配 | 口令正确 | 进入 fireRaw | — |
| 网络 | DNS 失败或 socket 超时 | `open` 抛异常 | op=`VOICE`，outcome=`异常 <short stack>` |
| 资源释放 | finally 块 | `close(conn)` | note=`/api/services/<domain>/<service>` |

异常输出由 `brief(t)` 截断到 120 字符，避免 logcat 被长堆栈压满。常见原因包括：

- 局域网断开、DNS 服务器不可达。
- WiFi 切换后旧 IP 失效。
- 连接超时超过 2000 ms。
- 读超时超过 2500 ms。
- SSL handshake 失败或证书不被信任。

由于 `CallLog` flush 走了独立线程，且记录方法自身有 try-catch，即使记录失败也不会影响语音主流程。

**小节来源**
- [VoiceBridge.java:160-195](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java#L160-L195)
- [CallLog.java:100-160](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L100-L160)

### 三种失败在 CallLog 中的区分

| outcome | 最常见根因 | 建议修复动作 |
|---|---|---|
| `候选文本` | 未命中任何 `phrase` | 补齐 voice.json 中的 service、entityId、短语 |
| `口令冲突·已拦下` | 同口令或多规则匹配 | 调整 alias、default 或改短语 |
| `未配置 HA` | config 未启用或 ha.json 缺少 url | 检查 `haEnabled`、`baseUrl`、本地镜像键名 |
| `HTTP 401` | token 无效 | 重新获取 token 并同步两处配置 |
| `HTTP 4xx/5xx` | 路径或实体不存在 | 核对 `/api/services` 路径与 `entity_id` |
| `异常 xxx` | 连接或超时 | 检查局域网、DNS、代理和 HA 在线情况 |
| `解析异常 xxx` | hook 层异常 | 检查设备、Provider 或 `VoiceRuleStore` 版本兼容性 |

面板路由 HaBridge 的日志应通过同一 `CallLog` 列表观察，但它们的 op 为 `HA`，input/output 围绕 `did`、`model`、`key` 和 miIO 属性展开；VOICE 行则以口语化的 `phrase` 为主。这是判断「谁真正发了一次请求」的最可靠依据。

[本节为总结性对照表，不直接分析具体源码片段]