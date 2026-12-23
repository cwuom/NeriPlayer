package moe.ouom.neriplayer.core.player.integration.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.metadata.peekResolvedServerLyricSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.output.LyriconLyricsLoader

internal interface LyriconLyricsPlayerHost {
    suspend fun loadPreferredLyrics(song: SongItem, preference: LyricSourcePreference): PreferredLyricSourceResult?
    suspend fun loadOriginalLyrics(song: SongItem): List<LyricEntry>
    suspend fun loadTranslatedLyrics(song: SongItem): List<LyricEntry>
    fun prefersWordTimedLyrics(): Boolean

    /** 词幕在状态栏上，熄屏时看不到；等到亮屏再往下走 */
    suspend fun awaitVisible()

    /** 给逐行歌词补上逐字时间；没有开启或者对不上时返回 null */
    suspend fun alignedLyrics(
        song: SongItem,
        lyrics: List<LyricEntry>,
        source: LyricSourcePreference?
    ): AlignedLyrics?

    /** 对齐认的是原文，换字形要放在对齐以后 */
    fun inReaderScript(lyrics: List<LyricEntry>): List<LyricEntry> = lyrics
}

internal object PlayerManagerLyriconLyricsLoader :
    LyriconLyricsLoader by PlayerLyriconLyricsLoader(PlayerManagerLyriconLyricsHostPort)

internal class PlayerLyriconLyricsLoader(private val host: LyriconLyricsPlayerHost) : LyriconLyricsLoader {
    override suspend fun load(
        song: SongItem,
        preferredSource: LyricSourcePreference,
        publish: (List<LyricEntry>, List<LyricEntry>, LyricSourcePreference?) -> Unit,
    ) {
        val preferred = host.loadPreferredLyrics(song, preferredSource)
        val lyrics = try {
            preferred?.lyrics ?: host.loadOriginalLyrics(song)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!song.isServerSong()) throw error
            // The playback page owns retry feedback. A server outage must not crash this output job.
            return
        }
        val resolvedSource = preferred?.source
            ?: peekResolvedServerLyricSource(song, host.prefersWordTimedLyrics())
        currentCoroutineContext().ensureActive()
        val translatedLyrics = host.inReaderScript(preferred?.translatedLyrics ?: host.loadTranslatedLyrics(song))
        currentCoroutineContext().ensureActive()
        publish(host.inReaderScript(lyrics), translatedLyrics, resolvedSource)
        host.awaitVisible()
        host.alignedLyrics(song, lyrics, resolvedSource)?.let { aligned ->
            publish(host.inReaderScript(aligned.lyrics), aligned.follow(translatedLyrics), resolvedSource)
        }
    }
}
