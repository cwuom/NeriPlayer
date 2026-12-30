package moe.ouom.neriplayer.engine.download

import moe.ouom.neriplayer.core.download.naming.DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE
import moe.ouom.neriplayer.core.download.naming.boundManagedDownloadFileName
import moe.ouom.neriplayer.core.download.naming.normalizeManagedDownloadAlbumName
import moe.ouom.neriplayer.core.download.naming.renderManagedDownloadBaseName
import moe.ouom.neriplayer.data.local.playlist.artist.splitLocalArtistNames
import moe.ouom.neriplayer.lyrics.embedded.NERI_ORIGINAL_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.NERI_ROMANIZED_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.STANDARD_TRANSLATED_LYRICS_METADATA_KEY
import moe.ouom.neriplayer.lyrics.embedded.mergeLyricsForExternalPlayers

/** 一首歌里会写进文件名和标签的内容 */
data class DownloadText(
    val title: String,
    val artist: String,
    val album: String,
    val source: String,
    val songId: String,
    val partId: String,
    val identity: String
)

/** 用安卓的规则给下载的文件起名、准备标签 */
object DownloadFiles {
    const val DEFAULT_TEMPLATE = DEFAULT_DOWNLOAD_FILE_NAME_TEMPLATE

    fun name(text: DownloadText, template: String, extension: String): String {
        val base = renderManagedDownloadBaseName(
            title = text.title, artist = text.artist, album = normalizeManagedDownloadAlbumName(text.album).orEmpty(), source = text.source,
            songId = text.songId, audioId = text.songId, subAudioId = text.partId, template = template
        )
        // 点开头的文件在“文件”应用里看不见
        val visible = if (base.startsWith('.')) "_" + base.drop(1) else base
        return boundManagedDownloadFileName("$visible.$extension")
    }

    /** 标签名和值，安卓装着同一首时也认得出来 */
    fun tags(text: DownloadText, lyric: String, translation: String, romanization: String): List<Pair<String, String>> = listOf(
        "TITLE" to text.title,
        "ARTIST" to text.artist,
        "ALBUM" to normalizeManagedDownloadAlbumName(text.album).orEmpty(),
        // 合作曲不写：照抄几位歌手会被当成另一张专辑，只写第一位又可能是客串的，安卓那边就不会再去查对的了
        "ALBUMARTIST" to splitLocalArtistNames(text.artist, "").singleOrNull().orEmpty(),
        "NERI_STABLE_KEY" to text.identity
    ).plus(lyricTags(lyric, translation, romanization)).filter { it.second.isNotBlank() }

    /** 只有歌词的那几项。没有的留空，写的时候把文件里原来的去掉 */
    fun lyricTags(lyric: String, translation: String, romanization: String): List<Pair<String, String>> = listOf(
        "LYRICS" to mergeLyricsForExternalPlayers(lyric, translation).orEmpty(),
        NERI_ORIGINAL_LYRICS_METADATA_KEY to lyric,
        STANDARD_TRANSLATED_LYRICS_METADATA_KEY to translation,
        NERI_ROMANIZED_LYRICS_METADATA_KEY to romanization
    )
}
