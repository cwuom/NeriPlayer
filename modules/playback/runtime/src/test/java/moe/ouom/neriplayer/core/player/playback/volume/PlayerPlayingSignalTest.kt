package moe.ouom.neriplayer.core.player.playback.volume

import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerPlayingSignalTest {
    private val player = mock(Player::class.java)
    private val listener = ArgumentCaptor.forClass(Player.Listener::class.java)

    @Test
    fun `a playing player returns without registering a listener`() = runTest {
        `when`(player.isPlaying).thenReturn(true)

        player.awaitPlaying()

        verify(player).isPlaying
        verifyNoMoreInteractions(player)
    }

    @Test
    fun `waits for the engine to report playing and then stops listening`() = runTest {
        `when`(player.isPlaying).thenReturn(false)
        val waiting = launch { player.awaitPlaying() }
        runCurrent()
        verify(player).addListener(listener.capture())

        listener.value.onIsPlayingChanged(false)
        runCurrent()
        assertTrue(waiting.isActive)

        listener.value.onIsPlayingChanged(true)
        runCurrent()
        assertTrue(waiting.isCompleted)
        verify(player).removeListener(listener.value)
    }

    @Test
    fun `cancelling the wait removes the listener`() = runTest {
        `when`(player.isPlaying).thenReturn(false)
        val waiting = launch { player.awaitPlaying() }
        runCurrent()
        verify(player).addListener(listener.capture())

        waiting.cancel()
        runCurrent()

        assertTrue(waiting.isCancelled)
        verify(player).removeListener(listener.value)
    }
}
