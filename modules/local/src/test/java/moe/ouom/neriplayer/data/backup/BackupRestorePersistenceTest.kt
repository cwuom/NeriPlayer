package moe.ouom.neriplayer.data.backup

import android.content.ContentResolver
import android.content.Context
import android.content.res.Resources
import android.net.Uri
import com.google.gson.Gson
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.local.database.store.PlayHistoryRoomStore
import moe.ouom.neriplayer.data.local.database.store.mockPlayHistoryRoomStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepositoryTestSupport
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryAction
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRecorder
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryRevertStatus
import moe.ouom.neriplayer.data.playlist.history.LocalPlaylistHistoryStore
import moe.ouom.neriplayer.data.playlist.history.undoHistoryEntry
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class BackupRestorePersistenceTest : LocalPlaylistRepositoryTestSupport() {
    @Test
    fun restorePreservesPlaylistEditsCommittedAfterImportStarts() = runBlocking {
        Fixture(recordPlaylistHistory = true).use { fixture ->
            val paused = CountDownLatch(1)
            val resume = CountDownLatch(1)
            doAnswer {
                paused.countDown()
                check(resume.await(5, TimeUnit.SECONDS)) { "Timed out waiting to resume backup import" }
                Unit
            }.`when`(fixture.syncStorage).retainLegacyLyrics(any(SyncData::class.java) ?: SyncData())
            val importing = async(Dispatchers.Default) { fixture.manager.importPlaylists(fixture.uri) }
            try {
                assertTrue(paused.await(5, TimeUnit.SECONDS))
                fixture.playlists.renamePlaylist(9, "renamed")
                fixture.playlists.createPlaylist("new local")
            } finally {
                resume.countDown()
            }

            assertTrue(importing.await().isSuccess)
            assertEquals(setOf("renamed", "new local"),
                fixture.playlists.playlists.value.map { it.name }.toSet())
            assertEquals(setOf(1L, 3L), fixture.playlists.playlists.value.single { it.id == 9L }.songs.map { it.id }.toSet())
            assertEquals(fixture.playlists.playlists.value, fixture.reopenPlaylists().playlists.value)

            val activity = checkNotNull(fixture.playlistHistory)
            activity.awaitIdle()
            val imported = activity.summaries.value.single { it.action == LocalPlaylistHistoryAction.IMPORT_BACKUP }
            assertTrue(!imported.fromSync)
            assertEquals(LocalPlaylistHistoryRevertStatus.DONE,
                fixture.playlists.undoHistoryEntry(imported.id).status)
            assertEquals(setOf("renamed", "new local"),
                fixture.playlists.playlists.value.map { it.name }.toSet())
            assertEquals(listOf(1L), fixture.playlists.playlists.value.single { it.id == 9L }.songs.map { it.id })
            assertEquals(fixture.playlists.playlists.value, fixture.reopenPlaylists().playlists.value)
        }
    }

    @Test
    fun restoreCannotReportSuccessWhenHistoryAndFallbackPersistenceFail() = runBlocking {
        Fixture().use { fixture ->
            fixture.historyWriteFailure = IOException("Room history write unavailable")
            doAnswer { throw IOException("legacy primary marker unavailable") }
                .`when`(fixture.historyRoom).markLegacyJsonPrimary(anyLong())

            val result = fixture.manager.importPlaylists(fixture.uri)

            assertTrue("An uncommitted history restore must fail", result.exceptionOrNull() is IOException)
            fixture.reopenHistory().use { reopened ->
                assertTrue(reopened.repository.awaitInitialized())
                assertEquals(listOf(1L), reopened.repository.syncSnapshot().map { it.id })
            }
            fixture.historyWriteFailure = null
            assertTrue(fixture.manager.importPlaylists(fixture.uri).isSuccess)
            fixture.reopenHistory().use { reopened ->
                assertTrue(reopened.repository.awaitInitialized())
                assertEquals(listOf(2L, 1L), reopened.repository.syncSnapshot().map { it.id })
            }
        }
    }

    @Test
    fun restorePropagatesHistoryCancellationWithoutReportingSuccess() = runBlocking {
        Fixture().use { fixture ->
            fixture.historyWriteFailure = CancellationException("history restore cancelled")

            val failure = runCatching { fixture.manager.importPlaylists(fixture.uri) }.exceptionOrNull()

            assertTrue(failure is CancellationException)
            fixture.reopenHistory().use { reopened ->
                assertTrue(reopened.repository.awaitInitialized())
                assertEquals(listOf(1L), reopened.repository.syncSnapshot().map { it.id })
            }
        }
    }

    @Test
    fun restoreTreatsEmptyAndMissingHistoryUriAsTheSamePersistedIdentity() = runBlocking {
        Fixture(listOf(entry(1).copy(mediaUri = ""))).use { fixture ->
            fixture.backupInput = """{"playlists":[{"id":9,"name":"existing","songs":[]}],"recentPlays":[{"song":{"id":1,"name":"restored history","artist":"artist","album":"netease","albumId":1},"playedAt":2}]}"""

            assertTrue(fixture.manager.importPlaylists(fixture.uri).isSuccess)

            assertEquals(listOf("restored history"), fixture.historyRepository.syncSnapshot().map { it.name })
            fixture.reopenHistory().use { reopened ->
                assertEquals(listOf("restored history"), reopened.repository.syncSnapshot().map { it.name })
            }
        }
    }

    private inner class Fixture(
        initialHistory: List<PlayedEntry> = listOf(entry(1)),
        recordPlaylistHistory: Boolean = false
    ) : Closeable {
        private val context = mock(Context::class.java) { invocation ->
            if (invocation.method.name == "getString") "message" else RETURNS_DEFAULTS.answer(invocation)
        }
        private val resolver = mock(ContentResolver::class.java)
        val uri = mock(Uri::class.java)
        val syncStorage = mock(SecureTokenStorage::class.java)
        val historyRoom = mockPlayHistoryRoomStore()
        var historyWriteFailure: Exception? = null
        private var historyPrimary = initialHistory
        private val playlistFile = File(tempFolder.root, "backup-playlists.json")
        private val playlistHistoryScope = if (recordPlaylistHistory) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO)
        } else null
        val playlistHistory = playlistHistoryScope?.let { scope ->
            LocalPlaylistHistoryRecorder(
                LocalPlaylistHistoryStore(File(tempFolder.root, "backup-playlist-history")), scope = scope
            )
        }
        val playlists: LocalPlaylistRepository
        private val history: HistoryOwner
        val historyRepository: PlayHistoryRepository get() = history.repository
        private val owners: List<Closeable>
        val manager: BackupManager
        var backupInput = """{"version":"2.3","playlists":[{"id":9,"name":"existing","songs":[{"id":3,"name":"restored","artist":"artist","album":"netease","albumId":1}]}],"recentPlays":[{"song":{"id":2,"name":"restored history","artist":"artist","album":"netease","albumId":1},"playedAt":2}]}"""

        init {
            val resources = mock(Resources::class.java) { invocation ->
                if (invocation.method.name == "getQuantityString") "message" else RETURNS_DEFAULTS.answer(invocation)
            }
            `when`(context.applicationContext).thenReturn(context)
            `when`(context.filesDir).thenReturn(tempFolder.root)
            `when`(context.cacheDir).thenReturn(tempFolder.newFolder())
            `when`(context.contentResolver).thenReturn(resolver)
            `when`(context.resources).thenReturn(resources)
            `when`(resolver.openInputStream(uri)).thenAnswer { ByteArrayInputStream(backupInput.toByteArray()) }
            `when`(syncStorage.setLyricOverridesIfMutationVersion(anyLong(), anyList())).thenReturn(true)
            val counter = AtomicLong()
            `when`(syncStorage.nextSyncCausalTokens(anyInt())).thenAnswer { invocation ->
                List(invocation.getArgument<Int>(0)) { SyncCausalToken("backup-device", counter.incrementAndGet()) }
            }
            playlistFile.writeText(Gson().toJson(listOf(LocalPlaylist(
                id = 9, name = "existing", songs = mutableListOf(remoteNeteaseSong(1)),
                songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
            ))))
            playlists = reopenPlaylists()
            runBlocking {
                `when`(historyRoom.readIfRoomPrimary()).thenAnswer { historyPrimary }
                doAnswer { invocation ->
                    historyWriteFailure?.let { throw it }
                    historyPrimary = invocation.getArgument(1)
                    Unit
                }.`when`(historyRoom).writeIncremental(anyList(), anyList(), anyLong())
            }
            history = reopenHistory()
            val stats = mock(PlaybackStatsRepository::class.java)
            runBlocking { `when`(stats.awaitInitialized()).thenReturn(true) }
            owners = listOf(
                replaceSingleton(LocalPlaylistRepository::class.java, playlists),
                replaceSingleton(PlayHistoryRepository::class.java, history.repository),
                replaceSingleton(PlaybackStatsRepository::class.java, stats)
            )
            manager = BackupManager(context, storageFactory = { syncStorage })
        }

        fun reopenPlaylists() = LocalPlaylistRepository.createForTest(context, playlistFile, history = playlistHistory)

        fun reopenHistory() = HistoryOwner(context, historyRoom)

        override fun close() {
            owners.reversed().forEach(Closeable::close)
            history.close()
            playlistHistoryScope?.let { scope ->
                runBlocking { checkNotNull(scope.coroutineContext[Job]).cancelAndJoin() }
            }
        }
    }

    private class HistoryOwner(context: Context, room: PlayHistoryRoomStore) : Closeable {
        val repository: PlayHistoryRepository = PlayHistoryRepository::class.java
            .getDeclaredConstructor(Context::class.java, PlayHistoryRoomStore::class.java)
            .also { it.isAccessible = true }.newInstance(context, room)

        init {
            runBlocking { repository.awaitInitialLoad() }
        }

        override fun close() {
            val field = PlayHistoryRepository::class.java.getDeclaredField("scope").also { it.isAccessible = true }
            (field.get(repository) as CoroutineScope).cancel()
        }
    }

    private fun entry(id: Long) = PlayedEntry(id = id, name = "song $id", artist = "artist", album = "netease",
        albumId = 1, durationMs = 100, coverUrl = null, playedAt = id)

    private fun <T> replaceSingleton(type: Class<T>, replacement: T): Closeable {
        val field = type.getDeclaredField("INSTANCE").also { it.isAccessible = true }
        val previous = field.get(null)
        field.set(null, replacement)
        return Closeable { field.set(null, previous) }
    }
}
