package moe.ouom.neriplayer.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Process
import android.util.TypedValue
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class PlaybackWidgetProviderInfoTest {
    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun transparentWidgetsKeepTheSameLauncherSizeAndResizeSupport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providers = AppWidgetManager.getInstance(context).getInstalledProvidersForPackage(
            context.packageName, Process.myUserHandle(),
        ).associateBy { it.provider }
        transparentProviders().forEach { (original, transparent) ->
            val originalInfo = checkNotNull(providers[ComponentName(context, original)])
            val transparentInfo = checkNotNull(providers[ComponentName(context, transparent)]) {
                "Transparent provider ${transparent.simpleName} is not installed"
            }
            assertEquals(originalInfo.minWidth, transparentInfo.minWidth)
            assertEquals(originalInfo.minHeight, transparentInfo.minHeight)
            assertEquals(originalInfo.minResizeWidth, transparentInfo.minResizeWidth)
            assertEquals(originalInfo.minResizeHeight, transparentInfo.minResizeHeight)
            assertEquals(originalInfo.resizeMode, transparentInfo.resizeMode)
            assertEquals(originalInfo.targetCellWidth, transparentInfo.targetCellWidth)
            assertEquals(originalInfo.targetCellHeight, transparentInfo.targetCellHeight)
            assertEquals(transparentInfo.initialLayout, transparentInfo.previewLayout)
            assertTrue(transparentInfo.previewImage != 0)
        }
    }

    @Test
    fun transparentWidgetsStartWithVisibleContentOnATransparentBackground() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val providers = AppWidgetManager.getInstance(context).getInstalledProvidersForPackage(
            context.packageName, Process.myUserHandle(),
        ).associateBy { it.provider }
        instrumentation.runOnMainSync {
            transparentProviders().forEach { (_, transparent) ->
                val info = checkNotNull(providers[ComponentName(context, transparent)])
                val root = RemoteViews(context.packageName, info.initialLayout)
                    .apply(context, FrameLayout(context))
                val width = info.minWidth.coerceAtLeast(1)
                val height = info.minHeight.coerceAtLeast(1)
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
                val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    root.draw(Canvas(image))
                    val pixels = IntArray(width * height)
                    image.getPixels(pixels, 0, width, 0, 0, width, height)
                    assertTrue("Initial content must be visible", pixels.any { Color.alpha(it) > 0 })
                    assertTrue("Initial content must preserve the wallpaper",
                        pixels.count { Color.alpha(it) == 0 } > pixels.size / 2)
                } finally {
                    image.recycle()
                }
            }
        }
    }

    private fun transparentProviders(): List<Pair<Class<*>, Class<*>>> = listOf(
        NeriPlayerPlaybackWidgetProvider::class.java to NeriPlayerTransparentPlaybackWidgetProvider::class.java,
        NeriPlayerCompactWidgetProvider::class.java to NeriPlayerTransparentCompactWidgetProvider::class.java,
        NeriPlayerStripWidgetProvider::class.java to NeriPlayerTransparentStripWidgetProvider::class.java,
    )

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun stripWidgetDefaultsToOneRowAndAllowsHorizontalResizing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val provider = ComponentName(context, NeriPlayerStripWidgetProvider::class.java)
        val providerInfo = checkNotNull(
            AppWidgetManager.getInstance(context).getInstalledProvidersForPackage(
                context.packageName,
                Process.myUserHandle(),
            ).firstOrNull { it.provider == provider },
        ) { "Strip widget provider is not installed" }

        assertEquals(4, providerInfo.targetCellWidth)
        assertEquals(1, providerInfo.targetCellHeight)
        assertEquals(AppWidgetProviderInfo.RESIZE_HORIZONTAL, providerInfo.resizeMode)
        assertEquals(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                PLAYBACK_WIDGET_DEFAULT_STRIP_HEIGHT_DP.toFloat(),
                context.resources.displayMetrics,
            ).roundToInt(),
            providerInfo.minHeight,
        )
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun fullWidgetDefaultsToTwoRowsAndAllowsVerticalResizing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val appWidgetManager = AppWidgetManager.getInstance(context)
        val provider = ComponentName(context, NeriPlayerPlaybackWidgetProvider::class.java)
        val providerInfo = checkNotNull(
            appWidgetManager.getInstalledProvidersForPackage(
                context.packageName,
                Process.myUserHandle(),
            ).firstOrNull { it.provider == provider },
        ) { "Playback widget provider is not installed" }

        assertTrue(
            providerInfo.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0,
        )
        assertEquals(
            AppWidgetProviderInfo.RESIZE_VERTICAL,
            providerInfo.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL,
        )
        assertEquals(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                PLAYBACK_WIDGET_DEFAULT_HEIGHT_DP.toFloat(),
                context.resources.displayMetrics,
            ).roundToInt(),
            providerInfo.minHeight,
        )
        assertEquals(2, providerInfo.targetCellHeight)
    }
}
