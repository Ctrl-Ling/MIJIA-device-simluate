# 编译、签名、版本、GitHub 同步与上游 PR

## 编译环境（本机固定事实）

- **必须用 JDK17**：系统默认 Java 9 不兼容 AGP 8.2（报需 Java 11+）。显式设置 `JAVA_HOME=<workspace>/android-build/jdk17`。
- **Gradle 位置**：仓库根**没有 gradlew**，用 `android-build/gradle-8.2/bin/gradle`。
- **工作目录**：`android-build/src`（不是 android-build）。
- **离线编译**：`--offline` 避免网络拉依赖。

```bash
cd "<workspace>/android-build/src"
JAVA_HOME="<workspace>/android-build/jdk17" \
  ../gradle-8.2/bin/gradle assembleRelease --offline --no-daemon
```

- `assembleDebug` 也可，但交付统一用 `assembleRelease` + 固定签名。
- 编译约 17~27s。校验产物：`aapt dump badging <apk>` 看 versionCode/versionName；跨版本核对 DEX 里 `com.mijia.devicesim` 类数量，确认没丢类。

## 签名（覆盖安装的命门，v412+ 已换密钥体系）

- **release 口令只走环境变量**：`export MIJIA_SIM_KS_PASS='<用户保管的口令>'`，口令**绝不写入代码库任何文件**（gradle/properties/java/xml/md 一律不出现明文）。用户级环境变量已持久化，但脚本里仍显式 export 更稳。
- **keystore**：仓库内 `keystore/mijia-sim-release.p12`（RSA 4096，alias `mijia-sim`），不要移出仓库（移出会破坏编译）。
- **证书 SHA-256 `30de2d8612a847920d76c373fdd3a52fd418c17ce00a297a5ed5e765579c37d6`**。旧的 Android debug 证书 `db83f8da…a828ef` 已废弃，二者不同 → 覆盖安装新模块前须先卸载旧模块，否则报"签名不一致"。
- 每次打包用 apksigner 复核：`apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk`；apksigner 在 `android-build/` 下的 build-tools 里，不在 jdk17/bin。

```bash
cd "<workspace>/android-build/src"
export JAVA_HOME="<workspace>/android-build/jdk17"
export MIJIA_SIM_KS_PASS='<口令>'
../gradle-8.2/bin/gradle :app:assembleRelease --offline
# 验证证书
<android-build>/.../apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
# 发布前扫描口令明文：grep -rln '<口令>' app/ --exclude-dir=build
```

- **别走回头路**：不要因为"覆盖装不上"就改回 debug keystore 或把口令写进 build.gradle。证书已换是既定事实，让用户卸载旧模块即可。

## 版本进位

- 日常小版本：`bumpVersion -Psuffix=xxx` 自动进位 versionCode + 写 versionName。
- 语义化大版本（如 2.0.0 / versionCode 300）：脚本做不到，手改 `app/version.properties`。
- 上游同步后版本号命名回退到 `1.26.x` 风格（不是 2.0.0），但 versionCode 递增即可覆盖安装。
- 上游 changelog 可能不写我方版本——用交付说明文档补变更记录。

## 备份与目录卫生

- 改文件前备份 `*.bak-<日期>-vNNN`，放 `java/.../backups/` 或 `backups/`，**不要放 res/values、res/menu 等资源目录**（AAPT2 报 file name must end with .xml）。
- 散落 .bak 定期归档到 `backups/scattered/`。
- 排除不入库：local.properties、backups/、build/、keystore。

## 改 Hook 后必须完整重启

修改 custom_components 类比不适用于此——这里是米家进程缓存的 Java 类，**改完模块代码必须重启米家/小爱进程**才生效；reload 不行。模块内"重启小爱和米家"菜单就是强制停进程，下次打开重新加载。

## GitHub 同步（用户偏好：默认本地交付，除非当次明确要求）

**默认只编译 APK + 写说明到 `apk-release/`，不推送。** 用户明确说"同步/提交/推"才推。

fork `shinnaluo/MIJIA-device-simluate`，上游 `Ctrl-Ling/MIJIA-device-simluate`。两个关键分支：`main` 与 `pr/upstream-main`（上游 PR #6 的 head）。

### 凭证

本机 `gh` CLI 不可用。git 用 credential manager 缓存凭证（fork 推送免密）；API 调用用 `git credential fill`（user=shinnaluo）拿 token。

### git push 网络不稳（常见，务必用严格重试）

`github.com` 的 git 通道经本地代理经常 502（`CONNECT tunnel failed`）/ schannel 握手失败，但 `api.github.com` 稳定。经验：
- 用**严格退出码**判断重试，不要用 `cmd | tail`（tail 会吞掉失败退出码，误报"成功"）；
- `git -c http.lowSpeedLimit=0 -c http.lowSpeedTime=120 push origin main:main >/tmp/log 2>&1`，循环 40 次通常第 1~15 次内能通；
- codeload tarball 此网络必超时，别用；fetch 失败时可直接用 API 查远端 SHA 确认基线（远端没前进就直接 push，省去 fetch）；
- 推送后用 API 复核远端 SHA 与本地一致：`GET /repos/{owner}/{repo}/branches/main`。

### 换行符：编译源码 LF、fork 仓库 CRLF

`android-build/src` 是 LF，fork 仓库是 CRLF。同步改动文件到 fork 前先转 CRLF，否则整文件 diff 噪音。用 `diff --strip-trailing-cr` 确认差异只含目标改动、无噪声后再 commit。

### 同步方法（工作区有脚本）

- `mijia-sim-ha-bridge/sync_upstream.py --push`：推 fork 的 `pr/upstream-main`、更新上游 PR。
- `fetch_v329.py`：从上游拉源码到本地（Git Data API 逐 blob + 断点续传）。
- 拉取时 **codeload tarball 在此网络必超时**，别用。

### Data API 推送流程（绕开 partial clone blob 超时）

1. blob → base_tree = 上游 main.tree → commit parents = 上游 main.sha → PATCH ref。
2. 基线用上游 main 最新 tree，parent 设成上游 main commit → PR ahead-only、clean。
3. **关键**：只提交与 main 有差异的文件；上游最近改过的文件（用 SHA 比对识别）必须保留上游版，否则回退上游修复。曾有我方 3 个门锁 stub 是旧版、覆盖掉上游 v332/v339 修复，推送后要校验 stub SHA 一致。
4. 大量 blob（如 50 个）逐个上传会超时，用断点续传脚本（进度落盘 + 复用已传 + 重试）。

### 向上游提 PR（用户明确要求时才做）

- 用 GitHub API 开：`POST /repos/Ctrl-Ling/MIJIA-device-simluate/pulls`，body 带 `head=shinnaluo:main`、`base=main`、title、body。
- 先用 compare API 看范围：`GET /repos/Ctrl-Ling/MIJIA-device-simluate/compare/main...shinnaluo:MIJIA-device-simluate:main`，确认 `status=ahead`、无 `behind`（有 behind 需先处理分叉）。
- 已合并历史：PR #9（v390）、issue #1 门锁 / #2 扫地机 / #11 音箱放弃。
- PR 正文按版本列提交点，说明交付内容（APK 本地交付、fork 已领先上游 N 提交）。

### PR dirty 的判断与修复

PR dirty 的根因几乎都是上游 main 前进了。重建 commit、parent 设成上游最新 main 即变 clean，但务必保留上游新改的文件。

### 工作区里旧目录

`mijia-sim-ha-bridge/repo2` 是废弃的 sparse checkout（状态乱、HEAD 旧），真相源是 `android-build/src`。
