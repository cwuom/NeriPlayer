package moe.ouom.neriplayer.core.player.audio.live

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSoundTest {
    private val sound = PlayedSound(signal = PlayedSound.sine(440.0))
    private var frames = 0

    private fun TestScope.listen(framesPerSecond: Int, busyMillis: Long = 0) = backgroundScope.launch {
        sound.tap.listen(SoundRequest(framesPerSecond = framesPerSecond), StandardTestDispatcher(testScheduler), { sound.nanos }) {
            frames++
            delay(busyMillis)
        }
    }

    private fun TestScope.play(seconds: Double) = repeat((seconds * 100).toInt()) {
        sound.advance(0.01)
        advanceTimeBy(10)
    }

    @Test
    fun framesComeAtTheRateThatWasAskedFor() = runTest {
        sound.start()
        listen(20)
        play(5.0)
        assertEquals(100.0, frames.toDouble(), 6.0)
    }

    @Test
    fun aSlowListenerGetsFewerFramesInsteadOfABacklog() = runTest {
        sound.start()
        listen(20, busyMillis = 300)
        play(3.0)
        val whileBusy = frames
        assertTrue("$whileBusy", whileBusy in 8..11)
        play(0.3)
        assertTrue("nothing was waiting", frames - whileBusy <= 2)
    }

    @Test
    fun nothingRunsWhilePausedOrAfterTheLastListenerLeft() = runTest {
        sound.start()
        sound.tap.close()
        assertFalse(sound.tap.wanted)
        val listening = listen(20)
        play(0.4)
        assertEquals("what is heard now was handed over before anybody listened", 0, frames)
        play(1.0)
        assertTrue(sound.tap.wanted && frames > 10)
        sound.tap.setPlaying(false)
        val before = frames
        advanceTimeBy(60_000)
        assertEquals(before, frames)
        sound.tap.setPlaying(true)
        play(1.0)
        assertTrue("it goes on by itself", frames > before + 10)
        listening.cancel()
        testScheduler.runCurrent()
        assertFalse(sound.tap.wanted)
    }
}
