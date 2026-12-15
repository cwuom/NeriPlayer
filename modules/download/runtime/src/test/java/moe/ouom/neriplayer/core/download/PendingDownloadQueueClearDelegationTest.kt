package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.request.clearPendingDownloadQueue
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.listPendingQueuedDownloads
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.upsertPendingDownloadQueue
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class PendingDownloadQueueClearDelegationTest {
    @Test
    fun `clearing the whole queue delegates to storage instead of calling itself`() {
        // 管理器里的同名函数带默认参数，不加限定的调用会解析回它自己，stableKeys 为空时无限递归
        val declaration = Regex(
            """fun\s+(?:GlobalDownloadManager\.)?clearPendingDownloadQueue\(\s*context: Context,\s*stableKeys"""
        )
        // projectFile 只定位文件，用模块构建脚本找到模块根目录再遍历主源码
        val sources = projectFile("modules/download/runtime/build.gradle.kts")
            .resolveSibling("src/main/java")
            .walkTopDown()
            .filter { file -> file.isFile && file.extension == "kt" }
            .map { file -> file.readText() }
            .filter(declaration::containsMatchIn)
            .toList()

        assertEquals(1, sources.size)
        val source = sources.single()
        val body = functionBody(source, "clearPendingDownloadQueue")
        // this. 或 this@ 限定的同名调用同样会回到管理器扩展
        assertFalse(
            "the null branch must not call clearPendingDownloadQueue on the manager again",
            Regex("""(?<![\w.])(?:this(?:@\w+)?\s*\.\s*)?clearPendingDownloadQueue\s*\(""").containsMatchIn(body)
        )
        // 别名必须绑定到存储层函数，全清分支必须经由这个别名调用
        assertTrue(
            source.contains(
                "import moe.ouom.neriplayer.core.download.storage.operation.lifecycle." +
                    "clearPendingDownloadQueue as clearStoredPendingDownloadQueue"
            )
        )
        assertTrue(Regex("""(?<![\w.])clearStoredPendingDownloadQueue\(context\)""").containsMatchIn(body))
    }

    @Test
    fun `null keys clear the stored pending queue`() {
        assertQueueAfterClear(keysToClear = { null }, remainingKeys = { emptyList() })
    }

    @Test
    fun `empty keys preserve the stored pending queue`() {
        assertQueueAfterClear(keysToClear = { emptySet() }, remainingKeys = { it })
    }

    @Test
    fun `selected keys remove only matching stored pending entries`() {
        assertQueueAfterClear(keysToClear = { setOf(it[0], it[2]) }, remainingKeys = { listOf(it[1]) })
    }

    private fun assertQueueAfterClear(
        keysToClear: (List<String>) -> Set<String>?,
        remainingKeys: (List<String>) -> List<String>
    ) {
        val fixture = DownloadExecutionRoomFixture()
        val previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        try {
            val context = fixture.context
            val songs = (101L..103L).map { testSong(it) }
            val keys = songs.map { it.stableKey() }
            upsertPendingDownloadQueue(context, songs)
            assertEquals(keys, listPendingQueuedDownloads(context).map { it.stableKey })

            clearPendingDownloadQueue(context, keysToClear(keys))

            assertEquals(remainingKeys(keys), listPendingQueuedDownloads(context).map { it.stableKey })
        } finally {
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }
}
