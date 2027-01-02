package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.animation.LocalPageOnScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 音柱什么时候动、什么时候停。时钟由测试拨 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class BarsMotionTest {
    @get:Rule val rule = createComposeRule()
    private var active by mutableStateOf(false)
    private var playing by mutableStateOf(true)
    private var onScreen by mutableStateOf(true)
    private lateinit var motion: BarsMotion

    @Before
    fun show() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalPageOnScreen provides onScreen) {
                motion = rememberBarsMotion(active, active && playing)
            }
        }
        pass(1_500)
    }

    private fun pass(millis: Long) {
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(millis)
    }

    /** 静止时正好是原来的一半高 */
    private fun heightOf(bar: Int) = motion.shape(0.5f, bar, STAGE_BARS)

    @Test
    fun `it is fully risen and still before anything plays`() {
        assertEquals(0.5f, heightOf(0), 0.001f)
        assertEquals(0.5f, heightOf(STAGE_BARS - 1), 0.001f)
        assertEquals(0f, motion.phase, 0f)
    }

    @Test
    fun `starting sends a wave through and then it flows on`() {
        active = true
        pass(300)
        assertTrue("the left bars swell first", heightOf(0) > 0.6f)
        pass(1_500)
        assertEquals(0.5f, heightOf(0), 0.001f)
        val before = motion.phase
        pass(500)
        assertNotEquals(before, motion.phase)
    }

    @Test
    fun `stopping in the middle of the wave still brings the bars back`() {
        active = true
        pass(500)
        assertTrue((0 until STAGE_BARS).any { heightOf(it) > 0.6f })
        active = false
        pass(2_000)
        for (bar in 0 until STAGE_BARS) assertEquals(0.5f, heightOf(bar), 0.001f)
    }

    @Test
    fun `it comes to rest when paused and stays put out of sight`() {
        active = true
        pass(3_000)
        playing = false
        pass(6_000)
        assertTrue(motion.resting)
        val paused = motion.phase
        pass(1_000)
        assertEquals(paused, motion.phase, 0f)

        playing = true
        pass(2_000)
        onScreen = false
        pass(100)
        val hidden = motion.phase
        pass(2_000)
        assertEquals(hidden, motion.phase, 0f)
    }
}
