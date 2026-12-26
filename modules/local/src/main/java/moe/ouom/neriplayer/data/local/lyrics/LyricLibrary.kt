package moe.ouom.neriplayer.data.local.lyrics

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.lyrics.search.lyricSearchTracks
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource
import org.json.JSONException
import org.json.JSONObject

/** 曲库里的一首歌，[playlist] 是它所在的歌单名 */
data class LyricLibrarySong(val song: SongItem, val playlist: String?)

/** 按歌词搜到的一首歌。[excerpt] 是对上的那句，平台没给歌词时为空；[sameSong] 为 false 时只有歌名一样 */
data class LyricHit(
    val song: SongItem,
    val playlist: String?,
    val excerpt: LyricExcerpt?,
    val sameSong: Boolean = true
)

/** 搜歌词时要看的全部歌曲。同一首歌在几个歌单里时，只留先给出的那一处 */
class LyricLibrary(songs: Sequence<LyricLibrarySong>) {
    internal val entries: List<LyricLibraryEntry> = songs
        .distinctBy { it.song.stableKey() }
        .map { LyricLibraryEntry(it, lyricKeyOf(it.song)) }
        .toList()
}

internal class LyricLibraryEntry(val item: LyricLibrarySong, val lyricKey: String?) {
    fun toHit(excerpt: LyricExcerpt?, sameSong: Boolean = true) = LyricHit(item.song, item.playlist, excerpt, sameSong)
}

/** 下载过的歌和它的在线版本是两首，搜出来却完全一样，只留先给出的那首 */
fun List<LyricHit>.withoutRepeats(): List<LyricHit> =
    distinctBy { it.song.stableKey() }.distinctBy { it.song.displayName() to it.song.displayArtist() }

/**
 * 歌词在索引里的编号：跟着歌曲存的歌词按内容编号，改过就成了另一条；其余的是按网易云编号缓存的文件
 *
 * [String.hashCode] 算过一次就记在字符串里，几千首歌每次搜索都算也不费时间
 */
private fun lyricKeyOf(song: SongItem): String? {
    val lyric = song.storedLyric()
    if (lyric.isNullOrBlank()) return NeteaseTrackInsightSource.subjectOf(song)?.let(::neteaseLyricKey)
    val translation = song.storedTranslation().orEmpty()
    return "t:${lyric.length}:${lyric.hashCode()}:${translation.hashCode()}"
}

private fun SongItem.storedLyric(): String? = matchedLyric ?: originalLyric

private fun SongItem.storedTranslation(): String? = matchedTranslatedLyric ?: originalTranslatedLyric

internal fun SongItem.storedLyricTracks(): List<List<String>> = lyricSearchTracks(storedLyric(), storedTranslation())

internal fun neteaseLyricKey(songId: Long): String = "$NETEASE_KEY_PREFIX$songId"

internal fun neteaseIdOfKey(key: String): Long? =
    key.takeIf { it.startsWith(NETEASE_KEY_PREFIX) }?.removePrefix(NETEASE_KEY_PREFIX)?.toLongOrNull()

private const val NETEASE_KEY_PREFIX = "n:"

/** 播放时按网易云编号缓存下来的歌词文件，内容是接口原样返回的 */
internal class NeteaseLyricCache(private val directory: File) {
    /** 新写入或删除文件都会改变目录的修改时间 */
    fun revision(): Long = directory.lastModified()

    fun files(): List<File> = directory.listFiles { file -> FILE_NAME.matches(file.name) }.orEmpty().asList()

    fun keyOf(file: File): String = NETEASE_KEY_PREFIX + file.name.substring(FILE_PREFIX.length, file.name.length - FILE_SUFFIX.length)

    fun tracks(songId: Long): List<List<String>> = tracks(File(directory, "$FILE_PREFIX$songId$FILE_SUFFIX"))

    fun tracks(file: File): List<List<String>> = try {
        val reply = JSONObject(file.readText())
        // 逐字歌词解析起来慢得多，文字和普通歌词是一样的
        lyricSearchTracks(
            reply.lyricOf("lrc") ?: reply.lyricOf("yrc"),
            reply.lyricOf("tlyric") ?: reply.lyricOf("ytlrc")
        )
    } catch (_: IOException) {
        emptyList()
    } catch (_: JSONException) {
        emptyList()
    }

    private fun JSONObject.lyricOf(name: String): String? =
        (optJSONObject(name)?.opt("lyric") as? String)?.takeIf { it.isNotBlank() }

    private companion object {
        const val FILE_PREFIX = "netease_"
        const val FILE_SUFFIX = ".json"
        val FILE_NAME = Regex("""netease_\d+\.json""")
    }
}
