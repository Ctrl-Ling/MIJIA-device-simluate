# HookSniper：三级解析链与方法形状匹配

<cite>
**本文档引用的文件**
- [HookSniper.java](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java)
- [HookUtil.java](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java)
- [HookScout.java](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java)
- [HookReport.java](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java)
</cite>

## 目录

1. [简介](#简介)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [关键组件深度分析](#关键组件深度分析)
6. [依赖关系分析](#依赖关系分析)
7. [性能考量](#性能考量)
8. [排障指南](#排障指南)
9. [结论](#结论)

## 简介

`HookSniper` 是本项目里「把模糊目标定位成精确 `Method`，再挂上回调」的核心决策引擎。它解决的问题不是「能不能 hook」，而是「米家升级后类名、方法名、参数个数、返回类型都变了一次之后，这次到底靠什么活下来」。

它的核心思想是三级降级：

| 级别 | 判断依据 | 适用场景 | 命中报告标识 |
|---|---|---|---|
| 一级 | 类名 + 方法名 + 形状 | 最稳，名字和参数都没变 | 名字 + 形状 |
| 二级 | 类名 + 方法名 | 方法名还在、参数个数/类型变了 | 名字（形状已变） |
| 三级 | 类 + 形状 + nameRegex | 类和方法名都换了 | 形状 + 模式 |

这套机制让「升级导致某条钩子静默失效」变成「报告里写清楚这次是靠哪一级活下来的」。同时它还内置了协程参数检测、延迟加载等待、多候选类去重、安装期与延迟命中双重去重等能力。

## 项目结构

与 `HookSniper` 相关的代码集中在三个类中：

- `HookSniper`：解析策略、Shape 模型、三级链路、去重与挂载入口。
- `HookUtil`：底层反射安全壳、类查找缓存、按名全挂的实现、全局 `sInstalled` 去重。
- `HookScout`：类加载监控、待挂队列、延迟挂载投递。
- `HookReport`：OK / SKIP / FAIL 三态记录，最终输出到界面。

```mermaid
graph TB
    A["HookSniper<br/>三级解析与 Shape"] --> B["HookUtil<br/>findClassQuiet<br/>hookAllByName<br/>sInstalled"]
    A --> C["HookScout<br/>await / loadClass 回调"]
    A --> D["HookReport<br/>ok / skip / fail"]
    C --> B
    A --> E["XposedBridge<br/>hookMethod"]
```

**图表来源**
- [HookSniper.java:200-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L200-L530)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)

**小节来源**
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)

## 核心组件

### Shape 模型

`Shape` 是一个静态内部类，用于描述「方法应该长什么样」，而不是死绑具体签名。

#### 构造与参数约定

| 工厂方法 | 语义 | 参数数组约定 |
|---|---|---|
| `Shape.of(ret, params...)` | 指定返回类型 + 位置参数 | `null` 表示任意参数；`"Continuation"` 走特殊协程分支；其余用 `getSimpleName()` 严格比对 |
| `Shape.anyArgs(ret)` | 只看返回类型 | 内部传 `ret, null`，即完全不做参数检查 |
| `Shape.noArgs(ret)` | 返回类型 + 无参 | 内部传 `ret, new String[0]` |

其中：

- `params == null` 表示「不检查参数」，此时 `matches` 直接跳过参数循环，只按返回类型过滤。
- `params.length != m.getParameterTypes().length` 时立即失败。
- `"Continuation"` 会走 `isContinuation(Class)`，不再比较类名。
- 其他值要求 `want.equals(p[i].getSimpleName())`，所以混淆类不会通过简单类名校对。
- 当 `ret != null` 时才比较返回类型；`ret.equals(got)` 为假且 `ret` 不是 `"Object"` 时才失败。这个 `Object` 豁免是为了兼容泛型接口实现返回 `Object` 的写法。

```mermaid
flowchart TD
    Start(["Shape.matches(Method)"]) --> CheckParams{"params 是否为 null？"}
    CheckParams -->|"否"| CountCheck{"参数个数一致？"}
    CheckParams -->|"是"| RetCheck["进入返回类型检查"]
    CountCheck -->|"否"| Fail1["返回 false"]
    CountCheck -->|"是"| Loop["逐个位置比类型"]
    Loop --> IsNull{"want == null？"}
    IsNull -->|"是"| Next["继续下一个参数"]
    IsNull -->|"否"| IsCont{"want == Continuation？"}
    IsCont -->|"是"| ContCheck{"是 Continuation 吗？"}
    ContCheck -->|"否"| Fail2["返回 false"]
    ContCheck -->|"是"| Next
    IsCont -->|"否"| NameCheck{"getSimpleName 相等？"}
    NameCheck -->|"否"| Fail2
    NameCheck -->|"是"| Next
    Next --> DoneParams["完成参数遍历"]
    DoneParams --> RetCheck{"ret != null？"}
    RetCheck -->|"否"| True["返回 true"]
    RetCheck -->|"是"| RetEq{"返回类型 == ret？"}
    RetEq -->|"是"| True
    RetEq -->|"否"| RetObj{"ret == Object？"}
    RetObj -->|"是"| True
    RetObj -->|"否"| Fail3["返回 false"]
```

**图表来源**
- [HookSniper.java:60-125](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L60-L125)

#### 协程参数检测链路

实测在 `11.10.623` 中，Kotlin 协程的具体实现类被 R8 混淆成了类似 `cy5` 的名字，因此不能直接用 `getSimpleName()` 去比 `Continuation`。

于是采用结构识别：

1. `isContinuation(c)` 调用 `shapeWalk(c, 0)`。
2. `shapeWalk` 遇到 `c == null`、`c == Object.class` 或递归深度大于 6 时返回 `false`，防止死环。
3. 如果简单类名就是 `Continuation` 或 `ContinuationImpl`，直接命中。
4. 如果当前类型是接口且声明了 `resumeWith(Object)`，命中。
5. 否则沿所有接口递归，再沿父类递归。
6. `hasResumeWith` 只扫描 `getDeclaredMethods()`，异常被吞掉。

深度上限 `6` 来自设计取舍：Kotlin 协程继承链最长也就几层，而超过 6 层再往上找，已经接近危险区，容易踩进框架或第三方库的奇怪继承树。

```mermaid
flowchart TD
    Entry(["isContinuation(class)"]) --> Walk(["shapeWalk(class, depth=0)"])
    Walk --> NullObj{"class 是 null / Object.class？<br/>或 depth > 6？"}
    NullObj -->|"是"| No["返回 false"]
    NullObj -->|"否"| Simple{"简单名 == Continuation<br/>或 ContinuationImpl？"}
    Simple -->|"是"| Yes1["返回 true"]
    Simple -->|"否"| Iface{"是接口且<br/>有 resumeWith(Object)？"}
    Iface -->|"是"| Yes2["返回 true"]
    Iface -->|"否"| Interfaces["遍历接口递归 shapeWalk"]
    Interfaces --> Super["递归 shapeWalk(父类)"]
    Super --> End(["返回是否命中"])
```

**图表来源**
- [HookSniper.java:127-155](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L127-L155)

**小节来源**
- [HookSniper.java:42-155](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L42-L155)

### 三级解析链

`resolve(clazz, names, shape, nameRegex)` 返回一个 `Resolution`，携带命中方法列表、命中方式字符串，以及可选的问题说明。

执行顺序如下：

1. 先按 `names` 在类的所有声明方法里取同名方法集合 `byName`。
2. 如果 `byName` 非空：
   - 未提供 `shape` → 全部命中，标记为「名字」。
   - 提供了 `shape` → 逐个调 `shape.matches`。
     - 有命中 → 标记为「名字 + 形状」，若只有部分重载命中则写「名字 + 形状（部分重载）」。
     - 全没命中 → 认为「方法名还在但形状变了」，退回按名全挂，并把实际方法形状记入报告，提示下次直接按常量改。
3. 如果 `byName` 为空且 `shape != null`：
   - 编译 `nameRegex`，非法正则会被忽略并退化为纯形状扫描。
   - 遍历 `allDeclared` 中所有非桥接、非合成、非抽象的方法，用正则先筛名，再用 Shape 判形。
   - 命中方式记为「形状」或「形状 + 模式」。
4. 如果 `byName` 为空且 `shape == null`：
   - 记问题 `problem = "方法名不存在且没有形状兜底；本类方法形状: "` + 实际方法摘要。

`allDeclared` 会沿父类一直走到 `Object.class`，跳过桥接、合成方法和抽象方法，避免把不会被调用的占位挂上去。`describe` 最多输出 12 个方法，每个方法以「名称(参数类型)->返回类型」格式呈现。

```mermaid
flowchart TD
    Start(["resolve(clazz, names, shape, regex)"]) --> ByName["取出 byName(同名方法)"]
    ByName --> HasName{"byName 为空？"}
    HasName -->|"否"| HasShape{"shape 为空？"}
    HasShape -->|"是"| HowName["命中 = byName<br/>how = 名字"]
    HasShape -->|"否"| FilterShape["对 each byName 做 shape.matches"]
    FilterShape --> ShapeHit{"有命中？"}
    ShapeHit -->|"是"| HowNamedShape["how = 名字+形状<br/>或 名字+形状（部分重载）"]
    ShapeHit -->|"否"| FallbackName["回退 byName 全量<br/>how = 名字（形状已变，全挂）"]
    HasName -->|"是"| HasRegex{"shape != null？"}
    HasRegex -->|"否"| Problem["problem = 方法名不存在<br/>且无形状兜底"]
    HasRegex -->|"是"| CompileRegex["尝试编译 nameRegex"]
    CompileRegex --> ScanAll["遍历 allDeclared"]
    ScanAll --> MatchReg{"regex 允许这个方法名？"}
    MatchReg -->|"否"| Skip["跳过"]
    MatchReg -->|"是"| MatchShape["shape.matches 判定"]
    MatchShape --> AddHit["加入 hits"]
    AddHit --> HowShape["how = 形状 或 形状+模式"]
    HowName --> Done(["返回 Resolution"])
    HowNamedShape --> Done
    FallbackName --> Done
    Problem --> Done
    HowShape --> Done
```

**图表来源**
- [HookSniper.java:260-315](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L260-L315)

#### mount 与报告写入

`mount` 是标准强制挂载入口：

1. 调用 `resolve`，异常捕获后记 `HookReport.fail`。
2. 如果 `r.problem != null`，记 `HookReport.fail` 并返回 0。
3. 调 `hookHits` 挂上能挂的方法。
4. 新挂了 → `HookReport.ok`，detail 包含命中数与命中方式。
5. 已有命中但都被跳过 → `HookReport.skip`。
6. 一个都没有命中 → `HookReport.fail`，detail 带上本类方法形状摘要。

**小节来源**
- [HookSniper.java:260-345](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L260-L345)

### 三类公开 API

| API | 用途 | 找不到类的行为 |
|---|---|---|
| `hook(loader, group, className, names, shape, nameRegex, callback)` | 单目标标准入口 | 交给 `HookScout.await`，记 `skip` 文案「类尚未加载，已交侦察兵等待」 |
| `hook(..., callback)` 不带 `nameRegex` | 便捷重载 | 默认 `nameRegex == null`，走上面同一套逻辑 |
| `hook(loader, group, classNames[], names, shape, nameRegex, callback)` | 多候选类 | 逐个 `findClassQuiet`；已加载的直接挂；未加载的统一登记 `await`；全部未加载才记一次 `skip` 提示候选数量 |

多候选类的返回值是所有已加载类挂点数的累加，而未加载项不会产生重复 `HookReport` 条目——只在 `loaded == 0` 时写一条含候选总数的 `skip`。

**小节来源**
- [HookSniper.java:157-245](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L157-L245)

### `hookOnClass`

`hookOnClass(Class<?> clazz, group, names, shape, nameRegex, callback)` 面向的是「类已经在手里」的场景：例如从字段、单例、接口返回值里反出来的实现类，类名运行时才知道。

它与普通 `hook` 的区别在于：

- 不走 `HookUtil.findClassQuiet(className, loader)`，也就不会触发 `HookScout.await`。
- 直接走同一套 `mount` 流程。
- 配套提供不带 `nameRegex` 的重载。

这样可以把晚绑定目标统一归到狙击手管理，而不是绕开整套延迟与去重体系。

**小节来源**
- [HookSniper.java:200-210](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L200-L210)

### 去重与幂等

这里有两道保险。

第一道在 `HookSniper.sHooked`：

- 键为 `声明类#方法名/参数个数@回调匿名类名`。
- 带回调身份的原因是同一个方法可能被不同用途的观察者使用，只按「声明类 # 方法 / 参数数」去重会把后来的真实应答层丢掉，`v139` 的 `callSmartHomeAPI=0` 就因这种撞车出问题。
- 添加成功才调 `XposedBridge.hookMethod`；抛出异常时把键移除并记警告日志。

第二道在 `HookUtil`：

- `sInstalled` 使用 `类名#方法名(typesOf(paramTypes))` 作键。
- `findAndHookMethod` 抛异常时会退回到 `hookAllByName`，后者在每个方法上额外注册 `类名#方法名(all:参数个数)`。
- 全部失败会 `sInstalled.remove(sig)`，保证可重试。

由于存在「安装期命中」与「延迟命中」两条路径，两者必须独立维护状态，否则延迟阶段可能重复注册同一条 Xposed hook。狙击手的 `sHooked` 正是为了兜住这条边界。

```mermaid
sequenceDiagram
    participant Caller as "业务调用方"
    participant Sniper as "HookSniper.mount"
    participant Util as "HookUtil.sInstalled"
    participant Set as "Sniper.sHooked"
    participant Bridge as "XposedBridge"

    Caller->>Sniper: "hook(...)"
    Sniper->>Sniper: "resolve(...) 三级解析"
    Sniper->>Set: "hookOnce(method, callback)"
    Set-->>Set: "插入 声明类#方法/参数@回调类"
    Set->>Bridge: "hookMethod"
    Bridge-->>Set: "成功或异常"
    Set-->>Caller: "是否计入新增挂点"
    Note over Set,Bridge: "失败则移除键并记录日志"
```

**图表来源**
- [HookSniper.java:470-495](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L470-L495)
- [HookUtil.java:45-115](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L45-L115)

**小节来源**
- [HookSniper.java:470-505](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L470-L505)
- [HookUtil.java:25-115](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L25-L115)

### 示例用法

以下是一段标准用法所表达的流程，不包含具体源码实现细节，仅供阅读 HookReport 时对照：

1. 第一次调用：优先期望「已知类 + 已知方法名 + Shape」命中，返回结果会显示「名字 + 形状」。
2. 米家给方法加了一个参数：名字还在、Shape 不匹配，`resolve` 会自动退到「名字（形状已变，全挂）」，并在 detail 中附带本类实际方法形状。
3. 再次升级，方法名也改了：`names` 为空集合，`resolve` 走到第三级，用 `nameRegex` 如 `[oO0]{6,9}` 过滤混淆名，再以 Shape 筛选，命中后显示「形状 + 模式」。
4. 如果这三级都没命中，报告应给出「本类方法形状」，以便下一次直接根据列出的参数列表修改 `Shape` 常量。
5. 对于「某个版本可能删掉该接口」的目标，改用 `hookOptional`，命中记 OK，缺失记 SKIP，不会刷出一整页 FAIL。

**小节来源**
- [HookSniper.java:260-425](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L260-L425)

## 架构总览

```mermaid
graph TB
    subgraph "暴露 API 层"
        S1["hook(...) 单目标"]
        S2["hook(...) 便捷重载"]
        S3["hook(ClassLoader, group, String[] classNames, ...)"]
        S4["hookOnClass(...)"]
        S5["hookOptional / hookDeferred"]
    end

    subgraph "决策层 HookSniper"
        RES["resolve 三级解析"]
        SHAPE["Shape.matches"]
        CONT["isContinuation / shapeWalk"]
        MOUNT["mount / mountOptional / mountDeferred"]
        HITS["hookHits"]
        ONCE["hookOnce + sHooked"]
    end

    subgraph "支撑层"
        U1["HookUtil.findClassQuiet"]
        U2["HookUtil.hookAllByName"]
        U3["HookUtil.sInstalled"]
        SC["HookScout.await / loadClass 回调"]
        RP["HookReport.ok/skip/fail"]
    end

    S1 --> RES
    S2 --> RES
    S3 --> RES
    S4 --> MOUNT
    S5 --> MOUNT

    RES --> SHAPE
    SHAPE --> CONT
    MOUNT --> HITS
    HITS --> ONCE
    ONCE --> U1
    RES --> U1
    RES --> U2
    MOUNT --> RP
    S1 --> SC
    S3 --> SC
    S5 --> SC
```

**图表来源**
- [HookSniper.java:157-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L157-L530)
- [HookUtil.java:30-115](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L30-L115)
- [HookScout.java:170-220](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L170-L220)
- [HookReport.java:25-65](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L25-L65)

## 关键组件深度分析

### `Shape` 与 `isContinuation`

`Shape.matches` 的设计重点是「尽量宽松地猜，尽量准确地错」。

- 不传参数时只做返回类型校验，这是给「我不关心参数怎么传」的场景准备的。
- `null` 参数槽用于占位任意类型的参数，适合只想固定第 N 个位置的情况。
- `"Continuation"` 不比较简单类名，因为 Kotlin 协程实现可能被混淆成 `cy5`。
- `ret` 为 `null` 时表示不看返回类型；`ret == "Object"` 是显式兼容返回 `Object` 的写法，不算误匹配。

`isContinuation` 的路径选择体现了混肴抗性：

- 深度限制为 6，既覆盖正常 Kotlin 继承链，又避免在未知继承树里无限递归。
- 接口优先判断 + 所有接口递归 + 父类递归，确保即使继承链和接口都在变化也能命中。
- `hasResumeWith` 对 `getDeclaredMethods()` 的异常进行就地吞掉，因为反射探测本身属于副作用很小、失败可以接受的诊断性操作。

```mermaid
classDiagram
    class Shape {
        -String[] params
        -String ret
        +static of(ret, params) Shape
        +static anyArgs(ret) Shape
        +static noArgs(ret) Shape
        +matches(m) boolean
        -isContinuation(c) boolean
        -shapeWalk(c, depth) boolean
        -hasResumeWith(c) boolean
    }

    class Resolution {
        +List~Method~ hits
        +String how
        +String problem
    }

    class HookSniper {
        +static hook(...) int
        +static hookOnClass(...) int
        +static hookOptional(...) int
        +static hookDeferred(...) int
        -resolve(clazz, names, shape, nameRegex) Resolution
        -mount(group, clazz, names, shape, nameRegex, callback) int
    }

    Shape <.. HookSniper : "内部类"
    Resolution <.. HookSniper : "私有类"
```

**图表来源**
- [HookSniper.java:42-155](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L42-L155)
- [HookSniper.java:255-345](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L255-L345)

**小节来源**
- [HookSniper.java:60-155](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L60-L155)

### 三级解析的实际调用序列

```mermaid
sequenceDiagram
    participant App as "应用初始化代码"
    participant Sniper as "HookSniper.hook"
    participant Util as "HookUtil.findClassQuiet"
    participant Scout as "HookScout"
    participant Mount as "Mount.resolve + hookHits"
    participant Report as "HookReport"

    App->>Sniper: "hook(loader, group, className, names, shape, regex, cb)"
    Sniper->>Util: "findClassQuiet(className, loader)"
    Util-->>Sniper: "clazz 或 null"

    alt "类已加载"
        Sniper->>Mount: "mount(...)"
        Mount->>Mount: "resolve(names -> shape -> regex)"
        Mount->>Report: "ok/skip/fail"
    else "类未加载"
        Sniper->>Scout: "await(className, watcher)"
        Sniper->>Report: "skip(类尚未加载)"
        Note over Scout: "ClassLoader.loadClass 后再触发 watcher"
        Scout->>Sniper: "回调内再次 mount"
    end
```

**图表来源**
- [HookSniper.java:157-210](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L157-L210)
- [HookScout.java:170-220](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L170-L220)

**小节来源**
- [HookSniper.java:157-210](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L157-L210)

### `HookUtil.install` 侧的 `sInstalled` 双重保险

`HookUtil.hookMethod` 做了两件事：

1. 以 `类名#方法名(参数)` 作为键加入 `sInstalled`，重复直接返回。
2. 若 `findAndHookMethod` 失败，自动退到 `hookAllByName`，按同名把所有重载挂完，并把原始异常原因写到报告里。

这保证了「参数写死导致签名变化」这一最常见升级故障，不会表现为钩子整体失效，而是降级为按名全挂。

`hookAllByName` 从子类向上走到 `Object.class`，每个方法的挂载键为 `类名#方法名/all:参数个数`，因此同一方法在不同类上的同名单过也不会互相遮挡。

```mermaid
flowchart TD
    A(["hookMethod(group, clazz, methodName, callback, paramTypes)"]) --> Sig["构造签名键"]
    Sig --> Installed{"sInstalled 已存在？"}
    Installed -->|"是"| False1["返回 false"]
    Installed -->|"否"| TryExact["findAndHookMethod"]
    TryExact --> ExactOk{"成功？"}
    ExactOk -->|"是"| OkExact["HookReport.ok 精确签名"]
    ExactOk -->|"否"| Fallback["hookAllByName 按名全挂"]
    Fallback --> AllOk{"至少命中 1 个？"}
    AllOk -->|"是"| OkFallback["HookReport.ok 按名全挂 N 个重载"]
    AllOk -->|"否"| RemoveKey["移除 sInstalled 键"]
    RemoveKey --> Fail["HookReport.fail"]
    OkExact --> TrueTrue(["返回 true"])
    OkFallback --> TrueTrue
    Fail --> False2(["返回 false"])
```

**图表来源**
- [HookUtil.java:45-115](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L45-L115)

**小节来源**
- [HookUtil.java:30-115](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L30-L115)

## 依赖关系分析

```mermaid
graph LR
    HookSniper["HookSniper"] --> HookUtil["HookUtil"]
    HookSniper --> HookScout["HookScout"]
    HookSniper --> HookReport["HookReport"]
    HookUtil --> Xposed["XposedHelpers / XposedBridge"]
    HookSniper --> Xposed
    HookScout --> Xposed
    HookSniper -.-> Shape["Shape 内部类"]
    HookSniper -.-> Resolution["Resolution 内部类"]
    HookScout -.-> Watcher["Watcher 回调接口"]
```

**图表来源**
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)

耦合特征：

- `HookSniper` 对外部唯一强依赖是 `HookReport` 与 `Log`；其他外部交互均经过 `HookUtil`、`HookScout` 与 `XposedBridge`。
- `Shape` 完全不依赖上层，只依赖 `java.lang.reflect.Method` 与 `Class`，因此可以作为模块间传递的形状契约。
- `HookScout` 不知道任何具体 hook 目标，只负责“类被加载”的通知，从而避免狙击手在模块初始化时就强触发类加载。

**小节来源**
- [HookSniper.java:1-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L530)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)
- [HookScout.java:1-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L259)

## 性能考量

| 环节 | 成本特征 | 保护措施 |
|---|---|---|
| `findClassQuiet` | 类查找 | 使用 `sClassCache` 按类名缓存，反射异常不放大 |
| `allDeclared` | 类加载时的反射枚举 | 跳过桥接、合成、抽象方法；只走到 `Object.class` |
| `shapeWalk` | 协程回溯 | 深度上限 6；空引用与 `Object.class` 提前结束；`hasResumeWith` 异常原地捕获 |
| `HookScout` | 每类做一次字符串前缀判断 | `SKIP` 白名单跳过系统/三方包；`DEEP_MAX = 600`；`MAX_PROBE = 20000`；`IN_PROBE` 线程本地开关防递归 |
| `describe` | 失败时打印方法列表 | 最多 12 条 |
| `Pattern.compile` | 编译 nameRegex | 放在 resolve 中只编译一次，且编译失败不影响后续扫描 |
| `HookReport` | 汇总写入 | 批量 `snapshotJson`，JSON 构造异常只返回空对象，不阻断上报 |

`HookScout.deepProbe` 仅在 `deepWanted` 包名前缀命中且位于 `deepWanted` 列表时才做反射，并且通过 `IN_PROBE` 线程本地标志阻止“反射触发类加载 → 又进入 PROBE”这一潜在死循环。

**小节来源**
- [HookSniper.java:340-395](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L340-L395)
- [HookScout.java:60-240](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L60-L240)
- [HookUtil.java:30-45](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L30-L45)

## 排障指南

### 参数个数变化

现象：一级命中失败，报告出现「名字（形状已变，全挂；实际 xxx)」这类 detail。

排查步骤：

1. 先看报告中的「实际方法形状」，确认是参数个数增加还是参数类型变化。
2. 如果是参数个数增加，优先按二级「名字」逻辑生效，让回调用运行时参数区分重载。
3. 如果还想走精确匹配，修改 `Shape.noArgs(ret)` 或 `Shape.of(ret, "ParamType", ...)` 中的长度与类型。
4. 注意 `HookUtil.hookMethod` 也会自己再降一次级：精确签名失败会继续走 `hookAllByName`。

相关实现位置参见方法匹配与降级分支。

### 返回类型变化

现象：返回类型变化导致 `ret != null` 分支失败。

处理要点：

- `ret` 不是 `null` 且与实际返回类型不同时才会失败。
- 若实际实现返回 `Object`，`ret == "Object"` 会被视为兼容，不必为此单独放宽。
- 若返回类型确实随版本改变，且不想影响其他目标，可改用 `Shape.anyArgs("Object")` 并配合更严格的 nameRegex。

### Continuation 仍匹配失败

排查顺序：

1. 确认传入 Shape 的位置确实是协程参数位置，`"Continuation"` 只会按协程结构匹配对应槽位。
2. 检查该方法的实际参数类型是否是接口形式：`isContinuation` 会优先查接口方法 `resumeWith(Object)`。
3. 如果目标类继承层次很深或被多层包装，确认 `shapeWalk` 的深度是否足够：当前硬编码上限为 6，超出就会按「不是 Continuation」处理。
4. 如果目标方法是普通 `(String, Continuation)` 之外的形式，不应再靠 `"Continuation"` 匹配，应改为用 `anyArgs` 或显式参数类型匹配。

### 多个候选类都未加载时的 skip 文案

现象：多候选 `hook(loader, group, classNames[], ...)` 返回 0，报告里出现「候选类都尚未加载（N 个），已交侦察兵」。

含义：

- 所有候选类都在 `HookScout` 登记了延迟回调。
- 只要其中一个先被加载并命中，就能拿到实际挂载结果。
- 如果最后全部未加载，需要检查模块是否真的触发过 `HookScout.install`，以及目标包是否命中 `WATCH` 前缀。

### 命中但被判定为“都已经挂过”

报告 detail 为「命中 N 个但都已经挂过」。

可能原因：

1. 同一条 `hook` 被调用了多次。
2. 多进程或延迟命中与安装期命中撞车。
3. 两个不同回调试图挂在同一个 `Method` 上，但使用了相同的匿名回调类名。

解决方向：

- 保证 `hook` 每条业务目标只调一次。
- 如果是同一方法上的多用途观察者，必须让回调类的 `getClass().getName()` 唯一；狙击手正是用 `声明类#方法名/参数个数@回调类名` 做唯一键，匿名类定义处唯一即可满足。
- 需要查看 `sHooked` 与 `HookUtil.sInstalled` 两个键空间，它们各自承担不同层的保护职责。

### 「本次靠什么活下来」

读报告的 `detail` 或 `target` 行即可确定：

| detail 片段 | 含义 |
|---|---|
| `名字 + 形状` 或 `名字 + 形状（部分重载）` | 一级精准命中 |
| `名字（形状已变，全挂）` | 方法名还在但形状变了 |
| `形状` | 无 names，仅靠 Shape |
| `形状 + 模式` | 依靠 `nameRegex` 过滤混淆名后再做 Shape |
| `类尚未加载，已交侦察兵等待` | 延迟路径，类加载后会再试一次 |

**小节来源**
- [HookSniper.java:260-425](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L260-L425)
- [HookUtil.java:45-115](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L45-L115)
- [HookReport.java:25-65](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L25-L65)

## 结论

`HookSniper` 的价值不在于 hook 本身的实现，而在于把「升级后方法变了」这件事从一个静默失败变成一个可读的决策过程：

- `Shape` 用简单类名与结构识别替代死绑签名，专门应对混淆与 Kotlin 协程实现替换。
- 三级解析让「名字 + 形状」「名字」「形状 + 正则」形成清晰降级链，升级后仍可自解释。
- `isContinuation` 用接口与继承回溯配合深度上限，解决了混淆后无法按类名识别协程参数的实际问题。
- 两类去重表分别承担狙击手级与工具级防护，使延迟命中与安装期命中都能幂等。
- 所有失败和跳过都会落到 `HookReport`，并且失败详情尽可能包含本类方法形状，让下一次 Shape 改写有据可依。

对使用者来说，最有效的实践是：始终先提交「已知名 + Shape」，必要时带上 nameRegex，最后才考虑退到纯名字或纯形状。这样每次升级，报告中的命中方式就会直接告诉你是稳定的一级、还是正在演化的二三级。