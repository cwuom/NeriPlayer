package moe.ouom.neriplayer.core.player.integration.lyrics

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.core.player.lyrics.script.ReaderLyricScript
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.service.lifecycle.ScreenInteractiveMonitor
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics

internal object PlayerManagerLyriconLyricsHostPort : LyriconLyricsPlayerHost {
    override suspend fun loadPreferredLyrics(
        song: SongItem,
        preference: LyricSourcePreference
    ): PreferredLyricSourceResult? = PlayerManager.lyricsLoader.getPreferredLyricSourceResult(song, preference)

    override suspend fun loadOriginalLyrics(song: SongItem): List<LyricEntry> =
        PlayerManager.lyricsLoader.getLyrics(song, skipPreferredSource = true)

    override suspend fun loadTranslatedLyrics(song: SongItem): List<LyricEntry> =
        PlayerManager.lyricsLoader.getTranslatedLyrics(song, skipPreferredSource = true)

    override fun prefersWordTimedLyrics(): Boolean = PlayerManager.preferWordTimedLyrics

    override suspend fun awaitVisible() = ScreenInteractiveMonitor.awaitInteractive()

    override suspend fun alignedLyrics(
        song: SongItem,
        lyrics: List<LyricEntry>,
        source: LyricSourcePreference?
    ): AlignedLyrics? = LyricWordAlignment.alignerOrNull()?.await(song, lyrics) {
        PlayerManager.lyricDefaultOffsets.current.effectiveFor(
            // 等待期间用户可能调过偏移
            PlayerManager.currentSongFlow.value?.takeIf { it.sameIdentityAs(song) } ?: song,
            source,
            isBiliCcSubtitleLyrics = PlayerManager.isBiliCcSubtitleLyricsActive(song)
        )
    }

    override fun inReaderScript(lyrics: List<LyricEntry>): List<LyricEntry> = ReaderLyricScript.convert(lyrics)
}
