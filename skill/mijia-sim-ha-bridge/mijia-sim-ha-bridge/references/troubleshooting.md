# 排错速查表（按现象查）

## 最高频：先分清路线

"晾衣机上升"走本地转发、"打开除醛仪"走 HA。**本地那条正常不代表 HA 那条正常。** 排查第一步永远是判断用户操作的是哪条路线，看实时调试流水里的 op 类型（GET/SET/ACTION/HA/VOICE/EVENT）。

## HA 桥接类

| 现象 | 根因 / 处理 |
|---|---|
| 面板点开关 HA 没变 | 流水有没有 HA 行？没有=该设备走了转发（互斥）或子进程没注入；有但 HTTP 400=服务路径/参数名错；401=令牌错 |
| HA 改了面板不刷新 | 轮询是否启用、间隔是否过大；HA→米家走 `applyRemote()` 只改状态机不回调 HA |
| 测试连接"连不上" | 手机能否打开该地址？`100.74.x.x` 是 Tailscale 地址，确认手机已连 |
| HTTP 400 服务路径 | 点号写法错：必须 `light.turn_on` → `/api/services/light/turn_on`，见 ha-bridge-mapping.md |
| 语音命中但小爱答"我还在学习中" | VOICE 流水 out：401=令牌错；200 仍无反应=HA 侧实体问题 |
| 同一 miji 枚举分发到多实体不同步 | 用 `caseMap`（按值分发互斥实体）+ `numOffset`（档位偏移），两个方向都接 |

## 转发（夺舍）类

| 现象 | 根因 / 处理 |
|---|---|
| 点假设备真设备没反应 | 流水有没有 `forward-bridge`？没有=没下发，查 `forwardDid` 是否填对、是否 9 开头假 did；有=已下发，去真设备看动作 |
| 真设备有动作但动作错了 | `forwardMap` 编号没对上，开实时调试看真设备可调用属性/动作编号 |
| 绑定真设备列表选不到某台 | 见下方"真设备清单"类 |
| 转发开启后 HA 不再联动 | 正常，转发与 HA 互斥；清空 forwardDid 恢复 |

## 真设备清单 / 家庭 / 共享类

| 现象 | 根因 / 处理 |
|---|---|
| 换家庭后绑定真设备"失联" | v343+ 跨家庭累积、v349+ 自动抓全归属；v351 已绑定目标作种子；仍缺就打开一次对应家庭米家首页 |
| 绑定时没先选家庭 / 列表没产品图 | v344+ 以 homes.json 为准先选家庭，列表带设备库产品图 |
| 选完家庭直接退回主界面 | v345+ 修（两个 dialog 时序冲突，改 Handler.post + try-catch）；列表空先切一遍该家庭首页 |
| 列表里有手机/平板/手环 | v346+ 过滤 mphone/miwear 等个人设备 |
| 列表只显示昵称没型号/图标 | v347+ 修根因（"不转发"哨兵行 model 为 null 触发 NPE）；字段默认值必须给空串 |
| 共享设备出现在所有家庭 | 单列「共享设备」分组，不混入普通家庭 |
| 普通开关/音箱被误列共享 | v350+ `.sN` 回退主 did；v352+ 加"全家庭扫描完成"闸门，采全前查不到归属就留空归"全部家庭" |
| 射频控制器/晾衣架/门锁选不到 | v349 补采全屋频次 tab；v350 放宽 bean 识别 + 磁盘恢复；v352 种子改读内存配置；低频设备用种子保底 |
| 重启后清单没更新 | v351+ 重启后自动重采（写标记 → 米家拉起读标记 → 重扫）；v352 修 install 顺序导致的请求丢失 |
| 更新后全部设备归入共享、需手动点家庭才恢复 | v352 修：扫描完成前不标 shared；did→家庭映射落盘，恢复时先映射后清单 |

## 面板 / spec 类

| 现象 | 根因 / 处理 |
|---|---|
| 面板打开空白 / 卡"设备连接中" | 型号没有本地 spec，RN 扣住回调去在线取，取不到就永远等。先"在线取 spec"或把官方 spec 放进 `assets/specs/<model>.json` 编进 APK |
| 面板读数不动 | `DeviceStateStore.propInfo()` 形状可能被新版米家改了（现为 `{"2:1":{"value":true,"type":"prop"}}`），按新版改这一个方法 |
| 保存了但首页没变化 | 首页列表是缓存的，下拉刷新或退出重进 |
| 假设备过一会自己消失 | 云同步覆盖，确认"云同步隔离"开 |
| 界面保存失败 | Provider 不可达 → 模块被禁用或没装完整 |
| 冷启动米家什么都没有 | MIUI 自启动管控，先打开一次模块界面再进米家，或安全中心放开自启动 |
| 加了设备但注入台数比列表少 | 那几台型号为空不参与注入；行尾会写"未参与注入：型号为空" |
| 新增设备没填型号就退出 | 半成品自动删掉，不用手动清理 |
| 面板卡旧值 / 状态反复回退（v413 前） | 早期 state 优先读 `/data/local/tmp/mijia_devicesim/state.json`，残留旧快照盖住 Provider 新值。v413 已从读取路径删掉根兜底分支，state 只认 Provider→镜像；升级到 v413+ 即解决。诊断包看 `configSource`/state 来源 |
| 日志"状态落盘失败：Provider 写入被拒" | MIUI 拦了 Provider 写入，面板改动可能不生效（30s 限流日志）。查模块是否被禁用/没装完整，或系统是否限制后台写入 |

## 安装 / 激活类

| 现象 | 根因 / 处理 |
|---|---|
| 覆盖安装提示签名不一致 | v412+ 用新密钥体系：release 口令走环境变量 `MIJIA_SIM_KS_PASS`（不入库），keystore 是仓库内 `keystore/mijia-sim-release.p12`，证书 SHA-256 `30de2d86…37d6`。旧 debug 证书 `db83f8da…a828ef` 已废弃 → 从旧模块覆盖安装须先卸载旧模块 |
| 主界面显示"未勾选自身"/模块未激活 | v343 已删误导项；`moduleActive=false` 是正常的（自挂探针测模块自身进程恒 false）。看设备注入/语音两路 |
| 米家升级后列表空了 | 开"详细日志"，实时调试看哪行红了，按 docs/HOOKS.md 补候选类名 |
| hook 后米家明显卡顿 | v353 根治：默认关"绑定真实设备"让采集链空转 + CAPTURE_HOME 对象级缓存；v352 切断递归/签名缓存/节流 |

## 编译 / 打包类

| 现象 | 根因 / 处理 |
|---|---|
| AGP 报需要 Java 11+ | 系统默认 Java 9，显式 `JAVA_HOME=<workspace>/android-build/jdk17` |
| 找不到 gradlew | 仓库根没有，用 `android-build/gradle-8.2/bin/gradle` |
| AAPT 报 "file name must end with .xml" | `res/` 目录里有 `.bak` 文件，移到 java 的 backups/ 或项目外 |
| 桌面单测 JSONObject 编译失败 | 需极简 org/json/JSONObject stub（keys/opt/optString），Rule 补 hasLocalForward() |
| Python 脚本读不到 /tmp | Windows Python 读不到 Git Bash 的 /tmp 路径，脚本写到工作区用 Windows 绝对路径 |
| `cp *.apk <单文件>` 失败 | 通配符匹配到历史所有 APK，要指定确切文件名 |

## GitHub / PR 类

| 现象 | 根因 / 处理 |
|---|---|
| push 502 / schannel 握手失败 | 本机代理写操作间歇性失败，连续重试通常几十秒恢复；或用 REST Data API（blob→tree→commit→PATCH ref） |
| codeload tarball 超时 | 用 Git Data API 逐 blob 拉 + 断点续传，别用 tarball |
| PR dirty / 不可合并 | 上游 main 前进了。重建 commit 时 parent 直接设成上游最新 main、只提交与 main 有差异的文件，即变 clean。**但必须保留上游最近改过的文件**（用 SHA 比对识别，否则回退上游修复） |
| 50 个 blob 逐个上传超时 | 用断点续传脚本（进度落盘 + 复用已传 blob + 重试）|
| `gh` 不可用 | 用 curl/GitHub REST + `git credential fill` 拿 Basic token |

## 门锁 / 扫地机（投给上游的已知未解）

| 现象 | 真相 |
|---|---|
| 门锁"验证安全密码"任意密码都失败、取消/重试死循环 | 账号级支付安全密码，`PaymentCheckPasswordActivity` 打账号服务器，模拟设备无校验上下文。与设备型号无关，换真型号也救不了。已提上游 issue #1 |
| 扫地机卡"设备连接中" | spec 其实成功返回（callLog out=1），但 JS 之后没发起属性读取，卡在初始化。已内置 a64 spec 仍未解，已提上游 issue #2 |
| 想装真机"伪装"来解决上面两个 | 无效。小爱走云端按 did 找设备，模拟设备云端无合法 did；App 内 Hook 改不了账号级校验。详见 voice-and-limits.md |
