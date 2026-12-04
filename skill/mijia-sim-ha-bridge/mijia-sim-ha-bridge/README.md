# mijia-sim-ha-bridge · skill 使用说明

这是给**人**看的说明（AI 请直接读 `SKILL.md`）。它把两个长期任务的经验固化成一个可复用技能：

1. **米家设备模拟模块 ↔ HA 桥接**：用 LSPosed 模块在米家 App 里造"假设备"，把假设备的开关/属性/动作映射到 Home Assistant 真实实体。
2. **绑定转发真实设备（"夺舍米家计划"）**：把假设备的操作转发给米家账号里一台真实设备执行，用假设备的漂亮界面操控真设备。

## 这个 skill 解决什么问题

这类任务跨度长、版本多（v180→v413）、坑高度重复：编译环境、签名、spec 前置、三条配置通道、家庭归属、共享判定、米家卡顿、Haier 空调 enumMap 回写掉档、小爱语音延时与消歧、状态读写来源分裂……每次换新会话很容易从头踩。这个 skill 让未来的 WorkBuddy 会话**加载一次就能接着干**，不用重新翻几十份版本说明和聊天记录。

## 怎么触发

在对话里出现下面任一情形，WorkBuddy 会自动加载本 skill（也可直接说"用 mijia-sim-ha-bridge skill"）：

- 米家设备模拟 / LSPosed 模块 / MIJIA-device-simluate
- 给 HA 设备挑米家型号、型号选型、spec 覆盖率比对、匹配度评估
- 模拟设备映射 HA、haMap、HA 连接设置、测试连接
- 绑定/转发真实设备、forwardDid、forwardMap、夺舍、三方设备映射
- 家庭归属、共享设备、真设备清单
- 小爱语音控制模拟设备、语音指令表、试一句、延时语音任务（"半小时后关空调"）
- Haier / 第三方空调映射、风速 enumMap 回写、模式切换自动风
- 模块编译、签名（环境变量口令）、版本进位、GitHub 同步、上游 PR
- 排障：面板不联动、语音无响应、真设备选不到、米家卡顿、卡"连接中"、门锁"验证安全密码"

## 目录结构

```
mijia-sim-ha-bridge/
├── SKILL.md                      主入口：决策树 + 核心事实 + 步骤 A/B + 最贵的坑
├── README.md                     本文件（给人看）
├── references/
│   ├── device-matching.md        型号选型五步法、spec 覆盖率比对、四次改型号教训、验收清单
│   ├── ha-bridge-mapping.md      HA 映射字段全表、初始连接、节流、Haier 空调映射实战、同步上游补丁
│   ├── real-device-forward.md    真设备转发配置、家庭/共享、映射规则、高危边界
│   ├── user-onboarding.md        交付给小白用户的引导话术与检查清单
│   ├── troubleshooting.md        按现象查的排错速查表（含编译/GitHub 坑）
│   ├── build-and-release.md      编译、签名、版本、备份、GitHub 同步与上游 PR
│   └── voice-and-limits.md       小爱语音路线、能力边界、门锁/扫地机为何难搞
└── assets/
    ├── ha-map-example.json       HA 映射配置样例（含 caseMap/numOffset）
    └── forward-map-example.json  转发映射规则样例
```

## 使用方式

- **查做法**：先读 `SKILL.md` 判断属于哪一步；还没定型号就先读 `device-matching.md` 选型，再按索引读对应 reference。
- **挑型号**：`device-matching.md` 讲的是"匹配度三维评分 + 五步法 + 四次改型号教训"，核心是别只看属性数量。
- **排障**：直接翻 `troubleshooting.md`，按现象定位。
- **交付给用户**：用 `user-onboarding.md` 的话术和清单。
- **出新版本**：按 `build-and-release.md`。注意默认只本地交付，除非用户当次明确要求推 GitHub。
- **配置样例**：`assets/` 里的 JSON 改改就能用。

## 维护

- 这是 `agent_created: true` 的用户级 skill，位于 `~/.workbuddy/skills/mijia-sim-ha-bridge/`。
- 新版本出现新坑，直接把经验补进对应 reference（同一现象不要在多处重复写，避免失真）。
- 分发：`package_skill.py <本目录>` 会先校验再打包成 zip。

## 重要立场（写进 skill 是为了防止走回头路）

- 门锁"验证安全密码"是**账号级支付校验**，扫地机"连接中"是**初始化链路问题**，都与设备型号无关——不要建议用户"装台真机来伪装"，那条路解决不了小爱云端按 did 找设备的问题。
- 两条 issue 已提交上游：#1 门锁、#2 扫地机（链接见 `voice-and-limits.md`）。
- 语音控制走模块自己的 TextView Hook 入口，不要去 hook 唤醒词/ASR。
