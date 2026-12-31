package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.lan.LanAudio
import moe.ouom.neriplayer.kmp.lan.LanAudioFile
import moe.ouom.neriplayer.kmp.lan.LanOutput
import moe.ouom.neriplayer.kmp.lan.LanOutputListener
import moe.ouom.neriplayer.kmp.lan.LanPlatform
import moe.ouom.neriplayer.kmp.lan.LanSound
import moe.ouom.neriplayer.kmp.lyrics.LyricTexts
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song

/** 房间里出声的规矩。时钟是假的，迟到多少说了算 */
@OptIn(ExperimentalCoroutinesApi::class)
class LanAudioTest {
    /** 定位和装载立刻有答复，答什么由测试说 */
    private class PretendOutput(private val now: () -> Long) : LanOutput {
        var loadProblem: String? = null
        var cueProblem: String? = null
        var lengthMs = LENGTH_MS
        val sounds = mutableListOf<LanSound>()
        val cues = mutableListOf<Long>()

        /** 哪一刻从哪里出声 */
        val starts = mutableListOf<Pair<Long, Long>>()
        private var startsAt: Long? = null

        override fun load(sound: LanSound, positionMs: Long, onReady: (String?) -> Unit) {
            sounds += sound
            onReady(loadProblem)
        }
        override fun cue(positionMs: Long, onReady: (String?) -> Unit) {
            cues += positionMs
            onReady(cueProblem)
        }
        override fun start(positionMs: Long, delayMs: Long) {
            startsAt = now() + delayMs
            starts += now() + delayMs to positionMs
        }
        override fun pause() { startsAt = null }
        override fun clear() = pause()
        override fun close() = pause()
        override fun setRate(rate: Float) = Unit
        override fun setGain(gain: Float) = Unit
        override fun isPlaying() = startsAt?.let { now() >= it } == true
        override fun exactPositionMs() = 0.0
        override fun bufferedMs() = lengthMs
        override fun durationMs() = lengthMs
    }

    private class Room(test: TestScope) : LanPlatform, LanAudio.Events {
        val output = PretendOutput { test.currentTime }
        var ends = 0
        val audio = LanAudio(this, test.backgroundScope, { test.currentTime }, this)

        override fun createOutput(listener: LanOutputListener): LanOutput = output
        override fun open(stream: ResolvedStream, onOpened: (LanAudioFile?, String?) -> Unit) = Unit
        override fun cover(reference: String, pixels: Int, onReady: (String?) -> Unit) = Unit
        override fun lyrics(song: Song, onReady: (LyricTexts?) -> Unit) = Unit
        override fun onAudioChanged() = Unit
        override fun onAudioEnded() { ends++ }
        override fun onAudioFailed() = Unit
        override fun onAudioStalled(mediaId: String) = Unit

        suspend fun prepare(positionMs: Long = 10_000) = audio.prepare(LanSound("song", "audio/mpeg", 1, "", "", null), positionMs)

        /** 房间的时钟比本机快这么多 */
        suspend fun commit(deadlineMs: Long, nudgeMs: Int = 0, positionSeconds: Double = 10.0) =
            audio.commit(positionSeconds, deadlineMs + CLOCK_OFFSET, CLOCK_OFFSET, nudgeMs)
    }

    private object OwnFile : LanAudioFile {
        override val path = ""
        override val mimeType = "audio/mpeg"
        override val lengthBytes = 1L
        override fun available(offset: Long) = lengthBytes - offset
        override fun close() = Unit
    }

    private fun room(block: suspend TestScope.(Room) -> Unit) = runTest { block(Room(this)) }

    /** 通话中不让出声，和这首歌坏了是两回事：房主听到后一种会让所有人停下 */
    @Test
    fun aCallIsNotTakenForABrokenSong() = room { room ->
        room.output.loadProblem = "AUDIO_SUSPENDED"
        assertEquals("AUDIO_SUSPENDED", room.prepare())
        room.output.loadProblem = null
        assertNull(room.prepare())
        // 歌已经在手上，只是换个位置
        room.output.cueProblem = "AUDIO_SUSPENDED"
        assertEquals("AUDIO_SUSPENDED", room.prepare(60_000))
        room.output.cueProblem = null
        assertNull(room.prepare(60_000))
        assertEquals("song", room.audio.mediaId)
    }

    /** 通话只是不让出声，装好的那份还在手上。房间再给的可能是这台放不了的，不能换过去 */
    @Test
    fun aCallDoesNotThrowTheLoadedSongAway() = room { room ->
        val own = LanSound("song", "audio/mpeg", 1, "", "", OwnFile)
        assertNull(room.audio.prepare(own, 10_000))
        room.output.cueProblem = "AUDIO_SUSPENDED"
        room.output.loadProblem = "AUDIO_SUSPENDED"
        repeat(3) { assertEquals("AUDIO_SUSPENDED", room.prepare(60_000)) }
        assertEquals(null to "song", room.audio.mediaId to room.audio.heldMediaId)
        assertFalse(room.audio.arm(60.0), "通话中还是不能出声")
        // 播放器可能在通话中断了流，光换位置不行，要让它有机会重新打开
        room.output.cueProblem = "LOCAL_TRANSFER"
        room.output.loadProblem = null
        assertNull(room.prepare(60_000))
        room.output.cueProblem = null
        assertTrue(room.audio.arm(60.0))
        assertTrue(room.output.sounds.all { it === own })
        // 换了歌就不再是它
        room.output.loadProblem = "AUDIO_SUSPENDED"
        assertEquals("AUDIO_SUSPENDED", room.audio.prepare(LanSound("next", "audio/mpeg", 1, "", "", null), 0))
        assertNull(room.audio.heldMediaId)
    }

    /** 装的时候就被拒绝，手上什么都没有，之后要重新装 */
    @Test
    fun aSongRefusedWhileLoadingIsNotAtHand() = room { room ->
        room.output.loadProblem = "AUDIO_SUSPENDED"
        assertEquals("AUDIO_SUSPENDED", room.prepare())
        assertNull(room.audio.heldMediaId)
        room.output.loadProblem = null
        assertNull(room.prepare())
        assertEquals(2, room.output.sounds.size)
    }

    /** 装好以后才知道时长，再往回挪一次时来了电话 */
    @Test
    fun aCallWhileMovingBackFromTheEndIsReportedToo() = room { room ->
        room.output.cueProblem = "AUDIO_SUSPENDED"
        assertEquals("AUDIO_SUSPENDED", room.prepare(LENGTH_MS + 5_000))
        assertEquals(listOf(LENGTH_MS - 100), room.output.cues)
    }

    @Test
    fun aPositionThatCannotBeReachedIsStillAFault() = room { room ->
        assertNull(room.prepare())
        room.output.cueProblem = "LOCAL_TRANSFER"
        assertEquals("LOCAL_TRANSFER", room.prepare(60_000))
        assertNull(room.audio.heldMediaId, "可能坏了，下次重新装")
    }

    @Test
    fun everyoneStartsAtTheAgreedMoment() = room { room ->
        assertNull(room.prepare())
        assertTrue(room.audio.arm(10.0))
        val at = currentTime + 1_000
        assertTrue(room.commit(at, nudgeMs = 200))
        // 正的偏移是提前出声
        assertEquals(listOf(at - 200 to 10_000L), room.output.starts)
    }

    /** 就算刚好赶上也要准点，不能往后挪 */
    @Test
    fun aStartThatIsDueRightNowIsKept() = room { room ->
        assertNull(room.prepare())
        assertTrue(room.audio.arm(10.0))
        advanceTimeBy(3_000)
        assertTrue(room.commit(currentTime))
        assertEquals(listOf(currentTime to 10_000L), room.output.starts)
    }

    /** 自己挪到稍后开始，就会比别人晚响起来 */
    @Test
    fun aStartThatComesTooLateStaysSilent() = room { room ->
        assertNull(room.prepare())
        for ((late, nudge) in listOf(1L to 0, 400L to 0, 0L to 50)) {
            assertTrue(room.audio.arm(10.0))
            advanceTimeBy(3_000)
            assertFalse(room.commit(currentTime - late, nudge), "晚了 $late 毫秒，偏移 $nudge")
            assertFalse(room.audio.isPlaying)
        }
        assertEquals(emptyList(), room.output.starts)
    }

    /** 晚到整首都放完了，也只说没赶上，由房间决定接下来放什么 */
    @Test
    fun aStartThatMissedTheWholeSongDoesNotEndIt() = room { room ->
        assertNull(room.prepare())
        assertTrue(room.audio.arm(10.0))
        advanceTimeBy(LENGTH_MS * 2)
        assertFalse(room.commit(currentTime - LENGTH_MS))
        assertEquals(0, room.ends)
        assertEquals(emptyList(), room.output.starts)
    }

    /** 没有约定时刻、自己中途跟上的那条路照旧往后挪 */
    @Test
    fun joiningInTheMiddleStillCatchesUp() = room { room ->
        assertNull(room.prepare())
        advanceTimeBy(3_000)
        val missed = currentTime - 400
        assertTrue(room.audio.play(10.0, missed + CLOCK_OFFSET, CLOCK_OFFSET, 0))
        val (at, positionMs) = room.output.starts.single()
        assertTrue(at > missed)
        assertEquals(10_000 + at - missed, positionMs)
    }

    private companion object {
        const val LENGTH_MS = 200_000L
        const val CLOCK_OFFSET = 7_000.0
    }
}
