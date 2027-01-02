package moe.ouom.neriplayer.core.player.heartbeat

import java.io.IOException
import kotlin.random.Random
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.playback.SleepTimerMode
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
    fun `a song marked by an older version is skipped and an artist key is left as it is`() {
        val oldKey = DislikeEntry("2|netease|", DislikeKind.SONG, permanent = true)
        val artist = DislikeEntry("3|netease|", DislikeKind.ARTIST, permanent = true)
        assertEquals(listOf(1), DislikesFixture(oldKey, artist).skipped(songs))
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
        assertTrue("nothing plays yet, it may still be cancelled", fixture.rejected.isEmpty())
        fixture.start(songs[2])
        fixture.start(songs[2])
        fixture.settle()
        assertEquals("a second start is one the user picked", listOf(setOf(rule.revision)), fixture.rejected)

        assertEquals(setOf(2, 3, 4), (0..99).mapTo(HashSet()) { fixture.dislikes.startIndexOf(songs, shuffled = true, Random(it)) })
        fixture.start(songs[fixture.dislikes.startIndexOf(songs, shuffled = true)])
        assertEquals(2, fixture.dislikes.startIndexOf(songs, shuffled = false))
        fixture.start(songs[4])
        fixture.settle()
        assertEquals("a random start passes nothing, and neither does another song", 1, fixture.rejected.size)
        assertEquals(0, fixture.dislikes.startIndexOf(emptyList(), shuffled = true))
    }

    @Test
    fun `a list that starts with a song that is back announces it`() {
        val spent = dislikedSong(songs[0], count = 1, used = 1)
        val fixture = DislikesFixture(spent)

        assertEquals(0, fixture.dislikes.startIndexOf(songs, shuffled = false))
        fixture.start(songs[0])
        fixture.settle()

        assertEquals(listOf(songs[0] to spent), fixture.notices)
    }

    @Test
    fun `stopping in front of disliked songs spends their skips too`() {
        val last = dislikedSong(songs[4], count = 1)
        val fixture = DislikesFixture(last)

        fixture.dislikes.onFinished(songs at 4)
        fixture.dislikes.onFinished(songs at 3)
        fixture.settle()
        assertEquals(listOf(setOf(last.revision)), fixture.rejected)

        fixture.dislikes.onFinished(listOf(songs[4], songs[4]) at 0)
        fixture.shared = true
        fixture.dislikes.onFinished(songs at 3)
        fixture.settle()
        assertEquals("nothing is skipped in a queue of disliked songs or in a room", 1, fixture.rejected.size)
    }

    @Test
    fun `only the songs right behind the last one are due when playback stops`() {
        val behind = dislikedSong(songs[1], count = 5)
        val later = dislikedSong(songs[3], count = 5)
        val fixture = DislikesFixture(behind, later)
        fixture.dislikes.onFinished(songs at 0)
        fixture.dislikes.onFinished(songs at 1)
        fixture.settle()
        assertEquals("a mod may refuse the others, and those had their turn", listOf(setOf(behind.revision)), fixture.rejected)
    }

    @Test
    fun `a new name for a numbered artist changes what is blocked`() {
        val entry = DislikeEntry("netease-artist:7", DislikeKind.ARTIST, permanent = true, title = "Old")
        val fixture = DislikesFixture(entry)
        val changes = fixture.blockingChanges
        fixture.entries.value = listOf(entry.copy(title = "Other"))
        fixture.settle()
        assertEquals(changes + 1, fixture.blockingChanges)
        fixture.entries.value = listOf(entry.copy(title = "other", coverUrl = "https://c.test/1.jpg"))
        fixture.settle()
        assertEquals("the same name to the player", changes + 1, fixture.blockingChanges)
    }

    @Test
    fun `the name of a numbered artist blocks more once it is on the list itself`() {
        val numbered = DislikeEntry("netease-artist:7", DislikeKind.ARTIST, permanent = true, title = "DC")
        val fixture = DislikesFixture(numbered)
        var more = 0
        fixture.onMoreBlocked = { more++ }
        val namesake = queuedSong(9L, artist = "DC").copy(neteaseArtists = listOf(NeteaseArtistSummary(9L, "DC")))
        assertFalse(fixture.dislikes.blocks(namesake))
        val changes = fixture.blockingChanges
        fixture.entries.value = listOf(numbered, dislikedArtist("dc"))
        fixture.settle()
        assertTrue(fixture.dislikes.blocks(namesake))
        assertEquals("the next song has to be picked again", changes + 1 to 1, fixture.blockingChanges to more)
        fixture.entries.value = listOf(numbered)
        fixture.settle()
        assertEquals("and again when the name is taken off", changes + 2 to 1, fixture.blockingChanges to more)
    }

    @Test
    fun `an artist picked from a full song is skipped in a restored queue`() {
        val fixture = DislikesFixture(DislikeEntry("netease-artist:7", DislikeKind.ARTIST, permanent = true, title = "Other"))
        val restored = listOf(songs[0], queuedSong(9L, artist = "Someone / Other"), songs[2])
        assertEquals(listOf(1), fixture.skipped(restored))
    }

    @Test
    fun `going on after the playing song was removed spends the skips in between`() {
        val passed = dislikedSong(songs[1], count = 1)
        val fixture = DislikesFixture(passed)

        val left = songs.drop(1)
        fixture.dislikes.onRemoved(left at 1, following = 0)
        fixture.dislikes.onRemoved(left at 1, following = 1)
        fixture.settle()
        assertEquals(listOf(setOf(passed.revision)), fixture.rejected)

        fixture.dislikes.onRemoved(songs.take(2) at 0, following = 1)
        fixture.settle()
        assertEquals("nothing behind it may play, so an earlier song does", 2, fixture.rejected.size)
        fixture.dislikes.onRemoved(songs.take(2) at 0, following = 2)
        fixture.settle()
        assertEquals("the disliked one was in front and had its turn already", 2, fixture.rejected.size)
        fixture.shared = true
        fixture.dislikes.onRemoved(songs.take(2) at 0, following = 1)
        fixture.settle()
        assertEquals(2, fixture.rejected.size)
    }

    @Test
    fun `the sleep timer spends the skips at the end only when it waited for the whole list`() {
        val last = dislikedSong(songs[4], count = 2)
        val fixture = DislikesFixture(last)

        fixture.dislikes.onTimerStopped(SleepTimerMode.FINISH_CURRENT, songs at 3)
        fixture.settle()
        assertTrue(fixture.rejected.isEmpty())
        fixture.dislikes.onTimerStopped(SleepTimerMode.FINISH_PLAYLIST, songs at 3)
        fixture.settle()
        assertEquals(listOf(setOf(last.revision)), fixture.rejected)
    }

    @Test
    fun `going back to a song that may play again announces it as well`() {
        val spent = dislikedSong(songs[1], count = 1, used = 1)
        val fixture = DislikesFixture(spent)

        fixture.shared = true
        fixture.dislikes.onReturned(songs[1])
        fixture.settle()
        assertTrue(fixture.notices.isEmpty())
        fixture.shared = false
        fixture.dislikes.onReturned(null)
        fixture.dislikes.onReturned(songs[1])
        fixture.settle()
        assertEquals(listOf(songs[1] to spent), fixture.notices)
    }

    @Test
    fun `a random start finds the one song that may play in a long list`() {
        val many = List(200) { songs[0].copy(id = 1_000L + it) }
        val fixture = DislikesFixture(*many.filterIndexed { at, _ -> at != 150 }.map { dislikedSong(it) }.toTypedArray())
        assertEquals(setOf(150), (0..20).mapTo(HashSet()) { fixture.dislikes.startIndexOf(many, shuffled = true, Random(it)) })
    }

    @Test
    fun `a rule that runs out by itself frees its song and says so`() {
        val timed = dislikedSong(songs[1]).copy(permanent = false, blockUntilMs = 1_000L)
        val fixture = DislikesFixture(timed)
        assertEquals(listOf(1), fixture.skipped(songs))

        fixture.advance(999L)
        assertEquals(listOf(1), fixture.skipped(songs))
        assertEquals(1, fixture.blockingChanges)
        fixture.advance(1L)
        assertEquals(emptyList<Int>(), fixture.skipped(songs))
        assertEquals(2, fixture.blockingChanges)
        assertTrue(fixture.dislikes.blocked.value.isEmpty())
    }

    @Test
    fun `a batch is screened with the list as it is when its songs arrive`() {
        val fixture = DislikesFixture()
        val screening = fixture.dislikes.screen()
        assertTrue(screening.allows(songs[1]))

        fixture.entries.value = listOf(dislikedSong(songs[1]))
        fixture.settle()
        assertFalse(screening.allows(songs[1]))
        assertTrue(screening.filteredAny)
    }

    @Test
    fun `positions are not looked up again until the queue or the list changes`() {
        val fixture = DislikesFixture(dislikedSong(songs[1]))
        assertSame(fixture.dislikes.skipsIn(songs), fixture.dislikes.skipsIn(songs))

        val other = songs.reversed()
        assertEquals(listOf(3), fixture.skipped(other))
        assertEquals(listOf(1), fixture.skipped(songs))
        fixture.entries.value += dislikedSong(songs[0])
        fixture.settle()
        assertEquals(listOf(0, 1), fixture.skipped(songs))
        assertFalse("there is no such position", fixture.dislikes.skipsIn(songs)(songs.size))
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
        assertTrue(fixture.dislikes.blocked.value.isEmpty())
        fixture.enabled.value = false
        fixture.settle()
        assertEquals("nothing was blocked any more", 2, fixture.blockingChanges)
    }

    private infix fun List<SongItem>.at(index: Int) = PlayerQueueSnapshot.from(this, index)

    private fun DislikesFixture.skipped(queue: List<SongItem>): List<Int> = queue.indices.filter(dislikes.skipsIn(queue))
}
