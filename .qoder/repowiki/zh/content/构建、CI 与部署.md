# 构建、CI 与部署

<cite>
**本文引用的文件 **
- [.github/workflows/build-apk.yml](file://.github/workflows/build-apk.yml)
- [build.gradle](file://build.gradle)
- [app/build.gradle](file://app/build.gradle)
- [app/version.properties](file://app/version.properties)
- [gradle.properties](file://gradle.properties)
- [settings.gradle](file://settings.gradle)
- [LogicSelfTest.java](file://app/src/test/java/com/mijia/devicesim/logic/LogicSelfTest.java)
</cite>

## 目录

1. [介绍](#介绍)
2. [构建体系总览](#构建体系总览)
3. [签名与安全策略](#签名与安全策略)
4. [版本自动进位：bumpVersion 任务](#版本自动进位-bumpversion-任务)
5. [逻辑自检 verifyLogic](#逻辑自检-verifylogic)
6. [制品命名、复制与上传约定](#制品命名复制与上传约定)
7. [GitHub Actions 门禁链](#github-actions-门禁链)
8. [上游同步补丁重打注意事项](#上游同步补丁重打注意事项)
9. [常见问题排查](#常见问题排查)
10. [结语](#结语)

## 介绍

本文说明小米米家设备模拟器从本地编译到云端产物产出的完整路径，重点覆盖以下内容：

- Gradle 构建配置、`release` 签名与空口令保护。
- `bumpVersion -Psuffix=<tag>` 如何自动生成 `versionName` 并把 `versionCode + 1` 写回 `version.properties`。
- `verifyLogic` 自检任务的离线运行方式及失败即阻塞 CI 的语义。
- `.github/workflows/build-apk.yml` 中“校验→测试→检查→出包”的编排顺序。
- 制品命名规则、`build/<variant>/` 复制位置以及 GitHub Artifacts 上传约定。
- 从上游仓库同步补丁时版本号与作用域重新选择、`versionCode` 进位的安装覆盖要求。

阅读顺序建议：先读“构建体系总览”建立全局印象，再根据需要进入签名、版本、CI 或故障排查章节。

## 构建体系总览

本项目使用 Android Gradle Plugin（AGP）8.2.0、Gradle 8.2，根工程仅声明 AGP 插件版本，应用模块位于 `:app`。依赖解析通过 `settings.gradle` 集中配置阿里云镜像与官方仓库；本地 JVM 参数在 `gradle.properties` 中统一设置为 `Xmx2g` 并开启 Gradle 缓存。

```mermaid
flowchart LR
    Root["根项目<br/>build.gradle"] --> AppModule[":app 应用模块<br/>app/build.gradle"]
    Settings["settings.gradle<br/>仓库镜像与包含模块"] --> AppModule
    Props["gradle.properties<br/>JVM 参数与缓存开关"] --> AppModule
    VersionProps["app/version.properties<br/>versionName / versionCode"] --> AppModule
    AppModule --> VerifyLogic["verifyLogic<br/>JavaExec 执行 LogicSelfTest"]
    AppModule --> AssembleDebug["assembleDebug"]
    AppModule --> AssembleRelease["assembleRelease"]
    AssembleDebug --> CopyDebug["复制到 build/debug"]
    AssembleRelease --> CopyRelease["复制到 build/release"]
    Workflows[".github/workflows/build-apk.yml<br/>CLI 触发步骤"] --> VerifyLogic
    Workflows --> AssembleDebug
```

**图表来源**

- [build.gradle:1-3](file://build.gradle#L1-L3)
- [settings.gradle:1-22](file://settings.gradle#L1-L22)
- [gradle.properties:1-4](file://gradle.properties#L1-L4)
- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [.github/workflows/build-apk.yml:1-87](file://.github/workflows/build-apk.yml#L1-L87)

关键行为可以拆成四条主线：

| 关注点 | 入口 | 作用 |
|---|---|---|
| 插件与聚合构建 | `build.gradle`、`settings.gradle` | 引入 AGP 8.2.0，将 `:app` 纳入多模块构建，统一管理仓库源。 |
| 应用编译配置 | `app/build.gradle` | `minSdk 28`、`targetSdk 34`、`applicationId`、`compileOptions Java 8`、`lint`、`release` 签名。 |
| 版本快照 | `app/version.properties` | 记录发版时的 `versionCode` 和 `versionName`，被构建脚本读取。 |
| 自定义任务 | `app/build.gradle` | `bumpVersion`、`compileLogicTest`、`verifyLogic`、`check` 依赖、输出复制。 |

**本节来源**

- [build.gradle:1-3](file://build.gradle#L1-L3)
- [settings.gradle:1-22](file://settings.gradle#L1-L22)
- [gradle.properties:1-4](file://gradle.properties#L1-L4)
- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [app/version.properties:1-3](file://app/version.properties#L1-L3)

## 签名与安全策略

### Release 签名输入

`release` 构建使用 `keystore/mijia-sim-release.p12`，密钥别名为 `mijia-sim`，算法为 RSA 4096。签名相关配置集中在 `signingConfigs.release`，其 `storeFile` 指向根工程的 `keystore` 目录；实际 keystore 不应出现在源码清单或仓库扫描中，应由权限受控的构建环境提供。

### 口令传递优先级

口令通过以下优先级获取：

| 优先级 | 来源 | 说明 |
|---|---|---|
| 1 | 环境变量 `MIJIA_SIM_KS_PASS` | 推荐用于 CI、脚本化发布。 |
| 2 | Gradle 属性 `-PksPass=...` | 适用于需要命令行显式传入的场景。 |
| 3 | 空字符串 | 若两者都不存在，则视为空口令。 |

这种“变量名入库、值不入库”的设计避免了把证书口令落盘到仓库。

### 空口令拦截机制

当 Gradle 构建图准备就绪后，构建系统会检测是否在执行 `assembleRelease`，同时口令为空；满足条件时会抛出 `GradleException`，消息明确提示应通过 `MIJIA_SIM_KS_PASS` 传入口令。这样做的好处是：**空口令不会继续产生 APK**。如果构建只停留在异常退出阶段，就不会出现无法区分“未签名壳 APK”和“有效 release APK”的风险。

```mermaid
flowchart TD
    Start(["执行 assembleRelease"]) --> ReadKsPass["读取 MIJIA_SIM_KS_PASS<br/>或 -PksPass"]
    ReadKsPass --> HasPass{"存在非空口令？"}
    HasPass -->|"是"| UseSigning["使用<br/>keystore/mijia-sim-release.p12<br/>RSA 4096、别名 mijia-sim"]
    HasPass -->|"否"| ThrowException["抛出 GradleException<br/>终止构建"]
    UseSigning --> SignApk["生成已签名 release APK"]
    ThrowException --> Abort["构建失败，不产出 APK"]
    SignApk --> CopyOutput["复制到 build/release"]
    Abort --> End([结束])
    CopyOutput --> End
```

**图表来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)

### 调试构建与 release 的关系

当前 `.github/workflows/build-apk.yml` 始终走 `assembleDebug`。因此日常 CI 主要依赖 `debug` 变体进行可用性验证；`release` 的 RSA 4096 签名属于发布级工件流程，需要在具备 `MIJIA_SIM_KS_PASS` 的环境中运行。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)

## 版本自动进位：bumpVersion 任务

### 设计动机

为避免手工修改 `build.gradle` 或 `version.properties` 后漏改 `versionCode`，导致新 APK 无法覆盖旧包，版本号集中放在 `app/version.properties`：

| 键 | 含义 | 典型值示例 |
|---|---|---|
| `versionCode` | Android 内部递增标识，决定安装覆盖关系 | `499` |
| `versionName` | 对外可读的版本名称，带编译时间与变更后缀 | `1.26.12101127-v510-release` |

`app/build.gradle` 启动时加载该文件：若 `versionCode` 缺失则使用默认值 `194`；`versionName` 缺失则按 `1.<年两位>.<月日时分>` 生成临时名称。

### bumpVersion 的工作方式

运行：

```text
gradle bumpVersion -Psuffix=authfix
```

其行为如下：

1. 读取当前 `versionCode`，加 1。
2. 取 `-Psuffix` 属性，默认为 `release`。
3. 以当前时间生成 `versionName`，格式形如 `1.<年两位>.<月日时分>-v<新versionCode>-<suffix>`。
4. 把两个字段写回 `app/version.properties`。
5. 控制台打印本次 `versionCode` 与 `versionName`。

这个任务应当作为发版前的固定动作，而不是每次常规编译都执行：正常 `assembleDebug` 只是读取 `version.properties` 中的现有值，并不会主动进位。

```mermaid
sequenceDiagram
    participant Dev as "开发者"
    participant Gradle as "Gradle"
    participant VersionProps as "app/version.properties"

    Dev->>Gradle: 调用 bumpVersion -Psuffix=authfix
    Gradle->>VersionProps: 读取 versionCode
    VersionProps-->>Gradle: 返回原版本号
    Gradle->>Gradle: versionCode + 1
    Gradle->>Gradle: 以当前时间计算 versionName
    Gradle->>Gradle: 拼接 "-v<新号>-<suffix>"
    Gradle->>VersionProps: 写入新的 versionCode 与 versionName
    Gradle-->>Dev: 打印 bumped 结果
```

**图表来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [app/version.properties:1-3](file://app/version.properties#L1-L3)

### versionName 的影响范围

`versionName` 不仅影响应用显示名称，也参与 Gradle 产物复制阶段的文件名：最终 APK 命名形式为

```text
米家设备模拟-<versionName>-<variant>.apk
```

因此，`versionName` 中包含清晰的版本号信息后，归档和分发时可直观识别具体构建。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [app/version.properties:1-3](file://app/version.properties#L1-L3)

## 逻辑自检 verifyLogic

### 为什么单独存在

语音归一化、同音词、中文数字处理等判定逻辑对运行时 Android 环境没有强制依赖，但一旦出错会在用户场景中被放大。因此项目提供一个最小化的自检入口，其核心设计是：

- 不使用 JUnit。
- 直接编译 `logic` 源码和 `LogicSelfTest` 单测。
- 用 `JavaExec` 跑 `com.mijia.devicesim.logic.LogicSelfTest.main`。
- 任何断言失败都以非零进程码退出。

### 任务构成

| 任务 | 类型 | 职责 |
|---|---|---|
| `compileLogicTest` | `JavaCompile` | 将 `logic` 包源码与测试类编译到独立目录。 |
| `verifyLogic` | `JavaExec` | 以编译结果为 classpath，运行 `LogicSelfTest`。 |
| `check` | 内置任务 | 天然依赖 `verifyLogic`。 |

`verifyLogic` 依赖 `compileLogicTest`，所以首次运行会自动完成编译；后续只要 source 未变化即可复用增量编译结果。

### 测试内容范围

`LogicSelfTest` 聚焦纯函数边界条件，例如：

- HA 回环立牌与撤牌的拦截与放行窗口。
- HA 未启用或不映射时的直通路径。
- HA 时间戳早于本地写入时的旧快照拦截。
- `HaTimestamp` 多种 ISO 时间格式的解析、毫秒精度与非法串处理。
- `DirtyKeyMerger` 并发写盘期间的脏键保留、提交移除、是否需要落盘判断、分槽拆分。
- `TcaSeq` 触发项与条件项号段不越界、区间分离、空型号与极小 hash 值边界。

失败时主方法打印通过数与失败数，并以非零退出码结束进程；这正是 CI 能够据此阻断流程的原因。

```mermaid
flowchart TD
    Start(["调用 gradle verifyLogic"]) --> Compile["compileLogicTest<br/>编译 logic 与 LogicSelfTest"]
    Compile --> Exec["JavaExec 运行 LogicSelfTest"]
    Exec --> Assertions{"所有断言通过？"}
    Assertions -->|"是"| Success["输出通过统计<br/>返回零退出码"]
    Assertions -->|"否"| Fail["输出失败用例<br/>System.exit(1)"]
    Success --> Check["check 任务继续执行"]
    Fail --> Block["Gradle 非零退出<br/>阻止后续流程"]
```

**图表来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [LogicSelfTest.java:1-122](file://app/src/test/java/com/mijia/devicesim/logic/LogicSelfTest.java#L1-L122)

### 离线运行的意义

由于不使用 JUnit，`verifyLogic` 不向 `testImplementation` 注入测试框架依赖。这样即使本机或 CI 无法拉取 Gradle 依赖缓存，也可以复现同样的判定逻辑回归测试。不过，它并不替代完整的 `testDebugUnitTest`：后者仍使用 JUnit 覆盖更多 bridge、fan、voice、order 等分支。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [LogicSelfTest.java:1-122](file://app/src/test/java/com/mijia/devicesim/logic/LogicSelfTest.java#L1-L122)

## 制品命名、复制与上传约定

### 原生输出位置

AGP 默认会把 debug APK 输出到：

```text
app/build/outputs/apk/debug/
```

### 自动复制到 build/<variant>/

项目在应用变体回调中注册了后置操作：每个 variant 打包完成后，会把 `output.outputFile` 复制到

```text
build/<variant>
```

并按以下规则重命名：

```text
米家设备模拟-<versionName>-<variant>.apk
```

这对使用者非常友好——无需再进入 Gradle intermediates 或 outputs 子目录寻找产物。

### CI 中的查找与上传

`.github/workflows/build-apk.yml` 中：

1. 打印所有找到的 `*.apk`，便于流水线日志定位。
2. 上传名为 `mijia-sim-apk` 的 Artifacts，同时收集两种可能路径：
   - `build/debug/*.apk`
   - `app/build/outputs/apk/debug/*.apk`
3. 设置 `if-no-files-found: error`，即找不到 APK 时让流程失败。
4. 产物保留 30 天。
5. lint 报告与单元测试报告分别保留 7 天，即使其他步骤失败也会上传。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [.github/workflows/build-apk.yml:1-87](file://.github/workflows/build-apk.yml#L1-L87)

## GitHub Actions 门禁链

### 触发时机

工作流名为 `Build Debug APK`，在以下情况触发：

| 事件 | 触发条件 |
|---|---|
| Push | 推送到 `main` 分支。 |
| Pull Request | 任意 PR 创建或更新。 |
| Workflow Dispatch | 手动触发。 |

### 执行环境

| 步骤 | 说明 |
|---|---|
| Checkout | 使用 `actions/checkout@v4` 拉取代码。 |
| JDK | Temurin 发行版、Java 17。 |
| SDK | 在 ubuntu-latest 上使用预装 `sdkmanager` 安装 `platform-tools`、`android-34`、`build-tools;34.0.0`，并自动接受许可证。 |
| Gradle | `gradle/actions/setup-gradle@v4`，Gradle 8.2。 |

工作流注释特别指出：直接使用自带 `sdkmanager` 而不额外引入 Android setup action，可降低因 Node 版本升级导致的环境不稳定风险。

### 门禁顺序

流水线按严格顺序执行，任何一个步骤失败都会中断后续步骤：

| 序号 | 名称 | 命令 | 失败后果 |
|---|---|---|---|
| 1 | Verify logic self-test | `gradle verifyLogic --no-daemon --stacktrace` | 立刻中止，防止带回归逻辑的 APK 进入制品区。 |
| 2 | Unit tests | `gradle :app:testDebugUnitTest --no-daemon --stacktrace` | 单测失败则停止构建。 |
| 3 | Lint | `gradle :app:lintDebug --no-daemon --stacktrace` | `error` 级别 lint 问题会让构建失败。 |
| 4 | Upload lint report | 上传 `lint-results-debug.html` | 即使失败也收集报告。 |
| 5 | Build debug APK | `gradle assembleDebug --no-daemon --stacktrace` | 编译失败则无制品。 |
| 6 | Upload unit test report | 上传 `testDebugUnitTest` 报告 | 兜底上传报告。 |
| 7 | Locate APK | 列出所有 APK 文件 | 便于人工排查。 |
| 8 | Upload APK | 上传 `mijia-sim-apk` Artifacts | 若无 APK 直接报错。 |

```mermaid
flowchart LR
    Push["push main / PR / 手动触发"] --> Checkout["Checkout"]
    Checkout --> SetupJdk["JDK 17"]
    SetupJdk --> InstallSdk["安装 platform-34、build-tools-34"]
    InstallSdk --> SetupGradle["Gradle 8.2"]
    SetupGradle --> VerifyLogic["verifyLogic"]
    VerifyLogic -->|"失败"| Block["停止流水线"]
    VerifyLogic --> UnitTest[":app:testDebugUnitTest"]
    UnitTest -->|"失败"| Block
    UnitTest --> Lint[":app:lintDebug"]
    Lint -->|"错误级别问题"| Block
    Lint --> Assemble["assembleDebug"]
    Assemble -->|"失败"| Block
    Assemble --> UploadArtifacts["上传 lint、单元测试与 APK"]
```

**图表来源**

- [.github/workflows/build-apk.yml:1-87](file://.github/workflows/build-apk.yml#L1-L87)

### 为什么 verifyLogic 最先执行

工作流注释明确指出：`verifyLogic` 在出包前执行，且失败立即中止，可以避免把带回归问题的 APK 挂载到 Artifacts 上。这是整个门禁链的第一个业务质量门；随后才是 JUnit 单测、lint 检查和真正的 APK 打包。

**本节来源**

- [.github/workflows/build-apk.yml:1-87](file://.github/workflows/build-apk.yml#L1-L87)

## 上游同步补丁重打注意事项

当本分支是基于上游分支维护，并需要把本地改动重新应用到上游新版本时，不能简单合并。因为应用包名变更涉及安装标识和作用域状态，必须谨慎处理。

### 版本号与作用域需重新选

应用包名改为 `com.mijia.devicesim` 后，Android 会将旧包名和新包名视为不同应用。因此：

| 维度 | 注意事项 |
|---|---|
| 包名 | 应用卸载与 LSPosed/Xposed 中的作用域都需要按新包名重新选择。 |
| `applicationId` | 已随包名一起更新，不能回退。 |
| `minSdk` | Xposed/LSPosed 要求至少 API 28，否则稳定 hook 语义不保证。 |
| 作用域 | 重装后要在宿主侧重新选中 `com.mijia.devicesim`。 |

### `versionCode` 必须进位

如果新的 `versionCode` 不大于设备上已有的 `versionCode`，Android 不会允许覆盖安装，安装命令会失败或返回替换失败。因此向上游同步或发布前必须：

1. 在目标分支执行一次 `bumpVersion`。
2. 确认 `app/version.properties` 中 `versionCode` 已自动加 1。
3. 根据变更主题设置合适的 `-Psuffix`。
4. 再次执行构建，使 `versionName` 与 `versionCode` 一致地写入新产物。
5. 如果设备上是较旧的 APK，应先卸载或以新包名形式安装，避免残留状态污染。

### 补丁重打建议流程

```mermaid
flowchart LR
    Base["上游主干版本"] --> ApplyPatch["应用本地功能补丁"]
    ApplyPatch --> Bump["gradle bumpVersion<br/>-Psuffix=feature"]
    Bump --> CheckVersion["检查 version.properties<br/>versionCode 与 versionName"]
    CheckVersion --> LocalVerify["本地 verifyLogic 与单测"]
    LocalVerify --> CreatePR["提交 pull request 或推送"]
    CreatePR --> CIGate["GitHub Actions 门禁"]
    CIGate -->|"全部通过"| Artifact["下载制品验证"]
```

**图表来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [app/version.properties:1-3](file://app/version.properties#L1-L3)
- [.github/workflows/build-apk.yml:1-87](file://.github/workflows/build-apk.yml#L1-L87)

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [app/version.properties:1-3](file://app/version.properties#L1-L3)
- [.github/workflows/build-apk.yml:1-87](file://.github/workflows/build-apk.yml#L1-L87)

## 常见问题排查

### 执行 assembleRelease 报口令缺失

现象：Gradle 直接抛出包含 `release 签名口令缺失` 的 `GradleException`，不产生 release APK。

原因：未传入 `MIJIA_SIM_KS_PASS`，也没有 `-PksPass=` 参数。

处理方法：

- 在 CI 的 `build-release` 环境中配置 `MIJIA_SIM_KS_PASS`。
- 或在本地通过 `gradle assembleRelease -PksPass=真实口令` 显式传入。
- 不要尝试把口令放入仓库文件。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)

### CI 中找不到 Apk

现象：`Upload APK` 步骤报错，原因是 `if-no-files-found: error`。

常见原因：

| 原因 | 排查方向 |
|---|---|
| `verifyLogic` 失败 | 查看第一步日志中的堆栈与断言输出。 |
| `testDebugUnitTest` 失败 | 查看单元测试报告 artifact。 |
| `lintDebug` 存在 error | 查看 `lint-report` artifact。 |
| `assembleDebug` 失败 | 查看 Gradle 尾部堆栈。 |
| Gradle/SDK 版本不一致 | 检查工作流中 JDK 17、Gradle 8.2、Android 34 与构建工具 34.0.0 组合。 |

**本节来源**

- [.github/workflows/build-apk.yml:1-87](file://.github/workflows/build-apk.yml#L1-L87)

### 本地 build/ 目录下缺少 APK

项目会在 `assemble` 成功后把 APK 复制到 `build/debug` 或 `build/release`，并以 `米家设备模拟-<versionName>-<variant>.apk` 命名。如果该目录不存在，通常意味着构建提前失败，应从最早失败的步骤开始查看日志。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)

### 新 APK 无法覆盖旧版

Android 不允许用较小或相同的 `versionCode` 覆盖安装已有包。请：

1. 执行 `gradle bumpVersion` 或手动将 `app/version.properties` 的 `versionCode` 调大。
2. 重新构建 `assembleDebug` 或 `assembleRelease`。
3. 若怀疑包名或作用域状态异常，可先卸载旧包并按新包名重新安装。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [app/version.properties:1-3](file://app/version.properties#L1-L3)

### 离线环境运行 verifyLogic 失败

`verifyLogic` 依赖 `compileLogicTest`，后者会编译 `logic` 与 `LogicSelfTest`。若在干净环境中首次运行失败，优先检查：

- Java 8 兼容输出目录是否可写。
- `app/src/main/java/com/mijia/devicesim/logic` 下的依赖类能否在当前环境下编译。
- 日志中 `System.exit(1)` 前的断言输出，确认具体失败用例。

**本节来源**

- [app/build.gradle:1-143](file://app/build.gradle#L1-L143)
- [LogicSelfTest.java:1-122](file://app/src/test/java/com/mijia/devicesim/logic/LogicSelfTest.java#L1-L122)

## 结语

本项目的构建链条以“先校验、再测试、后出包”为核心原则：`verifyLogic` 用纯 Java 实现最小但关键的判定回归测试；CI 在其后依次运行 JUnit 单测与 lint；最后才生成 debug APK 并上传 Artifacts。发布时通过 `bumpVersion` 完成 `versionCode` 自动进位，配合 `MIJIA_SIM_KS_PASS` 与 `keystore/mijia-sim-release.p12` 产出正式签名产物。

维护和向上游同步改动时，最重要的是记住两条硬性约束：一是包名变更后必须重新选择 LSPosed/Xposed 作用域，二是 `versionCode` 必须进位，否则新构建无法覆盖旧安装。