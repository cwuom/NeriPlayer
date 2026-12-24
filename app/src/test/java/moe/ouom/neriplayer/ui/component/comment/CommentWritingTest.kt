package moe.ouom.neriplayer.ui.component.comment

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.comments.CommentSort
import moe.ouom.neriplayer.data.model.comments.CommentSource
import moe.ouom.neriplayer.ui.viewmodel.CommentUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class CommentWritingTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aPlatformThatTakesNoCommentsHasNoTextField() {
        var source by mutableStateOf(CommentSource(CommentPlatform.MOD, 1, canWrite = false))
        rule.setContent { MaterialTheme { CommentComposer(CommentUiState(source), offlineMode = false, onDraft = {}, onReply = {}, onSend = {}) } }
        rule.onNodeWithTag("comment-composer").assertDoesNotExist()
        source = source.copy(canWrite = true)
        rule.onNodeWithTag("comment-composer").assertExists()
    }

    @Test
    fun theOtherPlatformsKeepWhatTheyHad() {
        val native = CommentSource(CommentPlatform.NETEASE, 1)
        assertTrue(native.canWrite && native.canLike)
        assertEquals(listOf(CommentSort.HOT, CommentSort.NEWEST), CommentSort.supportedBy(CommentPlatform.MOD))
    }
}
