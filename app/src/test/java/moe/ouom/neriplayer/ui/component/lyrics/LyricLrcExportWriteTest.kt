package moe.ouom.neriplayer.ui.component.lyrics

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.IntentFilter
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList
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

    @Before
    fun insertDocument() {
        file = temporary.newFile("song.lrc")
        provider = OneDocumentProvider.insert(context, file)
    }

    @After
    fun cleanUp() {
        scope.cancel()
        File(context.cacheDir, "lyric_lrc_export").deleteRecursively()
    }

    /** 没有 [lyrics] 时相当于等待期间缓存被系统清掉了 */
    private fun export(lyrics: String?): Boolean = runBlocking {
        val coordinator = LyricLrcExportWriteCoordinator(scope)
        if (lyrics != null) assertTrue(coordinator.stagePayload(REQUEST, context, lyrics))
        coordinator.startWrite(OWNER, REQUEST, context, OneDocumentProvider.uri, onSuccess = null)
        withTimeout(10_000) {
            val result = coordinator.stateFlow().mapNotNull { it[OWNER]?.result }.first()
            scope.coroutineContext.job.children.toList().joinAll()
            result.succeeded
        }
    }

    private fun cached(): List<String> = File(context.cacheDir, "lyric_lrc_export").list().orEmpty().toList()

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
    private fun breaksOffOnce(): () -> ParcelFileDescriptor {
        var broken = false
        return {
            if (broken) ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode("wt")) else {
                broken = true
                file.writeText("[00:0")
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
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
    fun `an existing file is not touched when no copy of it can be kept`() {
        file.writeText("old lyrics")
        provider.read = { throw FileNotFoundException("offline") }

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
        val coordinator = LyricLrcExportWriteCoordinator(scope)
        val exporting = launch(page, CoroutineStart.UNDISPATCHED) {
            coordinator.stagePayload(REQUEST, context, "[00:01.00]new")
        }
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

/** 只有一个文件的文档提供方 */
internal class OneDocumentProvider : ContentProvider() {
    lateinit var file: File
    var tellsSize = true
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
    ): Cursor = MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply {
        addRow(arrayOf(if (tellsSize) file.length() else null))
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
