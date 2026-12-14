package moe.ouom.neriplayer.core.player.queue.heartbeat

import moe.ouom.neriplayer.data.model.SongItem

/**
 * 播放队列判定所需的条目字段，由 runtime 从存储模型映射
 */
interface DislikeBlockingRule {
    val key: String
    val target: DislikeTarget
    val suppressCount: Int?
    val suppressUsed: Int
    val blockUntilMs: Long?
    val permanent: Boolean
}

enum class DislikeTarget {
    SONG,
    ARTIST,
}

/** 与模型层 DislikeEntry 使用同一判定规则，缺省策略持续拦截 */
fun DislikeBlockingRule.isBlockingAt(nowMs: Long): Boolean {
    if (permanent) return true
    val withinCount = suppressCount?.let { suppressUsed < it } ?: true
    val withinDate = blockUntilMs?.let { nowMs < it } ?: true
    return withinCount && withinDate
}

/** 按调用方提供的优先顺序返回第一条仍在生效的匹配规则 */
fun <T : DislikeBlockingRule> matchBlockingEntry(
    entries: List<T>,
    song: SongItem,
    nowMs: Long,
): T? = entries.firstOrNull { it.isBlockingAt(nowMs) && it.matchesIdentity(song) }

fun DislikeBlockingRule.matchesIdentity(song: SongItem): Boolean = when (target) {
    DislikeTarget.SONG -> key == HeartbeatSongIdentity.identityKey(song)
    DislikeTarget.ARTIST -> key in song.dislikeArtistKeys()
}
