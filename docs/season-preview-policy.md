# 每季片尾预告策略

本配置对应 intro-skipper 上游 PR #1180 的每季显式选择；新季、没有配置记录的季默认关闭。配置按 `seasonGuid` 保存，所有用户共享，不改变按 `user_guid` 保存的智能跳过设置。可在该季首次分析前设置。

- `GET /api/analysis/season/preview-policy?seasonGuid=<季 GUID>`：返回 `data`，例如 `{"derivePreviewFromCredits":false}`。
- `PUT /api/analysis/season/preview-policy?seasonGuid=<季 GUID>`：请求体例如 `{"derivePreviewFromCredits":true}`，成功返回保存后的 `data`。必须提供布尔值；缺失或 null 会被拒绝。

两种请求与其他 `/api/analysis/**` 一样经过现有版本及认证拦截；PUT 属于写配置操作，只读授权码不可调用。响应使用现有 `Result` 格式。

分析服务在本季任务开始时读取此选择。启用后，从最后一段片尾结束到文件结束推导预告，最短为 `min(5, minimumPreviewDuration)` 秒，最长为 `maximumPreviewDuration`；已有章节预告优先。共享预告音乐使用最多八个邻集、至少三票的严格多数边界，防止预告被音频片尾吞并。更改不会自动触发重新分析，需重新提交本季分析任务。

美剧彩蛋和片尾后剧情不应默认被视为预告，因此该开关始终默认关闭，也不会由分析结果自动开启。

数据库迁移为 `sql/2.2.0/213_season_preview_policy.sql`。已记录 2.1.2 但低于 2.2.0 的库会执行该迁移；迁移脚本可重复执行，不覆盖已有选择。由于迁移器只按版本执行，已记录 2.2.0 或更高版本的库会跳过该脚本；首次读取或写入时会以 `CREATE TABLE IF NOT EXISTS` 兜底创建策略表，但这不修复其他可能缺失的 2.2.0 迁移结构。此类库需先备份并检查完整数据库结构，再决定如何修复。
