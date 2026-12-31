package moe.ouom.neriplayer.core.player.lifecycle.settings

import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lyrics.floating.LyricClock
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LyricClockObserverTest {
    @Test
    fun `a new playback speed starts once the audio buffered at the old speed has played`() = runTest {
        val sound = MutableStateFlow(PlaybackSoundState(speed = 1f))
        val position = MutableStateFlow(10_000L)
        var updates = 0
        var clock = LyricClock()
        fun elapsedMs() = 1_000L + currentTime
        fun sungTo() = clock.positionAt(elapsedMs())
        backgroundScope.launch {
            observeLyricClock(position, MutableStateFlow(true), sound, { false }) { positionMs, isPlaying, speed ->
                updates++
                clock = clock.next(positionMs, isPlaying, speed, elapsedMs())
            }
        }
        runCurrent()
        assertEquals("the first speed is not delayed", 1, updates)

        sound.value = sound.value.copy(speed = 2f)
        advanceTimeBy(BUFFERED_AUDIO_MS / 2)
        position.value = 10_500L
        advanceTimeBy(BUFFERED_AUDIO_MS / 2)
        runCurrent()
        assertEquals("a report in between keeps the old speed", 11_000L, sungTo())
        advanceTimeBy(500L)
        assertEquals(12_000L, sungTo())

        val settled = updates
        sound.value = sound.value.copy(volumeBalance = 0.5f)
        advanceTimeBy(BUFFERED_AUDIO_MS)
        runCurrent()
        assertEquals("other sound settings leave the clock alone", settled, updates)
    }

    @Test
    fun `buffering with play requested is not a pause but a real pause is`() {
        assertFalse(
            isFloatingLyricsPaused(isPlaying = true, playWhenReady = true, playbackState = Player.STATE_READY)
        )
        assertFalse(
            isFloatingLyricsPaused(isPlaying = false, playWhenReady = true, playbackState = Player.STATE_BUFFERING)
        )
        assertTrue(
            isFloatingLyricsPaused(isPlaying = false, playWhenReady = false, playbackState = Player.STATE_READY)
        )
        assertTrue(
            isFloatingLyricsPaused(isPlaying = false, playWhenReady = false, playbackState = Player.STATE_BUFFERING)
        )
    }

    @Test
    fun `casting runs at normal speed because the receiver ignores the local setting`() = runTest {
        val sound = MutableStateFlow(PlaybackSoundState(speed = 1.5f))
        val position = MutableStateFlow(10_000L)
        val speeds = mutableListOf<Float>()
        var casting = true
        backgroundScope.launch {
            observeLyricClock(position, MutableStateFlow(true), sound, { casting }) { _, _, speed -> speeds += speed }
        }
        runCurrent()
        casting = false
        position.value = 11_000L
        runCurrent()

        assertEquals(listOf(1f, 1.5f), speeds)
    }
}
