package moe.ouom.neriplayer.ui.feedback

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** 从文件管理器打开歌曲会多开一个主界面，提示只能出现在用户看着的那个上 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FeedbackHostsTest {
    private val rule = createEmptyComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AppFeedbackRule()).around(rule)

    private val opened = mutableListOf<ActivityController<ComponentActivity>>()

    /** 前台界面的计数是全局的，少关一个就会影响后面的测试 */
    @After
    fun closeScreens() {
        opened.forEach { if (!it.get().isDestroyed) it.close() }
        assertFalse(AppFeedback.isAppVisible)
    }

    @Test
    fun `every notice shows on the screen in front`() {
        val covered = Screen().open()
        val front = Screen().open()
        covered.hide()

        listOf("first", "second", "third").forEach { text ->
            AppFeedback.show(message = text)
            assertEquals(text, front.notice())
            assertNull(covered.notice())
            front.dismiss()
        }
    }

    @Test
    fun `a new screen gets its notice while the old one is still leaving`() {
        val covered = Screen().open()
        covered.controller.pause()
        val front = Screen().open()

        AppFeedback.show(message = "file cannot be played")

        assertEquals("file cannot be played", front.notice())
        assertNull(covered.notice())
    }

    @Test
    fun `going back brings the notices back`() {
        val first = Screen().open()
        val second = Screen().open()
        first.hide()
        second.controller.close()
        first.controller.restart().resume()

        AppFeedback.show(message = "back again")

        assertEquals("back again", first.notice())
    }

    @Test
    fun `a screen without a notice bar in front gets a toast`() {
        val main = Screen().open()
        opened += Robolectric.buildActivity(ComponentActivity::class.java).setup()
        main.hide()
        ShadowToast.reset()

        AppFeedback.show(message = "signed in")

        assertEquals("signed in", latestToast())
        assertNull(main.notice())
    }

    @Test
    fun `a notice that waits behind another one moves to the new screen`() {
        val covered = Screen().open()
        listOf("showing", "waiting").forEach { AppFeedback.show(message = it) }
        assertEquals("showing", covered.notice())

        val front = Screen().open()
        covered.hide()

        assertEquals("waiting", front.notice())
        assertEquals("showing", covered.notice())
    }

    @Test
    fun `a notice that waits on the newer screen comes back with the user`() {
        val first = Screen().open()
        val second = Screen().open()
        first.hide()
        listOf("showing", "waiting").forEach { AppFeedback.show(message = it) }
        assertEquals("showing", second.notice())

        second.hide()
        assertNull(first.notice())
        first.controller.restart().resume()

        assertEquals("waiting", first.notice())
    }

    @Test
    fun `notices still waiting when a screen closes go to the next one`() {
        val old = Screen().open()
        AppFeedback.show(message = "showing")
        assertEquals("showing", old.notice())
        AppFeedback.show(message = "waiting")
        old.controller.close()

        val next = Screen().open()

        assertEquals("waiting", next.notice())
    }

    private inner class Screen {
        private val bar = SnackbarHostState()
        val controller: ActivityController<ComponentActivity> = Robolectric.buildActivity(ComponentActivity::class.java)

        fun open() = apply {
            opened += controller
            controller.create()
            controller.get().setContent {
                AppFeedbackHostEffect(bar)
                SnackbarHost(bar)
            }
            controller.start().postCreate(null).resume().visible()
            rule.waitForIdle()
        }

        fun hide() {
            controller.pause().stop()
            rule.waitForIdle()
        }

        fun notice(): String? {
            rule.waitForIdle()
            return bar.currentSnackbarData?.visuals?.message
        }

        fun dismiss() {
            bar.currentSnackbarData?.dismiss()
            rule.waitForIdle()
        }
    }
}
