package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.player.lyrics.align.LyricAlignController
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class WordAlignmentStatusContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `the settings page shows the progress only while there is some`() {
        var status by mutableStateOf(listening(0.25f))
        val actions = ArrayList<WordAlignmentAction>()
        composeRule.setContent { WordAlignmentStatusContent(status) { actions += it } }
        composeRule.onNodeWithText(text(CoreCommonR.string.lyric_word_alignment_listening, 25)).assertIsDisplayed()
        progress().assertRangeInfoEquals(ProgressBarRangeInfo(0.25f, 0f..1f, 0))

        status = listening(0.5f)
        composeRule.waitForIdle()
        progress().assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f, 0))

        status = WordAlignmentStatus(CoreCommonR.string.lyric_word_alignment_failed, actions = listOf(WordAlignmentAction.RETRY))
        composeRule.waitForIdle()
        progress().assertDoesNotExist()
        composeRule.onNodeWithText(text(CoreCommonR.string.karaoke_download_retry)).performClick()
        composeRule.runOnIdle { assertEquals(listOf(WordAlignmentAction.RETRY), actions) }
    }

    @Test
    fun `choosing files hands them to the controller`() {
        val controller = mock(LyricAlignController::class.java)
        val picked = listOf(Uri.parse("content://files/pack.zip"))
        val launched = ArrayList<Any?>()
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                launched += input
                dispatchResult(requestCode, picked)
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                WordAlignmentStatusContent(wordAlignmentStatus(LyricAlignSetup()), rememberWordAlignmentActions(controller, enableOnImport = true) {})
            }
        }

        composeRule.onNodeWithText(text(CoreCommonR.string.karaoke_import)).performClick()

        composeRule.runOnIdle {
            assertEquals(1, launched.size)
            verify(controller).importFrom(ApplicationProvider.getApplicationContext<Application>().contentResolver, picked, true)
        }
    }

    private fun progress() = composeRule.onNodeWithTag("wordAlignmentProgress")

    private fun listening(progress: Float) = WordAlignmentStatus(
        CoreCommonR.string.lyric_word_alignment_listening, listOf((progress * 100).toInt()), progress
    )

    private fun text(id: Int, vararg arguments: Any) =
        ApplicationProvider.getApplicationContext<Application>().getString(id, *arguments)
}
