# mijia-sim-ha-bridge · Skill 库说明（给维护者）

使用者读 `SKILL.md` 就够，这份 README 只回答：**为什么这么拆、和旧版差在哪、以后怎么改不跑偏。**

## 一、这份 skill 库是什么

米家设备模拟模块的使用手册，覆盖四条线：型号选型、HA 桥接、真设备转发、本地状态机与语音。目标读者是两类人：

- **AI Agent**：拿到「用户说 HA 不联动 / 真设备选不到 / 转发没动作」时，能直接定位路线、给出可执行的下一步。
- **普通用户 / 客服**：照着 `references/user-onboarding.md` 的逐句话术，能把一个零基础用户带到跑通。

## 二、目录结构

```text
mijia-sim-ha-bridge/
├── SKILL.md                      # 唯一入口：分流 → 四条线 → 验收 → 坑表
├── README.md                     # 本文件：维护约定、本版修改清单
├── references/
│   ├── device-matching.md        # 选型：匹配度、五步比对、换型案例
│   ├── ha-bridge-mapping.md      # haMap 全字段、语义、配方、失败模式
│   ├── real-device-forward.md    # 转发规则、透传、主动下发、家庭/共享设备
│   ├── user-onboarding.md        # 小白引导话术、验收动作、取证清单
│   └── troubleshooting.md        # 按现象查原因（唯一排错表）
└── assets/
    ├── ha-map-example.json       # 合法 haMap 数组
    └── forward-map-example.json  # 合法 forwardMap 数组
```

**注意目录层级**：`SKILL.md` 必须直接位于 `mijia-sim-ha-bridge/` 下。旧版出现过 `mijia-sim-ha-bridge/mijia-sim-ha-bridge/SKILL.md` 的双层嵌套，任何「目录下有 SKILL.md」的加载器都会失败。

## 三、四条设计原则

1. **一个事实只写一处。** SKILL.md 只留一句结论和指路，细节全在 references；排错只在 `troubleshooting.md` 维护，其他文件不复制表格。旧版同一条「卡顿」「签名」各写了 4~5 遍，改一处忘三处。
2. **代码是唯一权威。** 入口文案、字段名、默认值，以 `DeviceEditActivity` / `HaBridge` / `MainActivity` 的实现和注释为准；文档与代码冲突时改文档，不改代码注释。
3. **可复制。** 不写个人绝对路径、仓库外脚本、真实 did、家庭 id、令牌。旧版的 `android-build/jdk17`、`sync_upstream.py`、真实 did 列表让外部读者完全无法执行。
4. **按用户动作组织。** 章节顺序是「分流 → 配 → 验 → 查」，不是按代码模块；读者带着问题来，应该能直接跳到对应动作。

## 四、本版相对旧版改了什么

| # | 旧版问题 | 本版处理 |
| --- | --- | --- |
| 1 | 目录多套一层同名目录，加载器找不到 SKILL.md | 单层，入口与 README 同级 |
| 2 | HA 入口写成「长按设备 → HA 映射」 | 改为编辑页「HA 映射（Home Assistant）」；长按 v383 起只有复制/删除/重置 |
| 3 | 教用户逐项填 `haEntityId`/`haProp`/`haOn` | v382 起 UI 只保留 `haMap`，单映射字段不再展示 |
| 4 | 示例 JSON 自称 haMap，实际是扁平对象 | 重写为合法数组，字段与 UI hint 一致 |
| 5 | 把 root 下的 `state.json` 列为最高优先级 | 状态自 v413 起只认 Provider → 镜像；root 文件不能当证据 |
| 6 | 说「加总闸/默认关绑定」能根治卡顿 | 改为可执行结论：**配完关掉绑定开关，已配转发仍生效** |
| 7 | 含 5 个真实设备 did 与家庭 id | 全部替换为 10 位示例号，并写明 9 开头为假设备保留段 |
| 8 | 引用仓库外私有目录与脚本 | 全部删除；编译发版交回仓库 README |
| 9 | 编号出现 `1. → 1b. → 2.`，同坑重复 5 处 | 统一编号；排错表单一来源 |
| 10 | 签名说法三处三个版本（v412 / debug keystore / 同一份） | 不再在 skill 内维护签名与版本断言，需要时以仓库构建脚本为准 |
| 11 | 字段表停在 16 个，漏了 v442 起的 `enumRound` | 补 `enumRound`：「米家固定挡位 ↔ HA 百分比」回读取最近档，自动/关不参与吸附 |
| 12 | 只教手写 JSON，没提自动生成与批量 | 第 4 步改「先自动（从 HA 选实体）→ 再手写 → 多台用批量映射」 |
| 13 | 说 UI 文案对应 v427 / `1edab9b` | 改为对应 v456，并保留「上游合并后需重核」的提醒 |
| 14 | 完全没写门锁（lock）怎么配，用户只能自己摸 | `ha-bridge-mapping.md` 加「门锁配方」：enumMap 第一条必须 unlocked + on/off 分工；troubleshooting 加两条门锁现象 |

## 五、维护约定

- **改 UI 前先改文档**：卡片标题、按钮文案、帮助文案是用户唯一能看到的锚点，改动必须同步 `SKILL.md` 与对应 reference。
- **版本断言必须带依据**：写「v382 起」「v413 起」这类话，必须能指到具体文件/注释；不能确认就不写版本号，只写现象。
- **禁止写入**：真实 did、家庭 id、令牌、证书指纹、个人绝对路径、仓库外脚本名。
- **新增坑**：先在 `troubleshooting.md` 加一行，再决定是否在 SKILL.md 的坑表里留一句；不要两处都写完整解释。
- **定期核对**（建议每个大版本一次）：入口位置、haMap 字段（当前 17 个）、批量映射与「从 HA 选实体」入口、轮询默认值与下限、绑定开关位置、Provider authority。

## 六、范围与边界

- **覆盖**：装好之后怎么选型、怎么配 HA、怎么配转发、怎么教用户、怎么排错。
- **不覆盖**：编译签名与发版、上游同步与 PR、Hook 类名清单、CI。这些随米家版本变化快，且依赖开发者本机环境，放在仓库自己的文档里维护更合适。
- **已知限制**：本手册的 UI 文案对应本 fork 的 v456。上游合并或大改 UI 后，入口描述需要重新核对；米家升级导致 Hook 失效时，排错仍以「体检与调试 → 实时调试」的红行为准，本库不维护类名清单。

## 七、怎么用

把整个 `mijia-sim-ha-bridge/` 目录放进 skills 根目录即可，不需要构建、不需要脚本。Agent 侧靠 `SKILL.md` 的 frontmatter description 触发；人侧直接读文件。
