package moe.ouom.neriplayer.data.settings.font

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class AppFontStorageTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val resolver: ContentResolver = mock(ContentResolver::class.java)
    private lateinit var context: Context
    private lateinit var managed: File

    @Before
    fun setUp() {
        context = mock(Context::class.java).also { ctx ->
            doReturn(resolver).`when`(ctx).contentResolver
            doReturn(temporaryFolder.root).`when`(ctx).filesDir
        }
        managed = File(temporaryFolder.root, "custom_font").apply { mkdirs() }
    }

    @Test
    fun `imports valid font file and replaces previous managed fonts`() = runTest {
        val stale = File(managed, "font_1.ttf").apply { writeText("old") }
        val previous = File(managed, "font_2.otf").apply { writeText("prev") }
        val payload = AppFontInspectorTest.buildSfntHeader(0x4F54544F, listOf("CFF ", "head"))
        val source = mockSource(bytes = payload, displayName = "SourceHanSans.otf", size = payload.size.toLong())

        val result = AppFontStorage.importFromUri(
            context = context,
            sourceUri = source,
            previousPath = previous.absolutePath,
            typefaceValidator = { true }
        )

        assertTrue(result is AppFontImportResult.Success)
        val success = result as AppFontImportResult.Success
        val target = File(success.filePath)
        assertEquals("SourceHanSans.otf", success.displayName)
        assertEquals(managed.canonicalPath, target.parentFile?.canonicalPath)
        assertTrue(target.name.matches(Regex("""font_\d+\.otf""")))
        assertArrayEquals(payload, target.readBytes())
        assertFalse(stale.exists())
        assertFalse(previous.exists())
        assertNotNull(AppFontStorage.resolveManagedFontFile(context, success.filePath))
    }

    @Test
    fun `rejects unsupported extension oversized files invalid headers and failed typeface loads`() = runTest {
        val badExtSource = mockSource(
            bytes = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head")),
            displayName = "collection.ttc",
            size = 100L
        )
        assertEquals(
            AppFontImportResult.UnsupportedFormat,
            AppFontStorage.importFromUri(context, badExtSource, typefaceValidator = { true })
        )

        val hugeMetaSource = mockSource(
            bytes = byteArrayOf(1),
            displayName = "Huge.ttf",
            size = MAX_CUSTOM_FONT_BYTES + 1L
        )
        assertEquals(
            AppFontImportResult.FileTooLarge,
            AppFontStorage.importFromUri(context, hugeMetaSource, typefaceValidator = { true })
        )

        val hugeStreamSource = mock(Uri::class.java).also { uri ->
            doReturn(OversizedZeroInputStream(MAX_CUSTOM_FONT_BYTES + 32L)).`when`(resolver).openInputStream(uri)
        }
        assertEquals(
            AppFontImportResult.FileTooLarge,
            AppFontStorage.importFromUri(context, hugeStreamSource, typefaceValidator = { true })
        )

        val nonFontBytes = mockSource(
            bytes = "not a valid font payload".toByteArray(),
            displayName = "Fake.ttf",
            size = 24L
        )
        assertEquals(
            AppFontImportResult.UnsupportedFormat,
            AppFontStorage.importFromUri(context, nonFontBytes, typefaceValidator = { true })
        )

        val truncatedBytes = mockSource(bytes = "tiny".toByteArray(), displayName = "Tiny.ttf", size = 4L)
        assertEquals(
            AppFontImportResult.InvalidFont,
            AppFontStorage.importFromUri(context, truncatedBytes, typefaceValidator = { true })
        )

        val badEngineSource = mockSource(
            bytes = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head")),
            displayName = "Broken.ttf",
            size = 28L
        )
        assertEquals(
            AppFontImportResult.InvalidFont,
            AppFontStorage.importFromUri(context, badEngineSource, typefaceValidator = { false })
        )

        val missingStream = mock(Uri::class.java)
        assertEquals(
            AppFontImportResult.IoError,
            AppFontStorage.importFromUri(context, missingStream, typefaceValidator = { true })
        )

        assertEquals(emptyList<String>(), managed.list()!!.toList())
    }

    @Test
    fun `deletes and resolves only files inside the managed custom font directory`() = runTest {
        val kept = File(managed, "font_kept.ttf").apply { writeText("k") }
        val removable = File(managed, "font_old.ttf").apply { writeText("r") }
        val outside = temporaryFolder.newFile("outside.ttf").apply { writeText("o") }
        val traversal = File(managed, "../outside.ttf")

        assertNotNull(AppFontStorage.resolveManagedFontFile(context, kept.absolutePath))
        assertNull(AppFontStorage.resolveManagedFontFile(context, outside.absolutePath))
        assertNull(AppFontStorage.resolveManagedFontFile(context, traversal.path))
        assertNull(AppFontStorage.resolveManagedFontFile(context, "  "))

        AppFontStorage.deleteManagedFont(context, kept.absolutePath, keepPath = kept.absolutePath)
        AppFontStorage.deleteManagedFont(context, removable.absolutePath, keepPath = kept.absolutePath)
        AppFontStorage.deleteManagedFont(context, outside.absolutePath)
        AppFontStorage.deleteManagedFont(context, traversal.path)

        assertTrue(kept.exists())
        assertFalse(removable.exists())
        assertTrue(outside.exists())

        AppFontStorage.clearAllManagedFonts(context)
        assertFalse(kept.exists())
        assertTrue(outside.exists())
    }

    private fun mockSource(bytes: ByteArray, displayName: String?, size: Long?): Uri {
        val source = mock(Uri::class.java)
        doReturn(ByteArrayInputStream(bytes)).`when`(resolver).openInputStream(source)
        val cursor = mock(Cursor::class.java)
        doReturn(true).`when`(cursor).moveToFirst()
        doReturn(0).`when`(cursor).getColumnIndex(OpenableColumns.DISPLAY_NAME)
        doReturn(1).`when`(cursor).getColumnIndex(OpenableColumns.SIZE)
        doReturn(displayName == null).`when`(cursor).isNull(0)
        doReturn(size == null).`when`(cursor).isNull(1)
        if (displayName != null) doReturn(displayName).`when`(cursor).getString(0)
        if (size != null) doReturn(size).`when`(cursor).getLong(1)
        doReturn(cursor).`when`(resolver).query(
            eq(source),
            any(Array<String>::class.java),
            isNull<String>(),
            isNull<Array<String>>(),
            isNull<String>()
        )
        return source
    }

    private class OversizedZeroInputStream(private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            remaining--
            return 0
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val count = minOf(len.toLong(), remaining).toInt()
            b.fill(0, off, off + count)
            remaining -= count
            return count
        }
    }
}
