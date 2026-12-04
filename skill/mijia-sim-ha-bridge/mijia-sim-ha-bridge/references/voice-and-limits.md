# 小爱语音路线与能力边界

## 两条控制链路（决定方案可行性的根本）

```
链路 A（米家 App 内手动点击）：
手机米家 App → 模拟模块 Hook → HA 桥接 / 真设备转发 → 目标设备   ✅ 已打通

链路 B（小爱语音）：
小爱音箱/手机语音 → 米家云端按 did 找设备 → 设备
模拟设备云端没有合法 did → 小爱发现不了 → 无响应                ❌ 不通
```

**关键**：小爱控制走米家云端按 did 找设备，手机上的 Hook 拦不到这条链。想让小爱控制模拟设备，只能走模块自己的语音入口绕开云端设备表。

## 模块的语音入口（TextView Hook，零 APK 依赖）

不 hook 小爱混淆类，只挂系统 `TextView#setText(CharSequence)` / `append`，拿对话气泡文本 → voice.json 口令表包含匹配 → 直接 POST HA REST / 本地转发。绕开巴法云、虚拟事件、米家云端设备表。

- 相关类：`voice/VoiceRuleStore.java`、`voice/VoiceBridge.java`、`voice/VoiceMatcher.java`、`voice/VoiceAutoGen.java`、`hook/XiaoaiTextHook.java`。
- LSPosed 作用域需勾小爱同学包名（`com.miui.voiceassist` / `voiceassistProxy` / `com.xiaomi.voiceassistant` / `mibrain.speech` 之一），强制停止重开。
- **音箱语音不在覆盖范围内**（音箱走云端不经手机界面）。音箱方案只能走对话记录传感器 / 巴法云 / 虚拟事件 / 米家场景通知旁路。
- 诊断：实时调试日志里 `ASR` 类型记录显示实际捕获文本。有"候选文本"无"命中" → Hook 生效但 phrase 没对上，改 phrase；一条都没有 → 作用域/进程没勾对或小爱不用 TextView。

## 延时语音任务（v406–v408，手机小爱）

支持"半小时后关闭主卧空调"这类动态时长口令，是对云端定时无效（虚拟设备云端定时不生效）的本地替代方案：

- **链路**：手机小爱 TextView Hook 解析时长 + 匹配已有语音口令 → 写 `delayedtasks.json` → 米家进程 `DelayedVoiceRunner` 到点发 HA。需 LSPosed **同时勾米家 + 小爱同学**；**只覆盖手机小爱，不支持音箱**。
- **必须走 Provider 通道**（v407 修正）：小爱/米家都是普通 uid，写不了 `/data/local/tmp/mijia_devicesim/`。v406 直接写 root 文件实测 100% 失败；改走 ContentProvider + ContentObserver 写入即检查。别回退到 root 文件。
- **消歧卡片**（v407）：小爱对多台同名虚拟设备弹"你有 X 和 Y，你想操作第几个？"时，两个选项按钮文字会被 TextView Hook 各自当口令 → 多开关同开。`XiaoaiTextHook.maybeHandleDisambiguation()` 识别问句、按默认指令自动选定目标、吞掉按钮文字，也支持回"第N个"手动选；刚登记延时的不提前执行。默认指令 key→target 配置（如「打开除醛仪」→「打开除醛仪智能模式」）因此生效。
- **Toast 收敛**（v408）：`feedbackToast()` 复用单个 Toast 实例 `setText+show` 覆盖 + 2.5s 内相同文案跳过 + LENGTH_SHORT。别每次 `makeText().show()` 新建（会排队逐条弹）。
- **执行去重待办**：诊断曾见同一定时任务下发 HA 4 次（TICK 与 ContentObserver 并发 tick()），对 turn_on 幂等无害；模式类指令若要严谨需加执行去重锁。

## 口令匹配与冲突防护（v330+）

- 三层匹配：精确 / 归一化（同音错字、"除醛仪"→"除全仪"）/ 倒装。中文数字也能命中；但开与关、温度数字严格区分。
- **冲突防护**：字面相同、目标不同的口令一律拦下不触发（安全优先，避免误控真设备）。字面相同但动作不同时，`试一句`会列出谁和谁打架。用「默认指令」或「设备别名」给其中一台改说法。
- **默认指令**（喊 A 执行 B）：`voice.json` 顶层 `defaults`，如 `打开除醛仪=除醛仪智能模式`。v333 改为**前置改写**——默认指令 key 当虚拟口令先匹配，命中后把目标口令当新文本再走完整匹配；目标撞车/否定语气不改派。
- 口令表生成时排除门锁解锁、童锁等高危项；保留别名、默认指令、本地转发。
- `试一句`卡片：本地试匹配、**不真的下发**，显示命中哪条、什么方式、冲突原因。

## 通知旁路（影驭丨Car 同款，音箱可选的替代）

静态反编译确认该方案不 hook 唤醒词/ASR，也不 hook 小爱本体：
1. 米家 → 智能/场景 → 手动执行 → 动作选「发送通知」，正文填指令名（如"开空调"）；用户对小爱说场景名触发。
2. Hook `com.xiaomi.xmsf` 的 `notify/notifyAsPackage` + NotificationListenerService 双通道收通知正文。
3. 按配置的短语/品牌词解析 → 广播 → 执行控制。
4. TTS 只在输出层插卡，不碰唤醒层。

明确否决 hook 唤醒/ASR 路线。ha-oneconnect-bridge 是 HA 侧模拟华为父网关（设备层伪装进厂商云），小米侧无对等个人开放协议，不可照搬。

## 门锁 / 扫地机两个硬骨头（已提上游 issue）

### 门锁"验证安全密码"死循环

- 弹窗文案"检测到可能存在更换手机/重装APP/安全密码变更"，是米家**账号级支付安全密码**，不是蓝牙锁密码：
  `PaymentCheckPasswordActivity` → `PaymentCheckPasswordPresenter.OooO00o(Activity,userName,password)` → `RxLoginTask` 打账号服务器。
- 模拟设备无账号校验上下文 → 永远走失败分支 `a(String,Throwable)` 显示"无法连接网络"。
- 试过且失败：hook 蓝牙 `verifyLockPassword`（挂错链）、hook 弹窗 `handleCreate`（只放行创建、拦不到失败回调）。v183+ 改为拦失败回调就地转成功，仍未真机验证通过。
- **与设备型号无关**。换真的 4 Pro 双摄（XMZNMST02ZY）也救不了——账号级校验不认模拟设备。
- 上游 issue #1：https://github.com/Ctrl-Ling/MIJIA-device-simluate/issues/1

### 扫地机"设备连接中"

- 型号 `roborock.vacuum.a64`，callLog 显示 spec 成功返回（`out=1`），但 JS 之后**一次属性读取都没发起**，卡在渲染初始化。
- v184 内置官方 a64 spec 仍未解。不是"缺 spec"这么简单。
- 上游 issue #2：https://github.com/Ctrl-Ling/MIJIA-device-simluate/issues/2

### "装真机伪装"为什么不成立

用户设想：装一台真小米门锁，让模拟设备借真机身份。结论——
- **借身份只在链路 A（App 内点击）有意义**，救不了链路 B（小爱云端）；
- 门锁账号级校验与型号无关，换真型号不会让挂载点突然命中；
- 真机在小爱里可控制，但控制的是那把真锁本身，不是 HA 里的德施曼门锁；
- 官方口径这类锁不支持远程开锁（要视频通话中才行），且真机接入会产生真实物理动作，安全边界要谨慎。

给用户的话术：别为"伪装"买锁；小爱控制是链路 B 的问题，靠改型号/装真机解决不了，应另开任务研究语音入口。

## 密码绕过的默认策略

v303+ 两个绕过**默认关**，需显式开关（`persist.mijia.lockpw=1` / `persist.mijia.secpwd=1` 或模块设置里勾），避免影响真机正常支付密码校验。
