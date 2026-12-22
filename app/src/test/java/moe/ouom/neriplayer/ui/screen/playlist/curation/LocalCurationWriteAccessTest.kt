package moe.ouom.neriplayer.ui.screen.playlist.curation

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import moe.ouom.neriplayer.data.local.media.curation.LocalMediaWriteAccessPlan.FolderGrant
import moe.ouom.neriplayer.data.local.media.curation.StorageDocumentPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalCurationWriteAccessTest {
    private val target = FolderGrant(StorageDocumentPath("ABCD-1234", "Music/Album"), 1)

    @Test
    fun `single song persists only its own folder or an ancestor on the same volume`() {
        val progress = WriteAccessProgress(singleSong = true)
        for (picked in listOf(
            tree("primary:Music/Album"),
            tree("ABCD-1234:Music/Alb"),
            tree("ABCD-1234:Music/Album/Child"),
            tree("ABCD-1234:Pictures"),
            tree("ABCD-1234"),
            DocumentsContract.buildTreeDocumentUri("other.provider", "ABCD-1234:Music"),
            DocumentsContract.buildDocumentUriUsingTree(tree("ABCD-1234:Music"), "ABCD-1234:Music/Album")
        )) {
            progress.restart()
            assertTrue(progress.beginFolderRequest(target))
            assertNull(progress.consumeFolderResult(picked))
        }
        for (picked in listOf(tree("abcd-1234:Music"), tree("ABCD-1234:Music/Album"))) {
            progress.restart()
            assertTrue(progress.beginFolderRequest(target))
            assertEquals(picked, progress.consumeFolderResult(picked))
            assertNull(progress.consumeFolderResult(picked))
        }
    }

    @Test
    fun `a cancelled or unverifiable single song request cannot leave a pending grant`() {
        val progress = WriteAccessProgress(singleSong = true)
        val picked = tree("ABCD-1234:Music")
        assertFalse(progress.beginFolderRequest(FolderGrant(null, 1)))
        assertNull(progress.consumeFolderResult(picked))
        assertTrue(progress.beginFolderRequest(target))
        assertNull(progress.consumeFolderResult(null))
        assertNull(progress.consumeFolderResult(picked))
        progress.restart()
        assertTrue(progress.beginFolderRequest(target))
        progress.restart()
        assertNull(progress.consumeFolderResult(picked))
    }

    @Test
    fun `a batch can still grant one volume or album at a time`() {
        val progress = WriteAccessProgress(singleSong = false)
        val first = tree("primary:Music")
        val second = tree("ABCD-1234:Music/Album")
        assertTrue(progress.beginFolderRequest(FolderGrant(null, 3)))
        assertEquals(first, progress.consumeFolderResult(first))
        assertTrue(progress.beginFolderRequest(FolderGrant(StorageDocumentPath("ABCD-1234", "Music"), 2)))
        assertEquals(second, progress.consumeFolderResult(second))
        assertFalse(progress.beginFolderRequest(FolderGrant(null, 2)))
    }

    private fun tree(id: String): Uri =
        DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id)
}
