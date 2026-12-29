@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

private const val FLV_HAS_VIDEO = 1
private const val FLV_HAS_AUDIO = 4
private const val TAGS = 2_000
private const val TAG_BYTES = 1_000
private const val AAC_PACKET = 24

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class AudioSampleReaderTest {
    private var served = 0L

    /** 很大的无声视频也只读开头，不用读到底才知道没有声音 */
    @Test
    fun `a video without a sound track is given up at once`() {
        reader(flv(FLV_HAS_VIDEO)).use { reader ->
            assertThrows(IOException::class.java) { reader.readFormat { true } }
        }
        assertTrue("read $served bytes", served < TAGS * TAG_BYTES / 10)
    }

    @Test
    fun `looking for the sound track can be stopped`() {
        reader(flv(FLV_HAS_VIDEO or FLV_HAS_AUDIO)).use { reader ->
            var asked = 0
            assertNull(reader.readFormat { ++asked < 5 })
            assertEquals(5, asked)
        }
        assertTrue("read $served bytes", served < TAGS * TAG_BYTES / 10)
    }

    /** 声音只有开头一点点、后面全是画面的录屏：停下来以后不能还把整个文件读完 */
    @Test
    fun `looking for the next packet can be stopped`() {
        reader(flvWithBriefSound()).use { reader ->
            assertEquals(MimeTypes.AUDIO_AAC, reader.readFormat { true }?.sampleMimeType)
            assertEquals(AAC_PACKET, reader.next { true })
            var asked = 0
            assertNull(reader.next { ++asked < 5 })
            assertEquals(5, asked)
        }
        assertTrue("read $served bytes", served < TAGS * TAG_BYTES / 10)
    }

    private fun reader(file: ByteArray) = AudioSampleReader(CountingSource(file), Uri.parse("file:///clip.flv"))

    /** 声明了哪几条轨道，后面却只有脚本数据 */
    private fun flv(tracks: Int): ByteArray = file(tracks) { repeat(TAGS) { tag(type = 18, ByteArray(TAG_BYTES)) } }

    /** 开头有一包声音，后面全是画面 */
    private fun flvWithBriefSound(): ByteArray = file(FLV_HAS_VIDEO or FLV_HAS_AUDIO) {
        // 44.1 kHz 双声道 AAC：先是编码参数，再是一包数据
        tag(type = 8, byteArrayOf(0xAF.toByte(), 0, 0x12, 0x10))
        tag(type = 8, byteArrayOf(0xAF.toByte(), 1) + ByteArray(AAC_PACKET))
        // AVC 也一样：没有参数集的编码参数，再是一个个关键帧
        tag(type = 9, byteArrayOf(0x17, 0, 0, 0, 0, 1, 0, 0, 0, 0xFF.toByte(), 0xE0.toByte(), 0))
        val frame = ByteBuffer.allocate(TAG_BYTES).put(0x17).put(1).put(ByteArray(3)).putInt(TAG_BYTES - 9).array()
        repeat(TAGS) { tag(type = 9, frame) }
    }

    private fun file(tracks: Int, tags: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(200 + TAGS * (15 + TAG_BYTES)).run {
        put("FLV".toByteArray()).put(1).put(tracks.toByte()).putInt(9).putInt(0)
        tags()
        array().copyOf(position())
    }

    private fun ByteBuffer.tag(type: Byte, body: ByteArray) {
        put(type).put(0).putShort(body.size.toShort()).putInt(0).put(ByteArray(3)).put(body).putInt(11 + body.size)
    }

    private inner class CountingSource(
        file: ByteArray,
        private val bytes: DataSource = ByteArrayDataSource(file)
    ) : DataSource by bytes {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            bytes.read(buffer, offset, length).also { if (it != C.RESULT_END_OF_INPUT) served += it }
    }
}
