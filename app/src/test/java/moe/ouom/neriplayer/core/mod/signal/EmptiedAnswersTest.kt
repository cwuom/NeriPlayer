package moe.ouom.neriplayer.core.mod.signal

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes
import moe.ouom.neriplayer.core.player.queue.heartbeat.HeartbeatSongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EmptiedAnswersTest {
    private val entries = MutableStateFlow(listOf(disliked(1), disliked(2), disliked(3)))

    @Test
    fun `asking again is worth it only when one of the answered songs is freed`() = runTest {
        val answers = answers()
        val rounds = mutableListOf<Int>()
        backgroundScope.launch { answers.retries.collect { rounds += it } }
        answers.askingAt("last")
        answers.emptied(listOf(song(1), song(2)))
        answers.askingAt("last")
        answers.emptied(emptyList())
        runCurrent()
        entries.value = listOf(disliked(1), disliked(2))
        runCurrent()
        assertEquals("song 3 was not part of the answer", listOf(0), rounds)

        entries.value = listOf(disliked(1))
        runCurrent()
        assertEquals(listOf(0, 1), rounds)
        entries.value = emptyList()
        runCurrent()
        assertEquals("that answer has been used up", listOf(0, 1), rounds)

        entries.value = listOf(disliked(1))
        runCurrent()
        answers.emptied(listOf(song(1)))
        runCurrent()
        entries.value = emptyList()
        runCurrent()
        assertEquals("another answer can be freed again", listOf(0, 1, 2), rounds)

        entries.value = listOf(disliked(1))
        runCurrent()
        answers.emptied(listOf(song(1)))
        answers.askingAt("other")
        entries.value = emptyList()
        runCurrent()
        assertEquals("that was at the end of another song", listOf(0, 1, 2), rounds)
    }

    @Test
    fun `one end of the queue counts one skip however often the mod is asked`() = runTest {
        val answers = answers()
        answers.askingAt("last")
        assertFalse("nothing was passed over", answers.emptied(emptyList()))
        assertFalse(answers.counted)
        assertTrue(answers.emptied(listOf(song(1))))
        answers.askingAt("last")
        assertFalse(answers.emptied(listOf(song(1))))
        assertTrue("songs that come later are not counted either", answers.counted)

        answers.askingAt("other")
        answers.askingAt("last")
        assertTrue("it came to the end once more", answers.emptied(listOf(song(1))))
    }

    private fun TestScope.answers() = EmptiedAnswers(
        PlaybackDislikes(
            entries, MutableStateFlow(true), backgroundScope, record = { _, _ -> emptyList() },
            queueIsShared = { false }, onReleased = { _, _ -> }, nowMs = { 0L }
        )
    ).also { runCurrent() }

    private fun disliked(id: Long) =
        DislikeEntry(HeartbeatSongIdentity.identityKey(song(id)), DislikeKind.SONG, permanent = true)

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "", 0L, 0L, null, channelId = "netease")
}
