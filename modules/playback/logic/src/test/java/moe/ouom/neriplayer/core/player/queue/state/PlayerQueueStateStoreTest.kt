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
    fun `a length found while one copy plays is known for every copy of the song`() {
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        val first = song(1, "First")
        val unknown = first.copy(durationMs = 0L)
        val other = song(2, "Other").copy(durationMs = -1L)
        store.publish(listOf(unknown, other, unknown.copy(name = "Later")), 2)

        assertTrue(store.fillDuration(first, 100L))
        assertEquals(listOf(100L, -1L, 100L), store.snapshot().playlist.map { it.durationMs })
        assertEquals("each copy keeps the rest of its details", listOf("First", "Other", "Later"), store.snapshot().playlist.map { it.name })
        assertEquals(2, store.snapshot().currentIndex)

        store.select(0)
        assertTrue("a late callback", store.fillDuration(other, 200L))
        assertEquals(listOf(100L, 200L, 100L), store.snapshot().playlist.map { it.durationMs })
        store.select(-1)
        assertFalse(store.fillDuration(first, 300L))
        assertFalse(store.fillDuration(song(3, "Gone"), 400L))
    }

    @Test
    fun `an edit reaches every copy and the order before shuffle without mixing the copies up`() {
        val copies = List(2) { song(1, "First") }
        val second = song(2, "Second")
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        store.publish(listOf(copies[0], second, copies[1]), 2)
        store.setLocalShuffle(true, copies[1]) { it.reverse() }

        val updated = store.updateSongMatching(copies[0]) { it.copy(name = "Edited") }

        val session = store.sessionSnapshot()
        val before = checkNotNull(session.shuffleRestore).playlist
        assertEquals(listOf("Edited", "Second", "Edited"), session.queue.playlist.map { it.name })
        assertSame("the playing copy is the one told", session.queue.playlist[session.queue.currentIndex], updated)
        assertEquals(listOf("Edited", "Second", "Edited"), before.map { it.name })
        assertSame("the playing copy is still the third of the old order", updated, before[2])
        assertSame(session.queue.playlist[2], before[0])
        store.setLocalShuffle(false, updated)
        assertEquals(2, store.snapshot().currentIndex)
    }

    @Test
    fun `a queued copy is only found by the same copy and the playing row goes first`() {
        val store = PlayerQueueStateStore(object : QueueSongIdentity by TestQueueSongIdentity {
            override fun isSameCopy(song: SongItem, other: SongItem): Boolean = song.id == other.id && song.localFilePath == other.localFilePath
        })
        val online = song(1, "Online")
        val file = online.copy(localFilePath = "/music/1.flac")
        val anotherFile = online.copy(localFilePath = "/music/1 (2).flac")
        store.publish(listOf(online, file, online.copy(name = "Later"), song(2, "Other")), 1)
        fun found(playing: Int): List<Int> {
            store.select(playing)
            return listOf(file, online, anotherFile).map { asked -> store.snapshot().playlist.indexOfFirst { it === store.songMatching(asked) } }
        }

        assertEquals("the download plays", listOf(1, 0, -1), found(playing = 1))
        assertEquals("the second online row plays", listOf(1, 2, -1), found(playing = 2))
        assertEquals("another song plays", listOf(1, 0, -1), found(playing = 3))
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
    fun `moving on to the same song again is announced although the queue stays as it is`() {
        val twice = song(1L, "First")
        val store = PlayerQueueStateStore(TestQueueSongIdentity)
        store.publish(listOf(twice, twice, song(2L, "Second")), currentIndex = 0)
        val queue = store.playlistFlow.value
        assertEquals(0, store.currentIndexFlow.value)

        store.select(1)

        assertSame(queue, store.playlistFlow.value)
        assertEquals(1, store.currentIndexFlow.value)
        store.publish(emptyList(), currentIndex = -1)
        assertEquals(store.snapshot().currentIndex, store.currentIndexFlow.value)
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
