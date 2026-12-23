package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.lyrics.floating.LyricClock
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LyricClockObserverTest {
    @Test
    fun `a new playback speed applies at once without waiting for the next position`() = runTest {
        val sound = MutableStateFlow(PlaybackSoundState(speed = 1f))
        var elapsedMs = 1_000L
        var updates = 0
        var clock = LyricClock()
        backgroundScope.launch {
            observeLyricClock(MutableStateFlow(10_000L), MutableStateFlow(true), sound) { positionMs, isPlaying, speed ->
                updates++
                clock = clock.next(positionMs, isPlaying, speed, elapsedMs)
            }
        }
        runCurrent()

        elapsedMs = 2_000L
        sound.value = sound.value.copy(speed = 2f)
        runCurrent()
        assertEquals(11_000L, clock.positionAt(2_000L))
        assertEquals(13_000L, clock.positionAt(3_000L))

        sound.value = sound.value.copy(volumeBalance = 0.5f)
        runCurrent()
        assertEquals("other sound settings leave the clock alone", 2, updates)
    }
}
