# 夜间自查记录

| 时间 | 轮次 | 跑了什么 | 关键数字 | 结论 | 下轮建议 |
|---|---|---|---|---|---|
| 2026-12-18 23:38 | 第 1 轮（半点任务） | check_version_consistency；mijia_online_readers 对 601/623；新增脚本 PROP 双判据 | 版本一致 ✓；601 FIELD 111 / PROP 96(锚点 7 + 仓库 94) / CLOUD 20；623 FIELD 115 / PROP 102(8 + 101) / CLOUD 19 | 四条用户可见路径全在 FIELD/PROP；623 属性仓库是真名 SmartHomePropManager；CLOUD 独占的都是小组件/RN/MIOT 模型 | 下一轮跑 offline_audit 601+623，核对六处挂点；再看 CLOUD_ONLY 里 desktop widget 那条要不要单独立项 |
| 2026-12-19 00:14 | 第 2 轮（整点任务） | 三项自检全跑（版本一致 / offline_audit 601+623 / online_readers 601+623）；修正 online_readers 字面量判据并新增 FIELD_GETTER、ENTITY_FIELD | 版本一致 ✓；offline_audit 两版都「核心 2/2 · 加强 2/2」；601 类 274、FIELD 111+43=150、PROP 96、CLOUD_ONLY 20→8；623 类 279、115+44=153、102、19→7 | 桌面小组件不是缺口：`WidgetDeviceEntity.isOnline` ← `isWidgetDeviceOnline` ← `Device.isOnlineAdvance()` ← `Device.isOnline` 字段，一圈同一个字段；退出的 14 个类是 Cursor 列名/序列化名/Intent 写出/日志。剩 8/7 个里只有融合卡片 `getOnline(JSONObject)` 与 JSON 路径相关 | 查 `MiJiaFusionDeviceRender.getOnline` 的调用点是否都在 `OoooOOo` 改参之后；再看 `DeviceRecord.readCursor` 那条本地表列名算不算第三类来源 |
