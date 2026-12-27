package moe.ouom.neriplayer.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OwnedMainSourceLineBudgetTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `owned main sources stay below 2000 physical lines`() {
        val projectRoot = LocalManagementLineBudget.findProjectRoot(
            File(System.getProperty("user.dir") ?: ".")
        )
        val report = LocalManagementLineBudget.verify(
            projectRoot,
            OwnedMainSourceScope.scope(projectRoot)
        )
        assertTrue(
            "没有扫描到 app 主源码",
            report.inspectedFiles.any { it.startsWith("app/src/main/") }
        )
        assertTrue(
            "没有扫描到库模块主源码",
            report.inspectedFiles.any { it.startsWith("modules/") }
        )
        assertTrue(
            "owned 主源码必须少于 ${LocalManagementLineBudget.MAX_EXCLUSIVE} 个物理行\n" +
                report.violations.joinToString("\n"),
            report.violations.isEmpty()
        )

        OwnedMainSourceScope.NATIVE_DIRECTORIES.forEach { directory ->
            val nativeSources = File(projectRoot, directory)
            assertTrue("缺少 native 源码目录：$directory", nativeSources.isDirectory)
            val nativeFiles = nativeSources.listFiles().orEmpty()
                .filter { it.isFile && it.extension in setOf("cpp", "h") }
            assertTrue("native 源码目录为空：$directory", nativeFiles.isNotEmpty())
            nativeFiles.forEach { file ->
                val physicalLines = LocalManagementLineBudget.countPhysicalLines(file)
                assertTrue(
                    "${file.relativeTo(projectRoot)} 有 $physicalLines 行，必须少于 ${LocalManagementLineBudget.MAX_EXCLUSIVE} 行",
                    LocalManagementLineBudget.isWithinBudget(physicalLines)
                )
            }
        }
    }

    @Test
    fun `new files in registered modules are checked without listing them`() {
        val root = temporaryFolder.newFolder("owned-project")
        File(root, "gradle/owned-modules.txt").apply {
            requireNotNull(parentFile).mkdirs()
            writeText(":feature:core\n\n:native\n")
        }
        val newFile = "modules/feature/core/src/main/kotlin/moe/ouom/neriplayer/feature/NewOwner.kt"
        val appFile = "app/src/main/java/moe/ouom/neriplayer/ui/NewScreen.kt"
        File(root, newFile).apply {
            requireNotNull(parentFile).mkdirs()
            writeText(List(2_000) { "value" }.joinToString("\n"))
        }
        File(root, appFile).apply {
            requireNotNull(parentFile).mkdirs()
            writeText("value\n")
        }

        val report = LocalManagementLineBudget.verify(root, OwnedMainSourceScope.scope(root))

        assertEquals(listOf(appFile, newFile), report.inspectedFiles)
        assertTrue(report.violations.single().contains("$newFile: 2000 个物理行"))
    }
}

internal object OwnedMainSourceScope {
    // 第三方 libusb 不受此限，只检查自有 native 目录
    val NATIVE_DIRECTORIES = listOf(
        "modules/native/src/main/cpp/usb/exclusive",
        "modules/native/src/main/cpp/dsp",
        "np-submodule/NeriPlayer-Core/native/dsp"
    )

    fun scope(projectRoot: File): LocalManagementFileScope {
        val modules = File(projectRoot, "gradle/owned-modules.txt").readLines()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .map { "modules/" + it.removePrefix(":").replace(':', '/') }
        return LocalManagementFileScope(
            recursiveDirectories = (listOf("app") + modules).flatMap { module ->
                listOf("java", "kotlin").map { language -> "$module/src/main/$language" }
            },
            requiredFiles = emptyList(),
            uiFilePrefixes = emptyList()
        )
    }
}
