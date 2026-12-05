package moe.ouom.neriplayer.core.player.lan.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanQueueArtworkBitmapTest {
    @Test fun largeCoversBecomeSmallAspectPreservingPngWithoutRecyclingTheImageLoadersBitmap() {
        val original = Bitmap.createBitmap(2048, 512, Bitmap.Config.ARGB_8888)
        original.eraseColor(Color.BLUE)
        try {
            val encoded = encodeLanQueueArtwork(original, 128)
            assertNotNull("queue covers must be encoded for a LAN-only member", encoded)
            val bytes = requireNotNull(encoded)
            assertTrue(bytes.size < 256 * 1024)
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            try {
                assertEquals(128, decoded.width)
                assertEquals(32, decoded.height)
                assertEquals(Color.BLUE, decoded.getPixel(64, 16))
            } finally { decoded.recycle() }
            assertFalse(original.isRecycled)
            assertEquals(2048, original.width)
        } finally { original.recycle() }
    }

    @Test fun smallCoversKeepTheirSizeAndRemainUsableByTheHost() {
        val original = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
        try {
            val encoded = encodeLanQueueArtwork(original, 128)
            assertNotNull(encoded)
            val bytes = requireNotNull(encoded)
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            try { assertEquals(32, decoded.width); assertEquals(16, decoded.height) }
            finally { decoded.recycle() }
            assertFalse(original.isRecycled)
        } finally { original.recycle() }
    }
}
