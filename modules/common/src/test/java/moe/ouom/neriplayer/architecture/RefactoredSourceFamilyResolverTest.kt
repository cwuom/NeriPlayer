package moe.ouom.neriplayer.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RefactoredSourceFamilyResolverTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `collects only declared nested implementation directories`() {
        val globalRoot = write("GlobalDownloadManager.kt", "global_root_marker")
        write("manager/runtime/GlobalDownloadManagerRuntime.kt", "global_nested_marker")
        write("storage/commit/GlobalDownloadManagerCommitWriter.kt", "global_unrelated_marker")

        val storageRoot = write("ManagedDownloadStorage.kt", "storage_root_marker")
        write("storage/facade/ManagedDownloadStorageFacadeSetup.kt", "storage_facade_marker")
        write("storage/operation/ManagedDownloadStorageRecovery.kt", "storage_operation_marker")
        write("storage/commit/ManagedDownloadStorageCommitWriter.kt", "storage_unrelated_marker")

        val globalSource = RefactoredSourceFamilyResolver.resolve(globalRoot).readText()
        assertTrue(globalSource.contains("global_root_marker"))
        assertTrue(globalSource.contains("global_nested_marker"))
        assertFalse(globalSource.contains("global_unrelated_marker"))

        val storageSource = RefactoredSourceFamilyResolver.resolve(storageRoot).readText()
        assertTrue(storageSource.contains("storage_root_marker"))
        assertTrue(storageSource.contains("storage_facade_marker"))
        assertTrue(storageSource.contains("storage_operation_marker"))
        assertFalse(storageSource.contains("storage_unrelated_marker"))
    }

    @Test
    fun `project lookups search upward from the working directory`() {
        write("project/sub/GlobalDownloadManager.kt", "root_marker")
        write("project/sub/GlobalDownloadManagerRuntime.kt", "family_marker")
        val plain = write("project/sub/Plain.kt", "plain_marker")
        val workingDirectory = File(temporaryFolder.root, "project/module").apply { mkdirs() }
        val previous = System.getProperty("user.dir")
        try {
            System.setProperty("user.dir", workingDirectory.path)
            assertEquals(plain.canonicalFile, RefactoredSourceFamilyResolver.projectFile("sub/Plain.kt").canonicalFile)
            assertEquals("plain_marker", RefactoredSourceFamilyResolver.sourceFamilyFile("sub/Plain.kt").readText())
            val family = RefactoredSourceFamilyResolver.sourceFamilyFile("sub/GlobalDownloadManager.kt").readText()
            assertTrue(family.contains("root_marker"))
            assertTrue(family.contains("family_marker"))
        } finally {
            System.setProperty("user.dir", previous)
        }
    }

    private fun write(relativePath: String, content: String): File {
        val file = File(temporaryFolder.root, relativePath)
        file.parentFile?.mkdirs()
        file.writeText(content)
        return file
    }

    @Test
    fun `download facade includes declared responsibility directories only`() {
        val root = write("AudioDownloadManager.kt", "download_root_marker")
        for (directory in listOf("facade", "runtime", "network", "sidecar")) {
            write("$directory/AudioDownloadManagerImplementation.kt", "${directory}_marker")
        }
        write("transfer/AudioDownloadManagerUnrelated.kt", "unrelated_marker")
        val source = RefactoredSourceFamilyResolver.resolve(root).readText()
        assertTrue(source.contains("download_root_marker"))
        for (directory in listOf("facade", "runtime", "network", "sidecar")) {
            assertTrue(source.contains("${directory}_marker"))
        }
        assertFalse(source.contains("unrelated_marker"))
    }
}
