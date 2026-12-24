package moe.ouom.neriplayer.data.backup

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.google.gson.stream.JsonWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.StringWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.history.toSongItem
import moe.ouom.neriplayer.data.local.database.store.mockPlayHistoryRoomStore
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.PlaylistRestoreResult
import moe.ouom.neriplayer.data.model.history.PlayedEntry
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSystemPlaylist
import moe.ouom.neriplayer.data.stats.PlaybackStatsCapturedState
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import moe.ouom.neriplayer.data.sync.mapping.SyncLocalRestoreMapping
import moe.ouom.neriplayer.data.sync.mapping.buildRecentPlaySyncSnapshots
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.data.testing.InMemorySharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** 备份、历史仓库、删除记录和同步合并都用真的，只替掉歌单、统计和数据库 */
class BackupRestoredHistorySyncTest {
    @get:Rule val temporary = TemporaryFolder()

    @Before fun installMapper() = CoverUrlMapper.installForTest(CoverUrlMapper.createForTest())
    @After fun removeMapper() = CoverUrlMapper.installForTest(null)

    @Test
    fun `history cleared after the backup comes back and survives the next sync`() = runBlocking {
        // B 站的歌同步时会换编号，删除记录里留的是原来的编号
        val video = entry(2).copy(album = "Bilibili|8")
        Phone(listOf(entry(3), video, entry(1))).use { phone ->
            phone.backUp()
            phone.change { removeSongs(listOf(entry(3).toSongItem())) }
            phone.change { clear() }
            // 删除记录已经传上云端，只清掉本机的那份不够
            val cloud = merge(phone.snapshot(), SyncData())
            assertEquals(3, cloud.recentPlayDeletions.size)
            val later = System.currentTimeMillis() + 60_000L
            phone.change { record(entry(9).toSongItem(), now = later) }

            phone.restore()

            assertEquals(listOf("song 9", "song 3", "song 2", "song 1"), phone.names())
            val merged = merge(phone.snapshot(), cloud)
            assertEquals(listOf("song 9", "song 3", "song 2", "song 1"), merged.recentPlays.map { it.song.name })
            assertTrue(merged.recentPlayDeletions.isEmpty())
            assertTrue(phone.storage.getRecentPlayDeletions().isEmpty())
            phone.apply(merged)
            assertEquals(listOf("song 9", "song 3", "song 2", "song 1"), phone.names())

            val settled = phone.history.syncSnapshot().map { it.name to it.playedAt }
            phone.restore()
            assertEquals("restoring again changes nothing", settled, phone.history.syncSnapshot().map { it.name to it.playedAt })
        }
    }

    @Test
    fun `a single restored play returns to its place and stays there after the next sync`() = runBlocking {
        Phone(listOf(entry(3), entry(2), entry(1))).use { phone ->
            phone.backUp()
            // 备份里没有的一首，和备份之后又听了一段的一首
            phone.change { record(entry(4).toSongItem(), now = 40) }
            phone.change { updateRememberedPlaybackPosition(entry(3).toSongItem(), 5_000L, now = 50) }
            val before = phone.names()
            assertEquals(listOf("song 3", "song 4", "song 2", "song 1"), before)
            phone.change { removeSongs(listOf(entry(1).toSongItem())) }
            val cloud = merge(phone.snapshot(), SyncData())
            val later = System.currentTimeMillis() + 60_000L
            phone.change { record(entry(9).toSongItem(), now = later) }

            phone.restore()

            assertEquals(listOf("song 9") + before, phone.names())
            assertEquals("a play after the deletion is not touched", later, phone.history.syncSnapshot().first().playedAt)
            val merged = merge(phone.snapshot(), cloud)
            assertEquals(listOf("song 9") + before, merged.recentPlays.map { it.song.name })
            assertEquals(5_000L, merged.recentPlays.single { it.songId == 3L }.resumePositionMs)

            val settled = phone.history.syncSnapshot()
            phone.restore()
            assertEquals("restoring again changes nothing", settled, phone.history.syncSnapshot())
        }
    }

    @Test
    fun `plays above a moved one make room only as far as needed`() = runBlocking {
        Phone(listOf(entry(2).copy(playedAt = 200), entry(1).copy(playedAt = 100))).use { phone ->
            phone.backUp()
            phone.apply(SyncData())
            phone.change { record(entry(6).toSongItem(), now = 10) }
            phone.change { record(entry(3).toSongItem(), now = 250) }
            phone.change { record(entry(4).toSongItem(), now = 400) }
            // 6 不在备份里，恢复别的歌不能顺带把它的删除作废
            val untouched = deletion(6, 20)
            phone.storage.addRecentPlayDeletions(listOf(deletion(1, 300), untouched))

            phone.restore()

            assertEquals(listOf(4L to 400L, 3L to 303L, 2L to 302L, 1L to 301L, 6L to 10L),
                phone.history.syncSnapshot().map { it.id to it.playedAt })
            assertEquals(listOf(untouched), phone.storage.getRecentPlayDeletions())
        }
    }

    @Test
    fun `only songs with a deletion at least as new get a later time`() = runBlocking {
        Phone(listOf(entry(5), entry(4), entry(3), entry(2), entry(1))).use { phone ->
            phone.backUp()
            phone.apply(SyncData())
            phone.storage.addRecentPlayDeletions(listOf(
                deletion(5, 100), deletion(4, 100), deletion(3, 3), deletion(2, 1), deletion(77, 100)
            ))

            phone.restore()

            assertEquals(listOf(5L to 102L, 4L to 101L, 3L to 4L, 2L to 2L, 1L to 1L),
                phone.history.syncSnapshot().map { it.id to it.playedAt })
            assertEquals("the record of a song that was not brought back stays",
                listOf(77L), phone.storage.getRecentPlayDeletions().map { it.songId })
        }
    }

    @Test
    fun `a play that already outlives the deletion is not moved again`() = runBlocking {
        Phone(listOf(entry(2), entry(1))).use { phone ->
            phone.backUp()
            phone.change { record(entry(1).toSongItem(), now = 500) }
            // 上一次恢复写完历史、还没来得及清掉删除记录就中断了
            phone.storage.addRecentPlayDeletions(listOf(deletion(1, 400)))

            phone.restore()

            assertEquals(listOf(1L to 500L, 2L to 2L), phone.history.syncSnapshot().map { it.id to it.playedAt })
            assertTrue(phone.storage.getRecentPlayDeletions().isEmpty())
        }
    }

    private fun merge(local: SyncData, remote: SyncData): SyncData = SyncDataMerger(Host).merge(local, remote, 1L).mergedData

    private object Host : SyncMergeHost {
        override val favoritesPlaylistId = -1L
        override val mergeSuccessMessage = "merged"
        override val initialUploadMessage = "initial"
        override fun systemPlaylist(id: Long, name: String): SyncSystemPlaylist? = null
        override fun localRenameMessage(name: String) = name
        override fun remoteRenameMessage(name: String) = name
    }

    private fun entry(id: Long) = PlayedEntry(id = id, name = "song $id", artist = "artist", album = "netease",
        albumId = 1, durationMs = 100, coverUrl = null, playedAt = id)

    private fun deletion(id: Long, deletedAt: Long) =
        SyncRecentPlayDeletion(songId = id, album = "netease", deletedAt = deletedAt, deviceId = "tablet")

    private inner class Phone(initial: List<PlayedEntry>) : Closeable {
        private val context = mock(Context::class.java) { invocation ->
            if (invocation.method.name == "getString") "message" else RETURNS_DEFAULTS.answer(invocation)
        }
        private val uri = mock(Uri::class.java)
        private val output = ByteArrayOutputStream()
        private var rows = initial
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val storage = SecureTokenStorage.forTest(InMemorySharedPreferences())
        val history: PlayHistoryRepository
        private val manager: BackupManager

        init {
            val cache = temporary.newFolder()
            val resolver = mock(ContentResolver::class.java)
            `when`(context.applicationContext).thenReturn(context)
            `when`(context.filesDir).thenReturn(temporary.newFolder())
            `when`(context.cacheDir).thenReturn(cache)
            `when`(context.contentResolver).thenReturn(resolver)
            `when`(resolver.openOutputStream(uri)).thenReturn(output)
            `when`(resolver.openInputStream(uri)).thenAnswer { ByteArrayInputStream(output.toByteArray()) }
            val room = mockPlayHistoryRoomStore()
            val playlists = mock(LocalPlaylistRepository::class.java)
            val stats = mock(PlaybackStatsRepository::class.java)
            `when`(playlists.playlists).thenReturn(MutableStateFlow(listOf(LocalPlaylist(9, "existing"))))
            runBlocking {
                `when`(room.readIfRoomPrimary()).thenAnswer { rows }
                doAnswer { invocation -> rows = invocation.getArgument(1); Unit }
                    .`when`(room).writeIncremental(anyList(), anyList(), anyLong())
                doAnswer { invocation ->
                    invocation.getArgument<(List<LocalPlaylist>) -> PlaylistRestoreResult<BackupManager.ImportResult>>(0)
                        .invoke(playlists.playlists.value).result
                }.`when`(playlists).restorePlaylists(
                    any<(List<LocalPlaylist>) -> PlaylistRestoreResult<BackupManager.ImportResult>>()
                        ?: { error("Missing playlist restore callback") }
                )
                `when`(stats.awaitInitialized()).thenReturn(true)
                doAnswer { invocation ->
                    val writer = invocation.getArgument<JsonWriter>(0)
                    writer.name("playbackStats").beginArray().endArray()
                    writer.name("playbackStatBuckets").beginArray().endArray()
                    PlaybackStatsCapturedState(0, 0)
                }.`when`(stats).writeBackupStatistics(any(JsonWriter::class.java) ?: JsonWriter(StringWriter()))
            }
            history = PlayHistoryRepository.createForTest(context, room, storageFactory = { storage })
            runBlocking { history.awaitInitialLoad() }
            history.replaceScopeForTest(scope).cancel()
            manager = BackupManager(
                context,
                heapHeadroomBytes = { 1024L * 1024 * 1024 },
                playlistRepository = { playlists },
                historyRepository = { history },
                playbackStatsRepository = { stats },
                storageFactory = { storage }
            )
        }

        suspend fun backUp() {
            manager.exportPlaylists(uri).getOrThrow()
        }

        suspend fun restore() {
            manager.importPlaylists(uri).getOrThrow()
            assertEquals("the restored history is saved", rows, history.syncSnapshot())
        }

        /** 改动在后台写，等它写完再往下走 */
        suspend fun change(edit: PlayHistoryRepository.() -> Unit) {
            val before = history.historyFlow.value
            history.edit()
            withTimeout(10_000L) { history.historyFlow.first { it != before } }
            assertTrue(history.awaitInitialized())
        }

        fun names() = history.syncSnapshot().map { it.name }

        fun snapshot() = SyncData(
            recentPlays = buildRecentPlaySyncSnapshots(history.syncSnapshot(), { "phone" }, context),
            recentPlayDeletions = storage.getRecentPlayDeletions()
        )

        suspend fun apply(data: SyncData) {
            val restored = SyncLocalRestoreMapping(context).history(data, history.historyWithLatestPosition())
            assertTrue(history.updateHistoryIfUnchanged(restored, storage.getSyncMutationVersion()))
            storage.setRecentPlayDeletions(data.recentPlayDeletions)
        }

        override fun close() = scope.cancel()
    }
}
