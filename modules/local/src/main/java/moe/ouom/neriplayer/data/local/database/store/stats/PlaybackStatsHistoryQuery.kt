package moe.ouom.neriplayer.data.local.database.store.stats

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatEntity
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsRank
import moe.ouom.neriplayer.data.stats.PlaybackStatsSort
import moe.ouom.neriplayer.data.stats.history.PlaybackDay
import moe.ouom.neriplayer.data.stats.history.PlaybackHistorySlice
import moe.ouom.neriplayer.data.stats.history.PlaybackRecord

internal suspend fun PlaybackStatsRoomStore.readHistoryTracks(
    query: PlaybackStatsQuery, slice: PlaybackHistorySlice
): List<TrackStat> = database.withTransaction {
    val dao = database.playbackStatsDao()
    val sql = PlaybackStatsSqlQuery(query, dao.hasBuckets(), dao.hasLegacyStats())
    val order = when (query.sort) {
        PlaybackStatsSort.PLAY_COUNT -> "play_count DESC, total_listen_ms DESC, last_played_at DESC"
        PlaybackStatsSort.LISTEN_TIME -> "total_listen_ms DESC, play_count DESC, last_played_at DESC"
        PlaybackStatsSort.RECENT -> "last_played_at DESC"
        // 以前的统计可能没记第一次是什么时候，不知道的排在最后
        PlaybackStatsSort.FIRST_PLAYED -> "first_played_at <= 0, first_played_at ASC"
    }
    dao.queryStats(
        sliceQuery("${sql.filteredTracksSql()} ORDER BY $order, identity_key", sql.filteredArguments(), slice)
    ).map(PlaybackStatEntity::toDomain)
}

internal suspend fun PlaybackStatsRoomStore.readHistoryRecords(
    query: PlaybackStatsQuery, slice: PlaybackHistorySlice
): List<PlaybackRecord> = database.withTransaction {
    val dao = database.playbackStatsDao()
    val sql = PlaybackStatsSqlQuery(query, dao.hasBuckets())
    val rows = dao.queryRecords(
        sliceQuery(
            """
            ${recordsSql()}
            SELECT day, identity_key AS identityKey, totalListenMs, playCount, firstPlayedAt, lastPlayedAt FROM records
            ORDER BY day DESC, lastPlayedAt DESC, identity_key
            """.trimIndent(),
            sql.recordArguments(), slice
        )
    )
    val tracks = readTracks(rows.map { it.identityKey })
    rows.mapNotNull { row ->
        tracks[row.identityKey]?.let {
            PlaybackRecord(row.day, it, row.totalListenMs, row.playCount, row.firstPlayedAt, row.lastPlayedAt)
        }
    }
}

internal suspend fun PlaybackStatsRoomStore.readHistoryDays(
    query: PlaybackStatsQuery, slice: PlaybackHistorySlice
): List<PlaybackDay> = database.withTransaction {
    val dao = database.playbackStatsDao()
    val sql = PlaybackStatsSqlQuery(query, dao.hasBuckets())
    dao.queryDays(
        sliceQuery(
            """
            ${recordsSql()},
            days AS (
                SELECT day, COUNT(*) AS trackCount, SUM(playCount) AS playCount,
                    SUM(totalListenMs >> 32) AS hi, SUM(totalListenMs & 4294967295) AS lo
                FROM records GROUP BY day
            )
            SELECT day, trackCount, playCount, ${saturatedSum()} AS totalListenMs FROM days ORDER BY day DESC
            """.trimIndent(),
            sql.recordArguments(), slice
        )
    ).map { PlaybackDay(it.day, it.trackCount, it.totalListenMs, it.playCount) }
}

internal suspend fun PlaybackStatsRoomStore.readHistoryRanks(
    query: PlaybackStatsQuery, slice: PlaybackHistorySlice, artist: Boolean
): List<PlaybackStatsRank> = database.withTransaction {
    val dao = database.playbackStatsDao()
    val sql = PlaybackStatsSqlQuery(query, dao.hasBuckets(), dao.hasLegacyStats())
    dao.queryRanking(
        insightRankingQuery(
            sql.filteredTracksSql(), sql.filteredArguments(), artist, slice.limit, slice.offset, query.sort
        )
    ).map { it.toRank(totalMs = 0L) }
}

private fun sliceQuery(sql: String, arguments: List<Any>, slice: PlaybackHistorySlice) =
    SimpleSQLiteQuery("$sql LIMIT ? OFFSET ?", (arguments + slice.limit + slice.offset).toTypedArray())

private fun PlaybackStatsSqlQuery.recordArguments(): List<Any> =
    dayBounds + (range.startInclusive ?: Long.MIN_VALUE) + range.endExclusive

/** 没有按天记过的老记录，只有首尾落在同一天的才知道是哪一天 */
private fun recordsSql() = """
    WITH ${dayBucketEventsSql()},
    events AS (
        SELECT day, identity_key, total_listen_ms, play_count, first_played_at, last_played_at FROM day_events
        UNION ALL
        SELECT date(last_played_at / 1000, 'unixepoch', 'localtime') AS day, identity_key, total_listen_ms, play_count,
            first_played_at, last_played_at
        FROM playback_stat s WHERE first_played_at >= MAX(1, ?) AND last_played_at < ?
            AND date(first_played_at / 1000, 'unixepoch', 'localtime') = date(last_played_at / 1000, 'unixepoch', 'localtime')
            AND NOT EXISTS (SELECT 1 FROM playback_stat_bucket b WHERE b.identity_key = s.identity_key)
    ),
    sums AS (
        SELECT e.day, e.identity_key, SUM(MAX(e.play_count, 0)) AS playCount,
            SUM(MAX(e.total_listen_ms, 0) >> 32) AS hi, SUM(MAX(e.total_listen_ms, 0) & 4294967295) AS lo,
            MIN(CASE WHEN e.first_played_at > 0 THEN e.first_played_at ELSE e.last_played_at END) AS firstPlayedAt,
            MAX(e.last_played_at) AS lastPlayedAt
        FROM events e JOIN playback_stat s ON s.identity_key = e.identity_key
        WHERE e.day IS NOT NULL AND (e.total_listen_ms > 0 OR e.play_count > 0)
        GROUP BY e.day, e.identity_key
    ),
    records AS (
        SELECT day, identity_key, playCount, firstPlayedAt, lastPlayedAt, ${saturatedSum()} AS totalListenMs FROM sums
    )
""".trimIndent()
