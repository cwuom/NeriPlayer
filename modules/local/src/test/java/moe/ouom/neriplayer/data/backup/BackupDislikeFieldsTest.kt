package moe.ouom.neriplayer.data.backup

import java.io.StringReader
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.sync.DISLIKE_KIND_ARTIST
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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

    private suspend fun read(json: String): BackupJsonContent {
        val directory = temporary.newFolder()
        return BackupJsonReader(FileSyncPlaybackDatasetStore(directory))
            .read(StringReader(json))
    }
}