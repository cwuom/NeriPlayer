package moe.ouom.neriplayer.data.local.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import java.util.UUID
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginalReader
import moe.ouom.neriplayer.data.local.media.cover.OriginalCover
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 真的音频文件和真的解码器：落盘的只有缩略图，要看清楚时能从音频里读回原图 */
@RunWith(AndroidJUnit4::class)
class EmbeddedCoverOriginalAudioTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val directory = File(context.cacheDir, "cover-original-${UUID.randomUUID()}")
    private val thumbnails = mutableListOf<File>()

    @Before
    fun createDirectory() = check(directory.mkdirs())

    @After
    fun cleanUp() {
        thumbnails.forEach(File::delete)
        directory.deleteRecursively()
    }

    @Test
    fun aLargeCoverIsReadBackFromEachKindOfAudio() = runBlocking {
        val picture = noisyJpeg(COVER_SIDE)
        assertTrue("${picture.size} 字节要超过 1 MiB，才会缩成缩略图", picture.size in 1024 * 1024 + 1..16 * 1024 * 1024)

        for (asset in listOf("synthetic-free-first-8.m4a", "synthetic-hires-raw.flac", "issue618-silent.opus")) {
            val audio = audioWithCover(asset, picture)
            val coverUrl = checkNotNull(LocalMediaSupport.resolveCoverUri(context, Uri.fromFile(audio))) { "$asset has no cover" }
            val thumbnail = File(checkNotNull(coverUrl.toUri().path)).also(thumbnails::add)
            val thumbnailSide = checkNotNull(BitmapFactory.decodeFile(thumbnail.path)).width
            assertTrue("$asset 的缩略图是 $thumbnailSide px", thumbnailSide <= 512)

            val original = EmbeddedCoverOriginal.of(localSong(audio), coverUrl)
            assertNotNull(asset, original)
            assertTrue(asset, original!!.mayBeSharperThan(thumbnailSide, thumbnailSide))
            val cover = EmbeddedCoverOriginalReader().read(context, original, DISPLAY_SIDE, Bitmap.Config.ARGB_8888)
            val bitmap = checkNotNull((cover as? OriginalCover.Sharper)?.bitmap) { "$asset gave $cover" }
            assertEquals(asset, DISPLAY_SIDE, bitmap.width)
            assertEquals(asset, DISPLAY_SIDE * DISPLAY_SIDE * 4, bitmap.allocationByteCount)

            assertTrue(audio.delete())
            assertNull("$asset 不在了就接着用缩略图",
                EmbeddedCoverOriginalReader().read(context, original, DISPLAY_SIDE, Bitmap.Config.ARGB_8888))
        }
    }

    private fun audioWithCover(asset: String, picture: ByteArray): File {
        val audio = File(directory, asset)
        instrumentation.context.assets.open("metadata/$asset").use { input -> audio.outputStream().use(input::copyTo) }
        ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_WRITE).use { descriptor ->
            assertTrue(asset, TagLib.savePictures(descriptor.dup().detachFd(), arrayOf(
                Picture(data = picture, description = "", pictureType = "Front Cover", mimeType = "image/jpeg")
            )))
        }
        return audio
    }

    private fun localSong(audio: File) = SongItem(
        id = 1L, name = audio.name, artist = "Artist", album = "Album", albumId = 0L, durationMs = 1L, coverUrl = null,
        mediaUri = Uri.fromFile(audio).toString(), localFilePath = audio.absolutePath
    )

    /** 满是噪点的图压不小，用不着真的塞一张大图进仓库 */
    private fun noisyJpeg(side: Int): ByteArray {
        val random = Random(1058L)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(side)
            for (y in 0 until side) {
                for (x in row.indices) row[x] = random.nextInt() or (0xFF shl 24)
                bitmap.setPixels(row, 0, side, 0, y, side, 1)
            }
            return ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val COVER_SIDE = 2_400
        const val DISPLAY_SIDE = 1_080
    }
}
