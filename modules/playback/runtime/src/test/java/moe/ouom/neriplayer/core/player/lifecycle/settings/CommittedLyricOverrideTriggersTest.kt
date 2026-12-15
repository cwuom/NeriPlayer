package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            committedLyricOverrideTriggers(version, queue, MutableStateFlow(0L)).collect { triggers += 1 }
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

    @Test
    fun `replaying the same playlist re-projects edited lyrics`() = runTest {
        val store = PlayerQueueStateStore(AppQueueSongIdentity)
        val bindings = PlayerQueueSessionBindings(store)
        val platformSongs = listOf(song(1), song(2))
        bindings.startPlaylist(platformSongs, 0, PlaybackCommandSource.LOCAL)
        var triggers = 0
        var lyricAtTrigger: String? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            committedLyricOverrideTriggers(MutableStateFlow(1L), store.playlistFlow, bindings.playlistStarts).collect {
                triggers += 1
                lyricAtTrigger = store.playlistFlow.value.first().matchedLyric
            }
        }
        store.publish(listOf(song(1).copy(matchedLyric = "[00:01.00]edited"), song(2)), 0)
        store.publish(store.playlistFlow.value.reversed(), 1)
        store.publish(store.playlistFlow.value.reversed(), 0)
        assertEquals("projecting and reordering do not trigger again", 1, triggers)

        bindings.startPlaylist(platformSongs, 0, PlaybackCommandSource.LOCAL)

        assertEquals("the same songs came back without the stored edits", 2, triggers)
        assertNull("the trigger sees the replaced queue", lyricAtTrigger)
    }
}
