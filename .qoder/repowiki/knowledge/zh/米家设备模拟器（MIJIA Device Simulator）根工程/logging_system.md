## 1. 使用的日志框架

项目**不依赖任何第三方日志库**。唯一的日志入口是 `com.mijia.devicesim.core.Log`，所有业务代码通过它输出；另外 `CallLog` 在热路径上也复用该 API 的 `verboseEnabled()` 短路。

## 2. 关键文件

- `app/src/main/java/com/mijia/devicesim/core/Log.java` —— 唯一日志 API，定义 `d/w/e(String|msg,Throwable)/v` 与 `setVerbose`/`verboseEnabled`。
- `app/src/main/java/com/mijia/devicesim/core/CallLog.java` —— 「最近控制调用记录」入内存队列并落盘，其 `add()` 热路径用 `Log.verboseEnabled()` 做短路，避免关闭详细日志时仍拼接完整 input/output 字符串。
- `app/src/main/java/com/mijia/devicesim/core/SimConfig.java` —— 定义配置字段 `verboseLog`（默认 `false`），序列化到 JSON。
- `app/src/main/java/com/mijia/devicesim/core/ConfigRepository.java` —— 加载配置后调用 `Log.setVerbose(parsed.verboseLog)`；并在 `sLoaded == false` 时用 `Log.w` 打印「为什么首页没有假设备」（不受 `verboseLog` 控制）。
- `app/src/main/java/com/mijia/devicesim/ui/GlobalSwitches.java` —— UI 页里的「详细日志」复选框直接 `Log.setVerbose(state[4])` 并回写保存（切换需重启探针才生效）。
- `sim_devices_example.json` / `docs/USAGE.md` —— 公开文档给出 `verboseLog: false` 的配置示例。

## 3. 架构与输出链路

```
任意业务类
    → Log.d / Log.w / Log.e(msg, t) / Log.v(msg)
          ↓ out(msg)
       前置 "[模块包名] " 前缀（Consts.MODULE_PACKAGE）
          ↓ xposedAvailable() try 反射 Class.forName("de.robv.android.xposed.XposedBridge")
       ┌─ true  →  de.robv.android.xposed.XposedBridge.log(line)
       │                （LSPosed 会落到 modules_*.log）
       └─ false →  android.util.Log.i(TAG="MijiaSim", line)
                     （非 Android 环境 catch Throwable 丢弃）
```

设计要点（均有源码或注释支撑）：
- **单一入口 + tryReflect 壳**：`Log.out` 内部对 `XposedBridge.log` 和 `android.util.Log` 的每次调用都套上 `try/catch`。原因是「管理类进程里 `XposedBridge` 类根本不存在，否则 UI 一调就 `NoSuchClassDefFoundError`」。`xposedAvailable()` 使用 `volatile Boolean sXposedAvailable` 做带缓存的结果。
- **四级语义**：`d`=调试、`w`=警告、`e(msg|msg,Throwable)`=错误（异常分支自动拼接 `T:: message` 与最多 12 行堆栈）、`v`=详细（受 `sVerbose` 静默）。`e(String)` 是省略异常的简化重载。
- **详细日志开关**：仅 `Log.v` 受 `sVerbose` 过滤；其他级别始终输出。开关来源是 `settings.verboseLog` 配置项，经 `ConfigRepository` 加载期设置一次；也可通过全局开关页面热切换（但探针开关需要重启才生效——`GlobalSwitches` 有相应提示注释）。
- **热路径短路**：`CallLog.add()` 中先构建轻量 Entry，再 `if (Log.verboseEnabled()) { Log.v(...) }` 判断后才拼接 `[op] [did] [key] in=... out=... ms` 长串，避免关闭详细日志时在每轮注入热点上无谓分配 `StringBuilder`。同一模式被 `SceneTcaDataHook` 复用以避免 TCA 页渲染刷屏。

## 4. 约定与约束

- **所有日志必须通过 `core.Log` 发出**：grep 检索 `Log\.(d|w|e|v)` 覆盖 92 个源文件（749 处调用点），基本未见绕过该类的 `android.util.Log.*` 直接调用；仓库内仅见 `ui/VoiceRulesPage.java` 一处直接 `android.util.Log.w("VoiceRules", ...)` 用于口令生成异常的本地兜底。
- **结构化字段**：当前实现为纯文本拼接，格式为 `[模块包名] [W|E|V| ] 消息`，不带键值对或 JSON 结构；异常通过 ` :: 类型: 信息` 追加在消息中。`CallLog` 自身维护独立的结构化队列（Entry 含 ts/op/did/model/key/in/out/ms/note），并通过 `snapshotJson()` 导出 `JSONArray`，但它不被 `core.Log` 处理，只是按时间线缓冲最近的 200 条调用。
- 无独立 traceId/spanId 生成逻辑。
- **日志级别策略**：
  - 诊断性/排障路径优先用 `Log.d`；
  - 影响功能可见性的问题用 `Log.w`；
  - 失败/不可恢复错误用 `Log.e`，并要求附带 `Throwable`（`e(String, Throwable)` 会自动打印前 12 行堆栈）；
  - 高吞吐或可被重复触发的信息用 `Log.v`，避免在生产态刷屏，并通过 `Log.verboseEnabled()` 在拼串前先短路。
- **`verboseLog` 默认关闭**：`SimConfig.verboseLog = false`，`SIM_DEVICES` 默认值也是 `false`，默认行为只输出 `d/w/e`。
- **常量 TAG**：所有日志均使用 `static final String TAG = "MijiaSim"`，无前缀分类标签区分子系统（tag 差异完全由消息内容中的 `[模块包名]` 体现）。
- **线程安全**：`sVerbose`、`sXposedAvailable` 均为 `volatile`，用于保证跨线程可见性。