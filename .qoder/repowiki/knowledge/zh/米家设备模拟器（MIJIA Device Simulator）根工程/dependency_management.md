## 概述

工程是单模块（`:app`）Android Gradle 项目，统一通过 **Gradle 8.x + Android Gradle Plugin 8.2.0** 管理依赖。依赖声明集中在 `app/build.gradle`，中央仓库与插件仓库在根目录集中配置，采用阿里云 Maven 镜像加速。

## 关键文件

- `settings.gradle`：声明 `pluginManagement.repositories` 与 `dependencyResolutionManagement.repositories` 两个统一仓库源，并设置 `RepositoriesMode.FAIL_ON_PROJECT_REPOS` 禁止子模块各自配置仓库（即**所有依赖必须在根工程统一声明**）。
- `build.gradle`：仅声明 `com.android.application` 插件版本 `8.2.0`，无其它仓库/依赖配置。
- `app/build.gradle`：唯一依赖声明位置，包含 Android 库、测试库及 `compileOnly fileTree('libs', ['*.jar'])`；同时内置 `bumpVersion`、`compileLogicTest`、`verifyLogic`、APK 命名等构建脚本。
- `gradle.properties`：统一 JVM 参数、AndroidX、非传递 RClass 与构建缓存开关。
- `app/version.properties`：`versionCode`/`versionName` 双值，由自定义 `bumpVersion` 任务自动写回。
- `keystore/mijia-sim-release.p12`：release 签名私钥，口令不入库。
- `.github/workflows/build-apk.yml` / `.gitignore`：CI 签名与忽略规则（见约束部分）。

## 架构与约定

### 仓库源优先级

根级两级仓库配置均按「先国内镜像，后官方」顺序排列：
- `pluginManagement.repositories`：`aliyun/gradle-plugin` → `aliyun/google` → `aliyun/public` → `google()` → `mavenCentral()` → `gradlePluginPortal()`
- `dependencyResolutionManagement.repositories`：`aliyun/google` → `aliyun/public` → `google()` → `mavenCentral()`

### 依赖分类

| 分组 | 声明方式 | 示例 | 说明 |
|---|---|---|---|
| 编译期 API（运行时不打包） | `compileOnly fileTree(dir: 'libs', include: ['*.jar'])` | LSPosed/Xposed 桩 | `app/libs/*.jar` 由设备系统提供，**严禁打进 APK** |
| 应用运行期实现 | `implementation` | `androidx.appcompat:appcompat:1.6.1`、`androidx.recyclerview:recyclerview:1.1.0` | 随 APK 发布 |
| JVM 单元测试 | `testImplementation` | `junit:junit:4.13.2`、`org.json:json:20231013` | 仅在纯 JVM 下运行，注释明确说明需要 `org.json` 是为了绕过 Android 端 `org.json` 空壳 |

### 版本来源分离

- **第三方库版本**：硬编码在 `app/build.gradle` 的 `dependencies{}` 块内（如 `1.6.1`、`1.1.0`、`4.13.2`、`20231013`），未引入 Gradle version catalog。
- **应用版本号**：`versionCode`/`versionName` 集中在 `app/version.properties`；`app/build.gradle` 通过 `Properties.load` 读取。发版统一使用 `gradle bumpVersion -Psuffix=...` 任务递增 `versionCode` 并以时间戳生成 `versionName`（形如 `1.<年两位>.<月日时分>-v<code>-<suffix>`），不再手工编辑 `build.gradle`。

### 二进制本地库

LSPosed/Xposed API 以 JAR 形式放置在 `app/libs/*.jar`，通过 `compileOnly fileTree(...)` 导入，**不参与打包**。

### 离线自检机制

`verifyLogic` / `compileLogicTest` 两个 task 直接对 `logic` 包执行 `JavaCompile` + `JavaExec`，classpath 为空（`files()`），刻意**不依赖任何外部包**，目的是支持本机与 CI 离线场景下的逻辑自测失败时零退出码控制。

## 约定与约束

1. **禁止子模块自建仓库**：`settings.gradle` 中 `RepositoriesMode.FAIL_ON_PROJECT_REPOS` 会在子模块声明独立仓库时抛出异常，因此所有 Maven 依赖必须经由根工程 `dependencyResolutionManagement` 的镜像链获取。
2. **release 构建必须传入签名口令**：`gradle.taskGraph.whenReady` 在检测到 `assembleRelease` 任务且 `MIJIA_SIM_KS_PASS` 环境变量为空时抛出 `GradleException("release 签名口令缺失...")`，防止产出无法签名的空壳包。口令也要求**不得出现在仓库任何文件中**。
3. **LSPosed API 只能 compileOnly**：代码注释明确要求“Xposed/LSPased API 只在编译期存在，运行时由框架提供 —— 绝对不能打进 apk”，对应 `compileOnly fileTree(dir: 'libs', include: ['*.jar'])` 而非 `implementation`。
4. **minSdk 下限为 28**：注释说明“LSPosed 要求 >= 28 才有稳定的 API hook 语义”。
5. **测试与构建脚本的 Java 等级**：`compileOptions.sourceCompatibility/targetCompatibility = JavaVersion.VERSION_1_8`，`compileLogicTest.options.release = 8`，保证纯逻辑测试可在无 Android SDK 环境中编译。
6. **`org.json` 仅用于 JVM 测试**：注释解释原因是“Android 的 org.json 在 JVM 里是空壳”，因此测试需要独立的 Jackson-free JSON 解析实现。
7. **构建产物命名规范化**：通过 `android.applicationVariants.all` 把各 variant 的 APK 复制到 `<root>/build/<name>/` 并统一重命名为 `米家设备模拟-<versionName>-<name>.apk`。
8. **仓库凭据与密钥不落仓**：`.gitignore` 与文档约定使得签名口令、私有 keystore 均由环境变量注入；`.github/workflows/build-apk.yml` 负责在 GitHub Actions 中注入这些凭证。
9. **CI 构建环境**：`GitHub Actions` 使用 `ubuntu-latest` + `setup-java@v5`(temurin, java-version `'17'`) + `gradle/actions/setup-gradle@v4`(gradle-version `'8.2'`)，自行安装 `platforms;android-34`、`build-tools;34.0.0`，不依赖第三方 setup-android action。构建顺序为 `verifyLogic → :app:testDebugUnitTest → :app:lintDebug → assembleDebug`，lint 错误会使构建失败（已用 `@SuppressLint` 清理存量误报）。