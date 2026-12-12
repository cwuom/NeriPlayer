package moe.ouom.neriplayer.ui.screen.history.stats.report

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CommonR
import moe.ouom.neriplayer.ui.screen.history.stats.PlaybackStatsScreen
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Rule
import org.junit.Test

class ListeningReportDateFilterTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun reportUsesTheCustomNumberOfDaysSelectedOnTheStatsPage() {
        compose.setContent {
            NeriTheme(false, false, false, "486C62", animateColors = false) {
                PlaybackStatsScreen(offlineMode = true)
            }
        }
        compose.onNodeWithText(context.getString(R.string.stats_all_time)).performClick()
        compose.onNodeWithText(context.getString(R.string.stats_custom_days)).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("14")
        compose.onNodeWithText(context.getString(CommonR.string.action_confirm)).performClick()
        compose.onNodeWithContentDescription(context.getString(CommonR.string.mcp_share)).performClick()
        compose.onNodeWithText(context.getString(CommonR.string.mcp_start)).assertExists()
        compose.onNodeWithText(context.getString(R.string.report_export)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(CommonR.string.action_close)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.report_generate)).performClick()
        val today = LocalDate.now()
        val expected = context.getString(R.string.report_period, today.minusDays(13), today)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(context.getString(R.string.report_export)).assertExists()
        compose.onNodeWithText(context.getString(CommonR.string.mcp_start)).assertDoesNotExist()
    }
}
