package moe.ouom.neriplayer.core.player.lyrics

import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import moe.ouom.neriplayer.core.player.audio.output.PlaybackSoundOwner
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import org.mockito.Mockito.`when`
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import moe.ouom.neriplayer.core.player.service.lyrics.LiveLyricNotificationBridge
import moe.ouom.neriplayer.core.player.service.lyrics.LiveUpdateFrame
import moe.ouom.neriplayer.data.local.media.displayName
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

class ExternalLyricSurfaceGateTest {

    private val manager = PlayerManager
    private val output = manager.externalLyricOutput
    private val previousIoScope = manager.ioScope
    private val previousFlags = surfaces.map { (_, flag) -> flag.get() }
    private val previousSongKey = output.lyricsSongKey
    private val previousLyrics = output.lyrics
    private val previousLine = output.lyricLine.value
    private val previousTranslatedLine = output.translatedLyricLine.value
    private val previousPayload = output.payload.value
    private val previousSuperIsland = output.superIslandBridge
    private val previousLiveUpdate = output.liveUpdateBridge
    private val loadScope = TestScope()
    private val song = SongItem(
        id = 42L,
        name = "Song",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null
    )

    @Before
    fun detachLyricSurfaces() {
        surfaces.forEach { (_, flag) -> flag.set(false) }
        manager.runtimeSession.installForTest(ioScope = loadScope)
        output.discardLyricsForRelease()
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = null)
    }

    @After
    fun restoreLyricSurfaces() {
        loadScope.cancel()
        surfaces.zip(previousFlags).forEach { (surface, enabled) -> surface.second.set(enabled) }
        manager.runtimeSession.installForTest(ioScope = previousIoScope)
        output.discardLyricsForRelease()
        output.replaceLoadedLyricsForTest(previousSongKey, previousLyrics)
        output.replacePublishedLinesForTest(previousLine, previousTranslatedLine, previousPayload)
        output.replaceLiveSurfaceBridgesForTest(previousSuperIsland, previousLiveUpdate)
    }

    @Test
    fun `lyrics are not loaded while every external lyric surface is disabled`() {
        output.syncLyrics(song)

        assertNull(output.lyricsLoadJob)
        assertEquals(song.stableKey(), output.lyricsSongKey)
    }

    @Test
    fun `any enabled surface loads lyrics until the song is cleared`() {
        surfaces.forEach { (name, flag) ->
            flag.set(true)

            output.syncLyrics(song)
            val load = output.lyricsLoadJob
            assertEquals(name, true, load?.isActive)

            output.syncLyrics(null)
            assertEquals(name, true, load?.isCancelled)
            assertNull(name, output.lyricsLoadJob)
            assertNull(name, output.lyricsSongKey)

            flag.set(false)
        }
    }

    @Test
    fun `clearing the external line resets every published lyric value`() {
        output.replacePublishedLinesForTest(
            line = "line",
            translatedLine = "translation",
            payload = ExternalBluetoothLyricPayload("line", "translation")
        )

        output.clearLine()

        assertNull(output.lyricLine.value)
        assertNull(output.translatedLyricLine.value)
        assertEquals(ExternalBluetoothLyricPayload(), output.payload.value)
    }

    @Test
    fun `releasing live lyric surfaces switches the island and live update off`() {
        manager.playerPreferences.updateLyricOutput { current -> current.copy(xiaomiSuperIslandLyricEnabled = true) }
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = true) }

        output.releaseLiveSurfaces()

        assertFalse(manager.playerPreferences.lyricOutput.xiaomiSuperIslandLyricEnabled)
        assertFalse(manager.playerPreferences.lyricOutput.liveUpdateLyricEnabled)
        assertNull(output.superIslandBridge)
        assertNull(output.liveUpdateBridge)
    }

    @Test
    fun `live lyric surfaces apply the lyric offset in the same direction as other surfaces`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        val previousPlaying = manager.isPlayingFlow.value
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = true) }
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, true)
        val first = LyricEntry(text = "first", startTimeMs = 0L, endTimeMs = 10_000L)
        val second = LyricEntry(text = "second", startTimeMs = 10_000L, endTimeMs = 20_000L)
        output.replaceLoadedLyricsForTest(output.lyricsSongKey, listOf(first, second))
        try {
            output.publishLiveSurfaces(song, positionMs = 8_500L, lyricOffsetMs = 2_000L)

            val frame = capturePublishedFrame(bridge)
            assertEquals("second", frame.lyric)
            assertNull(frame.translation)
            assertEquals(song.displayName(), frame.songTitle)
            assertEquals(song.stableKey(), frame.songKey)
            assertEquals(8_500L, frame.positionMs)
            assertEquals(true, frame.playing)
        } finally {
            manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousPlaying)
        }
    }

    @Test
    fun `live update keeps now playing during intros instead of cancelling`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        val previousPlaying = manager.isPlayingFlow.value
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = true) }
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, true)
        output.replaceLoadedLyricsForTest(output.lyricsSongKey, listOf(LyricEntry(text = "first", startTimeMs = 10_000L, endTimeMs = 20_000L)))
        try {
            output.publishLiveSurfaces(song, positionMs = 1_000L, lyricOffsetMs = 0L)

            val frame = capturePublishedFrame(bridge)
            assertNull(frame.lyric)
            assertEquals(song.displayName(), frame.songTitle)
            verify(bridge, never()).clear()
        } finally {
            manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousPlaying)
        }
    }

    @Test
    fun `buffering with a play intent keeps the live update in its playing state`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        val previousPlaying = manager.isPlayingFlow.value
        val previousControl = manager.playbackControlPlayingFlow.value
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = true) }
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, false)
        manager.nowPlaying.publishPlaybackControlPlaying(true)
        output.replaceLoadedLyricsForTest(output.lyricsSongKey, listOf(LyricEntry(text = "first", startTimeMs = 0L, endTimeMs = 20_000L)))
        try {
            output.publishLiveSurfaces(song, positionMs = 1_000L, lyricOffsetMs = 0L)

            val frame = capturePublishedFrame(bridge)
            assertEquals("first", frame.lyric)
            assertEquals(true, frame.playing)
            assertFalse(frame.advancing)
        } finally {
            manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousPlaying)
            manager.nowPlaying.publishPlaybackControlPlaying(previousControl)
        }
    }

    @Test
    fun `a seek while paused reaches the live update card that is still shown`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        val previousPlaying = manager.isPlayingFlow.value
        val previousControl = manager.playbackControlPlayingFlow.value
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = true) }
        manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, false)
        manager.nowPlaying.publishPlaybackControlPlaying(false)
        output.replaceLoadedLyricsForTest(output.lyricsSongKey, listOf(LyricEntry(text = "first", startTimeMs = 0L, endTimeMs = 200_000L)))
        try {
            output.publishLiveSurfaces(song, positionMs = 90_000L, lyricOffsetMs = 0L)

            val frame = capturePublishedFrame(bridge)
            assertEquals(90_000L, frame.positionMs)
            assertFalse(frame.playing)
        } finally {
            manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, previousPlaying)
            manager.nowPlaying.publishPlaybackControlPlaying(previousControl)
        }
    }

    @Test
    fun `artwork reaches the live update bridge while it is switched off`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = false) }

        output.updateLiveUpdateArtwork(song, artwork = null, coverSource = "cover://neri")

        verify(bridge).setArtwork(song.stableKey(), null, "cover://neri")
    }

    @Test
    fun `live update frames carry the playback speed`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        val previousSoundOwner = manager.playbackSoundOwner
        val soundOwner = mock(PlaybackSoundOwner::class.java)
        `when`(soundOwner.state).thenReturn(MutableStateFlow(PlaybackSoundState(speed = 1.5f)))
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = true) }
        manager.runtimeSession.installForTest(playbackSoundOwner = soundOwner)
        try {
            output.publishLiveUpdateNowPlaying(song, positionMs = 1_000L)

            assertEquals(1.5f, capturePublishedFrame(bridge).playbackSpeed)
        } finally {
            manager.runtimeSession.installForTest(playbackSoundOwner = previousSoundOwner)
        }
    }

    @Test
    fun `clearing the lyric only collapses the live update once the song is gone`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        val previousSong = manager.currentSongFlow.value
        output.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        manager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = true) }
        try {
            manager.nowPlaying.publishCurrentSong(song)
            output.clearLiveUpdateLyric()
            assertNull(capturePublishedFrame(bridge).lyric)
            verify(bridge, never()).clear()

            manager.nowPlaying.publishCurrentSong(null)
            output.clearLiveUpdateLyric()
            verify(bridge).clear()
        } finally {
            manager.nowPlaying.publishCurrentSong(previousSong)
        }
    }

    private fun capturePublishedFrame(bridge: LiveLyricNotificationBridge): LiveUpdateFrame =
        mockingDetails(bridge).invocations
            .filter { it.method.name == "publish" }
            .map { it.arguments.single() as LiveUpdateFrame }
            .single()

    private class SurfaceFlag(val get: () -> Boolean, val set: (Boolean) -> Unit)

    private companion object {
        val surfaces = listOf(
            "bluetooth lyrics" to SurfaceFlag(
                { PlayerManager.playerPreferences.lyricOutput.externalBluetoothLyricsEnabled },
                { PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothLyricsEnabled = it) } }
            ),
            "bluetooth translation" to SurfaceFlag(
                { PlayerManager.playerPreferences.lyricOutput.externalBluetoothTranslationEnabled },
                { PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(externalBluetoothTranslationEnabled = it) } }
            ),
            "dynamic island" to SurfaceFlag(
                { PlayerManager.playerPreferences.lyricOutput.dynamicIslandLyricsEnabled },
                { PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(dynamicIslandLyricsEnabled = it) } }
            ),
            "ColorOS lockscreen" to SurfaceFlag(
                { PlayerManager.playerPreferences.colorOsLockscreenLyricsEnabled },
                { PlayerManager.playerPreferences.setColorOsLockscreenLyricsEnabled(it) }
            ),
            "xiaomi super island" to SurfaceFlag(
                { PlayerManager.playerPreferences.lyricOutput.xiaomiSuperIslandLyricEnabled },
                { PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(xiaomiSuperIslandLyricEnabled = it) } }
            ),
            "live update" to SurfaceFlag(
                { PlayerManager.playerPreferences.lyricOutput.liveUpdateLyricEnabled },
                { PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(liveUpdateLyricEnabled = it) } }
            ),
            "status bar" to SurfaceFlag(
                { PlayerManager.playerPreferences.lyricOutput.statusBarLyricsEnable },
                { PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(statusBarLyricsEnable = it) } }
            ),
            "floating lyrics" to SurfaceFlag(
                { PlayerManager.playerPreferences.lyricOutput.floatingLyricsEnabled },
                { PlayerManager.playerPreferences.updateLyricOutput { current -> current.copy(floatingLyricsEnabled = it) } }
            )
        )
    }
}
