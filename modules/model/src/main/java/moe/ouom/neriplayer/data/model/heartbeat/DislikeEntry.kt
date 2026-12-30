package moe.ouom.neriplayer.data.model.heartbeat

import kotlinx.serialization.Serializable
import moe.ouom.neriplayer.data.model.DISLIKE_ARTIST_ID_PREFIX
import moe.ouom.neriplayer.data.model.dislikeArtistKey

@Serializable
enum class DislikeKind {
    SONG,
    ARTIST,
}

data class DislikeEntryRevision(
    val key: String,
    val kind: DislikeKind,
    val updatedAtMs: Long,
    val permanent: Boolean,
    val suppressCount: Int?,
    val blockUntilMs: Long?,
)

@Serializable
data class DislikeEntry(
    val key: String,
    val kind: DislikeKind,
    val suppressCount: Int? = null,
    val suppressUsed: Int = 0,
    val blockUntilMs: Long? = null,
    val permanent: Boolean = false,
    val createdAtMs: Long = 0L,
    val exhaustedAtMs: Long? = null,
    val updatedAtMs: Long = 0L,
    val title: String? = null,
    val subtitle: String? = null,
    val coverUrl: String? = null,
) {
    val countExhausted: Boolean get() = suppressCount != null && suppressUsed >= suppressCount

    // 放行提示用额外一次计数持久化，展示次数仍以实际跳过次数为限
    val releaseAnnounced: Boolean get() = suppressCount != null && suppressUsed > suppressCount

    val skippedCount: Int get() = suppressCount?.let { minOf(suppressUsed, it) } ?: suppressUsed

    // 按网易云编号记的歌手，用标记时的名字算出的键，见 SongItem.unnumberedArtistKeys
    val numberedArtistNameKey: String?
        get() = title?.takeIf { kind == DislikeKind.ARTIST && key.startsWith(DISLIKE_ARTIST_ID_PREFIX) && it.isNotBlank() }
            ?.let { dislikeArtistKey(0L, it) }

    // 旧条目可能没有策略，沿用永久拦截
    fun isBlockingAt(nowMs: Long): Boolean =
        permanent || (!countExhausted && (blockUntilMs == null || nowMs < blockUntilMs))

    fun isExhaustedAt(nowMs: Long): Boolean = !isBlockingAt(nowMs)

    fun expiredSinceMs(nowMs: Long): Long? {
        if (isBlockingAt(nowMs)) return null
        val exhaustedSince = exhaustedAtMs.takeIf { countExhausted }
        val expiredDeadline = blockUntilMs?.takeIf { it <= nowMs }
        return when {
            exhaustedSince == null -> expiredDeadline
            expiredDeadline == null -> exhaustedSince
            else -> minOf(exhaustedSince, expiredDeadline)
        }
    }

    // 旧快照没有修改时间时，用首次标记时间参与合并
    fun effectiveUpdatedAtMs(): Long = updatedAtMs.takeIf { it > 0L } ?: createdAtMs

    // 不同设备可能在同一毫秒保存不同策略，计次与编辑草稿都要区分这些修订
    val revision: DislikeEntryRevision
        get() = DislikeEntryRevision(key, kind, effectiveUpdatedAtMs(), permanent, suppressCount, blockUntilMs)

    fun touched(nowMs: Long = System.currentTimeMillis()): DislikeEntry = copy(updatedAtMs = nowMs)
}

internal const val MILLIS_PER_DAY = 24L * 60L * 60L * 1_000L
const val DISLIKE_PURGE_GRACE_MS = 2L * MILLIS_PER_DAY

fun purgeExpiredEntries(entries: List<DislikeEntry>, nowMs: Long): List<DislikeEntry> =
    entries.filterNot { entry ->
        val expiredSince = entry.expiredSinceMs(nowMs) ?: return@filterNot false
        expiredSince <= Long.MAX_VALUE - DISLIKE_PURGE_GRACE_MS && nowMs >= expiredSince + DISLIKE_PURGE_GRACE_MS
    }
