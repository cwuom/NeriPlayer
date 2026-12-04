package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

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
        val body = functionBody(sources.single(), "clearPendingDownloadQueue")
        assertFalse(
            "the null branch must call the storage function through a qualified name or alias",
            Regex("""(?<![\w.])clearPendingDownloadQueue\s*\(""").containsMatchIn(body)
        )
    }
}
