package moe.ouom.neriplayer.ui.component.lyrics

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** 系统文件选择器交出文件以后，把歌词写进去这一步 */
@RunWith(AndroidJUnit4::class)
class LyricLrcExportWriteTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error -> uncaught += error }
    )
    private lateinit var file: File
    private lateinit var provider: OneDocumentProvider
    private lateinit var downloads: DownloadsProvider

    @Before
    fun insertDocument() {
        file = temporary.newFile("song.lrc")
        provider = OneDocumentProvider.insert(context, file)
        downloads = Robolectric.buildContentProvider(DownloadsProvider::class.java).create("media").get()
            .also { it.directory = temporary.newFolder("Download") }
    }

    @After
    fun cleanUp() {
        scope.cancel()
        copyDirectories().forEach(File::deleteRecursively)
    }

    private fun export(lyrics: String?): Boolean = exportResult(lyrics).succeeded

    private fun exportMessages(lyrics: String): List<String> = exportResult(lyrics).messages(context.resources)

    private fun savedTo(path: String) = context.getString(CoreCommonR.string.lyric_export_original_saved, path)

    private val exported get() = context.getString(CoreCommonR.string.lyric_export_success)
    private val failed get() = context.getString(CoreCommonR.string.lyric_export_failed)
    private val stillWaiting get() = context.getString(CoreCommonR.string.lyric_export_original_kept)

    /** 没有 [lyrics] 时相当于等待期间缓存被系统清掉了 */
    private fun exportResult(lyrics: String?): LyricLrcWriteResult = runBlocking {
        val coordinator = LyricLrcExportWriteCoordinator(scope)
        if (lyrics != null) assertTrue(coordinator.stagePayload(REQUEST, context, lyrics))
        coordinator.startWrite(OWNER, REQUEST, context, OneDocumentProvider.uri, onSuccess = null)
        withTimeout(10_000) {
            val result = coordinator.stateFlow().mapNotNull { it[OWNER]?.result }.first()
            scope.coroutineContext.job.children.toList().joinAll()
            result
        }
    }

    private fun copyDirectories() =
        listOf(File(context.cacheDir, "lyric_lrc_export"), File(context.noBackupFilesDir, "lyric_lrc_originals"))

    private fun cached(): List<String> = copyDirectories().flatMap { it.list().orEmpty().toList() }

    @Test
    fun `a longer file is replaced completely`() {
        file.writeText("[00:01.00]a much longer lyric from before")

        assertTrue(export("[00:01.00]new"))

        assertEquals("[00:01.00]new", file.readText())
        assertEquals("no copies are left behind", emptyList<String>(), cached())
    }

    @Test
    fun `an unexpected error of the document provider only fails the export`() {
        provider.open = { throw IllegalStateException("the provider is not ready") }

        assertFalse(export("[00:01.00]new"))

        assertEquals(emptyList<Throwable>(), uncaught)
        assertFalse("the empty document made by the picker stays behind", file.exists())
    }

    @Test
    fun `an existing file that cannot be opened keeps its content`() {
        file.writeText("old lyrics")
        provider.open = { throw FileNotFoundException("offline") }

        assertFalse(export("[00:01.00]new"))

        assertEquals("old lyrics", file.readText())
    }

    @Test
    fun `an existing file is not deleted when writing it breaks off`() {
        file.writeText("old lyrics")
        provider.open = { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }

        assertFalse(export("[00:01.00]new"))

        assertEquals("old lyrics", file.readText())
    }

    /** 存储满了、存储卡松了：文件已经清空，新的只写进去一点 */
    private fun breakOff(): ParcelFileDescriptor {
        file.writeText("[00:0")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun breaksOffOnce(): () -> ParcelFileDescriptor {
        var broken = false
        return {
            if (broken) ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode("wt")) else {
                broken = true
                breakOff()
            }
        }
    }

    @Test
    fun `an existing file gets its old lyrics back when writing breaks off halfway`() {
        val old = "[00:01.00]old lyrics\n".repeat(20_000)
        file.writeText(old)
        val open = breaksOffOnce()
        provider.open = { open() }

        assertFalse(export("[00:01.00]new"))

        assertEquals(old, file.readText())
        assertEquals("no copies are left behind", emptyList<String>(), cached())
    }

    @Test
    fun `old lyrics that cannot be put back are saved to the Downloads folder`() {
        val old = "[00:01.00]old lyrics\n".repeat(20_000)
        file.writeText(old)
        provider.open = { breakOff() }

        val messages = exportMessages("[00:01.00]new")

        assertEquals(mapOf("song.lrc" to old), downloads.saved())
        assertEquals(listOf(failed, savedTo("Download/song.lrc")), messages)
        assertEquals("no copies are left behind", emptyList<String>(), cached())
    }

    @Test
    fun `old lyrics wait in the app until the Downloads folder has room for them`() {
        val working = provider.open
        file.writeText("old lyrics")
        provider.open = { breakOff() }
        downloads.hasRoomFor = { false }

        assertEquals(listOf(failed, stillWaiting), exportMessages("[00:01.00]new"))
        assertEquals(emptyMap<String, String>(), downloads.saved())

        provider.open = working
        assertEquals("exporting works, but there is still no room", listOf(exported, stillWaiting), exportMessages("[00:01.00]new"))

        downloads.hasRoomFor = { true }
        assertEquals(listOf(exported, savedTo("Download/song.lrc")), exportMessages("[00:01.00]new"))

        assertEquals(mapOf("song.lrc" to "old lyrics"), downloads.saved())
        assertEquals("[00:01.00]new", file.readText())
        assertEquals("no copies are left behind", emptyList<String>(), cached())
    }

    /** 写是写进去了，可系统没有把它公开出来，过几天还会删掉 */
    @Test
    fun `old lyrics stay in the app when the file in the Downloads folder never becomes visible`() {
        val working = provider.open
        file.writeText("old lyrics")
        provider.open = { breakOff() }
        downloads.publishes = false

        assertFalse(export("[00:01.00]new"))
        assertEquals(emptyMap<String, String>(), downloads.saved())

        downloads.publishes = true
        provider.open = working
        assertTrue(export("[00:01.00]new"))

        assertEquals(mapOf("song.lrc" to "old lyrics"), downloads.saved())
    }

    @Test
    fun `old lyrics of an export the system killed halfway come back with the next export`() {
        leaveBehind("song.lrc")

        assertEquals(listOf(exported, savedTo("Download/song.lrc")), exportMessages("[00:01.00]new"))

        assertEquals(mapOf("song.lrc" to "old lyrics"), downloads.saved())
    }

    @Test
    fun `old lyrics that fit are saved and announced even when others have to wait`() {
        leaveBehind("small.lrc")
        leaveBehind("big.lrc")
        downloads.hasRoomFor = { it != "big.lrc" }

        assertEquals(listOf(exported, savedTo("Download/small.lrc"), stillWaiting), exportMessages("[00:01.00]new"))

        downloads.hasRoomFor = { true }
        assertEquals(listOf(exported, savedTo("Download/big.lrc")), exportMessages("[00:01.00]new"))
        assertEquals(setOf("small.lrc", "big.lrc"), downloads.saved().keys)
    }

    /** 上次导出到一半应用就被关掉了，留下的那一份 */
    private fun leaveBehind(name: String) {
        val entry = File(copyDirectories().last(), name.hashCode().toString()).apply { mkdirs() }
        File(entry, name).writeText("old lyrics")
    }

    @Test
    fun `an existing file is not touched when no copy of it can be kept`() {
        file.writeText("old lyrics")
        provider.read = { throw FileNotFoundException("offline") }

        assertEquals(listOf(context.getString(CoreCommonR.string.lyric_export_not_overwritten)), exportMessages("[00:01.00]new"))

        assertEquals("old lyrics", file.readText())
    }

    @Test
    fun `an existing file is not touched when only a part of it can be read`() {
        file.writeText("old lyrics")
        val part = temporary.newFile("part").apply { writeText("old") }
        provider.read = { ParcelFileDescriptor.open(part, ParcelFileDescriptor.MODE_READ_ONLY) }

        assertFalse(export("[00:01.00]new"))

        assertEquals("old lyrics", file.readText())
        assertEquals("no copies are left behind", emptyList<String>(), cached())
    }

    /** 大小不说，内容又读不出来，写到一半断掉就再也找不回来了 */
    @Test
    fun `an old file of unknown size that cannot be read is not emptied`() {
        file.writeText("old lyrics")
        provider.tellsSize = false
        provider.modified = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        provider.read = { throw FileNotFoundException("offline") }
        provider.open = { breakOff() }

        assertFalse(export("[00:01.00]new"))

        assertEquals("old lyrics", file.readText())
    }

    @Test
    fun `an existing file stays when the lyrics to save are gone`() {
        file.writeText("old lyrics")

        assertFalse(export(lyrics = null))

        assertEquals("old lyrics", file.readText())
    }

    @Test
    fun `a document of unknown size is not taken for an empty one`() {
        provider.tellsSize = false
        provider.open = { throw FileNotFoundException("offline") }

        assertFalse(export("[00:01.00]new"))

        assertTrue(file.exists())
    }

    /** 有的网盘对刚建好的文件既不说大小，也没有内容可读 */
    @Test
    fun `a new document that can only be written gets the lyrics`() {
        provider.tellsSize = false
        provider.read = { throw FileNotFoundException("not uploaded yet") }

        assertTrue(export("[00:01.00]new"))

        assertEquals("[00:01.00]new", file.readText())
    }

    /** 网盘的钟比手机慢一点，刚建好的文件看起来就像选择器打开之前的 */
    @Test
    fun `a new document gets the lyrics when the cloud's clock is a little behind`() {
        provider.tellsSize = false
        provider.modified = System.currentTimeMillis() - 60_000L
        provider.read = { throw FileNotFoundException("not uploaded yet") }

        assertTrue(export("[00:01.00]new"))

        assertEquals("[00:01.00]new", file.readText())
    }

    @Test
    fun `a half written document is removed`() {
        provider.open = {
            it.writeText("[00:0")
            ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        assertFalse(export("[00:01.00]new"))

        assertFalse(file.exists())
    }

    /** 页面的线程要自己一步步往下走，这样才能停在“缓存已经写好、页面还没有接着做”的那一刻 */
    @Test
    fun `closing the page while the lyrics are being prepared leaves nothing in the cache`() = runBlocking {
        val steps = Channel<Runnable>(Channel.UNLIMITED)
        val page = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                steps.trySend(block)
            }
        }
        // 缓存要是在页面停下来之前就写好了，页面会直接往下走，没有“还没接着做”的那一刻。所以等它停下再开始写
        val paused = CountDownLatch(1)
        val storage = object : ContextWrapper(context) {
            override fun getCacheDir(): File {
                check(paused.await(10, TimeUnit.SECONDS)) { "the page never stopped to wait" }
                return super.getCacheDir()
            }
        }
        val coordinator = LyricLrcExportWriteCoordinator(scope)
        val exporting = launch(page, CoroutineStart.UNDISPATCHED) {
            coordinator.stagePayload(REQUEST, storage, "[00:01.00]new")
        }
        paused.countDown()
        val next = withTimeout(10_000) { steps.receive() }
        assertEquals(listOf("$REQUEST.lrc"), cached())

        exporting.cancel()
        next.run()
        exporting.join()
        scope.coroutineContext.job.children.toList().joinAll()

        assertEquals(emptyList<String>(), cached())
    }

    private companion object {
        const val OWNER = "player"
        const val REQUEST = "0a1b"
    }
}

/** 系统的「下载」 */
internal class DownloadsProvider : ContentProvider() {
    lateinit var directory: File
    var hasRoomFor: (String) -> Boolean = { true }
    var publishes = true
    private val names = mutableMapOf<Long, String>()
    private val pending = mutableSetOf<Long>()

    /** 别的应用看得到的文件和内容，还没有写完的看不到 */
    fun saved(): Map<String, String> = names.filterKeys { it !in pending }.values.associateWith { File(directory, it).readText() }

    override fun onCreate() = true

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        check(uri == MediaStore.Downloads.EXTERNAL_CONTENT_URI) { uri }
        val id = names.size + 1L
        names[id] = requireNotNull(values).getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
        if (values.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1) pending += id
        return ContentUris.withAppendedId(uri, id)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = names.getValue(ContentUris.parseId(uri))
        if (!hasRoomFor(name)) throw FileNotFoundException("no space left")
        val target = File(directory, name)
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode("wt"))
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        if (!publishes) return 0
        if (values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 0) pending -= ContentUris.parseId(uri)
        return 1
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        names -= ContentUris.parseId(uri)
        return 1
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor = MatrixCursor(arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)).apply {
        addRow(arrayOf(names[ContentUris.parseId(uri)]))
    }

    override fun getType(uri: Uri): String = "application/octet-stream"
}

/** 只有一个文件的文档提供方 */
internal class OneDocumentProvider : ContentProvider() {
    lateinit var file: File
    var tellsSize = true
    var modified: Long? = null
    var open: (File) -> ParcelFileDescriptor = {
        ParcelFileDescriptor.open(it, ParcelFileDescriptor.parseMode("wt"))
    }
    var read: (File) -> ParcelFileDescriptor = { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = if (mode == "r") read(file) else open(file)

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor = MatrixCursor(
        arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, OpenableColumns.DISPLAY_NAME)
    ).apply {
        addRow(arrayOf<Any?>(if (tellsSize) file.length() else null, modified, file.name))
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        check(method == "android:deleteDocument") { method }
        check(file.delete())
        return null
    }

    override fun getType(uri: Uri): String = "application/octet-stream"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        private const val AUTHORITY = "moe.ouom.neriplayer.test.lrc.documents"
        val uri: Uri = DocumentsContract.buildDocumentUri(AUTHORITY, "song.lrc")

        fun insert(context: Application, file: File): OneDocumentProvider {
            val info = ProviderInfo().apply {
                name = OneDocumentProvider::class.java.name
                packageName = context.packageName
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = Manifest.permission.MANAGE_DOCUMENTS
                writePermission = Manifest.permission.MANAGE_DOCUMENTS
            }
            shadowOf(context.packageManager).apply {
                addOrUpdateProvider(info)
                addIntentFilterForProvider(
                    ComponentName(info.packageName, info.name), IntentFilter(DocumentsContract.PROVIDER_INTERFACE)
                )
            }
            return Robolectric.buildContentProvider(OneDocumentProvider::class.java).create(info).get()
                .also { it.file = file }
        }
    }
}
