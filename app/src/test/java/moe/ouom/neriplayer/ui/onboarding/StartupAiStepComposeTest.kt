package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.lyrics.LyricAlignSetup
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeInstallState
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeDownloadStage
import moe.ouom.neriplayer.ui.component.lyrics.WordAlignmentAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class StartupAiStepComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val switched = mutableListOf<Boolean>()
    private val actions = mutableListOf<WordAlignmentAction>()

    @Test
    fun `the whole top of the card switches word alignment`() {
        card(LyricAlignSetup(install = KaraokeInstallState.NotInstalled))

        composeRule.onNode(isToggleable()).assertIsOff().performClick()

        assertEquals(listOf(true), switched)
    }

    @Test
    fun `a running download keeps the switch on and shows how far it is`() {
        card(LyricAlignSetup(enabled = true, install = downloading(done = 4L * MB, total = 12L * MB)))

        composeRule.onNode(isToggleable()).assertIsOn().performClick()

        assertEquals(listOf(false), switched)
        composeRule.onNodeWithText("12.0 MB", substring = true).assertExists()
    }

    @Test
    fun `a device without the runtime cannot switch it on`() {
        card(LyricAlignSetup(supported = false))

        composeRule.onNode(isToggleable()).performClick()

        assertEquals(emptyList<Boolean>(), switched)
    }

    @Test
    fun `nothing can be tapped until the feature is ready to act on it`() {
        card(LyricAlignSetup(), ready = false)

        composeRule.onNode(isToggleable()).assertIsNotEnabled().performClick()

        assertEquals(emptyList<Boolean>(), switched)
        composeRule.onNodeWithText(string(CoreCommonR.string.karaoke_import)).assertDoesNotExist()
    }

    @Test
    fun `the finish page lists only the models that are still downloading`() {
        show {
            StartupModelDownloads(
                listOf(
                    CoreCommonR.string.settings_card_ai_word_alignment to KaraokeInstallState.Installed,
                    CoreCommonR.string.settings_card_ai_vocal_separation to downloading(done = MB, total = 0L)
                )
            )
        }

        composeRule.onNodeWithText(string(AppR.string.onboarding_ai_downloading_title)).assertExists()
        composeRule.onNodeWithText(string(CoreCommonR.string.settings_card_ai_vocal_separation)).assertExists()
        composeRule.onNodeWithText(string(CoreCommonR.string.settings_card_ai_word_alignment)).assertDoesNotExist()
    }

    @Test
    fun `nothing is shown on the finish page once every download is over`() {
        show {
            StartupModelDownloads(listOf(CoreCommonR.string.settings_card_ai_word_alignment to KaraokeInstallState.Installed))
        }

        composeRule.onNodeWithText(string(AppR.string.onboarding_ai_downloading_title)).assertDoesNotExist()
    }

    private fun card(setup: LyricAlignSetup, ready: Boolean = true) = show {
        StartupWordAlignmentCard(setup = setup, ready = ready, onEnabledChange = { switched += it }, onAction = { actions += it })
    }

    // 演示用的歌词一直在动，用手动时钟
    private fun show(content: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent { Column { content() } }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(600L)
    }

    private fun string(id: Int) = context.getString(id)

    private fun downloading(done: Long, total: Long) =
        KaraokeInstallState.Downloading(KaraokeDownloadStage.MODEL, done, total)

    private companion object {
        const val MB = 1024L * 1024L
    }
}
