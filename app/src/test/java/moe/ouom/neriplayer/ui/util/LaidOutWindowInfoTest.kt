package moe.ouom.neriplayer.ui.util

import android.app.Application
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class LaidOutWindowInfoTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var root: View
    private lateinit var info: WindowInfo

    @Test
    @Config(sdk = [32], application = Application::class)
    fun staleSizeIsReplacedByTheLaidOutWindowAndFollowsRotation() {
        render()
        composeRule.runOnIdle {
            assertTrue(root.width > 0)
            assertEquals(IntSize(root.width, root.height), info.containerSize)
            assertTrue(info.isWindowFocused)
        }

        val before = composeRule.runOnIdle { info }
        composeRule.runOnIdle { root.layout(0, 0, 900, 400) }

        composeRule.runOnIdle {
            assertEquals(IntSize(900, 400), info.containerSize)
            // 实例换掉的话，每次拖动分屏边界都会让整个界面重组
            assertSame(before, info)
        }
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun newerSystemsKeepTheSizeComposeReports() {
        render()

        composeRule.runOnIdle { assertEquals(STALE_SIZE, info.containerSize) }
    }

    private fun render() {
        val stale = object : WindowInfo {
            override val isWindowFocused = true
            override val containerSize = STALE_SIZE
        }
        composeRule.setContent {
            root = LocalView.current.rootView
            CompositionLocalProvider(LocalWindowInfo provides stale) {
                ProvideLaidOutWindowInfo { info = LocalWindowInfo.current }
            }
        }
    }

    private companion object {
        val STALE_SIZE = IntSize(1, 2)
    }
}
