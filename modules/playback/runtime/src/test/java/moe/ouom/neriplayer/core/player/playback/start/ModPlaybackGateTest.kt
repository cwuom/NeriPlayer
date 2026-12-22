package moe.ouom.neriplayer.core.player.playback.start

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModPlaybackGateTest {
    private val song = SongItem(1L, "song", "artist", "album", 1L, 200_000L, null)

    private class Answers(override var asksBeforePlay: Boolean, private val allow: suspend () -> Boolean) : ModGate {
        var asked = 0
        override val asksBeforeDownload = false
        override suspend fun mayPlay(song: SongItem): Boolean {
            asked++
            return allow()
        }

        override suspend fun mayDownload(song: SongItem) = true
        override fun downloaded(song: SongItem) = Unit
    }

    @Test
    fun `nothing is asked when no mod cares or the request is not the user's`() = runTest {
        val answers = Answers(asksBeforePlay = false) { false }
        assertEquals("url", ModPlaybackGate { answers }.unlessRefused(song, asks = true) { "url" })
        answers.asksBeforePlay = true
        assertEquals("url", ModPlaybackGate { answers }.unlessRefused(song, asks = false) { "url" })
        assertEquals("url", ModPlaybackGate { null }.unlessRefused(song, asks = true) { "url" })
        assertEquals(0, answers.asked)
    }

    @Test
    fun `the address is looked up while the mod is still thinking`() = runTest {
        val resolved = CompletableDeferred<Unit>()
        val gate = ModPlaybackGate { Answers(asksBeforePlay = true) { resolved.await(); true } }

        assertEquals("url", gate.unlessRefused(song, asks = true) { resolved.complete(Unit); "url" })
    }

    @Test
    fun `a refusal gives up the lookup that is under way`() = runTest {
        val gate = ModPlaybackGate { Answers(asksBeforePlay = true) { false } }

        assertNull(gate.unlessRefused<String>(song, asks = true) { awaitCancellation() })
    }

    @Test
    fun `a queue nobody may hear ends after one round, and an allowed song starts the count again`() = runTest {
        var allowed = false
        val gate = ModPlaybackGate { Answers(asksBeforePlay = true) { allowed } }
        assertFalse(gate.refusedWholeQueue(2))
        allowed = true
        gate.unlessRefused(song, asks = true) { "url" }

        assertFalse(gate.refusedWholeQueue(2))
        assertTrue(gate.refusedWholeQueue(2))
        assertFalse("the next attempt gets a fresh round", gate.refusedWholeQueue(2))
    }
}
