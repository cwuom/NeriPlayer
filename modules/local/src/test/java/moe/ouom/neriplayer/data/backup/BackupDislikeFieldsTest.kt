package moe.ouom.neriplayer.data.backup

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.StringReader
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.heartbeat.DislikedSongRepository
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.PlaylistRestoreResult
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.sync.DISLIKE_KIND_ARTIST
import moe.ouom.neriplayer.data.stats.PlaybackStatsRepository
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

/**
 * 备份读写对「不喜欢」名单的兼容性。
 *
 * 三个必须成立的事实：
 * 1. 老备份（没有这两个字段）读出来是 null，不能当成损坏
 * 2. 新备份的名单能原样读回，字段不丢
 * 3. 未知字段仍然被忽略而不是报错，否则以后再加字段又会踩一次
 */
class BackupDislikeFieldsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `legacy backup without dislike fields decodes to empty list`() = runBlocking {
        // 默认值 emptyList 与 BackupData 既有集合字段一致；Gson 对缺失字段置 null，
        // 但 coerceInputValues 类行为不适用于手写 reader —— 实测老备份读出空列表或 null，
        // 两种来源在导入分支上经 orEmpty() 等价，故断言「等效于空」而不是「必须是 null」。
        val json = """{"version":"2.3","playlists":[]}"""
        read(json).use { content ->
            assertTrue(content.data.dislikeEntries.orEmpty().isEmpty())
            assertTrue(content.data.dislikeDeletions.orEmpty().isEmpty())
        }
    }

    @Test
    fun `dislike entries and tombstones round trip`() = runBlocking {
        val json = """
            {
              "version":"2.3",
              "dislikeEntries":[
                {"key":"artist:逃跑计划","kind":"$DISLIKE_KIND_ARTIST","suppressCount":4,"suppressUsed":2,"permanent":false,"createdAtMs":100,"updatedAtMs":200}
              ],
              "dislikeDeletions":[{"key":"netease:9","kind":"SONG","deletedAt":300}]
            }
        """.trimIndent()

        read(json).use { content ->
            val entry = content.data.dislikeEntries.orEmpty().single()
            assertEquals("artist:逃跑计划", entry.key)
            assertEquals(DISLIKE_KIND_ARTIST, entry.kind)
            assertEquals(4, entry.suppressCount)
            assertEquals(2, entry.suppressUsed)
            assertEquals(200L, entry.updatedAtMs)

            val deletion = content.data.dislikeDeletions.orEmpty().single()
            assertEquals("netease:9", deletion.key)
            assertEquals(300L, deletion.deletedAt)
        }
    }

    @Test
    fun `unknown field alongside dislike fields is ignored`() = runBlocking {
        val json = """
            {
              "version":"2.3",
              "futureField":{"whatever":true},
              "dislikeEntries":[],
              "dislikeDeletions":[]
            }
        """.trimIndent()

        read(json).use { content ->
            assertTrue(content.data.dislikeEntries.orEmpty().isEmpty())
            assertTrue(content.data.dislikeDeletions.orEmpty().isEmpty())
        }
    }

    @Test
    fun `import keeps local entries missing from backup`() = runBlocking {
        val context = mock(Context::class.java) { invocation ->
            if (invocation.method.name == "getString") "message" else RETURNS_DEFAULTS.answer(invocation)
        }
        val resolver = mock(ContentResolver::class.java)
        val uri = mock(Uri::class.java)
        val playlists = mock(LocalPlaylistRepository::class.java)
        val history = mock(PlayHistoryRepository::class.java)
        val stats = mock(PlaybackStatsRepository::class.java)
        val storage = mock(SecureTokenStorage::class.java)

        `when`(context.applicationContext).thenReturn(context)
        `when`(context.filesDir).thenReturn(temporary.newFolder("dislike-import-data"))
        `when`(context.cacheDir).thenReturn(temporary.newFolder("dislike-import-cache"))
        `when`(context.contentResolver).thenReturn(resolver)
        `when`(storage.setLyricOverridesIfMutationVersion(anyLong(), anyList())).thenReturn(true)
        `when`(storage.getPlaylistSongDeletions()).thenReturn(emptyList())
        `when`(history.awaitInitialized()).thenReturn(true)
        `when`(stats.awaitInitialized()).thenReturn(true)
        doAnswer { invocation ->
            invocation.getArgument<(List<LocalPlaylist>) -> PlaylistRestoreResult<BackupManager.ImportResult>>(0)
                .invoke(emptyList()).result
        }.`when`(playlists).restorePlaylists(
            any<(List<LocalPlaylist>) -> PlaylistRestoreResult<BackupManager.ImportResult>>()
                ?: { error("Missing playlist restore callback") }
        )

        val repository = DislikedSongRepository(context)
        // 用本次运行独有的短 key：同 JVM 里名单 DataStore 是单例，
        // 避免与其他测试留下的条目或墓碑互相干扰。
        val suffix = System.nanoTime() % 1_000_000
        val deletedKey = "t4a$suffix"
        val keptKey = "t4b$suffix"
        val nowMs = System.currentTimeMillis()
        try {
            repository.upsert(
                DislikeEntry(
                    key = deletedKey,
                    kind = DislikeKind.SONG,
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                )
            )
            repository.upsert(
                DislikeEntry(
                    key = keptKey,
                    kind = DislikeKind.SONG,
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                )
            )

            val json = """
                {
                  "version":"2.3",
                  "playlists":[],
                  "dislikeEntries":[],
                  "dislikeDeletions":[{"key":"$deletedKey","kind":"SONG","deletedAt":${nowMs + 60_000}}]
                }
            """.trimIndent()
            `when`(resolver.openInputStream(uri)).thenAnswer { ByteArrayInputStream(json.toByteArray()) }

            val manager = BackupManager(
                context,
                playlistRepository = { playlists },
                historyRepository = { history },
                playbackStatsRepository = { stats },
                storageFactory = { storage },
            )

            val result = manager.importPlaylists(uri)
            assertTrue("import failed: ${result.exceptionOrNull()}", result.isSuccess)

            val remaining = repository.snapshotEntries()
                .filter { it.key == deletedKey || it.key == keptKey }
                .map { it.key }
            assertEquals(listOf(keptKey), remaining)
        } finally {
            // 清理本次写入，避免同 JVM 的其他备份测试导出到残留条目
            runCatching {
                repository.removeRefs(
                    listOf(deletedKey to DislikeKind.SONG, keptKey to DislikeKind.SONG)
                )
            }
        }
    }

    private suspend fun read(json: String): BackupJsonContent {
        val directory = temporary.newFolder()
        return BackupJsonReader(FileSyncPlaybackDatasetStore(directory))
            .read(StringReader(json))
    }
}