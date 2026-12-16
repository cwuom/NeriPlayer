package moe.ouom.neriplayer.data.local.library

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LocalTrackTagIndexerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val first = localSong("/storage/emulated/0/Music/a.flac")
    private val second = localSong("/storage/emulated/0/Music/b.flac")
    private val broken = localSong("/storage/emulated/0/Music/broken.flac")

    @Test
    fun `only files without a record are read and unreadable ones are not retried`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = LocalTrackTagStore(File(temporaryFolder.root, "tags.json"), dispatcher)
        val reads = ConcurrentHashMap<String, AtomicInteger>()
        // backgroundScope 里的任务不会被 advanceUntilIdle 推进，这里要等索引真正跑完
        val indexerScope = CoroutineScope(dispatcher + SupervisorJob())
        val indexer = LocalTrackTagIndexer(
            store = store,
            scope = indexerScope,
            readRecord = { song: SongItem ->
                reads.getOrPut(song.mediaUri.orEmpty()) { AtomicInteger() }.incrementAndGet()
                if (song == broken) null else LocalTrackTagRecord(LocalTrackTags(trackNumber = 1))
            },
            modifiedAtOf = { null },
            ioDispatcher = dispatcher
        )

        indexer.request(listOf(first, broken))
        advanceUntilIdle()
        indexer.request(listOf(first, broken, second))
        advanceUntilIdle()

        assertEquals(1, reads.getValue(first.mediaUri!!).get())
        assertEquals(1, reads.getValue(second.mediaUri!!).get())
        assertEquals(1, reads.getValue(broken.mediaUri!!).get())
        assertEquals(1, store.tagsFor(second)?.trackNumber)
        assertNull(store.tagsFor(broken))
        assertFalse(indexer.progress.value.running)
        indexerScope.cancel()
    }

    @Test
    fun `library songs are local files only and each file is listed once`() {
        val online = SongItem(
            id = 9L,
            name = "online",
            artist = "Artist",
            album = "Album",
            albumId = 1L,
            durationMs = 1_000L,
            coverUrl = null
        )
        val playlists = listOf(
            LocalPlaylist(id = 5L, name = "Mine", songs = mutableListOf(second, online, first)),
            LocalPlaylist(id = LocalFilesPlaylist.SYSTEM_ID, name = "Local Files", songs = mutableListOf(first))
        )

        assertEquals(listOf(first, second), collectLocalLibrarySongs(playlists))
    }
}
