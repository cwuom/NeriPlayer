package moe.ouom.neriplayer.data.local.lyrics

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.lyrics.search.lyricSearchTracks

/**
 * 歌所在的歌单
 *
 * [source] 和 [id] 合起来认出一个歌单：收藏的在线歌单用收藏里存的平台名，本机歌单用 [LOCAL]。
 * [source] 为空的只有名字，比如播放历史，不能当成歌单打开
 */
data class LyricPlace(val name: String, val source: String? = null, val id: Long = 0L) {
    companion object {
        const val LOCAL = "local"
        const val NETEASE = "netease"
    }
}

/** 曲库里的一首歌，和它所在的歌单 */
data class LyricLibrarySong(val song: SongItem, val place: LyricPlace? = null)

/**
 * 按歌词或译名搜到的一首歌。[excerpt] 是对上的那句，这首歌的歌词没核对过时为空；[sameSong] 为 false 时只有歌名一样
 *
 * [otherName] 是搜到它的那个译名或别名，按歌词搜到的没有
 */
data class LyricHit(
    val song: SongItem,
    val places: List<LyricPlace>,
    val excerpt: LyricExcerpt?,
    val sameSong: Boolean = true,
    val otherName: String? = null
) {
    /** 写在结果里的歌单名，同一首歌在几个歌单里时用先给出的那个，能打开的优先 */
    val playlist: String? get() = (places.firstOrNull { it.source != null } ?: places.firstOrNull())?.name

    /** 是同一首歌，歌词里也确实有这句话 */
    val isCertain: Boolean get() = sameSong && excerpt != null

    /** 再加上 [more] 这些歌单。同一个歌单在收藏和缓存里的名字可能不同，按平台和编号认 */
    internal fun alsoIn(more: List<LyricPlace>): LyricHit =
        copy(places = (places + more).distinctBy { place -> place.source?.let { it to place.id } ?: place.name })
}

/**
 * 搜歌词时要看的全部歌曲。[complete] 为 false 时还有歌没读出来
 *
 * [onlyThese] 表示只在这些歌里找，比如一个歌单里：不去看缓存的其他歌单，这里没有的歌词也不算没人要了
 */
class LyricLibrary(
    songs: Sequence<LyricLibrarySong>,
    internal val complete: Boolean = true,
    internal val onlyThese: Boolean = false
) {
    internal val entries: List<LyricLibraryEntry> = LinkedHashMap<String, LyricLibraryEntry>().apply {
        songs.forEach { item -> getOrPut(item.song.stableKey()) { LyricLibraryEntry(item.song) }.add(item) }
    }.values.toList()
}

internal class LyricLibraryEntry(val song: SongItem) {
    private var places: List<LyricPlace> = emptyList()

    /**
     * 歌词编号，以及带着这份歌词的歌
     *
     * 同一首歌在歌单、下载和播放记录里各存一份，匹配来的歌词可能只在其中一份里，所以每份都要看
     */
    var lyrics: Map<String, SongItem> = emptyMap()
        private set

    fun add(item: LyricLibrarySong) {
        lyricKeysOf(item.song).forEach { key -> if (key !in lyrics) lyrics = lyrics + (key to item.song) }
        item.place?.let { if (it !in places) places = places + it }
    }

    fun toHit(excerpt: LyricExcerpt?, sameSong: Boolean = true) = LyricHit(song, places, excerpt, sameSong)

    fun toHit(otherName: String, sameSinger: Boolean) = LyricHit(song, places, excerpt = null, sameSinger, otherName)
}

/**
 * 下载过的歌和它的在线版本是两首，搜出来却完全一样，只留先给出的那首，几首各自所在的歌单都记在它上面
 *
 * [everyVersion] 用在一个歌单里：看起来一样的几首在列表里各占一行，每首都要留下
 */
fun List<LyricHit>.withoutRepeats(everyVersion: Boolean = false): List<LyricHit> {
    val songs = onePer { it.song.stableKey() }
    return if (everyVersion) songs else songs.onePer { it.song.shownAs() }
}

/** 结果里看得到的歌名和歌手 */
internal fun SongItem.shownAs(): Pair<String, String> = displayName() to displayArtist()

private fun <K> List<LyricHit>.onePer(key: (LyricHit) -> K): List<LyricHit> =
    groupBy(key).values.map { same -> if (same.size == 1) same.first() else same.first().alsoIn(same.drop(1).flatMap { it.places }) }

/**
 * 歌词在索引里的编号：跟着歌曲存的歌词按内容编号，改过就成了另一条；没存原文的，看另外存着的 [SavedLyrics]
 *
 * [String.hashCode] 算过一次就记在字符串里，几千首歌每次搜索都算也不费时间
 */
private fun lyricKeysOf(song: SongItem): List<String> =
    listOfNotNull(storedLyricKey(song.storedLyric().orEmpty(), song.storedTranslation().orEmpty()), song.otherLyricKey())

private fun storedLyricKey(lyric: String, translation: String): String? =
    if (lyric.isBlank() && translation.isBlank()) null
    else "$STORED_KEY_PREFIX${lyric.length}:${lyric.hashCode()}:${translation.hashCode()}"

/** 歌词就存在歌曲里，不用去 [SavedLyrics] 拿 */
internal fun isStoredLyricKey(key: String): Boolean = key.startsWith(STORED_KEY_PREFIX)

private const val STORED_KEY_PREFIX = "t:"

/** 原文和译文哪样没存，播放时就用缓存里的哪样；原文存的是空白表示用户清空过，就都不看了 */
private fun SongItem.otherLyricKey(): String? {
    val lyric = storedLyric()
    val usesCache = lyric == null || lyric.isNotBlank() && storedTranslation() == null
    return if (usesCache) savedLyricKey() else null
}

internal fun SongItem.storedLyric(): String? = matchedLyric ?: originalLyric

internal fun SongItem.storedTranslation(): String? = matchedTranslatedLyric ?: originalTranslatedLyric

internal fun SongItem.storedLyricTracks(): List<List<String>> = lyricSearchTracks(storedLyric(), storedTranslation())

internal fun neteaseLyricKey(songId: String): String = "$NETEASE_KEY_PREFIX$songId"

internal fun neteaseIdOfKey(key: String): Long? =
    key.takeIf { it.startsWith(NETEASE_KEY_PREFIX) }?.removePrefix(NETEASE_KEY_PREFIX)?.toLongOrNull()

private const val NETEASE_KEY_PREFIX = "n:"
