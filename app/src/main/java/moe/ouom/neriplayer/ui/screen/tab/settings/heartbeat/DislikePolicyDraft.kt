package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DISLIKE_PURGE_GRACE_MS
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate

/**
 * 编辑器里的草稿：比 [DislikePolicyTemplate] 多记住「关掉的那一项原来是几」，
 * 用户来回拨开关时数值不会丢。
 *
 * 规则：暂时屏蔽时次数和天数至少开一项；最后一项不允许关掉，
 * 否则保存出来的策略等于永久，和用户看到的「暂时屏蔽」不符。
 */
internal data class DislikePolicyDraft(
    val permanent: Boolean = true,
    val countEnabled: Boolean = true,
    val count: Int = DEFAULT_COUNT,
    val daysEnabled: Boolean = false,
    val days: Int = DEFAULT_DAYS,
) {
    fun toTemplate(): DislikePolicyTemplate = if (permanent) {
        DislikePolicyTemplate.DEFAULT
    } else {
        DislikePolicyTemplate(
            permanent = false,
            suppressCount = count.takeIf { countEnabled },
            blockDays = days.takeIf { daysEnabled },
        ).normalized()
    }

    fun withPermanent(enabled: Boolean): DislikePolicyDraft = when {
        enabled -> copy(permanent = true)
        // 从永久切到暂时、两项又都关着时，默认打开次数，保证草稿始终合法
        !countEnabled && !daysEnabled -> copy(permanent = false, countEnabled = true)
        else -> copy(permanent = false)
    }

    // 暂时屏蔽至少要有一项限制：关掉最后一项时换成另一项，而不是悄悄变成永久
    fun withCountEnabled(enabled: Boolean): DislikePolicyDraft =
        copy(countEnabled = enabled, daysEnabled = daysEnabled || !enabled)

    fun withDaysEnabled(enabled: Boolean): DislikePolicyDraft =
        copy(daysEnabled = enabled, countEnabled = countEnabled || !enabled)

    fun withCount(value: Int): DislikePolicyDraft = copy(
        count = value.coerceIn(DislikePolicyTemplate.MIN_SUPPRESS_COUNT, DislikePolicyTemplate.MAX_SUPPRESS_COUNT),
    )

    fun withDays(value: Int): DislikePolicyDraft = copy(
        days = value.coerceIn(DislikePolicyTemplate.MIN_BLOCK_DAYS, DislikePolicyTemplate.MAX_BLOCK_DAYS),
    )

    companion object {
        const val DEFAULT_COUNT = 3
        const val DEFAULT_DAYS = 7
        val COUNT_PRESETS = listOf(1, 3, 5, 10)
        val DAY_PRESETS = listOf(3, 7, 30, 90)

        fun from(template: DislikePolicyTemplate): DislikePolicyDraft {
            val normalized = template.normalized()
            if (normalized.permanent) return DislikePolicyDraft()
            return DislikePolicyDraft(
                permanent = false,
                countEnabled = normalized.suppressCount != null,
                count = normalized.suppressCount ?: DEFAULT_COUNT,
                daysEnabled = normalized.blockDays != null,
                days = normalized.blockDays ?: DEFAULT_DAYS,
            )
        }

        fun from(entry: DislikeEntry, nowMs: Long): DislikePolicyDraft =
            from(DislikePolicyTemplate.fromEntry(entry, nowMs))
    }
}

/** 剩余天数向上取整：还剩一小时也显示「1 天」，不会出现 0。 */
internal fun remainingDays(untilMs: Long, nowMs: Long): Int {
    val remainingMs = (untilMs - nowMs).coerceAtLeast(0L)
    return ((remainingMs + DAY_MS - 1) / DAY_MS).toInt().coerceAtLeast(1)
}

/**
 * 日期屏蔽已经走过的比例，0..1。
 *
 * 起点取策略最后一次修改的时刻：天数是从那一刻开始算的；
 * 没有可靠起点时返回 null，界面就不画进度。
 */
internal fun dateProgress(entry: DislikeEntry, nowMs: Long): Float? {
    val until = entry.blockUntilMs ?: return null
    val start = entry.effectiveUpdatedAtMs().takeIf { it in 1 until until } ?: return null
    return ((nowMs - start).toFloat() / (until - start).toFloat()).coerceIn(0f, 1f)
}

/** 失效条目还要多少天被自动移出；拿不到失效时刻时返回 null。 */
internal fun daysUntilPurge(entry: DislikeEntry, nowMs: Long): Int? {
    val expiredSince = entry.expiredSinceMs(nowMs) ?: return null
    return remainingDays(expiredSince + DISLIKE_PURGE_GRACE_MS, nowMs)
}

internal const val DAY_MS = 24L * 60L * 60L * 1000L
