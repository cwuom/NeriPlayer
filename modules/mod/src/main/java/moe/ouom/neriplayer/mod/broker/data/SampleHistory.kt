package moe.ouom.neriplayer.mod.broker.data

import java.time.LocalDate
import java.time.ZoneOffset
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.mod.audio.ModSongs

/** 试运行时代替用户真实记录的一份：最近两个月、六首歌，日期从 [today] 往前数 */
internal class SampleHistory(private val today: LocalDate) : ModHistory {
    private class Play(val song: SongItem, val day: LocalDate, val hour: Int, val count: Long) {
        val listenMs get() = count * song.durationMs
        val at get() = day.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    }

    private val library = List(SONGS) { index ->
        SongItem(
            id = FIRST_ID + index, name = "示例歌曲 ${index + 1}", artist = "示例歌手 ${index % ARTISTS + 1}",
            album = "示例专辑 ${index % ALBUMS + 1}", albumId = 0L, durationMs = 180_000L + index * 10_000L, coverUrl = null,
            channelId = ListenTogetherChannels.NETEASE, audioId = (FIRST_ID + index).toString()
        )
    }
    private val plays = List(PLAYS) { Play(library[it * 7 / 3 % SONGS], today.minusDays(it / 2L), 8 + it % 14, 1L + it % 3) }

    private fun plays(query: ModHistoryQuery): List<Play> {
        val days = (query.from ?: LocalDate.MIN)..(query.to ?: LocalDate.MAX)
        return plays.filter { it.day in days }
    }

    override suspend fun summary(query: ModHistoryQuery): ModHistorySummary {
        val plays = plays(query)
        fun listened(slots: Int, slot: (Play) -> Int) =
            LongArray(slots).also { sums -> plays.forEach { sums[slot(it)] += it.listenMs } }.toList()
        return ModHistorySummary(
            songs = plays.songs(),
            artists = plays.distinctBy { it.song.artist }.size.toLong(),
            albums = plays.distinctBy { it.song.album }.size.toLong(),
            plays = plays.count(), listenMs = plays.listened(),
            activeDays = plays.distinctBy { it.day }.size.toLong(), firstAt = plays.minOfOrNull { it.at },
            weekdays = listened(DAYS_OF_WEEK) { it.day.dayOfWeek.value - 1 }, hours = listened(HOURS_OF_DAY) { it.hour }, undated = false
        )
    }

    override suspend fun records(query: ModHistoryQuery): List<ModPlayedSong> =
        plays(query).groupBy { it.day to it.song }.entries.sortedByDescending { (_, plays) -> plays.maxOf(Play::at) }
            .map { (key, plays) -> ModPlayedSong(key.second, plays.total(), key.first.toString()) }.slice(query)

    override suspend fun songs(query: ModHistoryQuery): List<ModPlayedSong> =
        ranked(query, Play::song).map { (song, plays) -> ModPlayedSong(song, plays.total()) }

    override suspend fun artists(query: ModHistoryQuery): List<ModPlayedGroup> = groups(query, SongItem::artist)
    override suspend fun albums(query: ModHistoryQuery): List<ModPlayedGroup> = groups(query, SongItem::album)

    private fun groups(query: ModHistoryQuery, name: (SongItem) -> String): List<ModPlayedGroup> =
        ranked(query) { name(it.song) }.map { (name, plays) -> ModPlayedGroup(name, plays.songs(), plays.count(), plays.listened(), null) }

    private fun <K> ranked(query: ModHistoryQuery, key: (Play) -> K): List<Map.Entry<K, List<Play>>> =
        plays(query).groupBy(key).entries.sortedByDescending { (_, plays) ->
            when (query.order) {
                ModHistoryOrder.Plays -> plays.count()
                ModHistoryOrder.Time -> plays.listened()
                ModHistoryOrder.Recent -> plays.maxOf(Play::at)
                ModHistoryOrder.First -> -plays.minOf(Play::at)
            }
        }.slice(query)

    override suspend fun days(query: ModHistoryQuery): List<ModPlayedDay> =
        plays(query).groupBy { it.day }.toSortedMap(reverseOrder()).map { (day, plays) ->
            ModPlayedDay(day.toString(), plays.songs(), plays.count(), plays.listened())
        }.slice(query)

    /** 示例里的歌按示例答。随便给一首别的也要有结果，听过和没听过两种都要试得出来：编号是双数的算听过 */
    override suspend fun of(songs: List<SongItem>): List<ModPlays?> = songs.map { song ->
        val sample = library.firstOrNull { ModSongs.identity(it) == ModSongs.identity(song) }
            ?: library[Math.floorMod(song.id, SONGS.toLong()).toInt()].takeIf { song.id % 2 == 0L }
        sample?.let { heard -> plays.filter { it.song == heard }.total() }
    }

    private fun List<Play>.songs(): Long = distinctBy { it.song.id }.size.toLong()
    private fun List<Play>.count(): Long = sumOf { it.count }
    private fun List<Play>.listened(): Long = sumOf { it.listenMs }
    private fun List<Play>.total(): ModPlays {
        val times = map(Play::at)
        return ModPlays(count(), listened(), times.min(), times.max())
    }
    private fun <T> List<T>.slice(query: ModHistoryQuery): List<T> = drop(query.after).take(query.limit)

    private companion object {
        const val FIRST_ID = 1_000_000_001L
        const val SONGS = 6
        const val ARTISTS = 3
        const val ALBUMS = 4
        const val PLAYS = 120
        const val DAYS_OF_WEEK = 7
        const val HOURS_OF_DAY = 24
    }
}
