package moe.ouom.neriplayer.ui.car

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarTabsFitTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var deeper by mutableStateOf(false)
    private var width by mutableStateOf(NarrowPage)
    private var driving = 0
    private val bar = FocusRequester()

    private fun show() = rule.setContent {
        CarTabs(
            BigSection.entries, BigSection.Home, canGoBack = deeper, bar, onBack = {}, onSelect = {}, onDrive = { driving++ },
            movedByUser = { false }, modifier = Modifier.width(width)
        )
    }

    private fun namesFit() = BigSection.entries.forEach { section ->
        val name = rule.activity.getString(section.labelRes)
        val drawn = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(name, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(drawn) }
        assertFalse("$name is cut off", drawn.single().isLineEllipsized(0))
    }

    @Test
    @Config(qualifiers = "de-w960dp-h540dp-land")
    fun germanNamesFitOnASmallScreen() = checkNames()

    @Test
    @Config(qualifiers = "pt-w960dp-h540dp-land")
    fun portugueseNamesFitOnASmallScreen() = checkNames()

    @Test
    @Config(qualifiers = "ru-w960dp-h540dp-land")
    fun russianNamesFitOnASmallScreen() = checkNames()

    private fun checkNames() {
        show()
        namesFit()
        rule.runOnIdle { deeper = true }
        rule.waitForIdle()
        namesFit()
    }

    /** 窄屏上返回键出来时让出位置，宽屏上一直都在 */
    @Test
    fun drivingModeIsOneTapAway() {
        show()
        val name = rule.activity.getString(AppR.string.car_drive)
        rule.onNodeWithContentDescription(name).performClick()
        assertEquals(1, driving)
        rule.runOnIdle { deeper = true }
        rule.onNodeWithContentDescription(name).assertDoesNotExist()
        rule.runOnIdle { width = 900.dp }
        rule.onNodeWithContentDescription(name).performClick()
        assertEquals(2, driving)
    }

    private companion object {
        /** 1024×600 的车机上内容区就这么宽 */
        val NarrowPage = 447.dp
    }
}
