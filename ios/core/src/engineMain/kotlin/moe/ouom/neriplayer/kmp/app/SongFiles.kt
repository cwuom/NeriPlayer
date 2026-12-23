package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.engine.download.DownloadFiles
import moe.ouom.neriplayer.engine.download.DownloadText
import moe.ouom.neriplayer.kmp.library.ShownLabels
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.runCatchingApi

/** 写进音频文件的一项标签 */
data class FileTag(val name: String, val value: String)

/** 下载的文件叫什么名字、里面写什么，和安卓用同一套规则 */
class SongFiles internal constructor(private val lyrics: LyricsRepository) {
    val defaultTemplate: String get() = DownloadFiles.DEFAULT_TEMPLATE

    /** 模板里能用的占位符 */
    val placeholders: List<String> = listOf("%title%", "%artist%", "%album%", "%source%", "%id%", "%subAudioId%")

    fun fileName(song: Song, template: String, extension: String): String = DownloadFiles.name(text(song), template, extension)

    /** 歌词取不到时照样写歌名和歌手 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun tags(song: Song): List<FileTag> = guarded {
        withContext(Dispatchers.Default) {
            val found = runCatchingApi { lyrics.texts(song, null) } ?: LyricTexts("", "", "")
            DownloadFiles.tags(text(song), found.lyric, found.translation, found.romanization).map { (name, value) -> FileTag(name, value) }
        }
    }

    /** 改过的歌词写回文件用。没有翻译或音译时那一项是空的，表示把文件里原来的去掉；第一项也可以单独存成 .lrc */
    fun lyricTags(texts: LyricTexts): List<FileTag> =
        DownloadFiles.lyricTags(texts.lyric, texts.translation, texts.romanization).map { (name, value) -> FileTag(name, value) }

    private fun text(shown: Song): DownloadText {
        val song = ShownLabels.original(shown)
        return DownloadText(
            title = song.title, artist = song.artist, album = song.album,
            source = when (song.platform) {
                Platform.YOUTUBE -> "youtubeMusic"
                else -> song.platform.name.lowercase()
            },
            songId = song.id, partId = song.partId.takeIf { it > 0 }?.toString().orEmpty(), identity = SongMapping.identityKey(song)
        )
    }
}
