package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.bilibili.skip.BiliSponsorBlockSegment
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.AudioEngine
import moe.ouom.neriplayer.kmp.playback.EngineItem
import moe.ouom.neriplayer.kmp.playback.FailedPlay
import moe.ouom.neriplayer.kmp.playback.FailureAnswer
import moe.ouom.neriplayer.kmp.playback.FinishedPlay
import moe.ouom.neriplayer.kmp.playback.LimitAnswer
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.LocalAction
import moe.ouom.neriplayer.kmp.playback.PlayQueue
import moe.ouom.neriplayer.kmp.playback.PlaySession
import moe.ouom.neriplayer.kmp.playback.PlaybackGate
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlaybackOptions
import moe.ouom.neriplayer.kmp.playback.PlaybackRoom
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus
import moe.ouom.neriplayer.kmp.playback.PlaybackWatcher
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.PlayerState
import moe.ouom.neriplayer.kmp.playback.QueueStart
import moe.ouom.neriplayer.kmp.playback.RepeatMode

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerTest {
    private class FakeEngine : AudioEngine {
        val loaded = mutableListOf<Triple<EngineItem, Long, Boolean>>()
        var queued: EngineItem? = null
        var skips = 0
        var stops = 0
        val seeks = mutableListOf<Long>()
        var position = 0L
        var isPlaying = false
        override fun prepareForLoad() = Unit
        override fun load(item: EngineItem, startMs: Long, autoplay: Boolean) {
            loaded += Triple(item, startMs, autoplay)
            isPlaying = autoplay
            queued = null
            position = startMs
        }
        override fun enqueueNext(item: EngineItem?) { queued = item }
        override fun skipToEnqueued() { skips++ }
        override fun play() { isPlaying = true }
        override fun pause() { isPlaying = false }
        override fun stop() { stops++ }
        override fun seek(positionMs: Long) { seeks += positionMs; position = positionMs }
        override fun setRate(rate: Float) = Unit
        override fun positionMs(): Long = position
        val last get() = loaded.last().first
    }

    private class FakeJournal : PlaybackJournal {
        val played = mutableListOf<String>()
        val heard = mutableListOf<Pair<String, Long>>()
        val values = mutableMapOf<String, String>()
        val writes = mutableListOf<String>()
        var refusesTogether = false
        var unreadable: String? = null
        /** 读几次以后就好了 */
        var failuresLeft = Int.MAX_VALUE
        var savingMs = 0L
        override suspend fun recordPlay(song: Song) { played += song.id }
        val sessions = mutableListOf<ListeningSession>()
        override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) {
            heard += song.id to heardMs
            sessions += session
        }
        override suspend fun save(name: String, value: String?) {
            writes += name
            if (value == null) values.remove(name) else values[name] = value
        }
        override suspend fun saveTogether(values: Map<String, String?>) {
            check(!refusesTogether) { "磁盘满了" }
            delay(savingMs)
            values.forEach { (name, value) -> save(name, value) }
        }
        var isBroken = false
        override suspend fun load(name: String): String? {
            check(!isBroken && (name != unreadable || failuresLeft-- <= 0)) { "读不出来" }
            return values[name]
        }
        val positions = mutableMapOf<String, Long>()
        override suspend fun rememberPosition(song: Song, positionMs: Long) { positions[song.id] = positionMs }
        override suspend fun rememberedPosition(song: Song): Long = positions[song.id] ?: 0L
    }

    private class FakeWatcher : PlaybackWatcher {
        val events = mutableListOf<String>()
        override fun onHeard(session: PlaySession) = Unit
        override fun onPaused(session: PlaySession) { events += "pause ${session.song.id}" }
        override fun onFinished(session: PlaySession, completed: Boolean) {
            events += "${if (completed) "end" else "leave"} ${session.song.id} ${(session.heardMs / 1000).toInt()}"
        }
    }

    private class Rig(scope: TestScope, val journal: FakeJournal = FakeJournal()) {
        val engine = FakeEngine()
        val resolved = mutableListOf<String>()
        var failures: Map<String, ErrorKind> = emptyMap()
        var gate: CompletableDeferred<Unit>? = null
        var segments: List<BiliSponsorBlockSegment> = emptyList()
        /** 这些歌只给试听 */
        var previews: Set<String> = emptySet()
        /** 这些歌换成了哔哩哔哩的声音 */
        var replaced: Set<String> = emptySet()
        val watcher = FakeWatcher()
        val player = PlayerController(
            source = { song: Song, options: PlaybackOptions ->
                resolved += song.id
                gate?.await()
                failures[song.id]?.let { throw NeriException(it, "test") }
                ResolvedStream(url = "https://example.com/${song.id}", cacheKey = "${song.key}:${options.quality(song.platform)}",
                    resolvedAtMs = scope.testScheduler.currentTime, videoId = song.id, isPreview = song.id in previews,
                    replacement = Platform.BILIBILI.takeIf { song.id in replaced })
            },
            journal = journal,
            dispatcher = StandardTestDispatcher(scope.testScheduler),
            skips = { _, _, _, marked -> if (marked) segments else emptyList() },
            watcher = watcher,
            now = { scope.testScheduler.currentTime }
        ).also { it.attach(engine) }
        val state get() = player.current
    }

    private fun rig(block: suspend TestScope.(Rig) -> Unit) = runTest {
        val rig = Rig(this)
        try { block(rig) } finally { rig.player.close() }
    }

    private fun TestScope.playing(rig: Rig, count: Int = 3, index: Int = 0) {
        rig.player.play(songs(count), index, shuffle = false)
        runCurrent()
        rig.player.onPlaybackChanged(rig.engine.last.token, playing = true, buffering = false)
    }

    /** 不让放 [refused] 里的歌，问过谁都记下来 */
    private class FakeGate(var refused: Set<String> = emptySet()) : PlaybackGate {
        val asked = mutableListOf<String>()
        var allRefused = 0
        var answer: CompletableDeferred<Unit>? = null
        override var asks = true
        override suspend fun mayPlay(song: Song): Boolean {
            asked += song.id
            answer?.await()
            return song.id !in refused
        }
        override fun onAllRefused() { allRefused++ }
        var quality: AudioQuality? = null
        override val choosesQuality: Boolean get() = quality != null
        override suspend fun chosen(song: Song, options: PlaybackOptions): PlaybackOptions = quality?.let { options.copy(netease = it) } ?: options
        override var asksWhenLimited = false
        override suspend fun limited(song: Song, stream: ResolvedStream?): LimitAnswer? = LimitAnswer.SKIP.takeIf { asksWhenLimited }
        val failed = mutableListOf<FailedPlay>()
        var onFailed: ((Int) -> FailureAnswer?)? = null
        override fun onFailure(scope: CoroutineScope, failure: FailedPlay, failuresInRow: Int, decide: (FailureAnswer) -> Unit): Boolean {
            failed += failure
            val answer = onFailed?.invoke(failed.size) ?: return false
            scope.launch { decide(answer) }
            return true
        }
    }

    private fun Rig.guard(vararg refused: String) = FakeGate(refused.toSet()).also { player.gate = it }

    @Test
    fun songsAModCallsUnplayableStayOutOfTheQueue() = rig { rig ->
        val mixed = songs(6).map { if (it.id in setOf("1", "3", "6")) it.copy(blockedReason = "这首歌下架了") else it }
        fun play(index: Int): Pair<List<String>, String?> {
            rig.player.play(mixed, index, shuffle = false)
            runCurrent()
            return rig.state.queue.songs.map { it.id } to rig.state.song?.id
        }
        assertEquals(listOf("2", "4", "5") to "4", play(3))
        assertEquals("2", play(0).second, "播放全部从第一首放得了的开始")
        assertEquals("4", play(2).second)
        assertEquals("5", play(5).second, "后面没有放得了的，就放最后一首")

        rig.player.play(mixed.filter { it.blockedReason != null }, 0, shuffle = false)
        rig.player.play(emptyList(), 0, shuffle = false)
        runCurrent()
        assertEquals("5", rig.state.song?.id, "一首都放不了时原来的继续放")

        rig.player.play(mixed, -1, shuffle = true)
        assertEquals(setOf("2", "4", "5"), rig.state.queue.songs.mapTo(HashSet()) { it.id })
    }

    @Test
    fun aRefusedSongIsSkippedWithoutCountingAsAFailure() = rig { rig ->
        val gate = rig.guard("1", "2")
        rig.player.play(songs(4), 0, shuffle = false)
        advanceTimeBy(1_000)
        assertEquals(listOf("1", "2", "3"), gate.asked)
        assertEquals("3", rig.state.song?.id)
        assertEquals(1, rig.engine.loaded.size)
        assertEquals(0, gate.allRefused)
        assertNull(rig.state.error)
    }

    @Test
    fun aGateChoosesTheQualityUntilTheUserDoes() = rig { rig ->
        val gate = rig.guard()
        gate.quality = AudioQuality.LOSSLESS
        playing(rig)
        assertEquals("${rig.state.song?.key}:LOSSLESS", rig.engine.last.stream.cacheKey)
        // 模组改了主意，正在放的这首不跟着重来，下一首才用新的
        gate.quality = AudioQuality.STANDARD
        rig.player.next()
        runCurrent()
        assertEquals("${rig.state.song?.key}:STANDARD", rig.engine.last.stream.cacheKey)
    }

    @Test
    fun aGateMayTryAgainOrStopAtASongThatFails() = rig { rig ->
        val gate = rig.guard()
        gate.onFailed = { if (it < 3) FailureAnswer.RETRY else FailureAnswer.STOP }
        rig.failures = mapOf("1" to ErrorKind.UNAVAILABLE)
        val heard = mutableListOf<FailedPlay>()
        val listening = launch { rig.player.failures.collect { heard += it } }
        runCurrent()
        rig.player.play(songs(3), 0, shuffle = false)
        advanceTimeBy(5_000)
        assertEquals(listOf("1", "1", "1"), rig.resolved)
        assertEquals("1", rig.state.song?.id)
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        assertEquals(3, heard.size)
        assertFalse(heard.first().hadStream)
        listening.cancel()
    }

    @Test
    fun aGateThatSkipsMovesOnToTheNextSong() = rig { rig ->
        val gate = rig.guard()
        gate.onFailed = { FailureAnswer.SKIP }
        rig.failures = mapOf("1" to ErrorKind.UNAVAILABLE)
        rig.player.play(songs(3), 0, shuffle = false)
        advanceTimeBy(5_000)
        assertEquals("2", rig.state.song?.id)
        // 断网不是这首歌的错，不问
        rig.failures = mapOf("3" to ErrorKind.OFFLINE)
        rig.player.next()
        advanceTimeBy(5_000)
        assertEquals(listOf("1"), gate.failed.map { it.song.id })
    }

    @Test
    fun theSongsBesideAreKnownBeforeTheyPlay() = rig { rig ->
        playing(rig, count = 3, index = 0)
        assertEquals("2", rig.player.songBeside(1)?.id)
        assertEquals("3", rig.player.songBeside(-1)?.id)
        assertTrue(rig.player.canStep)
        rig.player.play(songs(1), 0, shuffle = false)
        assertNull(rig.player.songBeside(1))
        assertFalse(rig.player.canStep)
    }

    @Test
    fun playbackStopsOnceEverySongWasRefused() = rig { rig ->
        val gate = rig.guard("1", "2", "3")
        rig.player.setRepeat(RepeatMode.ALL)
        rig.player.play(songs(3), 1, shuffle = false)
        advanceTimeBy(5_000)
        assertEquals(listOf("2", "3", "1"), gate.asked)
        assertEquals(1, gate.allRefused)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertTrue(rig.engine.loaded.isEmpty())
        // 再按一次播放要重新问，不能记着上一轮
        gate.refused = emptySet()
        rig.player.resume()
        advanceTimeBy(1_000)
        assertEquals(1, rig.engine.loaded.size)
    }

    @Test
    fun aRefusedSongOnRepeatStillMovesOn() = rig { rig ->
        rig.guard("1")
        rig.player.setRepeat(RepeatMode.ONE)
        rig.player.play(songs(2), 0, shuffle = false)
        advanceTimeBy(1_000)
        assertEquals("2", rig.state.song?.id)
    }

    @Test
    fun songsThatMustBeAskedAboutAreNotPreparedAhead() = rig { rig ->
        val gate = rig.guard()
        playing(rig)
        advanceTimeBy(10_000)
        assertNull(rig.engine.queued)
        assertEquals(listOf("1"), gate.asked)
        gate.asks = false
        rig.player.onGateChanged()
        advanceTimeBy(10_000)
        assertNotNull(rig.engine.queued)
        gate.asks = true
        rig.player.onGateChanged()
        assertNull(rig.engine.queued)
        rig.player.next()
        advanceTimeBy(1_000)
        assertEquals(listOf("1", "2"), gate.asked)
        assertEquals("2", rig.state.song?.id)
    }

    /** 模组还没回答就换歌了，那个回答不能影响新的歌 */
    @Test
    fun aLateAnswerDoesNotTouchTheNextSong() = rig { rig ->
        val gate = rig.guard("1")
        val answer = CompletableDeferred<Unit>().also { gate.answer = it }
        rig.player.play(songs(3), 0, shuffle = false)
        runCurrent()
        gate.answer = null
        rig.player.next()
        advanceTimeBy(1_000)
        answer.complete(Unit)
        advanceTimeBy(1_000)
        assertEquals("2", rig.state.song?.id)
        assertEquals(1, rig.engine.loaded.size)
    }

    @Test
    fun changingTheQualityDoesNotAskAgain() = rig { rig ->
        val gate = rig.guard()
        playing(rig)
        rig.player.changeOptions(rig.player.options.copy(netease = AudioQuality.LOSSLESS), reloadCurrent = true)
        advanceTimeBy(1_000)
        assertEquals(2, rig.engine.loaded.size)
        assertEquals(listOf("1"), gate.asked)
    }

    @Test
    fun aQueueStartTellsThePlainOrderAndWhoStartedIt() = rig { rig ->
        val starts = mutableListOf<QueueStart>()
        val listening = launch { rig.player.queueStarts.collect(starts::add) }
        runCurrent()
        rig.player.play(songs(5), 2, shuffle = true)
        rig.player.playFromMod(songs(2), 1)
        runCurrent()
        assertEquals(listOf("1", "2", "3", "4", "5"), starts.first().songs.map { it.id })
        assertEquals(listOf(2 to false, 1 to true), starts.map { it.index to it.isFromMod })
        listening.cancel()
    }

    @Test
    fun rearrangingKeepsTheSongThatIsPlaying() = rig { rig ->
        playing(rig, count = 4, index = 1)
        val all = songs(4)
        assertFalse(rig.player.rearrange(all.reversed(), all))
        assertTrue(rig.player.rearrange(all, listOf(all[3], all[1], all[0])))
        assertEquals(listOf("4", "2", "1"), rig.state.queue.songs.map { it.id })
        assertEquals("2", rig.state.song?.id)
        // 漏掉了正在放的歌
        assertTrue(rig.player.rearrange(rig.state.queue.songs, listOf(all[2])))
        assertEquals(listOf("2", "3"), rig.state.queue.songs.map { it.id })
        assertEquals(1, rig.engine.loaded.size)
    }

    @Test
    fun rearrangingAShuffledQueueChangesTheOrderBehindIt() = rig { rig ->
        rig.player.play(songs(4), 0, shuffle = true)
        runCurrent()
        val all = songs(4)
        assertTrue(rig.player.rearrange(all, listOf(all[2], all[0], all[1])))
        assertEquals(setOf("1", "2", "3"), rig.state.queue.songs.map { it.id }.toSet())
        rig.player.toggleShuffle()
        assertEquals(listOf("3", "1", "2"), rig.state.queue.songs.map { it.id })
    }

    @Test
    fun aFinishedPlayTellsWhetherTheSongEndedByItself() = rig { rig ->
        val plays = mutableListOf<FinishedPlay>()
        val listening = launch { rig.player.finishedPlays.collect(plays::add) }
        playing(rig)
        for (second in 1..5) rig.player.onProgress(rig.engine.last.token, second * 1_000L, 200_000)
        rig.player.next()
        runCurrent()
        rig.player.onPlaybackChanged(rig.engine.last.token, playing = true, buffering = false)
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals(listOf(Triple("1", false, false), Triple("2", true, true)), plays.map { Triple(it.song.id, it.completed, it.ended) })
        assertEquals(5_000L, plays.first().heardMs)
        listening.cancel()
    }

    @Test
    fun loadsThenPreparesTheNextSongAndAdvancesWithoutReloading() = rig { rig ->
        playing(rig)
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)
        assertNull(rig.engine.queued)
        advanceTimeBy(5_000)
        val next = assertNotNull(rig.engine.queued)
        assertEquals("2", next.song.id)
        rig.player.onAdvanced(next.token)
        assertEquals("2", rig.state.song?.id)
        assertEquals(1, rig.engine.loaded.size)
        advanceTimeBy(5_000)
        assertEquals("3", rig.engine.queued?.song?.id)
    }

    /** 移动网络上省着用时，听到一半就切歌不能白下了下一首 */
    @Test
    fun savingDataPreparesTheNextSongNearTheEnd() = rig { rig ->
        rig.player.changeOptions(PlaybackOptions(preparesLate = true), reloadCurrent = false)
        playing(rig)
        rig.player.onProgress(rig.engine.last.token, 1_000, 200_000)
        advanceTimeBy(10_000)
        rig.player.onProgress(rig.engine.last.token, 169_000, 200_000)
        runCurrent()
        assertEquals(listOf("1"), rig.resolved)
        rig.player.onProgress(rig.engine.last.token, 170_000, 200_000)
        runCurrent()
        val next = assertNotNull(rig.engine.queued)
        assertEquals("2", next.song.id)
        rig.player.onAdvanced(next.token)
        advanceTimeBy(10_000)
        assertEquals(listOf("1", "2"), rig.resolved, "刚接上的这首又从头算起")
    }

    @Test
    fun savingDataStillPreparesInTimeForFastPlaybackOutrosAndUnknownLengths() = rig { rig ->
        rig.segments = listOf(BiliSponsorBlockSegment("b", "outro", 150_000, 200_000))
        rig.player.changeOptions(PlaybackOptions(preparesLate = true, skipsSegments = true), reloadCurrent = false)
        fun prepared(song: Song, positionMs: Long, durationMs: Long): Boolean {
            rig.player.play(listOf(song, song("next")), 0, shuffle = false)
            runCurrent()
            rig.player.onPlaybackChanged(rig.engine.last.token, playing = true, buffering = false)
            advanceTimeBy(5_000)
            rig.player.onProgress(rig.engine.last.token, positionMs, durationMs)
            runCurrent()
            return rig.engine.queued != null
        }
        val video = song("BV1", platform = Platform.BILIBILI)
        assertFalse(prepared(video, 119_000, 200_000))
        assertTrue(prepared(video, 120_000, 200_000), "片尾会被跳过，要按片尾开始的地方算")
        rig.segments = listOf(BiliSponsorBlockSegment("b", "sponsor", 100_000, 160_000), BiliSponsorBlockSegment("c", "outro", 150_000, 199_500))
        val joined = song("BV2", platform = Platform.BILIBILI)
        assertFalse(prepared(joined, 69_000, 200_000))
        assertTrue(prepared(joined, 70_000, 200_000), "接在一起的两段会一起跳过")
        assertTrue(prepared(song("1").copy(durationMs = 0), 1_000, 0), "不知道有多长就不能等")
        rig.player.changeRate(2f)
        assertTrue(prepared(song("1"), 140_000, 200_000), "两倍速时还剩一分钟就只有半分钟了")
    }

    /** 离开移动网络，或者关掉了省电 */
    @Test
    fun theNextSongIsPreparedAtOnceWhenDataIsNoLongerSaved() = rig { rig ->
        rig.player.changeOptions(PlaybackOptions(preparesLate = true), reloadCurrent = false)
        playing(rig)
        rig.player.onProgress(rig.engine.last.token, 1_000, 200_000)
        advanceTimeBy(10_000)
        assertNull(rig.engine.queued)
        rig.player.changeOptions(PlaybackOptions(), reloadCurrent = false)
        runCurrent()
        assertEquals("2", rig.engine.queued?.song?.id)
    }

    @Test
    fun fastSkippingOnlyLoadsTheLastSong() = rig { rig ->
        rig.gate = CompletableDeferred()
        rig.player.play(songs(5), 0, false)
        runCurrent()
        repeat(3) { rig.player.next(); runCurrent() }
        rig.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf("4"), rig.engine.loaded.map { it.first.song.id })
    }

    @Test
    fun playingOneSongKeepsTheRestOfTheQueue() = rig { rig ->
        playing(rig)
        rig.player.playNow(song("x"))
        runCurrent()
        assertEquals("x", rig.state.song?.id)
        assertEquals("1", rig.state.queue.songs.first().id)
        assertEquals("2", rig.state.queue.upcoming()?.id)
        // 正在放的那首不重来
        val loads = rig.engine.loaded.size
        rig.player.playNow(song("x"))
        runCurrent()
        assertEquals(loads, rig.engine.loaded.size)
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)
    }

    @Test
    fun staleCallbacksAreIgnored() = rig { rig ->
        playing(rig)
        val old = rig.engine.last.token
        rig.player.next()
        runCurrent()
        rig.player.onEnded(old)
        rig.player.onFailed(old, "late")
        rig.player.onProgress(old, 99_000, 200_000)
        assertEquals("2", rig.state.song?.id)
        assertEquals(2, rig.engine.loaded.size)
        assertEquals(0, rig.player.positionMs())
    }

    @Test
    fun expiredUrlIsResolvedAgainFromTheSamePosition() = rig { rig ->
        playing(rig)
        rig.player.onProgress(rig.engine.last.token, 60_000, 200_000)
        rig.player.onFailed(rig.engine.last.token, "403")
        runCurrent()
        assertEquals(60_000, rig.engine.loaded.last().second)
        assertEquals("1", rig.state.song?.id)
        rig.player.onFailed(rig.engine.last.token, "403")
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertEquals("1", rig.state.skippedSong?.id)
    }

    @Test
    fun unavailableSongsAreSkippedButNotForever() = rig { rig ->
        rig.failures = (1..20).associate { it.toString() to ErrorKind.UNAVAILABLE }
        rig.player.play(songs(20), 0, false)
        advanceTimeBy(100)
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        assertEquals(5, rig.resolved.size)
        assertEquals(ErrorKind.UNAVAILABLE, rig.state.error)
    }

    @Test
    fun songsThatStartAndBreakAtOnceDoNotBurnThroughTheQueue() = rig { rig ->
        rig.player.play(songs(30), 0, shuffle = false)
        repeat(80) {
            runCurrent()
            if (rig.state.status == PlaybackStatus.FAILED) return@repeat
            val token = rig.engine.last.token
            rig.player.onPlaybackChanged(token, playing = true, buffering = false)
            rig.player.onFailed(token, "broken")
        }
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        assertEquals(5, rig.resolved.toSet().size)
    }

    @Test
    fun beingOfflineStopsInsteadOfBurningThroughTheQueue() = rig { rig ->
        rig.failures = mapOf("1" to ErrorKind.OFFLINE)
        rig.player.play(songs(3), 0, false)
        runCurrent()
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        assertEquals("1", rig.state.song?.id)
        rig.failures = emptyMap()
        rig.player.togglePlay()
        runCurrent()
        assertEquals("1", rig.engine.last.song.id)
    }

    @Test
    fun networkReturnResumesOnlyWhatTheOutageStopped() = rig { rig ->
        rig.failures = mapOf("1" to ErrorKind.OFFLINE)
        rig.player.play(songs(3), 0, false)
        runCurrent()
        rig.failures = emptyMap()
        rig.player.onNetworkAvailable()
        runCurrent()
        assertEquals("1", rig.engine.last.song.id)
        rig.player.pause()
        rig.player.onNetworkAvailable()
        runCurrent()
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertEquals(1, rig.engine.loaded.size)
    }

    /** 平台能连上、音频服务器太慢时，每首都会断；跳过去只会一首首废掉 */
    @Test
    fun aStalledDownloadWaitsInsteadOfSkipping() = rig { rig ->
        playing(rig)
        rig.player.onProgress(rig.engine.last.token, 60_000, 200_000)
        repeat(2) {
            rig.player.onFailed(rig.engine.last.token, "timed out", network = true)
            runCurrent()
        }
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        assertEquals("1", rig.state.song?.id)
        assertNull(rig.state.skippedSong)
        // 系统没有通知网络变化，自己过一会儿再试
        advanceTimeBy(16_000)
        assertEquals(3, rig.engine.loaded.size)
        assertEquals(60_000, rig.engine.loaded.last().second)
        assertTrue(rig.engine.loaded.last().third)
    }

    @Test
    fun interruptionCancelsBothNetworkResumeTriggers() = rig { rig ->
        playing(rig)
        repeat(2) {
            rig.player.onFailed(rig.engine.last.token, "timed out", network = true)
            runCurrent()
        }
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        val loads = rig.engine.loaded.size
        rig.player.onInterrupted()
        rig.player.onNetworkAvailable()
        advanceTimeBy(16_000)
        assertEquals(loads, rig.engine.loaded.size)
        assertFalse(rig.state.wantsToPlay)
        rig.player.togglePlay()
        runCurrent()
        assertEquals(loads + 1, rig.engine.loaded.size)
        assertTrue(rig.engine.loaded.last().third)
    }

    @Test
    fun anOldOutageDoesNotStartMusicHoursLater() = rig { rig ->
        rig.failures = mapOf("1" to ErrorKind.OFFLINE)
        rig.player.play(songs(3), 0, false)
        advanceTimeBy(6 * 60_000L)
        val tries = rig.resolved.size
        assertTrue(tries in 15..25, "tried $tries times")
        rig.failures = emptyMap()
        advanceTimeBy(3 * 3_600_000L)
        rig.player.onNetworkAvailable()
        runCurrent()
        assertEquals(tries, rig.resolved.size)
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        // 自己点播放照样能放
        rig.player.togglePlay()
        runCurrent()
        assertEquals("1", rig.engine.last.song.id)
    }

    @Test
    fun aFailureFromBeforeDoesNotCostTheNextSongItsRetry() = rig { rig ->
        playing(rig)
        rig.player.onFailed(rig.engine.last.token, "403")
        runCurrent()
        rig.player.next()
        runCurrent()
        rig.player.onFailed(rig.engine.last.token, "403")
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertNull(rig.state.skippedSong)
    }

    /** 上一首快放完时重试过一次，接着自然放到下一首，下一首断了也该先换地址再试 */
    @Test
    fun aRetryNearTheEndDoesNotCostTheNextSongItsOwn() = rig { rig ->
        playing(rig)
        rig.player.onFailed(rig.engine.last.token, "buffer lost")
        runCurrent()
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        rig.player.onFailed(rig.engine.last.token, "buffer lost: HTTP 403")
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertNull(rig.state.skippedSong)
    }

    /** 换地址时这首已经下架了，跳到下一首，下一首照样有自己的一次重试 */
    @Test
    fun aSongThatIsGoneDoesNotCostTheNextSongItsRetry() = rig { rig ->
        playing(rig)
        rig.failures = mapOf("1" to ErrorKind.UNAVAILABLE)
        rig.player.onFailed(rig.engine.last.token, "buffer lost: HTTP 403")
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        rig.player.onFailed(rig.engine.last.token, "buffer lost: HTTP 403")
        runCurrent()
        assertEquals("2", rig.state.song?.id)
    }

    /** 两次断线之间拖过进度，网络回来以后从拖到的地方接着放 */
    @Test
    fun reconnectingKeepsThePlaceChosenBetweenTwoFailures() = rig { rig ->
        playing(rig)
        rig.player.onProgress(rig.engine.last.token, 60_000, 200_000)
        rig.player.onFailed(rig.engine.last.token, "stuck", network = true)
        runCurrent()
        rig.player.seekTo(160_000)
        rig.player.onFailed(rig.engine.last.token, "stuck", network = true)
        runCurrent()
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        rig.player.onNetworkAvailable()
        runCurrent()
        assertEquals(160_000, rig.engine.loaded.last().second)
    }

    /** 换地址时正好断网，网络回来以后刚放起来又断，要再换一次地址，不能直接跳过这首 */
    @Test
    fun reconnectingGivesTheSongItsRetryBack() = rig { rig ->
        playing(rig)
        rig.failures = mapOf("1" to ErrorKind.OFFLINE)
        rig.player.onFailed(rig.engine.last.token, "buffer lost: HTTP 403")
        runCurrent()
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        rig.failures = emptyMap()
        rig.player.onNetworkAvailable()
        runCurrent()
        rig.player.onFailed(rig.engine.last.token, "buffer lost: HTTP 403")
        runCurrent()
        assertEquals("1", rig.state.song?.id)
        assertNull(rig.state.skippedSong)
        // 再失败才算真的放不了
        rig.player.onFailed(rig.engine.last.token, "buffer lost: HTTP 403")
        runCurrent()
        assertEquals("2", rig.state.song?.id)
    }

    @Test
    fun everyJumpIsAnnouncedEvenWhilePaused() = rig { rig ->
        playing(rig)
        rig.player.onProgress(rig.engine.last.token, 60_000, 200_000)
        rig.engine.position = 60_000
        rig.player.pause()
        val before = rig.state.seeks
        rig.player.previous()
        assertEquals("1", rig.state.song?.id)
        assertEquals(before + 1, rig.state.seeks)
        rig.player.setRepeat(RepeatMode.ONE)
        rig.player.onEnded(rig.engine.last.token)
        assertEquals(before + 2, rig.state.seeks)
    }

    /** 按键先回到开头，滑动和模组直接换到上一首 */
    @Test
    fun steppingBackDoesNotRestartTheSong() = rig { rig ->
        playing(rig)
        rig.player.onProgress(rig.engine.last.token, 60_000, 200_000)
        rig.engine.position = 60_000
        val before = rig.state.queue.index
        rig.player.next()
        runCurrent()
        rig.engine.position = 60_000
        rig.player.stepBack()
        assertEquals(before, rig.state.queue.index)
    }

    @Test
    fun pausingWhileLoadingKeepsQuietUntilResumed() = rig { rig ->
        rig.gate = CompletableDeferred()
        rig.player.play(songs(2), 0, false)
        runCurrent()
        rig.player.togglePlay()
        rig.gate!!.complete(Unit)
        runCurrent()
        assertTrue(rig.engine.loaded.isEmpty())
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        rig.player.togglePlay()
        runCurrent()
        assertTrue(rig.engine.loaded.single().third)
    }

    @Test
    fun endOfQueueParksAtTheStart() = rig { rig ->
        playing(rig, count = 1)
        rig.player.onEnded(rig.engine.last.token)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertEquals(listOf(0L), rig.engine.seeks)
        assertEquals("1", rig.state.song?.id)
    }

    /** 停在开头后再点播放不会重新加载，但算新的一次，模组和平台上报都要知道 */
    @Test
    fun playingTheParkedSongAgainIsANewPlay() = rig { rig ->
        val plays = mutableListOf<FinishedPlay>()
        val listening = launch { rig.player.finishedPlays.collect(plays::add) }
        playing(rig, count = 1)
        val token = rig.engine.last.token
        for (second in 1..5) rig.player.onProgress(token, second * 1_000L, 200_000)
        rig.player.onEnded(token)
        rig.player.resume()
        for (second in 1..3) rig.player.onProgress(token, second * 1_000L, 200_000)
        rig.player.pause()
        rig.player.resume()
        rig.player.onEnded(token)
        runCurrent()
        assertEquals(listOf("end 1 5", "pause 1", "end 1 3"), rig.watcher.events)
        assertEquals(listOf(5_000L, 3_000L), plays.map { it.heardMs })
        assertEquals(1, rig.engine.loaded.size)
        listening.cancel()
    }

    @Test
    fun repeatOneSeeksBackAndCountsAnotherPlay() = rig { rig ->
        playing(rig)
        rig.player.setRepeat(RepeatMode.ONE)
        val token = rig.engine.last.token
        for (second in 1..12) rig.player.onProgress(token, second * 1000L, 200_000)
        runCurrent()
        rig.player.onEnded(token)
        for (second in 1..12) rig.player.onProgress(token, second * 1000L, 200_000)
        runCurrent()
        assertEquals(listOf("1", "1"), rig.journal.played)
        assertEquals(1, rig.engine.loaded.size)
    }

    @Test
    fun skimmingDoesNotCountAsAPlay() = rig { rig ->
        playing(rig)
        val token = rig.engine.last.token
        rig.player.onProgress(token, 1_000, 200_000)
        rig.player.seekTo(150_000)
        rig.player.onProgress(token, 150_500, 200_000)
        runCurrent()
        assertTrue(rig.journal.played.isEmpty())
    }

    @Test
    fun queueEditsReplaceThePreparedSong() = rig { rig ->
        playing(rig)
        advanceTimeBy(5_000)
        assertEquals("2", rig.engine.queued?.song?.id)
        rig.player.playNext(listOf(song("9")))
        assertNull(rig.engine.queued)
        advanceTimeBy(5_000)
        assertEquals("9", rig.engine.queued?.song?.id)
    }

    @Test
    fun removingTheCurrentSongMovesOn() = rig { rig ->
        playing(rig)
        rig.player.removeItem("netease:1")
        runCurrent()
        assertEquals("2", rig.engine.last.song.id)
        rig.player.removeItem("netease:2")
        rig.player.removeItem("netease:3")
        assertEquals(PlaybackStatus.IDLE, rig.state.status)
        assertNull(rig.state.song)
    }

    @Test
    fun sleepTimerPausesAndTrackEndTimerStopsBeforeTheNextSong() = rig { rig ->
        playing(rig)
        rig.player.sleepAfter(15, finishesSong = false)
        advanceTimeBy(14 * 60_000L)
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)
        advanceTimeBy(61_000)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertEquals(0, rig.state.sleepAtMs)

        rig.player.resume()
        rig.player.sleepAtTrackEnd()
        assertNull(rig.engine.queued)
        advanceTimeBy(10_000)
        assertNull(rig.engine.queued)
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertFalse(rig.engine.loaded.last().third)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
    }

    @Test
    fun countdownCanWaitForTheSongToFinish() = rig { rig ->
        playing(rig)
        rig.player.sleepAfter(1, finishesSong = true)
        advanceTimeBy(61_000)
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)
        assertTrue(rig.state.sleepAtTrackEnd)
        assertNull(rig.engine.queued)
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertFalse(rig.state.sleepAtTrackEnd)
    }

    @Test
    fun sleepDuringACallPreventsResuming() = rig { rig ->
        playing(rig)
        rig.player.sleepAfter(1, finishesSong = true)
        rig.player.onInterrupted()
        advanceTimeBy(61_000)
        assertEquals(0L, rig.state.sleepAtMs)
        rig.player.resumeAfterInterruption()
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        rig.player.resume()
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)
    }

    @Test
    fun aListenerEntersSafetyPauseEvenWhenTheEngineStoppedFirst() = rig { rig ->
        playing(rig)
        val events = mutableListOf<String>()
        rig.player.room = object : PlaybackRoom {
            override val isActive = true
            override val isController = false
            override fun allows(song: Song?) = false
            override fun onAction(action: LocalAction, state: PlayerState, positionMs: Long) { error("听众不能控制房间") }
            override fun onFinished(nextIndex: Int, continues: Boolean, positionMs: Long) = Unit
            override fun onSafetyPause() { events += "pause" }
            override fun resumesFromSafetyPause(): Boolean {
                events += "ask"
                return true
            }
        }
        rig.player.onPlaybackChanged(rig.engine.last.token, playing = false, buffering = false)
        rig.player.beginInterruption(wasPlaying = true)
        assertEquals(listOf("pause"), events)
        rig.player.resumeAfterInterruption()
        assertEquals(listOf("pause", "ask"), events)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
    }

    @Test
    fun aCallResumesUnlessPausedOrUnplugged() = rig { rig ->
        playing(rig)
        rig.player.onInterrupted()
        rig.player.onInterrupted()
        rig.player.resumeAfterInterruption()
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)

        rig.player.onPlaybackChanged(rig.engine.last.token, playing = false, buffering = false)
        rig.player.beginInterruption(wasPlaying = true)
        rig.player.resumeAfterInterruption()
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)
        rig.player.onInterrupted()
        rig.player.pause()
        rig.player.resumeAfterInterruption()
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)

        rig.player.resume()
        rig.player.onInterrupted()
        rig.player.onOutputDisconnected()
        rig.player.resumeAfterInterruption()
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
    }

    @Test
    fun countdownWhilePausedLeavesNoTimerBehind() = rig { rig ->
        playing(rig)
        rig.player.sleepAfter(1, finishesSong = true)
        rig.player.pause()
        advanceTimeBy(61_000)
        assertFalse(rig.state.sleepAtTrackEnd)
        assertEquals(0, rig.state.sleepAtMs)
    }

    @Test
    fun queueEndTimerStopsEvenWhenTheListRepeats() = rig { rig ->
        playing(rig, count = 2)
        rig.player.setRepeat(RepeatMode.ALL)
        rig.player.sleepAtQueueEnd()
        advanceTimeBy(5_000)
        assertEquals("2", rig.engine.queued?.song?.id)
        val second = assertNotNull(rig.engine.queued)
        rig.engine.queued = null
        rig.player.onAdvanced(second.token)
        advanceTimeBy(5_000)
        assertNull(rig.engine.queued)
        rig.player.onEnded(second.token)
        runCurrent()
        assertEquals("1", rig.state.song?.id)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertFalse(rig.state.sleepAtQueueEnd)
    }

    @Test
    fun longItemsContinueWhereTheyStoppedAndStartOverOnceFinished() = rig { rig ->
        val hour = 60 * 60_000L
        rig.journal.positions["mix"] = 20 * 60_000L
        rig.player.play(listOf(song("mix", hour), song("2")), 0, shuffle = false)
        runCurrent()
        assertEquals(20 * 60_000L, rig.engine.loaded.single().second)
        val token = rig.engine.last.token
        rig.player.onPlaybackChanged(token, playing = true, buffering = false)
        for (second in 1..12) rig.player.onProgress(token, 20 * 60_000L + second * 1_000, hour)
        rig.player.pause()
        runCurrent()
        assertEquals(20 * 60_000L + 12_000, rig.journal.positions["mix"])
        rig.player.onEnded(token)
        runCurrent()
        assertEquals(0L, rig.journal.positions["mix"])
        assertEquals(null, rig.journal.positions["2"])
    }

    /** 地址还没取到就拖回开头，是真的要从头听，暂停再放也一样。换一首再回来才照旧接着上次的 */
    @Test
    fun draggingALongItemToItsStartIsKept() = rig { rig ->
        val remembered = 20 * 60_000L
        rig.journal.positions["mix"] = remembered
        val list = listOf(song("mix", 60 * 60_000L), song("2"))
        rig.gate = CompletableDeferred()
        rig.player.play(list, 0, shuffle = false)
        runCurrent()
        rig.player.seekTo(0)
        rig.player.pause()
        rig.player.resume()
        rig.gate?.complete(Unit)
        runCurrent()
        assertEquals(0L, rig.engine.loaded.last().second)
        rig.player.next()
        runCurrent()
        rig.journal.positions["mix"] = remembered
        rig.player.previous()
        runCurrent()
        assertEquals("mix" to remembered, rig.engine.loaded.last().let { it.first.song.id to it.second })
    }

    @Test
    fun aLongItemInTheMiddleIsNotPreparedFromItsStart() = rig { rig ->
        rig.journal.positions["mix"] = 20 * 60_000L
        rig.player.play(listOf(song("1"), song("mix", 60 * 60_000L)), 0, shuffle = false)
        runCurrent()
        rig.player.onPlaybackChanged(rig.engine.last.token, playing = true, buffering = false)
        advanceTimeBy(10_000)
        assertNull(rig.engine.queued)
        // 在上一首里拖过进度，不算在这一首头上
        rig.player.seekTo(0)
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals(20 * 60_000L, rig.engine.loaded.last().second)
    }

    @Test
    fun markedSegmentsAreSkippedOnceAndOnlyWhenAsked() = rig { rig ->
        rig.segments = listOf(BiliSponsorBlockSegment("a", "intro", 0, 12_000), BiliSponsorBlockSegment("b", "outro", 180_000, 200_000))
        val video = song("BV1", platform = Platform.BILIBILI)
        rig.player.play(listOf(video, song("2")), 0, shuffle = false)
        runCurrent()
        rig.player.onProgress(rig.engine.last.token, 500, 200_000)
        assertTrue(rig.engine.seeks.isEmpty())
        rig.player.changeOptions(PlaybackOptions(skipsSegments = true), reloadCurrent = false)
        runCurrent()
        rig.player.onProgress(rig.engine.last.token, 1_500, 200_000)
        assertEquals(listOf(12_000L), rig.engine.seeks)
        assertEquals(1, rig.state.skippedSegments)
        // 用户自己拖回片头就是想听
        rig.player.onProgress(rig.engine.last.token, 180_500, 200_000)
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertEquals(2, rig.state.skippedSegments)
    }

    @Test
    fun skippingAnOutroLeavesNothingOnTheNextSong() = rig { rig ->
        rig.segments = listOf(BiliSponsorBlockSegment("b", "outro", 180_000, 200_000))
        rig.player.changeOptions(PlaybackOptions(skipsSegments = true), reloadCurrent = false)
        rig.player.play(listOf(song("BV1", platform = Platform.BILIBILI), song("2").copy(durationMs = 90_000)), 0, shuffle = false)
        runCurrent()
        for (second in 1..180) rig.player.onProgress(rig.engine.last.token, second * 1_000L, 200_000)
        assertEquals("2", rig.state.song?.id)
        assertEquals(90_000, rig.state.durationMs, "上一首的时长不能写到这首上")
        runCurrent()
        assertEquals(listOf("BV1"), rig.journal.played)
    }

    @Test
    fun everyPlayIsReportedOnceWithTheTimeReallyHeard() = rig { rig ->
        playing(rig)
        fun listen(from: Int, to: Int) {
            for (second in from..to) rig.player.onProgress(rig.engine.last.token, second * 1_000L, 200_000)
        }
        listen(1, 20)
        rig.engine.position = 20_000
        rig.player.changeOptions(PlaybackOptions(netease = AudioQuality.LOSSLESS), reloadCurrent = true)
        runCurrent()
        listen(21, 30)
        rig.player.next()
        runCurrent()
        assertEquals(listOf("leave 1 30"), rig.watcher.events)
        listen(1, 198)
        rig.player.setRepeat(RepeatMode.ONE)
        rig.player.onEnded(rig.engine.last.token)
        listen(1, 5)
        rig.player.pause()
        rig.player.clear()
        assertEquals(listOf("leave 1 30", "end 2 198", "pause 2", "leave 2 5"), rig.watcher.events)
    }

    @Test
    fun removingSeveralSongsMovesToTheNextOneLeft() = rig { rig ->
        playing(rig, count = 5, index = 1)
        rig.player.removeItems(listOf("netease:2", "netease:3", "netease:1"))
        runCurrent()
        assertEquals("4", rig.state.song?.id)
        assertEquals(listOf("4", "5"), rig.state.queue.songs.map { it.id })
        rig.player.playNextFromQueue(listOf("netease:5"))
        assertEquals(listOf("4", "5"), rig.state.queue.songs.map { it.id })
        rig.player.removeItems(listOf("netease:4", "netease:5"))
        assertNull(rig.state.song)
    }

    @Test
    fun sessionSurvivesARestart() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        first.player.onProgress(first.engine.last.token, 30_000, 200_000)
        first.player.persistNow()
        advanceTimeBy(1_000)
        first.player.close()

        val second = Rig(this, first.journal)
        second.player.restoreSession()
        assertEquals("2", second.state.song?.id)
        assertEquals(PlaybackStatus.PAUSED, second.state.status)
        assertEquals(30_000, second.player.positionMs())
        assertTrue(second.engine.loaded.isEmpty())
        second.player.togglePlay()
        runCurrent()
        assertEquals(30_000, second.engine.loaded.single().second)
        second.player.close()
    }

    @Test
    fun movingToAnotherSongDoesNotWriteTheWholeQueueAgain() = runTest {
        val first = Rig(this)
        playing(first, count = 5, index = 1)
        advanceTimeBy(1_000)
        val queue = first.journal.values.getValue("playback_queue")
        first.journal.writes.clear()
        first.player.next()
        advanceTimeBy(1_000)
        assertFalse("playback_queue" in first.journal.writes, "歌没有变，只记放到哪一首")
        assertEquals(queue, first.journal.values["playback_queue"])
        first.player.close()

        val second = Rig(this, first.journal)
        second.player.restoreSession()
        assertEquals("3", second.state.song?.id)
        assertEquals(listOf("1", "2", "3", "4", "5"), second.state.queue.songs.map { it.id })
        second.journal.writes.clear()
        second.player.next()
        advanceTimeBy(1_000)
        assertFalse("playback_queue" in second.journal.writes, "重新打开以后也一样")
        second.player.removeItem("netease:1")
        advanceTimeBy(1_000)
        assertTrue("playback_queue" in second.journal.writes)
        second.player.close()

        val third = Rig(this, second.journal)
        third.player.restoreSession()
        assertEquals("4", third.state.song?.id)
        assertEquals(listOf("2", "3", "4", "5"), third.state.queue.songs.map { it.id })
        third.player.close()
    }

    @Test
    fun changingHowTheQueuePlaysIsSaved() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        advanceTimeBy(1_000)
        first.player.setRepeat(RepeatMode.ONE)
        advanceTimeBy(1_000)
        first.player.close()

        val second = Rig(this, first.journal)
        second.player.restoreSession()
        assertEquals(RepeatMode.ONE, second.state.queue.repeat)
        second.player.close()
    }

    /** 重新打开以后停在哪一首的哪里 */
    private suspend fun TestScope.reopened(journal: FakeJournal): Pair<String?, Long> {
        val rig = Rig(this, journal)
        rig.player.restoreSession()
        return (rig.state.song?.id to rig.player.positionMs()).also { rig.player.close() }
    }

    @Test
    fun aSpotThatDoesNotMatchTheSavedQueueStartsOver() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        advanceTimeBy(1_000)
        first.player.close()
        // 存着的队列旧一些，那首歌挪了位置
        assertEquals("3" to 20_000L, reopened(first.journal.also { it.values["playback_spot"] = "0 20000 netease:3" }))
        // 找不到的歌，进度也不能算到别的歌头上
        assertEquals("2" to 0L, reopened(first.journal.also { it.values["playback_spot"] = "2 20000 netease:9" }))
        for (spot in listOf("x", "", "1 netease:3")) {
            first.journal.values["playback_spot"] = spot
            assertEquals("2", reopened(first.journal).first, spot)
        }
    }

    @Test
    fun aSessionSavedByAnOlderVersionIsRestored() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        advanceTimeBy(1_000)
        first.player.close()
        first.journal.values.remove("playback_spot")
        first.journal.values["playback_position"] = "42000"
        assertEquals("2" to 42_000L, reopened(first.journal))

        val second = Rig(this, first.journal)
        second.player.restoreSession()
        second.player.persistNow()
        second.player.close()
        assertFalse("playback_position" in first.journal.values, "不留着，免得以后套到别的歌上")
        assertEquals("2" to 42_000L, reopened(first.journal))
    }

    /** 6a810de1f 那一版真正存下来的样子。升级后第一次读取时一样不能少，隔着一次房间、当时没读出来也是这样，再存出去还是那一版认得的格式 */
    @Test
    fun aQueueWrittenByTheLastReleaseIsRestoredUnchanged() = runTest {
        val shuffled = """{"songs":[{"platform":"BILIBILI","id":"BV1xx","title":"现场","artist":"UP 主","durationMs":300000,"partId":77,"subtitle":"第一部分"},""" +
            """{"platform":"NETEASE","id":"2","title":"歌 2","artist":"歌手","album":"专辑","durationMs":200000,"coverUrl":"https://example.com/2.jpg",""" +
            """"artists":[{"id":"9","name":"歌手"}],"albumId":"8","requiresMembership":true,"albumPosition":1002},""" +
            """{"platform":"LOCAL","id":"目录/3.mp3","title":"歌 3","artist":"","relativePath":"目录/3.mp3"}],"index":1,"repeat":"ALL","shuffled":true,""" +
            """"naturalOrder":["netease:2","local:目录/3.mp3","bili:BV1xx:77"],"playlistId":12,""" +
            """"source":{"platform":"NETEASE","kind":"PLAYLIST","id":"55","title":"歌单","trackCount":3}}"""
        val heartbeat = """{"songs":[{"platform":"NETEASE","id":"1","title":"歌 1","artist":"歌手","durationMs":200000},""" +
            """{"platform":"NETEASE","id":"2","title":"歌 2","artist":"歌手","durationMs":200000}],"index":1,"repeat":"ONE","playlistId":-1,"heartbeat":true,"recommended":["netease:2"]}"""
        for (stored in listOf(shuffled, heartbeat)) for (goesThroughARoom in listOf(false, true)) {
            val journal = FakeJournal()
            journal.values += mapOf("playback_queue" to stored, "playback_position" to "42000")
            val rig = Rig(this, journal)
            if (goesThroughARoom) {
                journal.isBroken = true
                rig.player.restoreSession()
                rig.player.takeOver(GuestControls())
                rig.player.giveBack(restoresQueue = true)
                journal.isBroken = false
                advanceTimeBy(5_000)
            }
            rig.player.restoreSession()
            assertEquals(LenientJson.decodeFromString(PlayQueue.serializer(), stored), rig.state.queue)
            assertEquals(Triple("netease:2", 42_000L, PlaybackStatus.PAUSED), Triple(rig.state.song?.key, rig.player.positionMs(), rig.state.status))
            assertFalse(rig.player.hasUnreadSession)
            assertTrue(rig.engine.loaded.isEmpty(), "只是停在那里，不会自己响")
            rig.player.persistNow()
            rig.player.close()
            assertEquals(mapOf("playback_queue" to stored, "playback_spot" to "1 42000 netease:2"), journal.values.toMap())
        }
    }

    @Test
    fun goingBackToAnOlderVersionInBetweenKeepsWhatItSaved() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        first.player.onProgress(first.engine.last.token, 30_000, 200_000)
        first.player.persistNow()
        val older = first.journal.values.getValue("playback_queue")
        first.player.next()
        first.player.next()
        first.player.persistNow()
        first.player.close()
        // 旧版本只认得另外两条，新的那条原样留着
        first.journal.values["playback_queue"] = older
        first.journal.values["playback_position"] = "42000"
        assertEquals("2" to 42_000L, reopened(first.journal))
    }

    @Test
    fun aSessionThatCannotBeReadIsLeftAlone() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 0)
        advanceTimeBy(1_000)
        first.player.next()
        runCurrent()
        first.player.onProgress(first.engine.last.token, 42_000, 200_000)
        first.player.persistNow()
        first.player.close()
        assertEquals("2" to 42_000L, reopened(first.journal))

        for (name in listOf("playback_queue", "playback_position", "playback_spot")) {
            first.journal.unreadable = name
            val second = Rig(this, first.journal)
            second.player.restoreSession()
            assertNull(second.state.song, name)
            second.player.persistNow()
            second.player.close()
            first.journal.unreadable = null
            assertEquals("2" to 42_000L, reopened(first.journal), name)
            // 只是一时读不了的话，这次就能接着放
            first.journal.unreadable = name
            first.journal.failuresLeft = 1
            assertEquals("2" to 42_000L, reopened(first.journal), name)
            first.journal.failuresLeft = Int.MAX_VALUE
        }
    }

    @Test
    fun anOlderSessionDoesNotNeedTheNewRecord() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        advanceTimeBy(1_000)
        first.player.close()
        first.journal.values["playback_position"] = "42000"
        first.journal.unreadable = "playback_spot"
        assertEquals("2" to 42_000L, reopened(first.journal))
    }

    @Test
    fun pausingWhileTheQueueIsBeingSavedStillWaitsForIt() = runTest {
        val rig = Rig(this)
        playing(rig, count = 3)
        advanceTimeBy(1_000)
        rig.journal.savingMs = 100
        rig.player.play(songs(9).drop(4), 2, shuffle = false)
        val leaving = async { rig.player.persistNow() }
        advanceTimeBy(50)
        assertEquals("1", reopened(rig.journal).first, "还没存完")
        rig.player.pause()
        leaving.await()
        assertEquals("7", reopened(rig.journal).first)
        rig.player.close()
    }

    @Test
    fun aQueueThatCouldNotBeSavedLeavesTheLastOneIntact() = runTest {
        val rig = Rig(this)
        playing(rig, count = 3, index = 1)
        rig.player.onProgress(rig.engine.last.token, 24_000, 200_000)
        rig.player.persistNow()
        advanceTimeBy(1_000)
        assertEquals("2" to 24_000L, reopened(rig.journal))

        rig.journal.refusesTogether = true
        rig.player.removeItem("netease:1")
        rig.player.persistNow()
        advanceTimeBy(1_000)
        assertEquals("2" to 24_000L, reopened(rig.journal))

        rig.journal.refusesTogether = false
        rig.player.onProgress(rig.engine.last.token, 26_000, 200_000)
        rig.player.persistNow()
        advanceTimeBy(1_000)
        assertFalse("netease:1" in rig.journal.values.getValue("playback_queue"), "没存成的下次要补上")
        assertEquals("2" to 26_000L, reopened(rig.journal))

        rig.journal.refusesTogether = true
        rig.player.clear()
        advanceTimeBy(1_000)
        assertEquals("2", reopened(rig.journal).first)
        rig.journal.refusesTogether = false
        rig.player.persistNow()
        assertNull(reopened(rig.journal).first, "清空也要补上")
        rig.player.close()
    }

    @Test
    fun leavingRightAfterChangingTheSongKeepsSongAndPositionTogether() = runTest {
        val rig = Rig(this)
        playing(rig, count = 3)
        rig.player.onProgress(rig.engine.last.token, 60_000, 200_000)
        advanceTimeBy(1_000)
        rig.player.next()
        runCurrent()
        assertEquals("2" to 0L, reopened(rig.journal), "没到存整个队列的时候也要对得上")

        rig.player.play(songs(9).drop(4), 2, shuffle = false)
        rig.player.persistNow()
        assertEquals("7" to 0L, reopened(rig.journal), "等到存好了才算完")
        rig.player.close()
    }

    @Test
    fun leavingBeforeTheSessionIsReadDoesNotEraseIt() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        first.player.onProgress(first.engine.last.token, 30_000, 200_000)
        first.player.persistNow()
        advanceTimeBy(1_000)
        first.player.close()

        val second = Rig(this, first.journal)
        second.player.persistNow()
        advanceTimeBy(1_000)
        second.player.restoreSession()
        assertEquals("2" to 30_000L, second.state.song?.id to second.player.positionMs())
        second.player.close()
    }

    @Test
    fun aSongOfUnknownLengthKeepsItsPosition() = runTest {
        val first = Rig(this)
        first.player.play(songs(2).map { it.copy(durationMs = 0) }, 0, shuffle = false)
        runCurrent()
        first.player.onProgress(first.engine.last.token, 30_000, 200_000)
        first.player.persistNow()
        advanceTimeBy(1_000)
        first.player.close()
        assertEquals("1" to 30_000L, reopened(first.journal))
    }

    @Test
    fun choosingAnotherSongOfTheSameListKeepsTheQueue() = runTest {
        val rig = Rig(this)
        playing(rig, count = 5, index = 1)
        advanceTimeBy(1_000)
        val queue = rig.state.queue
        rig.journal.writes.clear()
        playing(rig, count = 5, index = 3)
        advanceTimeBy(1_000)
        assertTrue(rig.state.queue.hasSameSongs(queue))
        assertFalse("playback_queue" in rig.journal.writes)
        assertEquals("4", reopened(rig.journal).first)

        rig.player.play(songs(5).map { it.copy(title = "换过名字") }, 3, shuffle = false)
        advanceTimeBy(1_000)
        assertFalse(rig.state.queue.hasSameSongs(queue), "歌名换了，界面要跟着换")
        assertTrue("playback_queue" in rig.journal.writes)
        rig.player.close()
    }

    @Test
    fun positionAndModeAreForgottenWhenTheUserWantsThat() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        first.player.setRepeat(RepeatMode.ONE)
        first.player.toggleShuffle()
        first.player.onProgress(first.engine.last.token, 30_000, 200_000)
        first.player.persistNow()
        advanceTimeBy(1_000)
        first.player.close()

        val second = Rig(this, first.journal)
        second.player.changeOptions(PlaybackOptions(keepsPosition = false, keepsMode = false), reloadCurrent = false)
        second.player.restoreSession()
        assertEquals("2", second.state.song?.id)
        assertEquals(0, second.player.positionMs())
        assertEquals(RepeatMode.OFF, second.state.queue.repeat)
        assertFalse(second.state.queue.shuffled)
        assertEquals(listOf("1", "2", "3"), second.state.queue.songs.map { it.id })
        second.player.close()
    }

    @Test
    fun changingQualityReloadsInPlace() = rig { rig ->
        playing(rig)
        rig.engine.position = 42_000
        rig.player.changeOptions(PlaybackOptions(netease = AudioQuality.LOSSLESS), reloadCurrent = true)
        runCurrent()
        assertEquals(42_000, rig.engine.loaded.last().second)
        assertTrue(rig.engine.last.stream.cacheKey.endsWith("LOSSLESS"))
    }

    @Test
    fun oldPreparedAddressIsRenewedBeforeItIsNeeded() = rig { rig ->
        playing(rig)
        advanceTimeBy(5_000)
        val first = assertNotNull(rig.engine.queued)
        advanceTimeBy(11 * 60_000L)
        rig.player.onProgress(rig.engine.last.token, 1_000, 200_000)
        assertEquals(first.token, rig.engine.queued?.token)
        rig.player.onProgress(rig.engine.last.token, 170_000, 200_000)
        advanceTimeBy(5_000)
        assertTrue(assertNotNull(rig.engine.queued).token > first.token)
    }

    @Test
    fun listeningTimeSkipsSeeksAndFollowsTheSong() = rig { rig ->
        playing(rig)
        val token = rig.engine.last.token
        for (second in 1..20) rig.player.onProgress(token, second * 1_000L, 200_000)
        // 拖到后面，中间那段没有听
        rig.player.onProgress(token, 150_000, 200_000)
        for (second in 151..165) rig.player.onProgress(token, second * 1_000L, 200_000)
        runCurrent()
        assertEquals(listOf("1" to 30_000L), rig.journal.heard)
        rig.player.changeRate(2f)
        for (second in 166..175) rig.player.onProgress(token, second * 1_000L, 200_000)
        rig.player.pause()
        runCurrent()
        // 两倍速时十秒的内容只花了五秒
        assertEquals("1" to 10_000L, rig.journal.heard.last())
        assertEquals(2, rig.journal.heard.size)
    }

    /** 按下暂停以后声音还要淡出一会儿，这时放到了头 */
    @Test
    fun aSongThatEndsWhileFadingOutStaysPaused() = rig { rig ->
        for (mode in RepeatMode.entries) {
            rig.player.setRepeat(mode)
            playing(rig)
            val loads = rig.engine.loaded.size
            rig.player.pause()
            rig.player.onEnded(rig.engine.last.token)
            runCurrent()
            assertEquals(PlaybackStatus.PAUSED, rig.state.status, "$mode")
            assertEquals(if (mode == RepeatMode.ONE) "1" else "2", rig.state.song?.id)
            // 单曲循环就在原地回到开头，不用重新加载
            assertEquals(if (mode == RepeatMode.ONE) loads else loads + 1, rig.engine.loaded.size)
            if (mode != RepeatMode.ONE) assertFalse(rig.engine.loaded.last().third)
            rig.player.resume()
            assertEquals(PlaybackStatus.PLAYING, rig.state.status)
        }
        // 下一首已经接好时，引擎会自己接上去
        rig.player.setRepeat(RepeatMode.OFF)
        playing(rig)
        advanceTimeBy(5_000)
        rig.player.pause()
        rig.player.onAdvanced(assertNotNull(rig.engine.queued).token)
        assertEquals("2", rig.state.song?.id)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
    }

    @Test
    fun draggingIntoAnOutroWhilePausedWaitsForPlay() = rig { rig ->
        rig.segments = listOf(BiliSponsorBlockSegment("b", "outro", 180_000, 200_000))
        rig.player.changeOptions(PlaybackOptions(skipsSegments = true), reloadCurrent = false)
        rig.player.play(listOf(song("BV1", platform = Platform.BILIBILI), song("2")), 0, shuffle = false)
        runCurrent()
        val token = rig.engine.last.token
        rig.player.onPlaybackChanged(token, playing = true, buffering = false)
        rig.player.onProgress(token, 1_000, 200_000)
        rig.player.pause()
        rig.player.seekTo(185_000)
        rig.player.onProgress(token, 185_000, 200_000)
        runCurrent()
        assertEquals("BV1", rig.state.song?.id)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        rig.player.resume()
        rig.player.onProgress(token, 186_000, 200_000)
        runCurrent()
        assertEquals("2", rig.state.song?.id)
    }

    /** 定时让单曲循环停在开头以后，再拖进片尾也不该自己响起来 */
    @Test
    fun aRepeatedSongStoppedByTheTimerStaysStopped() = rig { rig ->
        rig.segments = listOf(BiliSponsorBlockSegment("b", "outro", 180_000, 200_000))
        rig.player.changeOptions(PlaybackOptions(skipsSegments = true), reloadCurrent = false)
        rig.player.play(listOf(song("BV1", platform = Platform.BILIBILI)), 0, shuffle = false)
        runCurrent()
        val token = rig.engine.last.token
        rig.player.onPlaybackChanged(token, playing = true, buffering = false)
        rig.player.setRepeat(RepeatMode.ONE)
        rig.player.sleepAtTrackEnd()
        rig.player.onEnded(token)
        rig.player.seekTo(185_000)
        rig.player.onProgress(token, 185_000, 200_000)
        runCurrent()
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertFalse(rig.engine.isPlaying)
        rig.player.resume()
        assertEquals(PlaybackStatus.PLAYING, rig.state.status)
    }

    @Test
    fun aHostWhoPausedAtTheEndDoesNotStartTheNextSongForEveryone() = rig { rig ->
        val ends = mutableListOf<Boolean>()
        for (pauses in listOf(false, true)) {
            rig.player.room = null
            playing(rig)
            rig.player.room = object : PlaybackRoom {
                override val isActive = true
                override val isController = true
                override fun allows(song: Song?) = true
                override fun onAction(action: LocalAction, state: PlayerState, positionMs: Long) = Unit
                override fun onFinished(nextIndex: Int, continues: Boolean, positionMs: Long) { ends += continues }
                override fun onSafetyPause() = Unit
                override fun resumesFromSafetyPause() = false
            }
            if (pauses) rig.player.pause()
            rig.player.onEnded(rig.engine.last.token)
        }
        assertEquals(listOf(true, false), ends)
    }

    /** 房主到点停了以后又拖进片尾，不能让大家接着放 */
    @Test
    fun aHostStoppedByTheTimerDoesNotStartTheRoomAgain() = rig { rig ->
        val ends = mutableListOf<Boolean>()
        rig.segments = listOf(BiliSponsorBlockSegment("b", "outro", 180_000, 200_000))
        rig.player.changeOptions(PlaybackOptions(skipsSegments = true), reloadCurrent = false)
        rig.player.play(listOf(song("BV1", platform = Platform.BILIBILI)), 0, shuffle = false)
        runCurrent()
        val token = rig.engine.last.token
        rig.player.onPlaybackChanged(token, playing = true, buffering = false)
        rig.player.setRepeat(RepeatMode.ONE)
        rig.player.room = object : PlaybackRoom {
            override val isActive = true
            override val isController = true
            override fun allows(song: Song?) = true
            override fun onAction(action: LocalAction, state: PlayerState, positionMs: Long) = Unit
            override fun onFinished(nextIndex: Int, continues: Boolean, positionMs: Long) { ends += continues }
            override fun onSafetyPause() = Unit
            override fun resumesFromSafetyPause() = false
        }
        rig.player.sleepAtTrackEnd()
        rig.player.onEnded(token)
        rig.player.seekTo(170_000)
        rig.player.onProgress(token, 170_000, 200_000)
        rig.player.seekTo(185_000)
        rig.player.onProgress(token, 185_000, 200_000)
        assertEquals(listOf(false), ends)
    }

    @Test
    fun tappingTheRestoredSongKeepsItsPosition() = runTest {
        val first = Rig(this)
        playing(first, count = 3, index = 1)
        first.player.onProgress(first.engine.last.token, 80_000, 200_000)
        first.player.persistNow()
        advanceTimeBy(1_000)
        first.player.close()

        val second = Rig(this, first.journal)
        second.player.restoreSession()
        second.player.jumpTo(1)
        runCurrent()
        assertEquals(80_000, second.engine.loaded.single().second)
        assertTrue(second.engine.loaded.single().third)
        second.player.close()
    }

    /** 上次的列表读不出来，用户另放了几首又清空：哪怕中间那次没存成，再打开时也不该冒出更早的列表 */
    @Test
    fun clearingAChosenQueueAlsoDropsTheOneThatCouldNotBeRead() = runTest {
        val first = Rig(this)
        playing(first)
        advanceTimeBy(1_000)
        first.player.close()

        first.journal.isBroken = true
        val second = Rig(this, first.journal)
        second.player.restoreSession()
        assertTrue(second.player.hasUnreadSession)
        first.journal.refusesTogether = true
        playing(second)
        advanceTimeBy(1_000)
        first.journal.isBroken = false
        first.journal.refusesTogether = false
        second.player.clear()
        second.player.persistNow()
        second.player.close()

        val third = Rig(this, first.journal)
        third.player.restoreSession()
        assertNull(third.state.song)
        third.player.close()
    }

    @Test
    fun aQueueThatCannotBeReadIsNotTakenForAnEmptyOne() = runTest {
        val first = Rig(this)
        playing(first)
        advanceTimeBy(1_000)
        first.player.close()

        first.journal.isBroken = true
        val second = Rig(this, first.journal)
        second.player.restoreSession()
        assertNull(second.state.song)
        assertTrue(second.player.hasUnreadSession)
        first.journal.isBroken = false
        second.player.restoreSession()
        assertEquals("1", second.state.song?.id)
        assertFalse(second.player.hasUnreadSession)
        second.player.close()

        val fresh = Rig(this)
        assertTrue(fresh.player.hasUnreadSession, "还没去读过，不知道有没有")
        fresh.player.restoreSession()
        assertFalse(fresh.player.hasUnreadSession)
        fresh.player.close()

        // 内容坏了也不能当成空的；这时按暂停，上次放到哪里要留着
        val position = first.journal.values.getValue("playback_spot")
        first.journal.values["playback_queue"] = """{"songs":[{"platform":"NEW","id":"1"}]}"""
        val third = Rig(this, first.journal)
        third.player.restoreSession()
        assertTrue(third.player.hasUnreadSession)
        third.player.pause()
        advanceTimeBy(1_000)
        assertEquals(position, first.journal.values["playback_spot"])
        third.player.close()
    }

    /** 先联网取歌再放的，等的时候用户换了主意、或者这台设备不该再响，就不能再放，都靠这个数看出来 */
    @Test
    fun everyChoiceAndEveryLossOfTheOutputMovesTheIntent() = rig { rig ->
        val player = rig.player
        fun moves(what: String, action: () -> Unit) {
            val before = player.intent
            action()
            assertTrue(player.intent != before, what)
        }
        fun keeps(what: String, action: () -> Unit) {
            val before = player.intent
            action()
            assertEquals(before, player.intent, what)
        }
        moves("还没有歌时拔耳机") { player.onOutputDisconnected() }
        moves("选了要放什么") { player.choose() }
        moves("放一批歌") { playing(rig, count = 6) }
        moves("下一首") { player.next() }
        moves("上一首") { player.stepBack() }
        moves("点队列里的一首") { player.jumpTo(3) }
        moves("立刻放一首") { player.playNow(song("9")) }
        moves("暂停") { player.togglePlay() }
        moves("停着时拔耳机") { player.onOutputDisconnected() }
        moves("接着放") { player.resume() }
        keeps("本来就在放") { player.resume() }
        moves("来电") { player.beginInterruption(wasPlaying = true) }
        keeps("挂断以后接着放") { player.resumeAfterInterruption() }
        assertTrue(rig.state.wantsToPlay)
        val before = player.current.queue
        moves("清空后面的") { player.clearUpcoming() }
        moves("撤销") { player.putBack(before) }
        keeps("拖进度") { player.seekTo(10_000) }
        keeps("加歌") { player.append(listOf(song("10"))) }
        keeps("放完了自己接着放") { player.onEnded(rig.engine.last.token) }
        keeps("模组晚来的那一批") { player.playFromMod(songs(3), 0) }
        moves("到点停下") {
            player.sleepAfter(1, finishesSong = false)
            advanceTimeBy(61_000)
        }
        val room = GuestControls()
        moves("进房间") { player.takeOver(room) }
        moves("房间里切歌") { player.next() }
        moves("房间里点一首") { player.jumpTo(2) }
        moves("房间里放一批") { player.play(songs(2), 0, shuffle = false) }
        moves("出房间") { player.giveBack(restoresQueue = true) }
        moves("全部清空") { player.clear() }
    }

    /** 声音已经没有了，却还当它在响的话，听歌识曲要白等四秒 */
    @Test
    fun aStoppedEngineIsNotTakenForSounding() = rig { rig ->
        fun silentAfter(what: String, action: () -> Unit) {
            playing(rig)
            assertTrue(rig.player.sounding.value)
            action()
            runCurrent()
            assertFalse(rig.player.sounding.value, what)
        }
        silentAfter("清空") { rig.player.clear() }
        silentAfter("换歌的时候按了暂停") {
            rig.gate = CompletableDeferred()
            rig.player.next()
            runCurrent()
            rig.player.pause()
            rig.gate = null
        }
        silentAfter("进了房间") { rig.player.takeOver(GuestControls()) }
        rig.player.giveBack(restoresQueue = true)
        silentAfter("放不出来") { repeat(2) { rig.player.onFailed(rig.engine.last.token, "timed out", network = true); runCurrent() } }
        silentAfter("放完这首就停") {
            rig.player.sleepAtTrackEnd()
            rig.player.onEnded(rig.engine.last.token)
        }
        silentAfter("整个列表放完") {
            rig.player.jumpTo(2)
            runCurrent()
            rig.player.onPlaybackChanged(rig.engine.last.token, playing = true, buffering = false)
            rig.player.onEnded(rig.engine.last.token)
        }
        // 平时的暂停还有淡出，要等引擎说停了才算
        playing(rig)
        rig.player.pause()
        assertTrue(rig.player.sounding.value)
        rig.player.onPlaybackChanged(rig.engine.last.token, playing = false, buffering = false)
        assertFalse(rig.player.sounding.value)
        // 单曲循环接着响，引擎不会再说一遍
        playing(rig)
        rig.player.setRepeat(RepeatMode.ONE)
        rig.player.onEnded(rig.engine.last.token)
        assertTrue(rig.player.sounding.value)
    }

    /** 上次的列表没读出来就进了房间，出来时不能拿空的把它盖掉，能读了就接回来 */
    @Test
    fun leavingARoomKeepsAQueueThatCouldNotBeRead() = runTest {
        val first = Rig(this)
        playing(first)
        first.player.onProgress(first.engine.last.token, 80_000, 200_000)
        first.player.persistNow()
        first.player.close()
        val stored = first.journal.values.toMap()

        first.journal.isBroken = true
        val second = Rig(this, first.journal)
        second.player.restoreSession()
        second.player.takeOver(GuestControls())
        second.player.updateSong(song("1"))
        advanceTimeBy(1_000)
        // 在房间里又去读了一次，也不能把它放进大家的队列
        second.player.restoreSession()
        second.player.giveBack(restoresQueue = true)
        advanceTimeBy(5_000)
        second.player.persistNow()
        assertEquals(stored, first.journal.values)
        assertTrue(second.player.hasUnreadSession)

        second.player.takeOver(GuestControls())
        first.journal.isBroken = false
        second.player.restoreSession()
        assertNull(second.state.song)
        second.player.giveBack(restoresQueue = true)
        advanceTimeBy(5_000)
        assertEquals("1" to 80_000L, second.state.song?.id to second.player.positionMs())
        assertEquals(PlaybackStatus.PAUSED, second.state.status)
        assertEquals(stored, first.journal.values)

        // 自己选了别的歌再清空，就是真的不要了
        first.journal.isBroken = true
        val third = Rig(this, first.journal)
        third.player.restoreSession()
        playing(third, count = 2)
        advanceTimeBy(1_000)
        assertFalse(third.player.hasUnreadSession)
        third.player.clear()
        advanceTimeBy(1_000)
        assertNull(first.journal.values["playback_spot"])
        third.player.close()
        second.player.close()
    }

    /** 按了暂停、声音还没淡完时卡住又断了：换个地址接着加载，但不能响 */
    @Test
    fun bufferingWhileFadingOutDoesNotUndoThePause() = rig { rig ->
        playing(rig)
        val token = rig.engine.last.token
        rig.player.pause()
        rig.player.onPlaybackChanged(token, playing = false, buffering = true)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        rig.player.onFailed(token, "lost", network = true)
        runCurrent()
        assertFalse(rig.engine.loaded.last().third)
        assertFalse(rig.state.wantsToPlay)
    }

    @Test
    fun queueEndTimerStopsWhenTheLastSongCannotPlay() = rig { rig ->
        rig.failures = mapOf("2" to ErrorKind.UNAVAILABLE)
        rig.player.setRepeat(RepeatMode.ALL)
        playing(rig, count = 2)
        rig.player.sleepAtQueueEnd()
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertEquals(PlaybackStatus.FAILED, rig.state.status)
        assertFalse(rig.state.sleepAtQueueEnd)
        assertEquals(1, rig.engine.loaded.size)
    }

    @Test
    fun queueEndTimerStopsWhenTheLastSongIsRefused() = rig { rig ->
        rig.guard("2")
        rig.player.setRepeat(RepeatMode.ALL)
        playing(rig, count = 2)
        rig.player.sleepAtQueueEnd()
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals("2", rig.state.song?.id)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertEquals(1, rig.engine.loaded.size)
    }

    @Test
    fun movingTheSongToTheEndTakesBackThePreparedOne() = rig { rig ->
        playing(rig, count = 2)
        rig.player.setRepeat(RepeatMode.ALL)
        rig.player.sleepAtQueueEnd()
        advanceTimeBy(5_000)
        assertEquals("2", rig.engine.queued?.song?.id)
        rig.player.moveItem(0, 1)
        assertNull(rig.engine.queued)
        advanceTimeBy(5_000)
        assertNull(rig.engine.queued)
        rig.player.moveItem(1, 0)
        advanceTimeBy(5_000)
        assertEquals("2", rig.engine.queued?.song?.id)
    }

    @Test
    fun aStationStopsWhenTheCountdownEnds() = rig { rig ->
        val station = song("radio:home/1", platform = Platform.SUBSONIC)
        assertTrue(station.isStation)
        rig.player.play(listOf(station), 0, shuffle = false)
        runCurrent()
        rig.player.onPlaybackChanged(rig.engine.last.token, playing = true, buffering = false)
        rig.player.sleepAfter(1, finishesSong = true)
        advanceTimeBy(61_000)
        assertEquals(PlaybackStatus.PAUSED, rig.state.status)
        assertFalse(rig.state.sleepAtTrackEnd)
    }

    @Test
    fun aReplacedSongFollowsTheQualityOfWhereItsSoundComesFrom() = rig { rig ->
        rig.replaced = setOf("1")
        playing(rig)
        rig.engine.position = 42_000
        rig.player.changeOptions(PlaybackOptions(bilibili = AudioQuality.LOSSLESS), reloadCurrent = true)
        runCurrent()
        assertEquals(2, rig.engine.loaded.size)
        assertEquals(42_000, rig.engine.loaded.last().second)
        rig.player.qualityChanged(Platform.NETEASE)
        runCurrent()
        assertEquals(2, rig.engine.loaded.size)
    }

    @Test
    fun aPreviewIsNotPreparedWhenAModWantsToDecide() = rig { rig ->
        rig.previews = setOf("2")
        val gate = rig.guard().apply { asks = false }
        playing(rig)
        advanceTimeBy(5_000)
        assertEquals("2", rig.engine.queued?.song?.id)
        gate.asksWhenLimited = true
        rig.player.onGateChanged()
        advanceTimeBy(5_000)
        assertNull(rig.engine.queued)
        rig.player.onEnded(rig.engine.last.token)
        runCurrent()
        assertEquals("3", rig.state.song?.id)
    }

    @Test
    fun undoingAClearedQueueBringsBackTheOrderBehindShuffle() = rig { rig ->
        playing(rig, count = 5, index = 2)
        rig.player.toggleShuffle()
        val before = rig.state.queue
        rig.player.clearUpcoming()
        assertEquals(1, rig.state.queue.songs.size)
        rig.player.putBack(before)
        assertEquals(before, rig.state.queue)
        rig.player.toggleShuffle()
        assertEquals(listOf("1", "2", "3", "4", "5"), rig.state.queue.songs.map { it.id })
    }
}
