package moe.ouom.neriplayer.core.player.queue.state
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.core.player.queue.TestQueueSongIdentity
import moe.ouom.neriplayer.core.player.queue.identity.QueueSongIdentity
import moe.ouom.neriplayer.data.model.playback.queue.PlayerQueueSnapshot
import moe.ouom.neriplayer.core.player.queue.policy.reorderQueueSongsPreservingLatestMetadata
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerQueueStateStoreTest {
    @Test
    fun `known duration at the end of a local queue costs one comparison per callback`() {
        var comparisons = 0
        val store = PlayerQueueStateStore(object : QueueSongIdentity by TestQueueSongIdentity {
            override fun sameIdentity(song: SongItem, other: SongItem?): Boolean {
                comparisons++
                return song.localFilePath == other?.localFilePath
            }
        })
        val songs = List(10_000) { song(it.toLong(), "Track").copy(localFilePath = "/music/$it.flac") }
        val before = store.publish(songs, songs.lastIndex)
        repeat(3) {
            assertFalse(store.fillDuration(songs.last().copy(durationMs = 0L), 200_000L))
        }
        assertEquals(3, comparisons)
        assertSame(before, store.snapshot())
    }

    @Test
    fun `unknown durations go to the playing copy and late callbacks to the first match`() {
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        val first = song(1, "First")
        val unknown = first.copy(durationMs = 0L)
        val other = song(2, "Other").copy(durationMs = -1L)
        store.publish(listOf(unknown, other, unknown), 2)
        assertTrue(store.fillDuration(first, 100L))
        store.select(0)
        assertTrue(store.fillDuration(other, 200L))
        assertEquals(listOf(0L, 200L, 100L), store.snapshot().playlist.map { it.durationMs })
        store.select(-1)
        assertTrue(store.fillDuration(first, 300L))
        assertEquals(listOf(300L, 200L, 100L), store.snapshot().playlist.map { it.durationMs })
        assertFalse(store.fillDuration(first, 400L))
        assertFalse(store.fillDuration(song(3, "Gone"), 400L))
    }

    @Test
    fun `an edit goes to its own copy, then to the playing one, then to the first`() {
        val store = PlayerQueueStateStore(object : QueueSongIdentity by TestQueueSongIdentity {
            override fun samePlaybackSource(song: SongItem, other: SongItem): Boolean = song.localFilePath == other.localFilePath
        })
        val online = song(1, "Online")
        val file = online.copy(localFilePath = "/music/1.flac")
        val anotherFile = online.copy(localFilePath = "/music/1 (2).flac")
        store.publish(listOf(online, file, online, song(2, "Other")), 1)

        fun editedAt(song: SongItem): Int {
            val before = store.snapshot()
            val edited = checkNotNull(store.updateSongMatching(song) { it.copy(name = "Edited") })
            val index = store.snapshot().playlist.indexOfFirst { it.name == "Edited" }
            assertEquals("only one copy changes", before.playlist, store.snapshot().playlist.toMutableList().also { it[index] = before.playlist[index] })
            assertSame(edited, store.songMatching(edited))
            store.publish(before.playlist, before.currentIndex)
            return index
        }

        assertEquals("the download plays", listOf(1, 0, 1), listOf(file, online, anotherFile).map(::editedAt))
        store.select(2)
        assertEquals("the second online row plays", listOf(1, 2, 2), listOf(file, online, anotherFile).map(::editedAt))
        store.select(3)
        assertEquals("another song plays", listOf(1, 0, 0), listOf(file, online, anotherFile).map(::editedAt))
        assertEquals(null, store.songMatching(song(3, "Gone")))

        fun reached(playing: SongItem?) = listOf(online, file, anotherFile).map { store.editReaches(playing, it) }
        assertEquals("only its own edits, and those of a copy that is not queued", listOf(true, false, true), reached(online))
        assertEquals(listOf(false, true, true), reached(file))
        assertEquals("another song or none", List(6) { false }, reached(song(2, "Other")) + reached(null))
    }

    @Test
    fun `the order before shuffle comes back after both copies of a song were edited`() {
        val store = PlayerQueueStateStore(object : QueueSongIdentity by TestQueueSongIdentity {
            override fun samePlaybackSource(song: SongItem, other: SongItem): Boolean = song.localFilePath == other.localFilePath
        })
        val online = song(1, "Online")
        val file = online.copy(localFilePath = "/music/1.flac")
        store.publish(listOf(online, song(2, "Other"), file), 2)
        store.setLocalShuffle(true, file) { it.reverse() }
        for (copy in listOf(online, file)) store.updateSongMatching(copy) { it.copy(name = "Edited") }

        store.setLocalShuffle(false, store.snapshot().playlist[store.snapshot().currentIndex])
        assertEquals(listOf(null, null, "/music/1.flac"), store.snapshot().playlist.map { it.localFilePath })
        assertEquals(listOf("Edited", "Other", "Edited"), store.snapshot().playlist.map { it.name })
        assertEquals("the download goes on playing", 2, store.snapshot().currentIndex)
    }

    @Test
    fun `song projection updates active and shuffle restore atomically without changing selection or order`() {
        val first = song(1, "First")
        val second = song(2, "Second")
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        store.restoreSession(PlayerQueueSnapshot.from(listOf(second, first), 1), true,
            PlayerQueueSnapshot.from(listOf(first, second), 0))
        assertTrue(store.projectSongs { songs -> songs.map { it.copy(matchedLyric = "remote", lyricSyncRevision = 20) } })
        val after = store.sessionSnapshot()
        val restored = checkNotNull(after.shuffleRestore)
        assertEquals(listOf(2L, 1L), after.queue.playlist.map { it.id })
        assertEquals(listOf(1L, 2L), restored.playlist.map { it.id })
        assertEquals(1, after.queue.currentIndex)
        assertEquals(0, restored.currentIndex)
        assertTrue(after.shuffleEnabled)
        assertEquals("remote", after.queue.playlist[1].matchedLyric)
        assertEquals("remote", restored.playlist[0].matchedLyric)
        assertFalse(store.projectSongs { it })
        assertSame(after, store.sessionSnapshot())
    }

    @Test
    fun `failed shuffle projection publishes neither half of the queue state`() {
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        store.restoreSession(PlayerQueueSnapshot.from(listOf(song(1, "First")), 0), true,
            PlayerQueueSnapshot.from(listOf(song(2, "Second")), 0))
        val before = store.sessionSnapshot()
        val failure = runCatching {
            store.projectSongs { songs ->
                check(songs.single().id == 1L) { "restore projection failed" }
                songs.map { it.copy(matchedLyric = "remote") }
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertSame(before, store.sessionSnapshot())
    }

    @Test
    fun `late metadata update follows song identity and keeps the latest selection`() {
        val first = song(1L, "First")
        val second = song(2L, "Second")
        val third = song(3L, "Third")
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        store.publish(listOf(first, second, third), currentIndex = 0)

        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val pendingUpdate = executor.submit<SongItem?> {
                started.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                store.updateSongMatching(first) { it.copy(name = "Edited") }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))

            store.publish(listOf(third, second, first), currentIndex = 0)
            store.select(1)
            resume.countDown()
            assertEquals("Edited", pendingUpdate.get(5, TimeUnit.SECONDS)?.name)

            val snapshot = store.snapshot()
            assertEquals(listOf(3L, 2L, 1L), snapshot.playlist.map { it.id })
            assertEquals("Edited", snapshot.playlist[2].name)
            assertEquals(1, snapshot.currentIndex)
            assertEquals(second.id, snapshot.playlist[snapshot.currentIndex].id)
            assertEquals(snapshot.playlist, store.playlistFlow.value)
        } finally {
            resume.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `late metadata update cannot resurrect a removed song`() {
        val first = song(1L, "First")
        val second = song(2L, "Second")
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        store.publish(listOf(first, second), currentIndex = 0)
        store.publish(listOf(second), currentIndex = 0)

        assertEquals(null, store.updateSongMatching(first) { it.copy(name = "Edited") })
        assertEquals(listOf(2L), store.snapshot().playlist.map { it.id })
        assertEquals(0, store.snapshot().currentIndex)
    }

    @Test
    fun `a stale reorder request preserves metadata written before the transaction`() {
        val first = song(1L, "First")
        val second = song(2L, "Second")
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        store.publish(listOf(first, second), currentIndex = 0)
        val requestedOrder = store.snapshot().playlist.reversed()

        store.updateSongMatching(first) { it.copy(name = "Edited") }
        val reordered = checkNotNull(store.update { snapshot ->
            val latestSongs = reorderQueueSongsPreservingLatestMetadata(
                currentQueue = snapshot.playlist,
                requestedQueue = requestedOrder, identity = TestQueueSongIdentity) ?: return@update null
            PlayerQueueSnapshot.from(latestSongs, currentIndex = 1)
        })

        assertEquals(listOf("Second", "Edited"), reordered.playlist.map { it.name })
        assertEquals(1L, reordered.playlist[reordered.currentIndex].id)
        assertEquals(reordered.playlist, store.playlistFlow.value)
    }

    private fun song(id: Long, name: String): SongItem = SongItem(
        id = id,
        name = name,
        artist = "Artist",
        album = "Album",
        albumId = id,
        durationMs = 180_000L,
        coverUrl = null
    )

    private fun PlayerQueueStateStore.fillDuration(song: SongItem, durationMs: Long): Boolean =
        updateSongMatching(song) { if (it.durationMs <= 0L) it.copy(durationMs = durationMs) else null } != null
}
