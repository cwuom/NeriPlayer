package moe.ouom.neriplayer.data.stats.history

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.database.store.stats.PlaybackStatsRoomStore
import moe.ouom.neriplayer.data.local.database.store.stats.readHistoryDays
import moe.ouom.neriplayer.data.local.database.store.stats.readHistoryRanks
import moe.ouom.neriplayer.data.local.database.store.stats.readHistoryRecords
import moe.ouom.neriplayer.data.local.database.store.stats.readHistoryTracks
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsRank

/** 某一天听过的一首歌。[track] 里的数字是这首歌的总数，这一天的在外面 */
data class PlaybackRecord(
    val day: String, val track: TrackStat, val listenMs: Long, val playCount: Long, val firstAt: Long, val lastAt: Long
)

/** [day] 是当地日期，形如 `2026-12-23` */
data class PlaybackDay(val day: String, val trackCount: Long, val listenMs: Long, val playCount: Long)

/** [offset] 从 0 开始 */
data class PlaybackHistorySlice(val offset: Int, val limit: Int) {
    init {
        require(offset >= 0 && limit in 1..MAX_ROWS)
    }

    companion object {
        const val MAX_ROWS = 1_001
    }
}

/** 一段一段地读收听记录。汇总都由数据库算，不会把整个历史读进内存 */
class PlaybackHistoryReader internal constructor(
    private val store: PlaybackStatsRoomStore, private val awaitReady: suspend () -> Unit
) {
    suspend fun tracks(query: PlaybackStatsQuery, slice: PlaybackHistorySlice): List<TrackStat> =
        read { readHistoryTracks(query, slice) }

    /** 只有写明了日期的收听，最近的在前。升级前没有按天记的那部分不在里面 */
    suspend fun records(query: PlaybackStatsQuery, slice: PlaybackHistorySlice): List<PlaybackRecord> =
        read { readHistoryRecords(query, slice) }

    suspend fun days(query: PlaybackStatsQuery, slice: PlaybackHistorySlice): List<PlaybackDay> =
        read { readHistoryDays(query, slice) }

    suspend fun artists(query: PlaybackStatsQuery, slice: PlaybackHistorySlice): List<PlaybackStatsRank> =
        read { readHistoryRanks(query, slice, artist = true) }

    suspend fun albums(query: PlaybackStatsQuery, slice: PlaybackHistorySlice): List<PlaybackStatsRank> =
        read { readHistoryRanks(query, slice, artist = false) }

    private suspend fun <T> read(action: suspend PlaybackStatsRoomStore.() -> T): T = withContext(Dispatchers.IO) {
        awaitReady()
        store.action()
    }
}
