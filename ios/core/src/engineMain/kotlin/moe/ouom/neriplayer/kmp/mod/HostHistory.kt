package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.library.ListenedGroup
import moe.ouom.neriplayer.kmp.library.ListenedSong
import moe.ouom.neriplayer.kmp.library.ListeningOrder
import moe.ouom.neriplayer.kmp.library.ListeningRange
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.localDate
import moe.ouom.neriplayer.kmp.library.localDay
import moe.ouom.neriplayer.mod.broker.data.ModHistory
import moe.ouom.neriplayer.mod.broker.data.ModHistoryOrder
import moe.ouom.neriplayer.mod.broker.data.ModHistoryQuery
import moe.ouom.neriplayer.mod.broker.data.ModHistorySummary
import moe.ouom.neriplayer.mod.broker.data.ModPlayedDay
import moe.ouom.neriplayer.mod.broker.data.ModPlayedGroup
import moe.ouom.neriplayer.mod.broker.data.ModPlayedSong
import moe.ouom.neriplayer.mod.broker.data.ModPlays

/** 应用自己的收听统计，和统计页看到的是同一份数字 */
internal class HostHistory(private val stats: ListeningStore, private val songs: SongBridge, private val nowMs: () -> Long) : ModHistory {
    override suspend fun summary(query: ModHistoryQuery): ModHistorySummary = forMods {
        val range = query.range()
        val report = stats.report(range, limit = 0)
        ModHistorySummary(
            songs = report.songCount.toLong(), artists = report.artistCount.toLong(), albums = report.albumCount.toLong(),
            plays = report.playCount.toLong(), listenMs = report.totalMs, activeDays = report.activeDays.toLong(),
            firstAt = stats.firstPlay(range), weekdays = report.weekdays, hours = report.hours,
            // 按天查的时候本来就只算知道日期的
            undated = range == null && stats.hasUndatedListening()
        )
    }

    override suspend fun records(query: ModHistoryQuery): List<ModPlayedSong> = forMods {
        stats.daySongs(query.range(), query.after, query.limit).map { ModPlayedSong(songs.item(it.listened.song), it.listened.plays(), localDate(it.day)) }
    }

    override suspend fun songs(query: ModHistoryQuery): List<ModPlayedSong> = forMods {
        stats.songs(query.range(), query.order(), query.after, query.limit).map { ModPlayedSong(songs.item(it.song), it.plays()) }
    }

    override suspend fun artists(query: ModHistoryQuery): List<ModPlayedGroup> = forMods { stats.artists(query.range(), query.order()).page(query) }

    override suspend fun albums(query: ModHistoryQuery): List<ModPlayedGroup> = forMods { stats.albums(query.range(), query.order()).page(query) }

    override suspend fun days(query: ModHistoryQuery): List<ModPlayedDay> = forMods {
        stats.days(query.range(), query.after, query.limit).map { ModPlayedDay(localDate(it.day), it.songCount.toLong(), it.playCount.toLong(), it.heardMs) }
    }

    override suspend fun of(songs: List<SongItem>): List<ModPlays?> = forMods {
        val found = songs.map { this.songs.song(it) }
        val records = stats.records(found.filterNotNull()).iterator()
        found.map { song -> song?.let { records.next() }?.run { ModPlays(playCount.toLong(), heardMs, firstPlayedAt, lastPlayedAt) } }
    }

    private fun List<ListenedGroup>.page(query: ModHistoryQuery) = drop(query.after).take(query.limit).map {
        ModPlayedGroup(it.name, it.songCount.toLong(), it.playCount.toLong(), it.heardMs, it.coverUrl)
    }

    private fun ListenedSong.plays() = ModPlays(playCount.toLong(), heardMs, firstPlayedAt, lastPlayedAt)

    /** 没写到哪天为止就到今天，和统计页一样 */
    private fun ModHistoryQuery.range(): ListeningRange? {
        val today = localDay(nowMs())
        if (from == null && to == null) return null
        return ListeningRange((from?.toEpochDay() ?: 0L).coerceAtLeast(0L), (to?.toEpochDay() ?: today).coerceAtMost(today))
    }

    private fun ModHistoryQuery.order() = when (order) {
        ModHistoryOrder.Plays -> ListeningOrder.PLAYS
        ModHistoryOrder.Time -> ListeningOrder.TIME
        ModHistoryOrder.Recent -> ListeningOrder.RECENT
        ModHistoryOrder.First -> ListeningOrder.FIRST
    }
}
