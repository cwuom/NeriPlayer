package moe.ouom.neriplayer.core.download

import java.io.File
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedPipelineRemovalTest {
    @Test
    fun `runtime download managers do not reference the prepared pipeline`() {
        val sourceFiles = listOf(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt",
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/player/download/AudioDownloadManager.kt"
        )
        sourceFiles.forEach { path ->
            val source = if (path.contains("/core/player/download/")) {
                val directory = checkNotNull(projectFile(path).parentFile)
                directory.walkTopDown().filter { it.isFile && it.extension == "kt" }
                    .joinToString("\n") { it.readText() }
            } else {
                sourceFamilyFile(path).readText()
            }
            assertFalse(
                "$path still references the removed prepared pipeline",
                source.contains("PreparedDownloadArtifacts")
            )
        }
    }

    @Test
    fun `production sources do not reference the removed prepared artifact types`() {
        val sourceRoot = locateProjectDirectory()
            .resolve("app/src/main/java")
        val references = sourceRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                file.readText().contains("PreparedDownloadArtifacts")
            }
            .toList()

        assertTrue(
            "removed PreparedDownloadArtifacts types are still referenced: $references",
            references.isEmpty()
        )
    }

    @Test
    fun `production download manager does not persist stable key cancellation markers`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt"
        ).readText()

        assertFalse(
            "new cancellation ownership must stay on download_operation",
            source.contains("markCancelledDownloadKeys") ||
                source.contains("listCancelledDownloadKeys")
        )
    }

    private fun locateProjectDirectory(): File {
        var directory = File(System.getProperty("user.dir") ?: ".")
        var attempts = 0
        while (attempts++ < 5) {
            if (File(directory, "app/src/main/java").isDirectory) return directory
            val parent = directory.parentFile ?: break
            directory = parent
        }
        error("project source directory not found")
    }
}
