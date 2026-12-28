package moe.ouom.neriplayer.core.download

import android.content.ContentResolver
import android.content.Context
import java.io.FileNotFoundException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.storage.backend.SafStorageBackend
import moe.ouom.neriplayer.data.model.download.storage.StorageLookupResult
import moe.ouom.neriplayer.data.model.download.storage.StorageReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class ManagedDownloadStorageTypedReadCharacterizationTest {

    @Test
    fun `migration entry reader uses typed backend instead of raw resolver stream`() {
        val source = readSource()
        val reader = methodBody(source, "readStoredEntryForMigration")

        assertFalse(
            "migration reads must not bypass StorageBackend with ContentResolver",
            reader.contains("contentResolver.openInputStream")
        )
        assertTrue(
            "migration reads must delegate to the typed backend result path",
            reader.contains("readPreservingBlockFailure")
        )
        assertFalse(
            "migration reads must not stage the whole file in cache",
            reader.contains("File.createTempFile") || reader.contains("runBlocking")
        )
    }

    @Test
    fun `SAF promote fallback copies through typed backend`() {
        val source = readSource()
        val promote = methodBody(source, "finishTreeAudioPromotion")
        val safCopy = methodBody(source, "copyPendingTreeAudioWithoutReplacing")

        assertFalse(
            "SAF promote fallback must not open pending bytes through raw resolver",
            safCopy.contains("contentResolver.openInputStream")
        )
        assertTrue(
            "SAF promote fallback must use the backend read operation",
            safCopy.contains("backend.read")
        )
        assertTrue(promote.contains("copyPendingTreeAudioWithoutReplacing"))
        assertFalse(
            "SAF promote existence checks must use typed stat, not DocumentFile.isFile",
            safCopy.contains("DocumentFile.fromSingleUri") || safCopy.contains("it.isFile")
        )
    }

    @Test
    fun `SAF promotion keeps suspend calls off runBlocking bridges`() {
        val source = readSource()
        val promotion = methodBody(
            moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver
                .projectFile("modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/operation/content/ManagedDownloadStorageAudioPromotion.kt")
                .readText(),
            "promotePendingAudio"
        )
        val completion = methodBody(source, "finishTreeAudioPromotion")
        val safCopy = methodBody(source, "copyPendingTreeAudioWithoutReplacing")

        assertFalse(
            "suspend SAF promotion must not block an IO worker through runBlocking",
            promotion.contains("runBlocking") || completion.contains("runBlocking") || safCopy.contains("runBlocking")
        )
        assertTrue(
            "SAF promotion must use the typed suspend read operation",
            safCopy.contains("backend.read(StorageReference.SafRef(pending.uri))")
        )
    }

    @Test
    fun `managed SAF rename is delegated to the typed backend`() {
        val source = readSource()
        val rename = methodBody(source, "renameTreeDocumentWithoutReplacing")

        assertFalse(
            "managed storage must not call DocumentsContract.renameDocument directly",
            rename.contains("DocumentsContract.renameDocument")
        )
        assertTrue(
            "managed storage rename must consume the backend returned reference",
            rename.contains("backend.rename")
        )
    }

    @Test
    fun `typed migration reader streams without creating a cache file`() {
        val sourceDirectory = Files.createTempDirectory("neriplayer-typed-reader").toFile()
        val cacheDirectory = File(sourceDirectory, "cache").apply { mkdirs() }
        val sourceFile = File(sourceDirectory, "song.mp3").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val context = mock(Context::class.java)
        `when`(context.cacheDir).thenReturn(cacheDirectory)
        val entry = StoredEntry(
            name = sourceFile.name,
            reference = sourceFile.absolutePath,
            mediaUri = sourceFile.toURI().toString(),
            localFilePath = sourceFile.absolutePath,
            sizeBytes = sourceFile.length(),
            lastModifiedMs = sourceFile.lastModified()
        )
        try {
            val lookup: StorageLookupResult<Result<ByteArray>> = runBlocking {
                ManagedDownloadStorage.readStoredEntryForMigration(context, entry) { input ->
                    assertTrue(cacheDirectory.listFiles().orEmpty().isEmpty())
                    input.readBytes()
                }
            }
            val result = lookup as StorageLookupResult.Found<Result<ByteArray>>
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), result.value.getOrThrow())
            assertTrue(cacheDirectory.listFiles().orEmpty().isEmpty())
        } finally {
            sourceDirectory.deleteRecursively()
        }
    }

    @Test
    fun `migration keeps the consumer exception separate from storage failures`() = runBlocking {
        val file = Files.createTempFile("migration-source", ".mp3").toFile()
        try {
            file.writeBytes(byteArrayOf(42))
            val entry = StoredEntry(file.name, file.absolutePath, file.toURI().toString(),
                file.absolutePath, file.length(), file.lastModified())
            val failure = IOException("destination full")
            val lookup = ManagedDownloadStorage.readStoredEntryForMigration<Unit>(
                mock(Context::class.java), entry
            ) { input ->
                assertEquals(42, input.read())
                throw failure
            }

            val found = lookup as StorageLookupResult.Found<Result<Unit>>
            assertSame(failure, found.value.exceptionOrNull())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `typed migration reader preserves arbitrary SAF provider failures`() {
        val cacheDirectory = Files.createTempDirectory("neriplayer-typed-reader-cache").toFile()
        val error = FileNotFoundException("provider temporarily unavailable")
        val context = mock(Context::class.java)
        val resolver = mock(ContentResolver::class.java)
        `when`(context.cacheDir).thenReturn(cacheDirectory)
        `when`(context.contentResolver).thenReturn(resolver)
        doAnswer { throw error }.`when`(resolver).query(any(), any(), any(), any(), any())
        try {
            val result = runBlocking {
                SafStorageBackend(context).read(
                    StorageReference.SafRef(mock(android.net.Uri::class.java))
                ) { it.readBytes() }
            }
            assertTrue(result is StorageLookupResult.ProviderFailure)
            assertEquals(error, (result as StorageLookupResult.ProviderFailure).error)
        } finally {
            cacheDirectory.deleteRecursively()
        }
    }

    @Test
    fun `text reader does not promote a missing sidecar to root provider failure`() {
        val source = readSource()
        val reader = methodBody(source, "readTextInternalSuspending")

        assertTrue(
            "missing SAF child must be treated as an absent optional sidecar",
            reader.contains("ManagedDownloadReferenceIo.isMissingDocumentFailure")
        )
        assertTrue(
            "arbitrary provider failures must retain the root failure signal",
            reader.contains("ManagedDownloadRootProviderException(reference, result.error)")
        )
    }

    private fun readSource(): String {
        val relativePath =
            "src/main/java/moe/ouom/neriplayer/core/download/ManagedDownloadStorage.kt"
        val candidate = sequenceOf(
            File(relativePath),
            File("../$relativePath"),
            File("../../$relativePath")
        ).firstOrNull(File::isFile)
            ?: throw IllegalStateException("source file not found: $relativePath")
        return moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver
            .resolve(candidate)
            .readText()
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
