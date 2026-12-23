package moe.ouom.neriplayer.core.mod

import android.app.Activity
import android.app.Application
import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.audio.live.SoundState
import moe.ouom.neriplayer.mod.live.ModLiveFrame
import moe.ouom.neriplayer.mod.live.ModLiveState
import moe.ouom.neriplayer.mod.manifest.ModLiveSpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class AppModLiveTest {
    private val visible = MutableStateFlow(true)
    private val state = MutableStateFlow(SoundState.Ready)
    private var casting = false
    private val sound = AppModLive(visible, { casting }, state, { 30_000L }, { 1f })

    @After
    fun tearDown() = LiveSound.tap.setPlaying(false)

    @Test
    fun theReasonForSilenceIsKnown() {
        assertEquals(ModLiveState.Live, sound.state(background = false))
        state.value = SoundState.Unsupported
        assertEquals(ModLiveState.Unsupported, sound.state(background = false))
        state.value = SoundState.Paused
        assertEquals(ModLiveState.Paused, sound.state(background = false))
        casting = true
        assertEquals("nothing plays here while casting", ModLiveState.Casting, sound.state(background = false))
        visible.value = false
        assertEquals(ModLiveState.Background, sound.state(background = false))
        assertEquals(ModLiveState.Casting, sound.state(background = true))
    }

    /** 播放线程：先写够一秒，再每十毫秒跟上 */
    private suspend fun play() {
        val tap = LiveSound.tap
        tap.configure(48_000, 1, C.ENCODING_PCM_16BIT)
        tap.setPlaying(true)
        val block = ByteBuffer.allocateDirect(960).order(ByteOrder.LITTLE_ENDIAN)
        val started = System.nanoTime()
        var written = 0L
        while (true) {
            val now = (System.nanoTime() - started) / 1_000
            while (written * 1_000_000 / 48_000 < now + 200_000) {
                block.clear()
                repeat(480) { block.putShort((16_000 * sin(2 * PI * 1_000 * (written + it) / 48_000)).toInt().toShort()) }
                block.flip()
                tap.write(block, written * 1_000_000 / 48_000)
                written += 480
            }
            tap.onPosition(now, 1f)
            delay(10)
        }
    }

    @Test
    fun framesStopInTheBackgroundUnlessTheModAskedForThem() = runBlocking {
        val player = launch(Dispatchers.Default) { play() }
        val frames = MutableStateFlow<ModLiveFrame?>(null)
        val listener = launch(Dispatchers.Default) { sound.listen(ModLiveSpec(bands = 8, fps = 30)) { frames.value = it } }
        waitFor { frames.value != null }
        val frame = checkNotNull(frames.value)
        assertEquals(8, frame.bands.size)
        assertTrue(frame.positionMs in 30_000L..35_000L)
        visible.value = false
        waitFor { !LiveSound.wanted }
        visible.value = true
        waitFor { LiveSound.wanted }
        listener.cancelAndJoin()
        assertFalse("nobody is left", LiveSound.wanted)

        visible.value = false
        val background = launch(Dispatchers.Default) { sound.listen(ModLiveSpec(background = true)) {} }
        waitFor { LiveSound.wanted }
        background.cancelAndJoin()
        player.cancelAndJoin()
    }

    private suspend fun waitFor(condition: () -> Boolean) = withTimeout(10_000) { while (!condition()) delay(5) }

    @Test
    fun thePositionMovesOnBetweenTwoReports() {
        var nanos = 0L
        val clock = SongClock { nanos }
        assertEquals(1_000L, clock.at(1_000, 1f))
        nanos += 200_000_000
        assertEquals(1_200L, clock.at(1_000, 1f))
        assertEquals(1_300L, clock.at(1_000, 1.5f))
        assertEquals("a seek is followed at once", 400L, clock.at(400, 1f))
        repeat(20) {
            nanos += 1_000_000_000
            clock.at(400, 1f)
        }
        assertEquals("a report that never comes does not run away", 5_400L, clock.at(400, 1f))
        nanos += 60_000_000_000
        assertEquals("the time spent paused does not count", 400L, clock.at(400, 1f))
    }

    @Test
    fun theAppIsVisibleWhileAnyPageIsStarted() {
        val visibility = AppVisibility(mock(Application::class.java))
        val first = mock(Activity::class.java)
        assertFalse(visibility.visible.value)
        visibility.onActivityStarted(first)
        visibility.onActivityStarted(mock(Activity::class.java))
        visibility.onActivityStopped(first)
        assertTrue(visibility.visible.value)
        visibility.onActivityStopped(first)
        assertFalse(visibility.visible.value)
    }
}
