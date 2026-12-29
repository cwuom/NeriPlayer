package moe.ouom.neriplayer.ui.screen.tab

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.net.toUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.playback.StoragePermissionScope
import moe.ouom.neriplayer.ui.dialog.takePersistableGrant
import moe.ouom.neriplayer.ui.screen.local.persistFolderAccess
import moe.ouom.neriplayer.ui.screen.playlist.curation.takeLocalCurationFolderGrant
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.AndroidDownloadDirectoryApplyGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.AndroidDownloadDirectoryChangeGuardGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.AndroidDownloadDirectoryPendingGateway
import moe.ouom.neriplayer.ui.screen.tab.settings.download.directory.operation.AndroidDownloadDirectorySelectionGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_SELF
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 系统对同一个文件夹只保留一份权限，换下载目录时不能把本地音乐库也在用的那份交回去 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class SettingsDownloadDirectoryGrantTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** 每个会交回权限的地方 */
    private val releases: Map<String, suspend () -> Unit> = mapOf(
        "the pick failed" to { AndroidDownloadDirectorySelectionGateway(context).releaseGrant(FOLDER) },
        "the question was cancelled" to { AndroidDownloadDirectoryPendingGateway(context).releaseTargetGrant(FOLDER) },
        "something else was running" to { AndroidDownloadDirectoryChangeGuardGateway(context).releaseTargetGrant(FOLDER) },
        "another folder took over" to { AndroidDownloadDirectoryApplyGateway(context).releasePreviousPermission(FOLDER) }
    )

    /** 本地音乐库每个要文件夹权限的地方 */
    private val libraryPicks: Map<String, () -> Unit> = mapOf(
        "adding a folder" to { assertTrue(persistFolderAccess(context, FOLDER.toUri())) },
        "covers and tags" to { assertTrue(takeLocalCurationFolderGrant(context, FOLDER.toUri(), requireWrite = false)) },
        "a lost permission" to {
            assertEquals(READ_WRITE, takePersistableGrant(context, StoragePermissionScope.LOCAL_MEDIA, FOLDER.toUri()))
        }
    )

    @Test
    fun `a folder the music library already had stays readable`() = runBlocking {
        assertEquals(emptySet<String>(), releases.lostAfter {
            context.contentResolver.takePersistableUriPermission(FOLDER.toUri(), READ_WRITE)
            pickForDownloads()
        })
    }

    @Test
    fun `a download folder that was later added to the music library stays readable`() = runBlocking {
        libraryPicks.forEach { (reason, pickForLibrary) ->
            assertEquals(reason, emptySet<String>(), releases.lostAfter {
                pickForDownloads()
                pickForLibrary()
            })
        }
    }

    @Test
    fun `a download folder that got its lost permission back is still given back`() = runBlocking {
        assertEquals(releases.keys, releases.lostAfter {
            pickForDownloads()
            forgetFolder()
            takePersistableGrant(context, StoragePermissionScope.DOWNLOAD_DIRECTORY, FOLDER.toUri())
        })
    }

    @Test
    fun `the library is told when a full phone cannot keep a download folder for it`() {
        val phone = FullPhone(context)

        assertFalse(persistFolderAccess(phone, FOLDER.toUri()))
        assertFalse(takeLocalCurationFolderGrant(phone, FOLDER.toUri(), requireWrite = false))
        assertNull(takePersistableGrant(phone, StoragePermissionScope.LOCAL_MEDIA, FOLDER.toUri()))
    }

    @Test
    fun `a folder only the downloads used is given back`() = runBlocking {
        assertEquals(releases.keys, releases.lostAfter { pickForDownloads() })
    }

    @Test
    fun `closing the settings page while the new folder is checked gives the folder back`() = runBlocking {
        forgetFolder()
        val picked = CompletableDeferred<Unit>()
        val page = launch {
            pickForDownloads()
            picked.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                AndroidDownloadDirectorySelectionGateway(context).releaseGrant(FOLDER)
            }
        }
        picked.await()
        assertTrue(holdsFolder())

        page.cancelAndJoin()

        assertFalse(holdsFolder())
    }

    private suspend fun Map<String, suspend () -> Unit>.lostAfter(prepare: suspend () -> Unit): Set<String> =
        filterValues { release ->
            forgetFolder()
            prepare()
            release()
            !holdsFolder()
        }.keys

    private suspend fun pickForDownloads() = AndroidDownloadDirectorySelectionGateway(context).persistGrant(FOLDER) {}

    private fun holdsFolder(): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == FOLDER.toUri() }

    private fun forgetFolder() {
        if (holdsFolder()) context.contentResolver.releasePersistableUriPermission(FOLDER.toUri(), READ_WRITE)
    }

    /** 记着 [FOLDER] 只有下载在用，而且什么都存不进去 */
    private class FullPhone(base: Context) : ContextWrapper(base) {
        private val editor = mock(SharedPreferences.Editor::class.java, RETURNS_SELF).also {
            `when`(it.commit()).thenReturn(false)
        }
        private val preferences = mock(SharedPreferences::class.java).also {
            `when`(it.getStringSet("download_only", null)).thenReturn(setOf(FOLDER))
            `when`(it.edit()).thenReturn(editor)
        }

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
    }

    private companion object {
        const val FOLDER = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
        const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
