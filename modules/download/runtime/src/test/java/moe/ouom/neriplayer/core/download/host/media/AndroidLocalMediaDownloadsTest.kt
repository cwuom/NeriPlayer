package moe.ouom.neriplayer.core.download.host.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// 适配器方法与存储层顶层函数同名，曾因名字解析到自身而无限递归；这里直接走适配器调用一遍
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AndroidLocalMediaDownloadsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `known document id delegates to storage`() {
        assertTrue(AndroidLocalMediaDownloads.isKnownManagedDownloadDocumentId("primary:Music", " primary:Music "))
        assertFalse(AndroidLocalMediaDownloads.isKnownManagedDownloadDocumentId("primary:Music/a", "primary:Music"))
        assertFalse(AndroidLocalMediaDownloads.isKnownManagedDownloadDocumentId("primary:Music", null))
    }

    @Test
    fun `relative path delegates to storage`() {
        assertTrue(AndroidLocalMediaDownloads.isManagedDownloadRelativePath("Music/Neri/", "primary:Music/Neri"))
        assertTrue(AndroidLocalMediaDownloads.isManagedDownloadRelativePath("Download/neriplayer-download/a", null))
        assertFalse(AndroidLocalMediaDownloads.isManagedDownloadRelativePath("Music/Other", "primary:Music/Neri"))
        assertFalse(AndroidLocalMediaDownloads.isManagedDownloadRelativePath(null, "primary:Music/Neri"))
    }

    @Test
    fun `display name delegates to storage`() {
        val song = SongItem(
            id = 1L,
            name = "Song",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null,
            localFileName = "Artist - Song.flac",
            mediaUri = "content://media/external/audio/media/1"
        )

        assertEquals("Artist - Song.flac", AndroidLocalMediaDownloads.resolveManagedAudioDisplayName(context, song))
    }
}
