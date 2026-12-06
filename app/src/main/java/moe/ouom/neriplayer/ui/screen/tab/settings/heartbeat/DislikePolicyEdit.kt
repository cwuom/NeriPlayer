package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry

/** 抑制次数可调范围，与 `DislikedSongRepository` 的常量同值。 */
internal const val MIN_SUPPRESS_COUNT = 1
internal const val MAX_SUPPRESS_COUNT = 10

/** 日期拉黑可调范围（天）。 */
internal const val MIN_BLOCK_DAYS = 1
internal const val MAX_BLOCK_DAYS = 60

/**
 * 永久拉黑的开与关。
 *
 * 打开时清空抑制次数与日期：三者互斥，同时存在会让「到底为什么被拦」
 * 变得无法解释；关闭时只留下 `permanent = false`，其余策略保持清空状态，
 * 由用户自己重新勾选。
 */
internal fun applyPermanentPolicy(
    entry: DislikeEntry,
    enabled: Boolean,
    nowMs: Long,
): DislikeEntry = if (enabled) {
    entry.copy(
        permanent = true,
        suppressCount = null,
        blockUntilMs = null,
        updatedAtMs = nowMs,
    )
} else {
    entry.copy(permanent = false, updatedAtMs = nowMs)
}

/**
 * 抑制次数的开与关。
 *
 * 打开时立即取消永久拉黑——这就是用户说的「永久与抑制不能同时勾」；
 * 日期拉黑保持不动，两者可以共存。关闭时只清空次数，`suppressUsed` 保留，
 * 用户重新开启后不必从头计数。
 */
internal fun applySuppressPolicy(
    entry: DislikeEntry,
    enabled: Boolean,
    count: Int,
    nowMs: Long,
): DislikeEntry = if (enabled) {
    entry.copy(
        permanent = false,
        suppressCount = count.coerceIn(MIN_SUPPRESS_COUNT, MAX_SUPPRESS_COUNT),
        updatedAtMs = nowMs,
    )
} else {
    entry.copy(suppressCount = null, updatedAtMs = nowMs)
}

/**
 * 日期拉黑的开与关。
 *
 * 打开时从当前时刻起算 N 天；同样会取消永久拉黑，并与抑制次数共存。
 */
internal fun applyDatePolicy(
    entry: DislikeEntry,
    enabled: Boolean,
    days: Int,
    nowMs: Long,
): DislikeEntry = if (enabled) {
    val clampedDays = days.coerceIn(MIN_BLOCK_DAYS, MAX_BLOCK_DAYS)
    entry.copy(
        permanent = false,
        blockUntilMs = nowMs + clampedDays.toLong() * MILLIS_PER_DAY,
        updatedAtMs = nowMs,
    )
} else {
    entry.copy(blockUntilMs = null, updatedAtMs = nowMs)
}

/** 条目当前生效的抑制次数，供详情面板滑杆回显；未启用时取全局默认。 */
internal fun DislikeEntry.currentSuppressForSlider(defaultSuppressCount: Int): Int =
    suppressCount ?: defaultSuppressCount

/** 条目剩余拉黑天数，供详情面板滑杆回显；未启用或已过期时取默认值。 */
internal fun DislikeEntry.currentBlockDaysForSlider(nowMs: Long, fallbackDays: Int): Int =
    remainingDays(this, nowMs) ?: fallbackDays