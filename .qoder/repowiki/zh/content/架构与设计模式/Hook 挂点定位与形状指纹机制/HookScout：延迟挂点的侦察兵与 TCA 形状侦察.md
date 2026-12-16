# HookScout：延迟挂点的侦察兵与 TCA 形状侦察

<cite>
**本文引用的文件**
- [HookScout.java](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java)
- [HookSniper.java](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java)
- [HookReport.java](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java)
</cite>

## 目录

1. [问题背景](#问题背景)
2. [项目结构定位](#项目结构定位)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [关键机制详解](#关键机制详解)
6. [依赖关系分析](#依赖关系分析)
7. [性能特征](#性能特征)
8. [常见问题排查](#常见问题排查)
9. [总结](#总结)

## 问题背景

米家是一个不断升级的宿主应用，每次发布都可能改变类名、方法名和入口包。如果模块在安装阶段硬编码查找这些类，会出现两种典型失败场景：

- **安装时找不到类**：页面级 `ViewModel` 和场景相关页面类往往要用户点进页面才会加载，`findClassQuiet` 在模块初始化拿不到。
- **升级后静默失效**：过去找不到就记录一条 `SKIP`，界面报告里只有一条跳过信息；升级后能力页直接变空，却没有足够线索说明这次是「哪个仓库出口变了」。

`HookScout` 解决的是同一个问题：**把「找类」这件事推迟到类真正被加载的那一刻**。它只做两件事：

1. 记住调用方点名想要的类，一旦系统 `ClassLoader` 把它加载进来，就把类交给注册者重新尝试挂载。
2. 对 `specscene` 和 `scene` 两个包做轻量反射形状侦察，发现同时具备 `(String, Continuation)` 和 `(String, String, Continuation)` 方法的类，上报为「疑似 TCA 配置仓库」，让升级时能立刻看到新的目标类名。

这样即使类是延迟加载的、甚至整包都换了名字，也能保证能力页不会因为安装阶段的 `SKIP` 而悄悄变空。

## 项目结构定位

| 职责 | 文件 | 说明 |
|---|---|---|
| 类加载侦察、延迟等待名单、深度形状侦察 | `HookScout.java` | 不挂载业务钩子，只提供「谁被加载了」和「这个类像不像 TCA 仓库」的信息 |
| 类解析与挂钩决策 | `HookSniper.java` | 先尝试静态 `findClass`，找不到就走 `HookScout.await`，类到达后重放同一套解析逻辑 |
| 命中、跳过、失败、探测进度汇总 | `HookReport.java` | 所有状态都落库，调试页面可以按分组查看 |

```mermaid
graph TB
    A["Xposed 类加载回调<br/>loadClass / findClass"] --> B["HookScout.PROBE"]
    B --> C{"是否在待挂名单"}
    C -->|"是"| D["deliver 交付 Watcher"]
    C -->|"否"| E{"是否受关注包"}
    D --> E
    E -->|"不是"| F["跳过统计"]
    E -->|"是"| G["去重并计数"]
    G --> H{"是否为 specscene/scene"}
    H -->|"否"| I["结束"]
    H -->|"是"| J["IN_PROBE 保护 + deepProbe"]
    J --> K["HookReport 上报疑似仓库"]
    D --> L["HookSniper.onLoaded<br/>mount 重放挂载"]
```

**图表来源**
- [HookScout.java:100-230](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L100-L230)
- [HookScout.java:230-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L230-L259)
- [HookSniper.java:120-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L120-L200)

**章节来源**
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookSniper.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L200)

## 核心组件

### `HookScout` 公开能力

| API | 语义 | 副作用 |
|---|---|---|
| `install(loadPackageParam)` | 安装 `ClassLoader.loadClass` 与 `BaseDexClassLoader.findClass` 两类监控 | 失败或一个挂点都没拿到记一次 `FAIL`；成功记 `OK` 并统计挂点数 |
| `await(className, watcher)` | 登记延迟挂载目标 | 写入 `sPending`，不触发任何挂载 |
| `seen(name)` | 查询类是否已见过 | 仅读，用于上层决定是否再等 |
| `probes()` | 返回已统计类数 | 只读 |
| `pendingCount()` | 返回待挂类数量 | 只读 |
| `stop()` | 摘掉全部 `Unhook` | 打印累计探针数和交付次数 |

内部还有两个观察者回调入口：`Watcher.onLoaded(Class<?>)` 由 `delivered` 调用，`PROBE.afterHookedMethod` 负责主流程。

**章节来源**
- [HookScout.java:60-145](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L60-L145)
- [HookScout.java:150-200](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L200)
- [HookScout.java:230-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L230-L259)

### `HookSniper` 中的 `HookScout` 协作点

`HookSniper.hook(...)` 的标准写法遵循固定模式：

1. 用 `HookUtil.findClassQuiet` 立即尝试解析类。
2. 若 `clazz == null`，调用 `HookScout.await(className, onLoaded)`。
3. `onLoaded` 中重新执行 `mount`，把结果写回 `HookReport` 和日志。
4. 立即返回 `0`，并记一条 `SKIP`，说明「已经交给侦察兵等待」。

这种「找不到就登记、找到了就重跑」的语义，使同一段挂载逻辑既能用在快速路径，也能用在延迟路径。候选类名版本同理：已加载的立即 `mount`，未加载的也走 `await`，谁先到挂谁。

**章节来源**
- [HookSniper.java:120-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L120-L200)

## 架构总览

```mermaid
sequenceDiagram
    participant App as "米家进程"
    participant VM as "ART 类加载器"
    participant Scout as "HookScout PROBE"
    participant Sniper as "HookSniper"
    participant Report as "HookReport"

    App->>VM: loadClass("TcaDetailSelectViewModel")
    VM-->>App: Class 对象
    App->>Scout: afterHookedMethod
    Scout->>Scout: 从 sPending 移除等待者
    alt 有等待者
        Scout->>Sniper: onLoaded(clazz)
        Sniper->>Sniper: mount(...) 重新解析
        Sniper->>Report: skip 或 ok 写入报告
        Sniper-->>Scout: 完成
    else 无等待者
        Scout->>Scout: watched / seen / MAX_PROBE 判定
    end
    Scout->>Scout: 满足条件则 deepProbe
    Scout->>Report: ok(疑似 TCA 仓库)
```

**图表来源**
- [HookScout.java:150-220](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L220)
- [HookSniper.java:120-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L120-L200)
- [HookReport.java:60-110](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L60-L110)

## 关键机制详解

### 等待名单机制

`sPending` 以全类名为键保存 `Watcher` 列表。`await` 允许同名重复登记，因为 `computeIfAbsent` 只在 key 首次出现时创建列表，同一类的多个钩子会追加到同一列表；但每个 `Watcher` 仍是独立对象，`deliver` 依次调用，互相隔离。

`install` 的职责是把两个加载入口的 `Unhook` 合并到一个集合中：

- `ClassLoader.loadClass` 是最常见的主路径。
- `dalvik.system.BaseDexClassLoader.findClass` 覆盖部分 dex 直达反射路径，这些路径不一定经过 `loadClass`。
- 任一 `hookAllMethods` 抛异常会被捕获并记 `HookReport.fail`；但如果**两个来源都失败导致 `all.isEmpty()`**，就会额外记一条「一个挂点都没拿到，延迟挂载不可用」的错误，让用户知道整套延迟挂载策略在当前进程不可用。

`deliver` 会把 `waiters.size()` 累加进 `sDelivered`，单个 `Watcher.onLoaded` 抛出异常只打警告日志，不会中断其余等待者。

```mermaid
flowchart TD
    Start(["await"]) --> Check["检查 className 与 watcher 是否为空"]
    Check -->|"为空"| Exit(["直接返回"])
    Check -->|"有效"| Put["sPending.computeIfAbsent<br/>追加 Watcher"]
    Put --> Log["记录待挂数量"]
    Log --> Exit

    Deliver(["DELIVER 触发"]) --> Add["sDelivered += waiters.size()"]
    Add --> Loop{"下一个 Waiter"}
    Loop -->|"存在"| Call["调用 onLoaded"]
    Call --> Catch{"是否抛异常"}
    Catch -->|"是"| Warn["Log.w 异常详情"]
    Catch -->|"否"| Next["继续下一个"]
    Warn --> Next
    Next --> Loop
    Loop -->|"结束"| Done["日志记录累计交付数"]
```

**图表来源**
- [HookScout.java:150-200](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L200)
- [HookScout.java:200-215](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L200-L215)

**章节来源**
- [HookScout.java:80-145](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L80-L145)
- [HookScout.java:150-215](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L215)

### 探测顺序

`afterHookedMethod` 的判定顺序直接影响统计正确性：

1. 通过 `IN_PROBE` 排除自身反射触发的递归加载。
2. 取 `param.getResult()` 并确认是 `Class`。
3. **先处理待挂名单**：用 `sPending.remove(name)` 一次性取出并移除整个列表，这样同名可多次 `await` 各自独立，且不会被后续 `watched` 过滤截断。
4. 若不在 `WATCH` 中直接返回。
5. 通过 `sSeen.add(name)` 做去重——`add` 返回 `false` 表示已见过，直接放弃后续统计。
6. 把 `sProbes` 写成局部变量 `n`，避免并发写入造成中间值不可读。
7. `n > MAX_PROBE = 20000` 时停止记录，防止升级后某宿主大量加载第三方类导致计数器无限增长。
8. `n % 200 == 0` 时输出一次进度日志，包含已探数量与当前待挂数量。

**注意**：`MAX_PROBE` 只对 `sProbes` 统计生效，不阻止 `watched` 之后的 `deepWanted` 判断；因此深探上限由 `deepProbe` 内的 `sDeepSeen.size() > DEEP_MAX` 控制。

```mermaid
flowchart TD
    Entry(["PROBE 回调"]) --> ProbeCheck{"IN_PROBE 是否已设置"}
    ProbeCheck -->|"是"| Drop(["跳过"])
    ProbeCheck -->|"否"| Result{"结果是 Class?"}
    Result -->|"否"| Drop
    Result -->|"是"| Pending["尝试从 sPending 移除等待列表"]
    Pending --> HasWaiters{"是否有等待者"}
    HasWaiters -->|"是"| Deliver["deliver 逐个调用 Watcher"]
    HasWaiters -->|"否"| Watched["watched 前缀判断"]
    Deliver --> Watched
    Watched -->|"不在关注包"| Drop
    Watched -->|"在关注包"| Seen["sSeen.add(name)"]
    Seen -->|"已见"| Drop
    Seen -->|"未见"| Inc["sProbes+1"]
    Inc --> Limit{"超过 MAX_PROBE?"}
    Limit -->|"是"| Drop
    Limit -->|"否"| Progress{"每 200 条打进度日志"}
    Progress --> Deep["deepWanted 判断"]
    Deep -->|"否"| Drop
    Deep -->|"是"| ProbeFlag["设置 IN_PROBE 后 deepProbe"]
    ProbeFlag --> End(["清理 IN_PROBE 并返回"])
    Drop --> End
```

**图表来源**
- [HookScout.java:150-190](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L190)

**章节来源**
- [HookScout.java:150-220](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L220)

### 深度形状侦察

`DEEP` 是 `WATCH` 的子集，只有 `com.xiaomi.smarthome.specscene.` 和 `com.xiaomi.smarthome.scene.` 才进入反射阶段。这样既缩小范围，又保留对实际承载 TCA 配置能力的两个包的观测。

侦察规则如下：

- `deepWanted` 首先拒绝包含 `$` 的名字，即不扫描匿名类、局部类和嵌套成员类。这大幅减少反射开销，同时避免对非顶层仓库的误判。
- 命中后先把 `IN_PROBE.set(Boolean.TRUE)` 置位，确保 `deepProbe` 内部的反射加载不会再次进入 `PROBE`。
- `deepProbe` 优先判断 `sDeepSeen` 与 `DEEP_MAX = 600`，达到上限后立即返回。
- 使用 `getDeclaredMethods` 遍历方法，遇到第一个 `String` + `Continuation` 双参方法设 `has2 = true`，第一个 `String` + `String` + `Continuation` 三参方法设 `has3 = true`，两者同时成立就提前 `break`。
- 最终 `has2 && has3` 且 `sRepoReported.add(clazz.getName())` 成功，才上报一条 `HookReport.ok` 记录，并把类名打印到调试日志。
- `isContinuation` 只比较简单类名是否为 `Continuation`；这与 `HookSniper.Shape` 里的接口式判断是两套实现，`HookScout` 的版本更保守、更贴近“方法签名长什么样”，适合做形态识别。

`HOOK_SCOUT` 上报的组名是 `"scout"`，因此调试页面的 `group` 列可以直接筛选出这些自动探测到的候选仓库。

```mermaid
flowchart TD
    Wanted["deepWanted(name)"] --> TopLevel{"不含 $ ?"}
    TopLevel -->|"否"| Skip(["跳过"])
    TopLevel -->|"是"| Seen["sDeepSeen.add(name)"]
    Seen --> Dup|"已是新类?"
    Dup -->|"否"| Skip
    Dup -->|"是"| Size{"sDeepSeen.size ≤ DEEP_MAX?"}
    Size -->|"否"| Skip
    Size -->|"是"| Scan["getDeclaredMethods 扫描"]
    Scan --> Match2{"找到 (String, Continuation)?"}
    Match2 -->|"否"| Match3
    Match2 -->|"是"| Match3{"找到 (String, String, Continuation)?"}
    Match3 -->|"否"| Skip
    Match3 -->|"是"| Reported{"sRepoReported 尚未报告?"}
    Reported -->|"否"| Skip
    Reported -->|"是"| Report["HookReport.ok 疑似 TCA 仓库"]
```

**图表来源**
- [HookScout.java:215-245](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L215-L245)

**章节来源**
- [HookScout.java:25-45](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L25-L45)
- [HookScout.java:215-245](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L215-L245)

### 生命周期与统计

| 状态字段 | 用途 | 可见方式 |
|---|---|---|
| `sPending` | 延迟挂载队列 | `pendingCount()` 暴露数量 |
| `sSeen` | 已见类名集合 | `seen(name)` 暴露判断 |
| `sDeepSeen` | 已做过形状侦察的类 | 仅内部使用 |
| `sRepoReported` | 已上报过的疑似 TCA 仓库 | 仅内部使用 |
| `sProbes` | 受关注类加载总数 | `probes()` |
| `sDelivered` | 已交付的等待者总数 | `stop()` 的收尾日志中包含 |
| `sUnhooks` | 所有 Xposed `Unhook` 集合 | `stop()` 内逐个摘除 |
| `IN_PROBE` | `ThreadLocal<Boolean>` 保护位 | 防止反射递归 |
| `Watch.onLoaded` | 延迟挂载的统一通知入口 | 供 `HookSniper` 等消费 |

`stop()` 把 `sUnhooks` 置空后再摘，避免并发下读到一半集合；摘除过程中抛异常被忽略，日志仍然正常打印。它适合调试退出或测试清理时使用。

**章节来源**
- [HookScout.java:60-100](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L60-L100)
- [HookScout.java:200-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L200-L259)

### 与狙击手协作的流程语义

`HookSniper.hook(loader, group, className, names, shape, nameRegex, callback)` 的实现体现了标准的协作约定：

- 立即用 `HookUtil.findClassQuiet` 判断类是否可用。
- 若结果为 `null`，不失败、不退回到降级分支，而是 `HookScout.await(className, onLoaded)`，然后记录一条解释性的 `SKIP` 并返回 `0`。
- `onLoaded` 中完整重放 `mount(group, clazz, names, shape, nameRegex, callback)`，返回值决定后续延迟命中日志；命中结果由 `mount` 写入 `HookReport`。
- 候选类名版本对「已加载」和「未加载」分别处理，最后只在全部未加载时上报一次候选列表尚未加载的 `SKIP`。

这套设计的关键语义是：**延迟挂载不是兜底补偿，而是同一份挂载逻辑的第二次执行机会**。因此命中状态和失败原因都能准确落在同一份报告中。

```mermaid
flowchart LR
    A["HookSniper.hook"] --> B["findClassQuiet 立即解析"]
    B --> C{"clazz 是否为 null"}
    C -->|"否"| M["mount 直接挂载"]
    C -->|"是"| W["HookScout.await 登记"]
    W --> R["HookReport.skip<br/>类尚未加载，已交侦察兵等待"]
    R --> Ret0(["返回 0"])
    A -->|"已加载时"| RetN(["返回挂载个数"])
    subgraph LoaderEvent["类随后被加载"]
        L["HookScout.deliver"] --> O["onLoaded(clazz)"]
        O --> N["mount 重放解析"]
        N --> H["HookReport 写入真实命中或失败"]
    end
    W -.->|"类到来时"| L
```

**图表来源**
- [HookSniper.java:120-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L120-L200)
- [HookScout.java:150-215](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L215)
- [HookReport.java:70-110](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L70-L110)

**章节来源**
- [HookSniper.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L200)

## 依赖关系分析

```mermaid
classDiagram
    class HookScout {
        +install(lpparam) void
        +await(className, watcher) void
        +seen(name) boolean
        +probes() int
        +pendingCount() int
        +stop() void
    }

    class Watcher {
        <<interface>>
        +onLoaded(clazz) void
    }

    class HookSniper {
        +hook(loader, group, className, names, shape, nameRegex, callback) int
        +hookOnClass(clazz, group, names, shape, callback) int
    }

    class HookReport {
        +ok(group, target, detail) void
        +skip(group, target, detail) void
        +fail(group, target, detail) void
        +snapshotJson() String
    }

    HookSniper --> HookScout : "await 登记延迟挂载"
    HookScout ..> Watcher : "通知 onLoaded"
    HookScout --> HookReport : "fail/skip/ok 上报"
    HookSniper --> HookReport : "写入挂载结果"
```

**图表来源**
- [HookScout.java:60-145](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L60-L145)
- [HookSniper.java:120-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L120-L200)
- [HookReport.java:25-110](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L25-L110)

**章节来源**
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookSniper.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L200)
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)

## 性能特征

| 操作 | 时间/空间复杂度 | 主要限制 |
|---|---|---|
| `await` | `O(1)` 平均写入 | 内存上限由待挂类数量决定 |
| `watched` | `O(W+S)`，`W`、`S` 为数组长度 | 全部是字符串前缀判断 |
| `seen` | `O(1)` | `ConcurrentHashMap.newKeySet` |
| `deliver` | `O(waiters.size())` | 单次类加载最多触发一次 |
| `deepProbe` | `O(M)`，`M` 为顶层类的方法数 | `DEEP_MAX = 600` 限制类数 |
| `probes` 累计 | 每次加一，到 `MAX_PROBE` 封顶 | `20000` 防内存失控 |

整体开销模型是「**大部分操作都是常量或线性短数组判断，深度反射被限制在两个包、两个层级和 600 个类之内**」。这是刻意选择的结果：

- 不做类的全量扫描。
- 不做任意层级的递归反射。
- 用 `IN_PROBE` 防止 `getDeclaredMethods` 或构造器反射带来的二次类加载。
- 每 200 条才输出一次进度日志，避免高频日志拖慢启动。

如果未来需要调整节奏，最安全的方式是按优先级修改：先收紧 `WATCH` 和 `DEEP`，再收紧 `MAX_PROBE` 或 `DEEP_MAX`，最后才考虑放宽日志频率。

## 常见问题排查

### `await` 后一直 pending

最常见原因是目标类从未被当前进程的类加载器加载，或者调用方传入了错误的类名。排查步骤：

1. 先看 `HookReport` 对应条目是否为 `SKIP`，detail 里是否写着已交侦察兵等待。
2. 用 `HookScout.pendingCount()` 观察待挂类数量是否持续存在。
3. 确认 `CLASS_NAME` 与宿主最终运行时的全限定名完全一致，大小写和 `$` 都不能错。
4. 如果目标类来自独立 `ClassLoader`，应改用 `hookOnClass` 或直接传入正确的类实例，不要只依赖全局类加载器回调。
5. 如果类确实没加载，说明该类属于「永远不调用的冷路径」，此时应检查宿主逻辑是否已退化到其他入口，而不是把 `await` 当成万能兜底。

### 探测数量触顶后不再记录

当 `sProbes` 超过 `MAX_PROBE = 20000`，`afterHookedMethod` 会在更新计数后直接返回，此后该进程不再增加 `sProbes`，也不再记录进度日志。这是一个刻意的防护：如果宿主机上存在大量动态生成类，`sProbes` 可能短时间内冲高。若诊断时需要更大视野，可在压力较小环境下临时调大常量，但不要在生产版本放开过宽。

### `IN_PROBE` 未清理导致漏报

`IN_PROBE` 是 `ThreadLocal<Boolean>`，正常情况下 `deepProbe` 的 `finally` 块会移除它。如果未来有人绕过这一保护，直接把探测逻辑放进 `IN_PROBE` 判断外部，或让 `deliver` 内部抛出未捕获异常，可能造成线程局部值残留，使后续 `PROBE` 回调被整体跳过。排查时应：

- 检查 `finally` 是否仍包裹 `IN_PROBE.remove()`。
- 检查 `deliver` 中对异常的处理是否吞掉了 `finally` 的执行。
- 在极端情况下，可以通过重启宿主进程恢复，因为 `IN_PROBE` 是进程级线程局部状态。

### R8 改了 TCA 出口包名时的排查方式

R8 的类/包混淆通常影响类名，但不一定改变包前缀。如果连包名都变了，现有 `WAIT` 和 `DEEP` 前缀会整体错过。推荐做法：

1. 打开调试报告，看 `group = scout` 的行是否还有最新的目标类。
2. 如果完全没有 `scout` 行，说明 `LOAD_CLASS` 的两个监控本身就没装到，应先查 `HookReport` 中是否出现 `fail(ClassLoader...)`。
3. 如果 `LOAD_CLASS` 成功但无任何 `scout` 命中，说明宿主实际使用的 TCA 仓库已迁移到其它包，需要把新包加入 `WATCH` 与 `DEEP`。
4. 如果只是类名变了而包没变，`deepProbe` 的形态匹配仍能命中，报告会给出新的全类名，后续 `HookSniper` 可以直接用它重建目标。
5. 如果方法签名发生变化，应检查 `HookSniper.Shape` 是否仍把 `Continuation` 识别为协程参数；`HookScout.isContinuation` 只用简单名对比，因此不能替代 `Shape.matches` 的结构判断。

**章节来源**
- [HookScout.java:150-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L150-L259)
- [HookSniper.java:30-120](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L30-L120)
- [HookReport.java:25-110](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L25-L110)

## 总结

`HookScout` 把「类什么时候加载」这个异步事实变成可订阅事件，使 `HookSniper` 无需区分安装期还是运行期，也不再把页面级 `ViewModel` 找不到当作终局失败。它的价值体现在三个方面：

1. **延迟挂载可靠**：`loadClass` 与 `findClass` 双源收集 `Unhook`，失败有明确失败位置，成功有挂点数量和关注包数。
2. **形状侦察可诊断**：`specscene` 和 `scene` 的顶层类按 `(String, Continuation)` 与 `(String, String, Continuation)` 双签名识别，并用 `sDeepSeen`、`DEEP_MAX`、`IN_PROBE`、`sRepoReported` 四层保护，避免反复报告、越界和递归。
3. **升级路径透明**：`pendingCount`、`probes`、`seen`、`sDelivered` 共同提供运行时能见度；`HookReport` 的 `skip`、`ok`、`fail` 三类状态让「安装时跳过、后来挂载成功」和「升级后入口类改名」都可以被界面直接呈现。

未来新增目标时应保持统一习惯：找不到类就走 `await` 而不是 `SKIP` 了事；对跨包变化的仓库优先靠形状探测上报，再用报告中的类名重建静态目标。这样既能扛住 R8 改名，也能在宿主卸载某个冷路径时保持安静且不丢能力。

[本节未直接分析具体代码片段，故不附加章节来源]