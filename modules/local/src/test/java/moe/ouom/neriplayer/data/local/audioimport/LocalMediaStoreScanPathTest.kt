package moe.ouom.neriplayer.data.local.audioimport

import android.os.Environment
import android.provider.MediaStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class LocalMediaStoreScanPathTest {
    @get:Rule
    val storage = TemporaryFolder()

    @Test
    fun `unknown volumes cannot borrow a matching file on primary storage`() = withPrimaryFile { primary ->
        assertNull(resolveScannedFilePath(null, "Music/", primary.name))
        assertNull(resolveScannedFilePath(null, "Music/", primary.name, MediaStore.VOLUME_EXTERNAL))
    }

    @Test
    fun `a missing file on a card cannot turn into its namesake on primary storage`() = withPrimaryFile { primary ->
        val path = "/storage/1234-ABCD/Music/song.flac"
        assertNull(resolveScannedFilePath(path, "Music/", primary.name, "1234-abcd"))
    }

    @Test
    @Config(sdk = [28])
    fun `pre Android 10 scans only trust an existing absolute path`() = withPrimaryFile { primary ->
        assertNull(resolveScannedFilePath(null, "Music/", primary.name, "external_primary"))
        assertEquals(primary.absolutePath, resolveScannedFilePath(primary.absolutePath, null, primary.name))
    }

    @Test
    fun `a confirmed primary row can still match a file without a raw path`() = withPrimaryFile { primary ->
        val path = resolveScannedFilePath(null, "Music/", primary.name, MediaStore.VOLUME_EXTERNAL_PRIMARY)
        assertEquals(primary.absolutePath, path)
    }

    @Test
    fun `an existing absolute path wins even without a volume name`() = withPrimaryFile { primary ->
        val card = storage.newFolder("card").resolve(primary.name).apply { writeText("card") }
        assertEquals(card.absolutePath, resolveScannedFilePath(card.absolutePath, "Music/", primary.name))
    }

    private fun withPrimaryFile(check: (File) -> Unit) {
        val file = storage.newFolder("Music").resolve("song.flac").apply { writeText("primary") }
        mockStatic(Environment::class.java).use { environment ->
            environment.`when`<File> { Environment.getExternalStorageDirectory() }.thenReturn(storage.root)
            check(file)
        }
    }
}
