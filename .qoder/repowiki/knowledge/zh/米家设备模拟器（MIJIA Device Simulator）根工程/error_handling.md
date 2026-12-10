## 总体结论

本仓库**没有统一的异常体系、全局中间件或自定义 `throws` 契约**。错误传播由三套并列策略构成，并在热路径上把「反射解析失败」和「详细日志拼装」两处的异常/字符串构建开销做了短路降级。

1. 面向外部协议（miIO / HTTP / 小爱）返回的是「状态码常量 + 结果对象」，不抛异常；
2. 面向模块内部网络 IO 抛出自定义 `IOException*` 子类；
3. 所有诊断输出统一走 `Log.d/w/e`，再经反射分派到 XposedBridge.log 或 logcat。
4. `ReflectFields` 将每轮设备刷新时的 `NoSuchFieldException` 探测收敛为缓存的 null 返回，是本次增量新增的「用值替代异常」的典型实践。

## 1. miIO / Miot 应答层：哨兵常量 + 校验工具类

- `core/MiioCode.java` 是唯一的 miIO 错误码集中地。`OK = 0`、`ACCEPTED = 1`，失败码一律用 `failure(siid, piid, code)` 按官方 `-70xxxyzzz` 位段拼装（siid(3) + piid(2) + code(2)），`isFailure(code)` 以 `code < 0` 判定。`validId` / `validProp` / `validAction` 负责 id 合法性校验，`echoDid` 在 did 回显不一致时返回请求侧 did。
- 该类 Javadoc 明确其目的不是“自己造错误码”，而是把散落在 Hook 里的字面量收敛起来，以后按官方表补码只改一处。所有调用点通过 `MiioCode.failure(...)` / `MiioCode.OK` 取得应答值。

## 2. 进程/命令执行层：Result 值对象替代异常

- `core/ProcessRestarter.java` 的所有公开方法（`hasRoot()`、`restartAll()`、`restartVoice()`、`restartMijia()`）都返回内部静态类 `Result { boolean ok; String message }`，`fail(msg)` / `success(msg)` 作为工厂。
- 任何一环失败（找不到 su、授权超时、`force-stop` 未输出 DONE 哨兵、`InterruptedException`）都返回 `ok=false` 加人类可读消息，调用方自行决定提示文案。`DONE` 哨兵字符串 (`__DS_RESTART_DONE__`) 用于区分“超时半途”和“真成功”。

## 3. 远端清单下载层：自定义异常 + try-catch 消化

- `core/CatalogUpdater.java` 中定义两个私有静态异常：`IOExceptionNoLocation`（重定向缺少 Location）、`IOExceptionTooManyRedirects`（超过 MAX_REDIRECT 次重定向），并抛出而非返回。上层调用地使用 try-catch 捕获并给出用户提示，而正常的 JSON 解析失败则普遍采用 `catch (Throwable ignored)` 吞掉，属于静默降级。

## 4. 日志系统：`Log` 是唯一的错误信息出口

- `core/Log.java` 提供 `d/w/e(msg, t?)` 以及带开关的 `v()`；`e(msg, Throwable)` 会把 throwable 的 `getClass().getSimpleName()` 与 `getMessage()` 一并拼进一行。当 `verboseEnabled()`（对应配置项 `settings.verboseLog`）为 true 时最多打印前 12 行栈帧。
- 输出路径有**两层 try/catch 兜底**：先尝试 `XposedBridge.log`，失败后再退到 `android.util.Log.i(TAG, line)`；再失败就直接丢掉。注释解释原因——UI 进程里没有 XposedBridge 这个类，会报 `NoSuchClassDefFoundError`，必须每句都经 tryReflect 壳。
- 这意味着：**错误不会被向上冒泡到崩溃回调**，而是尽可能写入日志文件（LSPosed 下落盘到 `modules_*.log`），供外部排查。

## 5. 热路径上的异常/性能短路（v484 新增）

- **反射字段解析短路**：`core/ReflectFields.java`（v484）在设备列表出口、真设备采集、场景 TCA 补数据等热路径中，对每个 bean 探测 `did/model/name/homeId` 等字段。旧实现靠 `NoSuchFieldException` 驱动逐层 `getDeclaredField`，每次探测都要填栈。新实现改为 `ConcurrentHashMap` 分桶缓存：
  - 找到 `Field` 后直接缓存，后续 `get/set` 走已解析实例；
  - 翻到 `Object.class` 确认字段不存在时缓存特殊哨兵 `MISSING`，`find` 返回 `null`，`isMissing` 可直接判断；
  - 发生非预期异常（`SecurityException`、链接错误）时缓存哨兵 `UNRESOLVED`，下次重试而非永久误判为缺失；
  - 桶数上限 `MAX_CLASSES = 512`，超出整体 `clear()` 重来。
  - `find/get/set` 均**声明不抛异常**（`get`/`set` 内部仍 catch `Throwable` 归一化为 null/false）。单测 `ReflectFieldsTest` 覆盖了本类/父类字段、缺失记忆、实例复用、null 输入安全四组不变量。
- **CallLog 详记短路**：`core/CallLog.record` 热路径原本先把 input/output 全部 StringBuilder 拼接后再交给 `Log.v` 判断开关，等于白造内存。现已改为 `if (Log.verboseEnabled())` 前置守卫，仅在 verbose 打开时才构造那一串长日志。同时 GET 读流水按 `did|key` 做 1 秒内去重窗口，避免面板刷新时的爆盘。

## 6. UI 层的常见习惯

- 单例提示：`ui/Toasts.java`（结合 `CoreUtils.getToast()`）是主线程友好型提示入口；`MainActivity.java` 等在捕获异常后用 `Toasts.show(this, "打开米家失败：" + e.getMessage())` 暴露原始消息给调试用户。
- 大量 `catch (Throwable ignored)` 出现在 `bridge/HaBridge.java`、`voice/DelayedVoiceTasks.java`、`hook/XiaoaiTextHook.java` 等位置，意图是把“非致命数据格式问题”静默丢弃（如 `Integer.valueOf` 失败返回默认值 -1/0）。`CallLog.Entry.toJson()` 中也用同一模式保证序列化失败不中断记录。
- 未捕获异常：代码中没有全局 `Thread.UncaughtExceptionHandler`，依赖系统默认的 ANR/崩溃机制。

## 约定小结

| 场景 | 采用的方式 | 证据位置 |
|---|---|---|
| 对外协议应答 | 使用 `MiioCode.OK` / `MiioCode.ACCEPTED` / `MiioCode.failure(...)` 生成整型态码 | `core/MiioCode.java` |
| 本地子进程/Root 操作失败 | 返回 `ProcessRestarter.Result.ok == false` 及可读 message | `core/ProcessRestarter.java` |
| 远端清单 IO 错误 | 抛出自定义 `IOExceptionNoLocation` / `IOExceptionTooManyRedirects` | `core/CatalogUpdater.java` |
| 反射字段解析失败 | 缓存命中后 `find` 返回 null、`get`/`set` 返回 null/false，不抛异常 | `core/ReflectFields.java` |
| 全部诊断输出 | 仅通过 `Log.d/w/e/v`（含 verbose 开关） | `core/Log.java` |
| 热路径日志/异常短路 | `CallLog.add` 内 `Log.verboseEnabled()` 前置守卫；GET 1 秒去重 | `core/CallLog.java` |
| 非致命解析失败 | `catch (Throwable ignored)` 静默降级 | `bridge/HaBridge.java`、`core/CallLog.java` 多处 |
| 全局未捕获异常 | 无，依赖系统默认 | — |
