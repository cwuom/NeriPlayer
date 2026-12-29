package moe.ouom.neriplayer.ui.effect.glass.adaptive

import android.app.Application
import android.view.Display
import android.view.FrameMetrics
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality.Default
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality.Low
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.FrameMetricsBuilder
import org.robolectric.shadows.ShadowDisplayManager

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AdaptiveBlurEffectTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val screen = SimulatedScreen()
    private lateinit var adaptive: AdaptiveBlurQuality
    private var blurOnScreen by mutableStateOf(true)
    private var conditions by mutableStateOf(
        BlurConditions(storedQuality = Default, chosenByUser = false, lens = false, enhanced = false, powerPressure = false)
    )

    /** 界面先后画出来的画质 */
    private val shown = mutableListOf<AdvancedBlurQuality>()

    @Before
    fun startWithoutAnyMeasurement() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        MeasuredBlurStore.openPreferences(application).edit().clear().commit()
        adaptive = AdaptiveBlurQuality(MeasuredBlurStore(application), CompletableDeferred(MeasuredBlur()))
    }

    @Test
    fun `the blur only changes while the app is in the background`() {
        openApp()

        scroll(gpuMs = 30f)
        assertEquals("the user is looking at it", listOf(Default), shown)

        leaveAndReturn()
        assertEquals(listOf(Default, Low), shown)
    }

    /** 屏幕降到 60 Hz 时够快，不等于升回 120 Hz 也够快 */
    @Test
    fun `a 120 Hz phone is not settled while its screen runs at 60 Hz`() {
        offer120Hz()
        openApp()
        scroll(gpuMs = 11f, seconds = 15f)

        shadowOf(display()).setRefreshRate(120f)
        scroll(gpuMs = 11f, seconds = 15f)
        leaveAndReturn()

        assertEquals(listOf(Default, Low), shown)
    }

    /** 放着歌不动，屏幕一直停在 60 Hz，早就看不出什么了；手一滑回到 120 Hz 才跟不上 */
    @Test
    fun `scrolling after a long quiet time at 60 Hz is measured again`() {
        offer120Hz()
        openApp()
        repeat(4) { scroll(gpuMs = 11f, seconds = 15f) }

        shadowOf(display()).setRefreshRate(120f)
        composeRule.onNodeWithTag(PAGE).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        scroll(gpuMs = 11f, seconds = 15f)
        leaveAndReturn()

        assertEquals(listOf(Default, Low), shown)
    }

    @Test
    fun `rotating the phone is not a chance to change the blur`() {
        openApp()
        scroll(gpuMs = 30f)

        composeRule.activityRule.scenario.recreate()
        assertEquals("the new screen appears at once", Default, adaptive.qualityFor(conditions))
    }

    @Test
    fun `a phone that keeps up looks the same for good`() {
        openApp()
        scroll(gpuMs = 5f)
        // 已经量完，之后再慢也不归模糊管
        scroll(gpuMs = 40f)
        leaveAndReturn()

        assertEquals(listOf(Default), shown)
    }

    @Test
    fun `a slow player page is not blamed on the blur behind it`() {
        openApp()
        composeRule.runOnIdle { blurOnScreen = false }
        scroll(gpuMs = 30f)
        leaveAndReturn()
        assertEquals(listOf(Default), shown)

        composeRule.runOnIdle { blurOnScreen = true }
        scroll(gpuMs = 30f)
        leaveAndReturn()
        assertEquals(listOf(Default, Low), shown)
    }

    @Test
    fun `nothing is measured in battery saver`() {
        conditions = conditions.copy(powerPressure = true)
        openApp()
        scroll(gpuMs = 30f)
        leaveAndReturn()

        assertEquals(listOf(Default), shown)
    }

    @Test
    fun `the user's own choice wins at once`() {
        openApp()
        scroll(gpuMs = 30f)
        leaveAndReturn()

        composeRule.runOnIdle { conditions = conditions.copy(storedQuality = Default, chosenByUser = true) }
        composeRule.waitForIdle()
        scroll(gpuMs = 30f)
        leaveAndReturn()

        assertEquals(listOf(Default, Low, Default), shown)
    }

    private fun openApp() {
        composeRule.setContent {
            val quality = adaptive.qualityFor(conditions)
            SideEffect { if (shown.lastOrNull() != quality) shown += quality }
            AdaptiveBlurEffect(adaptive, conditions) { blurOnScreen }
            Column(Modifier.testTag(PAGE).size(200.dp).verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(4000.dp))
            }
        }
        composeRule.waitForIdle()
    }

    /** 在窗口里滑一阵；Robolectric 不画图，由测试代替系统上报每一帧 */
    private fun scroll(gpuMs: Float, seconds: Float = 30f) {
        composeRule.runOnIdle {
            val window = shadowOf(composeRule.activity.window)
            screen.scroll(display().refreshRate, seconds, gpuMs = gpuMs).forEach { window.reportOnFrameMetricsAvailable(it.asMetrics()) }
        }
        composeRule.waitForIdle()
    }

    private fun display(): Display = checkNotNull(composeRule.activity.window.decorView.display)

    private fun offer120Hz() {
        val modes = listOf(60f, 120f).mapIndexed { index, hz ->
            ShadowDisplayManager.ModeBuilder.modeBuilder(index + 1).setWidth(1080).setHeight(1920).setRefreshRate(hz).build()
        }
        ShadowDisplayManager.setSupportedModes(display().displayId, *modes.toTypedArray())
        shadowOf(display()).setRefreshRate(60f)
    }

    private fun Frame.asMetrics(): FrameMetrics = FrameMetricsBuilder()
        .setMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP, vsyncNanos)
        .setMetric(FrameMetrics.GPU_DURATION, gpuNanos)
        .build()

    private fun leaveAndReturn() {
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
    }

    private companion object {
        const val PAGE = "page"
    }
}
