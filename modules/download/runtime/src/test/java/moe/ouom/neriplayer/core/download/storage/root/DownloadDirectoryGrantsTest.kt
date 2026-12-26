package moe.ouom.neriplayer.core.download.storage.root

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 系统对同一个文件夹只保留一份权限，下载只能交回自己独用的那份 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class DownloadDirectoryGrantsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `a folder only downloads used is given back`() {
        DownloadDirectoryGrants.take(context, FOLDER.toUri())

        release()

        assertFalse(held())
    }

    @Test
    fun `picking the same folder again still gives it back`() {
        DownloadDirectoryGrants.take(context, FOLDER.toUri())
        DownloadDirectoryGrants.take(context, FOLDER.toUri())

        release()

        assertFalse(held())
    }

    @Test
    fun `a folder that was already readable stays readable`() {
        takeInSystem()
        DownloadDirectoryGrants.take(context, FOLDER.toUri())

        release()

        assertTrue(held())
    }

    @Test
    fun `a folder the library also took stays readable`() {
        DownloadDirectoryGrants.take(context, FOLDER.toUri())
        assertTrue(DownloadDirectoryGrants.takeForLibrary(context, FOLDER.toUri()) { takeInSystem().let { true } })

        release()

        assertTrue(held())
    }

    @Test
    fun `the library keeps its folder after downloads used it a second time`() {
        DownloadDirectoryGrants.take(context, FOLDER.toUri())
        DownloadDirectoryGrants.takeForLibrary(context, FOLDER.toUri(), ::takeInSystem)
        release()
        DownloadDirectoryGrants.take(context, FOLDER.toUri())

        release()

        assertTrue(held())
    }

    @Test
    fun `a folder picked with an older version is kept because nobody knows who needs it`() {
        takeInSystem()

        release()

        assertTrue(held())
    }

    @Test
    fun `a permission the user already took away is no longer remembered`() {
        DownloadDirectoryGrants.take(context, FOLDER.toUri())
        context.contentResolver.releasePersistableUriPermission(FOLDER.toUri(), READ_WRITE)
        release()
        takeInSystem()

        release()

        assertTrue(held())
    }

    @Test
    fun `the default folder has nothing to give back`() {
        DownloadDirectoryGrants.take(context, FOLDER.toUri())

        ManagedDownloadStorage.releasePersistedDirectoryPermission(context, null)
        ManagedDownloadStorage.releasePersistedDirectoryPermission(context, " ")

        assertTrue(held())
    }

    private fun release() = ManagedDownloadStorage.releasePersistedDirectoryPermission(context, FOLDER)

    private fun takeInSystem() = context.contentResolver.takePersistableUriPermission(FOLDER.toUri(), READ_WRITE)

    private fun held(): Boolean = context.contentResolver.persistedUriPermissions.any { it.uri == FOLDER.toUri() }

    private companion object {
        const val FOLDER = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
