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
                {"key":"artist:逃跑计划","kind":"$DISLIKE_KIND_ARTIST","suppressCount":4,"suppressUsed":2,"permanent":false,"createdAtMs":100,"updatedAtMs":200,"title":"逃跑计划","subtitle":"歌手"}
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
            assertEquals("逃跑计划", entry.title)
            assertEquals("歌手", entry.subtitle)

            val deletion = content.data.dislikeDeletions.orEmpty().single()
            assertEquals("netease:9", deletion.key)
            assertEquals(300L, deletion.deletedAt)
        }
    }

    @Test
    fun `malformed dislike identities are discarded while parsing`() = runBlocking {
        val json = """
            {
              "version":"2.3",
              "dislikeEntries":[
                null, {"key":""}, {"key":"  "}, {"key":null},
                {"key":"netease:1","kind":"OTHER"}, {"key":"netease:2","kind":null},
                {"key":"netease:3","kind":"SONG"}
              ],
              "dislikeDeletions":[
                null, {"key":""}, {"key":"  "}, {"key":null},
                {"key":"netease:4","kind":"OTHER"}, {"key":"netease:5","kind":null},
                {"key":"netease-artist:6","kind":"ARTIST"}
              ]
            }
        """.trimIndent()

        read(json).use { content ->
            assertEquals(listOf("netease:3"), content.data.dislikeEntries.orEmpty().map { it.key })
            assertEquals(listOf("netease-artist:6"), content.data.dislikeDeletions.orEmpty().map { it.key })
        }
    }

    @Test
    fun `invalid dislike records do not discard their valid neighbors`() = runBlocking {
        val json = """
            {
              "version":"2.3",
              "dislikeEntries":[
                {"key":"first"}, 42, [], {"key":"invalid","suppressCount":{}}, {"key":"last"}
              ],
              "dislikeDeletions":[
                {"key":"old-first"}, false, {"key":"invalid","deletedAt":"invalid"}, {"key":"old-last"}
              ]
            }
        """.trimIndent()

        read(json).use { content ->
            assertEquals(listOf("first", "last"), content.data.dislikeEntries.orEmpty().map { it.key })
            assertEquals(listOf("old-first", "old-last"), content.data.dislikeDeletions.orEmpty().map { it.key })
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
        val importedKey = "t4c$suffix"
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

            val manager = BackupManager(
                context,
                playlistRepository = { playlists },
                historyRepository = { history },
                playbackStatsRepository = { stats },
                storageFactory = { storage },
            )
            val tombstoneOnly = """
                {
                  "version":"2.3",
                  "playlists":[],
                  "dislikeEntries":[],
                  "dislikeDeletions":[{"key":"$deletedKey","kind":"SONG","deletedAt":${nowMs + 60_000}}]
                }
            """.trimIndent()
            `when`(resolver.openInputStream(uri)).thenAnswer { ByteArrayInputStream(tombstoneOnly.toByteArray()) }
            assertEquals(0, manager.importPlaylists(uri).getOrThrow().dislikeCount)
            assertEquals(listOf(keptKey), repository.snapshotEntries()
                .filter { it.key == deletedKey || it.key == keptKey }.map { it.key })

            val json = """
                {
                  "version":"2.3",
                  "playlists":[],
                  "dislikeEntries":[
                    null, {"key":"","kind":"SONG"}, {"key":"other","kind":"OTHER"},
                    {"key":"$importedKey","kind":"ARTIST","title":"Imported Artist","subtitle":"Label","permanent":true}
                  ],
                  "dislikeDeletions":[null, {"key":"$deletedKey","kind":"SONG","deletedAt":${nowMs + 60_000}}]
                }
            """.trimIndent()
            `when`(resolver.openInputStream(uri)).thenAnswer { ByteArrayInputStream(json.toByteArray()) }

            val result = manager.importPlaylists(uri)
            assertTrue("import failed: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals(1, result.getOrThrow().dislikeCount)

            val entries = repository.snapshotEntries()
            val imported = entries.single { it.key == importedKey }
            assertEquals(DislikeKind.ARTIST, imported.kind)
            assertEquals("Imported Artist", imported.title)
            assertEquals("Label", imported.subtitle)
        } finally {
            // 清理本次写入，避免同 JVM 的其他备份测试导出到残留条目
            runCatching {
                repository.removeRefs(
                    listOf(deletedKey to DislikeKind.SONG, keptKey to DislikeKind.SONG, importedKey to DislikeKind.ARTIST)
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
