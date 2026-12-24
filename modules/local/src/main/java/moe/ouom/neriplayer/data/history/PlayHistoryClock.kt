package moe.ouom.neriplayer.data.history

import moe.ouom.neriplayer.data.model.history.PlayedEntry

// 恢复的历史要排在删除之后，删除记录又可能来自时钟偏快的设备，所以历史里会有比现在还晚的时间

internal fun Long.isAheadOfClock(): Boolean = this > System.currentTimeMillis()

/** 到头了就不再加，免得变成负数 */
internal fun Long.nextMoment(): Long = if (this == Long.MAX_VALUE) this else this + 1

/** 刚放的歌要排在最前，历史里有更晚的时间就排到它后面一毫秒。历史从新到旧排好 */
internal fun List<PlayedEntry>.timeForNewPlay(now: Long): Long {
    val newest = firstOrNull()?.playedAt ?: return now
    return if (newest.isAheadOfClock()) maxOf(now, newest.nextMoment()) else now
}

/** 删除时间不能早于被删的歌，不然同步会当成删除之后又听过，把它们留下来 */
internal fun List<PlayedEntry>.timeToDelete(now: Long): Long = maxOf(now, maxOfOrNull { it.playedAt } ?: now)
