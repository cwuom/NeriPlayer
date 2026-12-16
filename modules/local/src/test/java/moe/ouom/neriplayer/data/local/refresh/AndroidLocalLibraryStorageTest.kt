package moe.ouom.neriplayer.data.local.refresh

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AndroidLocalLibraryStorageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val storage = AndroidLocalLibraryStorage(app)

    @Test
    fun `the audio permission matches the system version`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        assertFalse(storage.canReadAudio())

        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        assertTrue(storage.canReadAudio())
    }

    @Test
    @Config(sdk = [29], manifest = Config.NONE)
    fun `android 10 reads through the old permission and does not trust paths`() {
        assertFalse(storage.canReadAudio())
        shadowOf(app).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)

        assertTrue(storage.canReadAudio())
        assertFalse(storage.trustsFilePaths())
    }

    @Test
    fun `only folders with a kept read grant are readable`() {
        val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic")
        assertFalse(storage.canReadTree(tree.toString()))

        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)

        assertTrue(storage.canReadTree(tree.toString()))
        assertFalse(storage.canReadTree("$tree%2Fother"))
    }

    @Test
    fun `paths are told apart by who owns them`() {
        val own = File(app.filesDir, "Imports/a.mp3").apply { parentFile?.mkdirs() }
        assertTrue(storage.isAppPrivate(own.absolutePath))
        assertFalse(storage.isAppPrivate("$MUSIC/a.mp3"))
        assertTrue(storage.isRestricted("/storage/emulated/0/Android/data/other/a.mp3"))
        assertFalse(storage.isRestricted("$MUSIC/a.mp3"))

        assertFalse(storage.exists(own.absolutePath))
        assertFalse(storage.canOpen(own.absolutePath))
        own.writeText("audio")
        assertTrue(storage.exists(own.absolutePath))
        assertTrue(storage.canOpen(own.absolutePath))
        assertTrue(storage.isVolumeMounted(own.absolutePath))
        assertTrue(storage.trustsFilePaths())
    }

    @Test
    fun `a volume counts only while it is mounted`() {
        val root = Environment.getExternalStorageDirectory()
        val path = File(root, "Music/a.mp3").absolutePath

        ShadowEnvironment.setExternalStorageState(root, Environment.MEDIA_MOUNTED_READ_ONLY)
        assertTrue(storage.isVolumeMounted(path))
        ShadowEnvironment.setExternalStorageState(root, Environment.MEDIA_REMOVED)
        assertFalse(storage.isVolumeMounted(path))
    }

    @Test
    fun `content that opens is present`() {
        val uri = Uri.parse("content://media/external/audio/media/1")
        Robolectric.buildContentProvider(AudioProvider::class.java).create(uri.authority)

        assertEquals(LocalLibraryFileState.PRESENT, storage.openContent(uri.toString()))
        assertTrue(storage.isMediaStoreReference(uri.toString()))
        assertFalse(storage.isMediaStoreReference("content://cloud.example/1"))
        assertEquals(LocalLibraryFileState.MISSING, storage.openContent("content://no.such.provider/1"))
    }

    class AudioProvider : ContentProvider() {
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val audio = File(requireNotNull(context).filesDir, "a.mp3").apply { writeText("audio") }
            return ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/mpeg"
        override fun query(
            uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?
        ): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0
    }
}
