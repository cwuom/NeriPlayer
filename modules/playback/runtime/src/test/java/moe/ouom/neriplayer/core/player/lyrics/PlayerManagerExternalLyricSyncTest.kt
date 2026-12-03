package moe.ouom.neriplayer.core.player.lyrics

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerManagerExternalLyricSyncTest {
    private val pausedScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher())
    private val output = PlayerManager.externalLyricOutput
    private lateinit var previousIoScope: CoroutineScope

    @Before
    fun setUp() {
        PlayerTestEnvironment.install()
        previousIoScope = PlayerManager.ioScope
        PlayerManager.runtimeSession.installForTest(ioScope = pausedScope)
    }

    @After
    fun tearDown() {
        with(PlayerManager) {
            externalLyricOutput.discardLyricsForRelease()
            playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothLyricsEnabled = false) }
            playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothTranslationEnabled = false) }
            nowPlaying.publishCurrentSong(null)
            externalLyricOutput.clearLine()
            runtimeSession.installForTest(ioScope = previousIoScope)
        }
        pausedScope.cancel()
        PlayerTestEnvironment.reset()
    }

    @Test
    fun `an obsolete settings reload cannot cancel the current track lyric request`() {
        PlayerManager.nowPlaying.publishCurrentSong(otherSong)
        PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothLyricsEnabled = true) }
        output.syncLyrics(otherSong)
        val currentLoad = output.lyricsLoadJob

        output.syncLyrics(song)

        assertSame(currentLoad, output.lyricsLoadJob)
        assertTrue(currentLoad?.isActive == true)
        assertEquals(otherSong.stableKey(), output.lyricsSongKey)
    }

    @Test
    fun `an obsolete translation settings reload cannot cancel the current track translation request`() {
        PlayerManager.nowPlaying.publishCurrentSong(otherSong)
        PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothTranslationEnabled = true) }
        output.replaceLoadedLyricsForTest(otherSong.stableKey(), lyrics)
        output.syncTranslatedLyrics(otherSong)
        val currentLoad = output.translationLoadJob

        output.syncTranslatedLyrics(song)

        assertSame(currentLoad, output.translationLoadJob)
        assertTrue(currentLoad?.isActive == true)
        assertEquals(otherSong.stableKey(), output.lyricsSongKey)
        assertEquals(lyrics, output.lyrics)
    }

    @Test
    fun `next external lyric line is measured only for the song that owns the lyrics`() {
        output.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        assertNull(output.msUntilNextLine(500L))

        PlayerManager.nowPlaying.publishCurrentSong(otherSong)
        assertNull(output.msUntilNextLine(500L))

        PlayerManager.nowPlaying.publishCurrentSong(song)
        val untilSecondLine = requireNotNull(output.msUntilNextLine(200L))
        assertTrue(untilSecondLine in 1L..2_000L)
        assertEquals(untilSecondLine - 100L, output.msUntilNextLine(300L))
    }

    @Test
    fun `disabled translations clear the published lyric line`() {
        output.replacePublishedLinesForTest(line = "stale", translatedLine = "stale translation")

        output.syncTranslatedLyrics(song)

        assertNull(output.lyricLine.value)
        assertNull(output.translatedLyricLine.value)
        assertEquals(ExternalBluetoothLyricPayload(), output.payload.value)
        assertNull(output.translationLoadJob)
    }

    @Test
    fun `missing song clears the line even when translations are enabled`() {
        PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothTranslationEnabled = true) }
        output.replacePublishedLinesForTest(line = "stale")

        output.syncTranslatedLyrics(null)

        assertNull(output.lyricLine.value)
        assertNull(output.lyricsLoadJob)
    }

    @Test
    fun `translations for a song without loaded lyrics reload the lyrics first`() {
        PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothTranslationEnabled = true) }
        output.replaceLoadedLyricsForTest(otherSong.stableKey(), lyrics)

        output.syncTranslatedLyrics(song)

        assertEquals(song.stableKey(), output.lyricsSongKey)
        assertTrue(output.lyrics.isEmpty())
        assertTrue(output.lyricsLoadJob?.isActive == true)
        assertNull(output.translationLoadJob)
    }

    @Test
    fun `translations for the loaded song start a translation load and replace the previous one`() {
        PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothTranslationEnabled = true) }
        output.replaceLoadedLyricsForTest(song.stableKey(), lyrics)

        output.syncTranslatedLyrics(song)
        val firstLoad = output.translationLoadJob
        output.syncTranslatedLyrics(song)

        assertTrue(firstLoad?.isCancelled == true)
        assertTrue(output.translationLoadJob?.isActive == true)
        assertEquals(lyrics, output.lyrics)
        assertNull(output.lyricsLoadJob)
    }

    private val lyrics = listOf(
        LyricEntry(text = "first", startTimeMs = 0L, endTimeMs = 2_000L),
        LyricEntry(text = "second", startTimeMs = 2_000L, endTimeMs = 4_000L)
    )

    private val song = SongItem(
        id = 7_100_001L,
        name = "External",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null
    )

    private val otherSong = song.copy(id = 7_100_002L, name = "Other")
}
