package moe.ouom.neriplayer.core.player.mods

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.ModRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModFailureGateTest {
    private val song = SongItem(1L, "song", "artist", "Netease", 1L, 200_000L, null)
    private val decisions = mutableListOf<ModRecovery>()

    private class Answers(override var asksAfterFailure: Boolean = true, var answer: ModRecovery?) : ModGate {
        val attempts = mutableListOf<Int>()
        override val asksBeforePlay = false
        override val asksBeforeDownload = false
        override suspend fun mayPlay(song: SongItem) = true
        override suspend fun mayDownload(song: SongItem) = true
        override fun downloaded(song: SongItem) = Unit
        override suspend fun recover(song: SongItem, failure: ModFailure, attempt: Int): ModRecovery? {
            attempts += attempt
            return answer
        }
    }

    @Test
    fun `nobody is asked without a mod that cares`() = runTest {
        assertFalse(ModFailureGate { null }.ask(this, song, ModFailure.Login, 1, decisions::add))
        assertFalse(ModFailureGate { Answers(asksAfterFailure = false, ModRecovery.Stop) }.ask(this, song, ModFailure.Login, 1, decisions::add))
        assertTrue(decisions.isEmpty())
    }

    @Test
    fun `a song is retried three times and then skipped`() = runTest {
        val answers = Answers(answer = ModRecovery.Retry)
        val gate = ModFailureGate { answers }
        for (failures in 1..4) {
            assertTrue(gate.ask(this, song, ModFailure.Playback, failures, decisions::add))
            testScheduler.runCurrent()
        }
        assertEquals(listOf(1, 2, 3, 4), answers.attempts)
        assertEquals(List(3) { ModRecovery.Retry } + ModRecovery.Skip, decisions)
    }

    @Test
    fun `the count starts again for another song and after the song has played`() = runTest {
        val answers = Answers(answer = null)
        val gate = ModFailureGate { answers }
        gate.ask(this, song, ModFailure.Playback, 1, decisions::add)
        gate.ask(this, song, ModFailure.Playback, 2, decisions::add)
        gate.ask(this, song.copy(id = 2L), ModFailure.Playback, 3, decisions::add)
        gate.ask(this, song.copy(id = 2L), ModFailure.Playback, 1, decisions::add)
        testScheduler.runCurrent()
        assertEquals(listOf(1, 2, 1, 1), answers.attempts)
        assertEquals("no answer goes on as before", List(4) { ModRecovery.Skip }, decisions)
    }
}
