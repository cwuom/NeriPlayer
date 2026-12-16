package moe.ouom.neriplayer.data.local.database.store.stats

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.insight.MoodListeningInsights
import moe.ouom.neriplayer.data.stats.insight.summarizeMoodListening

/** 用与统计页相同的时段口径取出收听量，再和情绪记录对上。 */
internal suspend fun NeriUserDataDatabase.readMoodListening(
    query: PlaybackStatsQuery,
    preferred: InsightSource,
    trackLimit: Int
): MoodListeningInsights = withTransaction {
    val dao = playbackStatsDao()
    if (!dao.hasStats()) return@withTransaction MoodListeningInsights()
    val sql = PlaybackStatsSqlQuery(query, dao.hasBuckets(), dao.hasLegacyStats())
    val rows = trackInsightDao().queryMoodListening(
        SimpleSQLiteQuery(
            "SELECT i.identity_key, i.source, COALESCE(i.moods, '') AS moods, i.tags, s.total_listen_ms AS listen_ms " +
                "FROM (${sql.filteredTracksSql()}) s JOIN track_insight i ON i.identity_key = s.identity_key",
            sql.filteredArguments().toTypedArray()
        )
    )
    summarizeMoodListening(rows, preferred, dao.querySummary(sql.summary()).trackCount.toInt(), trackLimit)
}
