package moe.ouom.neriplayer.core.player.heartbeat

import java.io.IOException
import kotlin.random.Random
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackDislikesTest {
    private val songs = (1L..5L).map { queuedSong(it, artist = if (it == 4L) "Loud / Artist" else "Artist $it") }

    @Test
    fun `songs and artists on the list are skipped until their rule runs out`() {
        val dated = dislikedSong(songs[2]).copy(permanent = false, blockUntilMs = 1_000L)
        val fixture = DislikesFixture(dislikedSong(songs[1]), dated, dislikedArtist("loud"), dislikedSong(songs[4], count = 2, used = 2))

        assertEquals(listOf(1, 2, 3), fixture.skipped(songs))
        fixture.now = 1_000L
        assertEquals("the date has passed", listOf(1, 3), fixture.skipped(songs))
        fixture.entries.value = emptyList()
        fixture.settle()
        assertEquals(emptyList<Int>(), fixture.skipped(songs))
    }

    @Test
    fun `nothing is skipped with the switch off or in a queue shared with others`() {
        val fixture = DislikesFixture(dislikedSong(songs[1], count = 1))
        fixture.shared = true
        assertEquals(emptyList<Int>(), fixture.skipped(songs))
        fixture.dislikes.onAdvanced(songs at 0, songs at 2)

        fixture.shared = false
        fixture.enabled.value = false
        fixture.settle()
        assertEquals(emptyList<Int>(), fixture.skipped(songs))
        assertFalse(fixture.dislikes.blocks(songs[1]))
        fixture.dislikes.onAdvanced(songs at 0, songs at 2)
        fixture.settle()

        assertTrue(fixture.rejected.isEmpty())
    }

    @Test
    fun `a queue made only of disliked songs plays as usual and spends nothing`() {
        val fixture = DislikesFixture(dislikedSong(songs[0], count = 3), dislikedSong(songs[1], count = 3))
        val queue = songs.take(2)

        assertEquals(emptyList<Int>(), fixture.skipped(queue))
        fixture.dislikes.onAdvanced(queue at 0, queue at 1)
        fixture.settle()

        assertTrue(fixture.rejected.isEmpty())
        assertEquals(0, fixture.dislikes.startIndexOf(queue, shuffled = false))
    }

    @Test
    fun `one advance spends one skip of every rule it passed`() {
        val song = dislikedSong(songs[1], count = 3)
        val artist = dislikedArtist("loud", count = 3)
        val fixture = DislikesFixture(song, artist, dislikedSong(songs[2]))

        fixture.dislikes.onAdvanced(songs at 0, songs at 4)
        fixture.settle()
        assertEquals("the permanent one has nothing to count", listOf(setOf(song.revision, artist.revision)), fixture.rejected)

        fixture.dislikes.onAdvanced(songs at 4, songs at 0)
        fixture.settle()
        assertEquals("nothing was passed over", 1, fixture.rejected.size)
    }

    @Test
    fun `a wrap that shuffled again counts the rest of the old round and the start of the new one`() {
        val left = dislikedSong(songs[4], count = 3)
        val ahead = dislikedSong(songs[1], count = 3)
        val fixture = DislikesFixture(left, ahead)
        val next = listOf(songs[1], songs[2], songs[4], songs[3], songs[0])

        fixture.dislikes.onAdvanced(songs at 3, next at 1)
        fixture.settle()

        assertEquals(listOf(setOf(left.revision, ahead.revision)), fixture.rejected)
    }

    @Test
    fun `a song whose skips are used up plays and is announced`() {
        val spent = dislikedSong(songs[1], count = 2, used = 2)
        val fixture = DislikesFixture(spent)

        fixture.dislikes.onAdvanced(songs at 0, songs at 1)
        fixture.settle()

        assertEquals(listOf(songs[1] to spent), fixture.notices)
        fixture.entries.value = listOf(spent.copy(suppressUsed = 3))
        fixture.settle()
        fixture.dislikes.onAdvanced(songs at 0, songs at 1)
        fixture.settle()
        assertEquals("once is enough", 1, fixture.notices.size)
    }

    @Test
    fun `a failed write does not stop later ones`() {
        val rule = dislikedSong(songs[1], count = 3)
        val fixture = DislikesFixture(rule)
        fixture.recordFailure = IOException("disk full")
        fixture.dislikes.onAdvanced(songs at 0, songs at 2)
        fixture.settle()
        assertTrue(fixture.rejected.isEmpty())

        fixture.recordFailure = null
        fixture.dislikes.onAdvanced(songs at 0, songs at 2)
        fixture.settle()
        assertEquals(listOf(setOf(rule.revision)), fixture.rejected)
    }

    @Test
    fun `playing a whole list starts at the first song that may play`() {
        val rule = dislikedSong(songs[0], count = 3)
        val fixture = DislikesFixture(rule, dislikedSong(songs[1]))

        assertEquals(2, fixture.dislikes.startIndexOf(songs, shuffled = false))
        fixture.settle()
        assertEquals(listOf(setOf(rule.revision)), fixture.rejected)
        assertEquals(setOf(2, 3, 4), (0..99).mapTo(HashSet()) { fixture.dislikes.startIndexOf(songs, shuffled = true, Random(it)) })
        fixture.settle()
        assertEquals("a random start passes nothing", 1, fixture.rejected.size)
        assertEquals(0, fixture.dislikes.startIndexOf(emptyList(), shuffled = true))
    }

    @Test
    fun `the start of a list needs no dislikes installed`() {
        assertEquals(0, playAllStartIndex(songs, shuffled = false))
        assertEquals(0, playAllStartIndex(emptyList(), shuffled = true))
        assertTrue(playAllStartIndex(songs, shuffled = true) in songs.indices)
        assertFalse(queueSkipsIn(songs)(0))

        val fixture = DislikesFixture(dislikedSong(songs[0]))
        fixture.installedDuring {
            assertEquals(1, playAllStartIndex(songs, shuffled = false))
            assertTrue(queueSkipsIn(songs)(0))
        }
    }

    @Test
    fun `the next song is worked out again only when other songs are blocked`() {
        val rule = dislikedSong(songs[1], count = 2)
        val fixture = DislikesFixture(rule)
        assertEquals(1, fixture.blockingChanges)

        fixture.entries.value = listOf(rule.copy(suppressUsed = 1))
        fixture.settle()
        assertEquals("only the count moved", 1, fixture.blockingChanges)
        fixture.entries.value = listOf(rule.copy(suppressUsed = 2))
        fixture.settle()
        assertEquals(2, fixture.blockingChanges)
        val before = fixture.dislikes.changes.value
        fixture.enabled.value = false
        fixture.settle()
        assertEquals("nothing was blocked any more", 2, fixture.blockingChanges)
        assertNotEquals(before, fixture.dislikes.changes.value)
    }

    private infix fun List<SongItem>.at(index: Int) = PlayerQueueSnapshot.from(this, index)

    private fun DislikesFixture.skipped(queue: List<SongItem>): List<Int> = queue.indices.filter(dislikes.skipsIn(queue))
}
