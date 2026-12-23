package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto
import moe.ouom.neriplayer.lyrics.parser.toEditableLyricsText

/** 自建服务器和模组歌曲自带的歌词；都没有时由调用方去各歌词平台匹配 */
internal suspend fun loadExternalCatalogLyrics(song: SongItem): ServerLyricsResult {
    val repositories = PlayerDependencies.repositories
    if (song.isServerSong()) return ServerLyricsResult(repositories.subsonicRepository?.lyrics(song).orEmpty())
    val lyrics = repositories.modAudio?.lyrics(song) ?: return ServerLyricsResult(emptyList())
    return ServerLyricsResult(
        lyrics = parseNeteaseLyricsAuto(lyrics.lyric),
        translatedLyrics = lyrics.translated?.let(::parseNeteaseLyricsAuto).orEmpty(),
        romanizedLyrics = lyrics.romanized?.let(::parseNeteaseLyricsAuto).orEmpty()
    )
}

/** 交给订阅了歌词的模组改写；没有订阅者时原样返回，不做任何转换 */
internal suspend fun List<LyricEntry>.changedByMods(
    mods: ModAudioProvider?,
    song: SongItem,
    kind: ModLyricKind
): List<LyricEntry> {
    if (mods == null || !mods.changesLyrics) return this
    val text = toOneFormatText()
    val changed = mods.changeLyrics(song, kind, text)
    return if (changed == null || changed == text) this else parseNeteaseLyricsAuto(changed)
}

/** 解析器只要看到一行逐字歌词就按逐字格式读，普通时间标签的行会被丢掉，所以整首写成同一种格式 */
internal fun List<LyricEntry>.toOneFormatText(): String {
    if (none { !it.words.isNullOrEmpty() }) return toEditableLyricsText()
    return joinToString("\n") { line ->
        if (line.words.isNullOrEmpty()) "[${line.startTimeMs},${(line.endTimeMs - line.startTimeMs).coerceAtLeast(0L)}]${line.text}"
        else listOf(line).toEditableLyricsText()
    }
}
