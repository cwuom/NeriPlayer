package moe.ouom.neriplayer.core.recognition

import android.app.Application
import android.media.AudioRecord
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.platform.recognition.session.LiveAudioException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class MicrophoneAudioTest {
    private val opened = AtomicReference<AudioRecord>()

    @After
    fun tearDown() = ShadowAudioRecord.clearSource()

    @Test
    fun `samples arrive scaled and stopping frees the microphone`() = runBlocking {
        recordWith { audio, offset, size ->
            audio.fill(16_384, offset, offset + size)
            size
        }
        val heard = CompletableDeferred<Float>()
        val listening = launch { microphoneAudio().listen { samples, _ -> heard.complete(samples.first()) || true } }

        assertEquals(0.5f, withTimeout(10_000) { heard.await() }, 0f)
        withTimeout(10_000) { listening.cancelAndJoin() }
        assertEquals(AudioRecord.STATE_UNINITIALIZED, opened.get().state)
    }

    /** 设备被别的应用占住时一直没有数据，这时也要停得下来 */
    @Test
    fun `a microphone without data can still be stopped`() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        recordWith { _, _, _ ->
            asked.complete(Unit)
            0
        }
        val listening = launch { microphoneAudio().listen { _, _ -> error("there is nothing to hear") } }
        withTimeout(10_000) { asked.await() }
        withTimeout(10_000) { listening.cancelAndJoin() }
        assertEquals(AudioRecord.STATE_UNINITIALIZED, opened.get().state)
    }

    /** 录够了还在等答复时，麦克风要先还给别人 */
    @Test
    fun `the microphone is freed as soon as enough was heard`() = runBlocking {
        recordWith { audio, offset, size ->
            audio.fill(16_384, offset, offset + size)
            size
        }
        var blocks = 0
        val listening = launch { microphoneAudio().listen { _, _ -> ++blocks < 3 } }
        withTimeout(10_000) { while (opened.get()?.state != AudioRecord.STATE_UNINITIALIZED) delay(10) }

        assertEquals(3, blocks)
        assertTrue("要等到被取消才算结束", listening.isActive)
        withTimeout(10_000) { listening.cancelAndJoin() }
    }

    @Test
    fun `a broken recording is reported as such`() {
        recordWith { _, _, _ -> AudioRecord.ERROR_DEAD_OBJECT }
        assertThrows(LiveAudioException::class.java) {
            runBlocking { async { microphoneAudio().listen { _, _ -> true } }.await() }
        }
        assertEquals(AudioRecord.STATE_UNINITIALIZED, opened.get().state)
    }

    private fun recordWith(read: (audio: ShortArray, offset: Int, size: Int) -> Int) =
        ShadowAudioRecord.setSourceProvider { record ->
            opened.set(record)
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean) =
                    read(audioData, offsetInShorts, sizeInShorts)
            }
        }
}
