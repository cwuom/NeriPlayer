package moe.ouom.neriplayer.core.player.playback.start

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals("url", ModPlaybackGate { answers }.unlessRefused(song, asks = { true }) { "url" })
        answers.asksBeforePlay = true
        assertEquals("url", ModPlaybackGate { answers }.unlessRefused(song, asks = { false }) { "url" })
        assertEquals("url", ModPlaybackGate { null }.unlessRefused(song, asks = { true }) { "url" })
        assertEquals(0, answers.asked)
    }

    @Test
    fun `the address is looked up while the mod is still thinking`() = runTest {
        val resolved = CompletableDeferred<Unit>()
        val gate = ModPlaybackGate { Answers(asksBeforePlay = true) { resolved.await(); true } }

        assertEquals("url", gate.unlessRefused(song, asks = { true }) { resolved.complete(Unit); "url" })
    }

    @Test
    fun `a refusal gives up the lookup that is under way`() = runTest {
        val gate = ModPlaybackGate { Answers(asksBeforePlay = true) { false } }

        assertNull(gate.unlessRefused<String>(song, asks = { true }) { awaitCancellation() })
    }

    @Test
    fun `joining a room while the mod is thinking leaves the decision to the room`() = runTest {
        var alone = true
        val gate = ModPlaybackGate { Answers(asksBeforePlay = true) { alone = false; false } }

        assertEquals("url", gate.unlessRefused(song, asks = { alone }) { "url" })
    }

    @Test
    fun `a queue nobody may hear ends after one round`() {
        val round = Round(listOf(song(1), song(2), song(2)))
        assertEquals(listOf(false, true), round.refuse(1, 2))
        assertEquals("the next attempt gets a fresh round", listOf(false), round.refuse(1))
    }

    @Test
    fun `starting something else starts a new round`() {
        val gate = ModPlaybackGate { null }
        // 没有循环时，最后一首被拒绝以后就停下了，没有凑满一轮
        Round(listOf(song(2), song(1)), gate).refuse(1)

        val next = Round(listOf(song(1), song(2)), gate, firstToken = 50L)
        assertEquals("song 2 has not been asked about yet", listOf(false), next.refuse(1))
        assertEquals(listOf(true), next.refuse(2))
    }

    @Test
    fun `a reshuffled queue goes on until every song has really been asked about`() {
        val round = Round(listOf(song(1), song(2), song(3)))
        // 从 2 开始随机播放，转完一轮重新洗牌以后又先碰到 2，这时还没有问过 1
        assertEquals(listOf(false, false, false, true), round.refuse(2, 3, 2, 1))
    }

    /** 播放器那一侧：每跳过一首就开始一次新的播放请求 */
    private class Round(
        private val queue: List<SongItem>, private val gate: ModPlaybackGate = ModPlaybackGate { null }, firstToken: Long = 1L
    ) {
        private var token = firstToken

        fun refuse(vararg ids: Long): List<Boolean> = ids.map { id ->
            var whole = false
            gate.skip(queue.first { it.id == id }, queue, token) { whole = it; ++token }
            whole
        }
    }

    private fun song(id: Long) = song.copy(id = id)
}
