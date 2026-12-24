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
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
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
import moe.ouom.neriplayer.lyrics.align.AlignedLyricLine
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics
import moe.ouom.neriplayer.lyrics.align.LyricAlignment
import moe.ouom.neriplayer.lyrics.align.applyLyricAlignment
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
import org.mockito.Mockito.times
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
    fun `fresh floating lyrics interrupt an existing background delay`() {
        port.song = song
        port.floatingLyricsEnabled = true
        port.lyricsResult = lyrics
        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        assertEquals(1, port.refreshes)
        port.lyricsResult = emptyList()
        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()
        assertEquals(1, port.refreshes)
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
    fun `a server song matched online uses that source offset and keeps automatic translations`() {
        port.song = song
        port.positionMs = 1_500L
        port.externalBluetoothTranslationEnabled = true
        port.lyricDefaultOffsets = port.lyricDefaultOffsets.copy(kugouMs = 1_000L)
        port.serverLyricSource = LyricSourcePreference.Kugou
        port.lyricsResult = lyrics
        port.translationsResult = listOf(LyricEntry(text = "第二句", startTimeMs = 2_000L, endTimeMs = 4_000L))

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(song to true), port.lyricRequests)
        // 在线匹配来源不是用户选的偏好来源，翻译仍走自动链路
        assertEquals(listOf(song to true), port.translationRequests)
        assertEquals("second", owner.lyricLine.value)
        assertEquals("第二句", owner.translatedLyricLine.value)
    }

    @Test
    fun `a server fallback on the preferred provider still reuses the fallback bundle for translations`() {
        port.song = song
        port.externalBluetoothTranslationEnabled = true
        port.defaultLyricSource = LyricSourcePreference.Kugou
        port.serverLyricSource = LyricSourcePreference.Kugou
        port.lyricsResult = lyrics

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(song to LyricSourcePreference.Kugou), port.preferredRequests)
        assertEquals(listOf(song to true), port.lyricRequests)
        // 偏好来源请求失败，原文来自服务器回退；翻译若重跑偏好来源可能接到另一个候选
        assertEquals(listOf(song to true), port.translationRequests)
    }

    @Test
    fun `plain lyrics are shown first and aligned ones take over with their translations`() {
        port.song = song
        port.positionMs = 2_500L
        port.externalBluetoothLyricsEnabled = true
        port.externalBluetoothTranslationEnabled = true
        port.lyricsResult = lyrics
        port.translationsResult = listOf(
            LyricEntry(text = "第一句", startTimeMs = 0L, endTimeMs = 2_000L),
            LyricEntry(text = "第二句", startTimeMs = 2_000L, endTimeMs = 4_000L)
        )
        port.aligned = CompletableDeferred()

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()
        assertEquals("second", owner.lyricLine.value)
        assertEquals("第二句", owner.translatedLyricLine.value)

        // 第二句其实三秒才开始唱
        port.aligned.complete(alignedLyrics)
        scheduler.advanceUntilIdle()

        assertEquals(alignedLyrics.lyrics, owner.lyrics)
        assertEquals("first", owner.lyricLine.value)
        assertEquals("第一句", owner.translatedLyricLine.value)
    }

    @Test
    fun `every surface shows the reader's script while the alignment still hears the original`() {
        port.song = song
        port.positionMs = 2_500L
        port.externalBluetoothLyricsEnabled = true
        port.externalBluetoothTranslationEnabled = true
        port.lyricsResult = lyrics
        port.translationsResult = listOf(LyricEntry(text = "second in Chinese", startTimeMs = 2_000L, endTimeMs = 4_000L))
        port.aligned = CompletableDeferred()
        port.readerScript = String::uppercase

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()
        assertEquals("SECOND", owner.lyricLine.value)
        assertEquals("SECOND IN CHINESE", owner.translatedLyricLine.value)

        port.aligned.complete(alignedLyrics)
        scheduler.advanceUntilIdle()
        assertEquals(alignedLyrics.lyrics.map { it.copy(text = it.text.uppercase()) }, owner.lyrics)
        assertEquals("FIRST", owner.lyricLine.value)
        assertEquals(listOf(lyrics.sortedBy { it.startTimeMs }), port.alignmentRequests)
    }

    @Test
    fun `translations that arrive after the alignment follow the new times`() {
        port.song = song
        port.positionMs = 2_500L
        port.externalBluetoothTranslationEnabled = true
        port.lyricsResult = lyrics
        port.translationsResult = listOf(LyricEntry(text = "第二句", startTimeMs = 2_000L, endTimeMs = 4_000L))
        port.translationsGate = CompletableDeferred()
        port.aligned = CompletableDeferred(alignedLyrics)

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()
        port.translationsGate?.complete(Unit)
        scheduler.advanceUntilIdle()
        assertNull(owner.translatedLyricLine.value)

        owner.updateLine(3_100L)
        assertEquals("第二句", owner.translatedLyricLine.value)
    }

    @Test
    fun `the alignment uses the offset the user has set by then`() {
        port.song = song
        port.externalBluetoothLyricsEnabled = true
        port.lyricsResult = lyrics
        port.aligned = CompletableDeferred()
        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        port.song = song.copy(userLyricOffsetMs = 700L)
        port.aligned.complete(null)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(700L), port.alignmentOffsets)
        assertEquals(lyrics, owner.lyrics)
    }

    @Test
    fun `floating lyrics refresh again when the words get their times`() {
        port.song = song
        port.floatingLyricsEnabled = true
        port.lyricsResult = lyrics
        port.aligned = CompletableDeferred()
        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()
        assertEquals(1, port.refreshes)

        port.aligned.complete(alignedLyrics)
        scheduler.advanceUntilIdle()

        assertEquals(2, port.refreshes)
    }

    @Test
    fun `an alignment that finishes after the song changed is dropped`() {
        port.song = song
        port.externalBluetoothLyricsEnabled = true
        port.lyricsResult = lyrics
        port.aligned = CompletableDeferred()
        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        port.song = otherSong
        port.aligned.complete(alignedLyrics)
        scheduler.advanceUntilIdle()

        assertEquals(lyrics, owner.lyrics)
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
        assertEquals(0, port.refreshes)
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
    fun `floating and status bar lines follow boundaries without route checks`() {
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        assertFalse(owner.isRealtimeCadenceActive())
        port.floatingLyricsEnabled = true
        assertTrue(owner.isRealtimeCadenceActive())
        port.floatingLyricsEnabled = false
        port.statusBarLyricsEnabled = true
        assertTrue(owner.isRealtimeCadenceActive())
        assertEquals(0, port.deviceReads)
    }

    @Test
    fun `only bluetooth lyrics with loaded lines need a route query`() {
        port.externalBluetoothLyricsEnabled = true
        assertFalse(owner.isRealtimeCadenceActive())
        assertEquals(0, port.deviceReads)
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        port.dynamicIslandLyricsEnabled = true
        assertTrue(owner.isRealtimeCadenceActive())
        assertEquals(0, port.deviceReads)
        port.dynamicIslandLyricsEnabled = false
        assertFalse(owner.isRealtimeCadenceActive())
        assertEquals(1, port.deviceReads)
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

    @Test
    fun `a new lyric sync cancels the running translation load`() {
        port.song = song
        port.externalBluetoothTranslationEnabled = true
        port.translationsGate = CompletableDeferred()
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        owner.syncTranslatedLyrics(song)
        val translation = owner.translationLoadJob

        owner.syncLyrics(song)

        assertEquals(true, translation?.isCancelled)
        assertNull(owner.translationLoadJob)
        assertEquals(true, owner.lyricsLoadJob?.isActive)
    }

    @Test
    fun `turning translations off without a song only clears the translated line`() {
        owner.replacePublishedLinesForTest(translatedLine = "旧翻译")

        owner.syncTranslatedLyrics(null)

        assertNull(owner.translatedLyricLine.value)
        assertNull(owner.colorOsLyricTimeline.value)
        assertNull(owner.translationLoadJob)
    }

    @Test
    fun `a translation sync without a song clears the published lines`() {
        port.externalBluetoothTranslationEnabled = true
        owner.replacePublishedLinesForTest(
            line = "old",
            translatedLine = "旧翻译",
            payload = ExternalBluetoothLyricPayload(lyric = "old")
        )

        owner.syncTranslatedLyrics(null)

        assertNull(owner.lyricLine.value)
        assertNull(owner.translatedLyricLine.value)
        assertEquals(ExternalBluetoothLyricPayload(), owner.payload.value)
        assertNull(owner.translationLoadJob)
        assertTrue("translation requests=${port.translationRequests}", port.translationRequests.isEmpty())
    }

    @Test
    fun `a translation sync reloads lyrics that are empty or belong to another song`() {
        port.song = song
        port.externalBluetoothTranslationEnabled = true
        port.lyricsResult = lyrics

        owner.replaceLoadedLyricsForTest(song.stableKey(), emptyList())
        owner.syncTranslatedLyrics(song)
        assertNull("empty lyrics reload before translating", owner.translationLoadJob)
        assertEquals(true, owner.lyricsLoadJob?.isActive)

        owner.replaceLoadedLyricsForTest(otherSong.stableKey(), lyrics)
        owner.syncTranslatedLyrics(song)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(song to true), port.lyricRequests)
        assertEquals(listOf(song to true), port.translationRequests)
        assertEquals(song.stableKey(), owner.lyricsSongKey)
        assertEquals(lyrics, owner.lyrics)
    }

    @Test
    fun `line updates clear lyrics that do not belong to the current song`() {
        port.externalBluetoothLyricsEnabled = true
        val stale = { owner.replacePublishedLinesForTest(line = "stale") }

        stale()
        owner.updateLine(0L)
        assertNull("no current song", owner.lyricLine.value)

        port.song = song
        owner.replaceLoadedLyricsForTest(null, lyrics)
        stale()
        owner.updateLine(0L)
        assertNull("lyrics without a song key", owner.lyricLine.value)

        owner.replaceLoadedLyricsForTest(otherSong.stableKey(), lyrics)
        stale()
        owner.updateLine(0L)
        assertNull("lyrics of another song", owner.lyricLine.value)
    }

    @Test
    fun `floating lyrics follow the line only while enabled`() {
        port.song = song
        port.floatingLyricsEnabled = true
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)

        owner.updateLine(2_500L)

        assertEquals(
            FloatingLyricsContent(songKey = song.stableKey(), lyric = "second"),
            owner.floatingLyricsContent.value.copy(line = null, offsetMs = 0L)
        )
        assertEquals("second", owner.floatingLyricsContent.value.line?.text)
        assertEquals("second", owner.lyricLine.value)

        port.floatingLyricsEnabled = false
        port.externalBluetoothLyricsEnabled = true
        owner.updateLine(2_500L)

        assertEquals(FloatingLyricsContent(), owner.floatingLyricsContent.value)
        assertEquals("second", owner.lyricLine.value)
    }

    @Test
    fun `a seek clears the held line even inside the same short break`() {
        port.song = song
        port.floatingLyricsEnabled = true
        val first = LyricEntry("first", 0, 1_000)
        owner.replaceLoadedLyricsForTest(song.stableKey(), listOf(first, LyricEntry("second", 5_000, 6_000)))
        owner.updateLine(500)
        owner.updateLine(3_000)
        assertNull(owner.floatingLyricsContent.value.lyric)
        assertEquals(first, owner.floatingLyricsContent.value.islandLine)

        owner.updateLine(3_500, fromSeek = true)
        owner.updateLine(3_600)
        assertNull(owner.floatingLyricsContent.value.islandLine)
    }

    @Test
    fun `realtime cadence needs a realtime surface and a lyric payload`() {
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        val bluetooth = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        fun cadence(
            deviceType: Int? = null,
            bluetoothLyrics: Boolean = false,
            bluetoothTranslation: Boolean = false,
            dynamicIsland: Boolean = false,
            superIsland: Boolean = false,
            liveUpdate: Boolean = false,
        ): Boolean {
            port.audioDeviceType = deviceType
            port.externalBluetoothLyricsEnabled = bluetoothLyrics
            port.externalBluetoothTranslationEnabled = bluetoothTranslation
            port.dynamicIslandLyricsEnabled = dynamicIsland
            port.xiaomiSuperIslandLyricEnabled = superIsland
            port.liveUpdateLyricEnabled = liveUpdate
            return owner.isRealtimeCadenceActive()
        }

        assertFalse("nothing enabled", cadence())
        assertFalse(
            "wired output",
            cadence(deviceType = AudioDeviceInfo.TYPE_WIRED_HEADPHONES, bluetoothLyrics = true)
        )
        assertFalse("bluetooth output without a lyric payload", cadence(deviceType = bluetooth))
        assertTrue("bluetooth lyrics", cadence(deviceType = bluetooth, bluetoothLyrics = true))
        assertTrue("bluetooth translation", cadence(deviceType = bluetooth, bluetoothTranslation = true))
        assertTrue("dynamic island", cadence(dynamicIsland = true))
        assertTrue("super island", cadence(superIsland = true))
        assertTrue("live update", cadence(liveUpdate = true))
    }

    @Test
    fun `super island receives the current line with its translation and the player duration`() {
        val translation = LyricEntry(text = "第一句", startTimeMs = 0L, endTimeMs = 2_000L)
        owner.replaceLiveSurfaceBridgesForTest(superIsland = port.superIsland, liveUpdate = port.liveUpdate)
        port.song = song
        port.positionMs = 500L
        port.durationMs = 200_000L
        port.isPlaying.value = true
        port.xiaomiSuperIslandLyricEnabled = true
        port.lyricsResult = lyrics
        port.translationsResult = listOf(translation)

        owner.syncLyrics(song)
        scheduler.advanceUntilIdle()

        val sent = mockingDetails(port.superIsland).invocations
            .filter { it.method.name == "sendLyric" }
            .map { it.arguments.toList() }
        assertEquals(
            "sent=$sent",
            listOf(song, lyrics.first(), translation.text, 500L, 200_000L),
            sent.last().let { listOf(it[0], it[1], (it[2] as LyricEntry?)?.text, it[3], it[4]) }
        )
        assertTrue("live update is disabled", publishedFrames(port.liveUpdate).isEmpty())
    }

    @Test
    fun `a paused live update only refreshes the retained card`() {
        owner.replaceLiveSurfaceBridgesForTest(superIsland = port.superIsland, liveUpdate = port.liveUpdate)
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        port.song = song
        port.liveUpdateLyricEnabled = true
        port.xiaomiSuperIslandLyricEnabled = true

        owner.publishLiveSurfaces(song, positionMs = 2_500L, lyricOffsetMs = 0L)

        val frame = publishedFrames(port.liveUpdate).single()
        assertNull(frame.lyric)
        assertFalse(frame.playing)
        assertEquals(2_500L, frame.positionMs)
        assertEquals(song.durationMs, frame.durationMs)
        assertTrue(
            "island calls=${mockingDetails(port.superIsland).invocations}",
            mockingDetails(port.superIsland).invocations.isEmpty()
        )
    }

    @Test
    fun `before the first line the island clears and live update keeps now playing`() {
        owner.replaceLiveSurfaceBridgesForTest(superIsland = port.superIsland, liveUpdate = port.liveUpdate)
        owner.replaceLoadedLyricsForTest(song.stableKey(), lyrics)
        port.song = song
        port.isPlaying.value = true
        port.xiaomiSuperIslandLyricEnabled = true
        port.liveUpdateLyricEnabled = true

        owner.publishLiveSurfaces(song, positionMs = 500L, lyricOffsetMs = -1_000L)

        verify(port.superIsland).clear(false)
        val frame = publishedFrames(port.liveUpdate).single()
        assertNull(frame.lyric)
        assertTrue(frame.playing)

        port.liveUpdateLyricEnabled = false
        owner.publishLiveSurfaces(song, positionMs = 500L, lyricOffsetMs = -1_000L)

        verify(port.superIsland, times(2)).clear(false)
        assertEquals(1, publishedFrames(port.liveUpdate).size)
    }

    @Test
    fun `live update falls back to the translation embedded in the line`() {
        owner.replaceLiveSurfaceBridgesForTest(superIsland = null, liveUpdate = port.liveUpdate)
        owner.replaceLoadedLyricsForTest(
            song.stableKey(),
            listOf(LyricEntry(text = "first", startTimeMs = 0L, endTimeMs = 2_000L, translation = "内嵌翻译"))
        )
        port.song = song
        port.playbackControlPlaying.value = true
        port.liveUpdateLyricEnabled = true

        owner.publishLiveSurfaces(song, positionMs = 500L, lyricOffsetMs = 0L)

        val frame = publishedFrames(port.liveUpdate).single()
        assertEquals("first", frame.lyric)
        assertEquals("内嵌翻译", frame.translation)
        assertTrue(frame.playing)
        assertFalse(frame.advancing)
    }

    private fun publishedFrames(bridge: LiveLyricNotificationBridge): List<LiveUpdateFrame> =
        mockingDetails(bridge).invocations
            .filter { it.method.name == "publish" }
            .map { it.arguments.single() as LiveUpdateFrame }

    @Test
    fun `lyrics load for a mod only while it wants them`() {
        port.song = song
        port.lyricsResult = lyrics
        port.positionMs = 1L
        owner.syncLyrics(song)
        scheduler.runCurrent()
        assertNull(owner.modLyricLines.line.value)

        owner.provideLinesToMods(true)
        scheduler.runCurrent()
        assertEquals(song.stableKey(), owner.modLyricLines.line.value?.songKey)

        owner.provideLinesToMods(false)
        scheduler.runCurrent()
        assertNull(owner.modLyricLines.line.value)
    }

    private class FakePort(scope: CoroutineScope) : ExternalLyricOutputPort {
        override val ioScope: CoroutineScope = scope
        override val mainScope: CoroutineScope = scope
        override val isPlaying = MutableStateFlow(false)
        override val playbackControlPlaying = MutableStateFlow(false)
        var song: SongItem? = null
        var positionMs = 0L
        var durationMs = 0L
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
        override var lyricDefaultOffsets = LyricSourceDefaultOffsets(
            cloudMusicMs = 0L, qqMusicMs = 0L, kugouMs = 0L, lrclibMs = 0L, amllTtmlMs = 0L, biliCcSubtitleMs = 0L,
        )

        val colorOsSetting = MutableStateFlow(false)
        val liveUpdateSetting = MutableStateFlow(false)
        val superIslandSetting = MutableStateFlow(false)
        val superIslandSettings = MutableStateFlow(XiaomiSuperIslandSettings())
        val superIsland: XiaomiSuperIslandLyricBridge = mock(XiaomiSuperIslandLyricBridge::class.java)
        val liveUpdate: LiveLyricNotificationBridge = mock(LiveLyricNotificationBridge::class.java)

        var preferredResult: PreferredLyricSourceResult? = null
        var serverLyricSource: LyricSourcePreference? = null
        var lyricsResult: List<LyricEntry> = emptyList()
        var translationsResult: List<LyricEntry> = emptyList()
        var lyricsGate: CompletableDeferred<Unit>? = null
        var translationsGate: CompletableDeferred<Unit>? = null
        val preferredRequests = mutableListOf<Pair<SongItem, LyricSourcePreference>>()
        val lyricRequests = mutableListOf<Pair<SongItem, Boolean>>()
        val translationRequests = mutableListOf<Pair<SongItem, Boolean>>()

        override fun currentSong(): SongItem? = song
        override fun playbackPositionMs(): Long = positionMs
        var refreshes = 0
        override fun requestProgressRefresh() {
            refreshes++
        }
        override fun playbackDurationMs(): Long = durationMs
        override fun playbackSpeed(): Float = 1f
        override fun enginePlaybackSpeed(): Float = engineSpeed
        var deviceReads = 0
        override fun currentAudioDeviceType(): Int? {
            deviceReads++
            return audioDeviceType
        }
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

        override fun resolvedServerLyricSource(song: SongItem): LyricSourcePreference? = serverLyricSource

        var aligned: CompletableDeferred<AlignedLyrics?> = CompletableDeferred(value = null)
        val alignmentOffsets = mutableListOf<Long>()
        val alignmentRequests = mutableListOf<List<LyricEntry>>()
        var readerScript: (String) -> String = { it }

        override fun inReaderScript(lyrics: List<LyricEntry>): List<LyricEntry> =
            lyrics.map { it.copy(text = readerScript(it.text)) }

        override suspend fun alignedLyrics(
            song: SongItem,
            lyrics: List<LyricEntry>,
            lyricOffsetMs: () -> Long
        ): AlignedLyrics? {
            alignmentRequests += lyrics
            return aligned.await().also { alignmentOffsets += lyricOffsetMs() }
        }
    }

    private val lyrics = listOf(
        LyricEntry(text = "first", startTimeMs = 0L, endTimeMs = 2_000L),
        LyricEntry(text = "second", startTimeMs = 2_000L, endTimeMs = 4_000L)
    )

    private val alignedLyrics = applyLyricAlignment(
        lyrics,
        LyricAlignment(
            lines = listOf(
                AlignedLyricLine(0, intArrayOf(5), intArrayOf(200), intArrayOf(1_900), trusted = true),
                AlignedLyricLine(1, intArrayOf(6), intArrayOf(3_000), intArrayOf(3_800), trusted = true)
            ),
            offsetMs = 0,
            timed = true
        ),
        lyricOffsetMs = 0L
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
