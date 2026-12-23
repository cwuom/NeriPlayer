package moe.ouom.neriplayer.kmp.library

import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song

/** 手机所在时区当时与 UTC 相差的秒数 */
internal expect fun utcOffsetSeconds(epochMs: Long): Int

/** 按手机当地日期数的天数，1970 年 1 月 1 日是 0 */
internal fun localDay(epochMs: Long): Long = (epochMs + utcOffsetSeconds(epochMs) * 1000L).floorDiv(DAY_MS)

/** 当地这一天开始的时刻。夏令时切换那天零点可能不存在，取实际开始的时刻 */
internal fun localDayStart(epochMs: Long): Long {
    val day = localDay(epochMs)
    val midnight = day * DAY_MS
    val first = midnight - utcOffsetSeconds(epochMs) * 1000L
    val second = midnight - utcOffsetSeconds(first) * 1000L
    return listOf(first, second).filter { localDay(it) == day }.minOrNull() ?: first
}

internal class LocalHour(val startsAt: Long, val hour: Int, val durationMs: Long)

/** 把一段时间按当地整点切开 */
internal fun localHours(start: Long, end: Long): List<LocalHour> = buildList {
    var cursor = start
    while (cursor < end) {
        val local = cursor + utcOffsetSeconds(cursor) * 1000L
        val hourStart = cursor - local.mod(HOUR_MS)
        val next = minOf(end, hourStart + HOUR_MS)
        add(LocalHour(hourStart, (local.mod(DAY_MS) / HOUR_MS).toInt(), next - cursor))
        cursor = next
    }
}

/** 天数写成 `2026-12-23` 这样的日期 */
internal fun localDate(day: Long): String {
    val shifted = day + 719_468
    val era = shifted.floorDiv(146_097L)
    val dayOfEra = shifted - era * 146_097
    val yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
    val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
    val monthIndex = (5 * dayOfYear + 2) / 153
    val month = if (monthIndex < 10) monthIndex + 3 else monthIndex - 9
    val year = yearOfEra + era * 400 + if (month <= 2) 1 else 0
    fun Long.padded(length: Int) = toString().padStart(length, '0')
    return "${year.padded(4)}-${month.padded(2)}-${(dayOfYear - (153 * monthIndex + 2) / 5 + 1).padded(2)}"
}

internal fun dayOfDate(date: String): Long? {
    val (year, month, day) = date.split('-').map { it.toLongOrNull() ?: return null }.takeIf { it.size == 3 } ?: return null
    val shiftedYear = if (month <= 2) year - 1 else year
    val era = shiftedYear.floorDiv(400L)
    val yearOfEra = shiftedYear - era * 400
    val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
    return era * 146_097 + yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear - 719_468
}

private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 24 * HOUR_MS

/** 一段日子，含首尾。天数按手机当地日期数，1970 年 1 月 1 日是 0 */
data class ListeningRange(val first: Long, val last: Long)

/** 歌曲排行按什么排；[FIRST] 是最早听过的在前 */
enum class ListeningOrder { TIME, PLAYS, RECENT, FIRST }

data class ListeningDay(val day: Long, val heardMs: Long)

/** 一首歌从头到尾的收听记录；早期数据没有第一次播放的时间，为 0 */
data class SongRecord(val firstPlayedAt: Long, val lastPlayedAt: Long, val playCount: Int, val heardMs: Long)

data class ListenedSong(val song: Song, val heardMs: Long, val playCount: Int, val lastPlayedAt: Long = 0, val firstPlayedAt: Long = 0)

/** 歌手或专辑的排名 */
data class ListenedGroup(
    val name: String,
    /** 专辑的歌手；歌手排名为空 */
    val artist: String,
    val coverUrl: String?,
    val heardMs: Long,
    val playCount: Int,
    val songCount: Int
)

/** 一段时间的听歌统计。[days] 从早到晚，中间没听歌的日子补零 */
data class ListeningReport(
    val totalMs: Long = 0,
    val playCount: Int = 0,
    val songCount: Int = 0,
    val artistCount: Int = 0,
    val albumCount: Int = 0,
    /** 听过歌的天数 */
    val activeDays: Int = 0,
    /** 截至今天连续听歌的天数，今天还没听时从昨天算起 */
    val streakDays: Int = 0,
    /** 只按听过歌的日子平均 */
    val averageDayMs: Long = 0,
    val averagePlayMs: Long = 0,
    /** 最早一次听歌的时间，只有看全部时才有 */
    val firstPlayedAt: Long? = null,
    val days: List<ListeningDay> = emptyList(),
    /** 周一到周日各听了多久 */
    val weekdays: List<Long> = emptyList(),
    /** 一天二十四小时各听了多久 */
    val hours: List<Long> = emptyList(),
    val songs: List<ListenedSong> = emptyList(),
    val artists: List<ListenedGroup> = emptyList(),
    val albums: List<ListenedGroup> = emptyList()
)

internal class ListeningTotal(val heardMs: Long, val playCount: Int)

internal class ListeningSource(
    val today: Long,
    /** 为空表示全部 */
    val range: ListeningRange?,
    val daily: Map<Long, Long>,
    /** 这段时间的总数，包括已经删掉、榜单里不列的本地文件 */
    val total: ListeningTotal,
    val songs: List<ListenedSong>,
    val hours: List<Long>,
    val firstPlayedAt: Long?
)

internal fun listeningReport(source: ListeningSource, limit: Int, order: ListeningOrder = ListeningOrder.TIME): ListeningReport = with(source) {
    val first = range?.first ?: daily.keys.minOrNull() ?: today
    val last = range?.last ?: today
    val inRange = daily.filterKeys { it in first..last }
    var streak = 0
    var day = if ((daily[today] ?: 0L) > 0L) today else today - 1
    while ((daily[day] ?: 0L) > 0L) {
        streak++
        day--
    }
    val activeDays = inRange.count { it.value > 0 }
    val artists = songs.ranked(order) { song -> song.artistNames().map { groupKey(it) to (it to "") }.filter { it.first !in PLACEHOLDER_ARTISTS } }
    val albums = songs.ranked(order) { song ->
        val owner = song.artistNames().firstOrNull().orEmpty()
        if (song.hasAlbum && groupKey(song.album) !in PLACEHOLDER_ALBUMS) listOf("${groupKey(song.album)}\n${groupKey(owner)}" to (song.album to owner)) else emptyList()
    }
    ListeningReport(
        totalMs = total.heardMs,
        playCount = total.playCount,
        songCount = songs.size,
        artistCount = artists.size,
        albumCount = albums.size,
        activeDays = activeDays,
        streakDays = streak,
        averageDayMs = if (activeDays > 0) inRange.values.sum() / activeDays else 0,
        averagePlayMs = if (total.playCount > 0) total.heardMs / total.playCount else 0,
        firstPlayedAt = firstPlayedAt,
        days = (first..last).map { ListeningDay(it, inRange[it] ?: 0L) },
        // 1970 年 1 月 1 日是星期四
        weekdays = List(7) { index -> inRange.entries.sumOf { (key, value) -> if ((key + 3).mod(7) == index) value else 0L } },
        hours = hours,
        songs = songs.sortedBy(order).take(limit),
        artists = artists.take(limit),
        albums = albums.take(limit)
    )
}

/** 标签缺失时各平台填的占位名字，上了榜没有意义；名单与安卓相同 */
private val PLACEHOLDER_ARTISTS = setOf("unknown", "unknown artist", "未知艺术家", "未知歌手")
private val PLACEHOLDER_ALBUMS = setOf(
    "netease", "bilibili", "youtube music", "youtubemusic", "local files", "local music", "local_files", "__local_files__",
    "qq music", "unknown album", "本地音乐", "本地文件", "未知专辑"
)

/** 传进来时已经按时长排好，次序相同的保持不动 */
private fun List<ListenedSong>.sortedBy(order: ListeningOrder): List<ListenedSong> = when (order) {
    ListeningOrder.TIME -> this
    ListeningOrder.PLAYS -> sortedByDescending { it.playCount }
    ListeningOrder.RECENT -> sortedByDescending { it.lastPlayedAt }
    ListeningOrder.FIRST -> sortedBy { if (it.firstPlayedAt > 0) it.firstPlayedAt else Long.MAX_VALUE }
}

/** [membersOf] 给出一首歌归到哪些组，每组是分组键和要显示的名字、歌手 */
private fun List<ListenedSong>.ranked(order: ListeningOrder, membersOf: (Song) -> List<Pair<String, Pair<String, String>>>): List<ListenedGroup> =
    flatMap { item -> membersOf(item.song).map { (key, label) -> key to (label to item) } }
        .groupBy({ it.first }, { it.second })
        .map { (_, entries) ->
            ListenedGroup(
                name = entries.first().first.first,
                artist = entries.first().first.second,
                coverUrl = entries.firstNotNullOfOrNull { it.second.song.coverUrl },
                heardMs = entries.sumOf { it.second.heardMs },
                playCount = entries.sumOf { it.second.playCount },
                songCount = entries.size
            )
        }
        .sortedWith(
            compareByDescending<ListenedGroup> { if (order == ListeningOrder.PLAYS) it.playCount.toLong() else it.heardMs }
                .thenByDescending { it.heardMs }.thenByDescending { it.playCount }.thenBy { it.name.lowercase() }
        )

/** 资料库里按歌手或专辑归成的一组歌 */
data class LibraryGroup(
    val kind: CollectionKind,
    val name: String,
    /** 专辑的歌手；歌手分组为空 */
    val artist: String,
    val coverUrl: String?,
    val songCount: Int,
    /** 组里最后一首歌加进来的时间 */
    val addedAt: Long = 0
)

/** 文稿目录里的一个文件夹，[path] 是相对路径，根目录为空 */
data class LibraryFolder(val path: String, val name: String, val coverUrl: String?, val songCount: Int, val addedAt: Long)

data class LibraryIndex(
    val songs: List<Song> = emptyList(),
    val artists: List<LibraryGroup> = emptyList(),
    val albums: List<LibraryGroup> = emptyList(),
    val folders: List<LibraryFolder> = emptyList()
)

/** [added] 是每首歌加进来的时间，先后顺序就是列表的顺序 */
internal fun libraryIndex(added: List<Pair<Song, Long>>): LibraryIndex = LibraryIndex(
    songs = added.map { it.first },
    artists = added.flatMap { (song, at) -> song.artistNames().map { Triple(it, song, at) } }
        .groupBy { groupKey(it.first) }
        .map { (_, items) ->
            LibraryGroup(CollectionKind.ARTIST, items.first().first, "", items.firstNotNullOfOrNull { it.second.coverUrl }, items.size, items.maxOf { it.third })
        },
    albums = added.filter { it.first.hasAlbum }
        .groupBy { (song, _) -> groupKey(song.album) to groupKey(song.artistNames().firstOrNull().orEmpty()) }
        .map { (_, items) ->
            val first = items.first().first
            LibraryGroup(
                CollectionKind.ALBUM, first.album, first.artistNames().firstOrNull().orEmpty(),
                items.firstNotNullOfOrNull { it.first.coverUrl }, items.size, items.maxOf { it.second }
            )
        },
    folders = added.filter { it.first.relativePath != null }
        .groupBy { it.first.folderPath }
        .map { (path, items) ->
            LibraryFolder(path, path.substringAfterLast('/'), items.firstNotNullOfOrNull { it.first.coverUrl }, items.size, items.maxOf { it.second })
        }
)

internal val Song.folderPath: String get() = relativePath.orEmpty().substringBeforeLast('/', "")

internal fun List<Song>.inGroup(kind: CollectionKind, name: String, artist: String): List<Song> = when (kind) {
    CollectionKind.ARTIST -> filter { song -> song.artistNames().any { groupKey(it) == groupKey(name) } }
    else -> filter {
        it.hasAlbum && groupKey(it.album) == groupKey(name) && groupKey(it.artistNames().firstOrNull().orEmpty()) == groupKey(artist)
    }
}

/** 这组歌在平台上对应的歌手或专辑主页；只有网易云和自建服务器的歌带着标识 */
internal fun List<Song>.platformPage(kind: CollectionKind, name: String): CollectionRef? = firstNotNullOfOrNull { song ->
    val id = when {
        song.platform != Platform.NETEASE && song.platform != Platform.SUBSONIC -> null
        kind == CollectionKind.ARTIST -> song.artists.firstOrNull { groupKey(it.name) == groupKey(name) }?.id
        else -> song.albumId
    }
    id?.takeIf { it.isNotEmpty() && it != "0" }?.let {
        CollectionRef(song.platform, kind, it, name, coverUrl = if (kind == CollectionKind.ALBUM) song.coverUrl else null)
    }
}

/** B 站的 album 是视频标题，不算专辑 */
private val Song.hasAlbum: Boolean get() = album.isNotBlank() && platform != Platform.BILIBILI

internal fun Song.artistNames(): List<String> =
    // 只有两边带空格的斜线才分隔歌手，AC/DC 这样的名字不能拆
    artists.map { it.name.trim() }.ifEmpty { artist.split(" / ").map { it.trim() } }.filter { it.isNotEmpty() }.distinct()

private fun groupKey(text: String): String = text.trim().lowercase()
