package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry

internal const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L

/**
 * 行内策略标签用到的文案。
 *
 * 为什么把文案抽成参数而不是直接 `stringResource`：本文件是纯逻辑，
 * 一旦引入 Compose 运行时，排序与标签测试就要跑 Robolectric，得不偿失。
 * 由 UI 层用资源构造一个实例传进来，测试则传固定文本，
 * 两边共用同一套格式化逻辑，不会出现「测过的和跑的不是同一段代码」。
 */
internal data class PolicyLabelStrings(
    val permanent: String,
    val suppressFormat: String,
    val blockFormat: String,
    val separator: String,
)

/**
 * 行内策略标签。
 *
 * 纯文字、用分隔符连接，与定稿的「抑制5次·拉黑5天」一致：
 * - 永久拉黑最优先，其余策略不展示
 * - 日期已过期时不展示这一档，避免显示「拉黑0天」
 * - 剩余时间不足一天时向上取整，防止「还剩一秒」显示成「拉黑0天」
 */
internal fun policyLabelOf(
    entry: DislikeEntry,
    nowMs: Long,
    strings: PolicyLabelStrings,
): String {
    if (entry.permanent) return strings.permanent
    val parts = buildList {
        entry.suppressCount?.let { add(strings.suppressFormat.format(it)) }
        remainingDays(entry, nowMs)?.let { add(strings.blockFormat.format(it)) }
    }
    return parts.joinToString(strings.separator)
}

/** 剩余拉黑天数；未设置或已过期返回 null，表示这一档不参与展示。 */
internal fun remainingDays(entry: DislikeEntry, nowMs: Long): Int? {
    val until = entry.blockUntilMs ?: return null
    val remainingMs = until - nowMs
    if (remainingMs <= 0L) return null
    // 向上取整：还剩一小时也应该显示「拉黑1天」，而不是 0
    val days = ((remainingMs + MILLIS_PER_DAY - 1) / MILLIS_PER_DAY).toInt()
    return days.coerceAtLeast(1)
}