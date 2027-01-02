package moe.ouom.neriplayer.core.player.prepare

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PreparationPlayerTest {
    private var appReady = true
    private var playerReady = false
    private var starts = 0
    private var start: suspend () -> Unit = { playerReady = true }
    private val player = PreparationPlayer({ appReady }, { playerReady }, { starts++; start() })

    @Test
    fun `without a page on screen the player is started here`() = runTest {
        assertTrue(player.await())
        assertEquals(1, starts)

        assertTrue(player.await())
        assertEquals("only once", 1, starts)
    }

    @Test
    fun `a page that is starting goes first`() = runTest {
        launch { delay(3_000L); playerReady = true }

        assertTrue(player.await())

        assertEquals(0, starts)
    }

    @Test
    fun `nothing is started before the app is set up`() = runTest {
        appReady = false

        assertFalse(player.await())

        assertEquals(0, starts)
        assertEquals(PreparationPlayer.WAIT_MS, currentTime)
    }

    @Test
    fun `a player that cannot be started means another time`() = runTest {
        start = { throw IOException("saved queue") }
        assertFalse(player.await())

        start = { throw CancellationException("the phone was unplugged") }
        assertTrue(runCatching { player.await() }.exceptionOrNull() is CancellationException)
    }
}
