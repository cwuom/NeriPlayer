package moe.ouom.neriplayer.util.platform

import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowMetrics
import moe.ouom.neriplayer.activity.NowPlayingOrientationState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FoldableOrientationPolicyTest {

    @Test
    fun smallestWidthUsesTheShorterSideInDp() {
        assertEquals(392, smallestWidthDpOf(1080, 2520, 440))
        assertEquals(392, smallestWidthDpOf(2520, 1080, 440))
        assertEquals(808, smallestWidthDpOf(2224, 2488, 440))
    }

    @Test
    fun unknownMetricsDoNotInventADisplaySize() {
        assertEquals(0, smallestWidthDpOf(0, 2488, 440))
        assertEquals(0, smallestWidthDpOf(2224, 2488, 0))
        assertEquals(411, resolveOrientationPolicySmallestWidthDp(411, 0, 0, 0))
    }

    @Test
    fun unfoldedInnerScreenUnlocksTheOrientationWhileTheWindowIsStillPhoneSized() {
        // 外屏锁竖屏后展开：窗口还停在手机宽度，屏幕已经是内屏
        val policyWidth = resolveOrientationPolicySmallestWidthDp(
            windowSmallestWidthDp = 392,
            maximumWindowWidthPx = 2224,
            maximumWindowHeightPx = 2488,
            densityDpi = 440
        )

        assertEquals(808, policyWidth)
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            NowPlayingOrientationState().requestedOrientation(policyWidth)
        )
    }

    @Test
    fun outerScreenKeepsThePhonePortraitLock() {
        val policyWidth = resolveOrientationPolicySmallestWidthDp(392, 1080, 2520, 440)

        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            NowPlayingOrientationState().requestedOrientation(policyWidth)
        )
    }

    @Test
    fun splitScreenOnALargeDisplayIsNotTreatedAsAPhone() {
        // 平板分屏时窗口窄于 600dp，但锁方向在多窗口里本就无效，也不应把设备当手机
        assertEquals(800, resolveOrientationPolicySmallestWidthDp(400, 2560, 1600, 320))
    }

    @Test
    @Config(sdk = [34])
    fun activityReadsTheMaximumWindowWithItsOwnDensity() {
        val activity = activityWith(
            windowSmallestWidthDp = 392,
            maximumWindowMetrics = WindowMetrics(Rect(0, 0, 2224, 2488), WindowInsets.CONSUMED, 2.75f)
        )

        assertEquals(808, activity.orientationPolicySmallestWidthDp())
        activity.lockPortraitIfPhone()
        verify(activity).requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @Test
    @Config(sdk = [34])
    fun activityOnTheOuterScreenStaysLocked() {
        val activity = activityWith(
            windowSmallestWidthDp = 392,
            maximumWindowMetrics = WindowMetrics(Rect(0, 0, 1080, 2520), WindowInsets.CONSUMED, 2.75f)
        )

        activity.lockPortraitIfPhone()
        verify(activity).requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    @Test
    @Config(sdk = [34])
    fun shortCarWindowKeepsTheSystemOrientationWithTheMaximumWindowWidth() {
        // 车机整块屏幕的短边也不足 600dp，最大窗口宽度不能让它重新锁回竖屏
        val activity = activityWith(
            windowSmallestWidthDp = 480,
            maximumWindowMetrics = WindowMetrics(Rect(0, 0, 1280, 480), WindowInsets.CONSUMED, 1f),
            uiMode = Configuration.UI_MODE_TYPE_CAR or Configuration.UI_MODE_NIGHT_YES
        )

        assertEquals(480, activity.orientationPolicySmallestWidthDp())
        activity.lockPortraitIfPhone()
        verify(activity).requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @Test
    @Config(sdk = [30], qualifiers = "xxhdpi")
    fun beforeWindowMetricsDensityTheSystemDensityIsUsed() {
        val activity = activityWith(
            windowSmallestWidthDp = 360,
            maximumWindowMetrics = WindowMetrics(Rect(0, 0, 2208, 1840), WindowInsets.CONSUMED)
        )

        assertEquals(1840 * 160 / Resources.getSystem().displayMetrics.densityDpi,
            activity.orientationPolicySmallestWidthDp())
    }

    @Test
    @Config(sdk = [34])
    fun unreadableWindowMetricsFallBackToTheCurrentWindow() {
        val activity = activityWith(windowSmallestWidthDp = 411, maximumWindowMetrics = null)

        assertEquals(411, activity.orientationPolicySmallestWidthDp())
        activity.lockPortraitIfPhone()
        verify(activity).requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    private fun activityWith(
        windowSmallestWidthDp: Int,
        maximumWindowMetrics: WindowMetrics?,
        uiMode: Int = Configuration.UI_MODE_TYPE_NORMAL
    ): Activity {
        val configuration = Configuration().apply {
            smallestScreenWidthDp = windowSmallestWidthDp
            this.uiMode = uiMode
        }
        val resources = mock(Resources::class.java).also { `when`(it.configuration).thenReturn(configuration) }
        val windowManager = maximumWindowMetrics?.let { metrics ->
            mock(WindowManager::class.java).also { `when`(it.maximumWindowMetrics).thenReturn(metrics) }
        }
        return mock(Activity::class.java).also {
            `when`(it.resources).thenReturn(resources)
            `when`(it.windowManager).thenReturn(windowManager)
        }
    }
}
