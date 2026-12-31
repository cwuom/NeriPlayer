package moe.ouom.neriplayer.ui.screen.playlist.detail

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w800dp-h400dp-mdpi")
class PlaylistHintBadgeTest {
    @get:Rule
    val rule = createComposeRule()

    private var text by mutableStateOf("Left off at 1:02:33")
    private var room by mutableStateOf(700.dp)

    private fun width(): Dp {
        rule.waitForIdle()
        return rule.onNodeWithTag("badge").getUnclippedBoundsInRoot().width
    }

    private fun show() = rule.setContent {
        MaterialTheme { Box(Modifier.widthIn(max = room).testTag("badge")) { PlaylistHintBadge(text) } }
    }

    @Test
    fun aBadgeThatDoesNotFitKeepsTheWholeTime() {
        show()
        val whole = width()
        text = "1:02:33"
        val time = width()
        text = "Left off at 1:02:33"
        room = whole - 1.dp
        assertTrue("$time < $whole", time < whole - 1.dp)
        assertEquals("only the time is left", time, width())
        assertEquals("a screen reader reads it once, in full", 1, rule.onAllNodesWithText("1:02:33", substring = true).fetchSemanticsNodes().size)

        room = whole
        assertEquals("it comes back when there is room", whole, width())
    }

    @Test
    fun aBadgeWithoutATimeIsCutAtItsEnd() {
        text = "Last played"
        show()
        val whole = width()
        room = whole - 10.dp
        assertEquals(room, width())
    }
}
