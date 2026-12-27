package moe.ouom.neriplayer.ui.component.comment

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.ui.viewmodel.CommentListStatus
import moe.ouom.neriplayer.ui.viewmodel.CommentUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 面板能拉成全屏时，标题栏要有按钮，不能只靠拖 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CommentSheetHeaderTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    @Config(qualifiers = "sw800dp-w1280dp-h800dp-land")
    fun `a landscape tablet can expand and collapse the comments with a button`() {
        render()
        composeRule.onNodeWithContentDescription(text(R.string.comment_action_expand)).performClick()
        composeRule.onNodeWithContentDescription(text(R.string.comment_action_collapse)).assertExists()
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_close)).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "sw411dp-w891dp-h411dp-land")
    fun `a landscape phone already fills the height and keeps the close button`() {
        var closed = false
        render { closed = true }
        composeRule.onNodeWithContentDescription(text(R.string.comment_action_expand)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(text(CoreCommonR.string.action_close)).performClick()
        composeRule.runOnIdle { assertTrue(closed) }
    }

    private fun text(id: Int): String = composeRule.activity.getString(id)

    private fun render(onDismiss: () -> Unit = {}) = composeRule.setContent {
        MaterialTheme {
            CommentSheetContent(
                ui = CommentUiState(source = CommentSource(CommentPlatform.NETEASE, 1L), status = CommentListStatus.EMPTY),
                offlineMode = false,
                onRefresh = {}, onRetry = {}, onLoadMore = {}, onSort = {},
                onLike = {}, onDismissLikeError = {}, onDismiss = onDismiss
            )
        }
    }
}
