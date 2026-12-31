package moe.ouom.neriplayer.core.player.playback.start

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModGate
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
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

    private class Limits(var cares: Boolean = true, private val answer: suspend () -> ModLimitAnswer? = { null }) : ModGate {
        val heard = mutableListOf<PlaybackLimit>()
        override val asksBeforePlay = false
        override val asksBeforeDownload = false
        override val asksWhenLimited get() = cares
        override suspend fun mayPlay(song: SongItem) = true
        override suspend fun mayDownload(song: SongItem) = true
        override suspend fun limited(song: SongItem, limit: PlaybackLimit): ModLimitAnswer? {
            heard += limit
            return answer()
        }

        override fun downloaded(song: SongItem) = Unit
    }

    @Test
    fun `a limited song is only talked about when somebody wants to`() = runTest {
        val limits = Limits { ModLimitAnswer.Skip }
        val gate = ModPlaybackGate { limits }
        assertEquals(ModLimitAnswer.Skip, gate.whenLimited(song, PREVIEW) { true })
        assertNull("nothing is wrong with this song", gate.whenLimited(song, null) { true })
        assertNull("the room decides", gate.whenLimited(song, PREVIEW) { false })
        assertEquals(listOf(PREVIEW), limits.heard)
        assertTrue(gate.asksWhenLimited)
        limits.cares = false
        assertNull(gate.whenLimited(song, PREVIEW) { true })
        assertNull(ModPlaybackGate { null }.whenLimited(song, PREVIEW) { true })
        assertFalse(ModPlaybackGate { null }.asksWhenLimited)
    }

    @Test
    fun `an answer that comes after joining a room is dropped`() = runTest {
        var alone = true
        val gate = ModPlaybackGate { Limits { alone = false; ModLimitAnswer.Stop } }
        assertNull(gate.whenLimited(song, PREVIEW) { alone })
    }

    @Test
    fun `clips of every platform and refusals of a mod count as limited`() {
        val budget = SongUrlRetryBudget()
        assertNull(limitOf(SongUrlResult.Failure, budget))
        assertNull(limitOf(SongUrlResult.Success("https://a"), budget))
        val clip = SongUrlResult.Success("https://a", isPreviewClip = true, noticeMessage = "Preview only")
        assertEquals(PlaybackLimit(PlaybackLimit.Kind.Preview, message = "Preview only"), limitOf(clip, budget))
        val own = PlaybackLimit(PlaybackLimit.Kind.Preview, message = "60 s", preview = ModPreview(0, 60_000))
        val ofMod = clip.copy(audioInfo = PlaybackAudioInfo(PlaybackAudioSource.MOD, limit = own))
        assertEquals("the mod's own words come first", own, limitOf(ofMod, budget))

        budget.limit = PlaybackLimit(PlaybackLimit.Kind.Refused, "member")
        assertEquals(budget.limit, limitOf(SongUrlResult.Failure, budget))
        assertEquals(budget.limit, limitOf(SongUrlResult.RequiresLogin, budget))
        assertNull(limitOf(SongUrlResult.WaitingForAuthoritativeStream, budget))
        assertNull("another source played it after all", limitOf(SongUrlResult.Success("https://a"), budget))
    }

    @Test
    fun `a queue nobody may hear ends after one round`() {
        val round = Round(listOf(song(1), song(2), song(2)))
        assertEquals(listOf(false, true), round.refuse(1, 2))
        assertEquals("the next attempt gets a fresh round", listOf(false), round.refuse(1))
    }

    @Test
    fun `a disliked song that is never reached does not keep the round going`() {
        val round = Round(listOf(song(1), song(2), song(3)))
        DislikesFixture(dislikedSong(song(2))).installedDuring {
            assertEquals(listOf(false, true), round.refuse(1, 3))
        }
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

    private companion object {
        val PREVIEW = PlaybackLimit(PlaybackLimit.Kind.Preview)
    }
}
