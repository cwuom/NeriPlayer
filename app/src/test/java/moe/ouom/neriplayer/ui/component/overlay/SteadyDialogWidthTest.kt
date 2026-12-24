package moe.ouom.neriplayer.ui.component.overlay

import android.app.Application
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.screen.tab.settings.miuix.MiuixSettingsDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 宽过 320dp 的手机上，系统把居中的弹窗量两遍，两遍的宽度本来不一样 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class SteadyDialogWidthTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun contentIsMeasuredAtOneWidthHoweverOftenItIsLaidOut() {
        val widths = HashSet<Int>()
        var lines by mutableIntStateOf(1)
        rule.setContent {
            MaterialTheme {
                MiuixSettingsDialog({}, confirmButton = {}, text = {
                    Text("line\n".repeat(lines), Modifier.fillMaxWidth().layout { measurable, constraints ->
                        widths += constraints.maxWidth
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    })
                })
            }
        }
        rule.waitForIdle()
        widths.clear()
        rule.runOnIdle { lines = 5 }
        rule.waitForIdle()
        assertEquals("$widths", 1, widths.size)
    }

    /** 输入框记下的宽度一变就要重新排版，两遍不一样宽时这里永远等不到头 */
    @Test
    fun aTextFieldComesToRest() {
        var name by mutableStateOf("")
        rule.setContent {
            MaterialTheme {
                MiuixSettingsDialog({}, confirmButton = {}, text = {
                    BasicTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true) { field ->
                        if (name.isEmpty()) Text("name")
                        field()
                    }
                })
            }
        }
        rule.onNodeWithText("name").assertIsDisplayed()
        rule.onNodeWithText("name").performTextInput("night")
        rule.waitForIdle()
        assertEquals("night", name)
    }
}
