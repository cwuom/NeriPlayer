package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.local.media.tags.normalizeEmbeddedCoverForContainerImpl
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import java.io.OutputStream

class LocalMediaEmbeddedCoverContainerNormalizationTest {
    private val source = byteArrayOf(1, 2, 3, 4)

    @Test
    fun `non mp4 containers keep the cover bytes with a normalized mime type`() {
        val flac = normalizeEmbeddedCoverForContainerImpl(source, "IMAGE/JPG", "flac")
        val mp3 = normalizeEmbeddedCoverForContainerImpl(source, null, "mp3")
        val ogg = normalizeEmbeddedCoverForContainerImpl(source, "image/webp", "ogg")

        assertSame(source, flac?.first)
        assertEquals("image/jpeg", flac?.second)
        assertSame(source, mp3?.first)
        assertEquals("image/jpeg", mp3?.second)
        assertSame(source, ogg?.first)
        assertEquals("image/webp", ogg?.second)
    }

    @Test
    fun `mp4 containers keep jpeg and png covers as they are`() {
        val png = normalizeEmbeddedCoverForContainerImpl(source, "image/png", " M4A ")
        val jpeg = normalizeEmbeddedCoverForContainerImpl(source, "image/pjpeg", "mp4")

        assertSame(source, png?.first)
        assertEquals("image/png", png?.second)
        assertSame(source, jpeg?.first)
        assertEquals("image/jpeg", jpeg?.second)
    }

    @Test
    fun `mp4 containers re-encode other cover formats as jpeg`() {
        val encoded = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val bitmap = mock(Bitmap::class.java)
        doAnswer { invocation ->
            invocation.getArgument<OutputStream>(2).write(encoded)
            true
        }.`when`(bitmap).compress(any(), anyInt(), any())

        mockStatic(BitmapFactory::class.java).use { decoder ->
            decoder.`when`<Bitmap> {
                BitmapFactory.decodeByteArray(eq(source), eq(0), eq(source.size), any(BitmapFactory.Options::class.java))
            }.thenAnswer { invocation ->
                val options = invocation.getArgument<BitmapFactory.Options>(3)
                if (options.inJustDecodeBounds) {
                    options.outWidth = 640
                    options.outHeight = 640
                    null
                } else {
                    bitmap
                }
            }

            val result = normalizeEmbeddedCoverForContainerImpl(source, "image/webp", "m4a")

            assertArrayEquals(encoded, result?.first)
            assertEquals("image/jpeg", result?.second)
        }
        verify(bitmap).compress(any(), eq(95), any())
        verify(bitmap).recycle()
    }

    @Test
    fun `mp4 covers that cannot be decoded are dropped`() {
        mockStatic(BitmapFactory::class.java).use { decoder ->
            assertNull(normalizeEmbeddedCoverForContainerImpl(source, "image/gif", "m4a"))
            decoder.verify {
                BitmapFactory.decodeByteArray(eq(source), eq(0), eq(source.size), any(BitmapFactory.Options::class.java))
            }
        }
    }
}
