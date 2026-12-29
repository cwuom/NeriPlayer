package moe.ouom.neriplayer.util.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.ImageLoader
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginalReader
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class OriginalCoverFetcherTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reads = AtomicInteger()
    private var picture: ByteArray? = large(png(1_200, Color.BLUE))
    private lateinit var thumbnail: File
    private lateinit var original: EmbeddedCoverOriginal
    private lateinit var loader: ImageLoader

    @Before
    fun setUp() {
        thumbnail = File(temporaryFolder.newFolder("local_audio_covers"), "${"a".repeat(64)}.jpg")
        thumbnail.writeBytes(png(300, Color.RED))
        original = EmbeddedCoverOriginal.of(localSong(), thumbnail.toURI().toString())!!
        val reader = EmbeddedCoverOriginalReader { _, _ ->
            reads.incrementAndGet()
            picture
        }
        loader = ImageLoader.Builder(context).diskCache(null)
            .memoryCache(MemoryCache.Builder(context).maxSizeBytes(32 * 1024 * 1024).build())
            .components { add(OriginalCoverFetcher.Factory(reader)) }
            .build()
    }

    @After
    fun shutDown() = loader.shutdown()

    @Test(timeout = 20_000)
    fun `the original is read from the audio at the requested size`() = runBlocking {
        val cover = load(request(700, "playing").readingOriginalCover(original))

        assertEquals(700, cover.width)
        assertEquals(700, cover.height)
        assertEquals(Bitmap.Config.ARGB_8888, cover.config)
        assertEquals(Color.BLUE, cover.getPixel(350, 350))
        assertEquals(1, reads.get())
    }

    @Test(timeout = 20_000)
    fun `the original never takes the place of the thumbnail in memory`() = runBlocking {
        for (cacheKey in listOf(null, "playing")) {
            val plain = request(700, cacheKey)
            val sharp = plain.readingOriginalCover(original)
            loader.memoryCache?.clear()
            reads.set(0)

            assertEquals(Color.RED, load(plain).getPixel(100, 100))
            val held = loader.memoryCache?.size
            assertEquals("没说要原图就不去读音频", 0, reads.get())
            assertEquals(Color.BLUE, load(sharp).getPixel(100, 100))
            assertEquals(1, reads.get())
            assertEquals("原图不留在内存缓存里", held, loader.memoryCache?.size)
            assertEquals(Color.RED, load(plain).getPixel(100, 100))
        }
    }

    @Test(timeout = 20_000)
    fun `a cover changed inside the audio is picked up`() = runBlocking {
        val sharp = request(700, "playing").readingOriginalCover(original)
        assertEquals(Color.BLUE, load(sharp).getPixel(100, 100))
        picture = large(png(1_200, Color.GREEN))

        assertEquals(Color.GREEN, load(sharp).getPixel(100, 100))
    }

    @Test(timeout = 20_000)
    fun `the thumbnail is used when the audio holds nothing sharper`() = runBlocking {
        picture = png(300, Color.BLUE)

        val cover = load(request(700, "playing").readingOriginalCover(original))

        assertEquals(300, cover.width)
        assertEquals("落盘的那张就是它，不用再解一遍", Color.RED, cover.getPixel(100, 100))
    }

    @Test(timeout = 20_000)
    fun `a failed read is a failure and is tried again next time`() = runBlocking {
        val sharp = request(700, "playing").readingOriginalCover(original)
        picture = null
        assertTrue(loader.execute(sharp) is ErrorResult)
        picture = large(png(1_200, Color.BLUE))

        assertEquals(700, load(sharp).width)
        assertEquals(2, reads.get())
    }

    @Test
    fun `requests without an original stay untouched`() {
        val plain = request(700, "playing")

        assertSame(plain, plain.readingOriginalCover(null))
        assertFalse(plain.readsOriginalCover)
        val sharp = plain.readingOriginalCover(original)
        assertTrue(sharp.readsOriginalCover)
        assertEquals(plain.data, sharp.data)
        assertEquals(CachePolicy.ENABLED, plain.memoryCachePolicy)
    }

    @Test
    fun `an original is never decoded with reduced colors`() {
        val reduced = request(700, "playing").newBuilder().bitmapConfig(Bitmap.Config.RGB_565).build()

        assertEquals(Bitmap.Config.ARGB_8888, reduced.readingOriginalCover(original).bitmapConfig)
        val plain = request(700, "playing")
        assertEquals(plain.bitmapConfig, plain.readingOriginalCover(original).bitmapConfig)
    }

    private fun request(sizePx: Int, cacheKey: String?): ImageRequest = offlineCachedImageRequest(
        context, thumbnail.toURI().toString(), sizePx = sizePx, allowHardware = false, crossfade = false,
        offlineMode = false, cacheKey = cacheKey
    )

    private suspend fun load(request: ImageRequest): Bitmap =
        ((loader.execute(request) as SuccessResult).drawable as BitmapDrawable).bitmap

    private fun localSong() = SongItem(
        id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 0L, durationMs = 1L, coverUrl = null,
        mediaUri = "file:///music/song.flac", localFilePath = "/music/song.flac"
    )

    /** 纯色图压完很小，后面补上空字节，凑成当初会被缩小的大图 */
    private fun large(picture: ByteArray): ByteArray = picture.copyOf(1024 * 1024 + 1)

    private fun png(side: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            bitmap.recycle()
            output.toByteArray()
        }
    }
}
