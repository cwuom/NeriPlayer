package moe.ouom.neriplayer.core.download.storage.metadata

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ManagedDownloadCoverAssetStoreTest {
    private val resolver = mock(ContentResolver::class.java)
    private val coverUri = Uri.parse("content://covers/document/cover")

    private fun onCoverQuery(query: () -> Cursor) {
        doAnswer { query() }.`when`(resolver).query(any<Uri>() ?: coverUri, any(), any(), any(), any())
    }

    private suspend fun materializationFailure(): Throwable? {
        val cache = Files.createTempDirectory("cover-spool").toFile()
        val context = mock(Context::class.java)
        `when`(context.contentResolver).thenReturn(resolver)
        `when`(context.cacheDir).thenReturn(cache)
        try {
            val result = runCatching { ManagedDownloadCoverAssetStore.materialize(context, coverUri.toString()) }
            assertTrue(cache.listFiles()!!.isEmpty())
            return result.exceptionOrNull()
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun `cover materialization reports revoked document permission`() = runBlocking {
        onCoverQuery { throw SecurityException("revoked") }

        assertTrue(materializationFailure() is SecurityException)
    }

    @Test
    fun `cover materialization propagates a failed provider query`() = runBlocking {
        val failure = IOException("provider unavailable")
        onCoverQuery { throw failure }

        assertSame(failure, materializationFailure()?.let { it.cause ?: it })
    }

    @Test
    fun `cover materialization propagates stream failures and removes the temporary copy`() = runBlocking {
        val failure = IOException("cannot open cover")
        onCoverQuery {
            MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)).apply {
                addRow(arrayOf("cover", "cover.jpg"))
            }
        }
        doAnswer { throw failure }.`when`(resolver).openInputStream(coverUri)

        assertSame(failure, materializationFailure()?.let { it.cause ?: it })
    }

    @Test
    fun `source probe confirms missing files without treating existing sources as missing`() = runBlocking {
        val directory = Files.createTempDirectory("neriplayer-cover-source").toFile()
        val source = directory.resolve("cover.jpg")
        val context = mock(Context::class.java)
        try {
            assertTrue(ManagedDownloadCoverAssetStore.isSourceMissing(context, source.absolutePath))
            source.writeBytes(byteArrayOf())
            assertFalse(ManagedDownloadCoverAssetStore.isSourceMissing(context, source.absolutePath))
            assertTrue(ManagedDownloadCoverAssetStore.isSourceEmpty(context, source.absolutePath))
            source.writeBytes("cover-bytes".toByteArray())
            assertFalse(ManagedDownloadCoverAssetStore.isSourceMissing(context, source.absolutePath))
            assertFalse(ManagedDownloadCoverAssetStore.isSourceEmpty(context, source.absolutePath))
            assertTrue(source.isFile)
        } finally {
            source.delete()
            directory.delete()
        }
    }

    @Test
    fun `source cover exactly at 16 MiB is accepted while the next byte is rejected`() = runBlocking {
        val exact = Files.createTempFile("neriplayer-cover-exact", ".bin").toFile()
        val oversized = Files.createTempFile("neriplayer-cover-oversized", ".bin").toFile()
        try {
            exact.outputStream().use { output ->
                output.write(ByteArray(MAX_SOURCE_COVER_BYTES.toInt()))
            }
            oversized.outputStream().use { output ->
                output.write(ByteArray(MAX_SOURCE_COVER_BYTES.toInt() + 1))
            }
            val context = mock(Context::class.java)
            assertTrue(
                ManagedDownloadCoverAssetStore.inspect(
                    context = context,
                    reference = exact.toURI().toString()
                ) != null
            )
            val failure = runCatching {
                ManagedDownloadCoverAssetStore.inspect(
                    context = context,
                    reference = oversized.toURI().toString()
                )
            }.exceptionOrNull()
            assertTrue(failure is CoverSourceTooLargeException)
        } finally {
            exact.delete()
            oversized.delete()
        }
    }

    @Test
    fun `cover asset hash is stable sha256`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ManagedDownloadCoverAssetStore.sha256("abc".toByteArray())
        )
    }

    @Test
    fun `ordinary materialization reuses source without content addressed fallback`() {
        assertNull(
            ManagedDownloadCoverAssetStore.selectTargetFileName(
                sourceDisplayName = "Artist - Song-12345678.jpg",
                preferredFileName = null
            )
        )
    }

    @Test
    fun `preferred readable name is reused or selected without hash fallback`() {
        val readableName = "Artist - Song-12345678.jpg"

        assertNull(
            ManagedDownloadCoverAssetStore.selectTargetFileName(
                sourceDisplayName = readableName,
                preferredFileName = readableName
            )
        )
        assertEquals(
            readableName,
            ManagedDownloadCoverAssetStore.selectTargetFileName(
                sourceDisplayName = "legacy.jpg",
                preferredFileName = readableName
            )
        )
    }

    @Test
    fun `legacy materialization uses readable name and short hash`() {
        val hash = ManagedDownloadCoverAssetStore.sha256("abc".toByteArray())

        assertEquals(
            "legacy-${hash.take(8)}.jpg",
            ManagedDownloadCoverAssetStore.buildLegacyReadableFileName(
                sourceDisplayName = "legacy.jpg",
                assetHash = hash,
                extension = "jpg"
            )
        )
        assertEquals(
            "cover-${hash.take(8)}.jpg",
            ManagedDownloadCoverAssetStore.buildLegacyReadableFileName(
                sourceDisplayName = "$hash.jpg",
                assetHash = hash,
                extension = "jpg"
            )
        )
    }

    @Test
    fun `materialized cover preserves the source encoding instead of the jpg default`() {
        assertEquals(
            ManagedDownloadCoverAssetStore.CoverEncoding("png", "image/png"),
            ManagedDownloadCoverAssetStore.resolveCoverEncoding(
                sourceDisplayName = "cover.png",
                detectedMimeType = "image/png",
                fallbackExtension = "jpg",
                fallbackMimeType = "image/jpeg"
            )
        )
        assertEquals(
            "Artist-Song.webp",
            ManagedDownloadCoverAssetStore.replaceCoverFileExtension(
                fileName = "Artist-Song.jpg",
                extension = "webp"
            )
        )
    }

    @Test
    fun `legacy readable cover filename stays within the managed filename limit`() {
        val name = ManagedDownloadCoverAssetStore.buildLegacyReadableFileName(
            sourceDisplayName = "封面".repeat(100) + ".png",
            assetHash = "a".repeat(64),
            extension = "png"
        )

        assertTrue(name.endsWith(".png"))
        assertTrue(name.toByteArray(Charsets.UTF_8).size <= 128)
    }

    @Test
    fun `inspection fingerprints a local cover without changing its reference`() = runBlocking {
        val file = Files.createTempFile("neriplayer-cover-inspect", ".jpg").toFile()
        try {
            file.writeBytes("cover-bytes".toByteArray())

            val inspected = ManagedDownloadCoverAssetStore.inspect(
                context = mock(Context::class.java),
                reference = file.toURI().toString()
            )

            assertEquals(file.toURI().toString(), inspected?.reference)
            assertEquals(file.name, inspected?.fileName)
            assertEquals(
                ManagedDownloadCoverAssetStore.sha256("cover-bytes".toByteArray()),
                inspected?.assetHash
            )
        } finally {
            file.delete()
        }
    }

}
