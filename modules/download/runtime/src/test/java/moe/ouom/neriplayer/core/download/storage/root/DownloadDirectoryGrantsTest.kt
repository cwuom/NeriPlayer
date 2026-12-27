package moe.ouom.neriplayer.core.download.storage.root

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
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

    @Test
    fun `the library is not promised a folder while the phone is too full to remember it`() {
        val phone = FullPhone(context)
        DownloadDirectoryGrants.take(phone, FOLDER.toUri())
        phone.isFull = true

        // 再点一次也一样，不能因为内存里已经改过就当成存好了
        val promised = List(2) { takeForLibrary(phone) }.any { it }
        phone.isFull = false
        phone.restart()
        ManagedDownloadStorage.releasePersistedDirectoryPermission(phone, FOLDER)

        assertFalse("promised to the library, then taken away", promised && !held())
        assertFalse(promised)
    }

    @Test
    fun `the library gets the folder once there is room again`() {
        val phone = FullPhone(context)
        DownloadDirectoryGrants.take(phone, FOLDER.toUri())
        phone.isFull = true
        takeForLibrary(phone)
        phone.isFull = false

        assertTrue(takeForLibrary(phone))
        phone.restart()
        ManagedDownloadStorage.releasePersistedDirectoryPermission(phone, FOLDER)

        assertTrue(held())
    }

    private fun takeForLibrary(phone: Context): Boolean = runCatching {
        DownloadDirectoryGrants.takeForLibrary(phone, FOLDER.toUri(), ::takeInSystem)
    }.isSuccess

    private fun release() = ManagedDownloadStorage.releasePersistedDirectoryPermission(context, FOLDER)

    private fun takeInSystem() = context.contentResolver.takePersistableUriPermission(FOLDER.toUri(), READ_WRITE)

    private fun held(): Boolean = context.contentResolver.persistedUriPermissions.any { it.uri == FOLDER.toUri() }

    private companion object {
        const val FOLDER = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

/** 存储写满时设置只改得动内存，重启后又变回磁盘上的样子 */
private class FullPhone(base: Context) : ContextWrapper(base) {
    var isFull = false
    private var memory: Set<String>? = null
    private var disk: Set<String>? = null
    private val real = base.getSharedPreferences("full_phone", MODE_PRIVATE)

    fun restart() {
        memory = disk
    }

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        object : SharedPreferences by real {
            override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = memory ?: defValues

            override fun edit(): SharedPreferences.Editor = Editor()
        }

    private inner class Editor : SharedPreferences.Editor by real.edit() {
        private var next: Set<String>? = null

        override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor = apply { next = values }

        override fun commit(): Boolean {
            memory = next
            if (!isFull) disk = next
            return !isFull
        }
    }
}
