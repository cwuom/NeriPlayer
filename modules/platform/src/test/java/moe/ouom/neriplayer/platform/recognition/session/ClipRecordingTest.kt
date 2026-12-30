package moe.ouom.neriplayer.platform.recognition.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipRecordingTest {
    @Test
    fun `silence before the first sound is not kept`() {
        val recording = ClipRecording(sampleRate = 4, maxSeconds = 2)
        recording.append(floatArrayOf(0f, 0f, 0.00001f), 3)
        recording.append(floatArrayOf(0f, 0.5f), 2)
        recording.append(floatArrayOf(0f, 0f), 2)
        // 开始之后的安静是音乐的一部分
        assertArrayEquals(floatArrayOf(0f, 0.5f, 0f, 0f), recording.clip().samples, 0f)
    }

    @Test
    fun `only the counted part of a block is used and a full clip stays as it is`() {
        val recording = ClipRecording(sampleRate = 2, maxSeconds = 2)
        assertTrue(recording.append(floatArrayOf(0.1f, 0.2f, 0.9f), 2))
        assertFalse("录满之后要告诉录音线程别再录", recording.append(floatArrayOf(0.3f, 0.4f, 0.5f), 3))
        assertFalse(recording.append(floatArrayOf(0.6f), 1))
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), recording.clip().samples, 0f)
        assertEquals(2.0, recording.clip().seconds, 0.0)
    }

    @Test
    fun `the soundprint grows with the recording and keeps what it drew`() {
        // 90 个采样正好一格一个
        val recording = ClipRecording(sampleRate = 45, maxSeconds = 2)
        assertEquals(0, recording.soundprint(FloatArray(10), 10).filled)
        val quiet = FloatArray(30) { 0.01f }
        recording.append(quiet, 30)
        assertEquals(30, recording.soundprint(quiet, 30).filled)
        val loud = FloatArray(30) { 0.5f }
        recording.append(loud, 30)

        val print = recording.soundprint(loud, 30)
        assertEquals(60, print.filled)
        assertTrue(print.heightAt(59) > print.heightAt(0))
        assertTrue("录过的地方再轻也看得见", print.heightAt(0) > 0f)
        assertEquals(0f, print.heightAt(60), 0f)
        assertEquals(1f, print.pulse, 0.001f)
    }
}
