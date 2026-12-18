# 夜间自查记录

| 时间 | 轮次 | 跑了什么 | 关键数字 | 结论 | 下轮建议 |
|---|---|---|---|---|---|
| 2026-12-18 23:38 | 第 1 轮（半点任务） | check_version_consistency；mijia_online_readers 对 601/623；新增脚本 PROP 双判据 | 版本一致 ✓；601 FIELD 111 / PROP 96(锚点 7 + 仓库 94) / CLOUD 20；623 FIELD 115 / PROP 102(8 + 101) / CLOUD 19 | 四条用户可见路径全在 FIELD/PROP；623 属性仓库是真名 SmartHomePropManager；CLOUD 独占的都是小组件/RN/MIOT 模型 | 下一轮跑 offline_audit 601+623，核对六处挂点；再看 CLOUD_ONLY 里 desktop widget 那条要不要单独立项 |
