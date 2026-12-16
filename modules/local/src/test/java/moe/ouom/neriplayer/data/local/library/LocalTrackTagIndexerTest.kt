package moe.ouom.neriplayer.data.local.library

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
    fun `requesting an unchanged library again picks up edited tags`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = LocalTrackTagStore(File(temporaryFolder.root, "tags.json"), dispatcher)
        val indexerScope = CoroutineScope(dispatcher + SupervisorJob())
        var modifiedAt = 1L
        var reads = 0
        val indexer = LocalTrackTagIndexer(
            store = store,
            scope = indexerScope,
            readRecord = {
                reads++
                LocalTrackTagRecord(LocalTrackTags(trackNumber = modifiedAt.toInt()), modifiedAt)
            },
            modifiedAtOf = { modifiedAt },
            ioDispatcher = dispatcher,
            timeSource = testScheduler.timeSource
        )
        val library = listOf(first)
        indexer.request(library)
        advanceUntilIdle()
        modifiedAt = 2L

        // 刚检查过，不用每次打开页面都去查一遍文件
        indexer.request(library)
        advanceUntilIdle()
        assertEquals(1, reads)

        advanceTimeBy(3.minutes)
        indexer.request(library)
        advanceUntilIdle()
        assertEquals(2, reads)
        assertEquals(2, store.tagsFor(first)?.trackNumber)
        indexerScope.cancel()
    }

    @Test
    fun `interrupted stale check is finished by the next request`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = LocalTrackTagStore(File(temporaryFolder.root, "tags.json"), dispatcher)
        val indexerScope = CoroutineScope(dispatcher + SupervisorJob())
        val songs = List(7) { localSong("/storage/emulated/0/Music/$it.flac") }
        store.putAll(songs.associate { localTrackTagKey(it)!! to LocalTrackTagRecord(LocalTrackTags(trackNumber = 1), 1L) })
        var interrupt: (() -> Unit)? = null
        val indexer = LocalTrackTagIndexer(
            store = store,
            scope = indexerScope,
            readRecord = {
                interrupt?.invoke()
                LocalTrackTagRecord(LocalTrackTags(trackNumber = 2), 2L)
            },
            modifiedAtOf = { 2L },
            ioDispatcher = dispatcher,
            timeSource = testScheduler.timeSource
        )
        interrupt = {
            interrupt = null
            indexer.request(songs + first)
        }
        indexer.request(songs)
        advanceUntilIdle()

        assertEquals(List(7) { 2 }, songs.map { store.tagsFor(it)?.trackNumber })
        indexerScope.cancel()
    }

    @Test
    fun `extra songs to index come first and skip online songs`() {
        val online = first.copy(localFilePath = null, localFileName = null, mediaUri = "https://example.com/a.mp3", albumId = 1L)

        assertEquals(listOf(second, first), tagIndexTargets(listOf(listOf(online, second)), listOf(first)))
        assertEquals(listOf(first), tagIndexTargets(emptyList(), listOf(first)))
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
