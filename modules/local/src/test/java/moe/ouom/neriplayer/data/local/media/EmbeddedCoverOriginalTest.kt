package moe.ouom.neriplayer.data.local.media

import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginal
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverOriginalReader
import moe.ouom.neriplayer.data.local.media.cover.MAX_ORIGINAL_COVER_DECODED_PIXELS
import moe.ouom.neriplayer.data.local.media.cover.OriginalCover
import moe.ouom.neriplayer.data.local.media.cover.decodeOriginalCover
import moe.ouom.neriplayer.data.local.media.cover.embeddedCoverFile
import moe.ouom.neriplayer.data.local.media.cover.embeddedCoverFileName
import moe.ouom.neriplayer.data.local.media.cover.originalCoverSampleSize
import moe.ouom.neriplayer.data.local.media.cover.readEmbeddedPicture
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EmbeddedCoverOriginalTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var audio: File

    @Before
    fun createAudio() {
        audio = temporaryFolder.newFile("song.flac").apply { writeBytes(ByteArray(16)) }
    }

    @Test
    fun `only a thumbnail taken from the song itself has an original`() {
        val song = localSong()
        val thumbnail = embeddedCoverFile(context, audio.absolutePath)
        val original = EmbeddedCoverOriginal.of(song, thumbnail.toURI().toString())

        assertEquals(EmbeddedCoverOriginal(thumbnail.name, listOf(Uri.fromFile(audio).toString())), original)
        assertEquals("直接给路径也认得", original, EmbeddedCoverOriginal.of(song, thumbnail.absolutePath))
        assertNull(EmbeddedCoverOriginal.of(null, thumbnail.toURI().toString()))
        assertNull(EmbeddedCoverOriginal.of(song, null))
        assertNull(EmbeddedCoverOriginal.of(song, "https://img.example.com/cover.jpg"))
        assertNull("同一个目录里别的文件不算", EmbeddedCoverOriginal.of(song, "file:/files/local_audio_covers/custom.jpg"))
        assertNull("歌曲旁边的图片不算", EmbeddedCoverOriginal.of(song, File(audio.parentFile, "cover.jpg").toURI().toString()))
        assertNull(
            "没有本地音频就没有地方读",
            EmbeddedCoverOriginal.of(song.copy(mediaUri = null, localFilePath = null), thumbnail.toURI().toString())
        )
    }

    @Test
    fun `only pictures that may have been shrunk are read again`() {
        val original = EmbeddedCoverOriginal("a.jpg", listOf("file:///song.flac"))

        assertTrue(original.mayBeSharperThan(375, 375))
        assertTrue(original.mayBeSharperThan(512, 256))
        assertTrue(original.mayBeSharperThan(100, 257))
        assertFalse("一直缩到 256 以下的不存在，这是一张本来就小的图", original.mayBeSharperThan(200, 200))
        assertFalse("比上限还大的没有被缩过", original.mayBeSharperThan(1_000, 400))
    }

    @Test
    fun `pictures are sampled no lower than the requested side and never above the limits`() {
        assertEquals(1, originalCoverSampleSize(1_000, 1_000, 1_080))
        assertEquals(1, originalCoverSampleSize(2_000, 2_000, 1_080))
        assertEquals("再减半就不够清楚了", 2, originalCoverSampleSize(3_000, 3_000, 1_080))
        assertEquals(4, originalCoverSampleSize(4_000, 4_000, 1_000))
        assertEquals("2048 见方正好用满上限", 1, originalCoverSampleSize(2_048, 2_048, 4_000))
        assertEquals("要得再大也不会超过上限", 2, originalCoverSampleSize(3_000, 3_000, 4_000))
        assertEquals("长条图按总像素算", 2, originalCoverSampleSize(6_000, 1_200, 1_080))
        assertEquals("太长的画不出来，要缩到 4096 以内", 4, originalCoverSampleSize(16_000, 200, 1_080))
        assertEquals("除不尽时 JPEG 会多解一行，4097 就超了", 4, originalCoverSampleSize(8_193, 2_047, 1_080))
        assertEquals(4, originalCoverSampleSize(4_097, 4_095, 2_048))

        for (width in 500..4_000 step 250) for (height in 500..4_000 step 250) for (side in intArrayOf(300, 1_080, 2_048)) {
            val sample = originalCoverSampleSize(width, height, side)
            assertTrue("$width×$height 在 $side 下解码过大",
                (width / sample).toLong() * (height / sample) <= MAX_ORIGINAL_COVER_DECODED_PIXELS)
        }
    }

    @Test
    fun `a large picture is decoded at the requested size`() {
        val cover = sharper(large(png(1_600, 1_600)), 700)

        assertEquals(700, cover.width)
        assertEquals(700, cover.height)
        assertEquals(700 * 700 * 4, cover.allocationByteCount)
        assertEquals("不带密度，画的时候才不会被再缩放一次", Bitmap.DENSITY_NONE, cover.density)
    }

    @Test
    fun `the short side follows the requested size and the proportions stay`() {
        val cover = sharper(large(png(1_600, 800)), 400)

        assertEquals(800, cover.width)
        assertEquals(400, cover.height)
    }

    @Test
    fun `a picture that is not larger keeps its size`() {
        assertEquals(400, sharper(large(png(400, 400)), 400).width)
        val smaller = sharper(large(png(300, 200)), 1_080)
        assertEquals(300, smaller.width)
        assertEquals(200, smaller.height)
    }

    @Test
    fun `a 4096 px picture is still read`() {
        assertEquals(1_000, sharper(large(png(4_096, 4_096)), 1_000).width)
    }

    @Test
    fun `a picture stored as it was has nothing sharper`() {
        val stored = png(1_000, 1_000)
        assertTrue(stored.size <= MAX_EMBEDDED_COVER_CACHE_BYTES)

        assertSame(OriginalCover.OnDisk, decodeOriginalCover(stored, 400, Bitmap.Config.ARGB_8888))
        assertSame(OriginalCover.OnDisk, decodeOriginalCover(stored.copyOf(MAX_EMBEDDED_COVER_CACHE_BYTES), 400, Bitmap.Config.ARGB_8888))
    }

    @Test
    fun `broken or oversized pictures are not decoded`() {
        for ((reason, picture) in mapOf(
            "不是图片" to large(byteArrayOf(1, 2, 3)),
            "只剩一个文件头" to large(png(64, 64).copyOf(40)),
            "原始数据太大" to png(64, 64).copyOf(MAX_EDITABLE_COVER_BYTES.toInt() + 1),
            "像素太多" to large(png(4_200, 4_000))
        )) assertSame(reason, OriginalCover.OnDisk, decodeOriginalCover(picture, 400, Bitmap.Config.ARGB_8888))
    }

    @Test
    fun `the picture is read the way its thumbnail was made`() {
        val picture = png(8, 8)

        withEmbeddedPicture(picture) { retrievers ->
            assertArrayEquals(picture, readEmbeddedPicture(context, original(audio.absolutePath)))
            verify(retrievers.single()).release()
        }
        withEmbeddedPicture(picture) { retrievers ->
            assertNull("这张是 TagLib 取的，单元测试里没有它的原生库", readEmbeddedPicture(context, original("${audio.absolutePath}#taglib")))
            assertTrue("不能换一种方式去读，那样可能读到另一张图", retrievers.isEmpty())
        }
        withEmbeddedPicture(picture) { retrievers ->
            assertNull("缩略图不是这个文件的", readEmbeddedPicture(context, original("/music/other.flac")))
            assertTrue(retrievers.isEmpty())
        }
    }

    @Test
    fun `an address that cannot be read does not stop the next one`() {
        val picture = png(8, 8)
        val original = EmbeddedCoverOriginal(
            embeddedCoverFileName(audio.absolutePath), listOf("https://example.com/song.flac", Uri.fromFile(audio).toString())
        )

        withEmbeddedPicture(picture) { assertArrayEquals(picture, readEmbeddedPicture(context, original)) }
    }

    @Test
    fun `an audio file the system refuses gives no picture`() {
        mockConstruction(MediaMetadataRetriever::class.java) { retriever, _ ->
            doThrow(IllegalArgumentException("unsupported")).`when`(retriever).setDataSource(any(Context::class.java), any(Uri::class.java))
        }.use { construction ->
            assertNull(runBlocking { readEmbeddedPicture(context, original(audio.absolutePath)) })
            verify(construction.constructed().single()).release()
        }
    }

    @Test
    fun `a song left during the first address never opens the second`() {
        var leaving: Job? = null
        val address = Uri.fromFile(audio).toString()
        mockConstruction(MediaMetadataRetriever::class.java) { retriever, _ ->
            leaving?.cancel()
            doThrow(IllegalArgumentException("unsupported")).`when`(retriever).setDataSource(any(Context::class.java), any(Uri::class.java))
        }.use { construction ->
            runBlocking {
                val reading = launch(start = CoroutineStart.LAZY) {
                    readEmbeddedPicture(context, EmbeddedCoverOriginal(embeddedCoverFileName(audio.absolutePath), listOf(address, address)))
                }
                leaving = reading
                reading.join()
                assertTrue(reading.isCancelled)
            }
            assertEquals(1, construction.constructed().size)
        }
    }

    @Test
    fun `a song left while its file is looked up is never opened`() {
        val address = "content://provider.test/song"
        val original = EmbeddedCoverOriginal(embeddedCoverFileName(address), listOf(address))
        var reading: Job? = null
        // 问系统这个地址是什么文件时，歌换掉了
        val leaving = object : ContextWrapper(context) {
            override fun getContentResolver(): ContentResolver = super.getContentResolver().also { reading?.cancel() }
        }

        withEmbeddedPicture(png(8, 8)) { retrievers ->
            assertNotNull("歌没换时读得到", readEmbeddedPicture(leaving, original))
            assertEquals(1, retrievers.size)

            coroutineScope {
                val left = launch(start = CoroutineStart.LAZY) { readEmbeddedPicture(leaving, original) }
                reading = left
                left.join()
                assertTrue(left.isCancelled)
            }
            assertEquals(1, retrievers.size)
        }
    }

    @Test
    fun `the reader returns the decoded original`() = runBlocking {
        val picture = large(png(900, 900))
        val cover = EmbeddedCoverOriginalReader { _, _ -> picture }.read(context, original("song"), 600, Bitmap.Config.ARGB_8888)

        val bitmap = (cover as OriginalCover.Sharper).bitmap
        assertEquals(600, bitmap.width)
        assertEquals(Color.BLACK, bitmap.getPixel(300, 300))
    }

    @Test
    fun `a failure of any kind leaves the thumbnail in place`() = runBlocking {
        suspend fun read(readPicture: (Context, EmbeddedCoverOriginal) -> ByteArray?) =
            EmbeddedCoverOriginalReader(readPicture).read(context, original("song"), 600, Bitmap.Config.ARGB_8888)

        assertNull(read { _, _ -> null })
        assertNull(read { _, _ -> throw SecurityException("no access") })
        assertNull(read { _, _ -> throw OutOfMemoryError("picture too large") })
        assertSame("读到了但解不出来，以后也不用再试", OriginalCover.OnDisk, read { _, _ -> byteArrayOf(1, 2, 3) })
    }

    @Test
    fun `covers are read one at a time`() = runBlocking {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val picture = png(64, 64)
        val reader = EmbeddedCoverOriginalReader { _, _ ->
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(20)
            running.decrementAndGet()
            picture
        }

        val covers = List(6) { async(Dispatchers.IO) { reader.read(context, original("song $it"), 32, Bitmap.Config.ARGB_8888) } }.awaitAll()

        covers.forEach(::assertNotNull)
        assertEquals(1, most.get())
    }

    @Test
    fun `a song left while its audio is being read is not decoded`() = assertLeftBehind { png(64, 64) }

    @Test
    fun `a song left while its audio cannot be read is not reported as a failure`() = assertLeftBehind { null }

    @Test
    fun `a cancelled read lets the next one through`() = runBlocking {
        var cancelled = false
        val picture = png(64, 64)
        val reader = EmbeddedCoverOriginalReader { _, original ->
            if (original.thumbnail == "first") throw CancellationException("left") else picture
        }
        launch {
            try {
                reader.read(context, EmbeddedCoverOriginal("first", emptyList()), 32, Bitmap.Config.ARGB_8888)
            } catch (left: CancellationException) {
                cancelled = true
                throw left
            }
        }.join()

        assertTrue("取消不能当成普通的读取失败", cancelled)
        assertNotNull(reader.read(context, EmbeddedCoverOriginal("next", emptyList()), 32, Bitmap.Config.ARGB_8888))
    }

    private fun assertLeftBehind(picture: () -> ByteArray?) = runBlocking {
        var finished = false
        var cancelled = false
        launch {
            val reader = EmbeddedCoverOriginalReader { _, _ ->
                this@launch.cancel()
                picture()
            }
            try {
                reader.read(context, original("song"), 32, Bitmap.Config.ARGB_8888)
                finished = true
            } catch (left: CancellationException) {
                cancelled = true
                throw left
            }
        }.join()

        assertTrue(cancelled)
        assertFalse(finished)
    }

    private fun sharper(picture: ByteArray, sidePx: Int): Bitmap =
        (decodeOriginalCover(picture, sidePx, Bitmap.Config.ARGB_8888) as OriginalCover.Sharper).bitmap

    /** 纯色图压完很小，后面补上空字节，凑成当初会被缩小的大图 */
    private fun large(picture: ByteArray): ByteArray = picture.copyOf(MAX_EMBEDDED_COVER_CACHE_BYTES + 1)

    private fun original(key: String) = EmbeddedCoverOriginal(embeddedCoverFileName(key), listOf(Uri.fromFile(audio).toString()))

    private fun localSong() = SongItem(
        id = 1L, name = "Song", artist = "Artist", album = "Album", albumId = 0L, durationMs = 1L, coverUrl = null,
        mediaUri = Uri.fromFile(audio).toString(), localFilePath = audio.absolutePath
    )

    private fun withEmbeddedPicture(picture: ByteArray, block: suspend (List<MediaMetadataRetriever>) -> Unit) {
        mockConstruction(MediaMetadataRetriever::class.java) { retriever, _ ->
            `when`(retriever.embeddedPicture).thenReturn(picture)
        }.use { construction -> runBlocking { block(construction.constructed()) } }
    }

    private fun png(width: Int, height: Int): ByteArray = ByteArrayOutputStream().use { output ->
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", output)
        output.toByteArray()
    }
}
