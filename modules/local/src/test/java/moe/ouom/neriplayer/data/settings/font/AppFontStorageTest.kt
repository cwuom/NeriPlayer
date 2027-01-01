package moe.ouom.neriplayer.data.settings.font

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun `imports valid font without deleting previous files until pruned after persistence`() = runTest {
        val stale = File(managed, "font_1.ttf").apply { writeText("old") }
        val previous = File(managed, "font_2.otf").apply { writeText("prev") }
        val payload = AppFontInspectorTest.buildSfntHeader(0x4F54544F, listOf("CFF ", "head"))
        val source = mockSource(bytes = payload, displayName = "SourceHanSans.otf", size = payload.size.toLong())

        val result = AppFontStorage.importFromUri(
            context = context,
            sourceUri = source,
            typefaceValidator = { true }
        )

        assertTrue(result is AppFontImportResult.Success)
        val success = result as AppFontImportResult.Success
        val target = File(success.filePath)
        assertEquals("SourceHanSans.otf", success.displayName)
        assertEquals(managed.canonicalPath, target.parentFile?.canonicalPath)
        assertTrue(target.name.matches(Regex("""font_\d+_[0-9a-f]{8}\.otf""")))
        assertArrayEquals(payload, target.readBytes())
        // 持久化完成前不提前删旧文件
        assertTrue(stale.exists())
        assertTrue(previous.exists())
        assertNotNull(AppFontStorage.resolveManagedFontFile(context, success.filePath))

        AppFontStorage.pruneManagedFontsExcept(
            context = context,
            keepPath = success.filePath,
            extraPreviousPath = previous.absolutePath
        )
        assertTrue(target.exists())
        assertFalse(stale.exists())
        assertFalse(previous.exists())
    }

    @Test
    fun `accepts valid font whose display name contains version dot without file extension`() = runTest {
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val source = mockSource(bytes = payload, displayName = "Source Han Sans v1.2", size = payload.size.toLong())

        val result = AppFontStorage.importFromUri(
            context = context,
            sourceUri = source,
            typefaceValidator = { true }
        )

        assertTrue(result is AppFontImportResult.Success)
        val success = result as AppFontImportResult.Success
        assertEquals("Source Han Sans v1.2", success.displayName)
        assertTrue(success.filePath.endsWith(".ttf"))
    }

    @Test
    fun `serializes concurrent imports into distinct managed files without collision`() = runTest {
        val payloadA = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val payloadB = AppFontInspectorTest.buildSfntHeader(0x4F54544F, listOf("CFF ", "head"))
        val sourceA = mockSource(bytes = payloadA, displayName = "FontA.ttf", size = payloadA.size.toLong())
        val sourceB = mockSource(bytes = payloadB, displayName = "FontB.otf", size = payloadB.size.toLong())

        val results = listOf(
            async { AppFontStorage.importFromUri(context, sourceA, typefaceValidator = { true }) },
            async { AppFontStorage.importFromUri(context, sourceB, typefaceValidator = { true }) }
        ).awaitAll()

        val first = results[0] as AppFontImportResult.Success
        val second = results[1] as AppFontImportResult.Success
        assertNotEquals(first.filePath, second.filePath)
        assertArrayEquals(payloadA, File(first.filePath).readBytes())
        assertArrayEquals(payloadB, File(second.filePath).readBytes())
    }

    @Test
    fun `importAndPersist serializes concurrent imports so final persisted font survives pruning`() = runTest {
        val payloadA = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val payloadB = AppFontInspectorTest.buildSfntHeader(0x4F54544F, listOf("CFF ", "head"))
        val sourceA = mockSource(bytes = payloadA, displayName = "FontA.ttf", size = payloadA.size.toLong())
        val sourceB = mockSource(bytes = payloadB, displayName = "FontB.otf", size = payloadB.size.toLong())
        val firstPersistStarted = CompletableDeferred<Unit>()
        val releaseFirstPersist = CompletableDeferred<Unit>()
        var persistedPath: String? = null
        val order = mutableListOf<String>()

        val firstJob = async {
            AppFontStorage.importAndPersist(
                context = context,
                sourceUri = sourceA,
                readPreviousPath = { persistedPath },
                onPersist = { path, _ ->
                    order += "persistA"
                    firstPersistStarted.complete(Unit)
                    releaseFirstPersist.await()
                    persistedPath = path
                },
                typefaceValidator = { true }
            )
        }
        firstPersistStarted.await()

        val secondJob = async {
            AppFontStorage.importAndPersist(
                context = context,
                sourceUri = sourceB,
                readPreviousPath = { persistedPath },
                onPersist = { path, _ ->
                    order += "persistB"
                    persistedPath = path
                },
                typefaceValidator = { true }
            )
        }
        releaseFirstPersist.complete(Unit)

        val first = firstJob.await() as AppFontImportResult.Success
        val second = secondJob.await() as AppFontImportResult.Success

        assertEquals(listOf("persistA", "persistB"), order)
        assertEquals(second.filePath, persistedPath)
        assertFalse(File(first.filePath).exists())
        assertTrue(File(second.filePath).exists())
        assertArrayEquals(payloadB, File(second.filePath).readBytes())
        assertEquals(listOf(File(second.filePath).name), managed.list()!!.toList())
    }

    @Test
    fun `importAndPersist rolls back promoted file on persistence failure and skips persist on invalid input`() = runTest {
        val existing = File(managed, "font_existing.ttf").apply { writeText("keep") }
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val source = mockSource(bytes = payload, displayName = "FontA.ttf", size = payload.size.toLong())
        var rolledBackPath: String? = null

        val failedResult = AppFontStorage.importAndPersist(
            context = context,
            sourceUri = source,
            readPreviousPath = { existing.absolutePath },
            onPersist = { _, _ -> throw IllegalStateException("disk full") },
            onRollback = { rolledBackPath = it },
            typefaceValidator = { true }
        )

        assertEquals(AppFontImportResult.IoError, failedResult)
        assertNotNull(rolledBackPath)
        assertFalse(File(rolledBackPath!!).exists())
        assertTrue(existing.exists())

        var persistCalled = false
        val badExtSource = mockSource(bytes = payload, displayName = "collection.ttc", size = payload.size.toLong())
        val rejected = AppFontStorage.importAndPersist(
            context = context,
            sourceUri = badExtSource,
            onPersist = { _, _ -> persistCalled = true },
            typefaceValidator = { true }
        )
        assertEquals(AppFontImportResult.UnsupportedFormat, rejected)
        assertFalse(persistCalled)
    }

    @Test
    fun `resetAndClear serializes with importAndPersist and leaves storage matching persisted state`() = runTest {
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val source = mockSource(bytes = payload, displayName = "FontA.ttf", size = payload.size.toLong())
        val persistStarted = CompletableDeferred<Unit>()
        val releasePersist = CompletableDeferred<Unit>()
        var persistedPath: String? = null
        var afterClearCalled = false

        val importJob = async {
            AppFontStorage.importAndPersist(
                context = context,
                sourceUri = source,
                readPreviousPath = { persistedPath },
                onPersist = { path, _ ->
                    persistStarted.complete(Unit)
                    releasePersist.await()
                    persistedPath = path
                },
                typefaceValidator = { true }
            )
        }
        persistStarted.await()

        val resetJob = async {
            AppFontStorage.resetAndClear(
                context = context,
                readPreviousPath = { persistedPath },
                onClearPersisted = { persistedPath = null },
                onAfterClear = { afterClearCalled = true }
            )
        }
        releasePersist.complete(Unit)

        importJob.await()
        resetJob.await()

        assertNull(persistedPath)
        assertTrue(afterClearCalled)
        assertEquals(emptyList<String>(), managed.list()!!.toList())
    }

    @Test
    fun `copyCapped handles transient zero reads without truncating payload`() {
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val target = File(managed, "zero_read.ttf")

        val error = AppFontStorage.copyCapped(TransientZeroInputStream(payload), target)

        assertNull(error)
        assertArrayEquals(payload, target.readBytes())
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

    private class TransientZeroInputStream(private val data: ByteArray) : InputStream() {
        private var pos = 0
        private var returnedZero = false

        override fun read(): Int {
            if (pos >= data.size) return -1
            return data[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= data.size) return -1
            if (!returnedZero) {
                returnedZero = true
                return 0
            }
            val count = minOf(len, 4, data.size - pos)
            System.arraycopy(data, pos, b, off, count)
            pos += count
            return count
        }
    }
}
