package moe.ouom.neriplayer.ui.car

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageEntry
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPageHost
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.rememberBigPageStates
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class CarFrameTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    /** 转一下屏幕，播放器从左边挪到下面，正在搜的词和选中的分类不能清空 */
    @Test
    fun turningTheScreenKeepsThePageAsItIs() {
        var wide by mutableStateOf(true)
        var words = 0
        var draft = 0
        var type: (Int) -> Unit = {}
        rule.setContent {
            val content = remember { FocusRequester() }
            CarFrame(wide, content, page = { modifier ->
                val navigator = remember { BigNavigator(mutableStateOf(BigSection.Search)) }
                BigPageHost(navigator, remember { FocusRequester() }, remember { BigPageEntry() }, 0, { false }, modifier, rememberBigPageStates()) {
                    var saved by rememberSaveable { mutableIntStateOf(0) }
                    var typed by remember { mutableIntStateOf(0) }
                    words = saved
                    draft = typed
                    type = { value ->
                        saved = value
                        typed = value
                    }
                }
            }) { Box(it.size(100.dp)) }
        }
        rule.runOnIdle { type(7) }
        listOf(false, true).forEach { next ->
            rule.runOnIdle { wide = next }
            rule.waitForIdle()
            assertEquals("wide=$next", 7 to 7, words to draft)
        }
    }
}
