package moe.ouom.neriplayer.ui.screen.nowplaying.sound

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp-xhdpi")
class NoSoundHelpTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val changes = mutableListOf<Boolean>()
    private var dismissals = 0

    @Test
    fun `compatible playback is only offered where it changes the decoder`() {
        for (codec in listOf(null, "AAC", "MP3", "OPUS")) {
            assertEquals(NoSoundHelp.OFFER, noSoundHelp(compatiblePlayback = false, playedElsewhere = false, codecLabel = codec))
        }
        for (codec in listOf("FLAC", "alac", "APE", "E-AC-3", "EAC3-JOC")) {
            assertEquals(NoSoundHelp.NO_EFFECT, noSoundHelp(compatiblePlayback = false, playedElsewhere = false, codecLabel = codec))
        }
        assertEquals(NoSoundHelp.NO_EFFECT, noSoundHelp(compatiblePlayback = false, playedElsewhere = true, codecLabel = "MP3"))
        assertEquals(NoSoundHelp.ALREADY_ON, noSoundHelp(compatiblePlayback = true, playedElsewhere = false, codecLabel = "FLAC"))
    }

    @Test
    fun `trying it turns the mode on and closes the dialog`() {
        show(NoSoundHelp.OFFER)
        composeRule.onNodeWithText(text(CoreCommonR.string.no_sound_try)).performClick()
        assertResult(listOf(true))
    }

    @Test
    fun `cancelling changes nothing`() {
        show(NoSoundHelp.OFFER)
        composeRule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        assertResult(emptyList())
    }

    @Test
    fun `the mode can be turned off where it was turned on`() {
        show(NoSoundHelp.ALREADY_ON)
        composeRule.onNodeWithText(text(CoreCommonR.string.no_sound_turn_off)).performClick()
        assertResult(listOf(false))
    }

    @Test
    fun `a song the phone does not decode gets advice instead of a switch`() {
        show(NoSoundHelp.NO_EFFECT)
        composeRule.onNodeWithText(text(CoreCommonR.string.no_sound_no_effect)).assertExists()
        composeRule.onAllNodesWithText(text(CoreCommonR.string.no_sound_try)).fetchSemanticsNodes().let {
            assertEquals(0, it.size)
        }
        composeRule.onNodeWithText(text(CoreCommonR.string.action_ok)).performClick()
        assertResult(emptyList())
    }

    private fun show(help: NoSoundHelp) = composeRule.setContent {
        MaterialTheme { NoSoundDialog(help, onCompatiblePlaybackChange = { changes += it }, onDismiss = { dismissals++ }) }
    }

    private fun assertResult(expected: List<Boolean>) = composeRule.runOnIdle {
        assertEquals(expected, changes)
        assertEquals(1, dismissals)
    }

    private fun text(id: Int) = composeRule.activity.getString(id)
}
