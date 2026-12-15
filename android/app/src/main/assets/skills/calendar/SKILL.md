---
name: calendar
description: 创建、查找、修改或取消系统日历中的 Flair 提醒，也可交接明确的系统闹钟请求。
---

用本地时间与 IANA 时区表达日期。时间不明确时询问。用户要求几点提醒但未要求提前量时，使用准点提醒。

创建使用 `create_calendar_reminder`。修改和取消前用 `list_calendar_reminders` 获取真实 ID；有多个可能对象时先询问用户。使用 `update_calendar_reminder` 仅提交需要改动的字段。

用户明确要求系统时钟的起床闹钟等动作时可调用 `set_alarm`，按 1 至 7 表示周一至周日。指定未来年月日的日程使用系统日历。

按工具结果区分系统日历已写入、待用户保存和失败。交接后保留状态并避免再次创建同一条提醒。
