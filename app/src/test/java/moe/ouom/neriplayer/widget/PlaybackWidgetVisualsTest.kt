package moe.ouom.neriplayer.widget

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.core.graphics.set
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackWidgetVisualsTest {

    @Test
    fun `cover backdrop keeps sharp detail instead of blurring adjacent stripes`() {
        val artwork = createBitmap(192, 192).apply {
            for (x in 0 until width) for (y in 0 until height) {
                this[x, y] = if ((x / 8) % 2 == 0) Color.WHITE else Color.BLACK
            }
        }
        val backdrop = playbackWidgetBackdrop(artwork, PlaybackWidgetSize(192, 192), 16f)
        try {
            assertEquals(Color.WHITE, backdrop[67, 48])
            assertEquals(Color.BLACK, backdrop[75, 48])
            assertEquals(255, abs(Color.red(backdrop[71, 48]) - Color.red(backdrop[72, 48])))
            assertTrue(!artwork.isRecycled)
        } finally {
            backdrop.recycle()
            artwork.recycle()
        }
    }

    @Test
    fun `bright mini covers keep their original light footer and dark ink`() {
        val artwork = solidBitmap(192, 192, Color.WHITE)
        val backdrop = playbackWidgetCompactBackdrop(artwork, PlaybackWidgetSize(180, 180), 16f)
        val shaded = backdrop.bitmap
        try {
            assertEquals(Color.WHITE, shaded[90, 20])
            assertEquals(Color.WHITE, shaded[90, 170])
            assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(backdrop.textColor, Color.WHITE) >= 4.5)
            assertEquals(0, Color.alpha(shaded[0, 0]))
        } finally {
            shaded.recycle()
            artwork.recycle()
        }
    }

    @Test
    fun `mini footer uses its cropped content rather than the whole album to choose ink`() {
        val artwork = createBitmap(360, 180).apply {
            eraseColor(Color.BLACK)
            for (x in 90 until 270) for (y in 90 until height) this[x, y] = Color.WHITE
        }
        val backdrop = playbackWidgetCompactBackdrop(artwork, PlaybackWidgetSize(180, 180), 16f)
        try {
            assertEquals(Color.BLACK, backdrop.bitmap[90, 40])
            assertEquals(Color.WHITE, backdrop.bitmap[90, 160])
            assertTrue(androidx.core.graphics.ColorUtils.calculateLuminance(backdrop.textColor) < 0.1)
        } finally {
            backdrop.bitmap.recycle()
            artwork.recycle()
        }
    }

    @Test
    fun `mini artwork retains enough detail and the original aspect before host cropping`() {
        val artwork = solidBitmap(1024, 768, Color.BLUE)
        val visuals = buildPlaybackWidgetVisuals(artwork)
        try {
            val compact = requireNotNull(visuals.compactArtwork)
            assertEquals(512 to 384, compact.width to compact.height)
            val small = requireNotNull(visuals.artwork)
            assertEquals(192 to 192, small.width to small.height)
            assertTrue(!artwork.isRecycled)
        } finally {
            visuals.artwork?.recycle()
            visuals.compactArtwork?.recycle()
            visuals.primaryControl?.recycle()
            artwork.recycle()
        }
    }

    @Test
    fun `backdrop crops to the host aspect without stretching the artwork`() {
        val artwork = createBitmap(240, 120).apply {
            for (x in 0 until width) for (y in 0 until height) {
                this[x, y] = when {
                    x < 60 -> Color.RED
                    x >= 180 -> Color.GREEN
                    else -> Color.BLUE
                }
            }
        }
        val square = playbackWidgetBackdrop(artwork, PlaybackWidgetSize(120, 120), 12f)
        val wide = playbackWidgetBackdrop(artwork, PlaybackWidgetSize(240, 120), 12f)
        try {
            assertEquals(Color.BLUE, square[20, 60])
            assertEquals(Color.BLUE, square[100, 60])
            assertEquals(Color.RED, wide[20, 60])
            assertEquals(Color.BLUE, wide[120, 60])
            assertEquals(Color.GREEN, wide[220, 60])
            assertEquals(Color.RED, artwork[20, 60])
            assertTrue(!artwork.isRecycled)
        } finally {
            square.recycle()
            wide.recycle()
            artwork.recycle()
        }
    }

    @Test
    fun `visuals without artwork fall back to the default seed palette`() {
        val light = buildPlaybackWidgetVisuals(artwork = null)
        val dark = buildPlaybackWidgetVisuals(artwork = null, isDarkTheme = true)

        assertNull(light.artwork)
        assertNull(light.compactArtwork)
        assertNull(light.primaryControl)
        assertEquals(light.textPrimary, light.controlTint)
        assertEquals(Color.rgb(12, 24, 18), light.primaryControlTint)
        assertTrue(luminance(light.backgroundColor) > luminance(dark.backgroundColor))
        assertTrue(luminance(dark.textPrimary) > luminance(light.textPrimary))
    }

    @Test
    fun `small artwork is squared while the mini cover retains its aspect and tints the palette`() {
        val wideRed = solidBitmap(400, 300, Color.rgb(200, 30, 30))

        val visuals = buildPlaybackWidgetVisuals(wideRed)

        val compact = requireNotNull(visuals.compactArtwork)
        val small = requireNotNull(visuals.artwork)
        val primary = requireNotNull(visuals.primaryControl)
        assertEquals(400 to 300, compact.width to compact.height)
        assertEquals(192 to 192, small.width to small.height)
        assertEquals(96 to 96, primary.width to primary.height)
        assertEquals(0, Color.alpha(small[0, 0]))
        val background = visuals.backgroundColor
        assertTrue(Color.red(background) > Color.green(background))
        assertNotEquals(buildPlaybackWidgetVisuals(null).backgroundColor, background)
    }

    @Test
    fun `seed sampling ignores transparent pixels and weighs saturated colors`() {
        val transparent = buildPlaybackWidgetVisuals(solidBitmap(64, 64, Color.TRANSPARENT))
        val mixed = createBitmap(96, 96).apply {
            for (x in 0 until width) {
                for (y in 0 until height) {
                    this[x, y] = when ((x + y) % 4) {
                        0 -> Color.BLACK
                        1 -> Color.WHITE
                        2 -> Color.TRANSPARENT
                        else -> Color.rgb(20, 160, 40)
                    }
                }
            }
        }

        val gray = buildPlaybackWidgetVisuals(solidBitmap(64, 64, Color.rgb(112, 112, 112)))
        val green = buildPlaybackWidgetVisuals(mixed)

        assertEquals(gray.backgroundColor, transparent.backgroundColor)
        assertEquals(gray.textPrimary, transparent.textPrimary)
        assertTrue(Color.green(green.backgroundColor) > Color.red(green.backgroundColor))
        assertTrue(Color.green(green.backgroundColor) > Color.blue(green.backgroundColor))
    }

    private fun solidBitmap(width: Int, height: Int, color: Int): Bitmap =
        createBitmap(width, height).apply { eraseColor(color) }

    private fun luminance(color: Int): Int = Color.red(color) + Color.green(color) + Color.blue(color)
}
