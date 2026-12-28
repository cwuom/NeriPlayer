package moe.ouom.neriplayer.ui.screen.artist

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.roundToInt
import moe.ouom.neriplayer.ui.component.playlist.selection.LocalSelectionTrayLift
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayColumn
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTrayLift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class CreatorDetailAdaptiveLayoutTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val tray = SelectionTrayLift(mutableFloatStateOf(0f))

    private fun setLayout(tabletDevice: Boolean) {
        composeRule.setContent {
            CompositionLocalProvider(LocalSelectionTrayLift provides tray) {
                CreatorDetailAdaptiveLayout(
                    tabletDevice = tabletDevice,
                    miniPlayerHeight = 0.dp,
                    modifier = Modifier.onPlaced { tray.page = it },
                    profile = { Text("profile") },
                    content = { split -> Text(if (split) "split works" else "stacked works") }
                )
            }
        }
    }

    private fun assertTrayStaysInTheRightColumn() {
        val works = composeRule.onNodeWithTag("creatorDetailWorks").fetchSemanticsNode().boundsInRoot
        val page = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("$works", works.left > page.width / 5)
        assertEquals(SelectionTrayColumn(works.left.roundToInt(), (page.right - works.right).roundToInt()), tray.column)
    }

    @Test
    @Config(qualifiers = "w900dp-h840dp")
    fun `unfolded phone window splits profile and works`() {
        setLayout(tabletDevice = false)

        composeRule.onNodeWithTag("creatorDetailSplitLayout").assertIsDisplayed()
        composeRule.onNodeWithText("profile").assertIsDisplayed()
        composeRule.onNodeWithText("split works").assertIsDisplayed()
        assertTrayStaysInTheRightColumn()
    }

    @Test
    @Config(qualifiers = "w1600dp-h1000dp")
    fun `a very wide window keeps the tray under the works as well`() {
        setLayout(tabletDevice = true)

        assertTrayStaysInTheRightColumn()
    }

    @Test
    @Config(qualifiers = "w673dp-h841dp")
    fun `folded phone window keeps the stacked layout`() {
        setLayout(tabletDevice = false)

        composeRule.onNodeWithTag("creatorDetailSplitLayout").assertDoesNotExist()
        composeRule.onNodeWithText("profile").assertDoesNotExist()
        composeRule.onNodeWithText("stacked works").assertIsDisplayed()
        assertEquals(SelectionTrayColumn(), tray.column)
    }

    @Test
    @Config(qualifiers = "w840dp-h360dp")
    fun `landscape phone window keeps the stacked layout`() {
        setLayout(tabletDevice = false)

        composeRule.onNodeWithTag("creatorDetailSplitLayout").assertDoesNotExist()
        composeRule.onNodeWithText("stacked works").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w673dp-h841dp")
    fun `tablet keeps splitting from 600dp`() {
        setLayout(tabletDevice = true)

        composeRule.onNodeWithTag("creatorDetailSplitLayout").assertIsDisplayed()
        composeRule.onNodeWithText("split works").assertIsDisplayed()
    }
}
