package moe.ouom.neriplayer.core.mod.data

import android.content.Context
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.ltw.PlayerListenTogetherSongMapper
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.identity.toSyncableRemoteSongOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.stats.PlaybackStatsQuery
import moe.ouom.neriplayer.data.stats.PlaybackStatsRank
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.stats.PlaybackStatsSort
import moe.ouom.neriplayer.data.stats.history.PlaybackHistorySlice
import moe.ouom.neriplayer.data.stats.report.toStatsTimeRange
import moe.ouom.neriplayer.data.stats.toPlaybackStatsSongItem
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.data.ModHistory
import moe.ouom.neriplayer.mod.broker.data.ModHistoryOrder
import moe.ouom.neriplayer.mod.broker.data.ModHistoryQuery
import moe.ouom.neriplayer.mod.broker.data.ModHistorySummary
import moe.ouom.neriplayer.mod.broker.data.ModPlayedDay
import moe.ouom.neriplayer.mod.broker.data.ModPlayedGroup
import moe.ouom.neriplayer.mod.broker.data.ModPlayedSong
import moe.ouom.neriplayer.mod.broker.data.ModPlays

/** 应用自己的收听统计，和统计页看到的是同一份数字 */
internal class StatsModHistory(
    private val context: Context, private val zone: () -> ZoneId = ZoneId::systemDefault, repository: () -> PlaybackStatsRepository
) : ModHistory {
    private val stats by lazy(repository)

    override suspend fun summary(query: ModHistoryQuery): ModHistorySummary {
        val range = query.toStats()
        val insights = stats.readInsights(range, rankLimit = 1)
        return ModHistorySummary(
            songs = insights.summary.trackCount, artists = insights.artistCount, albums = insights.albumCount,
            plays = insights.summary.totalPlayCount, listenMs = insights.summary.totalListenMs, activeDays = insights.activeDays,
            firstAt = insights.earliestListenAt, weekdays = insights.weekdayListenMs, hours = stats.readHourlyListening(range),
            undated = insights.hasUndatedActivity
        )
    }

    override suspend fun records(query: ModHistoryQuery): List<ModPlayedSong> = withContext(Dispatchers.IO) {
        stats.history.records(query.toStats(), query.slice()).map {
            ModPlayedSong(it.track.toSong(), ModPlays(it.playCount, it.listenMs, it.firstAt, it.lastAt), it.day)
        }
    }

    override suspend fun songs(query: ModHistoryQuery): List<ModPlayedSong> = withContext(Dispatchers.IO) {
        stats.history.tracks(query.toStats(), query.slice()).map { ModPlayedSong(it.toSong(), it.plays()) }
    }

    override suspend fun artists(query: ModHistoryQuery): List<ModPlayedGroup> =
        stats.history.artists(query.toStats(), query.slice()).map { it.asGroup() }

    override suspend fun albums(query: ModHistoryQuery): List<ModPlayedGroup> =
        stats.history.albums(query.toStats(), query.slice()).map { it.asGroup() }

    override suspend fun days(query: ModHistoryQuery): List<ModPlayedDay> =
        stats.history.days(query.toStats(), query.slice()).map { ModPlayedDay(it.day, it.trackCount, it.playCount, it.listenMs) }

    override suspend fun of(songs: List<SongItem>): List<ModPlays?> {
        val keys = songs.map(SongItem::stableKey)
        val known = stats.getStatsForTracks(keys)
        return keys.map { known[it]?.plays() }
    }

    private fun ModHistoryQuery.slice() = PlaybackHistorySlice(after, limit)

    private fun ModHistoryQuery.toStats(): PlaybackStatsQuery {
        val sort = when (order) {
            ModHistoryOrder.Plays -> PlaybackStatsSort.PLAY_COUNT
            ModHistoryOrder.Time -> PlaybackStatsSort.LISTEN_TIME
            ModHistoryOrder.Recent -> PlaybackStatsSort.RECENT
            ModHistoryOrder.First -> PlaybackStatsSort.FIRST_PLAYED
        }
        if (from == null && to == null) return PlaybackStatsQuery(sort = sort)
        val zone = zone()
        val days = (from ?: EARLIEST).coerceIn(EARLIEST, LATEST)..(to ?: LATEST).coerceIn(EARLIEST, LATEST)
        return PlaybackStatsQuery(sort = sort, range = days.toStatsTimeRange(zone), rangeZone = zone)
    }

    private fun TrackStat.plays() = ModPlays(playCount.toLong(), totalListenMs, firstPlayedAt, lastPlayedAt)

    private fun PlaybackStatsRank.asGroup() = ModPlayedGroup(name, trackCount, totalPlayCount, totalListenMs, coverUrl)

    /** 放的是下载好的文件时，统计里记的是文件。交给模组的是它原来那首歌，应用播放时自己会用下载好的 */
    private fun TrackStat.toSong(): SongItem {
        val song = toPlaybackStatsSongItem().copy(sourceStableKey = identityKey)
        val original = song.toSyncableRemoteSongOrNull(context) ?: song
        return with(PlayerListenTogetherSongMapper) {
            when (ModSongs.sourceOf(original)) {
                ModSongs.SOURCE_YOUTUBE -> original.copy(channelId = ListenTogetherChannels.YOUTUBE_MUSIC, audioId = original.resolvedAudioId())
                // 是第几个分 P 只写在专辑里，丢了的话同一个视频的几个分 P 就分不开了
                ModSongs.SOURCE_BILIBILI -> original.copy(
                    channelId = ListenTogetherChannels.BILIBILI, audioId = original.resolvedAudioId(), subAudioId = original.resolvedSubAudioId()
                )
                else -> original
            }
        }
    }

    private companion object {
        val EARLIEST: LocalDate = LocalDate.of(1970, 1, 2)
        val LATEST: LocalDate = LocalDate.of(9999, 1, 1)
    }
}
