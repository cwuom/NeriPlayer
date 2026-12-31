package moe.ouom.neriplayer.kmp

import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.kmp.app.HearingCertainty
import moe.ouom.neriplayer.kmp.app.HearingState
import moe.ouom.neriplayer.kmp.app.HearingTrouble
import moe.ouom.neriplayer.kmp.app.RecognitionDevice
import moe.ouom.neriplayer.kmp.app.RecognitionSink
import moe.ouom.neriplayer.kmp.app.SongRecognition
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlayerController

class SongRecognitionTest {
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()))
    private val main = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + main)
    private var answer = FOUND
    private val http = FakeHttp { answer }
    /** 有值时网络卡着，等它完成才给答复 */
    private var gate: CompletableDeferred<Unit>? = null
    private val line = object : HttpTransport {
        override suspend fun execute(request: HttpRequest): HttpResponse {
            gate?.await()
            return http.execute(request)
        }
    }
    private val journal = object : PlaybackJournal {
        override suspend fun recordPlay(song: Song) = Unit
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = Unit
        override suspend fun save(name: String, value: String?) = Unit
        override suspend fun load(name: String): String? = null
    }
    private val player = PlayerController({ song, _ -> ResolvedStream(url = "https://example.com/${song.id}", cacheKey = song.key) }, journal, main).also { it.attach(SilentEngine()) }
    private val device = FakeDevice()
    private val recognition = NeteaseTransport(line).let { transport ->
        SongRecognition(scope, NeteaseApi(transport), BiliApi(line), line, LibraryStore(context), SongEditStore(context), player)
    }.also { it.attach(device) }

    @AfterTest
    fun close() = scope.cancel()

    @Test
    fun aSongIsRecognizedWithoutAnAccount() = hearing {
        recognition.listen()
        val state = finished()
        val heard = state.songs.first()
        assertEquals("晴空" to "林夏", heard.song.title to heard.song.artist)
        assertEquals("netease:7", heard.song.key)
        assertEquals(200_000, heard.song.durationMs)
        assertEquals("https://p1.music.126.net/a.jpg", heard.song.coverUrl)
        assertEquals(HearingCertainty.HIGH, heard.certainty)
        assertEquals("晴空 (Live)", state.songs[1].song.title)
        assertEquals(heard.song, recognition.adopt(heard))
        assertTrue(device.isClosed)
        val requests = http.requests.filter { "audio/match" in it.url }
        assertTrue(requests.isNotEmpty())
        assertTrue(requests.all { request -> request.headers.keys.none { it.equals("Cookie", ignoreCase = true) } })
    }

    @Test
    fun theRingFollowsTheSound() = hearing {
        device.stopsAfter = 7
        recognition.listen()
        withTimeout(5_000) { while (recognition.ring.heightAt(10) < 0.05f) { recognition.ring.advance(0.016f); delay(5) } }
        assertTrue(recognition.ring.lightAt(10) > recognition.ring.lightAt(80))
        recognition.stop()
        assertFalse(recognition.current.isRunning)
    }

    @Test
    fun musicPausesForListeningAndStaysPaused() = hearing {
        player.play(songs(2), 0, shuffle = false)
        playing()
        recognition.listen()
        withTimeout(5_000) { device.opened.first { it } }
        assertEquals(PlaybackStatus.PAUSED, player.current.status)
        assertEquals("晴空", finished().songs.first().song.title)
        assertTrue(device.isClosed)
        delay(200)
        assertFalse(player.current.wantsToPlay)
    }

    /** 录满十五秒麦克风就关了。这时只是在等答复，也不能自己放起歌来 */
    @Test
    fun musicStaysPausedWhileTheAnswerIsStillOnItsWay() = hearing {
        player.play(songs(2), 0, shuffle = false)
        playing()
        val answered = CompletableDeferred<Unit>().also { gate = it }
        recognition.listen()
        withTimeout(5_000) { device.opened.first { it } }
        delay(200)
        assertTrue(recognition.current.isRunning)
        assertFalse(player.current.wantsToPlay)
        answered.complete(Unit)
        assertEquals("晴空", finished().songs.first().song.title)
        delay(200)
        assertFalse(player.current.wantsToPlay)
    }

    @Test
    fun musicStaysPausedWhenHeadphonesWerePulledOutMeanwhile() = hearing {
        player.play(songs(2), 0, shuffle = false)
        playing()
        recognition.listen()
        withTimeout(5_000) { device.opened.first { it } }
        player.onOutputDisconnected()
        finished()
        delay(200)
        assertFalse(player.current.wantsToPlay)
    }

    /** 断网停在这一首，自己会等着接上。录音时网络回来了，也不能响 */
    @Test
    fun aSongWaitingForTheNetworkDoesNotComeBackWhileListening() = hearing {
        player.play(songs(2), 0, shuffle = false)
        playing()
        for (token in 1L..2L) {
            player.onFailed(token, "timed out", network = true)
            withTimeout(5_000) { player.state.first { if (token == 1L) it.stream != null else it.status == PlaybackStatus.FAILED } }
        }
        recognition.listen()
        withTimeout(5_000) { device.opened.first { it } }
        player.onNetworkAvailable()
        assertEquals(PlaybackStatus.FAILED, player.current.status)
        finished()
        player.onNetworkAvailable()
        delay(200)
        assertEquals(PlaybackStatus.FAILED, player.current.status)
        // 自己再点播放，照样能放
        player.resume()
        assertTrue(player.current.wantsToPlay)
    }

    /** 本来就停着，点了一张歌单正在取，或者挂断电话后要接着放：开始听以后都不算了 */
    @Test
    fun listeningCallsOffWhateverWasAboutToPlay() = hearing {
        player.play(songs(2), 0, shuffle = false)
        playing()
        player.beginInterruption(wasPlaying = true)
        player.onPlaybackChanged(1, playing = false, buffering = false)
        val before = player.choose()
        recognition.listen()
        withTimeout(5_000) { device.opened.first { it } }
        assertTrue(player.intent != before)
        player.resumeAfterInterruption()
        finished()
        assertFalse(player.current.wantsToPlay)
    }

    @Test
    fun limitsAndBrokenMicrophonesAreToldApart() = hearing {
        answer = """{"code":406,"message":"slow down"}"""
        recognition.listen()
        assertEquals(HearingTrouble.BUSY, finished().trouble)
        assertEquals(1, http.requests.size)
        device.failure = "no input"
        recognition.listen()
        assertEquals(HearingTrouble.MICROPHONE_FAILED, finished().trouble)
        recognition.clear()
        assertNull(recognition.current.trouble)
    }

    @Test
    fun aFileNobodyWaitsForIsNotReadToTheEnd() = hearing {
        device.isSlow = true
        recognition.readFile("/tmp/song.m4a")
        val block = FloatArray(1_600)
        withTimeout(5_000) { device.opened.first { it } }
        assertTrue(device.sink.add(block, block.size))
        recognition.stop()
        // 一分钟要六百块才装满，五十块以内就不收了，才是因为停下
        val taken = (1..50).takeWhile { delay(20); device.sink.add(block, block.size) }.size
        assertTrue(taken < 50, "停下以后还在收")
    }

    @Test
    fun filesAreHeardTheSameWay() = hearing {
        recognition.readFile("/tmp/song.m4a")
        assertEquals("晴空", finished().songs.first().song.title)
        device.failure = "not a sound"
        recognition.readFile("/tmp/notes.txt")
        assertEquals(HearingTrouble.FILE_UNREADABLE, finished().trouble)
    }

    private fun hearing(block: suspend () -> Unit) = runBlocking { withContext(main) { block() } }

    private suspend fun finished(): HearingState {
        withTimeout(20_000) { while (recognition.current.isRunning) delay(10) }
        return recognition.current
    }

    private suspend fun playing() {
        withTimeout(5_000) { player.state.first { it.stream != null } }
        player.onPlaybackChanged(1, playing = true, buffering = false)
    }

    /** 一口气把声音全交出去，不用真的等十几秒 */
    private class FakeDevice : RecognitionDevice {
        val opened = MutableStateFlow(false)
        var isClosed = false
        var failure: String? = null
        var stopsAfter = 20
        lateinit var sink: RecognitionSink
        /** 文件读得很慢，声音由测试一块一块交 */
        var isSlow = false

        override fun openMicrophone(sink: RecognitionSink) {
            this.sink = sink
            isClosed = false
            opened.value = true
            failure?.let { return sink.fail(it) }
            deliver(sink, stopsAfter)
        }

        override fun closeMicrophone(onClosed: () -> Unit) {
            isClosed = true
            onClosed()
        }

        override fun readFile(path: String, seconds: Int, sink: RecognitionSink) {
            this.sink = sink
            opened.value = true
            if (isSlow) return
            failure?.let { return sink.fail(it) }
            deliver(sink, 20)
            sink.finish()
        }

        private fun deliver(sink: RecognitionSink, seconds: Int) {
            val block = FloatArray(RecognitionSink.SAMPLE_RATE / 10)
            for (part in 0 until seconds * 10) {
                for (index in block.indices) block[index] = 0.5f * sin((part * block.size + index) * 0.1f)
                if (!sink.add(block, block.size)) return
            }
        }
    }

    private companion object {
        const val FOUND = """{"code":200,"data":{"result":[{"startTime":40000,"song":{"id":7,"name":"晴空","artists":[{"id":3,"name":"林夏"}],
            "album":{"id":9,"name":"清晨","picUrl":"http://p1.music.126.net/a.jpg"},"duration":200000,"popularity":90}},
            {"startTime":40000,"song":{"id":8,"name":"晴空 (Live)","artists":[{"id":3,"name":"林夏"}],"album":{"id":10,"name":"现场"},"duration":215000,"popularity":40}}]}}"""
    }
}
