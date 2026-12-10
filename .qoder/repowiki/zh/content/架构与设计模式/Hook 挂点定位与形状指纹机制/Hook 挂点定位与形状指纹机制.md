# Hook 挂点定位与形状指纹机制

<cite>
**本文档引用的文件**
- [HookRegistry.java](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java)
- [HookSniper.java](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java)
- [HookScout.java](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java)
- [DeviceListHook.java](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java)
- [HookReport.java](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java)
- [HookUtil.java](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java)
- [AddFlowHook.java](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java)
- [XposedEntry.java](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java)
- [DebugActivity.java](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java)
</cite>

## 目录
1. [引言](#引言)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [关键组件深度解析](#关键组件深度解析)
6. [依赖关系分析](#依赖关系分析)
7. [性能考量](#性能考量)
8. [故障排查指南](#故障排查指南)
9. [结论](#结论)
10. [附录：新增一个 Hook 点的步骤](#附录新增一个-hook-点的步骤)

## 引言
在 R8 混淆 + 米家频繁升级的环境下，写死类名或方法签名会导致「一次升级、全线失效」。本模块的设计目标是让 Hook 尽可能自恢复：即使类名和参数变化，也能通过多级策略重新命中；同时所有失败都会落盘为报告，供界面上直接查看。整个能力由三个协同的静态工具类承担职责划分——`HookRegistry`（调度与两级定位）、`HookSniper`（三级解析链与去重挂载）、`HookScout`（延迟挂点与轻量形状侦察），并通过 `HookReport` 向界面暴露结果。

## 项目结构
下图把 Hook 定位相关的关键类及其职责映射到源码位置：

```mermaid
graph TB
    subgraph "入口"
        XposedEntry["XposedEntry<br/>生命周期装配"]
    end

    subgraph "定位与挂载核心"
        Registry["HookRegistry<br/>两级定位：已知类 / 指纹"]
        Scout["HookScout<br/>loadClass 侦察兵：<br/>待挂名单 + 形状侦察"]
        Sniper["HookSniper<br/>三级解析链：<br/>名字+形状 / 名字 / 形状+模式"]
        DeviceList["DeviceListHook<br/>设备管理器形状判定与直挂"]
    end

    subgraph "辅助"
        Util["HookUtil<br/>find/hook 安全壳"]
        Report["HookReport<br/>OK/SKIP/FAIL 报告"]
        AddFlow["AddFlowHook<br/>扫描出口探针"]
    end

    UI["DebugActivity<br/>钩子命中页"]

    XposedEntry --> Registry
    Registry --> DeviceList
    Registry --> Scout
    Scout --> Sniper
    Registry --> AddFlow
    DeviceList --> Sniper
    Sniper --> Util
    Sniper --> Report
    Scout --> Report
    Registry --> Report
    Util --> Report
    Report --> UI
```

**图表来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [DeviceListHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L200)
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)
- [AddFlowHook.java:1-630](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L1-L630)
- [DebugActivity.java:1-200](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L1-L200)

**本节来源**
- [XposedEntry.java](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java)
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)

## 核心组件
- `HookRegistry`：安装时先走「加速路径」按 `KNOWN_MANAGERS` 直接找并挂；未全部挂满则启动 `ClassLoader.loadClass` 指纹观察，达到 `ENOUGH = 3` 个管理器后摘钩。
- `HookScout`：在 `loadClass`/`findClass` after 回调里维护 `sPending` 待挂名单，类加载时整批交付给 `HookSniper`；同时对 `specscene/scene` 两个包做轻量反射形状侦察，统计疑似 TCA 仓库。
- `HookSniper`：实现三级解析链——「名字+形状」「仅名字」「形状+nameRegex 混淆模式」；对 Kotlin 协程参数特殊处理（`isContinuation`）；提供 `hookOnClass`、`hookOptional`、`hookDeferred` 等变体，并用 `sHooked` 去重。
- `DeviceListHook`：提供 `looksLikeDeviceManager` 的形状判定（by-did + 集合双条件）与 `hookDeviceManager` 的实际挂载；被注册中心与指纹路径复用。
- `HookReport`：统一记录 OK / SKIP / FAIL 三态，包含 group、target、detail 字段，并输出可被界面读取的 JSON。
- `HookUtil`：反射与 hook 的安全壳，避免异常上抛影响米家进程。

**本节来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [DeviceListHook.java:280-439](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L280-L439)
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)

## 架构总览
`install(XC_LoadPackage)` 是两条主链路的汇聚点：`HookRegistry.install` 先跑已知类名，再启动指纹；`HookScout.install` 则常驻 `loadClass` 与 `findClass` 观察者，兜底延迟与形状侦察。

```mermaid
sequenceDiagram
    participant Entry as "XposedEntry.install"
    participant Reg as "HookRegistry.install"
    participant Scout as "HookScout.install"
    participant Bridge as "XposedBridge"
    participant Loader as "ClassLoader.loadClass"

    Entry->>Reg: install(lpparam)
    Reg->>Reg: 遍历 KNOWN_MANAGERS，直接 findClass 并 hook
    Reg->>Reg: startFingerprinting()
    Reg->>Bridge: hookAllMethods(ClassLoader, "loadClass", FINGERPRINT)
    Note right of Reg: 若 sManagersHooked >= ENOUGH=3，跳过指纹

    Entry->>Scout: install(lpparam)
    Scout->>Bridge: hookAllMethods(ClassLoader, "loadClass", PROBE)
    Scout->>Bridge: hookAllMethods(BaseDexClassLoader, "findClass", PROBE)

    Loader-->>Bridge: afterHookedMethod(loadClass)
    Bridge->>Scout: PROBE.afterHookedMethod
    Note over Scout: 优先匹配 sPending 并 deliver
    Scout->>Scout: watched(name) && deepWanted(name)?
    Scout->>Scout: deepProbe(clazz) 做形状侦察

    Bridge->>Reg: FINGERPRINT.afterHookedMethod
    Note over Reg: worthChecking -> looksLikeDeviceManager -> stopFingerprinting
```

**图表来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)

## 关键组件深度解析

### 两级定位方案（HookRegistry）
`HookRegistry` 的核心在于「快」与「省」：大部分版本下第一个 for 循环就能命中，挂完即结束；只有挂不够时才启动全量类加载观察。

| 阶段 | 触发条件 | 行为 | 开销特征 |
| --- | --- | --- | --- |
| 加速路径 | `install()` 初始 | 遍历 `KNOWN_MANAGERS`，`findClass` 命中后交 `DeviceListHook.hookDeviceManager` | 只查常量数组，命中即零开销 |
| 形状粗筛 | 指纹 after 回调 | `worthChecking` 只做字符串前缀与包长度判断 | 纯字符串，不反射 |
| 形状匹配 | 粗筛通过 | 调用 `DeviceListHook.looksLikeDeviceManager` 拿 `getDeclaredMethods()` 比对 by-did + 集合 | 命中后挂满即摘钩 |
| 停止指纹 | `sManagersHooked >= ENOUGH` | 调用 `stopFingerprinting()` 解挂 `loadClass` | 一次性成本，后续无常驻 |

`ENOUGH = 3` 代表「设备层已挂满」的经验阈值。当达到该阈值，`startFingerprinting` 会提前返回，不再重复挂 `loadClass`；否则 `sLoaderUnhooks` 持有所有 Unhook，最终由 `stopFingerprinting()` 统一回收。

**本节来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)

### 延迟挂点（HookScout）
`HookScout` 解决的是「安装时类尚未加载」的问题。页面级类（如 `TcaDetailSelectViewModel`）在点开页面才加载，`install` 阶段的 `forName` 必然失败。这里改用 `await(className, watcher)` 登记到一个 `ConcurrentHashMap` 的待挂队列，类真正被加载后由 `deliver` 一次性回调所有等待者。

- `WATCH` 决定哪些包需要进入常规跟踪；`SKIP` 列出系统/三方库白名单。
- `DEEP_MAX = 600` 控制形状侦察的类数量上限，`MAX_PROBE = 20000` 控制总探测数上限，超出后直接 return，防止内存膨胀。
- 对 `specscene/scene` 两个包执行 `deepProbe`：只要类同时存在 `(String, Continuation)` 与 `(String, String, Continuation)` 两种方法形态，就认为是一个「疑似 TCA 配置仓库」，记录一条 OK 报告，便于下次按新类名直挂。
- `IN_PROBE` `ThreadLocal` 包裹反射代码，避免「反射 → 类加载 → 又进 after 回调」形成死递归。

**本节来源**
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)

### 三级解析链（HookSniper）
`HookSniper.resolve` 依次尝试三种方式，并把命中方式写入报告的 `detail`，升级后一眼看出靠什么活下来的：

1. **名字 + 形状**：类名与方法名都能匹配，参数/返回类型符合 `Shape`，最稳。
2. **名字**：方法名还在但参数变了（比如米家给某方法多加了个参），回退到按名全挂，由回调自身按运行时参数分派。
3. **形状 + nameRegex**：方法名也被 R8 改了，只在类的声明方法里按「参数个数 + 参数类型 + 可选混淆名模式」扫一遍，减少误挂范围。

此外提供多个便捷 API：
- `hookOnClass(Class, ...)`：已持有 `Class` 时的直挂版本（常用于实现类从字段/单例反出来的晚绑定场景）。
- `hookOptional(...)` / `hookOnClassOptional(...)`：目标接口可能被删改时不刷 FAIL，只记 SKIP，保证体检不被拖红。
- `hookDeferred(...)`：适配插件 dex 的空壳问题，主 dex 同名类为空时登记 `DeferredRetry`，再次加载同名类时重试，命中补 OK。

候选类数组支持多目标去重：`sHooked` 的键是「声明类#方法/参数数@回调类名」，既避免同一方法重复挂载，也允许同一个方法被不同用途的挂点分别监听（例如观测层与应答层并存）。

`Shape.matches` 中对 Kotlin 协程做了特殊处理：`isContinuation` 不是简单比类名（因为 `kotlin.coroutines.Continuation` 的具体实现可能被混淆为 `cy5`），而是沿接口/父类递归查找是否实现带 `resumeWith(Object)` 接口的 `Continuation` 语义。

**本节来源**
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)

### 递归防护
三类 ThreadLocal / 静态变量共同构成防御面：

| 名称 | 作用域 | 保护目标 |
| --- | --- | --- |
| `sBusy` (`HookRegistry`) | ThreadLocal<Boolean> | 反射读取形状本身会触发新的类加载，防止回调套回调 |
| `IN_PROBE` (`HookScout`) | ThreadLocal<Boolean> | 形状侦察里的反射触发类加载又不进递归回调 |
| `sHooked` (`HookSniper`) | 全局 Set<String> | 同一方法同一回调不去重重复挂载 |

同时用 `MAX_PROBE=20000`、`DEEP_MAX=600` 限定扫描总量与反射深度，`shapeWalk` 内部 depth > 6 也尽早返回，避免栈深失控。

**本节来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)

### 形状判定与设备管理器挂载（DeviceListHook）
`looksLikeDeviceManager` 采用「必需一半 + 另一半放宽」的策略：

- 必需一半：类中存在 `(String) -> Device/DeviceStat` 的查询方法（参数长度为 1 且参数类型为 `String`，返回值满足 `isDeviceLike`）。
- 另一半：任一**无参**且返回 `Collection` 或 `Map` 的方法也算列表出口——这是为了兼容 Kotlin 版仓库中全部被 R8 改名的 getter。

`hookDeviceManager` 则进一步区分主查询与附属表：`DeviceManagerImpl` 这类实现类除了 `getDeviceByDid` 还有一堆隐藏成员表的查询方法，这些会被 `isAuxTableLookup` 跳过，避免假 did 被当成「组内隐藏成员」而丢失。实际挂载统一交给 `HookSniper.hookResolved` 做去重与报告归一化。

```mermaid
flowchart TD
    Start(["looksLikeDeviceManager(clazz)"]) --> GetMethods["clazz.getDeclaredMethods()"]
    GetMethods --> Loop{"逐个方法"}
    Loop --> Static{"是 static?"}
    Static -->|是| Skip["跳过"] --> Next["下一个方法"]
    Static -->|否| CheckByDid{"(String)->Device-like?"}
    CheckByDid -->|是| SetByDid["hasByDid=true"] --> Next
    CheckByDid -->|否| CheckList{"无参 返回 Collection/Map<br/>或 getSubDeviceByParentDid(String)->Collection?"}
    CheckList -->|是| SetList["hasList=true"] --> Next
    CheckList -->|否| Next
    Next --> Done{"hasByDid && hasList ?"}
    Done -->|是| True["true"]
    Done -->|否| False["false"]
```

**图表来源**
- [DeviceListHook.java:280-439](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L280-L439)

**本节来源**
- [DeviceListHook.java:280-439](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L280-L439)

### 报告与界面呈现（HookReport + DebugActivity）
`HookReport` 维护一组 Row，每行含 `group`、`target`、`status`、`detail`、`ts` 五个字段，并提供 `ok/skip/fail` 三个工厂方法。`snapshotJson()` 输出包含 process、moduleVersion、configSource、injectDevices 等信息的完整快照，最终由 `publish` 落库供界面读取。

界面上 `DebugActivity` 按 `HookReport.FAIL` → `HookReport.SKIP` → `HookReport.OK` 的顺序逐段汇总，用户可以直观看到哪些钩子是红色（失败）、黄色（跳过）、绿色（命中）。

```mermaid
stateDiagram-v2
    [*] --> 命中检查
    命中检查 --> OK : "hookHit 数 > 0"
    命中检查 --> SKIP : "命中但都已挂过<br/>或类未加载/可选挂点无此方法"
    命中检查 --> FAIL : "没有方法符合形状<br/>或解析异常"
    OK --> 输出到 HookReport
    SKIP --> 输出到 HookReport
    FAIL --> 输出到 HookReport
    输出到 HookReport --> 界面展示 : "DebugActivity 读取 snapshotJson"
```

**图表来源**
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)
- [DebugActivity.java:1-200](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L1-L200)

**本节来源**
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)
- [DebugActivity.java:1-200](file://app/src/main/java/com/mijia/devicesim/ui/DebugActivity.java#L1-L200)

## 依赖关系分析
Hook 相关类之间的耦合关系如下：

```mermaid
classDiagram
    class HookRegistry {
        -KNOWN_MANAGERS String[]
        -EXPLICIT_ANCHORS Set~String~
        -ENOUGH int
        -sChecked Set~String~
        -sManagersHooked int
        -sLoaderUnhooks Set
        -sBusy ThreadLocal
        +install(lpparam) void
        -startFingerprinting() void
        -stopFingerprinting() void
        -worthChecking(rawName) boolean
    }

    class HookScout {
        -WATCH String[]
        -DEEP String[]
        -SKIP String[]
        -MAX_PROBE int
        -DEEP_MAX int
        -sPending Map
        -sSeen Set
        -sDeepSeen Set
        -IN_PROBE ThreadLocal
        +install(lpparam) void
        +await(className, watcher) void
        +probes() int
        +pendingCount() int
        -deepProbe(clazz) void
        -isContinuation(c) boolean
    }

    class HookSniper {
        -sHooked Set~String~
        +hook(...) int
        +hookOnClass(...) int
        +hookOptional(...) int
        +hookDeferred(...) int
        +hookResolved(m, callback) boolean
        -mount(...) int
        -resolve(...) Resolution
        -hookHits(list, callback) int
        -hookOnce(m, callback) boolean
    }

    class DeviceListHook {
        +looksLikeDeviceManager(clazz) boolean
        +hookDeviceManager(clazz) int
        -isAuxTableLookup(clazz, m) boolean
        -isDeviceLookup(m) boolean
    }

    class Shape {
        -params String[]
        -ret String
        +matches(m) boolean
        -isContinuation(c) boolean
        -shapeWalk(c, depth) boolean
    }

    HookRegistry --> DeviceListHook : "looksLikeDeviceManager / hookDeviceManager"
    HookRegistry --> HookScout : "指纹观察（共用 loadClass 钩子）"
    HookScout --> HookSniper : "deliver -> await 回调"
    DeviceListHook --> HookSniper : "hookResolved"
    HookSniper --> Shape : "使用"
    HookSniper --> HookUtil : "findClassQuiet"
```

**图表来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [DeviceListHook.java:280-439](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L280-L439)

**本节来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [DeviceListHook.java:280-439](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L280-L439)

## 性能考量
本模块在「尽力命中」与「绝不阻塞」之间做权衡，主要优化点包括：

- **纯字符串粗筛优先**：`worthChecking` / `watched` / `deepWanted` 均不做反射，只截串、看前缀、数点号，代价极低。
- **早停机制**：`sManagersHooked >= ENOUGH` 立即摘掉 `loadClass` 指纹钩子，不给米家留常驻开销。
- **上限收敛**：`MAX_PROBE = 20000` 限制类探测总数，`DEEP_MAX = 600` 限制形状侦察规模，`describe` 最多打印 12 条方法摘要。
- **ThreadLocal 防递归**：`sBusy`、`IN_PROVE` 防止反射触发的类加载再次进入回调，避免无限递归导致的卡顿甚至崩溃。
- **缓存**：`HookUtil.sClassCache` 缓存类解析结果；`ReflectFields` 的否定缓存避免重复 NoSuchField 异常。
- **异步与批量**：`deliver` 整批回调 `sPending` 中的 watcher；真设备链路在 `DeviceListHook` 中使用单线程后台执行器与防抖，避开冷启动高峰。

[本节未直接分析具体源码片段，无需来源标注]

## 故障排查指南
下表汇总常见问题、成因线索与对应查看位置：

| 现象 | 可能成因 | 查看与处置 |
| --- | --- | --- |
| 全部白/黄（全部跳过或未命中） | 类确实未加载；或 `shape` 描述太窄导致 `resolve` 的 shape 分支无结果 | 在「钩子命中」页查看 `group/class/detail`；detail 中会带上「本类方法形状」，据此调整 `Shape` |
| 类名被 R8 改名 | `KNOWN_MANAGERS` 失效，加速路径 skip；若未达 `ENOUGH=3`，指纹路径仍在跑 | 确认是否命中「形状+模式」或「名字（形状已变）」分支；必要时在 `KNOWN_MANAGERS` 补充实测类名 |
| 协程参数类型被混淆 | 旧实现按类名比，认不出 `cy5` 之类 | `Shape.isContinuation` 已通过接口结构检测 `resumeWith(Object)`，确保传入的协程参数形参用 `"Continuation"` 即可 |
| 延迟挂点一直 pending | `CLASS_LOADER` 钩子未被拿到，或类从未被 ClassLoader 载入 | 检查 `HookScout.install` 的报告行 `group=scout, target=ClassLoader`；确认 `addFlow.probe` 的扫描出口是否可用 |
| 界面「体检」被红线刷屏 | 非可选挂点在 `resolve` 时抛出异常或无任何命中 | 改为 `hookOptional` / `hookOnClassOptional`，或先用 `KNOWN_MANAGERS` 收窄后再以 `Shape` 精确定位 |

诊断入口：`HookReport.snapshotJson()` 产出的 JSON 中 `rows[].{group, target, status, detail}` 就是定位依据；`process` 与 `moduleVersion` 用于区分进程与模块版本。

**本节来源**
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)

## 结论
本项目通过「两级定位 + 三级解析 + 延迟兜底 + 反射深度控制」的组合拳，在 R8 混淆与频繁升级的双重压力下仍然能保持较高的鲁棒性。加速路径保证绝大多数日常升级一次命中；指纹路径在需要时自动接管；形状匹配让混淆方法名也不再致命；`HookReport` 把每一次命中/跳过/失败都变成可读的诊断信息，让开发者无需 dump 反汇编即可定位问题。

[本节为总结性内容，未直接分析具体源码，无需来源标注]

## 附录：新增一个 Hook 点的步骤

1. **登记锚点（优先）**：如果目标类名相对稳定，把它加入 `HookRegistry.KNOWN_MANAGERS`（设备层）或使用 `HookUtil.hookByClassName` 显式锚点；若该类名只是「首页卡片点击」这类入口实现类，可直接放入 `EXPLICIT_ANCHORS` 绕开形状筛选。
2. **用 `HookSniper.hook` 描述目标**：给出 `className`、`names`、`shape`、`nameRegex`（如 `"[oO0]{6,9}"`）以及回调。命中方式会被写入报告。
3. **类尚未加载时用 `HookScout.await` 兜底**：`hook` 内部会在 `findClass` 失败时自动 `await`，类加载后原流程重跑。
4. **对「会随版本消失」的接口**：改用 `hookOptional` / `hookOnClassOptional`，失败记 SKIP 而不是 FAIL。
5. **对插件 dex 空壳**：改用 `hookDeferred`，主 dex 同名类为空时登记 `DeferredRetry`，插件类到达后自动重试。
6. **验证**：运行后打开「钩子命中」页，关注 `group/class/method` 三元组。白 = 命中（OK），黄 = 跳过（SKIP），红 = 失败（FAIL）；detail 中会附带「本类方法形状」，据此修正 `Shape` 常量即可。

**本节来源**
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)