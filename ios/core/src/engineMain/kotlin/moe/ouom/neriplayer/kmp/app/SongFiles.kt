package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.engine.download.DownloadFiles
import moe.ouom.neriplayer.engine.download.DownloadText
import moe.ouom.neriplayer.kmp.library.ShownLabels
import moe.ouom.neriplayer.kmp.library.SongMapping
import moe.ouom.neriplayer.kmp.lyrics.LyricSource
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.lyrics.embedded.NERI_ROMANIZED_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.STANDARD_TRANSLATED_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.translatedLyricsMetadataKeys

/** 写进音频文件的一项标签 */
data class FileTag(val name: String, val value: String)

/** 歌词是从哪家来的。各家默认提前多少不一样，断网时改用文件里的那份也要分得出来 */
internal const val LYRIC_SOURCE_TAG = "NERI_LYRICS_SOURCE"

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
            val source = found.source?.takeIf { found.lyric.isNotBlank() }?.let { FileTag(LYRIC_SOURCE_TAG, it.name) }
            DownloadFiles.tags(text(song), found.lyric, found.translation, found.romanization).map { (name, value) -> FileTag(name, value) } + listOfNotNull(source)
        }
    }

    /** 改过的歌词写回文件用，[opened] 是打开编辑器时的样子。第一项也可以单独存成 .lrc */
    @Throws(CancellationException::class)
    suspend fun lyricTags(texts: LyricTexts, opened: LyricTexts?, isMp4: Boolean): List<FileTag> =
        withContext(Dispatchers.Default) { editedLyricTags(texts, opened, isMp4) }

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

/**
 * 改过的歌词写回文件用。
 * 打开时就没读到的翻译和音译，用户没有删过，文件里就算有也不去动
 */
internal fun editedLyricTags(texts: LyricTexts, opened: LyricTexts?, isMp4: Boolean = false): List<FileTag> {
    val untouched = buildSet {
        if (texts.translation.isBlank() && opened?.translation.isNullOrBlank()) addAll(translatedLyricsMetadataKeys)
        if (texts.romanization.isBlank() && opened?.romanization.isNullOrBlank()) add(NERI_ROMANIZED_LYRICS_METADATA_KEY)
    }
    return allLyricTags(texts, isMp4).filter { it.name !in untouched }
}

/** 整份换掉。没有翻译或音译时那一项是空的，表示把文件里原来的去掉 */
internal fun allLyricTags(texts: LyricTexts, isMp4: Boolean): List<FileTag> {
    // 安卓写的翻译还有另外两个名字，只留一份，免得改了这份还剩旧的。M4A 里它读不到带冒号的那个名字，另外两个也要一起改
    val copies = (translatedLyricsMetadataKeys - STANDARD_TRANSLATED_LYRICS_METADATA_KEY).map { it to if (isMp4) texts.translation else "" }
    // 不知道是哪家的就不动文件里原来写的
    val source = listOfNotNull(texts.source?.takeIf { it != LyricSource.FILE }?.let { LYRIC_SOURCE_TAG to it.name })
    return (DownloadFiles.lyricTags(texts.lyric, texts.translation, texts.romanization) + copies + source).map { (name, value) -> FileTag(name, value) }
}
