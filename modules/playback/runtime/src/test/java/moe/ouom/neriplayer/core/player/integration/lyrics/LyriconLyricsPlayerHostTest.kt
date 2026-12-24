package moe.ouom.neriplayer.core.player.integration.lyrics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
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

            override suspend fun awaitVisible() = Unit

            override suspend fun alignedLyrics(
                song: SongItem,
                lyrics: List<LyricEntry>,
                source: LyricSourcePreference?
            ): AlignedLyrics? = null
        }

        val published = mutableListOf<Triple<List<LyricEntry>, List<LyricEntry>, LyricSourcePreference?>>()
        PlayerLyriconLyricsLoader(host).load(requestedSong, LyricSourcePreference.QqMusic) { lyrics, translated, source ->
            published += Triple(lyrics, translated, source)
        }
        assertEquals(listOf(Triple(original, translation, LyricSourcePreference.QqMusic)), published)
    }

    @Test
    fun `aligned lyrics follow the plain ones once the screen is on`() = runTest {
        val song = SongItem(
            id = 42, name = "song", artist = "artist", album = "album", albumId = 1,
            durationMs = 60_000, coverUrl = null, channelId = "netease", audioId = "42"
        )
        val original = listOf(LyricEntry("original", 0, 1_000))
        val aligned = applyLyricAlignment(
            original,
            LyricAlignment(
                listOf(AlignedLyricLine(0, intArrayOf(8), intArrayOf(400), intArrayOf(900), trusted = true)), 0, true
            ),
            lyricOffsetMs = 0L
        )
        val screenOn = CompletableDeferred<Unit>()
        val host = object : LyriconLyricsPlayerHost {
            override suspend fun awaitVisible() = screenOn.await()
            override suspend fun loadPreferredLyrics(song: SongItem, preference: LyricSourcePreference) = null
            override suspend fun loadOriginalLyrics(song: SongItem) = original
            override suspend fun loadTranslatedLyrics(song: SongItem) = listOf(LyricEntry("translation", 0, 1_000))
            override fun prefersWordTimedLyrics() = false
            override suspend fun alignedLyrics(song: SongItem, lyrics: List<LyricEntry>, source: LyricSourcePreference?) =
                aligned
        }

        val published = mutableListOf<Pair<List<LyricEntry>, List<LyricEntry>>>()
        val job = launch {
            PlayerLyriconLyricsLoader(host).load(song, LyricSourcePreference.Automatic) { lyrics, translated, _ ->
                published += lyrics to translated
            }
        }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(original), published.map { it.first })
        screenOn.complete(Unit)
        job.join()

        assertEquals(listOf(original, aligned.lyrics), published.map { it.first })
        assertEquals(listOf(0L, 400L), published.map { it.second.single().startTimeMs })
    }

    @Test
    fun `lyricon gets the reader's script while the alignment still hears the original`() = runTest {
        val song = SongItem(
            id = 42, name = "song", artist = "artist", album = "album", albumId = 1,
            durationMs = 60_000, coverUrl = null, channelId = "netease", audioId = "42"
        )
        val original = listOf(LyricEntry("original", 0, 1_000))
        val alignment = LyricAlignment(
            listOf(AlignedLyricLine(0, intArrayOf(8), intArrayOf(400), intArrayOf(900), trusted = true)), 0, true
        )
        val aligned = applyLyricAlignment(original, alignment, lyricOffsetMs = 0L)
        val heard = mutableListOf<List<LyricEntry>>()
        val host = object : LyriconLyricsPlayerHost {
            override suspend fun awaitVisible() = Unit
            override suspend fun loadPreferredLyrics(song: SongItem, preference: LyricSourcePreference) = null
            override suspend fun loadOriginalLyrics(song: SongItem) = original
            override suspend fun loadTranslatedLyrics(song: SongItem) = listOf(LyricEntry("translation", 0, 1_000))
            override fun prefersWordTimedLyrics() = false
            override suspend fun alignedLyrics(song: SongItem, lyrics: List<LyricEntry>, source: LyricSourcePreference?) =
                aligned.also { heard += lyrics }

            override fun inReaderScript(lyrics: List<LyricEntry>) = lyrics.map { it.copy(text = it.text.uppercase()) }
        }

        val published = mutableListOf<Pair<List<String>, List<String>>>()
        PlayerLyriconLyricsLoader(host).load(song, LyricSourcePreference.Automatic) { lyrics, translated, _ ->
            published += lyrics.map { it.text } to translated.map { it.text }
        }

        assertEquals(List(2) { listOf("ORIGINAL") to listOf("TRANSLATION") }, published)
        assertEquals(listOf(original), heard)
    }

    @Test
    fun `lyrics adapter reads the active timing preference`() {
        assertEquals(PlayerManager.preferWordTimedLyrics, PlayerManagerLyriconLyricsHostPort.prefersWordTimedLyrics())
    }
}
