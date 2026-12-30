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
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntryRevision
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import org.junit.Assert.assertEquals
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
        answers.hold(listOf(song(1), song(2)))
        answers.askingAt("last")
        answers.hold(emptyList())
        runCurrent()
        entries.value = listOf(disliked(1), disliked(2))
        runCurrent()
        assertEquals("song 3 was not part of the answer", listOf(0), rounds)

        entries.value = listOf(disliked(1))
        runCurrent()
        assertEquals(listOf(0, 1), rounds)
        answers.hold(emptyList())
        entries.value = emptyList()
        runCurrent()
        assertEquals("the first try may have been offline, so the other song is worth one too", listOf(0, 1, 2), rounds)
        entries.value = listOf(disliked(1))
        runCurrent()
        entries.value = emptyList()
        runCurrent()
        assertEquals("that answer has been used up", listOf(0, 1, 2), rounds)

        entries.value = listOf(disliked(1))
        runCurrent()
        answers.hold(listOf(song(1)))
        answers.askingAt("other")
        entries.value = emptyList()
        runCurrent()
        assertEquals("that was at the end of another song", listOf(0, 1, 2), rounds)
    }

    @Test
    fun `a second answer keeps waiting for the songs of the first`() = runTest {
        val answers = answers()
        val rounds = mutableListOf<Int>()
        backgroundScope.launch { answers.retries.collect { rounds += it } }
        answers.askingAt("last")
        answers.hold(listOf(song(1), song(2)))
        answers.hold(listOf(song(2), song(3)))
        runCurrent()
        entries.value = listOf(disliked(2), disliked(3))
        runCurrent()
        assertEquals("song 1 came with the first answer", listOf(0, 1), rounds)
        entries.value = listOf(disliked(2))
        runCurrent()
        assertEquals("song 3 came with the second one", listOf(0, 1, 2), rounds)
    }

    @Test
    fun `one end of the queue counts one skip for each entry however often the mod is asked`() = runTest {
        val first = disliked(1).copy(permanent = false, suppressCount = 3)
        val second = disliked(2).copy(permanent = false, suppressCount = 3)
        entries.value = listOf(first, second, disliked(3))
        val rejected = mutableListOf<Set<DislikeEntryRevision>>()
        val dislikes = dislikes(rejected)
        val answers = EmptiedAnswers(dislikes)
        fun answer(songKey: String, vararg songs: SongItem) {
            answers.askingAt(songKey)
            val screening = dislikes.screen()
            songs.forEach(screening::allows)
            screening.countOnce(answers.counted)
            dislikes.accept(screening, emptyList())
            runCurrent()
        }
        answer("last", song(3), song(1))
        answer("last", song(1))
        assertEquals(listOf(setOf(first.revision)), rejected)
        answer("last", song(1), song(2))
        assertEquals("a song that was not there before still counts", listOf(setOf(first.revision), setOf(second.revision)), rejected)

        answer("other")
        answer("last", song(1))
        assertEquals("it came to the end once more", setOf(first.revision), rejected.last())
        assertEquals(3, rejected.size)
    }

    private fun TestScope.answers() = EmptiedAnswers(dislikes(mutableListOf()))

    private fun TestScope.dislikes(rejected: MutableList<Set<DislikeEntryRevision>>) = PlaybackDislikes(
        entries, MutableStateFlow(true), backgroundScope,
        record = { passed, _ -> emptyList<DislikeEntry>().also { rejected += passed.toSet() } },
        queueIsShared = { false }, onReleased = { _, _ -> }, nowMs = { 0L }
    ).also { runCurrent() }

    private fun disliked(id: Long) =
        DislikeEntry(HeartbeatSongIdentity.identityKey(song(id)), DislikeKind.SONG, permanent = true)

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "", 0L, 0L, null, channelId = "netease")
}
