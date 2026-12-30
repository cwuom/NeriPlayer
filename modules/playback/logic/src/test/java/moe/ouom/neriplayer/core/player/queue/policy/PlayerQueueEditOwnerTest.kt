package moe.ouom.neriplayer.core.player.queue.policy

import moe.ouom.neriplayer.core.player.queue.TestQueueSongIdentity
import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.data.model.playback.queue.RemovedQueuePlaybackAction
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerQueueEditOwnerTest {
    private val editOwner = PlayerQueueEditOwner(TestQueueSongIdentity)
    private val first = song(1, "First")
    private val second = song(2, "Second")
    private val third = song(3, "Third")
    private val fourth = song(4, "Fourth")

    // 同一首歌的在线版和下载版
    private val online = song(1, "First")
    private val file = online.copy(localFilePath = "/music/1.flac")
    private val copyOwner = PlayerQueueEditOwner(object : QueueSongIdentity by TestQueueSongIdentity {
        override fun isSameCopy(song: SongItem, other: SongItem): Boolean = song.id == other.id && song.localFilePath == other.localFilePath
    })

    @Test
    fun `replacing current with an earlier queue entry removes the duplicate and follows the song`() {
        val edit = editOwner.replaceCurrent(queue(listOf(first, second, third), 2), first)

        assertEquals(listOf(second, first), edit?.queue?.playlist)
        assertEquals(1, edit?.queue?.currentIndex)
        assertEquals(0, edit?.existingIndex)
    }

    @Test
    fun `replacing current with a new song keeps queue length and selected slot`() {
        val edit = editOwner.replaceCurrent(queue(listOf(first, second, third), 1), fourth)

        assertEquals(listOf(first, fourth, third), edit?.queue?.playlist)
        assertEquals(1, edit?.queue?.currentIndex)
        assertEquals(-1, edit?.existingIndex)
        assertNull(editOwner.replaceCurrent(queue(listOf(first), -1), fourth))
    }

    @Test
    fun `replacing current with an existing later song or itself never leaves a duplicate`() {
        val original = queue(listOf(first, second, third), 0)
        val later = editOwner.replaceCurrent(original, third)
        val same = editOwner.replaceCurrent(original, first)

        assertEquals(listOf(third, second), later?.queue?.playlist)
        assertEquals(0, later?.queue?.currentIndex)
        assertEquals(listOf(first, second, third), same?.queue?.playlist)
        assertEquals(0, same?.queue?.currentIndex)
    }

    @Test
    fun `moving a row preserves the selected song and rejects no-op or invalid edits`() {
        val original = queue(listOf(first, second, third), 1)

        val moved = editOwner.move(original, 0, 2)
        assertEquals(listOf(second, third, first), moved?.playlist)
        assertEquals(0, moved?.currentIndex)
        assertNull(editOwner.move(original, 1, 1))
        assertNull(editOwner.move(original, 3, 0))
        assertNull(editOwner.move(queue(listOf(first), 0), 0, 0))
        assertEquals(listOf(first, second, third), original.playlist)
    }

    @Test
    fun `removing the current row chooses continuation only while transport remains active`() {
        val original = queue(listOf(first, second, third), 1)
        val edit = editOwner.remove(original, 1)!!

        assertEquals(second, edit.removedSong)
        assertEquals(listOf(first, third), edit.queue.playlist)
        assertEquals(1, edit.queue.currentIndex)
        assertEquals(RemovedQueuePlaybackAction.PLAY_NEXT, editOwner.removalPlaybackAction(edit, true))
        assertEquals(RemovedQueuePlaybackAction.STOP, editOwner.removalPlaybackAction(edit, false))
        assertEquals(listOf(first, second, third), original.playlist)
    }

    @Test
    fun `removing another row keeps playback and removing the last row stops`() {
        val original = queue(listOf(first, second, third), 2)
        val nonCurrent = editOwner.remove(original, 0)!!
        assertEquals(RemovedQueuePlaybackAction.KEEP_PLAYING, editOwner.removalPlaybackAction(nonCurrent, true))
        assertEquals(1, nonCurrent.queue.currentIndex)

        val empty = editOwner.remove(queue(listOf(first), 0), 0)!!
        assertEquals(RemovedQueuePlaybackAction.STOP, editOwner.removalPlaybackAction(empty, true))
        assertEquals(-1, empty.queue.currentIndex)
        assertNull(editOwner.remove(original, 3))
    }

    @Test
    fun `batch removal keeps the selected occurrence when another copy is removed`() {
        val original = queue(listOf(first, second, first, third, fourth), 2)

        val remaining = requireNotNull(editOwner.remove(original, setOf(0, 3)))

        assertEquals(listOf(second, first, fourth), remaining.playlist)
        assertEquals(1, remaining.currentIndex)
        assertEquals(listOf(first, second, first, third, fourth), original.playlist)
        assertEquals(
            RemovedQueuePlaybackAction.KEEP_PLAYING,
            editOwner.removalPlaybackAction(remaining, removedCurrent = false, transportActive = true)
        )
    }

    @Test
    fun `batch removal skips selected successors and continues at the next retained row`() {
        val remaining = requireNotNull(editOwner.remove(
            queue(listOf(first, second, third, fourth), 1), setOf(0, 1, 2)
        ))

        assertEquals(listOf(fourth), remaining.playlist)
        assertEquals(0, remaining.currentIndex)
        assertEquals(
            RemovedQueuePlaybackAction.PLAY_NEXT,
            editOwner.removalPlaybackAction(remaining, removedCurrent = true, transportActive = true)
        )
        assertEquals(
            RemovedQueuePlaybackAction.STOP,
            editOwner.removalPlaybackAction(remaining, removedCurrent = true, transportActive = false)
        )
    }

    @Test
    fun `batch removal falls back to the last retained row when no successor remains`() {
        val remaining = requireNotNull(editOwner.remove(
            queue(listOf(first, second, third, fourth), 2), setOf(0, 2, 3)
        ))

        assertEquals(listOf(second), remaining.playlist)
        assertEquals(0, remaining.currentIndex)
    }

    @Test
    fun `batch removal ignores invalid indices and preserves an unselected queue`() {
        val original = queue(listOf(first, second, third), -1)

        assertNull(editOwner.remove(original, emptySet()))
        assertNull(editOwner.remove(original, setOf(-1, 3, Int.MAX_VALUE)))
        assertNull(editOwner.remove(PlayerQueueSnapshot.EMPTY, setOf(0)))
        val remaining = requireNotNull(editOwner.remove(original, setOf(-1, 1, 3)))
        assertEquals(listOf(first, third), remaining.playlist)
        assertEquals(-1, remaining.currentIndex)
    }

    @Test
    fun `removing hundreds of rows produces an empty queue and stops even without a current row`() {
        val songs = (1L..500L).map { song(it, "Song $it") }

        for (currentIndex in listOf(-1, 0, 250, 499)) {
            val remaining = requireNotNull(editOwner.remove(queue(songs, currentIndex), songs.indices.toSet()))

            assertEquals(emptyList<SongItem>(), remaining.playlist)
            assertEquals(-1, remaining.currentIndex)
            assertEquals(
                RemovedQueuePlaybackAction.STOP,
                editOwner.removalPlaybackAction(remaining, removedCurrent = false, transportActive = true)
            )
        }
    }

    @Test
    fun `reorder retains latest song metadata and follows the current song`() {
        val updatedSecond = second.copy(name = "Updated")
        val original = queue(listOf(first, updatedSecond, third), 1)

        val reordered = editOwner.reorder(
            current = original,
            requestedQueue = listOf(third, first, second),
            requestedIndex = 0,
            currentSong = updatedSecond,
        )

        assertEquals(listOf(third, first, updatedSecond), reordered?.playlist)
        assertEquals(2, reordered?.currentIndex)
        assertNull(editOwner.reorder(original, listOf(first, first, third), 0, updatedSecond))
    }

    @Test
    fun `reorder falls back to stored selection when no current song is supplied`() {
        val reordered = editOwner.reorder(
            current = queue(listOf(first, second), 0),
            requestedQueue = listOf(second, first),
            requestedIndex = -1,
            currentSong = null,
        )

        assertEquals(listOf(second, first), reordered?.playlist)
        assertEquals(1, reordered?.currentIndex)
    }

    @Test
    fun `insert next moves an existing occurrence without changing the selected song`() {
        val original = queue(listOf(first, second, third), 1)
        val edit = editOwner.insertNext(original, first, second)

        assertEquals(listOf(second, first, third), edit?.queue?.playlist)
        assertEquals(0, edit?.queue?.currentIndex)
        assertEquals(0, edit?.existingIndex)
        assertEquals(1, edit?.insertedIndex)
        assertNull(editOwner.insertNext(PlayerQueueSnapshot.EMPTY, first, null))
    }

    @Test
    fun `insert next places a new song after current and falls back for stale current identity`() {
        val original = queue(listOf(first, second, third), 0)
        val inserted = editOwner.insertNext(original, fourth, song(99, "Missing"))

        assertEquals(listOf(first, fourth, second, third), inserted?.queue?.playlist)
        assertEquals(0, inserted?.queue?.currentIndex)
        assertEquals(1, inserted?.insertedIndex)
        assertEquals(-1, inserted?.existingIndex)
    }

    @Test
    fun `insert next relocates a later duplicate to immediately after current`() {
        val original = queue(listOf(first, second, third, fourth), 0)
        val edit = editOwner.insertNext(original, fourth, null)

        assertEquals(listOf(first, fourth, second, third), edit?.queue?.playlist)
        assertEquals(0, edit?.queue?.currentIndex)
        assertEquals(3, edit?.existingIndex)
        assertEquals(1, edit?.insertedIndex)
    }

    @Test
    fun `insert end moves duplicates and new songs to the tail`() {
        val original = queue(listOf(first, second, third), 1)
        val existing = editOwner.insertEnd(original, first, second)
        val added = editOwner.insertEnd(original, fourth, second)

        assertEquals(listOf(second, third, first), existing?.queue?.playlist)
        assertEquals(0, existing?.queue?.currentIndex)
        assertEquals(listOf(first, second, third, fourth), added?.queue?.playlist)
        assertEquals(1, added?.queue?.currentIndex)
        assertNull(editOwner.insertEnd(PlayerQueueSnapshot.EMPTY, first, null))
    }

    @Test
    fun `queueing one song while a repeated song plays its second copy goes on from that copy`() {
        val playing = queue(listOf(first, second, first, third), 2)

        val next = editOwner.insertNext(playing, fourth, first)
        assertEquals(listOf(first, second, first, fourth, third), next?.queue?.playlist)
        assertEquals("second would play again after a jump to the first copy", 2, next?.queue?.currentIndex)

        val end = editOwner.insertEnd(playing, fourth, first)
        assertEquals(listOf(first, second, first, third, fourth), end?.queue?.playlist)
        assertEquals(2, end?.queue?.currentIndex)
    }

    @Test
    fun `queueing a song that is already in the queue keeps the playing copy of a repeated song`() {
        val playing = queue(listOf(second, first, first, third), 2)

        val next = editOwner.insertNext(playing, second, first)
        assertEquals(listOf(first, first, second, third), next?.queue?.playlist)
        assertEquals("the row before the playing one moved away", 1, next?.queue?.currentIndex)

        val end = editOwner.insertEnd(playing, third, first)
        assertEquals(playing.playlist, end?.queue?.playlist)
        assertEquals(2, end?.queue?.currentIndex)
    }

    @Test
    fun `queueing the playing song again takes a copy that is not playing when there is one before it`() {
        val playing = queue(listOf(first, second, first, third), 2)

        val next = editOwner.insertNext(playing, first, first)
        assertEquals(listOf(second, first, first, third), next?.queue?.playlist)
        assertEquals(1, next?.queue?.currentIndex)

        val alone = editOwner.insertEnd(queue(listOf(first, second), 0), first, first)
        assertEquals(listOf(second, first), alone?.queue?.playlist)
        assertEquals("the playing song itself moved", 1, alone?.queue?.currentIndex)
    }

    @Test
    fun `queueing the playing song again leaves the playing copy when the other copy comes later`() {
        val playing = queue(listOf(first, second, first, third), 0)

        val end = editOwner.insertEnd(playing, first, first)
        assertEquals(listOf(first, second, third, first), end?.queue?.playlist)
        assertEquals("second and third would be skipped", 0, end?.queue?.currentIndex)

        val next = editOwner.insertNext(playing, first, first)
        assertEquals(listOf(first, first, second, third), next?.queue?.playlist)
        assertEquals(0, next?.queue?.currentIndex)
    }

    @Test
    fun `the copy on the chosen row is the one that moves`() {
        val playing = queue(listOf(first, second, first, third, first), 0)

        val end = editOwner.insert(playing, first, first, QueueInsertPlacement.END, row = 2)
        assertEquals(listOf(first, second, third, first, first), end?.queue?.playlist)
        assertEquals(0, end?.queue?.currentIndex)
        assertEquals(2, end?.existingIndex)

        val next = editOwner.insert(playing, first, first, QueueInsertPlacement.NEXT, row = 4)
        assertEquals(listOf(first, first, second, first, third), next?.queue?.playlist)
        assertEquals(4, next?.existingIndex)

        val changed = editOwner.insert(playing, first, first, QueueInsertPlacement.END, row = 1)
        assertEquals("the row has another song by now", 2, changed?.existingIndex)
    }

    @Test
    fun `the row stays on its song when nothing tells which song is playing`() {
        val moved = editOwner.insertNext(queue(listOf(first, second, third), 1), first, null)

        assertEquals(listOf(second, first, third), moved?.queue?.playlist)
        assertEquals(0, moved?.queue?.currentIndex)
    }

    @Test
    fun `the playing row is the selected one before any other copy of the song`() {
        val songs = listOf(first, second, first)
        fun row(song: SongItem, selected: Int) = songs.playingRow(song, selected, TestQueueSongIdentity::sameIdentity)

        assertEquals(2, row(first, 2))
        assertEquals("the selected row has another song", 0, row(first, 1))
        assertEquals("nothing is selected", 0, row(first, -1))
        assertEquals("the selection is past the end", 1, row(second, 8))
        assertEquals("the song is not in the queue", -1, row(third, 1))
    }

    @Test
    fun `insert placement routes to the requested queue position`() {
        val original = queue(listOf(first, second), 0)

        assertEquals(
            listOf(first, third, second),
            editOwner.insert(original, third, first, QueueInsertPlacement.NEXT)?.queue?.playlist,
        )
        assertEquals(
            listOf(first, second, third),
            editOwner.insert(original, third, first, QueueInsertPlacement.END)?.queue?.playlist,
        )
    }

    @Test
    fun `remote queue selection clamps out of range and accepts an empty queue`() {
        assertEquals(0, editOwner.remote(listOf(first, second), -8).currentIndex)
        assertEquals(1, editOwner.remote(listOf(first, second), 8).currentIndex)
        assertEquals(-1, editOwner.remote(emptyList(), 8).currentIndex)
    }

    @Test
    fun `index remapping rejects stale indices without selecting another song`() {
        assertEquals(-1, resolveQueueCurrentIndexAfterMove(2, 0, 1, 0))
        assertEquals(-1, resolveQueueCurrentIndexAfterMove(3, 0, 1, 3))
        assertEquals(1, resolveQueueCurrentIndexAfterMove(1, -1, 2, 3))
        assertEquals(1, resolveQueueCurrentIndexAfterMove(1, 0, 3, 3))
        assertEquals(-1, resolveQueueCurrentIndexAfterRemoval(3, 0, 3))
        assertEquals(1, resolveQueueCurrentIndexAfterRemoval(1, 3, 3))
        assertEquals(-1, resolveQueueCurrentIndexAfterRemoval(0, 0, 1))
    }

    @Test
    fun `moving an unrelated row outside the current interval keeps the same selection`() {
        assertEquals(2, resolveQueueCurrentIndexAfterMove(2, 0, 1, 3))
        assertEquals(2, resolveQueueCurrentIndexAfterMove(2, 1, 0, 3))
        assertEquals(0, resolveQueueCurrentIndexAfterMove(0, 2, 1, 3))
        assertEquals(0, resolveQueueCurrentIndexAfterMove(1, 0, 2, 3))
        assertEquals(2, resolveQueueCurrentIndexAfterMove(1, 2, 0, 3))
    }

    @Test
    fun `reorder index keeps submitted selection when the current song is unavailable`() {
        val songs = listOf(first, second, third)

        assertEquals(-1, resolveQueueCurrentIndexAfterReorder(emptyList(), null, 0, 0, identity = TestQueueSongIdentity))
        assertEquals(1, resolveQueueCurrentIndexAfterReorder(songs, null, 1, 0, identity = TestQueueSongIdentity))
        assertEquals(2, resolveQueueCurrentIndexAfterReorder(songs, song(99, "Missing"), -1, 8, identity = TestQueueSongIdentity))
        assertEquals(0, resolveQueueCurrentIndexAfterReorder(songs, first, 0, 2, identity = TestQueueSongIdentity))
        assertEquals(2, resolveQueueCurrentIndexAfterReorder(songs, third, 0, 0, identity = TestQueueSongIdentity))
        assertEquals(1, resolveQueueCurrentIndexAfterReorder(songs, second, -1, 0, identity = TestQueueSongIdentity))
    }

    @Test
    fun `rearranging swaps the whole queue without touching the song that is playing`() {
        val original = queue(listOf(first, second, third), 1)
        val asked = original.playlist

        val shuffled = editOwner.rearrange(original, asked, listOf(third, fourth, second.copy(name = "Old name")), second)
        assertEquals(listOf(third, fourth, second), shuffled?.playlist)
        assertEquals(2, shuffled?.currentIndex)

        val dropped = editOwner.rearrange(original, asked, listOf(third), null)
        assertEquals("the playing song stays, in front", listOf(second, third), dropped?.playlist)
        assertEquals(0, dropped?.currentIndex)
    }

    @Test
    fun `songs put after a queue that ends with a repeated song play next instead of the second song`() {
        val original = queue(listOf(first, second, first), 2)
        val more = listOf(third, fourth)

        val longer = editOwner.rearrange(original, original.playlist, original.playlist + more, first)

        assertEquals(original.playlist + more, longer?.playlist)
        assertEquals("the queue goes on with third, not with second again", 2, longer?.currentIndex)
    }

    @Test
    fun `each copy of a repeated song keeps its own details when songs are put after the queue`() {
        val live = first.copy(name = "First, live cover")
        val original = queue(listOf(first, second, live), 2)

        val longer = editOwner.rearrange(original, original.playlist, listOf(first, second, first, first, third), live)

        assertEquals(listOf(first, second, live, live, third), longer?.playlist)
        assertEquals(2, longer?.currentIndex)
    }

    @Test
    fun `a new order starts from the first copy of the playing song`() {
        val original = queue(listOf(first, second, first, third), 2)

        val front = editOwner.rearrange(original, original.playlist, listOf(first, third, second, first), first)
        assertEquals("nothing after it is left out", 0, front?.currentIndex)

        val shorter = editOwner.rearrange(original, original.playlist, listOf(second, first), first)
        assertEquals(1, shorter?.currentIndex)
    }

    @Test
    fun `an answer that comes after the queue changed is dropped`() {
        val original = queue(listOf(first, second, third), 1)

        assertNull(editOwner.rearrange(original, listOf(first, second), listOf(second, first), second))
        assertNull(editOwner.rearrange(original, original.playlist, emptyList(), second))
        assertNull(editOwner.rearrange(queue(listOf(first), -1), listOf(first), listOf(first), null))
    }

    @Test
    fun `rearranging keeps the online and the downloaded copy of a song apart`() {
        val original = queue(listOf(online, second, file), 2)

        val swapped = copyOwner.rearrange(original, original.playlist, listOf(second, file, online), file)
        assertEquals(listOf(second, file, online), swapped?.playlist)
        assertEquals("the download plays, not the online copy", 1, swapped?.currentIndex)

        val onlineFirst = copyOwner.rearrange(original, original.playlist, listOf(online, file, second), file)
        assertEquals(listOf(online, file, second), onlineFirst?.playlist)
        assertEquals("the first copy is not the one that plays", 1, onlineFirst?.currentIndex)

        val sameRow = copyOwner.rearrange(original, original.playlist, listOf(file, second, online), file)
        assertEquals("the other copy took the playing row", 0, sameRow?.currentIndex)
    }

    @Test
    fun `an order without the playing copy puts it in front even when the other copy stays`() {
        val original = queue(listOf(online, second, file), 2)

        val dropped = copyOwner.rearrange(original, original.playlist, listOf(second, online), file)

        assertEquals(listOf(file, second, online), dropped?.playlist)
        assertEquals(0, dropped?.currentIndex)
    }

    @Test
    fun `a copy the queue does not have yet is not replaced with the one it has`() {
        val original = queue(listOf(online, second), 0)

        val both = copyOwner.rearrange(original, original.playlist, listOf(online, second, file, file), online)

        assertEquals(listOf(online, second, file, file), both?.playlist)
        assertEquals(0, both?.currentIndex)
    }

    @Test
    fun `a copy that changed while the order was made is still the one from its row`() {
        val original = queue(listOf(file.copy(name = "New name"), second, online), 0)
        val asked = listOf(online.copy(localFilePath = "/old/1.flac"), second, online)

        val moved = copyOwner.rearrange(original, asked, listOf(asked[2], asked[0], second), original.playlist[0])

        assertEquals(listOf(online, original.playlist[0], second), moved?.playlist)
        assertEquals(1, moved?.currentIndex)
    }

    @Test
    fun `queueing one copy of a song leaves the other copy where it is`() {
        val original = queue(listOf(online, second, file, third), 1)

        val end = copyOwner.insertEnd(original, file, second)
        assertEquals(listOf(online, second, third, file), end?.queue?.playlist)
        assertEquals(1, end?.queue?.currentIndex)
        assertEquals(2, end?.existingIndex)

        val next = copyOwner.insertNext(queue(listOf(file, second, third, online), 1), online, second)
        assertEquals(listOf(file, second, online, third), next?.queue?.playlist)
        assertEquals(1, next?.queue?.currentIndex)

        val unknown = copyOwner.insertEnd(original, online.copy(localFilePath = "/other/1.flac"), second)
        assertEquals("a copy the queue does not have still takes the place of the first one", 0, unknown?.existingIndex)
    }

    @Test
    fun `queueing many songs moves the same copies as queueing them one by one`() {
        val original = queue(listOf(online, second, file, third), 1)
        val chosen = listOf(third, file)

        val together = copyOwner.insertAll(original, chosen, second, QueueInsertPlacement.END)

        assertEquals(listOf(online, second, third, file), together?.queue?.playlist)
        assertEquals(1, together?.queue?.currentIndex)
        assertEquals(2, together?.existingIndex)
        val oneByOne = chosen.fold(original) { queue, song -> checkNotNull(copyOwner.insertEnd(queue, song, second)).queue }
        assertEquals(oneByOne.playlist, together?.queue?.playlist)
    }

    @Test
    fun `adding many songs next keeps their order and moves the ones already queued`() {
        val fifth = song(5, "Fifth")
        val fresh = first.copy(name = "First from another page")

        val edit = editOwner.insertAll(
            queue(listOf(first, second, third, fourth), 1), listOf(fifth, fourth, fresh), second, QueueInsertPlacement.NEXT
        )

        assertEquals(listOf(second, fifth, fourth, fresh, third), edit?.queue?.playlist)
        assertEquals("the song before the playing one moved away", 0, edit?.queue?.currentIndex)
        assertEquals(0, edit?.existingIndex)
        assertEquals(1, edit?.insertedIndex)
    }

    @Test
    fun `adding many songs to the end never moves the song that is playing`() {
        val edit = editOwner.insertAll(
            queue(listOf(first, second, third), 0), listOf(first, second, fourth), first, QueueInsertPlacement.END
        )

        assertEquals("third would be skipped if first went to the end", listOf(first, third, second, fourth), edit?.queue?.playlist)
        assertEquals(0, edit?.queue?.currentIndex)
        assertEquals(1, edit?.existingIndex)
        assertEquals(2, edit?.insertedIndex)
    }

    @Test
    fun `a song given twice is added once and only its first copy in the queue moves`() {
        val edit = editOwner.insertAll(
            queue(listOf(second, first, second, first, third), 3), listOf(second, second, fourth), first, QueueInsertPlacement.NEXT
        )

        assertEquals(listOf(first, second, first, second, fourth, third), edit?.queue?.playlist)
        assertEquals("the second copy of the playing song is the one that plays", 2, edit?.queue?.currentIndex)
    }

    @Test
    fun `many songs end up where adding them one by one puts them`() {
        val original = queue(listOf(first, second, second, third, second), 0)
        val chosen = listOf(third, second, fourth)
        fun oneByOne(songs: List<SongItem>, placement: QueueInsertPlacement) =
            songs.fold(original) { queue, song -> checkNotNull(editOwner.insert(queue, song, first, placement)).queue }.playlist
        fun together(placement: QueueInsertPlacement) = editOwner.insertAll(original, chosen, first, placement)?.queue?.playlist

        assertEquals(oneByOne(chosen, QueueInsertPlacement.END), together(QueueInsertPlacement.END))
        assertEquals(oneByOne(chosen.asReversed(), QueueInsertPlacement.NEXT), together(QueueInsertPlacement.NEXT))
    }

    @Test
    fun `adding many songs changes nothing when there is nothing to add`() {
        val original = queue(listOf(first, second), 0)

        assertNull(editOwner.insertAll(original, emptyList(), first, QueueInsertPlacement.END))
        assertNull(editOwner.insertAll(original, listOf(first), first, QueueInsertPlacement.NEXT))
        assertNull(editOwner.insertAll(PlayerQueueSnapshot.EMPTY, listOf(first), null, QueueInsertPlacement.END))
    }

    @Test
    fun `adding many songs finds the playing song when the selected row is not it`() {
        val original = queue(listOf(first, second, third), 0)

        val moved = editOwner.insertAll(original, listOf(fourth), third, QueueInsertPlacement.NEXT)
        assertEquals(listOf(first, second, third, fourth), moved?.queue?.playlist)
        assertEquals(2, moved?.queue?.currentIndex)

        val unknown = editOwner.insertAll(original, listOf(fourth), song(9, "Elsewhere"), QueueInsertPlacement.NEXT)
        assertEquals(listOf(first, fourth, second, third), unknown?.queue?.playlist)
        assertEquals(0, unknown?.queue?.currentIndex)

        val idle = editOwner.insertAll(queue(listOf(first, second), -1), listOf(fourth), null, QueueInsertPlacement.NEXT)
        assertEquals(listOf(fourth, first, second), idle?.queue?.playlist)
        assertEquals(0, idle?.queue?.currentIndex)
    }

    @Test
    fun `a limited queue takes the songs it already has and as many new ones as fit`() {
        val full = queue(listOf(first, second, third), 0)
        val offered = listOf(fourth, second.copy(name = "Second again"), song(5, "Fifth"), song(6, "Sixth"))

        assertEquals(offered.take(2), editOwner.fitting(full, offered, limit = 4))
        assertEquals(offered.subList(1, 2), editOwner.fitting(full, offered, limit = 2))
        assertEquals(offered, editOwner.fitting(full, offered, limit = 10))
        val twice = listOf(fourth, fourth, song(5, "Fifth"))
        assertEquals("a repeated song takes one place", twice, editOwner.fitting(full, twice, limit = 5))

        val copies = queue(listOf(first, second, second), 0)
        val wanted = listOf(second, third, fourth)
        val fitting = editOwner.fitting(copies, wanted, limit = 4)
        assertEquals(listOf(second, third), fitting)
        assertEquals("the queue is full, not over it", 4, editOwner.insertAll(copies, fitting, first, QueueInsertPlacement.END)?.queue?.playlist?.size)
    }

    @Test
    fun `starting a queue with chosen songs keeps the first copy of each`() {
        val again = first.copy(name = "First from another page")

        assertEquals(listOf(second, first, third), editOwner.withoutRepeats(listOf(second, first, second, again, third)))
        assertEquals(emptyList<SongItem>(), editOwner.withoutRepeats(emptyList()))
    }

    private fun queue(songs: List<SongItem>, index: Int): PlayerQueueSnapshot =
        PlayerQueueSnapshot.from(songs, index)

    private fun song(id: Long, name: String): SongItem = SongItem(
        id = id,
        name = name,
        artist = "Artist",
        album = "Album",
        albumId = id,
        durationMs = 180_000L,
        coverUrl = null,
    )
}
