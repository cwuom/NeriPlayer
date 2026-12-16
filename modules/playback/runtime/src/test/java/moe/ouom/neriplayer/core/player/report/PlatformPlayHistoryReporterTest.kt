package moe.ouom.neriplayer.core.player.report

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.runtime.report.PlatformPlayReportEvent
import moe.ouom.neriplayer.core.player.runtime.report.PlatformPlayReportTracker
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.playback.BiliPlayHistoryTarget
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlatformPlayHistoryReporterTest {
    private var elapsed = 0L
    private var epoch = 1_765_000_000_000L
    private val port = FakePort()

    @Test
    fun `netease listen over thirty seconds is scrobbled once with listened seconds`() = runTest {
        val reporter = reporter(PlayHistorySyncFlags(netease = true))
        play(reporter, netease(1L), listenMs = 95_000)
        reporter.onPlayerState(netease(2L), playing = true, positionMs = 0L)
        drain()

        assertEquals(listOf(1L to 95L), port.scrobbles)
    }

    @Test
    fun `netease scrobble carries the song duration and whether it played to the end`() = runTest {
        val reporter = reporter(PlayHistorySyncFlags(netease = true))
        val shortSong = netease(1L).copy(durationMs = 40_000L)
        play(reporter, shortSong, listenMs = 39_500)
        reporter.onPlayerState(netease(2L), playing = true, positionMs = 0L)
        elapsed += 50_000
        reporter.onPlayerState(netease(2L), playing = true, positionMs = 50_000L)
        reporter.onPlayerState(null, playing = false, positionMs = 0L)
        drain()

        assertEquals(listOf(1L to 39L, 2L to 50L), port.scrobbles)
        assertEquals(listOf(40L to true, 240L to false), port.scrobbleDetails)
    }

    @Test
    fun `local file tagged as a netease song is scrobbled to that song`() = runTest {
        val reporter = reporter(PlayHistorySyncFlags(netease = true, bili = true))
        val tagged = localFile("/music/tagged.flac").copy(sourceStableKey = "347230|netease|")
        play(reporter, tagged, listenMs = 95_000)
        play(reporter, localFile("/music/untagged.flac"), listenMs = 95_000)
        play(reporter, localFile("/music/video.m4a").copy(sourceStableKey = "170001|bilibili|"), listenMs = 95_000)
        reporter.onPlayerState(null, playing = false, positionMs = 0L)
        drain()

        assertEquals(listOf(347230L to 95L), port.scrobbles)
        assertTrue(port.biliReports.isEmpty())
    }

    @Test
    fun `short skips and disabled switches never reach netease`() = runTest {
        val enabled = reporter(PlayHistorySyncFlags(netease = true))
        play(enabled, netease(1L), listenMs = 12_000)
        enabled.onPlayerState(netease(2L), playing = true, positionMs = 0L)

        val disabled = reporter(PlayHistorySyncFlags(bili = true))
        play(disabled, netease(3L), listenMs = 90_000)
        disabled.onPlayerState(null, playing = false, positionMs = 0L)
        drain()

        assertTrue(port.scrobbles.isEmpty())
    }

    @Test
    fun `signed out netease account is skipped`() = runTest {
        port.neteaseLogin = false
        val reporter = reporter(PlayHistorySyncFlags(netease = true))
        play(reporter, netease(1L), listenMs = 60_000)
        reporter.onPlayerState(null, playing = false, positionMs = 0L)
        drain()

        assertTrue(port.scrobbles.isEmpty())
    }

    @Test
    fun `bili progress is reported in order and finishes with the completed marker`() = runTest {
        val song = bili(durationMs = 40_000)
        val reporter = reporter(PlayHistorySyncFlags(bili = true))
        reporter.onPlayerState(song, playing = true, positionMs = 0L)
        elapsed += 16_000
        reporter.onPlayerState(song, playing = true, positionMs = 16_000L)
        elapsed += 23_000
        reporter.onPlayerState(song, playing = true, positionMs = 39_000L)
        reporter.onPlayerState(netease(9L), playing = true, positionMs = 0L)
        drain()

        assertEquals(listOf(16L, 39L, -1L), port.biliReports.map { it.second })
        assertEquals(1, port.biliResolutions)
        assertTrue(port.scrobbles.isEmpty())
    }

    @Test
    fun `bili song without a resolvable target is dropped`() = runTest {
        port.biliTarget = null
        val reporter = reporter(PlayHistorySyncFlags(bili = true))
        play(reporter, bili(), listenMs = 20_000)
        drain()

        assertTrue(port.biliReports.isEmpty())
    }

    @Test
    fun `both platforms enabled report each song only to its own platform`() = runTest {
        val reporter = reporter(PlayHistorySyncFlags(netease = true, bili = true))
        play(reporter, netease(1L), listenMs = 40_000)
        reporter.onPlayerState(bili(durationMs = 100_000L), playing = true, positionMs = 0L)
        elapsed += 16_000
        reporter.onPlayerState(bili(durationMs = 100_000L), playing = true, positionMs = 16_000L)
        reporter.onPlayerState(null, playing = false, positionMs = 0L)
        drain()

        assertEquals(listOf(1L to 40L), port.scrobbles)
        assertEquals(listOf(16L, 16L), port.biliReports.map { it.second })
    }

    @Test
    fun `turning sync off drops reports that are still queued`() = runTest {
        val reporter = reporter(PlayHistorySyncFlags(netease = true, bili = true))
        play(reporter, netease(1L), listenMs = 60_000)
        reporter.onPlayerState(bili(), playing = true, positionMs = 0L)
        play(reporter, bili(), listenMs = 20_000)
        reporter.onPlayerState(null, playing = false, positionMs = 0L)

        reporter.updateFlags(PlayHistorySyncFlags(bili = true))
        reporter.close()
        drain()

        assertTrue(port.scrobbles.isEmpty())
        assertTrue(port.biliReports.isEmpty())
    }

    @Test
    fun `turning bilibili off while its target is resolving skips the heartbeat`() = runTest {
        val gate = CompletableDeferred<Unit>()
        port.resolveGate = gate
        val reporter = reporter(PlayHistorySyncFlags(netease = true, bili = true))
        play(reporter, bili(), listenMs = 20_000)
        runCurrent()

        reporter.updateFlags(PlayHistorySyncFlags(netease = true))
        gate.complete(Unit)
        drain()

        assertEquals(1, port.biliResolutions)
        assertTrue(port.biliReports.isEmpty())
    }

    @Test
    fun `closing the reporter abandons a report that is waiting on the network`() = runTest {
        val gate = CompletableDeferred<Unit>()
        port.resolveGate = gate
        val reporter = reporter(PlayHistorySyncFlags(bili = true))
        play(reporter, bili(), listenMs = 20_000)
        runCurrent()

        reporter.close()
        reporter.updateFlags(PlayHistorySyncFlags(bili = true))
        gate.complete(Unit)
        drain()

        assertTrue(port.biliReports.isEmpty())
    }

    @Test
    fun `listening before a platform is enabled is not reported after enabling it`() = runTest {
        val reporter = reporter(PlayHistorySyncFlags(bili = true))
        play(reporter, netease(1L), listenMs = 90_000)

        reporter.updateFlags(PlayHistorySyncFlags(netease = true, bili = true))
        reporter.onPlayerState(netease(1L), playing = true, positionMs = 90_000L)
        elapsed += 5_000
        reporter.onPlayerState(netease(1L), playing = true, positionMs = 95_000L)
        reporter.onPlayerState(netease(2L), playing = true, positionMs = 0L)
        drain()

        assertTrue(port.scrobbles.isEmpty())
    }

    @Test
    fun `a new video paired with the previous track position is not marked as finished`() = runTest {
        val reporter = reporter(PlayHistorySyncFlags(bili = true))
        play(reporter, netease(1L), listenMs = 39_000)
        val next = bili(durationMs = 40_000L)
        reporter.onPlayerState(next, playing = true, positionMs = 39_000L)
        reporter.onPlayerState(next, playing = false, positionMs = 39_000L)
        elapsed += 200
        reporter.onPlayerState(next, playing = false, positionMs = 0L)
        reporter.onPlayerState(next, playing = true, positionMs = 0L)
        elapsed += 16_000
        reporter.onPlayerState(next, playing = true, positionMs = 16_000L)
        drain()

        assertEquals(listOf(16L), port.biliReports.map { it.second })
    }

    @Test
    fun `netease policy accepts a finished short song only when half of it was heard`() {
        val shortSong = netease(1L).copy(durationMs = 40_000L)

        assertTrue(shouldScrobbleNetease(finished(shortSong, listenedMs = 20_000L, completed = true)))
        assertFalse(shouldScrobbleNetease(finished(shortSong, listenedMs = 19_000L, completed = true)))
        assertFalse(shouldScrobbleNetease(finished(shortSong, listenedMs = 25_000L, completed = false)))
        assertFalse(
            shouldScrobbleNetease(PlatformPlayReportEvent.Heartbeat(shortSong, positionMs = 0L, listenedMs = 60_000L))
        )
    }

    @Test
    fun `platform target follows the song source rather than the audio fallback`() {
        val serverRef = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "track-7")
        assertEquals(PlatformPlayHistoryTarget.Netease(7L), platformPlayHistoryTarget(netease(7L)))
        assertEquals(PlatformPlayHistoryTarget.Bili, platformPlayHistoryTarget(bili()))
        assertEquals(PlatformPlayHistoryTarget.Server(serverRef), platformPlayHistoryTarget(server(serverRef)))
        assertNull(platformPlayHistoryTarget(netease(7L).copy(channelId = "local", album = "Local")))
        assertEquals(-1L, biliPlayedSeconds(finished(bili(), listenedMs = 1L, completed = true)))
    }

    @Test
    fun `server listen over thirty seconds is scrobbled once with the listen start timestamp`() = runTest {
        val ref = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "track-1")
        val reporter = reporter(PlayHistorySyncFlags(server = true))
        play(reporter, server(ref), listenMs = 45_000)
        epoch = 1_765_000_045_000L
        reporter.onPlayerState(netease(2L), playing = true, positionMs = 0L)
        drain()

        // Subsonic 的 time 是开始收听的时刻，切歌时的墙钟减去这次收听经过的 45 秒
        assertEquals(listOf(ref to 1_765_000_000_000L), port.serverScrobbles)
        assertTrue(port.scrobbles.isEmpty())
    }

    @Test
    fun `server scrobble start time never goes before the epoch`() {
        assertEquals(1_765_000_000_000L, serverScrobbleStartedAtMs(1_765_000_045_000L, sinceStartMs = 45_000L))
        assertEquals(1_765_000_045_000L, serverScrobbleStartedAtMs(1_765_000_045_000L, sinceStartMs = -1L))
        assertEquals(1L, serverScrobbleStartedAtMs(10_000L, sinceStartMs = 60_000L))
    }

    @Test
    fun `server scrobble keeps the first play time when the listen was paused`() = runTest {
        val ref = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "track-4")
        val song = server(ref)
        val reporter = reporter(PlayHistorySyncFlags(server = true))
        play(reporter, song, listenMs = 20_000)
        reporter.onPlayerState(song, playing = false, positionMs = 20_000L)
        elapsed += 3_600_000
        reporter.onPlayerState(song, playing = true, positionMs = 20_000L)
        elapsed += 25_000
        reporter.onPlayerState(song, playing = true, positionMs = 45_000L)
        epoch = 1_765_000_000_000L + 20_000 + 3_600_000 + 25_000

        reporter.onPlayerState(netease(2L), playing = true, positionMs = 0L)
        drain()

        // 只听了 45 秒，但中间暂停了一小时，开始时间仍是第一次播放的时刻
        assertEquals(listOf(ref to 1_765_000_000_000L), port.serverScrobbles)
    }

    @Test
    fun `short server skips and disabled switch never scrobble server`() = runTest {
        val ref = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "track-2")
        val enabled = reporter(PlayHistorySyncFlags(server = true))
        play(enabled, server(ref), listenMs = 10_000)
        enabled.onPlayerState(null, playing = false, positionMs = 0L)

        val disabled = reporter(PlayHistorySyncFlags(netease = true))
        play(disabled, server(ref), listenMs = 60_000)
        disabled.onPlayerState(null, playing = false, positionMs = 0L)
        drain()

        assertTrue(port.serverScrobbles.isEmpty())
    }

    @Test
    fun `server policy accepts a finished short song only when half of it was heard`() {
        val ref = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "short-1")
        val shortSong = server(ref, durationMs = 40_000L)

        assertTrue(shouldScrobbleServer(finished(shortSong, listenedMs = 20_000L, completed = true)))
        assertFalse(shouldScrobbleServer(finished(shortSong, listenedMs = 19_000L, completed = true)))
        assertFalse(shouldScrobbleServer(finished(shortSong, listenedMs = 25_000L, completed = false)))
        assertFalse(
            shouldScrobbleServer(PlatformPlayReportEvent.Heartbeat(shortSong, positionMs = 0L, listenedMs = 60_000L))
        )
    }

    @Test
    fun `listening to server track before enabling sync is not scrobbled after enabling`() = runTest {
        val ref = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "track-3")
        val song = server(ref)
        val reporter = reporter(PlayHistorySyncFlags(netease = true))
        play(reporter, song, listenMs = 90_000)

        reporter.updateFlags(PlayHistorySyncFlags(netease = true, server = true))
        reporter.onPlayerState(song, playing = true, positionMs = 90_000L)
        elapsed += 5_000
        reporter.onPlayerState(song, playing = true, positionMs = 95_000L)
        reporter.onPlayerState(null, playing = false, positionMs = 0L)
        drain()

        assertTrue(port.serverScrobbles.isEmpty())
    }

    private val reporters = mutableListOf<PlatformPlayHistoryReporter>()

    // 先让消费者发完已排队的请求，再关闭队列，测试结束时不会留下挂起的协程
    private fun TestScope.drain() {
        advanceUntilIdle()
        reporters.forEach(PlatformPlayHistoryReporter::close)
    }

    private fun TestScope.reporter(flags: PlayHistorySyncFlags) = PlatformPlayHistoryReporter(
        scope = this,
        port = port,
        songKey = { "${it.channelId}:${it.id}" },
        newTracker = { PlatformPlayReportTracker(songKey = { "${it.channelId}:${it.id}" }, nowElapsedMs = { elapsed }) },
        nowEpochMs = { epoch }
    ).also {
        it.updateFlags(flags)
        reporters += it
    }

    private fun play(reporter: PlatformPlayHistoryReporter, song: SongItem, listenMs: Long) {
        reporter.onPlayerState(song, playing = true, positionMs = 0L)
        elapsed += listenMs
        reporter.onPlayerState(song, playing = true, positionMs = listenMs)
    }

    private fun finished(song: SongItem, listenedMs: Long, completed: Boolean) = PlatformPlayReportEvent.Finished(
        song, positionMs = listenedMs, listenedMs = listenedMs, completed = completed, sinceStartMs = listenedMs
    )

    private fun netease(id: Long) = SongItem(
        id = id, name = "n$id", artist = "a", album = "Netease", albumId = 0L,
        durationMs = 240_000L, coverUrl = null, channelId = "netease"
    )

    private fun localFile(path: String) = SongItem(
        id = path.hashCode().toLong(), name = path.substringAfterLast('/'), artist = "a", album = "__local_files__",
        albumId = 0L, durationMs = 240_000L, coverUrl = null, mediaUri = path, localFilePath = path,
        channelId = "local", audioId = path.hashCode().toString()
    )

    private fun bili(durationMs: Long = 240_000L) = SongItem(
        id = 170001L, name = "video", artist = "up", album = "Bilibili|279786|BV17x411w7KC", albumId = 0L,
        durationMs = durationMs, coverUrl = null, channelId = "bilibili", audioId = "170001", subAudioId = "279786"
    )

    private fun server(ref: ServerSongRef, durationMs: Long = 240_000L) = SongItem(
        id = ref.numericId, name = "track", artist = "artist", album = "album", albumId = 0L,
        durationMs = durationMs, coverUrl = null, mediaUri = ref.mediaUri,
        channelId = ServerSongRef.CHANNEL, audioId = ref.audioId
    )

    private class FakePort : PlatformPlayHistoryPort {
        var neteaseLogin = true
        var biliTarget: BiliPlayHistoryTarget? = BiliPlayHistoryTarget(170001L, 279786L, "BV17x411w7KC")
        val scrobbles = mutableListOf<Pair<Long, Long>>()
        val scrobbleDetails = mutableListOf<Pair<Long, Boolean>>()
        val biliReports = mutableListOf<Pair<BiliPlayHistoryTarget, Long>>()
        val serverScrobbles = mutableListOf<Pair<ServerSongRef, Long>>()
        var biliResolutions = 0
        var resolveGate: CompletableDeferred<Unit>? = null

        override fun neteaseSignedIn(): Boolean = neteaseLogin
        override suspend fun biliSignedIn(): Boolean = true
        override suspend fun scrobbleNetease(songId: Long, listenedSec: Long, durationSec: Long, completed: Boolean) {
            scrobbles += songId to listenedSec
            scrobbleDetails += durationSec to completed
        }

        override suspend fun resolveBiliTarget(song: SongItem): BiliPlayHistoryTarget? {
            biliResolutions++
            resolveGate?.await()
            return biliTarget
        }

        override suspend fun reportBiliProgress(target: BiliPlayHistoryTarget, playedSec: Long) {
            biliReports += target to playedSec
        }

        override suspend fun scrobbleServer(ref: ServerSongRef, timeMs: Long) {
            serverScrobbles += ref to timeMs
        }
    }
}
