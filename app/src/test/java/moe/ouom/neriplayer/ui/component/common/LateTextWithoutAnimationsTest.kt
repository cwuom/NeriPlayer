package moe.ouom.neriplayer.ui.component.common

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class LateTextWithoutAnimationsTest {
    private object NoAnimations : MotionDurationScale {
        override val scaleFactor = 0f
    }

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>(effectContext = NoAnimations)

    /** 系统关掉动画后，“暂无歌词”也不能一换歌就冒出来 */
    @Test
    fun `the wait is as long as with animations`() {
        lateinit var view: View
        rule.mainClock.autoAdvance = false
        rule.setContent {
            view = LocalView.current
            Box(Modifier.background(Color.White).appearLate("a")) { Box(Modifier.size(20.dp).background(Color.Red)) }
        }
        fun visible(): Boolean = rule.runOnUiThread {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            bitmap.getPixel(5, 5) == android.graphics.Color.RED
        }
        rule.mainClock.advanceTimeBy(900)
        assertFalse(visible())
        rule.mainClock.advanceTimeBy(900)
        assertTrue(visible())
    }
}
