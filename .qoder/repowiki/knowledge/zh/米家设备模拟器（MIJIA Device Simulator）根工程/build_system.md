## 1. 使用的构建系统

根工程采用 **Android Gradle Plugin (AGP) 8.2.0**，由根 `build.gradle` 通过 `plugins { id 'com.android.application' version '8.2.0' apply false }` 集中声明；`app/build.gradle` 仅引入 `com.android.application` 插件本身。仓库源与依赖解析集中在 `settings.gradle`：
- `pluginManagement.repositories` 使用阿里云镜像（`maven.aliyun.com/repository/gradle-plugin`、`google`、`public`）作为优先回源，再回退到官方 `google()` / `mavenCentral()` / `gradlePluginPortal()`。
- `dependencyResolutionManagement` 启用 `RepositoriesMode.FAIL_ON_PROJECT_REPOS`，禁止各子模块自行声明仓库，所有 Maven 坐标统一走 `maven.aliyun.com/repository/google`、`maven.aliyun.com/repository/public`、`google()`、`mavenCentral()`。

JVM 参数在 `gradle.properties` 中固定为 `-Xmx2g -Dfile.encoding=UTF-8 -Duser.language=en -Duser.country=US`，并开启 `android.useAndroidX=true`、`android.nonTransitiveRClass=true`、`org.gradle.caching=true`。`app/build.gradle` 指定 `JavaVersion.VERSION_1_8` 的 source/target compatibility、`compileSdk 34`、`minSdk 28`、`targetSdk 34`，以及 `viewBinding` / `buildConfig`。

## 2. 关键文件

| 文件 | 职责 |
|---|---|
| `build.gradle` | 只声明 AGP 8.2.0 版本，不承载业务配置 |
| `settings.gradle` | 仓库源集中管理、`rootProject.name = "MijiaDeviceSimulate"`、`include ':app'` |
| `gradle.properties` | JVM/缓存/AndroidX 参数 |
| `app/build.gradle` | SDK、签名、buildTypes、依赖、`bumpVersion` 任务、逻辑自检任务、APK 重命名输出 |
| `app/version.properties` | 唯一版本来源（`versionName=1.26.12092316-v509-release` / `versionCode=509`） |
| `.github/workflows/build-apk.yml` | CI：逻辑自检 → 单测 → lint → 打包 → 上传 artifacts |

## 3. 构建架构与约定

### 版本号策略
- `version.properties` 是单一真相源，`app/build.gradle` 读取 `versionCode` / `versionName`。
- `versionName` 默认形如 `1.<yy>.<MMddHHmm>`（编译时刻生成），release 由 `bumpVersion` 任务（`gradle bumpVersion -Psuffix=authfix`）自动 `versionCode` +1 并写回 `versionName` 为 `1.yy.MMddHHmm-vN-suffix`。
- 命名规则与 BYD 工程对齐；`versionCode` 每次发版自动 +1，旧 APK 无法覆盖新版本时即报错。

### 签名与产物路径
- Release 签名的 `storePassword` / `keyPassword` 仅从环境变量 `MIJIA_SIM_KS_PASS` 读取，降级到 `-PksPass`，**绝对禁止把口令放进仓库任何文件**。
- 若 `assembleRelease` 被调用且 `ksPass` 为空，通过 `gradle.taskGraph.whenReady` 抛 `GradleException("release 签名口令缺失：请用环境变量 MIJIA_SIM_KS_PASS 传入（口令不入库)")`。
- 打出的 APK 会被重命名为 `米家设备模拟-{versionName}-{variant}.apk`，拷贝到 `build/<variant>/`，避免去 intermediates 翻找。

### Xposed/LSPosed 依赖隔离
- 通过 `compileOnly fileTree(dir: 'libs', include: ['*.jar'])` 引用本地 jar，**不打包进 apk**（运行时由 LSPosed 框架提供）。

### 纯逻辑自检任务链
项目注册了两个自定义 Gradle 任务：
1. `compileLogicTest` — 用 `JavaCompile` 直接编译 `src/main/java/com/mijia/devicesim/logic` 与对应测试类，classpath 空，因此完全脱离 Android/JUnit，可在离线环境运行。
2. `verifyLogic` — `JavaExec`，`mainClass = 'com.mijia.devicesim.logic.LogicSelfTest'`。
3. `tasks.named('check') { dependsOn verifyLogic }`，使 `gradle check` 必然包含逻辑自检；CI 额外显式调用 `gradle verifyLogic`。

## 4. 约束与规则（含验证来源）

1. **版本号只能在 `version.properties` 维护。** `app/build.gradle` 注释说明“改 build.gradle 会导致新 APK 装不上/覆盖不了旧版”。当前版本为 `v509-release`（code 509）。
2. **Release 签名口令不得入仓。** 代码里没有任何明文密码，全部走环境变量；`gradle.taskGraph.whenReady` 在构建期强制校验，否则抛异常终止。
3. **仓库内只允许一个 Maven 仓库清单。** `settings.gradle` 的 `RepositoriesMode.FAIL_ON_PROJECT_REPOS` 会使子模块声明自己的 `repositories {}` 时直接失败。
4. **Release 构建前必须先通过逻辑自检。** `.github/workflows/build-apk.yml` 在 `assembleDebug` 之前执行 `gradle verifyLogic --no-daemon --stacktrace`，失败即中止流水线。
5. **Lint error 导致 CI 失败。** 步骤 `gradle :app:lintDebug --no-daemon --stacktrace`；源码中的误报需保留 `@SuppressLint` 并附理由（见 workflow 注释）。注意 `app/build.gradle` 中 `lint { abortOnError false; checkReleaseBuilds false }`，因此仅在 CI 中通过 gradle task 级别检查 lint。
6. **单测与 UI 解耦：** 语音归一化、同音字、中文数字等纯函数回归由 JUnit（`junit:junit:4.13.2` + `org.json:json:20231013`）在 JVM 侧断言，workflow 中通过 `:app:testDebugUnitTest` 独立执行。
7. **CI 环境：** 基于 `ubuntu-latest` + Temurin JDK 17，直接使用 GitHub Actions 自带的 sdkmanager 安装 `platforms;android-34`、`build-tools;34.0.0`，不引入第三方 `setup-android` action（避免因 Node 版本升级而中断）。Gradle 指定 8.2（`gradle/actions/setup-gradle@v4` with `gradle-version: '8.2'`）。
8. **触发条件：** push `main`、任意 `pull_request` 或 `workflow_dispatch` 均触发完整构建；Artifacts 暴露 `mijia-sim-apk`（debug APK，保留 30 天）、`lint-report`（保留 7 天）、`unit-test-report`（保留 7 天）。

## 5. 工具脚本

`tools/gen_catalog.mjs`、`tools/gen_names.mjs` 位于 `tools/` 目录，属于构建辅助脚本（用 Node.js 生成 catalog/names 数据）；它们不是标准 gradle task，需在构建前先手工/CI 执行。

## 6. 对 Core 模块热路径的构建期影响

v480 起 `core/ReflectFields.java` 以按 Class 分桶的 `ConcurrentMap` 缓存 Field 与「确定不存在」的否定结果，对外暴露 `find/get/set/isMissing`，并在 `hook/HookUtil.java` 中作为唯一入口用于 did/model/name/homeId 等字段的逐层探测——这改变了 core 包的反射调用路径，但**不改变构建方式**（仍由 `settings.gradle` 中的全局仓库解析）。当前 `version.properties` 已推进至 v509，对应 `versionName=1.26.12092316-v509-release`，`versionCode=509`。