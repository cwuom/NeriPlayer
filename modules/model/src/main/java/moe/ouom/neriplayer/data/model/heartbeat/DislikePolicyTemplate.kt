package moe.ouom.neriplayer.data.model.heartbeat

import kotlinx.serialization.Serializable

data class DislikeDisplay(
    val title: String? = null,
    val subtitle: String? = null,
    val coverUrl: String? = null,
)

@Serializable
data class DislikePolicyTemplate(
    val permanent: Boolean = true,
    val suppressCount: Int? = null,
    val blockDays: Int? = null,
) {
    fun normalized(): DislikePolicyTemplate {
        if (permanent) return DEFAULT
        val count = suppressCount?.takeIf { it > 0 }?.coerceIn(MIN_SUPPRESS_COUNT, MAX_SUPPRESS_COUNT)
        val days = blockDays?.takeIf { it > 0 }?.coerceIn(MIN_BLOCK_DAYS, MAX_BLOCK_DAYS)
        return if (count == null && days == null) DEFAULT else copy(suppressCount = count, blockDays = days)
    }

    fun newEntry(key: String, kind: DislikeKind, nowMs: Long, display: DislikeDisplay?): DislikeEntry =
        applyTo(
            DislikeEntry(
                key = key,
                kind = kind,
                createdAtMs = nowMs,
                title = display?.title,
                subtitle = display?.subtitle,
                coverUrl = display?.coverUrl,
            ),
            nowMs,
        )

    fun applyTo(entry: DislikeEntry, nowMs: Long): DislikeEntry {
        val policy = normalized()
        return entry.copy(
            permanent = policy.permanent,
            suppressCount = policy.suppressCount,
            suppressUsed = 0,
            blockUntilMs = policy.blockDays?.let { days ->
                val durationMs = days * MILLIS_PER_DAY
                nowMs.coerceAtMost(Long.MAX_VALUE - durationMs) + durationMs
            },
            exhaustedAtMs = null,
            updatedAtMs = nowMs,
        )
    }

    companion object {
        val DEFAULT = DislikePolicyTemplate(permanent = true)
        const val MIN_SUPPRESS_COUNT = 1
        const val MAX_SUPPRESS_COUNT = 10
        const val MIN_BLOCK_DAYS = 1
        const val MAX_BLOCK_DAYS = 90

        fun fromEntry(entry: DislikeEntry, nowMs: Long): DislikePolicyTemplate {
            if (entry.permanent || (entry.suppressCount == null && entry.blockUntilMs == null)) return DEFAULT
            val remainingDays = entry.blockUntilMs?.let { deadline ->
                if (deadline <= nowMs) return@let MIN_BLOCK_DAYS
                val remainingMs = (deadline - nowMs).takeIf { it > 0L } ?: Long.MAX_VALUE
                ((remainingMs - 1L) / MILLIS_PER_DAY + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
            return DislikePolicyTemplate(false, entry.suppressCount, remainingDays)
        }
    }
}
