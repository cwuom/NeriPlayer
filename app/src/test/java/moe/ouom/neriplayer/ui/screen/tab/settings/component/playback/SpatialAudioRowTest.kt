package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h860dp-mdpi")
class SpatialAudioRowTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var enabled by mutableStateOf(false)
    private var playable by mutableStateOf(false)
    private var remixed by mutableStateOf(false)
    private var inApp by mutableStateOf(false)
    private val changes = mutableListOf<Boolean>()

    private fun render() = rule.setContent {
        MaterialTheme {
            Column {
                SpatialAudioRow(SpatialAudioUse(enabled, playable, remixed, inApp)) {
                    changes += it
                    enabled = it
                }
            }
        }
    }

    private fun text(id: Int) = rule.onNodeWithText(context.getString(id), substring = true)

    @Test
    fun switchAndRowBothTurnItOnAndOff() {
        render()
        rule.onNode(isToggleable()).assertIsOff().performClick()
        rule.onNode(isToggleable()).assertIsOn()
        text(CoreCommonR.string.settings_spatial_audio).performClick()
        rule.onNode(isToggleable()).assertIsOff()
        rule.runOnIdle { assertEquals(listOf(true, false), changes) }
    }

    @Test
    fun theReasonShowsOnlyWhileItIsOnAndCannotPlay() {
        render()
        text(CoreCommonR.string.settings_spatial_audio_unavailable).assertDoesNotExist()
        rule.runOnIdle { enabled = true }
        text(CoreCommonR.string.settings_spatial_audio_unavailable).assertExists()
        rule.runOnIdle { playable = true }
        text(CoreCommonR.string.settings_spatial_audio_unavailable).assertDoesNotExist()
    }

    @Test
    fun whenTheAppRendersItOnlyAsksForHeadphones() {
        enabled = true
        inApp = true
        render()
        text(CoreCommonR.string.spatial_needs_headphones).assertExists()
        text(CoreCommonR.string.settings_spatial_audio_unavailable).assertDoesNotExist()
        rule.runOnIdle { playable = true }
        text(CoreCommonR.string.spatial_needs_headphones).assertDoesNotExist()
    }

    @Test
    fun aRemixedStereoPictureIsNamedAsTheReason() {
        enabled = true
        remixed = true
        render()
        text(CoreCommonR.string.settings_spatial_audio_unavailable).assertExists()
        text(CoreCommonR.string.settings_spatial_audio_remixed).assertDoesNotExist()
        rule.runOnIdle { playable = true }
        text(CoreCommonR.string.settings_spatial_audio_remixed).assertExists()
        rule.runOnIdle { enabled = false }
        text(CoreCommonR.string.settings_spatial_audio_remixed).assertDoesNotExist()
    }

    @Test
    fun itOnlyTakesOverTheSpaceSectionWhileItCanSpreadSongsOut() {
        assertTrue(SpatialAudioUse(enabled = true, playable = true, remixesChannels = false).active)
        assertFalse(SpatialAudioUse(enabled = false, playable = true, remixesChannels = false).active)
        assertFalse(SpatialAudioUse(enabled = true, playable = false, remixesChannels = false).active)
        assertFalse(SpatialAudioUse(enabled = true, playable = true, remixesChannels = true).active)
        assertFalse("mono songs stay as they are", SpatialAudioUse(enabled = true, playable = true, remixesChannels = false, fits = false).active)
    }
}
