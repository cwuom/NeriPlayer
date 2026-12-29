package moe.ouom.neriplayer.platform.recognition.netease

import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseThrottledException
import moe.ouom.neriplayer.platform.recognition.RecognitionBusyException
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NeteaseRecognitionSourceTest {
    private val asked = Collections.synchronizedList(mutableListOf<Int>())

    @Test
    fun `an unknown sound costs one request`() = runBlocking {
        assertTrue(source { NOTHING }.recognize(clip(12.0)).isEmpty())
        assertEquals(listOf(12), asked)
    }

    @Test
    fun `a recording that is too short is not sent`() = runBlocking {
        assertTrue(source { error("must not ask") }.recognize(clip(2.5)).isEmpty())
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a match is checked with both halves of the recording`() = runBlocking {
        val tracks = source { answer(startTimeMs = 40_000L) }.recognize(clip(12.0))

        assertEquals(listOf(12, 6, 6), asked)
        val track = tracks.single()
        assertEquals("晴空", track.title)
        assertEquals("歌手", track.artist)
        assertEquals("专辑", track.album)
        assertEquals(200_000L, track.durationMs)
        assertEquals(7L, track.neteaseSong?.id)
    }

    @Test
    fun `only the latest part is used when the recording is longer than a step`() = runBlocking {
        source { NOTHING }.recognize(clip(10.4))
        source { answer(0L) }.recognize(clip(15.0))
        source { answer(0L) }.recognize(clip(4.0))

        assertEquals(listOf(9, 15, 6, 6, 4), asked)
    }

    @Test
    fun `a failed check keeps the match with less confidence`() = runBlocking {
        val checked = source { answer(0L) }.recognize(clip(6.0)).single().confidence
        val unchecked = source { seconds ->
            if (seconds == 3) throw IOException("lost") else answer(0L)
        }.recognize(clip(6.0)).single().confidence

        assertTrue("$unchecked < $checked", unchecked < checked)
    }

    @Test
    fun `being limited is told apart from other failures`() {
        val refusals = listOf(
            NeteaseThrottledException(406, "操作频繁"), NeteaseRiskControlException(-462, "绑定手机"), NeteaseApiException(429, null)
        )
        refusals.forEach { refused ->
            assertThrows(RecognitionBusyException::class.java) {
                runBlocking { source { throw refused }.recognize(clip(6.0)) }
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking { source { throw IOException("offline") }.recognize(clip(6.0)) }
        }
    }

    @Test
    fun `being limited while checking keeps the match and says so`() {
        val busy = assertThrows(RecognitionBusyException::class.java) {
            runBlocking {
                source { if (it == 3) throw NeteaseThrottledException(406, "操作频繁") else answer(0L) }.recognize(clip(6.0))
            }
        }
        assertEquals("晴空", busy.found.single().title)
    }

    /** 两半同时问，一半被限流时，另一半问到的还算数 */
    @Test
    fun `being limited on one half keeps what the other half said`() {
        fun certainty(limited: Int): Int {
            var halves = 0
            val busy = assertThrows(RecognitionBusyException::class.java) {
                runBlocking {
                    source { if (it == 3 && ++halves <= limited) throw NeteaseThrottledException(406, "操作频繁") else answer(0L) }
                        .recognize(clip(6.0))
                }
            }
            return busy.found.single().confidence
        }
        assertTrue(certainty(limited = 1) > certainty(limited = 2))
    }

    @Test
    fun `a check that takes too long is left out`() = runTest {
        val slow = NeteaseRecognitionSource { _, seconds ->
            if (seconds == 3) delay(60_000)
            answer(0L)
        }
        assertEquals("晴空", slow.recognize(clip(6.0)).single().title)
        assertTrue(testScheduler.currentTime < 10_000)
    }

    /** 第一问答得慢时，复核的时间不能让整次识别超时 */
    @Test
    fun `the first answer has its own time limit`() = runTest {
        val silent = NeteaseRecognitionSource { _, _ -> awaitCancellation() }
        val failure = runCatching { silent.recognize(clip(6.0)) }.exceptionOrNull()
        assertTrue("$failure", failure is IOException && failure !is RecognitionBusyException)
        assertTrue(testScheduler.currentTime <= 10_000)
    }

    @Test
    fun `one slow half does not spoil the other`() = runTest {
        suspend fun certainty(late: Int): Int {
            var halves = 0
            return NeteaseRecognitionSource { _, seconds ->
                if (seconds == 3 && ++halves <= late) delay(60_000)
                answer(0L)
            }.recognize(clip(6.0)).single().confidence
        }
        assertTrue(certainty(late = 1) > certainty(late = 2))
    }

    @Test
    fun `stopping while checking stops the whole request`() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                source { if (it == 3) throw CancellationException("stopped") else answer(0L) }.recognize(clip(6.0))
            }
        }
    }

    private fun source(reply: (seconds: Int) -> String) = NeteaseRecognitionSource { fingerprint, seconds ->
        assertTrue(fingerprint.isNotBlank())
        asked += seconds
        reply(seconds)
    }

    private fun clip(seconds: Double) = RecognitionClip(FloatArray((seconds * 16_000).toInt()), 16_000)

    private fun answer(startTimeMs: Long) =
        """{"code":200,"data":{"result":[{"startTime":$startTimeMs,"song":{"id":7,"name":"晴空","duration":200000,
            "artists":[{"id":1,"name":"歌手"}],"album":{"id":2,"name":"专辑"}}}]}}"""

    private companion object {
        const val NOTHING = """{"code":200,"data":{"type":0,"noMatchReason":10}}"""
    }
}
