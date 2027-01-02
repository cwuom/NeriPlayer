package moe.ouom.neriplayer.data.settings.font

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
    fun `old fonts stay until the new one is saved and then only the new one is left`() = runTest {
        val stale = File(managed, "font_1.ttf").apply { writeText("old") }
        val abandonedCopy = File(managed, "font_2.tmp").apply { writeText("half") }
        val payload = AppFontInspectorTest.buildSfntHeader(0x4F54544F, listOf("CFF ", "head"))
        val source = mockSource(bytes = payload, displayName = "SourceHanSans.otf", size = payload.size.toLong())
        var oldFontsWhenSaving = emptyList<Boolean>()

        val success = import(source) { _, _ ->
            oldFontsWhenSaving = listOf(stale.exists(), abandonedCopy.exists())
        } as AppFontImportResult.Success

        val target = File(success.filePath)
        assertEquals(listOf(true, true), oldFontsWhenSaving)
        assertEquals("SourceHanSans.otf", success.displayName)
        assertEquals(managed.canonicalPath, target.parentFile?.canonicalPath)
        assertTrue(target.name.matches(Regex("""font_\d+_[0-9a-f]{8}\.otf""")))
        assertArrayEquals(payload, target.readBytes())
        assertNotNull(AppFontStorage.resolveManagedFontFile(context, success.filePath))
        assertEquals(listOf(target.name), managedNames())
    }

    @Test
    fun `accepts valid font whose display name contains version dot without file extension`() = runTest {
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val source = mockSource(bytes = payload, displayName = "Source Han Sans v1.2", size = payload.size.toLong())

        val success = import(source) as AppFontImportResult.Success

        assertEquals("Source Han Sans v1.2", success.displayName)
        assertTrue(success.filePath.endsWith(".ttf"))
    }

    @Test
    fun `a second import waits until the first one is saved and cleaned up`() = runBlocking {
        val payloadA = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val payloadB = AppFontInspectorTest.buildSfntHeader(0x4F54544F, listOf("CFF ", "head"))
        val sourceA = mockSource(bytes = payloadA, displayName = "FontA.ttf", size = payloadA.size.toLong())
        val sourceB = mockSource(bytes = payloadB, displayName = "FontB.otf", size = payloadB.size.toLong())
        val save = Gate()
        val secondReadItsFile = CountDownLatch(1)
        var savedPath: String? = null

        val first = async(Dispatchers.Default) {
            import(sourceA) { path, _ ->
                save.pass()
                savedPath = path
            } as AppFontImportResult.Success
        }
        save.reached.await()
        val second = async(Dispatchers.Default) {
            AppFontStorage.importAndPersist(
                context = context,
                sourceUri = sourceB,
                onPersist = { path, _ -> savedPath = path },
                typefaceValidator = { secondReadItsFile.countDown(); true }
            ) as AppFontImportResult.Success
        }

        assertFalse("must not start yet", secondReadItsFile.await(BLOCKED_MS, TimeUnit.MILLISECONDS))
        save.open.complete(Unit)

        val firstFile = File(first.await().filePath)
        val secondFile = File(second.await().filePath)
        assertEquals(secondFile.absolutePath, savedPath)
        assertFalse(firstFile.exists())
        assertArrayEquals(payloadB, secondFile.readBytes())
        assertEquals(listOf(secondFile.name), managedNames())
    }

    @Test
    fun `a reset waits for the running import and then removes its font`() = runBlocking {
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val source = mockSource(bytes = payload, displayName = "FontA.ttf", size = payload.size.toLong())
        val save = Gate()
        val resetStarted = CountDownLatch(1)
        var savedPath: String? = null
        var afterClearCalled = false

        val importJob = async(Dispatchers.Default) {
            import(source) { path, _ ->
                save.pass()
                savedPath = path
            }
        }
        save.reached.await()
        val resetJob = async(Dispatchers.Default) {
            AppFontStorage.resetAndClear(
                context = context,
                onClearPersisted = {
                    resetStarted.countDown()
                    savedPath = null
                },
                onAfterClear = { afterClearCalled = true }
            )
        }

        assertFalse("must not start yet", resetStarted.await(BLOCKED_MS, TimeUnit.MILLISECONDS))
        save.open.complete(Unit)
        importJob.await()
        resetJob.await()

        assertNull(savedPath)
        assertTrue(afterClearCalled)
        assertEquals(emptyList<String>(), managedNames())
    }

    @Test
    fun `leaving the page while the file is copied leaves nothing behind`() = runBlocking {
        val existing = File(managed, "font_existing.ttf").apply { writeText("keep") }
        val firstRead = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val source = mock(Uri::class.java)
        doReturn(object : InputStream() {
            override fun read(): Int = 0

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                firstRead.countDown()
                goOn.await(WAIT_SECONDS, TimeUnit.SECONDS)
                return len
            }
        }).`when`(resolver).openInputStream(source)
        var saved = false

        val job = launch(Dispatchers.Default) { import(source) { _, _ -> saved = true } }
        assertTrue(firstRead.await(WAIT_SECONDS, TimeUnit.SECONDS))
        job.cancel()
        goOn.countDown()
        job.join()

        assertFalse(saved)
        assertEquals(listOf(existing.name), managedNames())
    }

    @Test
    fun `leaving the page while the setting is saved still finishes the change`() = runBlocking {
        File(managed, "font_existing.ttf").writeText("old")
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val source = mockSource(bytes = payload, displayName = "FontA.ttf", size = payload.size.toLong())
        val save = Gate()
        var savedPath: String? = null

        val job = launch(Dispatchers.Default) {
            import(source) { path, _ ->
                save.pass()
                savedPath = path
            }
        }
        save.reached.await()
        job.cancel()
        save.open.complete(Unit)
        job.join()

        assertEquals(listOf(File(savedPath!!).name), managedNames())
    }

    @Test
    fun `a font that cannot be saved is removed and the old one stays`() = runTest {
        val existing = File(managed, "font_existing.ttf").apply { writeText("keep") }
        val payload = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head", "name"))
        val source = mockSource(bytes = payload, displayName = "FontA.ttf", size = payload.size.toLong())
        var rolledBackPath: String? = null

        val result = AppFontStorage.importAndPersist(
            context = context,
            sourceUri = source,
            onPersist = { _, _ -> throw IllegalStateException("disk full") },
            onRollback = { rolledBackPath = it },
            typefaceValidator = { true }
        )

        assertEquals(AppFontImportResult.IoError, result)
        assertNotNull(rolledBackPath)
        assertEquals(listOf(existing.name), managedNames())
    }

    @Test
    fun `copyCapped handles transient zero reads without truncating payload`() = runTest {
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
            import(badExtSource) { _, _ -> error("must not be saved") }
        )

        val hugeMetaSource = mockSource(
            bytes = byteArrayOf(1),
            displayName = "Huge.ttf",
            size = MAX_CUSTOM_FONT_BYTES + 1L
        )
        assertEquals(
            AppFontImportResult.FileTooLarge,
            import(hugeMetaSource) { _, _ -> error("must not be saved") }
        )

        val hugeStreamSource = mock(Uri::class.java).also { uri ->
            doReturn(OversizedZeroInputStream(MAX_CUSTOM_FONT_BYTES + 32L)).`when`(resolver).openInputStream(uri)
        }
        assertEquals(
            AppFontImportResult.FileTooLarge,
            import(hugeStreamSource) { _, _ -> error("must not be saved") }
        )

        val nonFontBytes = mockSource(
            bytes = "not a valid font payload".toByteArray(),
            displayName = "Fake.ttf",
            size = 24L
        )
        assertEquals(
            AppFontImportResult.UnsupportedFormat,
            import(nonFontBytes) { _, _ -> error("must not be saved") }
        )

        val truncatedBytes = mockSource(bytes = "tiny".toByteArray(), displayName = "Tiny.ttf", size = 4L)
        assertEquals(
            AppFontImportResult.InvalidFont,
            import(truncatedBytes) { _, _ -> error("must not be saved") }
        )

        val badEngineSource = mockSource(
            bytes = AppFontInspectorTest.buildSfntHeader(0x00010000, listOf("head")),
            displayName = "Broken.ttf",
            size = 28L
        )
        assertEquals(
            AppFontImportResult.InvalidFont,
            AppFontStorage.importAndPersist(
                context = context,
                sourceUri = badEngineSource,
                onPersist = { _, _ -> error("must not be saved") },
                typefaceValidator = { false }
            )
        )

        val missingStream = mock(Uri::class.java)
        assertEquals(
            AppFontImportResult.IoError,
            import(missingStream) { _, _ -> error("must not be saved") }
        )

        assertEquals(emptyList<String>(), managedNames())
    }

    @Test
    fun `only files inside the managed directory are used or deleted`() = runTest {
        val kept = File(managed, "font_kept.ttf").apply { writeText("k") }
        val outside = temporaryFolder.newFile("outside.ttf").apply { writeText("o") }
        val traversal = File(managed, "../outside.ttf")

        assertNotNull(AppFontStorage.resolveManagedFontFile(context, kept.absolutePath))
        assertNull(AppFontStorage.resolveManagedFontFile(context, outside.absolutePath))
        assertNull(AppFontStorage.resolveManagedFontFile(context, traversal.path))
        assertNull(AppFontStorage.resolveManagedFontFile(context, "  "))

        AppFontStorage.clearAllManagedFonts(context)
        assertFalse(kept.exists())
        assertTrue(outside.exists())
    }

    private suspend fun import(
        source: Uri,
        onPersist: suspend (String, String) -> Unit = { _, _ -> }
    ): AppFontImportResult = AppFontStorage.importAndPersist(
        context = context,
        sourceUri = source,
        onPersist = onPersist,
        typefaceValidator = { true }
    )

    private fun managedNames(): List<String> = managed.list()!!.toList()

    /** 让保存设置停在半路，直到测试放行 */
    private class Gate {
        val reached = CompletableDeferred<Unit>()
        val open = CompletableDeferred<Unit>()

        suspend fun pass() {
            reached.complete(Unit)
            open.await()
        }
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

    private companion object {
        const val WAIT_SECONDS = 10L
        const val BLOCKED_MS = 300L
    }
}
