package moe.ouom.neriplayer.platform.recognition.session

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.recognition.RecognitionFailure
import moe.ouom.neriplayer.platform.recognition.RecognitionOutcome
import moe.ouom.neriplayer.platform.recognition.RecognizedSong
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongRecognitionSessionTest {
    private val ports = FakePorts()
    private var sessionScope: CoroutineScope? = null

    @After
    fun tearDown() {
        sessionScope?.cancel()
    }

    @Test
    fun `a sure answer ends the listening early`() = runTest {
        ports.answers += found(confidence = 92)
        val audio = FakeAudio()
        val session = session()

        session.listenToMicrophone(audio)
        advanceUntilIdle()

        assertEquals(listOf(6), ports.heardSeconds)
        assertEquals(RecognitionPhase.IDLE, session.state.value.phase)
        assertEquals(92, session.state.value.songs.single().confidence)
        assertTrue(audio.released)
        assertEquals(0, session.soundprint.value.filled)
    }

    @Test
    fun `an unsure answer keeps listening and the best one is shown`() = runTest {
        ports.answers += found(confidence = 65)
        ports.answers += found(confidence = 78)
        ports.answers += RecognitionOutcome()
        val session = session()

        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()

        assertEquals(listOf(6, 9, 15), ports.heardSeconds)
        assertEquals(78, session.state.value.songs.single().confidence)
    }

    @Test
    fun `nothing found after the whole clip says so`() = runTest {
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()

        assertEquals(3, ports.heardSeconds.size)
        assertEquals(SongRecognitionState(problem = RecognitionProblem.NO_MATCH), session.state.value)
    }

    @Test
    fun `a recognised song without a playable version is named`() = runTest {
        val track = RecognizedTrack(title = "晨雾", artist = "林夏", confidence = 90)
        ports.answers += RecognitionOutcome(unplayable = listOf(track))
        val session = session()

        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()

        assertEquals(track, session.state.value.unplayable)
        assertEquals(null, session.state.value.problem)
    }

    @Test
    fun `a busy service is not asked again`() = runTest {
        ports.answers += RecognitionOutcome(failure = RecognitionFailure.BUSY)
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()

        assertEquals(1, ports.heardSeconds.size)
        assertEquals(RecognitionProblem.BUSY, session.state.value.problem)
    }

    @Test
    fun `a service that never answers counts as unavailable`() = runTest {
        ports.answerAfterMs = Long.MAX_VALUE / 4
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()

        assertEquals(RecognitionProblem.UNAVAILABLE, session.state.value.problem)
    }

    @Test
    fun `waiting for more sound does not use up the time for the answer`() = runTest {
        // 两次都答得慢，加起来超过一次的时限；第二次问的时候录音已经满了，不会再有第三次
        ports.answerAfterMs = 12_000
        ports.answers += RecognitionOutcome()
        ports.answers += found(confidence = 80)
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()

        assertEquals(80, session.state.value.songs.single().confidence)
    }

    @Test
    fun `a silent microphone is reported after a few seconds`() = runTest {
        val session = session()
        session.listenToMicrophone(FakeAudio(silentMs = Long.MAX_VALUE))
        runCurrent()
        assertEquals(RecognitionPhase.WAITING, session.state.value.phase)
        advanceTimeBy(5_000)

        assertEquals(RecognitionProblem.SILENT_MICROPHONE, session.state.value.problem)
        assertTrue(ports.heardSeconds.isEmpty())
    }

    @Test
    fun `other apps get a minute to start playing`() = runTest {
        ports.answers += found(confidence = 95)
        val session = session()
        session.listenToSystem(FakeAudio(silentMs = 40_000))
        advanceTimeBy(39_000)
        assertEquals(RecognitionPhase.WAITING, session.state.value.phase)
        advanceUntilIdle()

        // 开头的静音不能算进要识别的声音里
        assertEquals(listOf(6), ports.heardSeconds)
        assertEquals(1, session.state.value.songs.size)

        session.listenToSystem(FakeAudio(silentMs = Long.MAX_VALUE))
        advanceTimeBy(61_000)
        assertEquals(RecognitionProblem.SILENT_SYSTEM, session.state.value.problem)
    }

    @Test
    fun `a recorder that breaks or stalls is reported`() = runTest {
        val session = session()
        session.listenToMicrophone(FakeAudio(failure = LiveAudioException("in use")))
        advanceUntilIdle()
        assertEquals(RecognitionProblem.CAPTURE_FAILED, session.state.value.problem)

        val stalled = FakeAudio(stallAfterMs = 3_000)
        session.listenToMicrophone(stalled)
        advanceTimeBy(30_000)
        assertEquals(RecognitionProblem.CAPTURE_FAILED, session.state.value.problem)
        assertTrue(stalled.released)
    }

    @Test
    fun `a song found before the recorder broke is still shown`() = runTest {
        ports.answers += found(confidence = 70)
        val session = session()
        session.listenToMicrophone(FakeAudio(stallAfterMs = 7_000))
        advanceTimeBy(30_000)
        assertEquals(70, session.state.value.songs.single().confidence)
        assertEquals(null, session.state.value.problem)
    }

    @Test
    fun `the surest song without a playable version is the one that is named`() = runTest {
        val wrong = RecognizedTrack(title = "听错的歌", artist = "", confidence = 40)
        val right = RecognizedTrack(title = "晨雾", artist = "林夏", confidence = 90)
        ports.answers += RecognitionOutcome(unplayable = listOf(wrong))
        ports.answers += RecognitionOutcome(unplayable = listOf(right))
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()
        assertEquals(right, session.state.value.unplayable)
    }

    /** 读文件时被停掉，有的解码器会说成文件坏了；这句话不能盖住后来开始的那一次 */
    @Test
    fun `a stopped file that fails late leaves the next recording alone`() = runTest {
        ports.fileAfterMs = 2_000
        ports.answers += found(confidence = 95)
        val session = session()
        session.readFile("content://slow")
        advanceTimeBy(500)
        session.stop()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(2_000)
        assertTrue(session.state.value.running)
        advanceUntilIdle()
        assertEquals(1, session.state.value.songs.size)
    }

    @Test
    fun `sound that ends by itself is the same as pressing stop`() = runTest {
        val session = session()
        session.listenToSystem(FakeAudio(endAfterMs = 2_000))
        advanceUntilIdle()
        assertEquals(SongRecognitionState(), session.state.value)
    }

    @Test
    fun `stopping frees the recorder and drops the late answer`() = runTest {
        ports.answerAfterMs = 5_000
        ports.answers += found(confidence = 95)
        val audio = FakeAudio()
        val session = session()
        session.listenToMicrophone(audio)
        advanceTimeBy(8_000)

        session.stop()
        assertEquals(SongRecognitionState(), session.state.value)
        advanceUntilIdle()

        assertTrue(audio.released)
        assertEquals(SongRecognitionState(), session.state.value)
    }

    @Test
    fun `the next recording waits until the last one is released`() = runTest {
        ports.answers += found(confidence = 95)
        val first = FakeAudio(releaseMs = 300)
        val session = session()
        session.listenToMicrophone(first)
        advanceTimeBy(1_000)
        session.stop()

        val second = FakeAudio(onOpen = { assertTrue(first.released) })
        session.listenToMicrophone(second)
        advanceUntilIdle()

        assertTrue(second.released)
        assertEquals(1, session.state.value.songs.size)
    }

    /** 第二次还在等设备时就被停掉，第三次也得等第一次放开 */
    @Test
    fun `stopping twice in a row still waits for the first recorder`() = runTest {
        ports.answers += found(confidence = 95)
        val first = FakeAudio(releaseMs = 2_000)
        val session = session()
        session.listenToMicrophone(first)
        advanceTimeBy(1_000)
        session.stop()
        session.listenToMicrophone(FakeAudio(onOpen = { fail("the second one was stopped while waiting") }))
        advanceTimeBy(500)
        session.stop()

        session.listenToMicrophone(FakeAudio(onOpen = { assertTrue(first.released) }))
        advanceUntilIdle()
        assertEquals(1, session.state.value.songs.size)
    }

    @Test
    fun `the microphone is free as soon as enough was heard`() = runTest {
        // 三次都没认出来，录满之后只是在等答复
        ports.answerAfterMs = 8_000
        val audio = FakeAudio()
        val session = session()
        session.listenToMicrophone(audio)
        advanceTimeBy(14_000)
        assertFalse(audio.released)
        assertEquals(RecognitionPhase.LISTENING, session.state.value.phase)
        advanceTimeBy(1_500)
        assertTrue(audio.released)
        assertEquals(RecognitionPhase.MATCHING, session.state.value.phase)
        assertEquals("等答复时录到的声音还要画着", SOUNDPRINT_BARS, session.soundprint.value.filled)
        advanceUntilIdle()
        assertEquals(RecognitionProblem.NO_MATCH, session.state.value.problem)
    }

    /** 只剩等答复了，这时也不能自己放起歌来 */
    @Test
    fun `music stays paused once the microphone is closed`() = runTest {
        ports.player.playing()
        ports.answerAfterMs = 8_000
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(14_000)
        assertFalse(ports.player.wanted)
        advanceTimeBy(1_500)
        assertEquals(RecognitionPhase.MATCHING, session.state.value.phase)
        assertFalse(ports.player.wanted)
        advanceUntilIdle()
        assertFalse(ports.player.wanted)
    }

    @Test
    fun `leaving the page stops the recording but not the wait for the answer`() = runTest {
        ports.answerAfterMs = 12_000
        ports.answers += listOf(RecognitionOutcome(), found(confidence = 95))
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(15_500)
        session.stopHearing()
        advanceUntilIdle()
        assertEquals(1, session.state.value.songs.size)
    }

    @Test
    fun `leaving early keeps the question already asked but asks nothing new`() = runTest {
        ports.player.playing()
        ports.answerAfterMs = 5_000
        ports.answers += found(confidence = 65)
        // 切到后台时系统可能先一步收走麦克风，关的时候会报错
        val audio = FakeAudio(closeFailure = LiveAudioException("taken away"))
        val session = session()
        session.listenToMicrophone(audio)
        advanceTimeBy(8_000)
        assertFalse(audio.released)
        session.stopHearing()
        runCurrent()
        assertTrue(audio.released)
        assertEquals(RecognitionPhase.MATCHING, session.state.value.phase)
        assertFalse("走开了也不能自己放起歌来", ports.player.wanted)
        advanceUntilIdle()
        assertEquals(65, session.state.value.songs.single().confidence)
        assertEquals(listOf(6), ports.heardSeconds)
        assertFalse(ports.player.wanted)
    }

    /** 只听了几秒就走开，没认出来很正常，回来不用看到提示 */
    @Test
    fun `leaving early without a match starts over`() = runTest {
        ports.answerAfterMs = 5_000
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(8_000)
        session.stopHearing()
        advanceUntilIdle()
        assertEquals(SongRecognitionState(), session.state.value)

        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(3_000)
        session.stopHearing()
        assertEquals(SongRecognitionState(), session.state.value)
        advanceUntilIdle()
        assertEquals("还没问出去的就不问了", listOf(6), ports.heardSeconds)
    }

    @Test
    fun `leaving between two questions keeps the song heard so far`() = runTest {
        ports.answers += found(confidence = 65)
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(7_500)
        assertTrue(session.state.value.running)
        session.stopHearing()
        assertEquals(65, session.state.value.songs.single().confidence)
        advanceUntilIdle()
        assertEquals(listOf(6), ports.heardSeconds)
    }

    /** 网盘上的文件可能一直读不出来，读的那条线程又停不下来 */
    @Test
    fun `a stopped file that is stuck does not hold up the microphone`() = runTest {
        ports.fileAfterMs = 60_000
        ports.answers += found(confidence = 95)
        val session = session()
        session.readFile("content://cloud")
        advanceTimeBy(500)
        session.stop()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(10_000)
        assertEquals(1, session.state.value.songs.size)
    }

    @Test
    fun `slow answers do not send the same sound twice`() = runTest {
        ports.answerAfterMs = 12_000
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()
        // 第一个答复回来时已经录满，第二次问的就是整段，不用问第三次
        assertEquals(listOf(6, 15), ports.heardSeconds)
    }

    @Test
    fun `the soundprint grows while listening`() = runTest {
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(3_100)
        val early = session.soundprint.value.filled
        advanceTimeBy(6_000)
        assertTrue(early in 15..20)
        assertTrue(session.soundprint.value.filled > early * 2)
    }

    @Test
    fun `the player is silent while the microphone listens and stays paused afterwards`() = runTest {
        ports.player.playing()
        ports.answers += found(confidence = 95)
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(1_000)
        assertFalse(ports.player.wanted)
        advanceUntilIdle()
        assertEquals(1, session.state.value.songs.size)
        assertFalse(ports.player.wanted)
    }

    /** 听的时候用户自己又点了播放，识别完不能把它停掉 */
    @Test
    fun `music the user starts meanwhile is left alone`() = runTest {
        ports.player.playing()
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(1_000)
        ports.player.playing()
        advanceUntilIdle()
        assertFalse(session.state.value.running)
        assertTrue(ports.player.wanted)
        assertEquals(1, ports.player.pauses)
    }

    @Test
    fun `listening starts only after the fade out`() = runTest {
        ports.player.playing()
        ports.player.fadeMs = 2_000
        var openedAt = 0L
        val session = session()
        session.listenToMicrophone(FakeAudio(onOpen = { openedAt = testScheduler.currentTime }))
        advanceUntilIdle()
        assertEquals(2_000, openedAt)
    }

    @Test
    fun `a pause the user just pressed is waited for as well but not undone`() = runTest {
        ports.player.playing()
        ports.player.fadeMs = 1_500
        var openedAt = 0L
        val session = session()
        ports.player.pause()
        session.listenToMicrophone(FakeAudio(onOpen = { openedAt = testScheduler.currentTime }))
        advanceUntilIdle()
        assertEquals(1_500, openedAt)
        assertFalse(ports.player.wanted)
    }

    @Test
    fun `a player that never confirms the pause does not block the listening`() = runTest {
        ports.player.playing()
        ports.player.fadeMs = null
        var openedAt = 0L
        val session = session()
        session.listenToMicrophone(FakeAudio(onOpen = { openedAt = testScheduler.currentTime }))
        advanceUntilIdle()
        assertEquals(4_000, openedAt)
    }

    @Test
    fun `stopping during the fade out leaves the music paused`() = runTest {
        ports.player.playing()
        ports.player.fadeMs = 800
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(50)
        session.stop()
        advanceUntilIdle()
        assertFalse(ports.player.wanted)
    }

    @Test
    fun `a paused player or a shared room is not touched`() = runTest {
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()
        assertEquals(0, ports.player.pauses)

        ports.player.playing()
        ports.player.shared = true
        session.listenToMicrophone(FakeAudio())
        advanceUntilIdle()
        assertTrue(ports.player.wanted)
        assertEquals(0, ports.player.pauses)
    }

    @Test
    fun `joining a room meanwhile leaves the playback to the room`() = runTest {
        ports.player.playing()
        val session = session()
        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(1_000)
        ports.player.shared = true
        ports.player.playing()
        advanceUntilIdle()
        assertTrue(ports.player.wanted)
        assertEquals(1, ports.player.pauses)
    }

    @Test
    fun `other apps are listened to without touching the player`() = runTest {
        ports.player.playing()
        val session = session()
        session.listenToSystem(FakeAudio())
        advanceTimeBy(1_000)
        assertTrue(ports.player.wanted)
    }

    @Test
    fun `a file is tried from the middle, the start and the end`() = runTest {
        ports.file = RecognitionClip(FloatArray(60 * RATE) { it.toFloat() }, RATE)
        val session = session()
        session.readFile("content://song")
        assertEquals(RecognitionPhase.MATCHING, session.state.value.phase)
        advanceUntilIdle()

        assertEquals(listOf(15, 15, 15), ports.heardSeconds)
        assertEquals(listOf(30f * RATE, 0f, 45f * RATE), ports.heardFrom)
    }

    @Test
    fun `a file without readable sound is reported`() = runTest {
        val session = session()
        session.readFile("content://notes")
        advanceUntilIdle()
        assertEquals(RecognitionProblem.FILE_UNREADABLE, session.state.value.problem)
    }

    @Test
    fun `short files are heard once and long ones never twice from the same place`() {
        assertEquals(listOf(0.0), fileStarts(8.0))
        assertEquals(listOf(0.0, 5.0), fileStarts(20.0))
        assertEquals(listOf(30.0, 0.0), fileStarts(45.0))
        assertEquals(listOf(30.0, 0.0, 45.0), fileStarts(60.0))
    }

    @Test
    fun `another way of listening puts the old result away`() = runTest {
        val session = session()
        session.report(RecognitionProblem.PERMISSION_DENIED)
        assertEquals(RecognitionProblem.PERMISSION_DENIED, session.state.value.problem)
        session.clear()
        assertEquals(SongRecognitionState(), session.state.value)

        session.listenToMicrophone(FakeAudio())
        advanceTimeBy(1_000)
        session.clear()
        session.report(RecognitionProblem.PERMISSION_DENIED)
        assertTrue(session.state.value.running)
    }

    private fun TestScope.session(): SongRecognitionSession {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        sessionScope = scope
        ports.player.scope = scope
        return SongRecognitionSession(scope, ports)
    }

    private fun found(confidence: Int): RecognitionOutcome {
        val song = SongItem(
            id = 1L, name = "晨雾", artist = "林夏", album = "清晨", albumId = 2L, durationMs = 200_000L, coverUrl = null
        )
        return RecognitionOutcome(listOf(RecognizedSong(song, ImportMatchSource.NETEASE, confidence, setOf("netease"))))
    }

    /** 暂停后过 [fadeMs] 才真的没声音；null 表示一直等不到回音 */
    private class FakePlayer : RecognitionPlayer {
        lateinit var scope: CoroutineScope
        override var shared = false
        override var wanted = false
        override val sounding = MutableStateFlow(false)
        var fadeMs: Long? = 0
        var pauses = 0

        fun playing() {
            wanted = true
            sounding.value = true
        }

        override fun pause() {
            wanted = false
            pauses++
            val fade = fadeMs ?: return
            scope.launch {
                delay(fade)
                sounding.value = false
            }
        }
    }

    private class FakePorts : SongRecognitionPorts {
        val answers = ArrayDeque<RecognitionOutcome>()
        val heardSeconds = mutableListOf<Int>()
        val heardFrom = mutableListOf<Float>()
        var answerAfterMs = 100L
        var file: RecognitionClip? = null
        var fileAfterMs = 0L
        override val player = FakePlayer()

        override suspend fun recognize(clip: RecognitionClip): RecognitionOutcome {
            heardSeconds += clip.seconds.toInt()
            heardFrom += clip.samples.first()
            delay(answerAfterMs)
            return answers.removeFirstOrNull() ?: RecognitionOutcome()
        }

        override suspend fun loadFile(uri: String, maxSeconds: Int): RecognitionClip {
            // 解码在别的线程里，被停掉以后要过一会儿才停得下来
            withContext(NonCancellable) { delay(fileAfterMs) }
            return file ?: throw IOException("no audio")
        }
    }

    /** 每 100 毫秒交一块声音，和真的录音一样按时间来 */
    private class FakeAudio(
        private val silentMs: Long = 0,
        private val stallAfterMs: Long = Long.MAX_VALUE,
        private val endAfterMs: Long = Long.MAX_VALUE,
        private val releaseMs: Long = 0,
        private val failure: LiveAudioException? = null,
        private val closeFailure: LiveAudioException? = null,
        private val onOpen: () -> Unit = {}
    ) : LiveAudio {
        override val sampleRate = RATE
        var released = false

        override suspend fun listen(onAudio: (FloatArray, Int) -> Boolean) {
            onOpen()
            failure?.let { throw it }
            var enough = false
            try {
                var elapsed = 0L
                while (elapsed < endAfterMs && !enough) {
                    if (elapsed >= stallAfterMs) awaitCancellation()
                    delay(BLOCK_MS)
                    elapsed += BLOCK_MS
                    val level = if (elapsed <= silentMs) 0f else 0.2f
                    enough = !onAudio(FloatArray(BLOCK) { level }, BLOCK)
                }
            } finally {
                if (releaseMs > 0) withContext(NonCancellable) { delay(releaseMs) }
                released = true
                closeFailure?.let { throw it }
            }
            if (enough) awaitCancellation()
        }
    }

    private companion object {
        const val RATE = 100
        const val BLOCK_MS = 100L
        const val BLOCK = 10
    }
}
