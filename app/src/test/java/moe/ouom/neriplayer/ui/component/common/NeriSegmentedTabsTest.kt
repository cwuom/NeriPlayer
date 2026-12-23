package moe.ouom.neriplayer.ui.component.common

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class)
class NeriSegmentedTabsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `long labels fit a list item that measures its height in advance`() {
        val labels = listOf("Festlandchina", "International", "Automatisch")
        val picked = mutableListOf<Int>()
        composeRule.setContent {
            MaterialTheme {
                ListItem(
                    headlineContent = { Text("Region") },
                    supportingContent = { NeriSegmentedTabs(labels, 0, { picked += it }) },
                    modifier = Modifier.width(300.dp)
                )
            }
        }

        labels.forEach { label ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(label).assertIsDisplayed()
            composeRule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertFalse(label, layouts.single().isLineEllipsized(0))
        }
        composeRule.onNodeWithText("International").performClick()
        assertEquals(listOf(1), picked)
    }
}
