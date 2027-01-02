package moe.ouom.neriplayer.data.local.lyrics

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.data.identity.neteaseSongIdOfLocalCopyOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.lyrics.search.lyricSearchTracks
import moe.ouom.neriplayer.platform.netease.insight.NeteaseTrackInsightSource
import org.json.JSONException
import org.json.JSONObject

/** 在 [lyricsDirectory] 里的歌词缓存中搜，索引也放在那里，跟着它一起算占用、一起清除 */
fun CachedLyricSearch(
    lyricsDirectory: File,
    cachedPlaylistSongs: suspend (List<Long>) -> List<LyricLibrarySong>,
    dispatcher: CoroutineDispatcher = Dispatchers.IO
): CachedLyricSearch = CachedLyricSearch(
    NeteaseLyricCache(lyricsDirectory), { LyricSearchIndex.open(File(lyricsDirectory, INDEX_DIRECTORY)) }, cachedPlaylistSongs, dispatcher
)

private const val INDEX_DIRECTORY = "search"

/** 这首歌在网易云的编号，从网易云下载的本地文件也认得出来 */
fun SongItem.neteaseLyricId(): Long? = NeteaseTrackInsightSource.subjectOf(this) ?: neteaseSongIdOfLocalCopyOrNull()

/** 安卓的歌词缓存只按网易云编号存 */
internal fun SongItem.savedLyricKey(): String? = neteaseLyricId()?.let { neteaseLyricKey(it.toString()) }

/** 播放时按网易云编号缓存下来的歌词文件，内容是接口原样返回的 */
internal class NeteaseLyricCache(private val directory: File) : SavedLyrics {
    /** 新写入或删除文件都会改变目录的修改时间 */
    override suspend fun revision(): Long = directory.lastModified()

    /** 目录列不出来时为空 */
    override suspend fun all(): List<SavedLyric>? = directory.listFiles { file -> FILE_NAME.matches(file.name) }?.map { file ->
        SavedLyric(neteaseLyricKey(songIdOf(file)), file.lastModified()) { tracks(file) }
    }

    override suspend fun tracksFor(song: SongItem, key: String): List<List<String>> = try {
        val file = File(directory, "$FILE_PREFIX${neteaseIdOfKey(key)}$FILE_SUFFIX")
        tracks(file, lyric = song.storedLyric() == null, translation = song.storedTranslation() == null)
    } catch (_: IOException) {
        emptyList()
    }

    private fun songIdOf(file: File): String = file.name.substring(FILE_PREFIX.length, file.name.length - FILE_SUFFIX.length)

    /** 内容坏掉的当作没有歌词，读不出来的抛 [IOException]，下次再读 */
    private fun tracks(file: File, lyric: Boolean = true, translation: Boolean = true): List<List<String>> = try {
        val reply = JSONObject(file.readText())
        // 逐字歌词解析起来慢得多，文字和普通歌词是一样的
        lyricSearchTracks(
            if (lyric) reply.lyricOf("lrc") ?: reply.lyricOf("yrc") else null,
            if (translation) reply.lyricOf("tlyric") ?: reply.lyricOf("ytlrc") else null
        )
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
