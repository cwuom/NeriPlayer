package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.data.model.SongItem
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
