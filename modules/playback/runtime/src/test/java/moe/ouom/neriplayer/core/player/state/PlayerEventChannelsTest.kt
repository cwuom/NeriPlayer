package moe.ouom.neriplayer.core.player.state

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerEventChannelsTest {
    private val channels = PlayerEventChannels()

    @Test
    fun `only local controls supersede a pending play before dispatch`() {
        val observed = mutableListOf<Long>()
        channels.transportControl(PlaybackCommandSource.LOCAL) { observed += channels.localControlVersion.value }
        channels.tryEmitPlaybackCommand(PlaybackCommand(type = "NEXT", source = PlaybackCommandSource.LOCAL))
        channels.transportControl(PlaybackCommandSource.REMOTE_SYNC) { observed += channels.localControlVersion.value }
        channels.transportControl { observed += channels.localControlVersion.value }
        assertEquals(listOf(1L, 1L, 2L), observed)
    }

    @Test
    fun `every local shuffle choice is a new one and synced modes are not choices`() {
        channels.noteShuffleChoice(true, PlaybackCommandSource.REMOTE_SYNC)
        assertNull(channels.shuffleChoice)
        channels.noteShuffleChoice(true, PlaybackCommandSource.LOCAL)
        val first = channels.shuffleChoice
        channels.noteShuffleChoice(false, PlaybackCommandSource.REMOTE_SYNC)
        assertSame(first, channels.shuffleChoice)
        channels.noteShuffleChoice(true, PlaybackCommandSource.LOCAL)
        assertNotSame(first, channels.shuffleChoice)
        assertEquals(true, channels.shuffleChoice?.enabled)
    }

    @Test
    fun `a shuffle choice is noted before the switch and a synced one still switches`() {
        val observed = mutableListOf<Boolean?>()
        channels.shuffleControl(true, PlaybackCommandSource.REMOTE_SYNC) { observed += channels.shuffleChoice?.enabled }
        channels.shuffleControl(true, PlaybackCommandSource.LOCAL) { observed += channels.shuffleChoice?.enabled }
        channels.shuffleControl(false, PlaybackCommandSource.REMOTE_SYNC) { observed += channels.shuffleChoice?.enabled }
        channels.shuffleControl(false, PlaybackCommandSource.LOCAL) { observed += channels.shuffleChoice?.enabled }
        assertEquals(listOf(null, true, true, false), observed)
    }

    @Test
    fun `playback commands buffer 32 behind a busy collector and drop the rest`() = runTest(UnconfinedTestDispatcher()) {
        val command = PlaybackCommand(type = "PLAY", source = PlaybackCommandSource.LOCAL)
        backgroundScope.launch { channels.playbackCommands.collect { awaitCancellation() } }

        assertTrue("first command is handed to the collector", channels.tryEmitPlaybackCommand(command))
        repeat(32) { assertTrue("buffered command $it", channels.tryEmitPlaybackCommand(command)) }
        assertFalse("a full buffer drops instead of suspending", channels.tryEmitPlaybackCommand(command))
    }

    @Test
    fun `playback commands reach an active collector`() = runTest(UnconfinedTestDispatcher()) {
        val command = PlaybackCommand(type = "PAUSE", source = PlaybackCommandSource.LOCAL)
        val received = async { channels.playbackCommands.first() }

        assertTrue(channels.tryEmitPlaybackCommand(command))
        assertSame(command, received.await())
    }
}
