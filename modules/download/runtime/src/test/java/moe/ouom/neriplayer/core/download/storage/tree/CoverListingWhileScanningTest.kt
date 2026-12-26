package moe.ouom.neriplayer.core.download.storage.tree

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle
import moe.ouom.neriplayer.data.model.download.storage.StorageMutationResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** 补封面时整库扫描可能正在列同一个封面目录 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CoverListingWhileScanningTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val library = FakeLibrary()
    private val directories = ManagedDownloadTreeDirectories(
        treeChildRegistry = ManagedDownloadTreeChildRegistry(
            writeCacheValidateIntervalMs = 60_000L,
            treeCacheValidateIntervalMs = 60_000L,
            treeWriteCacheValidateIntervalMs = 60_000L,
            onTreeQueryFailed = {}
        ),
        tag = "test",
        deleteTrustedReference = { _, _ -> StorageMutationResult.Deleted }
    )
    private lateinit var root: ManagedDownloadRootHandle.TreeRoot

    @Before
    fun setUp() {
        ShadowContentResolver.registerProviderInternal(AUTHORITY, library)
        val treeUri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID)
        root = ManagedDownloadRootHandle.TreeRoot(checkNotNull(DocumentFile.fromTreeUri(context, treeUri)))
    }

    @After
    fun tearDown() = library.release.countDown()

    @Test
    fun `covers are listed again instead of joining a scan that started earlier`() {
        library.coverNames += listOf("kept.jpg", "deleted.jpg")
        library.holdNextCoverQuery = true
        val scan = thread { directories.refreshSubdirectoryEntries(context, root, "Covers") }
        assertTrue(library.held.await(WAIT_SECONDS, TimeUnit.SECONDS))
        library.coverNames -= "deleted.jpg"

        val listed = directories.listSubdirectoryReferencesNow(context, root, "Covers")

        library.release.countDown()
        scan.join()
        assertEquals(listOf("kept.jpg"), listed?.map { DocumentsContract.getDocumentId(Uri.parse(it)) })
    }

    @Test
    fun `a listing the provider could not finish is not used`() {
        library.coverNames += "kept.jpg"
        library.failCoverQuery = true

        assertNull(directories.listSubdirectoryReferencesNow(context, root, "Covers"))
    }

    private class FakeLibrary : ContentProvider() {
        val coverNames = CopyOnWriteArrayList<String>()
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)

        @Volatile var holdNextCoverQuery = false

        @Volatile var failCoverQuery = false

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            val cursor = MatrixCursor(COLUMNS)
            if (DocumentsContract.getDocumentId(uri) == ROOT_ID) {
                cursor.addRow(arrayOf<Any>(COVERS_ID, "Covers", Document.MIME_TYPE_DIR, 0L, 1L))
                return cursor
            }
            if (failCoverQuery) return null
            coverNames.forEach { name -> cursor.addRow(arrayOf<Any>(name, name, "image/jpeg", 3L, 1L)) }
            if (holdNextCoverQuery) {
                holdNextCoverQuery = false
                held.countDown()
                release.await(WAIT_SECONDS, TimeUnit.SECONDS)
            }
            return cursor
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "moe.ouom.neriplayer.test.library"
        const val ROOT_ID = "root"
        const val COVERS_ID = "covers"
        const val WAIT_SECONDS = 5L
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED
        )
    }
}
