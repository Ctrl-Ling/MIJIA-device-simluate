# 全屋智能语音助手的「模糊指令识别」方案拆解

> 本文是对小爱同学、天猫精灵、Siri、Alexa、Google Assistant 五家公开方案与第三方实测的调研整理，
> 目的是给本模块的语音匹配演进提供可借鉴的设计。结论按来源性质标注，厂商与媒体的
> 「准确率」数字均为口径数据，不作为可复现基准。文末附一手文档与参考来源。

## 结论先行

五家在 NLU 骨架上高度一致：都是「领域/意图分类 + 槽位填充 + 对话管理」，结构化表示普遍用
**DIS**（Domain / Intent / Slot）。真正的分水岭是**模糊性由谁承担**：

| 路线 | 做法 | 代表 |
|---|---|---|
| 平台托管实体解析 | 开发者提交 schema，平台把用户说法解析成唯一实体 ID，device matching 也在平台侧 | Alexa、Google、Siri |
| 开发者意图 + 兜底 | 平台给配置和算法兜底，模糊性大量靠用户侧命名规范、别名、训练计划消化 | 小爱、天猫精灵 |

模糊指令难，是三类问题叠加：① 同一意图的表达多样性；② 实体歧义（同名设备、场景、房间）；
③ 环境与发音误差（ASR 同音错、口音、噪声）。下面按四层拆解，最后落到本模块。

## 一、通用四层流水线

```
用户说法 → 听清(ASR+纠错) → 懂意(意图+槽位) → 归一(别名+消歧) → 执行(设备映射)
```

- **听清**：小米公开了三级纠错链——字符级 CRF（同音字「胡罗卜」→「胡萝卜」）、短语级 BERT
  （语法结构「打开空调温度」→「设置空调温度」）、上下文级结合对话历史修正指代；配动态置信度阈值
  （同音 0.95 / 语法 0.90 / 语义 0.88）。
- **懂意**：天猫精灵 DC + ICSF 两级模型——第一层领域分类（TextCNN，200+ 业务域），第二层意图分类
  与槽位抽取联合模型（BERT-wwm，1200+ 意图，BiLSTM-CRF 槽位约 18 类）。阿里工程师坦言深度学习
  NLU 门槛高、标注量大、生效按天计、难即时修复，所以引擎里「多种算法方案共存」，规则与模型互补。
- **归一**：各家的核心差异都在这里，见下一节。
- **执行**：Google Smart Home 走 cloud-to-cloud，平台把查询转成 `action.devices.*` intent
  （SYNC / QUERY / EXECUTE / DISCONNECT），设备侧只做 fulfillment；SYNC 响应上报设备名、类型、
  traits 与属性，由平台完成 **device matching**。

两条工程管线的取舍：规则/模板换说法就失效但可即时修复；深度学习泛化好但生效慢；2024–2026
各家转向 LLM 语义理解兜底长尾（超级小爱 MiMo、Alexa+ 调度 70+ 模型、Siri AI）。

## 二、实体别名与容错：真正的战场

### 2.1 Alexa：Entity Resolution（最规范，可直接照抄）

自定义槽位类型的每个值是一个**实体**，包含规范值（canonical value）、**synonyms 数组**、
**唯一 ID**（大写蛇形，如 `SONG` / `RAIN`）。用户说 "shower"，`slot.value` 原样保留，但
`slot.resolutions.resolutionsPerAuthority[]` 返回规范值 "rain" 与 ID。**后端应优先用 ID 分支，
不做用户原词的字符串比较**。

关键细节：
- 只有 `resolution.status.code == "ER_SUCCESS_MATCH"` 才算命中；
- 即使不配 synonyms，Alexa 也会内部实体解析并分配 ID；
- 官方明确：**多候选时反问（disambiguation）要开发者自己写**，平台不代劳；
- 低置信兜底用 `AMAZON.FallbackIntent` + `fallbackIntentSensitivity` 档位，猜不出就引导，别硬猜。

### 2.2 Siri：六种解析结果（最完整的容错语义模型）

SiriKit 的 resolve 阶段把每个参数交给 `resolveXxx`，返回 `INIntentResolutionResult` 子类之一：

| 解析结果 | 含义 | 典型场景 |
|---|---|---|
| Success | 可用该值，**允许合理猜测** | 只有一个「John」 |
| Needs disambiguation | 多个同等候选，反问 | 两个同名联系人 |
| Needs confirmation | 能选出唯一值但不确定，先确认 | 两个 John，一个是常用联系人 |
| Value required | 缺值，追问 | 「转账」没说金额 |
| Unsupported | 值不合法 / 超范围 | 币种不支持 |
| Not required | 参数不适用 | 该服务不用此参数 |

官方写明 Success 可以包含 "educated guess"，属强容错取向。App Intents 时代对应
`AppEntity` + `EntityQuery`（按 id 查 / suggest / search）、`@Parameter` Resolvers 自动类型转换、
`requestValueDialog`（每个参数都要写追问话术，否则退回生硬的「What is X?」）。iOS 27 起
App Intents 是唯一接入通道，SiriKit 已废弃；**12 个通用领域之外的业务拿不到系统 NLU，
只能退回固定短语匹配**——这是最硬的平台边界。

### 2.3 Google：types + synonyms，别名走 schema

Assistant SDK 自定义 device action 的 `types` 里，每个 entity 有 `key`（规范 ID）与 `synonyms`：

```json
"types": [{
  "name": "$Speed",
  "entities": [
    { "key": "SLOWLY",  "synonyms": ["slowly", "slow"] },
    { "key": "QUICKLY", "synonyms": ["quickly", "fast", "quick"] }
  ]
}]
```

配合 `queryPatterns`（如 `"blink ($Speed:speed)? $SchemaOrg_Number:number times"`）完成
「句式匹配 + 参数捕获 + 别名归一」。**句式管语序变化，synonyms 管用词变化，两者组合**。

### 2.4 小爱：别名 / 房间 / 训练计划三层 + ASR 纠错

1. **设备别名**：一个设备可挂多个叫法（「水晶吊灯」同时叫「客厅主灯」「吊灯」）。官方命名公式
   「房间 + 类型 +（可省口语名）」，如「客厅灯」「主卧吸顶灯」；**避免型号全名**（长串字母数字
   识别率低）。
2. **房间与空间关系**：场景名带房间前缀避免重名（「主卧温馨」「长辈房温馨」）；部分版本支持
   「听声辨房间」（多音箱场景在卧室说「开灯」默认开卧室灯）与空间关系（「沙发旁边的灯」）。
   社区实测加别名与空间关系后，多设备场景意图识别从约 60% 提升到 85% 以上（非官方基准）。
3. **小爱训练计划**：录一遍自己的说法建立「我的说法 → 标准动作」映射，可按人 / 口音 / 家庭成员
   称呼训练。这是把长尾模糊表达变成可枚举映射的产品化手段；铁律是「一句一动作」「说法要稳定」
   「先训高频指令」。
4. **ASR 纠错三级流水**：同见第一节。动态阈值在短指令上保持 92% 准确率、长对话召回 +15%
   （厂商技术博客口径）。

### 2.5 天猫精灵：DIS + 多维 NBest + 知识图谱归一

NLU 输出 DIS；别名与实体归一靠**知识图谱把物理世界的人 / 物一一对应**，槽位取值尽量对齐图谱实体。
「李白」可能是诗人、撒贝宁的妻子、李荣浩的歌，按用户画像 / 历史行为 / 点击排序，仍分不清就让
对话管理反问。这比单纯同义词表更能处理开放域歧义。对话管理侧用对话执行栈 + 话题议程表维护焦点，
支持省略替换、指代消解、话题转移、错误处理。

## 三、LLM 层的三个新范式（2024–2026）

1. **Function Calling / Tool Schema 化**（小爱 MiMo、Siri App Intents schema、Alexa+）：把设备能力
   写成「功能 + 参数」清单，LLM 把「有点闷」「太亮了」翻译成函数调用。小爱公开案例：「有点闷」
   → 空调 26℃ + 净化器低风速；「我要看电影」→ 关主灯、开投影切 HDMI2、窗帘降至 70%、推片单。
2. **语义向量检索 + 实体索引**（Siri `IndexedEntity`）：把 App 内实体写入 Spotlight 语义索引，
   可按用户自己的说法检索，**不需要预先枚举所有叫法**。
3. **规划型 Agent**（小米 Miloco 2.0，2026-06 开源）：把「让家里更舒服」这类模糊且长期的目标拆成
   可跟踪的家务任务，从「识别一条指令」上升到「理解意图并规划」。

配套工程容错：**冲突与覆盖**（同设备同属性新指令覆盖旧指令，避免温度跳变）、**失败降级**
（投影没响应建议改电视，任务完成率 73% → 96.5%，厂商口径）、**置信度三档路由**（高分执行 /
中分执行+播报确认 / 低分反问）。五家最终都收敛到三档结构，区别只在阈值与是否用 LLM 二次判定。

## 四、真实边界：数字要带口径看

- 第三方横评基础指令识别率 90%–95%（小爱 92%、天猫精灵 94%、小度 90%、Siri 95%，IDC 口径
  多轮成功率 72% → 91%）。但这些测的是**标准环境**；65dB 噪声（电视/抽油烟机量级）下单设备
  唤醒成功率明显分化（有报道给华为 82%、小米 68%、小度 54%）。**能力上限由大模型定义，
  下限由声学前端与麦克风阵列定义**。
- 三大高频翻车原因（用户社区总结，非官方）：同音名（「公区」vs「工位」）、房间/设备/场景共用
  一套词、智能开关与智能灯同名导致重复执行。**米家不提供两个同名对象的优先级仲裁**，必须自己补
  命名约束 + 房间权限 + 执行体去重。
- 平台边界：Siri 12 领域外无系统 NLU；Alexa synonyms 要在 code editor 配且歧义反问自己写；
  Google device matching 在平台侧；天猫精灵/小爱开放平台可配意图与语料但冷启动标注量大、生效慢。
- 网上「准确率 92.4%」「94.7% 连续指令」等单点数字多来自发布会或技术博客选摘，缺测试集与工况
  说明，只作量级参考。

## 五、可落地的分层方案（综合五家）

| 层 | 职责 | 关键设计 | 参考来源 |
|---|---|---|---|
| 1. 前端 / ASR | 唤醒、降噪、识别 | 麦克风阵列 + 波束成形；ASR 纠错三级流水与同音阈值 | 小米 NLP 纠错 |
| 2. 意图 | 领域 → 意图分类 | 粗模型 DC + 意图分类；保留 NBest 前 K，低置信走 Fallback 而非硬猜 | 天猫精灵 DC+ICSF、Alexa Fallback Intent |
| 3. 槽位与实体 | 抽取 + 归一 + 消歧 | 槽位**实体化**：canonical + synonyms + 稳定 ID；后端只用 ID；多候选交给消歧（唯一→Success，多同分→反问，多但有权重→确认） | Alexa `resolutions`、Siri 六态、Google `$Type` |
| 4. 设备 / 场景映射 | 槽位值 → 执行体 | 设备别名多值 + 房间关系 + 场景名带房间前缀；同名对象执行体去重与优先级仲裁 | 米家别名 / 听声辨房间、小爱训练计划 |
| 5. 执行与兜底 | 编排、冲突、失败恢复 | 同属性新指令覆盖旧指令；失败降级；LLM function calling；分步播报 | 超级小爱编排、Alexa+、Miloco |

最值得抄的五条：

1. **实体 ID 化**：下游只认 ID，用户原词只用于日志与确认播报。这是别名系统能扩展的前提。
2. **六个解析态**：把「成功 / 需澄清 / 需确认 / 缺值 / 不支持 / 不需要」做成显式返回类型，
   而不是用 null 或异常表达；追问文案随参数声明。
3. **同义词表 + 句式模板双轨**：句式管语序变化，synonyms 管用词变化，组合而非二选一。
4. **命名规则当 API 契约**：房间 + 设备类型、场景名带房间前缀、禁用同音名与型号长串，
   配对时校验——成本最低、收益最高的容错手段。
5. **置信度三档路由**：高 → 执行，中 → 执行 + 确认播报，低 → 反问 / 兜底引导。

## 六、落到本模块：现状与优先级

本模块的语音链路是「hook 小爱 TextView → 本地口令表匹配 → VoiceBridge 下发 HA」，没有平台 NLU，
也不需要重写意图分类。对照上面的分层，当前能力与下一步：

**已经做了（v198–v200）**

| 版本 | 能力 | 对应行业层次 |
|---|---|---|
| v198 | 同音错字归一、中文数字、全角标点、少量漏字；数字 / 反义词 / 歧义三道闸 | ASR 纠错 + 容错匹配 |
| v199 | 同类设备合并显示（空调按房间、档位设备按类型） | 表达层，不影响识别 |
| v200 | 动词倒装（「除醛仪打开」=「打开除醛仪」）、同义动作词（关掉≈关闭） | 句式模板（语序维） |

**下一批收益最高的（按优先级）**

1. **设备别名多叫法**（对应 Alexa synonyms / 小爱别名）：给 `voice.json` 的规则加 `aliases` 数组，
   例如「除醛仪」同时接受「除全仪 / 空气净化器 / 甲醛仪」。这是 v198 全局同音字表的升级版——
   现在同音字是硬编码在 `VoiceMatcher` 里的全局表，改成按设备配置后更准也更好维护。
   配套改造：**用户原词只做日志，匹配结果归一到规则里的 `entityId`**（本模块规则已直接绑
   `entityId`，下游 `VoiceBridge.fire` 只认规则，天然接近「实体 ID 化」）。
2. **置信度三档**：目前是「命中 / 不命中」二值，同分就放弃。可加中间档——编辑距离命中标为
   「低置信」，执行后用 toast 明确写出识别成了哪条口令（v192 已有 toast 机制），让用户自己兜底。
   注意：小爱气泡与 TTS 改不了，**反问式交互在本 hook 里做不到**，只能靠 toast + 诊断页。
3. **命名规则写进生成口令表**：生成 `voice.json` 时优先用「房间 + 类型」中文名、避免型号长串、
   场景名带房间前缀，并在「查看语音指令表」里对疑似同音 / 重名口令给出提示。

**不建议在本模块做**：ASR 声学前端、意图分类模型、LLM 规划——这些是平台层能力，hook 拿到的是
TextView 文本，改不了也不该改。

## 信息缺口与参考来源

五家中**没有任何一家公开完整内部 NLU 架构与实体解析算法细节**（尤其小爱、天猫精灵的实体归一与
消歧打分公式未公开）；Alexa+、Siri AI（Gemini 底座）、MiMo 相关数据多来自发布会与演示，未经独立
复现。如需深入，建议以下面三份一手文档为设计蓝本：

- Alexa: [Entity Resolution for Custom Slot Types](https://developer.amazon.com/docs/alexa/custom-skills/entity-resolution-for-custom-slot-types.html) /
  [Announcing Alexa Entity Resolution](https://developer.amazon.com/blogs/alexa/post/5de2b24d-d932-4c6f-950d-d09d8ffdf4d4/entity-resolution-and-slot-validatio)
- Apple: [Resolving the Parameters of an Intent](https://developer.apple.com/documentation/sirikit/resolving-the-parameters-of-an-intent) /
  App Intents（`AppEntity` / `EntityQuery` / `@Parameter`）
- Google: [自定义设备操作](https://developers.google.com/assistant/sdk/guides/service/python/extend/custom-actions?hl=zh-cn) /
  [识别并同步（SYNC）](https://developers.home.google.com/cloud-to-cloud/integration/sync?hl=zh-CN)

其他参考：阿里云开发者社区《为了让天猫精灵"说人话"，阿里工程师做了哪些事?》、CSDN《小米 NLP
新突破：基于 BERT 的 ASR 中文纠错技术深度解析》、什么值得买《喊"关客厅灯"，客厅的灯全灭了？》、万象云档《小爱训练计划》、三个皮匠报告《智能音响的智能解析及成熟度》。
