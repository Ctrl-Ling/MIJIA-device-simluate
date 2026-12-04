---
name: mijia-sim-ha-bridge
description: 米家设备模拟模块（MIJIA-device-simluate 深度定制 fork）的两条核心玩法实战手册——把模拟设备映射到 Home Assistant 实体（HA 桥接），以及把模拟设备绑定转发给米家账号里的真实设备执行（"夺舍"）。当任务涉及 LSPosed 米家模拟、haMap 字段配置、HA 连接设置与测试、真设备转发 forwardDid/forwardMap、家庭归属筛选、小爱语音控制模拟设备、模块编译签名/版本进位、GitHub 同步与上游 PR，或排查"面板不联动/语音无响应/真设备选不到/米家卡顿"时使用本技能。
agent_created: true
---

# 米家设备模拟 ↔ HA / 真设备转发 实战手册

## Overview

本模块在米家 App 里注入"假设备"，让米家界面和小爱把它们当真设备控制。每次操作在背后可转成三条互不依赖的路线，**排查问题第一步永远是判断走了哪条**：

| 路线 | 动作落到哪 | 依赖 | 关键配置字段 |
|---|---|---|---|
| HA 桥接 | Home Assistant 实体 | HA 地址可用 + token 有效 + 同局域网 | `extra.haMap` |
| 真设备转发（夺舍） | 米家账号里一台真设备 | 米家 App 后台活着、真设备在线 | `extra.forwardDid` / `forwardMap` |
| 本地状态机 | 只更新本地状态，供面板回显/小爱读回 | 无 | 无 |

三条可叠加，但**转发开启的设备不再写本地状态机、也不走 HA**——这是互斥关系，不是并行。

## 决策树：先分清任务属于哪一类

```
用户想让模拟设备控制某样东西
├─ 还没定模拟成哪个米家型号 → 先做型号选型 → 见步骤 0（下方）
├─ 目标是 HA 里的实体（空调/灯/传感器…）→ 走 HA 桥接 → 见步骤 A
├─ 目标是米家里已有的真设备（射频开关/晾衣架…）→ 走真设备转发 → 见步骤 B
├─ 只想让面板显示/小爱能读个状态 → 本地状态机，无需额外配置
└─ 目标是"小爱语音喊一句就动作" → 语音是独立入口（TextView Hook），
   最终仍落到上面三条之一；见 references/voice-and-limits.md
```

## 步骤 0：型号选型（HA 设备 → 挑最匹配的米家型号）

把一个 HA 设备映射进米家前，先选"假型号"。**匹配度 = 功能覆盖 × 面板可渲染 × 无云端依赖服务，不是属性越多越好。** 快速流程：

1. 盘 HA 侧全部实体（可写项优先），逐个核实 `entity_id` 真实存在；
2. 定 MIoT 品类（`vacuum`/`lock`/`airconditioner`/`air-purifier`/`hood`/`fridge`…），注意"带不带地图/摄像头""烟灶套装还是纯烟机"这类子类型；
3. 逐候选型号拉 miot-spec.org 的 spec，比对属性/动作编号和取值（不要凭型号名猜功能）；
4. 审查面板可渲染性：小米自家 > 第三方；内置通用面板 > 专属插件下载；含地图/摄像头服务的直接排除或明确放弃；
5. 一台覆盖不全就拆两台；落配置只改 `model`/`props`/`haMap`，保留身份字段。

四次真实改型号的教训（详见 `references/device-matching.md`）：扫地机 M30→a64（砍地图）、门锁 5Max→5s（砍摄像头）、油烟机烟灶套装→纯烟机、除醛仪 352→小米空气净化器 4（自家插件面板完整）。**门锁安全密码/扫地机连接中是品类级行为，换型号救不了。**

近期新增的五台 Haier 中央空调映射（v404–v405）是「第三方空调 → 米家空调面板」的范本，踩过的 enumMap 多对一、风速回写掉档、模式切换重置风速三个坑见 `references/ha-bridge-mapping.md` 的「Haier 中央空调映射实战」段。配置按 DID 增量合并导入、一次只发本次改动设备整包。

## 三个必须先记住的底层事实

1. **配置读取通道**（优先级从高到低）：`/data/local/tmp/mijia_devicesim/` 下的 root 兜底文件 → Provider 实时 → 各进程本地镜像。config/rooms/homes/realdevs/specs 保留 root 兜底（早期 adb 播种的合法流程）；**state 自 v413 起只读 Provider → 镜像**（见下条）。界面保存走 Provider，改完 `notifyChange` 热重载，**不用重启米家**。config 若被 root 兜底文件盖住，排查"改了没生效"先查这一层。用 `adb shell content call --uri content://com.mijia.devicesim.provider/config --method getReport` 看 `configSource`。

1b. **state 读写同源（v413）**：state 写入只走 Provider；读取曾优先读根目录 `state.json`，残留旧快照会让面板卡旧值/状态反复回退。根治是从读取路径删掉根兜底分支（v412 的"改名停用"补丁无效——米家进程普通 uid 无权改 `/data/local/tmp`，已删）。诊断日志"状态落盘失败：Provider 写入被拒"= MIUI 拦了 Provider，面板改动可能不生效。排障见 `references/troubleshooting.md`。

2. **did 分段约定**：以 9 开头是本模块保留的假 did 段。真设备 did 通常 10~11 位、不以 9 开头。转发目标若误填 9 开头假 did，会被当设备自身处理、转发不生效。

3. **spec 是所有面板的前置门槛**：型号本地没有 MIoT spec 时，RN 详情页会扣住回调去在线取，取不到就永远卡"设备连接中"、按钮全灰。新增型号先确认能取到 spec（编辑页"在线取 spec"，或把官方 spec 放进 `assets/specs/<model>.json` 编进 APK）。**报错先怀疑 spec，别急着改 Hook。**

## 步骤 A：HA 桥接（模拟设备 → HA 实体）

1. 引导用户在 HA 生成长期访问令牌：HA → 个人资料 → 安全 → 长期访问令牌。
2. 打开模块 → 右上角「⋮」→「HA 连接设置」：填 `http://IP:8123`、令牌、轮询间隔（默认 1500ms，最小 500ms）。**先用"测试连接"验证输入框当前值**，不必先保存：绿字=通、401=令牌错、404=地址不是 HA、连不上=网络/未连 Tailscale。
3. 验证通过再保存，配置经 ContentProvider 让米家进程当场热重载。
4. 长按设备 →「HA 映射」，逐项填 `haEntityId` / `haProp` / `haOn`/`haOff` / `haAttr` / `haNumService`+`haNumAttr` / `haActionService`+`haActionPayload`。字段全表与填写示例见 `references/ha-bridge-mapping.md`。
5. 验收：米家面板点开关 → HA 实体变化；HA 改状态 → 面板约 1.5s 内刷新；实时调试流水里出现 HA 行且 out=200。

## 步骤 B：真设备转发（夺舍，模拟设备 → 真设备）

1. 先在「更多开关」打开全局开关**「绑定真实设备」**（v353 起默认关，关闭时详情页不显示转发选项且采集链空转）。
2. 让模块读到真设备清单：打开一次米家 App 首页，等 1~2 秒加载频次列表。v349 起米家启动时自动抓全所有家庭归属，无需手动逐个切家庭；个别设备仍缺就打开一次对应家庭首页。
3. 编辑假设备 →「三方设备映射」→「选择真设备」：多家庭时先选家庭（第一项"全部家庭"看全量，最后"共享设备"看被共享进来的），再选目标真设备。
4. 模块按两台设备的 MIoT spec 自动对齐动作编号并填入草稿 JSON，**逐条核对、可手改**。留空映射 = 整台透传（只换 did，编号原样）。
5. 验收：实时调试流水里出现 `op=EVENT / note=forward-bridge` 记录（假 did → 真 did），且真设备有实际动作。

完整配置格式、覆盖的 Hook 通道、高危边界见 `references/real-device-forward.md`。

## 用户指导要点（交付给小白用户时）

- 话术和检查清单见 `references/user-onboarding.md`：怎么描述"配置在 App 内完成、不用 adb/root"、覆盖安装不丢配置、改作用域后必须重启米家小爱、首次打开会自动重启一次。
- 用户发来的诊断包优先于口头描述：让用户导出"诊断包"（脱敏版即可）而不是截图猜。

## 最贵的几个坑（先读这段能省大量回合）

- **编译**：系统默认 Java 9 会报 AGP 需 Java 11+；必须显式 `JAVA_HOME=<workspace>/android-build/jdk17`，用 `android-build/gradle-8.2/bin/gradle`（仓库根没有 gradlew），离线 `--offline`。详见 `references/build-and-release.md`。
- **签名（v412+，别走回头路）**：release 必须用环境变量提供口令 `MIJIA_SIM_KS_PASS`（值由用户保管），口令**绝不写入代码库任何文件**；keystore 用仓库内 `keystore/mijia-sim-release.p12`（alias `mijia-sim`），证书 SHA-256 `30de2d86…37d6`。旧 debug 证书 `db83f8da…a828ef` 已废弃——新旧证书不同，覆盖安装需先卸载旧模块。详见 `references/build-and-release.md`。
- **资源目录的 .bak**：`res/values/` 或 `res/menu/` 下任何 `.bak` 文件都会让 AAPT2 报 "file name must end with .xml"→合并失败。备份只能放 java 的 backups/ 或项目外。
- **Context 与时机**：`readXxx(null)` 只能读 root 兜底文件，真机普通进程读不到 Provider 配置、也写不进 root 目录——真设备清单恢复务必用真 Context。`install()` 早于 `bootstrap()`，任何依赖配置/Context 的初始化必须挂 ConfigRepository 监听或放到 bootstrap 后。
- **列表一直降级/空指针**：先查置顶哨兵行（如"不转发"行）的字段有没有初始化成空串，`null.isEmpty()` 是这类 NPE 的常见根因。
- **米家卡顿**：根治手段不是优化每条链，而是给"非核心旁路"（如真设备采集）加总闸，让高频回调（getId/getDeviceByDid）在关闭时直接空转。
- **恢复清单/归属**：内存表重启即清；依赖 did→家庭映射的逻辑要把映射落盘，install 时按"先恢复映射→再恢复清单→重算归属"顺序。
- **不要为了"伪装成真机"去解决门锁密码/扫地机连接中**：门锁弹的是账号级支付安全密码（`PaymentCheckPasswordActivity` 打账号服务器），与设备型号无关；小爱走云端按 did 找设备，模拟设备云端无合法 did，换真型号也救不了。见 `references/voice-and-limits.md`。

## References

| 文件 | 何时读 |
|---|---|
| `references/device-matching.md` | 给 HA 设备挑米家型号、比对 spec 覆盖率、选型踩坑与验收清单 |
| `references/ha-bridge-mapping.md` | 配 HA 映射字段、指导初始连接、HA 相关排错 |
| `references/real-device-forward.md` | 配真设备转发、家庭筛选、共享设备、转发排错 |
| `references/user-onboarding.md` | 要把模块交付给小白用户、写使用说明/引导话术 |
| `references/troubleshooting.md` | 遇到不联动/无响应/选不到/卡顿，按现象查表 |
| `references/build-and-release.md` | 编译、签名、版本进位、备份、GitHub 同步与上游 PR |
| `references/voice-and-limits.md` | 小爱语音路线、能力边界、门锁/扫地机为何难搞 |
| `assets/ha-map-example.json` | HA 映射配置样例，可直接改 |
| `assets/forward-map-example.json` | 转发映射规则样例 |
