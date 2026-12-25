package moe.ouom.neriplayer.data.local.library

import android.app.Application
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import java.io.File
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], manifest = Config.NONE)
class LocalSongVolumeTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `song path comes from the first reference that has one`() {
        assertEquals("$CARD/a.mp3", localSongFilePath(song(path = "$CARD/a.mp3", mediaUri = "content://media/external/audio/media/7")))
        assertEquals("$CARD/Neri/b.mp3", localSongFilePath(song(path = null, mediaUri = documentUri("Neri%2Fb.mp3"))))
        assertNull(localSongFilePath(song(path = null, mediaUri = "content://media/external/audio/media/7")))
    }

    @Test
    fun `only cards and usb drives have a removable root`() {
        assertEquals(CARD, removableVolumeRootOf("$CARD/Music/a.mp3"))
        assertNull(removableVolumeRootOf("/storage/emulated/0/Music/a.mp3"))
        assertNull(removableVolumeRootOf("/data/user/0/app/files/a.mp3"))
    }

    @Test
    fun `volume names compare without case and never match a longer name`() {
        assertTrue(isPathInside("/storage/1a2b-3c4d/Music/a.mp3", "/storage/1A2B-3C4D/"))
        assertTrue(isPathInside("/storage/1A2B-3C4D", "/storage/1A2B-3C4D"))
        assertFalse(isPathInside("/storage/1A2B-3C4DE/a.mp3", "/storage/1A2B-3C4D"))
    }

    @Test
    fun `a card counts as connected only while the system can read it`() {
        val states = mapOf(
            Environment.MEDIA_MOUNTED to true,
            Environment.MEDIA_MOUNTED_READ_ONLY to true,
            Environment.MEDIA_EJECTING to false,
            Environment.MEDIA_UNMOUNTED to false,
            Environment.MEDIA_REMOVED to false,
            Environment.MEDIA_BAD_REMOVAL to false,
            Environment.MEDIA_UNKNOWN to false
        )
        states.forEach { (state, mounted) ->
            ShadowEnvironment.setExternalStorageState(File(CARD), state)
            assertEquals(state, mounted, isStorageVolumeMounted(context, CARD))
            assertEquals(state, !mounted, isOnMissingStorageVolume(context, "$CARD/Music/a.mp3"))
            assertEquals(state, !mounted, isOnMissingStorageVolume(context, treeUri("Neri")))
            assertEquals(state, !mounted, isOnMissingStorageVolume(context, treeUri("")))
        }
    }

    @Test
    fun `internal storage and unknown places are never reported as disconnected`() {
        listOf(null, "", "/storage/emulated/0/Music/a.mp3", "content://media/external/audio/media/7", "https://example.com/a.mp3",
            "content://com.android.externalstorage.documents/tree/primary%3AMusic")
            .forEach { reference -> assertFalse("$reference", isOnMissingStorageVolume(context, reference)) }
    }

    private fun song(path: String?, mediaUri: String?) = SongItem(
        id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 0L,
        durationMs = 1_000L, coverUrl = null, mediaUri = mediaUri, localFilePath = path
    )

    private fun documentUri(name: String) =
        "content://com.android.externalstorage.documents/tree/1234-5678%3ANeri/document/1234-5678%3A$name"

    private fun treeUri(folder: String) = "content://com.android.externalstorage.documents/tree/1234-5678%3A$folder"

    private companion object {
        const val CARD = "/storage/1234-5678"
    }
}
