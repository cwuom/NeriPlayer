package moe.ouom.neriplayer.core.player.lan.queue

import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lan.LanQueueEdit
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanPlayerQueueBindingTest {
    private val binding = LanPlayerQueueBinding
    private val sent = mutableListOf<LanQueueEdit>()
    private val first = song(1)
    private val duplicate = song(1).copy(customName = "second occurrence")
    private val third = song(3)

    @After fun cleanup() = LanPlaybackBinding.clear()

    @Test fun removingADuplicateAddressesOnlyTheSelectedOccurrence() {
        val queue = prepare()
        assertTrue(binding.remove(setOf(1)))
        assertEquals(listOf("b"), sent.single().ids)
        assertEquals(7L, sent.single().baseRevision)
        assertSame(queue, binding.state)
        assertEquals(1, binding.currentIndex())
    }

    @Test fun aMoveUsesAnAbsoluteEndIntentWithoutChangingTheConfirmedOrder() {
        val queue = prepare()
        assertTrue(binding.move(0, 2))
        assertEquals(LanQueueEdit("MOVE", 7, "a", placement = "end"), sent.single().copy(requestId = null))
        assertSame(queue, binding.state)
        assertEquals(0, binding.currentIndex())
    }

    @Test fun reorderingKeepsTheCurrentDuplicateOccurrenceAtItsSubmittedIndex() {
        prepare()
        assertTrue(binding.reorder(listOf(duplicate, third, first), 0, PlaybackCommandSource.LOCAL))
        assertEquals("MOVE", sent.single().type)
        assertEquals("a", sent.single().targetId)
        assertEquals("end", sent.single().placement)
        assertEquals(0, binding.currentIndex())
    }

    @Test fun selectingAnExistingQueueRowUsesItsIdRatherThanTheFirstMatchingSong() {
        prepare()
        assertTrue(binding.playlist(listOf(first, duplicate, third), 1, PlaybackCommandSource.LOCAL, true))
        assertEquals("SELECT", sent.single().type)
        assertEquals("b", sent.single().targetId)
        assertTrue(sent.single().tracks.isEmpty())
    }

    @Test fun aMemberCanReplaceTheWholeQueueFromAnotherPlaylist() {
        prepare()
        assertTrue(binding.playlist(listOf(song(8), song(9)), 1, PlaybackCommandSource.LOCAL, false))
        assertEquals("REPLACE", sent.single().type)
        assertEquals(listOf("netease:8", "netease:9"), sent.single().tracks.map { it.stableKey })
        assertEquals(1, sent.single().currentIndex)
        assertEquals("b", binding.state?.currentId)
    }

    @Test fun remoteSynchronizationDoesNotSendASecondRoomCommand() {
        prepare()
        assertFalse(binding.playlist(listOf(first), 0, PlaybackCommandSource.REMOTE_SYNC, false))
        assertFalse(binding.replaceCurrent(third, PlaybackCommandSource.REMOTE_SYNC))
        assertFalse(binding.shuffle(true, PlaybackCommandSource.REMOTE_SYNC))
        assertTrue(sent.isEmpty())
    }

    @Test fun navigationAndModesAreRequestsForTheHostToResolve() {
        prepare()
        binding.step(1, false, PlaybackCommandSource.LOCAL)
        binding.step(-1, false, PlaybackCommandSource.LOCAL)
        binding.step(1, true, PlaybackCommandSource.LOCAL)
        binding.shuffle(true, PlaybackCommandSource.LOCAL)
        assertEquals(listOf("next", "previous", "next_force"), sent.take(3).map { it.placement })
        assertEquals(true, sent.last().shuffleEnabled)
        assertFalse(binding.state!!.shuffleEnabled)
    }

    @Test fun shuffleAndRepeatCanBeChangedTogether() {
        prepare()
        assertTrue(binding.modes(0, false, PlaybackCommandSource.LOCAL))
        assertEquals(LanQueueEdit("MODE", 7, repeatMode = 0, shuffleEnabled = false), sent.single())
        assertFalse(binding.modes(0, false, PlaybackCommandSource.REMOTE_SYNC))
        assertEquals(1, sent.size)
    }

    @Test fun acceptedSnapshotsRetainHostSourceObjectsAndEveryDuplicateRow() {
        prepare()
        binding.remember(listOf(first, third))
        val next = binding.state!!.copy(revision = 8, entries = binding.state!!.entries.reversed())
        val songs = binding.accept(next, true) { error("known entries must retain their source objects") }
        assertEquals(3, songs.size)
        assertSame(third, songs[0])
        assertSame(duplicate, songs[1])
        assertSame(first, songs[2])
        assertEquals(1, binding.currentIndex())
    }

    @Test fun initialHostSnapshotPreservesEachDuplicateRowsOriginalMetadata() {
        val originals = listOf(first, duplicate, third)
        binding.remember(originals)
        val queue = LanQueueState(1, originals.mapIndexed { index, song ->
            LanQueueEntry("$index", requireNotNull(LanPlaybackBinding.track(song)))
        }, "1")
        val displayed = binding.accept(queue, true) { error("initial host sources are available") }
        assertSame(first, displayed[0])
        assertSame(duplicate, displayed[1])
        assertSame(third, displayed[2])
    }

    @Test fun publishingTheCurrentDuplicateUsesThatOccurrencesSourceMetadata() {
        val originals = listOf(first, duplicate)
        binding.remember(originals)
        val queue = LanQueueState(1, originals.mapIndexed { index, song ->
            LanQueueEntry("$index", requireNotNull(LanPlaybackBinding.track(song)))
        }, "0")
        binding.accept(queue, true) { error("initial host sources are available") }
        val track = requireNotNull(LanPlaybackBinding.track(first))
        assertSame(first, binding.source(track))
        binding.accept(queue.copy(revision = 2, currentId = "1"), true) {
            error("existing occurrences retain their source")
        }
        assertSame(duplicate, binding.source(track))
        binding.accept(queue.copy(revision = 3, currentId = "1", entries = queue.entries.reversed()), true) {
            error("moving an occurrence retains its source")
        }
        assertSame(duplicate, binding.source(track))
    }

    @Test fun aDownloadedCoverDoesNotEraseThePublicCoverWhenTheTemporaryFileIsCleared() {
        val publicCover = "https://p1.music.126.net/album.jpg?param=300y300"
        val song = first.copy(coverUrl = publicCover)
        val downloaded = binding.withSharedCover(song, "/cache/lan-cover.png")
        assertEquals(publicCover, downloaded.coverUrl)
        assertEquals("/cache/lan-cover.png", downloaded.customCoverUrl)
        val cleared = binding.withSharedCover(downloaded, null)
        assertEquals(publicCover, cleared.coverUrl)
        assertNull(cleared.customCoverUrl)
    }

    @Test fun queueEditsRetainFreshCoverAndLyricsMetadataFromTheDisplayedRows() {
        val queue = prepare()
        val fresh = duplicate.copy(customCoverUrl = "/cache/lan-cover.png", userLyricOffsetMs = 25)
        binding.refreshVisibleSongs(listOf(first, fresh, third))
        val next = binding.accept(queue.copy(revision = 8, entries = queue.entries.reversed()), false) {
            error("existing rows must keep their latest metadata")
        }
        assertSame(fresh, next[1])
        assertEquals("/cache/lan-cover.png", next[1].customCoverUrl)
        assertEquals(25L, next[1].userLyricOffsetMs)
    }

    /** 每换算一首都要认来源、拼封面地址，队列最多两千首，点一下就换算全部会卡住 */
    @Test fun choosingARowReadsTheWholeQueueOnlyWhenOneOfSeveralCopiesMoves() {
        prepare()
        val fresh = first.copy(userLyricOffsetMs = 25)
        var read = 0
        val shown = object : AbstractList<SongItem>() {
            override val size = 3
            override fun get(index: Int): SongItem = listOf(fresh, duplicate, third)[index].also { read++ }
        }
        var projected = emptyList<SongItem>()
        binding.onProjectionChanged = { songs, _ -> projected = songs }

        assertFalse("the host decides where a song goes that is there once", binding.moveCopy(2, third, QueueInsertPlacement.NEXT, shown))
        assertTrue("the playing copy plays next already", binding.moveCopy(1, duplicate, QueueInsertPlacement.NEXT, shown))
        assertEquals(0, read)
        assertTrue(sent.isEmpty())

        assertTrue(binding.moveCopy(0, fresh, QueueInsertPlacement.END, shown))
        assertEquals(LanQueueEdit("MOVE", 7, "a", placement = "end"), sent.single().copy(requestId = null))
        assertSame("what was changed on this phone stays on the moved song", fresh, projected.last())
    }

    private fun prepare(): LanQueueState {
        LanPlaybackBinding.command = { _, _, _ -> fail("queue edits must use the queue channel") }
        binding.onCommand = { sent += it }
        val originals = listOf(first, duplicate, third)
        val queue = LanQueueState(7, originals.mapIndexed { index, song ->
            LanQueueEntry(('a' + index).toString(), requireNotNull(LanPlaybackBinding.track(song)))
        }, "b")
        var index = 0
        binding.accept(queue, false) { originals[index++] }
        return queue
    }

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 0, 120_000, null,
        channelId = "netease", audioId = "$id")
}
