package moe.ouom.neriplayer.core.player.dlna.session

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.dlna.audio.LosslessSourceResolver
import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpXmlParser
import moe.ouom.neriplayer.core.player.dlna.server.DlnaMediaServer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaAudioQualityReport
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaPlaybackSnapshot
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaStreamMode
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.CopyOnWriteArrayList

/** 用脚本化的渲染器跑真实的轮询、预取和切歌代码，覆盖曲尾重播相关的整条链路。 */
@OptIn(ExperimentalCoroutinesApi::class)
class DlnaReplayingRendererTest {
    private val device = DlnaDevice(
        udn = "uuid:speaker", friendlyName = "Speaker", location = "http://speaker/desc.xml", host = "speaker",
        avTransportControlUrl = "http://speaker/av"
    )
    private val renderer = ScriptedRenderer()
    private val host = RecordingHost()
    private val session = DlnaCastSession()
    private val progress = DlnaTransportProgress()
    private val seek = DlnaSeekState()
    private val mediaServer = DlnaMediaServer()
    private val locks = DlnaNetworkAndLockController(mock(Context::class.java), {}, {})
    private val controlClient = UpnpControlClient(OkHttpClient.Builder().addInterceptor(renderer).build())
    private val audioFile = File.createTempFile("dlna-next", ".flac")

    private val commands: DlnaRemoteCommands = DlnaRemoteCommands(
        session, progress, seek, controlClient, { locks },
        object : DlnaRemoteCommandPort {
            override fun isCastRunning() = false
            override fun restartCast(song: SongItem, positionMs: Long, connectionGen: Long) = error("unexpected restart")
            override fun scheduleNextTrackPrequeue(device: DlnaDevice, connectionGen: Long, trackGen: Long) =
                tracks.scheduleNextTrackPrequeue(device, connectionGen, trackGen)
        },
        { monitor.nudgePolling() }
    )
    private val tracks: DlnaTrackCasting = DlnaTrackCasting(
        session, progress, seek, commands, controlClient, mediaServer,
        { mock(LosslessSourceResolver::class.java) { preparedNext() } },
        { locks }, { true }, { _, _ -> "" }, { monitor.nudgePolling() }, QualityHost,
        lanIpFor = { "127.0.0.1" }
    )
    private val monitor: DlnaTransportMonitor = DlnaTransportMonitor(
        session, progress, seek, tracks, controlClient, mediaServer, { locks }, { _, _ -> error("renderer lost") }
    )
    private var connectionGen = 0L
    private var firstTrackGen = 0L

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        renderer.afterPositionQuery = monitor::nudgePolling
        connectionGen = session.nextConnectionGeneration()
        firstTrackGen = session.nextTrackGeneration()
        session.bindPlayerHost(host)
        session.updateCastState {
            it.copy(
                activeDevice = device,
                connectionStatus = DlnaConnectionStatus.CONNECTED,
                transportState = DlnaTransportState.PLAYING,
                currentGenerationId = firstTrackGen,
                currentSnapshot = snapshot("current", TRACK_MS)
            )
        }
        progress.markTrackUriLoaded(firstTrackGen)
        progress.markStartedPlaying(true)
    }

    @After
    fun tearDown() {
        monitor.cancelPolling()
        // 轮询停稳了才能撤掉主线程，否则它的异常会算到后面的测试头上
        runBlocking { withTimeout(10_000) { session.scope.coroutineContext.job.cancelAndJoin() } }
        Dispatchers.resetMain()
        audioFile.delete()
    }

    @Test
    fun aRendererThatReplaysTheFinishedTrackMovesToTheQueuedOneOnce() {
        prequeueNext()
        renderer.plays("0:02:58", "0:02:59", "0:00:00", "0:00:01")
        renderer.onPlay = { renderer.plays("0:00:00", "0:00:01") }

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertEquals(listOf("Stop", "SetAVTransportURI", "Play"), renderer.transportCommands())
        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
        assertTrue(host.endedGenerations.isEmpty())
        assertTrue(progress.rendererReplaysAtEof(device.udn))
    }

    @Test
    fun withoutAQueuedTrackTheReplayEndsTheCurrentOneOnce() {
        host.next = null
        renderer.plays("0:02:59", "0:00:00", "0:00:01")

        poll { host.endedGenerations.isNotEmpty() }

        assertEquals(listOf(firstTrackGen), host.endedGenerations)
        assertTrue(renderer.transportCommands().isEmpty())
    }

    @Test
    fun aGaplessRendererThatResetsTheTimeBeforeTheUriIsLeftAlone() {
        prequeueNext()
        val nextUrl = checkNotNull(tracks.queuedNext).streamUrl
        renderer.plays("0:02:58", "0:02:59", "0:00:00")
        renderer.plays("0:00:01", "0:00:02", uri = nextUrl)

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
        assertTrue(host.endedGenerations.isEmpty())
        assertFalse(progress.rendererReplaysAtEof(device.udn))
    }

    @Test
    fun theNextTrackIsNotSkippedWhileTheRendererIsStillOpeningIt() {
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.onPlay = {
            renderer.reports("STOPPED", "0:00:00", "0:00:00")
            renderer.plays("0:00:00", "0:00:01")
        }

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertTrue(host.endedGenerations.isEmpty())
        assertEquals(1, renderer.transportCommands().count { it == "Play" })
        assertTrue(progress.hasStartedPlayingInGeneration)
    }

    @Test
    fun theOldPositionReportedForTheNewTrackIsNotItsTail() {
        progress.markRendererReplayedAtEof(device.udn)
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00")
        renderer.onPlay = { renderer.plays("0:02:59", "0:00:00", "0:00:01", "0:00:02") }

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertEquals(1, renderer.transportCommands().count { it == "Play" })
        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
        assertTrue(host.endedGenerations.isEmpty())
        assertFalse("the old position is not published for the new track", 179_000L in host.positions)
    }

    @Test
    fun theOldPositionDoesNotProveThatTheNextTrackStarted() {
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.onPlay = {
            renderer.plays("0:02:59")
            renderer.reports("STOPPED", "0:00:00")
            renderer.plays("0:00:00", "0:00:01")
        }

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun theOldPositionSeenBeforePlayReturnsDoesNotSkipAPickedTrack() {
        host.next = null
        renderer.onPlay = { renderer.plays("0:00:00", "0:00:01", "0:00:02") }
        renderer.beforeCommand["Play"] = {
            renderer.plays("0:02:59")
            monitor.nudgePolling()
            waitFor("old position polled") { renderer.drained }
        }
        monitor.startPollingLoop(device, connectionGen)

        tracks.castSong(NEXT_SONG)

        waitFor("picked track polled") { "Play" in renderer.commands && renderer.drained && 2_000L in host.positions }
        assertTrue(host.endedGenerations.isEmpty())
        assertTrue(host.advancedTo.isEmpty())
    }

    @Test
    fun aRefusedTrackNeverReachesTheRenderer() {
        host.next = null
        val asked = CopyOnWriteArrayList<Long>()

        tracks.castSong(NEXT_SONG, admit = { asked += NEXT_SONG.id; false })
        waitFor("asked") { asked.isNotEmpty() && !tracks.isCastRunning() }
        assertTrue(renderer.commands.isEmpty())

        tracks.castSong(NEXT_SONG, admit = { asked += NEXT_SONG.id; true })
        waitFor("cast") { "Play" in renderer.commands }
        assertEquals(listOf(NEXT_SONG.id, NEXT_SONG.id), asked)
    }

    @Test
    fun aRejectedStartPositionIsNotTreatedAsPlayed() {
        host.next = null
        renderer.rejects += "Seek"
        monitor.startPollingLoop(device, connectionGen)

        // 渲染器还停在 STOPPED/00:00 打开流
        tracks.castSong(NEXT_SONG, startPositionMs = 179_000L)

        waitFor("start position rejected") { "Seek" in renderer.commands && host.playing == true }
        monitor.nudgePolling()
        Thread.sleep(300L)
        assertTrue(host.endedGenerations.isEmpty())
        assertEquals(0L, session.castState.remotePositionMs)
    }

    @Test
    fun aGaplessRendererThatUpdatesTheUriBeforeTheTimeDoesNotLoseTheNextTrack() {
        prequeueNext()
        val nextUrl = checkNotNull(tracks.queuedNext).streamUrl
        renderer.plays("0:02:58", "0:02:59")
        renderer.plays("0:02:59", "0:00:00", "0:00:01", "0:00:02", uri = nextUrl)

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun aShortStopRightAfterAGaplessTransitionIsNotTheEndOfTheNextTrack() {
        prequeueNext()
        val nextUrl = checkNotNull(tracks.queuedNext).streamUrl
        renderer.plays("0:02:58", "0:02:59")
        renderer.plays("0:02:59", uri = nextUrl)
        renderer.reports("STOPPED", "0:00:00", uri = nextUrl)
        renderer.plays("0:00:00", "0:00:01", uri = nextUrl)

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun aSingleZeroNearTheEndIsIgnored() {
        prequeueNext()
        renderer.plays("0:02:55", "0:00:00", "0:02:56", "0:02:57")

        poll { renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
        assertFalse(progress.rendererReplaysAtEof(device.udn))
        assertEquals(listOf(175_000L, 176_000L, 177_000L), host.positions.distinct())
    }

    @Test
    fun aReplayIsKeptWhenTheSameSongIsNext() {
        host.current = NEXT_SONG
        // 刚切到单曲循环，预取还没准备好
        renderer.plays("0:02:59", "0:00:00", "0:00:01", "0:00:02")

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun aRepeatedSongIsNotSwitchedBeforeItsEnd() {
        host.current = NEXT_SONG
        progress.markRendererReplayedAtEof(device.udn)
        prequeueNext()
        renderer.plays("0:02:59.900", "0:00:00", "0:00:01")

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertEquals(listOf(NEXT_SONG.id), host.advancedTo)
    }

    @Test
    fun aKnownReplayingRendererIsSwitchedJustBeforeTheEnd() {
        progress.markRendererReplayedAtEof(device.udn)
        prequeueNext()
        renderer.plays("0:02:59.900")
        renderer.onPlay = { renderer.plays("0:00:00", "0:00:01") }

        poll { host.advancedTo.isNotEmpty() && renderer.drained }

        assertEquals(listOf("Stop", "SetAVTransportURI", "Play"), renderer.transportCommands())
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun shortMetadataDoesNotCutTheEndingOff() {
        progress.markRendererReplayedAtEof(device.udn)
        prequeueNext()
        renderer.duration = "0:03:05"
        renderer.plays("0:02:59.900", "0:03:00", "0:03:01")

        poll { renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
    }

    @Test
    fun aPausePressedDuringTheSwitchIsKept() {
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.beforeCommand["SetAVTransportURI"] = { commands.pauseRemote() }

        poll { host.playing == false && host.advancedTo.isNotEmpty() }

        assertFalse("Play" in renderer.transportCommands())
        assertEquals(DlnaTransportState.PAUSED_PLAYBACK, session.castState.transportState)
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun aPausePressedAfterPlayWasSentIsRepeated() {
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        // 渲染器还没进入 PLAYING，第一次 Pause 被拒绝，随后 Play 才生效
        renderer.rejects += "Pause"
        renderer.beforeCommand["Play"] = {
            commands.pauseRemote()
            waitFor("first pause sent") { "Pause" in renderer.commands }
        }
        renderer.onPlay = { renderer.plays("0:00:00", "0:00:01") }

        poll { host.playing == false && host.advancedTo.isNotEmpty() && renderer.commands.count { it == "Pause" } == 2 }

        assertEquals(DlnaTransportState.PAUSED_PLAYBACK, session.castState.transportState)
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun aTrackPickedDuringTheSwitchIsNotOverwritten() {
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.beforeCommand["Stop"] = {
            session.nextTrackGeneration()
            progress.markTrackUriLoaded(-1L)
            progress.recordLastPlayingSample(42_000L, 1L)
        }

        poll { "Stop" in renderer.transportCommands() }
        Thread.sleep(200L)

        assertEquals(listOf("Stop"), renderer.transportCommands())
        assertTrue(host.advancedTo.isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
        assertEquals(42_000L, progress.lastPlayingPositionMs)
    }

    @Test
    fun aQueueChangeDuringTheSwitchFallsBackToTheNormalTrackEnd() {
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.beforeCommand["Stop"] = { tracks.advanceQueueRevision() }

        poll { host.endedGenerations.isNotEmpty() }

        assertFalse("Play" in renderer.transportCommands())
        assertEquals(listOf(firstTrackGen), host.endedGenerations)
        assertTrue(host.advancedTo.isEmpty())
    }

    @Test
    fun aRejectedUriDuringTheSwitchFallsBackToTheNormalTrackEnd() {
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.rejects += "SetAVTransportURI"

        poll { host.endedGenerations.isNotEmpty() }

        assertEquals(listOf("Stop", "SetAVTransportURI"), renderer.transportCommands())
        assertEquals(listOf(firstTrackGen), host.endedGenerations)
        assertTrue(host.advancedTo.isEmpty())
    }

    @Test
    fun aPauseIsKeptWhenTheSwitchFails() {
        host.current = CURRENT_SONG
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.rejects += setOf("SetAVTransportURI", "Pause")
        renderer.beforeCommand["Stop"] = { commands.pauseRemote() }

        poll { progress.currentTrackUriLoadedGen == -1L }
        Thread.sleep(100L)

        assertEquals(DlnaTransportState.PAUSED_PLAYBACK, session.castState.transportState)
        assertFalse("Play" in renderer.transportCommands())
        assertTrue(host.endedGenerations.isEmpty())
        assertTrue(host.advancedTo.isEmpty())
        assertTrue(session.userPausedOrStopped)
    }

    @Test
    fun aSeekDuringTheSwitchContinuesTheCurrentTrack() {
        host.current = CURRENT_SONG
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.beforeCommand["Stop"] = { commands.seekRemote(45_000L) }

        poll { "Play" in renderer.commands && renderer.commands.last() == "Seek" }

        assertEquals(listOf("Stop", "Stop", "SetAVTransportURI", "Play"), renderer.transportCommands())
        assertEquals(45_000L, session.castState.remotePositionMs)
        assertTrue(host.endedGenerations.isEmpty())
        assertTrue(host.advancedTo.isEmpty())
    }

    @Test
    fun aSeekWhileTheNextTrackIsStartingContinuesTheCurrentTrack() {
        host.current = CURRENT_SONG
        prequeueNext()
        renderer.plays("0:02:59", "0:00:00", "0:00:01")
        renderer.beforeCommand["Play"] = { commands.seekRemote(90_000L) }

        poll { renderer.commands.count { it == "Play" } == 2 && renderer.commands.last() == "Seek" }

        assertEquals(2, renderer.commands.count { it == "SetAVTransportURI" })
        assertEquals(90_000L, session.castState.remotePositionMs)
        assertTrue(host.endedGenerations.isEmpty())
        assertTrue(host.advancedTo.isEmpty())
    }

    @Test
    fun aRendererThatStopsBrieflyWhileSeekingToTheStartHasNotFinished() {
        prequeueNext()
        renderer.plays("0:00:44", "0:00:45")
        renderer.onDrained = {
            commands.seekRemote(0L)
            waitFor("seek accepted") { seek.isSeekAccepted() }
            renderer.plays("0:00:45")
            renderer.reports("STOPPED", "0:00:00")
        }

        poll { "Seek" in renderer.commands && renderer.drained }
        // 缓冲比 seek 的保护时间还长
        seek.clearPendingSeek()
        renderer.reports("STOPPED", "0:00:00", "0:00:00")
        renderer.plays("0:00:00", "0:00:01")
        monitor.nudgePolling()
        waitFor("playing again") { renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
        assertTrue(host.advancedTo.isEmpty())
    }

    @Test
    fun seekingIntoTheTailIsNotAReplayWhileTheSeekIsStillPending() {
        prequeueNext()
        renderer.plays("0:00:00", "0:00:01")
        renderer.onDrained = {
            commands.seekRemote(175_000L)
            waitFor("seek accepted") { seek.isSeekAccepted() }
            renderer.plays("0:00:01", "0:00:02", "0:02:55", "0:02:56")
        }

        poll { "Seek" in renderer.commands && renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun seekingToTheLastSecondFromTheStartIsNotAReplayWhileTheSeekIsStillPending() {
        prequeueNext()
        renderer.plays("0:00:01", "0:00:02")
        renderer.onDrained = {
            commands.seekRemote(179_950L)
            waitFor("seek accepted") { seek.isSeekAccepted() }
            Thread.sleep(100L)
            renderer.plays("0:00:02", "0:00:02", "0:02:59")
        }

        poll { "Seek" in renderer.commands && renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun stoppingTheRendererAfterARejectedSeekIsNotTheEndOfTheTrack() {
        prequeueNext()
        renderer.plays("0:00:44", "0:00:45")
        renderer.rejects += "Seek"
        renderer.onDrained = {
            commands.seekRemote(90_000L)
            waitFor("seek rejected") { "Seek" in renderer.commands && progress.lastPlayingPositionMs == 45_000L }
            renderer.reports("STOPPED", "0:00:00", "0:00:00")
        }

        poll { "Seek" in renderer.commands && renderer.drained && host.playing == false }

        assertTrue(renderer.transportCommands().isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
        assertTrue(host.advancedTo.isEmpty())
    }

    @Test
    fun seekingIntoTheTailStillNoticesTheReplay() {
        host.next = null
        renderer.plays("0:00:44", "0:00:45")
        renderer.onDrained = {
            commands.seekRemote(179_950L)
            waitFor("seek accepted") { seek.isSeekAccepted() }
            Thread.sleep(100L)
            renderer.plays("0:00:00", "0:00:01")
        }

        poll { host.endedGenerations.isNotEmpty() }

        assertEquals(listOf(firstTrackGen), host.endedGenerations)
    }

    @Test
    fun aRejectedSeekThatWasAlreadyReplacedIsNotRetriedOnResume() {
        commands.pauseRemote()
        waitFor("paused") { host.playing == false }
        renderer.rejects += "Seek"
        renderer.beforeCommand["Seek"] = { commands.seekRemote(0L) }

        commands.seekRemote(179_000L)

        waitFor("both seeks handled") { renderer.commands.count { it == "Seek" } == 2 && seek.isSeekAccepted() }
        Thread.sleep(100L)
        assertEquals(null, seek.pendingPausedSeekMs)
        assertEquals(0L, session.castState.remotePositionMs)
    }

    @Test
    fun seekingBackFromTheTailIsNotMistakenForAReplay() {
        prequeueNext()
        renderer.plays("0:02:58", "0:02:59")
        renderer.onDrained = {
            commands.seekRemote(0L)
            // 渲染器先继续上报 seek 前的位置，随后才回到片头
            renderer.plays("0:02:59", "0:00:00", "0:00:01", "0:00:02")
        }

        poll { "Seek" in renderer.commands && renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
    }

    @Test
    fun aRejectedSeekAfterASuccessfulOneDoesNotReviveTheOldTail() {
        prequeueNext()
        val guard = DlnaSeekGuard(progress, seek, session.sessionStateLock)
        progress.recordLastPlayingSample(179_000L, monotonicBootElapsedMs())
        guard.completed(guard.begin(0L, monotonicBootElapsedMs(), firstTrackGen), monotonicBootElapsedMs())
        guard.failed(guard.begin(60_000L, monotonicBootElapsedMs(), firstTrackGen))
        renderer.plays("0:00:00", "0:00:01", "0:00:02")

        poll { renderer.drained }

        assertTrue(renderer.transportCommands().isEmpty())
        assertTrue(host.endedGenerations.isEmpty())
    }

    private fun prequeueNext() {
        tracks.scheduleNextTrackPrequeue(device, connectionGen, firstTrackGen)
        waitFor("next track prequeued") { tracks.queuedNext?.sentToRenderer == true }
    }

    private fun poll(until: () -> Boolean) {
        monitor.startPollingLoop(device, connectionGen)
        waitFor("polling outcome", until)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for $what: commands=${renderer.commands}, $host" }
            Thread.sleep(5L)
        }
    }

    private fun preparedNext() = LosslessSourceResolver.ResolutionOutcome.Ready(
        snapshot = snapshot("next", NEXT_TRACK_MS),
        streamContent = DlnaMediaServer.StreamContent.FileContent(audioFile, "audio/flac", ""),
        streamExtension = "flac",
        coverBytes = null,
        qualityReport = DlnaAudioQualityReport()
    )

    private fun snapshot(title: String, durationMs: Long) = DlnaPlaybackSnapshot(
        generationId = 1L, songKey = title, title = title, artist = "", album = "", durationMs = durationMs,
        streamPath = "", contentType = "audio/flac", protocolInfo = "", totalBytes = 1L,
        sampleRateHz = 44_100, bitDepth = 16, channelCount = 2, streamMode = DlnaStreamMode.ORIGINAL_FLAC
    )

    private class ScriptedRenderer : Interceptor {
        private class Sample(val state: String, val time: String, val uri: String)

        private val script = ConcurrentLinkedDeque<Sample>()
        val commands = CopyOnWriteArrayList<String>()
        val beforeCommand = ConcurrentHashMap<String, () -> Unit>()

        /** 下一次收到这些命令时返回 HTTP 错误 */
        val rejects: MutableSet<String> = ConcurrentHashMap.newKeySet()
        var onPlay: () -> Unit = {}
        var onDrained: (() -> Unit)? = null
        var afterPositionQuery: () -> Unit = {}
        var duration = "0:03:00"

        @Volatile
        private var uri = "http://phone/current.flac"

        @Volatile
        private var last = Sample("PLAYING", "0:01:00", uri)

        @Volatile
        var drained = false
            private set

        fun plays(vararg times: String, uri: String = this.uri) = reports("PLAYING", *times, uri = uri)

        fun reports(state: String, vararg times: String, uri: String = this.uri) {
            drained = false
            times.forEach { script += Sample(state, it, uri) }
        }

        fun transportCommands() = commands.filter { it in setOf("Stop", "SetAVTransportURI", "Play", "Pause") }

        override fun intercept(chain: Interceptor.Chain): Response {
            val action = checkNotNull(chain.request().header("SOAPACTION")).substringAfter('#').trim('"')
            val rejected = rejects.remove(action)
            val values = when (action) {
                "GetTransportInfo" -> mapOf("CurrentTransportState" to (script.peek() ?: last).state)
                "GetPositionInfo" -> positionInfo()
                else -> {
                    execute(action, chain, rejected)
                    emptyMap()
                }
            }
            val fields = values.entries.joinToString("") { "<${it.key}>${it.value}</${it.key}>" }
            val body = "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>" +
                "<u:${action}Response xmlns:u=\"${UpnpXmlParser.SERVICE_AV_TRANSPORT}\">$fields</u:${action}Response>" +
                "</s:Body></s:Envelope>"
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (rejected) 503 else 200).message(if (rejected) "Rejected" else "OK")
                .body(body.toResponseBody()).build()
        }

        private fun positionInfo(): Map<String, String> {
            val sample = script.poll()
            if (sample == null) {
                val next = onDrained
                onDrained = null
                if (next != null) next() else drained = true
            } else {
                last = sample
            }
            if (!drained) afterPositionQuery()
            return mapOf("RelTime" to last.time, "TrackDuration" to duration, "TrackURI" to last.uri)
        }

        private fun execute(action: String, chain: Interceptor.Chain, rejected: Boolean) {
            commands += action
            beforeCommand.remove(action)?.invoke()
            if (rejected) return
            when (action) {
                "SetAVTransportURI" -> {
                    val body = okio.Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                    uri = body.substringAfter("<CurrentURI>").substringBefore("</CurrentURI>")
                    script.clear()
                    last = Sample("STOPPED", "0:00:00", uri)
                }
                "Play" -> onPlay()
                "Pause" -> {
                    script.clear()
                    last = Sample("PAUSED_PLAYBACK", last.time, uri)
                }
            }
        }
    }

    private class RecordingHost : PlayerSyncHost {
        @Volatile
        var next: SongItem? = NEXT_SONG

        @Volatile
        var current: SongItem? = null

        @Volatile
        var playing: Boolean? = null
        val positions = CopyOnWriteArrayList<Long>()
        val advancedTo = CopyOnWriteArrayList<Long>()
        val endedGenerations = CopyOnWriteArrayList<Long>()

        override fun onDlnaPlaybackStateChanged(isPlaying: Boolean, positionMs: Long, durationMs: Long) {
            playing = isPlaying
            positions += positionMs
        }

        override fun onDlnaTrackEnded(generationId: Long) {
            endedGenerations += generationId
        }

        override fun onDlnaGaplessTransitionedToNext(expectedSong: SongItem, audioInfo: PlaybackAudioInfo?) {
            advancedTo += expectedSong.id
            positions.clear()
            next = null
        }

        override fun peekNextAutoTrack(): SongItem? = next
        override suspend fun resolveSongUrlForDlna(song: SongItem, forPrequeue: Boolean): DlnaUrlResolution =
            DlnaUrlResolution.Success(SongUrlResult.Success("http://source/next.flac"))

        override fun onSwitchToDlnaPauseLocal(willAutoPlay: Boolean) = Unit
        override fun onSwitchBackToLocal(resumePositionMs: Long, wasPlaying: Boolean) = Unit
        override fun onDlnaCastError(message: String) = error(message)
        override fun currentSong(): SongItem? = current
        override fun currentPositionMs(): Long = 0L
        override fun isLocalPlaying(): Boolean = false
        override fun toString() = "playing=$playing, advanced=$advancedTo, ended=$endedGenerations"
    }

    private object QualityHost : DlnaSessionPlayerHost {
        override fun isYouTubeMusicTrack(song: SongItem) = false
        override fun isBiliTrack(song: SongItem) = false
        override fun effectiveBiliQuality() = ""
        override fun effectiveNeteaseQuality() = ""
        override fun isUsbPlaybackActiveForKeepAlive() = false
        override fun isAppInForeground() = true
    }

    private companion object {
        const val TRACK_MS = 180_000L
        const val NEXT_TRACK_MS = 200_000L
        val CURRENT_SONG = SongItem(
            id = 1L, name = "current", artist = "", album = "", albumId = 0L, durationMs = TRACK_MS, coverUrl = null
        )
        val NEXT_SONG = SongItem(
            id = 2L, name = "next", artist = "", album = "", albumId = 0L, durationMs = NEXT_TRACK_MS, coverUrl = null
        )
    }
}
