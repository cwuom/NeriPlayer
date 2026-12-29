package moe.ouom.neriplayer.core.download.storage.backend

import java.io.File
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.projectFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageBackendContractTest {
    @Test
    fun `opaque document id is returned byte for byte`() {
        val documentId = "Primary:Music/Track%2F7"

        assertEquals(documentId, requireOpaqueDocumentId(documentId))
    }

    @Test
    fun `missing document id is a provider contract failure`() {
        assertThrows(IllegalStateException::class.java) {
            requireOpaqueDocumentId(null)
        }
    }

    @Test
    fun `deleting a reference never removes the file directly`() {
        val executor = projectFile("$STORAGE_SOURCES/delete/ManagedDownloadReferenceDeleteExecutor.kt")

        assertEquals(emptyList<String>(), linesMatching(rawFileDelete, executor))
    }

    @Test
    fun `commit writers never open a document for writing themselves`() {
        val committer = projectFile("$STORAGE_SOURCES/commit/ManagedDownloadTreeFileCommitter.kt")
        val sources = checkNotNull(committer.parentFile?.listFiles { file -> file.extension == "kt" })

        assertEquals(emptyList<String>(), sources.flatMap { linesMatching(rawDocumentWrite, it) })
    }

    @Test
    fun `the scans find raw file deletes and raw document writes`() {
        assertTrue(rawFileDelete.containsMatchIn("java.io.File(reference.logicalPath)"))
        assertTrue(rawFileDelete.containsMatchIn("target.delete()"))
        assertFalse(rawFileDelete.containsMatchIn("ManagedDownloadReferenceIo.deleteFileReference(reference.logicalPath)"))
        assertTrue(rawDocumentWrite.containsMatchIn("""context.contentResolver.openOutputStream(uri, "w")"""))
        assertFalse(rawDocumentWrite.containsMatchIn("target.backend.write(target.reference) { output -> }"))
    }

    // 删除和写入文档只能走 StorageBackend 或 ManagedDownloadReferenceIo，它们会把失败分类并留下回收记录
    private val rawFileDelete = Regex("""\bFile\(|\.delete\(\)""")
    private val rawDocumentWrite = Regex("""\bopenOutputStream\(""")

    private fun linesMatching(pattern: Regex, source: File): List<String> =
        source.readLines().mapIndexedNotNull { index, line ->
            "${source.name}:${index + 1}: ${line.trim()}".takeIf { pattern.containsMatchIn(line) }
        }

    private companion object {
        const val STORAGE_SOURCES =
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage"
    }
}
