package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class SideIslandPlacementWriterTest {
    @Test
    fun `the next gesture can save after a failed write`() = runTest {
        val placements = Channel<FloatingLyricsSideIsland>(Channel.CONFLATED)
        val start = FloatingLyricsSideIsland()
        val latest = start.copy(collapsed = true)
        val saved = mutableListOf<FloatingLyricsSideIsland>()
        placements.send(start)

        persistSideIslandPlacements(placements) { placement ->
            if (placement == start) {
                placements.send(start.copy(positionY = 0.4f))
                placements.send(latest)
                placements.close()
                throw IOException("no space left")
            }
            saved += placement
        }

        assertEquals(listOf(latest), saved)
    }

    @Test(expected = CancellationException::class)
    fun `cancellation still stops the writer`() = runTest {
        val placements = Channel<FloatingLyricsSideIsland>(Channel.CONFLATED)
        placements.send(FloatingLyricsSideIsland())
        placements.close()
        persistSideIslandPlacements(placements) { throw CancellationException() }
    }
}
