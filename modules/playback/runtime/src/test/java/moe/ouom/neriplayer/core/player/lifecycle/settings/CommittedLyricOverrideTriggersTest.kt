package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommittedLyricOverrideTriggersTest {
    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "album", 0L, 120_000L, null)

    @Test
    fun `a new queue re-projects edited lyrics while lyric and order changes do not`() = runTest {
        val version = MutableStateFlow(1L)
        val queue = MutableStateFlow(listOf(song(1), song(2)))
        var triggers = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            committedLyricOverrideTriggers(version, queue).collect { triggers += 1 }
        }
        assertEquals("startup projects once", 1, triggers)

        queue.value = listOf(song(1), song(2).copy(matchedLyric = "[00:01.00]edited"))
        queue.value = listOf(song(2), song(1))
        assertEquals("projected lyrics and reordering keep the same songs", 1, triggers)

        queue.value = listOf(song(3), song(4))
        assertEquals("a queue started from online data needs the stored edits", 2, triggers)

        version.value = 2L
        assertEquals("a committed edit or sync still re-projects", 3, triggers)
    }
}
