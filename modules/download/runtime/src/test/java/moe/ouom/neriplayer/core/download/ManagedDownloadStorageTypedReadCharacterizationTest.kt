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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class ManagedDownloadStorageTypedReadCharacterizationTest {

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
}
