package moe.ouom.neriplayer.core.player.integration.lyrics

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class LyriconLyricsPlayerHostTest {
    @Test
    fun `preferred lyrics are published without reading fallback lyrics`() = runTest {
        val requestedSong = SongItem(
            id = 42, name = "song", artist = "artist", album = "album", albumId = 1,
            durationMs = 60_000, coverUrl = null, channelId = "netease", audioId = "42"
        )
        val original = listOf(LyricEntry("original", 0, 1_000))
        val translation = listOf(LyricEntry("translation", 0, 1_000))
        val host = object : LyriconLyricsPlayerHost {
            override suspend fun loadPreferredLyrics(
                song: SongItem,
                preference: LyricSourcePreference
            ): PreferredLyricSourceResult {
                assertSame(requestedSong, song)
                assertEquals(LyricSourcePreference.QqMusic, preference)
                return PreferredLyricSourceResult(original, translation, source = preference)
            }

            override suspend fun loadOriginalLyrics(song: SongItem): List<LyricEntry> =
                error("unexpected fallback to original lyrics")

            override suspend fun loadTranslatedLyrics(song: SongItem): List<LyricEntry> =
                error("unexpected fallback to translated lyrics")

            override fun prefersWordTimedLyrics(): Boolean = error("unexpected source lookup")
        }

        val published = mutableListOf<Triple<List<LyricEntry>, List<LyricEntry>, LyricSourcePreference?>>()
        PlayerLyriconLyricsLoader(host).load(requestedSong, LyricSourcePreference.QqMusic) { lyrics, translated, source ->
            published += Triple(lyrics, translated, source)
        }
        assertEquals(listOf(Triple(original, translation, LyricSourcePreference.QqMusic)), published)
    }

    @Test
    fun `lyrics adapter reads the active timing preference`() {
        assertEquals(PlayerManager.preferWordTimedLyrics, PlayerManagerLyriconLyricsHostPort.prefersWordTimedLyrics())
    }
}
