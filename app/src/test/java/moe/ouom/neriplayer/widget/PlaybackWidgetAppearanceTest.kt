package moe.ouom.neriplayer.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.content.res.Configuration
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.graphics.ColorUtils
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackWidgetAppearanceTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `mini metadata sits just above the controls to leave the cover visible`() {
        val root = render(R.layout.widget_playback_2x2, PlaybackWidgetSize(180, 180), true, false, null)
        val subtitle = root.findViewById<View>(R.id.widget_subtitle)
        val controls = root.findViewById<View>(R.id.widget_controls)
        val metadataBounds = Rect(0, 0, subtitle.width, subtitle.height)
        root.offsetDescendantRectToMyCoords(subtitle, metadataBounds)
        val controlsBounds = Rect(0, 0, controls.width, controls.height)
        root.offsetDescendantRectToMyCoords(controls, controlsBounds)
        assertEquals(dp(6), controlsBounds.top - metadataBounds.bottom)
        assertTrue(metadataBounds.top >= dp(60))
    }

    @Test
    @Config(sdk = [28, 35])
    fun `mini footer remains readable over bright artwork in small hosts and large fonts`() {
        val artwork = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        try {
            listOf(1f, 1.5f).forEach { scale ->
                val configuration = Configuration(context.resources.configuration).apply { fontScale = scale }
                val themed = context.createConfigurationContext(configuration)
                listOf(PlaybackWidgetSize(110, 110), PlaybackWidgetSize(110, 180),
                    PlaybackWidgetSize(180, 180), PlaybackWidgetSize(300, 240)).forEach { size ->
                    listOf(true, false).forEach { bitmaps ->
                        val root = render(R.layout.widget_playback_2x2, size, bitmaps, false, artwork, themed)
                        val background = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                        try {
                            val canvas = Canvas(background)
                            root.findViewById<View>(R.id.widget_theme_background).let {
                                if (it.visibility == View.VISIBLE) it.draw(canvas)
                            }
                            root.findViewById<View>(R.id.widget_album_shell).draw(canvas)
                            listOf(R.id.widget_title, R.id.widget_subtitle).forEach { id ->
                                val text = root.findViewById<TextView>(id)
                                if (text.visibility == View.VISIBLE) {
                                    val bounds = Rect(0, 0, text.width, text.height)
                                    root.offsetDescendantRectToMyCoords(text, bounds)
                                    val pixel = background.getPixel(bounds.centerX(), bounds.top.coerceAtLeast(0))
                                    assertEquals(255, Color.alpha(pixel))
                                    assertTrue("Text loses contrast at $size, font=$scale, bitmaps=$bitmaps: $bounds",
                                        ColorUtils.calculateContrast(text.currentTextColor, pixel) >= 4.5)
                                }
                            }
                        } finally {
                            background.recycle()
                        }
                    }
                }
            }
        } finally {
            artwork.recycle()
        }
    }

    @Test
    @Config(sdk = [28, 35])
    fun `transparent cards do not restore their surface or mini artwork in the bitmap fallback`() {
        val artwork = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        try {
            listOf(R.layout.widget_playback_4x1, R.layout.widget_playback_4x2,
                R.layout.widget_playback_4x2_expanded, R.layout.widget_playback_2x2)
                .forEach { layout ->
                    listOf(true, false).forEach { includeBitmaps ->
                        val root = render(layout, PlaybackWidgetSize(340, 180), includeBitmaps, true, artwork)
                        assertEquals(View.GONE, root.findViewById<View>(R.id.widget_theme_background).visibility)
                        assertEquals(View.GONE, root.findViewById<View>(R.id.widget_fallback_background).visibility)
                        assertEquals(Color.WHITE, root.findViewById<TextView>(R.id.widget_title).currentTextColor)
                        if (layout == R.layout.widget_playback_2x2) {
                            assertEquals(View.GONE, root.findViewById<View>(R.id.widget_album_shell).visibility)
                            assertEquals(View.GONE, root.findViewById<View>(R.id.widget_album_scrim).visibility)
                        }
                        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                        try {
                            root.draw(Canvas(bitmap))
                            assertEquals(0, Color.alpha(bitmap.getPixel(root.width / 2, 0)))
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
        } finally {
            artwork.recycle()
        }
    }

    @Test
    fun `tall launcher slots keep the strip and full card backgrounds proportional`() {
        listOf(R.layout.widget_playback_4x1 to 85, R.layout.widget_playback_4x2 to 204).forEach { (layout, height) ->
            val root = render(layout, PlaybackWidgetSize(340, 300), true, false, null)
            assertEquals(dp(height), root.findViewById<View>(R.id.widget_main_content).height)
            val title = root.findViewById<View>(R.id.widget_title)
            assertTrue(title.width > 0 && title.height > 0)
            assertEquals(dp(300), root.height)
        }
    }

    private fun render(
        layout: Int,
        size: PlaybackWidgetSize,
        includeBitmaps: Boolean,
        transparent: Boolean,
        artwork: Bitmap?,
        ctx: android.content.Context = context,
    ): ViewGroup {
        val views = PlaybackWidgetUpdater.buildRemoteViews(ctx, layout, PlaybackWidgetState.idle(ctx),
            buildPlaybackWidgetVisuals(artwork), size, includeBitmaps, transparent)
        val parcel = Parcel.obtain()
        val copy = try {
            views.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            RemoteViews.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
        return (copy.apply(ctx, FrameLayout(ctx)) as ViewGroup).also { root ->
            root.measure(View.MeasureSpec.makeMeasureSpec(dp(size.widthDp), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(size.heightDp), View.MeasureSpec.EXACTLY))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
}
