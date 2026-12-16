# 本地状态机与 CallLog 追踪

<cite>
**本文引用的文件**
- [CallLog.java](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java)
- [DeviceStateStore.java](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java)
- [ConfigChannel.java](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java)
- [DirtyKeyMerger.java](file://app/src/main/java/com/mijia/devicesim/logic/DirtyKeyMerger.java)
- [EchoGate.java](file://app/src/main/java/com/mijia/devicesim/logic/EchoGate.java)
- [DebugActivity.java](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java)
- [HealthCheck.java](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java)
- [Consts.java](file://app/src/main/java/com/mijia/devicesim/core/Consts.java)
- [README.md](file://README.md)
</cite>

## 目录
1. [引言](#引言)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [详细组件分析](#详细组件分析)
6. [依赖关系分析](#依赖关系分析)
7. [性能考量](#性能考量)
8. [故障排查指南](#故障排查指南)
9. [结论](#结论)
10. [附录](#附录)

## 引言
「本地状态机与 CallLog 追踪」解决的核心问题是：当一次用户操作没有走 Home Assistant 桥接，也没有走真设备转发时，命令最终落在哪里。答案是本模块的进程内属性状态表以及配套的诊断流水：写入顺序、降采样策略、异步落盘机制、内存流水与持久化流水的区别，以及面板如何直接消费这份数据，形成从“面板点开关”到“state.json 成为最终真源”的完整闭环。

本章节面向两类读者：想理解为什么“改了值但面板没变 / 界面闪一下 / 诊断包里没有这条记录”的用户，以及需要定位并发写、超时自激和重复写盘问题的开发者。

## 项目结构
围绕本次主题的相关代码分布在四个层次：

| 层次 | 关键类 | 职责 |
|---|---|---|
| 控制流水 | `CallLog` | 记录 GET / SET / ACTION / SUBSCRIBE / INJECT / EVENT / ACCEPT，提供去重、快照、清空、跨进程导出 |
| 状态机 | `DeviceStateStore` | 进程内 did → key → value 表、脏键合并、延迟落盘、回读镜像 |
| 协议通道 | `ConfigChannel` | readStateWithSource 的三路读取顺序与 writeState 的单一真源语义 |
| 防回环 | `DirtyKeyMerger`、`EchoGate` | 脏键合并、HA 回读判定 |
| 展示层 | `DebugActivity` | 调取 Provider 的 calllog.json 并逐条渲染 |
| 诊断汇聚 | `HealthCheck` | 体检时主动合并本地快照，避免只查 Provider 漏掉 recordQuiet 记录 |

```mermaid
graph TB
    A["米家控制面板"] --> B["本地状态机<br/>DeviceStateStore.write()"]
    A --> C["诊断流水<br/>CallLog.record()"]
    B --> D["脏键表<br/>did|key"]
    D --> E["延迟落盘调度"]
    E --> F["persistNow()<br/>合并 -> rename"]
    F --> G["Provider 写出<br/>writeState"]
    G --> H["mijia_devicesim_state.json"]
    C --> I["calllog.json"]
    J["调试页 DebugActivity"] --> I
    K["体检 HealthCheck"] --> I
    K --> L["合并本地快照 + Provider 快照"]
```

**图表来源**
- [CallLog.java:1-200](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L1-L200)
- [DeviceStateStore.java:340-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L340-L592)
- [ConfigChannel.java:260-360](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L260-L360)
- [DebugActivity.java:264-323](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L264-L323)
- [HealthCheck.java:580-632](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java#L580-L632)

**小节来源**
- [README.md:20-45](file://README.md#L20-L45)
- [CallLog.java:1-200](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L1-L200)
- [DeviceStateStore.java:320-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L320-L592)

## 核心组件
本节集中说明本次主题的八个要点。

### CallLog.Entry 数据模型
每条控制调用被抽象为一条不可变的记录，字段如下：

| 字段 | 含义 | 补充说明 |
|---|---|---|
| `ts` | 记录写入时的毫秒时间戳 | 用于面板时间格式化输出 |
| `op` | 操作类型常量 | 见下一小节 |
| `did` | 假设备 id | null 会序列化为空字符串 |
| `model` | 设备型号 | 方便按型号筛选 |
| `key` | 属性键 siid:piid 或动作键 siid:aiid | 由 Consts.propKey 生成 |
| `in` | 入参 | 超过 160 字符会被截断并补省略号 |
| `out` | 出参 | 同样受 brief() 保护 |
| `ms` | 耗时 | 由 caller 传入，GET/SET/ACTION/Hook 路径各取自己的耗时 |
| `note` | 备注 | 比如 `forced-default`、`state.write → HA`、`connect-state->connected` |

`Entry.toJson()` 对 null 做安全兜底，捕获异常时返回空对象，保证 JSON 序列化不会向上抛错。这一防御很重要：诊断包构造是体检最后一步，任何记录异常都不能打断整个导出。

**小节来源**
- [CallLog.java:38-100](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L38-L100)

### 操作常量 OP_GET/SET/ACTION/SUBSCRIBE/INJECT/EVENT/ACCEPT
系统使用一组字符串常量统一 op 取值，避免字面量散落导致过滤不一致：

| 常量 | 典型来源 | 意义 |
|---|---|---|
| `OP_GET` | 读属性、连接状态强制默认等 | 读方向；参与 1 秒内同一 did|key 降采样 |
| `OP_SET` | `DeviceStateStore.write()` | 写属性后无条件记录，供导出确认“是否真的被本地写下” |
| `OP_ACTION` | 本地 doAction 等动作 | 动作类记录 |
| `OP_SUBSCRIBE` | 订阅相关 | 描述订阅行为 |
| `OP_INJECT` | 扫描注入等 | 界面调试列中的特殊着色行 |
| `OP_EVENT` | 事件与兜底场景 | 包括配置兜底不可用等事件型日志 |
| `OP_ACCEPT` | 完成添加短路后本地落库 | 单独颜色，表示添加流程已在本端闭合 |

注意 `OP_GET` 不仅是真实读取，还包括 `DeviceStateStore.logForced()` 中伪造连接状态的记录；这类记录的 `ms` 通常为 0，`in` 固定为 `forced-default`，`note` 指明伪造原因，便于一眼区分。

**小节来源**
- [CallLog.java:31-36](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L31-L36)
- [DeviceStateStore.java:330-360](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L330-L360)

### record() 入参约定与 GET 降采样
公开入口是：

`CallLog.record(ctx, op, did, model, key, input, output, costMs, note)`

约定如下：

| 参数 | 约定 |
|---|---|
| `ctx` | 可为 null；为空时跳过落盘调度 |
| `op` | 使用前述常量之一 |
| `did` | 可 null，参与 `dedupGet` 键拼接时使用空串替代 |
| `model` | 可 null |
| `key` | 可读属性为 siid:piid |
| `input` / `output` | 任意 Object，进入 `brief()` 后被 String.valueOf 并限长 |
| `costMs` | 非负耗时；Display 层仅在 ≥ 0 时追加 ms 文本 |
| `note` | 用于说明触发链，如 `state.write → HA`、`connect-state->connected` |

`record()` 本身只做三件事：先判断 `OP_GET` 是否需要去重；随后 `add()` 构造 Entry 并入队；最后 `scheduleFlush(ctx)` 安排异步 flush。真正的 JSON 拼装配只在 `snapshotJson()`、`toJson()` 和诊断导出时出现，热路径上的 `add()` 在关闭详细日志时不再拼接整条 logcat 字符串。

`dedupGet(did, key)` 的规则是：

1. 把 `(did==null ? "" : did) + "|" + (key==null ? "" : key)` 作为窗口键。
2. 若上次记录距今不足 `GET_DEDUP_MS = 1000L`，直接丢弃当前 GET。
3. 若 `sLastGet` 条目超过 512，整表清空，防止设备数量多时无限增长。
4. 否则写入最近时间戳，不丢弃。

因此，“打开列表 → 满屏 GET” 不会每读一个属性就触发一次落盘。这个阈值来自注释中“打开列表就是几百条重复 GET”的观察，512 是容量保护，不是业务上限；内存流水的实际容量仍由 `CAP = 200` 控制，去重表则额外受限。

**小节来源**
- [CallLog.java:88-140](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L88-L140)
- [CallLog.java:158-195](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L158-L195)

### 异步 flush 机制与 v423 主线程掉帧修复
旧版本的问题不在“要不要落盘”，而在“在哪条线程上落盘”。v422 之前 `scheduleFlush` 使用 `Looper.myLooper()`；而大量 `CallLog.record()` 发生在米家主线程的读属性 hook 中，于是 `flushNow()` 里的跨进程读、去重排序、JSON 回写都被排进主线程队列。面板加载时的卡顿就来自这些 I/O。

v423 的修复思路是“独立线程 + 任务合并”：

- `FLUSH_DELAY_MS = 800L`，同 800 毫秒内的多次 request 合并为一次 flush。
- `sFlushPending` 标志确保 800ms 窗口内只有一个待执行任务，新请求只改写时间戳而不是再入队。
- `flushHandler()` 惰性创建名为 `mijia-calllog-flush` 的后台线程，线程优先级为 `Process.THREAD_PRIORITY_BACKGROUND`。
- 实际 flush 通过 `handler.postDelayed` 延后执行，从而与记录时序解耦。

这带来两个可见收益：其一，get 列表再大也不会让主线程排队跨进程 IO；其二，高频 SET/INJECT 的密集记录只会落盘若干次，减少 Provider 抖动。

```mermaid
flowchart TD
    Start(["CallLog.record(...)"]) --> IsGet{"op 是否 GET？"}
    IsGet -->|是| Dedup["dedupGet(did, key)"]
    Dedup --> GetHit{"1 秒内已记录？"}
    GetHit -->|是| Drop["丢弃这条 GET"]
    GetHit -->|否| Add["add() 入队 cap=200"]
    IsGet -->|否| Add
    Add --> Schedule{"sFlushPending 是否为 true？"}
    Schedule -->|是| Skip["跳过重复调度"]
    Schedule -->|否| Mark["置 sFlushPending=true"]
    Mark --> Post["在独立 Handler 线程上 800ms 后执行 flushNow"]
    Post --> FlushEnd(["等待下次 800ms 窗口合并完成"])
    Drop --> FlushEnd
    Skip --> FlushEnd
```

**图表来源**
- [CallLog.java:88-112](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L88-L112)
- [CallLog.java:186-261](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L186-L261)

**小节来源**
- [CallLog.java:114-261](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L114-L261)

### 内存流水 vs 持久化流水：recordQuiet 的设计意图
普通 `record(ctx, ...)` 会在 800ms 后尝试把内存快照合并进 Provider。但在“跨进程读取本身可能超时”的路径里，这种设计会造成自我强化循环：

1. 某处因超时而调用 `record`；
2. `record` 触发 flush；
3. flush 内部的 `mergeWithStored` 再次跨进程读 CallLog；
4. 这次读取也超时；
5. 异常或降级逻辑再次 `record`；
6. 回到步骤 2。

`recordQuiet(op, did, model, key, input, output, costMs, note)` 正是为此准备：它仍然把记录加入 `sEntries` 并参与 `brief()` 截断、`LOG` 统计和 `recent()`、`snapshotJson()` 展示，但明确不调用 `scheduleFlush()`。真正把它交出去的是体检流程——`HealthCheck` 导出时同时读 Provider 侧的 `/calllog` 和本进程 `CallLog.snapshotJson()`，再把两者合并。这样既能看到这次失败的完整上下文，又不会让失败本身继续推动跨进程 IO。

```mermaid
sequenceDiagram
    participant Hook as "Hook/状态机"
    participant Log as "CallLog"
    participant Prov as "Provider / calllog.json"
    participant Diag as "HealthCheck"
    Hook->>Log: recordQuiet(OP_EVENT, ...)
    Log->>Log: add → 入内存 Deque
    Log-->>Hook: 不入队 flush
    Diag->>Prov: GET_CALLLOG
    Prov-->>Diag: Provider 快照
    Diag->>Log: snapshotJson()
    Log-->>Diag: 本进程内存快照
    Diag->>Diag: mergeCallLogs(Provider, 本地)
    Diag-->>Diag: 导出完整诊断包
```

**图表来源**
- [CallLog.java:114-140](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L114-L140)
- [HealthCheck.java:580-632](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java#L580-L632)

**小节来源**
- [CallLog.java:114-140](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L114-L140)
- [HealthCheck.java:580-632](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java#L580-L632)

### DeviceStateStore.persistState() 与 state.json 写出/回读顺序
持久化并非每次写都同步落盘，而是走“脏键 + 延迟 + 合并”的组合：

- `write(ctx, dev, spec, siid, piid, value)` 先把 `applied` 存入 `sState[dev.did][key]`，递增 `sWriteSeq`，再视 `persistState` 开关决定是否加脏键并调度 `schedulePersist`。
- `schedulePersist` 把 400ms 延时任务挂到独立线程 `mijia-state-io`，并取消上一轮未执行的 future，达到滑动窗口内连续拖动的批量落盘效果。
- `persistNow()` 是 `synchronized` 的关键落盘点，返回 boolean 决定后续重载能否继续。

写出阶段的主要步骤是：

1. 调用 `DirtyKeyMerger.needed(fullPersist, dirtyKeys)`：只有全量覆盖标记或脏键集合非空时才写，避免“无业务变更却整表覆盖”的多进程互相踩踏。
2. `DirtyKeyMerger.snapshot(dirtyKeys)` 取得快照，之后新增的脏键不参与本次写入。
3. 若非全量覆盖且快照非空，先从 Provider 读当前状态；解析失败则退回到把整个 `sState` 转成 root JSON。
4. 按 `splitSlot("did|key")` 把快照键拆分，并把对应键写到 root 的 did 节点下；找不到对应 did/key 的直接跳过。
5. 调用 `ConfigChannel.writeState(json)` 统一写 Provider。
6. 成功时只移除快照内的脏键，`sFullPersist` 复位；失败时保留脏键并 30 秒限流打印警告。

`ConfigChannel.writeState()` 是单真源：它只调用 Provider 的 `CALL_PUT_STATE`。镜像 `MIRROR_STATE` 不是在写路径上写的，而是在 `ensureLoaded()` 和 `parseState()` 中，**成功从 Provider 或兜底读到有效内容之后才写入**。这样即便 MIUI 拦截了 Provider，镜像也不会比 Provider 更早反映一个新值。

回读路径 `readStateWithSource()` 的顺序是：

1. Provider：`CALL_GET_STATE` 的返回值。
2. 宿主本地镜像：`mirrorRead(MIRROR_STATE)`。
3. 如果两条都返回 null，返回 source 为 none 的空 payload。

值得特别注意：**状态回读并不包含根级兜底文件（`ROOT_DIR/state.json`）**。早期实现因为先读根目录文件，会把旧的残留快照盖回 Provider，造成面板始终停留在旧值。`readStateWithSource()` 已彻底删除这个分支，根目录 state 不再是合法回退源；该文件的清理改为 `ConfigChannel.readStateWithSource()` 内部处理，而不是 `DeviceStateStore.retireStaleRootState()`。对于配置则不同，`readConfigWithSource()` 仍是“adb/root 文件优先 → Provider → mirror”，因为它保留了“adb 播种”的场景；状态属于运行时状态，所以更保守。

```mermaid
flowchart TD
    Write(["DeviceStateStore.write()"]) --> Queue["dirty.add(did|key)"]
    Queue --> Delay["400ms 后 schedulePersist"]
    Delay --> Need{"DirtyKeyMerger.needed<br/>fullPersist || dirty 非空？"}
    Need -->|否| Done(["直接返回 true"])
    Need -->|是| Snap["snapshot(dirty)"]
    Snap --> Partial{"全量覆盖？"}
    Partial -->|否| ReadCur["readState(ctx)<br/>读 Provider 现有状态"]
    ReadCur --> Merge["按 did|key 只更新快照命中项"]
    Partial -->|是| Full["遍历 sState 造整表 root"]
    Merge --> Put["writeState(ctx, json)"]
    Full --> Put
    Put --> Ok{"Provider 写出成功？"}
    Ok -->|是| Commit["committed(snapshot)"]
    Ok -->|否| Warn["30s 限流警告"]
    Commit --> Reload["reloadFromSource()"]
    Warn --> Reload
    Reload --> Mirror["确认为非镜像后才写入 MIRROR_STATE"]
```

**图表来源**
- [DeviceStateStore.java:320-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L320-L592)
- [DirtyKeyMerger.java:1-43](file://app/src/main/java/com/mijia/devicesim/logic/DirtyKeyMerger.java#L1-L43)
- [ConfigChannel.java:314-360](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L314-L360)

**小节来源**
- [DeviceStateStore.java:320-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L320-L592)
- [ConfigChannel.java:260-360](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L260-L360)

### DirtyKeyMerger 合并去重
脏键以 `"did|key"` 的形式保存在 `ConcurrentHashMap.newKeySet()` 中。`DirtyKeyMerger` 的三个函数把原本散落的竞态判定收敛成可测试纯函数：

| 方法 | 输入 | 输出 | 用途 |
|---|---|---|---|
| `needed(fullPersist, dirtyKeys)` | 全量覆盖标记、脏键集 | boolean | 无脏键且非删除语义时直接跳过整表写 |
| `snapshot(dirtyKeys)` | 脏键集 | 新的 HashSet | 隔离本次提交与之后新增的键 |
| `committed(dirtyKeys, snapshot)` | 原脏键集、本次快照 | void | 只移除本次已落盘的键 |
| `splitSlot(slot)` | `"did|key"` | 长度为 2 的数组或 null | 非法格式一律返回 null，由调用方跳过 |

`persistNow()` 先拿 snapshot，再以 snapshot 为边界对 `sDirtyKeys` 减集合：落盘期间并发新增的键会被下一轮 `schedulePersist` 再次带出，因此不会出现 v420 踩过的“清得过早”问题。`splitSlot()` 对缺少竖线或非数字前缀的情况一律返回 null，使单个坏键只影响本条写入，不破坏整份 JSON。

**小节来源**
- [DirtyKeyMerger.java:1-43](file://app/src/main/java/com/mijia/devicesim/logic/DirtyKeyMerger.java#L1-L43)
- [DeviceStateStore.java:518-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L518-L592)

### EchoGate：本地写完后的回写防抖
`EchoGate` 是纯 Java 工具，负责判断“HomeAssistant 的回读值是否要被挡掉”。它的决策只依赖三个输入：当前守护牌的值和创建时间、HA 回读值及其变化时间、以及允许牌寿命。

判定顺序为：

1. 先过硬上限：`HaTimestamp.expired(guardCreatedAt, nowMs, maxAgeMs)` 为真时表示牌已过期，必须 RELEASE。
2. 若 `haChangedMs > 0`，比较 `haChangedMs` 与 `guardCreatedAt`：HA 改于本地记录之后视为已被远端确认，返回 BLOCK，阻止旧值重新覆盖本地最新值；早于本地记录则 RELEASE。
3. 若没有时间戳，退化为 `sameValue()` 值相等比较：相等表示 HA 已处于相同状态，RELEASE；不等则 BLOCK。

`sameValue()` 支持布尔、数值和常见字符串写法归一：布尔字面、0/1 数字、`on/off`、大小写敏感的 `true/false` 都会被转换成 Boolean 再比较；数值差小于 `0.0001d` 也视为相等；最后还回落到大小写不敏感字符串比较。这套归一对应 “HA 常用值写法多样、不能简单 equals” 的历史经验。

防抖牌的生命周期由上层管理：`shouldGuard(hasHaMapping, haEnabled)` 决定是否启用门控，`decide()` 返回 `Decision.BLOCK` 时上层跳过写回，返回 `Decision.RELEASE` 时上层撤掉防抖牌。面板不应当再次被写成旧值，这正是“避免面板闪烁”的关键。

**小节来源**
- [EchoGate.java:1-72](file://app/src/main/java/com/mijia/devicesim/logic/EchoGate.java#L1-L72)

### 调试页与 CallLog 联动
`DebugActivity` 不修改流水，只提供快照视图：

- `renderCalls()` 通过 `UiBackend.readCallLog(this)` 获取 `/calllog` 的原始 JSON。
- 解析失败或空数组时显示引导文本，提示用户先进入一次假设备控制面板。
- 最多打印前 60 条，逐条输出 `HH:mm:ss` 时间、`op`、`did`、`key`；有入参则追加 `← in`，有出参追加 `→ out`，耗时 ≥ 0 再追加 `ms` 毫秒数。
- 字符串统一经 `cut(..., N)` 截断，保持一屏可读。
- `clearCalls()` 通过 `ConfigChannel.writeCallLog(this, "[]")` 清空 Provider 内的 calllog。

调试页的消费点是 Provider 内的 `/calllog`，因此 `CallLog.record()` 正常执行才会出现在页面中；`recordQuiet()` 不会自动落盘，需要在“一键体检”的导出结果中看到它。

此外，`DeviceDetailActivity` 的“实时调试”功能与这里共用 `calllog.json`，但渲染侧重 INJECT、GET、SET、ACTION，并对 INJECT 行做单独着色，帮助区分“面板控制”和“扫码注入”两条路。

**小节来源**
- [DebugActivity.java:264-323](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L264-L323)
- [CallLog.java:158-200](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L158-L200)

## 架构总览
当某个模拟设备的属性或动作既不走 HA，也不走真设备转发时，控制权落在本地状态机。下图展示一条 SET 的完整链路：

```mermaid
sequenceDiagram
    participant User as "用户"
    participant Panel as "米家控制面板"
    participant Store as "DeviceStateStore"
    participant Log as "CallLog"
    participant Merger as "DirtyKeyMerger"
    participant Channel as "ConfigChannel"
    participant File as "state.json"
    participant Debug as "DebugActivity"
    participant Health as "HealthCheck"

    User->>Panel: 点击开关联动
    Panel->>Store: write(dev, spec, siid, piid, value)
    Store->>Store: coerce 校正值
    Store->>Store: sState[did][key] = applied
    Store->>Log: record(OP_SET, did, model, key, in, out, ms, note)
    Log->>Log: add → Cap 200
    Log->>Log: scheduleFlush → 800ms 后 flushNow
    Store->>Store: persistState ? dirtyKeys.add(did|key)
    Store->>Store: schedulePersist → 400ms 后 persistNow
    Store->>Merger: needed & snapshot
    Store->>Channel: writeState(ctx, json)
    Channel->>File: Provider PUT CALL_PUT_STATE
    Debug->>Channel: getCallLog
    Channel-->>Debug: calllog.json
    Health->>Channel: readCallLog
    Health->>Log: snapshotJson()
    Health-->>Health: mergeCallLogs(provider, local)
```

**图表来源**
- [DeviceStateStore.java:320-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L320-L592)
- [CallLog.java:88-261](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L88-L261)
- [DirtyKeyMerger.java:1-43](file://app/src/main/java/com/mijia/devicesim/logic/DirtyKeyMerger.java#L1-L43)
- [ConfigChannel.java:314-360](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L314-L360)
- [HealthCheck.java:580-632](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java#L580-L632)

## 详细组件分析

### CallLog 数据结构与线程边界
`CallLog` 是一个静态工具类，构造器私有，所有成员均为 static。核心可变状态集中在三处：

| 字段 | 类型 | 保护方式 |
|---|---|---|
| `sEntries` | `ArrayDeque<Entry>` | `add()`、`recent()`、`snapshotJson()`、`clear()` 均加 `synchronized(sEntries)` |
| `sLastGet` | `ConcurrentHashMap<String, Long>` | 去重窗口本身是并发安全的；`> 512` 时整表清空属于宽松一致性，不影响已存在的短键 |
| `sFlushHandler`、`sFlushPending` | `volatile` 字段 | 懒初始化使用 `synchronized(CallLog.class)` 双检查锁 |

`Entry` 的 `ts` 在构造时立即固定，这意味着即使后续发生 GC 或延迟 flush，时间戳仍忠实反映“这条调用什么时候发生的”，不会被 flush 时间污染。这对 `DebugActivity` 做时间排序很有价值：界面看到的顺序是“新在前、旧在后”，时间戳可用于辅助排序或超时分析。

`ADD` 之后还会检查 `Log.verboseEnabled()`。这是一个典型的热路径优化：频繁 INJECT、SET 都会经过这里，若详细日志关闭就不再拼接 op、did、key、in、out、ms 组成的 long string，避免无谓的 `StringBuilder` 分配。

**小节来源**
- [CallLog.java:1-261](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L1-L261)

### DeviceStateStore 的状态读取与 HA 泄漏识别
读属性的主路径是 `read(ctx, dev, spec, siid, piid)`。其优先级顺序是：

1. 连接状态：若是 connect-state 并且没有 HA 映射，返回强制连接值，并通过 `logForced` 记一条 `OP_GET`，`note` 形如 `connect-state->connected`。
2. 电量属性：无 HA 映射时强制 100，避免“电量不足”阻断添加用户流程。
3. 运行期 `sState` 中的 live 值：若值看起来像 HA 主状态泄漏，则当作不存在。
4. 配置初值 `dev.initialProps[key]`，并经 `spec.coerce(def, initial)` 校正。
5. 规格默认值 `spec.defaultValue(def)`。

`looksLikeHaStateLeak()` 识别的是媒体播放器/灯具等 HA 主状态字符串，例如 paused、playing、idle、standby、buffering、unavailable、unknown。这类字符串绝不可能是米家数值或动作属性的合法值，一旦命中就说明有别的通道把 HA 主状态写进了 state.json，应当忽略它，退回配置初值或默认值。

`peek()` 仅用于调试与外层探针，不做 coercion；对外暴露的 `propInfo()` 则从 `snapshot()` 推导“siid:piid → {value, type}”的结构，适配米家原生的 `Device.propInfo` 期望形状。

**小节来源**
- [DeviceStateStore.java:254-330](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L254-L330)
- [DeviceStateStore.java:330-512](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L330-L512)

### 写路径上的四件副作用
`DeviceStateStore.write()` 在写入 `sState` 之后，按顺序做了四件重要事情：

| 序号 | 操作 | 目的 |
|---|---|---|
| 1 | 无条件 `CallLog.record(OP_SET, ...)` | 无论上层是否配置 HA，诊断导出都能看到这条写 |
| 2 | `HaBridge.onPropertyWritten(ctx, did, siid, piid, applied)` | 把“本地侧写完成”作为 HA 下发的根治触发点 |
| 3 | `DeviceHistory.record(...)` | 每秒采样式历史，供 SDS 本地回放 |
| 4 | `DeviceBeanMirror.scheduleRefresh(...)` 与 `WriteListener.onWritten(...)` | 让首页卡片、共享属性服务、订阅者同步最新值 |

第 1 点的代价是 `string.valueOf(value)` / `string.valueOf(applied)` 一定会执行，即使调用方传入了较大的输入对象；这也是 `CallLog.brief()` 把 160 字符以上截断的重要原因。

### 回读路径 applyRemote 为何不调用 HA
`applyRemote()` 是“HA 回写”的入口，它的注释明确指出：**只改状态机并持久化，绝不反向调用 HA，避免形成回环。**

它的实现顺序是：

1. 校验 ctx、did、key、value 非空。
2. 查找 `SimDevice` 并在存在 spec 时按 siid/piid 解析与 coercion。
3. 若 `applied` 为 null 直接返回，不污染状态。
4. 递增 `sWriteSeq`，防止重载用旧快照覆盖。
5. 与旧值相等时也触发 `DeviceBeanMirror.scheduleRefresh`，但不写磁盘、不回调其他写监听。
6. 值不同时才写入 `sState`、记录历史、必要时加入脏键并 `schedulePersist`。

这段代码之所以特别谨慎，是因为 v363 曾在这里直接通知外部观察者，早于 400ms 后的 `persistNow()`，导致各进程在“还没落盘”时就 reload，读到旧值并把刚写的新值重新盖掉。v364 的修复是把刷新交给 Provider 写完后自己触发的 `notifyStateChanged`，从而让“落盘完成 → 通知 → 重载”顺序正确。

**小节来源**
- [DeviceStateStore.java:430-512](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L430-L512)
- [DeviceStateStore.java:320-430](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L320-L430)

### ConfigChannel 三路读取与镜像保护
`readStateWithSource(ctx)` 返回 `Payload(source, json)`。source 有三个合法取值：

| source | 含义 | 何时使用 |
|---|---|---|
| `SOURCE_PROVIDER` | Provider 实时值 | 本机可用时的首选 |
| `SOURCE_MIRROR` | 上次成功读到的镜像 | 冷启动被拦截或 Provider 不可用时的 last-known-good |
| `SOURCE_NONE` | 无状态 | 表示本轮确实没有任何可读历史 |

镜像写入有一个非常严格的前置：只有在 `ensureLoaded()` 或 `parseState()` 中**真正拿到非 null 且非镜像的 payload** 时才会写 `MIRROR_STATE`。这意味着：

- Provider 被拦截 → `writeState` 返回 false → `persistNow()` 保留脏键 → 镜像不被更新。
- 应用重启时若 Provider 仍不可用，会拿到上次成功的镜像，界面至少能接续上次的面板值，而不是回到全部初始值。
- 镜像内容只是“曾经成功读到的内容”，永远不充当新值来源。

**小节来源**
- [ConfigChannel.java:260-360](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L260-L360)
- [DeviceStateStore.java:201-254](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L201-L254)

### DebugActivity 渲染时序
`refresh()` 按以下顺序渲染：

1. `UiBackend.ensure(this)` 确保 UI 后端已初始化。
2. 缓存最新 `SimConfig`。
3. `renderStatus()` 打印模块活跃性、注入状态、Provider 状态、已启用设备数和根兜底提示。
4. `renderReport()` 解析钩子报告，按 FAIL → SKIP → OK 分组排列。
5. `renderState()` 按 enabledDevices 列出每个设备的可读属性。
6. `renderCalls()` 从 `/calllog` 解析并最多打印前 60 条。

`renderCalls()` 对每条记录分别读取 `ts`、`op`、`did`、`key`、`in`、`out`、`ms`，并用 `time(ts, "HH:mm:ss")` 转换；当 ts ≤ 0 时打印 `--:--:--`。`in` 与 `out` 都经过 `cut(text, 40)`，避免因长 JSON 破坏列表布局。清空操作调用 `ConfigChannel.writeCallLog(ctx, "[]")` 而非直接 `CallLog.clear()`，原因是调试页应该编辑“持久化视图”，而 `CallLog.clear()` 只影响本进程内存。

**小节来源**
- [DebugActivity.java:52-100](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L52-L100)
- [DebugActivity.java:264-323](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L264-L323)

### HealthCheck 中的 callLog 合并
`HealthCheck.run(...)` 收集模块、Provider、设备清单、HA、转发目标、别名冲突、钩子报告、语音口令、设备库版本、root 授权等多项检查。其中与 CallLog 最相关的是导出阶段：

- 调用 `UiBackend.readCallLog(ctx)` 获取 Provider 侧 calllog。
- 调用 `CallLog.snapshotJson()` 获取本进程内存快照。
- 二者传给 `mergeCallLogs(providerJson, localJson)`，产出诊断包内的 `callLog` 字段。

这解决了 `recordQuiet()` 系列“只进内存”的场景：即使诊断包是在一次超时异常路径后导出的，那条 `FALLBACK_UNAVAILABLE` 事件依然可以出现在导出结果中，而不会在导出过程中再次触发跨进程 IO。

**小节来源**
- [HealthCheck.java:580-632](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java#L580-L632)
- [CallLog.java:158-200](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L158-L200)

## 依赖关系分析

```mermaid
classDiagram
    class CallLog {
        +String OP_GET
        +String OP_SET
        +String OP_ACTION
        +String OP_SUBSCRIBE
        +String OP_INJECT
        +String OP_EVENT
        +String OP_ACCEPT
        +record(ctx, op, did, model, key, input, output, costMs, note) void
        +recordQuiet(op, did, model, key, input, output, costMs, note) void
        +recent(n) List
        +snapshotJson() String
        +clear() void
    }

    class DeviceStateStore {
        +read(ctx, dev, spec, siid, piid) Object
        +write(ctx, dev, spec, siid, piid, value) Object
        +applyRemote(ctx, did, key, value) void
        +resetDevice(ctx, did) void
        +clearAll(ctx) void
        +persistNow(ctx) boolean
    }

    class ConfigChannel {
        +readStateWithSource(ctx) Payload
        +writeState(ctx, json) boolean
    }

    class DirtyKeyMerger {
        +needed(fullPersist, dirtyKeys) boolean
        +snapshot(dirtyKeys) Set
        +committed(dirtyKeys, snapshot) void
        +splitSlot(slot) String[]
    }

    class EchoGate {
        +shouldGuard(hasHaMapping, haEnabled) boolean
        +decide(guardValue, guardCreatedAt, haValue, haChangedMs, nowMs, maxAgeMs) Decision
        +sameValue(a, b) boolean
    }

    class DebugActivity {
        +renderCalls() void
    }

    class HealthCheck {
        +run(ctx, cfg, haResult, rootCheck) Result
    }

    DeviceStateStore --> ConfigChannel : "读写 state"
    DeviceStateStore --> DirtyKeyMerger : "脏键合并"
    DeviceStateStore --> CallLog : "记录 SET、GET 强制默认"
    DebugActivity --> CallLog : "读取快照"
    HealthCheck --> CallLog : "合并本地快照"
    EchoGate ..> DeviceStateStore : "HA 回写回环防护"
```

**图表来源**
- [CallLog.java:31-200](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L31-L200)
- [DeviceStateStore.java:320-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L320-L592)
- [DirtyKeyMerger.java:1-43](file://app/src/main/java/com/mijia/devicesim/logic/DirtyKeyMerger.java#L1-L43)
- [EchoGate.java:1-72](file://app/src/main/java/com/mijia/devicesim/logic/EchoGate.java#L1-L72)
- [DebugActivity.java:264-323](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L264-L323)
- [HealthCheck.java:580-632](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java#L580-L632)

依赖特征总结：

- `CallLog` 是唯一向诊断层单向输出的组件，除体检外不受其它业务类直接调用。
- `DeviceStateStore` 是“写 → 脏键 → persistNow → ConfigChannel”的中心枢纽，也是唯一会间接触发 HA 下发与卡片刷新的位置。
- `DirtyKeyMerger` 是纯函数层，可脱离 Android 环境进行 JVM 单测，因此被刻意设计成无状态接口。
- `EchoGate` 同样保持无 Android 依赖，使 `decide()` 的逻辑可以被用例直接覆盖。
- `DebugActivity` 仅消费 Provider 快照，不持有全局状态，符合“展示层不动业务数据”的划分。

## 性能考量
本节归纳影响响应与卡顿的关键点。

| 环节 | 风险 | 已有对策 | 仍可优化的空间 |
|---|---|---|---|
| GET 列表拉取 | 每条 GET 都可能触发落盘 | `GET_DEDUP_MS = 1000L`、`sLastGet` 超过 512 清空 | 可根据设备规模进一步调高 dedup 上限 |
| flush 线程 | v422 前占用主线程 | 独立 `mijia-calllog-flush` + `FLUSH_DELAY_MS = 800L` | 可按日志级别调整窗口 |
| 状态落盘 | 滑动拖动导致频繁跨进程 IO | `FLUSH_DELAY_MS = 400L` 与 singleThread 合并 | 可按负载自适应延迟 |
| 重载 | ContentObserver 回调解析整份 state | `RELOAD_DEBOUNCE_MS = 250L` 与后台线程解析 | 超大 state 时可考虑增量 diff |
| write() 入参日志 | `string.valueOf(object)` 在大对象上很贵 | `brief()` 截断到 160 | 可在 recordQuiet 分支不加 verbose |
| JSON 构造 | 大 JSON 整表拷贝开销 | `snapshot` + 脏键只拼装命中 did | 可选针对热点 did 分批重建 |

`DeviceStateStore.reloadFromSource()` 末尾在耗时超过 50ms 时输出 `PERF state-reload`，这是衡量“打开界面是否卡住”的一条指标。若调试发现稳定超过百毫秒，应优先检查 state 体积是否异常膨胀，而不是只加大线程数——因为状态机要求最终一致性，单线程重写是防止交错写入的必要成本。

`CallLog.recent(int n)` 和 `snapshotJson()` 都对 `sEntries` 加锁复制，因此大批量导出时不应在 UI 主线程反复调用；推荐在按钮点击时一次性取快照、再在主线程渲染，这与当前 `renderCalls()` 的做法一致。

## 故障排查指南
以下是排查“本地状态机与调用流水”相关问题时最有用的几条路径。

### 面板点了但没有变化
先确定三条互斥路线中的哪一条生效：

1. **HA 桥接**：存在 `extra.haMap` 且 HA 通道可用。此时命令主要发给 Home Assistant，不会写本地状态机。
2. **真设备转发**：设置 `forwardDid` 后，Hook 会把请求的 did 改成真设备并放行原生链路，`isOurDevice()` 返回 false，本地状态机不生效。
3. **本地状态机**：既不转发也不映射 HA。

如果确认是第三条，检查 `CallLog` 是否有 `OP_SET` 记录：

- 若只有 `OP_SET` 而没有 `OP_GET`，说明 write 成功但读属性被别的路径覆盖。查看 `DeviceStateStore.applyRemote()` 是否被上游路径提前回填了旧值。
- 若有 `OP_GET` 但 `ms = 0` 且 `note = connect-state->connected`，说明这条 GET 实际是强制连接状态，不是真实硬件读数。

### 界面短暂闪烁后回弹
这是 v363/v364 修复的典型症状，通常由“未落盘就 reload”引起：

1. 观察 `calllog.json` 中是否存在间隔极短的 `SET` 后紧跟旧值 `GET`。
2. 检查 `persistState` 开关：关闭时会直接进入内存，不产生 flush，此时“看得到但关不掉”属预期行为。
3. 确认 `EchoGate.shouldGuard(hasHaMapping, haEnabled)` 未被误判为 false，导致防抖牌不生效。
4. 检查 `echoGate.decide()` 的 `haChangedMs`：若 HA 报出的变化时间晚于本地记录时间，应 BLOCK 旧值；若总是 RELEASE，重点核对 `sameValue()` 的数值精度与 on/off 字符串归一逻辑。

### 诊断包里没有这条记录
先看日志中是否出现 `config-fallback-unavailable`：这说明三条配置源全空，只能靠 `recordQuiet` 留痕。此时不要指望调试页刷新，而应从“一键体检”导出诊断包，`mergeCallLogs` 会把本地快照补进 `callLog`。

另外要注意：`recordQuiet` 不会调 `scheduleFlush`，所以 Provider 侧的 `/calllog` 永远不会增加它；这是刻意的，不是 bug。

### 状态落盘失败但日志只出现一次
`persistNow()` 在 Provider 写入失败时不会一直刷屏，而是用 `sLastWriteFailWarnMs` 把 30 秒内的重复警告压缩为一条。若你看到 30 秒后才复现警告，说明这条日志本身就是限流策略的一部分。

### 根目录 state.json 无法被正常读取
这是历史行为造成的错觉。`readStateWithSource()` 已从状态回读路径中删除根兜底文件分支；如果仍然看到旧值，多半是：

- 镜像文件中保留着最后一次成功读取的内容；
- 另一进程还在使用旧实例；
- Provider 的 state.json 还未刷新完毕。

应先确认 `ConfigChannel.writeState()` 返回 true，再观察镜像是否随 `ensureLoaded()` 被刷新。

### 常见问题速查

| 现象 | 建议检查 |
|---|---|
| GET 频繁落盘导致卡顿 | 核对 `dedupGet` 是否生效；确认 did 与 key 是否与 GET 路径一致 |
| 导出诊断包时长时间阻塞 | 看是否进入了 `recordQuiet` 以外的 flush 路径 |
| 多设备状态下 `sLastGet` 越来越大 | 正常情况下 512 会整体清零；若仍有内存增长，重点查 did 是否动态变化 |
| 脏键清理后值仍回退 | 确认写入成功后确实走了 `DirtyKeyMerger.committed(snapshot)`，而非抛出异常分支 |
| INJECT 在界面无色 | 说明渲染层当前只显示 OP_GET/SET/ACTION；需切换到 INJECT 着色视图 |
| 耗时恒为 0 | 多数是状态机内部赋值或未接入真实网络/IR 的调用，不代表失败 |

**小节来源**
- [DeviceStateStore.java:320-592](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L320-L592)
- [ConfigChannel.java:260-360](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L260-L360)
- [CallLog.java:88-261](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L88-L261)

## 结论
本地状态机与 CallLog 追踪共同构成“第三条执行路线”的可观测内核。

- `CallLog` 负责记录“米家面板真正调了什么”，提供 `OP_GET/SET/ACTION/SUBSCRIBE/INJECT/EVENT/ACCEPT` 七个标准 op 与 1 秒内 GET 降采样、Cap 200 内存裁剪、800ms 异步 flush。
- `DeviceStateStore` 负责把写入转为 did → key → value 的进程内表，并按脏键合并、400ms 延迟、单线程 `persistNow()` 顺序写出。
- `ConfigChannel.readStateWithSource()` 确立“Provider 实时值 → last-known-good 镜像”的状态回读顺序，并永久移除了根级兜底分支。
- `DirtyKeyMerger` 把快照、提交、拆分抽成纯函数，把竞态判定收敛到可测单元。
- `EchoGate` 以 `BLOCK`/`RELEASE` 决策阻断旧值回写，避免面板因 HA 回读产生的闪烁。
- `recordQuiet()` 切断“超时 → flush → 读超时 → record”的自我循环，把诊断能力交给 `HealthCheck` 的导出合并。
- `DebugActivity` 直接读取 `/calllog` 并展示 ts/op/did/key/in/out/ms/note，按 INJECT 行区分注入与控制两条路。

理解这套机制后，绝大多数“面板不联动”“诊断包缺记录”“界面卡顿”问题都可以从记录、落盘、回读三段中的一段找到证据，而不是凭猜测调整全局开关。

## 附录

### 记录调用的代码示例路径
以下写法是本项目推荐的调用形态，可直接对照源码定位实现：

| 场景 | 调用形式参考 | 关注点 |
|---|---|---|
| 通用 SET | `CallLog.record(ctx, CallLog.OP_SET, did, model, key, String.valueOf(input), String.valueOf(output), costMs, "state.write → HA")` | 注意 `in`、`out` 已做 toString 与 brief 截断 |
| 强制默认 GET | `CallLog.record(ctx, CallLog.OP_GET, did, model, key, "forced-default", value, 0L, note)` | `ms = 0`、`in = forced-default` |
| 不会落盘的静默记录 | `CallLog.recordQuiet(CallLog.OP_EVENT, "", "", "FALLBACK_UNAVAILABLE", "config", "root/provider/mirror all null", 0, "config-fallback-unavailable")` | 仅供体检合并，不进 flush |
| 诊断导出 | `CallLog.snapshotJson()` | 由 `HealthCheck` 调用并与 Provider 侧 calllog 合并 |

### 典型日志输出样例
`DebugActivity.renderCalls()` 的输出格式近似如下（时间、op、did、key、in、out、ms）：

```text
HH:mm:ss SET 9xxxxxxxxx siid:piid  ← {"temperature":24}  → 24.0  12ms
HH:mm:ss GET 9xxxxxxxxx siid:piid     ← forced-default     0ms
HH:mm:ss ACTION 9xxxxxxxxx siid:aiid  ← {}                 8ms
HH:mm:ss EVENT ""       FALLBACK_UNIVERSAL               --:--:--
HH:mm:ss INJECT 9xxxxxxxxx siid:piid  ← scan injected    3ms
```

其中：

- 第一个字段为 `HH:mm:ss`；若 `ts <= 0` 则显示 `--:--:--`。
- 第二条 GET 的 `ms` 为 0 且 `in` 为 `forced-default`，应归类为“强制默认”，不代表真实传感器读数。
- `in` 与 `out` 最大展示 40 个字符，长 JSON 会被截断为 `...`。
- `note` 目前不作为独立列渲染，但可通过 `CallLog` 原始 JSON 和日志前缀 `MijiaSim` 检索。

### 耗时分析方法
- **单条调用耗时**：由调用方填入 `costMs`，例如读属性时从发起 hook 到返回的时间。
- **整体链路耗时**：对比调试页前后两次 `HH:mm:ss`，结合 `calllog.json` 中相邻 SET/GET 的顺序还原完整调用。
- **状态重载耗时**：`DeviceStateStore.reloadFromSource()` 在超过 50ms 时输出 `PERF state-reload <cost>ms dids=<count>`，是衡量“打开界面卡顿”的最直接指标。
- **flush 合并效果**：若短时间内出现大量同类记录但 Provider 只落盘几次，说明 800ms 窗口合并有效；反之若每条都落盘，应怀疑 `scheduleFlush` 被绕过或 ctx 为空。

**小节来源**
- [DebugActivity.java:264-323](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L264-L323)
- [DeviceStateStore.java:165-200](file://app/src/main/java/com/mijia/devicesim/core/DeviceStateStore.java#L165-L200)
- [CallLog.java:88-200](file://app/src/main/java/com/mijia/devicesim/core/CallLog.java#L88-L200)