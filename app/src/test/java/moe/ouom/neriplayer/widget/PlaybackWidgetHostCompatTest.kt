package moe.ouom.neriplayer.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Bundle
import android.os.Parcel
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.RemoteViews
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class PlaybackWidgetHostCompatTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `honor is recognised from either the manufacturer or the brand`() {
        assertTrue(isHonorPlaybackWidgetHost("HONOR", "HONOR"))
        assertTrue(isHonorPlaybackWidgetHost("HUAWEI", "Honor"))
        assertTrue(isHonorPlaybackWidgetHost(" honor ", null))
        assertFalse(isHonorPlaybackWidgetHost("HUAWEI", "HUAWEI"))
        assertFalse(isHonorPlaybackWidgetHost("OnePlus", "OnePlus"))
        assertFalse(isHonorPlaybackWidgetHost(null, null))
    }

    @Test
    @Config(sdk = [35])
    fun `honor gets one portrait size even when the host reports responsive sizes`() {
        useDevice("HONOR")

        assertFalse(usesResponsivePlaybackWidgetRemoteViews())
        assertEquals(listOf(PlaybackWidgetSize(250, 180)),
            playbackWidgetSizeVariantsFromOptions(responsiveOptions(), hasProgress = true))
        val views = PlaybackWidgetUpdater.buildRemoteViewsForSizes(context, R.layout.widget_playback_4x2,
            PlaybackWidgetState.idle(context), buildPlaybackWidgetVisuals(null),
            listOf(PlaybackWidgetSize(420, 240), PlaybackWidgetSize(250, 110)))
        assertEquals(R.layout.widget_playback_4x2_expanded, views.layoutId)
    }

    @Test
    @Config(sdk = [35])
    fun `other launchers keep the responsive host sizes`() {
        useDevice("Google")

        assertTrue(usesResponsivePlaybackWidgetRemoteViews())
        assertEquals(listOf(PlaybackWidgetSize(250, 110), PlaybackWidgetSize(344, 180)),
            playbackWidgetSizeVariantsFromOptions(responsiveOptions(), hasProgress = true))
    }

    @Test
    @Config(sdk = [35])
    fun `honor card leaves layout params alpha and progress tint to the xml`() {
        useDevice("HONOR")

        val card = render(transparent = false)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT,
            card.findViewById<View>(R.id.widget_main_content).layoutParams.height)
        val playPause = card.findViewById<View>(R.id.widget_play_pause_touch)
        assertFalse(playPause.isEnabled)
        assertEquals(1f, playPause.alpha)
        assertNull(render(transparent = true).findViewById<ProgressBar>(R.id.widget_progress).progressTintList)
    }

    @Test
    @Config(sdk = [35])
    fun `other launchers keep the Android 12 card bounds alpha and progress tint`() {
        useDevice("Google")

        val card = render(transparent = false)
        assertNotEquals(ViewGroup.LayoutParams.MATCH_PARENT,
            card.findViewById<View>(R.id.widget_main_content).layoutParams.height)
        assertEquals(0.5f, card.findViewById<View>(R.id.widget_play_pause_touch).alpha)
        assertNotNull(render(transparent = true).findViewById<ProgressBar>(R.id.widget_progress).progressTintList)
    }

    private fun useDevice(manufacturer: String) {
        ShadowBuild.setManufacturer(manufacturer)
        ShadowBuild.setBrand(manufacturer)
    }

    private fun responsiveOptions() = Bundle().apply {
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 344)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
        putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 180)
        putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, arrayListOf(SizeF(250f, 110f), SizeF(344f, 180f)))
    }

    private fun render(transparent: Boolean): ViewGroup {
        val size = PlaybackWidgetSize(340, 300)
        val views = PlaybackWidgetUpdater.buildRemoteViews(context, R.layout.widget_playback_4x2,
            PlaybackWidgetState.idle(context), buildPlaybackWidgetVisuals(null), size, transparent = transparent)
        val parcel = Parcel.obtain()
        val copy = try {
            views.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            RemoteViews.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
        return (copy.apply(context, FrameLayout(context)) as ViewGroup).also { root ->
            root.measure(View.MeasureSpec.makeMeasureSpec(dp(size.widthDp), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(size.heightDp), View.MeasureSpec.EXACTLY))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
}
