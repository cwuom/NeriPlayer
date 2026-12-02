package moe.ouom.neriplayer.core.player.lyrics.output

import android.media.AudioDeviceInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import moe.ouom.neriplayer.core.player.lyrics.LyricSourceDefaultOffsets
import moe.ouom.neriplayer.core.player.metadata.ExternalBluetoothLyricPayload
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_PROGRESS_INTERACTIVE_UPDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.player.policy.progress.resolveLyricBoundaryProgressIntervalMs
import moe.ouom.neriplayer.core.player.service.lyrics.LiveLyricNotificationBridge
import moe.ouom.neriplayer.core.player.service.lyrics.LiveUpdateFrame
import moe.ouom.neriplayer.core.player.service.lyrics.XiaomiSuperIslandLyricBridge
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.settings.XiaomiSuperIslandSettings
import moe.ouom.neriplayer.lyrics.output.LyriconLyricsLoader
import moe.ouom.neriplayer.lyrics.output.LyriconPlaybackOutput
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verify

@OptIn(ExperimentalCoroutinesApi::class)
class ExternalLyricOutputOwnerTest {
    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
    private val port = FakePort(scope)
    private val lyriconLoads = mutableListOf<Pair<SongItem, LyricSourcePreference>>()
    private val lyriconGate = CompletableDeferred<Unit>()
    private val owner = ExternalLyricOutputOwner(
        port = port,
        monitor = Any(),
        lyricon = LyriconPlaybackOutput(
            loader = LyriconLyricsLoader { song, preferredSource, _ ->
                lyriconLoads += song to preferredSource
                lyriconGate.await()
            },
            stableKey = { it.stableKey() },
            sameIdentity = { song, currentSong -> currentSong?.stableKey() == song.stableKey() },
        ),
    )

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `disabled surfaces only remember the song without loading lyrics`() {
        port.song = song
        port.lyricsResult = lyrics

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        assertNull(owner.lyricsLoadJob)
        assertEquals(song.stableKey(), owner.lyricsSongKey)
        assertTrue("lyric requests=${port.lyricRequests}", port.lyricRequests.isEmpty())
        assertNull(owner.lyricLine.value)
    }

    @Test
    fun `loaded lyrics are sorted and published for the current position`() {
        port.song = song
        port.positionMs = 2_500L
        port.externalBluetoothLyricsEnabled = true
        port.lyricsResult = lyrics.reversed()

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        assertEquals(lyrics, owner.lyrics)
        assertEquals(listOf(song to true), port.lyricRequests)
        assertEquals("second", owner.lyricLine.value)
        assertEquals(ExternalBluetoothLyricPayload(lyric = "second"), owner.payload.value)
        assertTrue("translation requests=${port.translationRequests}", port.translationRequests.isEmpty())
    }

    @Test
    fun `a preferred source result replaces the fallback lookup and keeps its translations`() {
        port.song = song
        port.externalBluetoothTranslationEnabled = true
        port.defaultLyricSource = LyricSourcePreference.QqMusic
        port.preferredResult = PreferredLyricSourceResult(lyrics = lyrics, source = LyricSourcePreference.QqMusic)
        port.translationsResult = listOf(LyricEntry(text = "第一句", startTimeMs = 0L, endTimeMs = 2_000L))

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(song to LyricSourcePreference.QqMusic), port.preferredRequests)
        assertTrue("fallback requests=${port.lyricRequests}", port.lyricRequests.isEmpty())
        assertEquals(listOf(song to false), port.translationRequests)
        assertEquals("第一句", owner.translatedLyricLine.value)
        assertEquals(ExternalBluetoothLyricPayload(translation = "第一句"), owner.payload.value)
    }

    @Test
    fun `lyrics that finish after the song changed are dropped`() {
        port.song = song
        port.externalBluetoothLyricsEnabled = true
        port.lyricsResult = lyrics

        owner.syncLyrics(song)
        port.song = otherSong
        scheduler.advanceUntilIdle()

        assertTrue("lyrics=${owner.lyrics}", owner.lyrics.isEmpty())
        assertNull(owner.lyricLine.value)
    }

    @Test
    fun `a sync for a song that is not current keeps the running request`() {
        port.song = song
        port.externalBluetoothLyricsEnabled = true
        port.lyricsGate = CompletableDeferred()
        owner.syncLyrics(song)
        val load = owner.lyricsLoadJob

        owner.syncLyrics(otherSong)

        assertSame(load, owner.lyricsLoadJob)
        assertEquals(true, load?.isActive)
        assertEquals(song.stableKey(), owner.lyricsSongKey)
    }

    @Test
    fun `a new translation request cancels the previous one`() {
        port.song = song
        port.externalBluetoothTranslationEnabled = true
        port.translationsGate = CompletableDeferred()
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)

        owner.syncTranslatedLyrics(song)
        val first = owner.translationLoadJob
        owner.syncTranslatedLyrics(song)

        assertEquals(true, first?.isCancelled)
        assertEquals(true, owner.translationLoadJob?.isActive)
        assertNull(owner.lyricsLoadJob)
    }

    @Test
    fun `ColorOS timeline follows the loaded lyrics and is cleared with the line`() {
        port.song = song
        port.colorOsLockscreenLyricsEnabled = true
        port.lyricsResult = lyrics

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        val timeline = requireNotNull(owner.colorOsLyricTimeline.value) { "timeline was not published" }
        assertEquals(song.stableKey(), timeline.request.songKey)
        assertEquals(lyrics, timeline.lyrics)

        owner.clearLine()
        assertNull(owner.colorOsLyricTimeline.value)
    }

    @Test
    fun `next line distance and boundary interval belong to the song that owns the lyrics`() {
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        port.song = otherSong
        assertNull(owner.msUntilNextLine(0L))

        port.song = song
        assertEquals(2_000L, owner.msUntilNextLine(0L))
        assertEquals(PLAYBACK_PROGRESS_INTERACTIVE_UPDATE_INTERVAL_MS, owner.lyricBoundaryProgressIntervalMs(null))
        port.engineSpeed = 2f
        assertEquals(resolveLyricBoundaryProgressIntervalMs(2_000L, 2f), owner.lyricBoundaryProgressIntervalMs(0L))
    }

    @Test
    fun `realtime cadence needs a surface, an output and loaded lyrics`() {
        port.externalBluetoothLyricsEnabled = true
        port.audioDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        assertFalse(owner.isRealtimeCadenceActive())

        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        assertTrue(owner.isRealtimeCadenceActive())

        port.audioDeviceType = null
        assertFalse(owner.isRealtimeCadenceActive())

        port.dynamicIslandLyricsEnabled = true
        assertTrue(owner.isRealtimeCadenceActive())
    }

    @Test
    fun `discarding lyrics for release cancels loads and forgets the song`() {
        port.song = song
        port.externalBluetoothLyricsEnabled = true
        port.lyricsGate = CompletableDeferred()
        owner.syncLyrics(song)
        val load = owner.lyricsLoadJob

        owner.discardLyricsForRelease()

        assertEquals(true, load?.isCancelled)
        assertNull(owner.lyricsLoadJob)
        assertNull(owner.translationLoadJob)
        assertNull(owner.lyricsSongKey)
        assertTrue(owner.lyrics.isEmpty())
    }

    @Test
    fun `attached live surfaces start switched off and follow their settings`() {
        port.colorOsLockscreenLyricsEnabled = true
        port.xiaomiSuperIslandLyricEnabled = true
        port.liveUpdateLyricEnabled = true

        owner.attachLiveSurfaces()

        assertFalse(port.colorOsLockscreenLyricsEnabled)
        assertFalse(port.xiaomiSuperIslandLyricEnabled)
        assertFalse(port.liveUpdateLyricEnabled)
        assertSame(port.superIsland, owner.superIslandBridge)
        assertSame(port.liveUpdate, owner.liveUpdateBridge)

        port.liveUpdateSetting.value = true
        port.superIslandSetting.value = true
        port.superIslandSettings.value = XiaomiSuperIslandSettings(rightTextChars = 9)
        scheduler.runCurrent()

        assertTrue(port.liveUpdateLyricEnabled)
        assertTrue(port.xiaomiSuperIslandLyricEnabled)
        verify(port.liveUpdate).setEnabled(true)
        verify(port.superIsland).setEnabled(true)
        verify(port.superIsland).setSettings(XiaomiSuperIslandSettings(rightTextChars = 9))
    }

    @Test
    fun `releasing live surfaces switches them off and drops the bridges`() {
        owner.attachLiveSurfaces()
        port.liveUpdateLyricEnabled = true
        port.xiaomiSuperIslandLyricEnabled = true

        owner.releaseLiveSurfaces()

        verify(port.superIsland).destroy()
        verify(port.liveUpdate).setEnabled(false)
        assertNull(owner.superIslandBridge)
        assertNull(owner.liveUpdateBridge)
        assertFalse(port.liveUpdateLyricEnabled)
        assertFalse(port.xiaomiSuperIslandLyricEnabled)
        assertFalse(port.colorOsLockscreenLyricsEnabled)
    }

    @Test
    fun `live update carries the matched translation of the current line`() {
        val bridge = mock(LiveLyricNotificationBridge::class.java)
        owner.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = bridge)
        port.song = song
        port.positionMs = 500L
        port.isPlaying.value = true
        port.liveUpdateLyricEnabled = true
        port.lyricsResult = lyrics
        port.translationsResult = listOf(LyricEntry(text = "第一句", startTimeMs = 0L, endTimeMs = 2_000L))

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        val frame = publishedFrames(bridge).last()
        assertEquals("first", frame.lyric)
        assertEquals("第一句", frame.translation)
        assertEquals(true, frame.playing)
    }

    @Test
    fun `lyricon sync loads with the preferred source and can be cancelled`() {
        port.lyriconEnabled = true
        port.defaultLyricSource = LyricSourcePreference.Kugou

        owner.syncLyriconSong(song)
        scheduler.runCurrent()

        assertEquals(listOf(song to LyricSourcePreference.Kugou), lyriconLoads)
        assertTrue(owner.hasPendingLyriconUpdate())
        owner.cancelLyriconUpdate()
        assertFalse(owner.hasPendingLyriconUpdate())
    }

    private fun publishedFrames(bridge: LiveLyricNotificationBridge): List<LiveUpdateFrame> =
        mockingDetails(bridge).invocations
            .filter { it.method.name == "publish" }
            .map { it.arguments.single() as LiveUpdateFrame }

    private class FakePort(scope: CoroutineScope) : ExternalLyricOutputPort {
        override val ioScope: CoroutineScope = scope
        override val mainScope: CoroutineScope = scope
        override val isPlaying = MutableStateFlow(false)
        override val playbackControlPlaying = MutableStateFlow(false)
        var song: SongItem? = null
        var positionMs = 0L
        var engineSpeed = 1f
        var audioDeviceType: Int? = null

        override var externalBluetoothLyricsEnabled = false
        override var externalBluetoothTranslationEnabled = false
        override var dynamicIslandLyricsEnabled = false
        override var colorOsLockscreenLyricsEnabled = false
        override var xiaomiSuperIslandLyricEnabled = false
        override var liveUpdateLyricEnabled = false

        override fun disableLiveLyricSurfaces() {
            colorOsLockscreenLyricsEnabled = false
            xiaomiSuperIslandLyricEnabled = false
            liveUpdateLyricEnabled = false
        }
        override var statusBarLyricsEnabled = false
        override var floatingLyricsEnabled = false
        override var floatingLyricsShowTranslation = true
        override var lyriconEnabled = false
        override var defaultLyricSource = LyricSourcePreference.Automatic
        override val lyricDefaultOffsets = LyricSourceDefaultOffsets(
            cloudMusicMs = 0L, qqMusicMs = 0L, kugouMs = 0L, lrclibMs = 0L, amllTtmlMs = 0L, biliCcSubtitleMs = 0L,
        )

        val colorOsSetting = MutableStateFlow(false)
        val liveUpdateSetting = MutableStateFlow(false)
        val superIslandSetting = MutableStateFlow(false)
        val superIslandSettings = MutableStateFlow(XiaomiSuperIslandSettings())
        val superIsland: XiaomiSuperIslandLyricBridge = mock(XiaomiSuperIslandLyricBridge::class.java)
        val liveUpdate: LiveLyricNotificationBridge = mock(LiveLyricNotificationBridge::class.java)

        var preferredResult: PreferredLyricSourceResult? = null
        var lyricsResult: List<LyricEntry> = emptyList()
        var translationsResult: List<LyricEntry> = emptyList()
        var lyricsGate: CompletableDeferred<Unit>? = null
        var translationsGate: CompletableDeferred<Unit>? = null
        val preferredRequests = mutableListOf<Pair<SongItem, LyricSourcePreference>>()
        val lyricRequests = mutableListOf<Pair<SongItem, Boolean>>()
        val translationRequests = mutableListOf<Pair<SongItem, Boolean>>()

        override fun currentSong(): SongItem? = song
        override fun playbackPositionMs(): Long = positionMs
        override fun playbackDurationMs(): Long = 0L
        override fun playbackSpeed(): Float = 1f
        override fun enginePlaybackSpeed(): Float = engineSpeed
        override fun currentAudioDeviceType(): Int? = audioDeviceType
        override fun isBiliCcSubtitleLyricsActive(song: SongItem): Boolean = false
        override fun colorOsLockscreenLyricsSetting(): Flow<Boolean> = colorOsSetting
        override fun liveUpdateLyricSetting(): Flow<Boolean> = liveUpdateSetting
        override fun xiaomiSuperIslandLyricSetting(): Flow<Boolean> = superIslandSetting
        override fun xiaomiSuperIslandSettings(): Flow<XiaomiSuperIslandSettings> = superIslandSettings
        override fun createXiaomiSuperIslandBridge(): XiaomiSuperIslandLyricBridge = superIsland
        override fun createLiveUpdateBridge(): LiveLyricNotificationBridge = liveUpdate

        override suspend fun preferredLyricSourceResult(
            song: SongItem,
            preference: LyricSourcePreference
        ): PreferredLyricSourceResult? {
            preferredRequests += song to preference
            return preferredResult
        }

        override suspend fun lyrics(song: SongItem, skipPreferredSource: Boolean): List<LyricEntry> {
            lyricRequests += song to skipPreferredSource
            lyricsGate?.await()
            return lyricsResult
        }

        override suspend fun translatedLyrics(song: SongItem, skipPreferredSource: Boolean): List<LyricEntry> {
            translationRequests += song to skipPreferredSource
            translationsGate?.await()
            return translationsResult
        }
    }

    private val lyrics = listOf(
        LyricEntry(text = "first", startTimeMs = 0L, endTimeMs = 2_000L),
        LyricEntry(text = "second", startTimeMs = 2_000L, endTimeMs = 4_000L)
    )

    private val song = SongItem(
        id = 7_400_001L,
        name = "Output",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null
    )

    private val otherSong = song.copy(id = 7_400_002L, name = "Other")
}
