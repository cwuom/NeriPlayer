package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.lyrics.parser.parseNeteaseLyricsAuto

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

/**
 * 没有原文时模组补上的歌词不是 CC 字幕，翻译和默认偏移不能再跟着 CC 走。
 * [cacheGeneration] 是开始读原文时的缓存代次，模组可能很久才回答，那时来源也许已经换过
 */
internal suspend fun List<LyricEntry>.originalChangedByMods(
    mods: ModAudioProvider?,
    song: SongItem,
    cacheGeneration: Long
): List<LyricEntry> {
    val changed = changedByMods(mods, song, ModLyricKind.Original)
    if (isEmpty() && changed.isNotEmpty()) {
        PlayerLyricsProvider.publishBiliOriginalSource(song, cacheGeneration, subtitles = null, lyrics = changed)
    }
    return changed
}
