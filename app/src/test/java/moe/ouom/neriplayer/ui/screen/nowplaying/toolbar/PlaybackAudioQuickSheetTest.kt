package moe.ouom.neriplayer.ui.screen.nowplaying.toolbar

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundState
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSettings
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsSound
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsUserPreset
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.effects.profileFor
import moe.ouom.neriplayer.data.model.playback.effects.withDeviceBinding
import moe.ouom.neriplayer.ui.screen.tab.settings.audio.AudioEffectsEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.R as AppR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w420dp-h860dp-mdpi")
class PlaybackAudioQuickSheetTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val changes = mutableListOf<Pair<Float, Float?>>()
    private var settings by mutableStateOf(AudioEffectsSettings())
    private var sound by mutableStateOf(PlaybackSoundState())
    private var lanActive by mutableStateOf(false)
    private var output by mutableStateOf(AudioEffectsOutput(AudioOutputRoute.SPEAKER))

    private fun editor() = AudioEffectsEditor(
        output.route, output.deviceKey,
        update = { settings = it(settings) },
        changeSpeed = { speed, pitch ->
            changes += speed to pitch
            sound = sound.copy(speed = speed, pitch = pitch ?: sound.pitch)
        }
    )

    private fun renderSpeed() {
        rule.setContent {
            MaterialTheme {
                Column { QuickSpeedControls(settings, sound, remember { editor() }, lanActive) }
            }
        }
    }

    private fun chip(label: String) = rule.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
    private fun text(id: Int) = rule.onNodeWithText(context.getString(id))

    @Test
    fun linkedAndIndependentChipsCommitOnceAndRespectPitch() {
        renderSpeed()
        chip("1.50x").performClick()
        chip("1.50x").assertIsSelected()
        rule.runOnIdle { settings = settings.copy(speedPitchLinked = false) }
        chip("1.00x").performClick()
        rule.runOnIdle {
            assertEquals(listOf(1.5f to 1.5f, 1f to null), changes)
            assertEquals(1.5f, sound.pitch)
            editor().speed(3f, linked = true)
            assertEquals(3f to 2f, changes.last())
        }
    }

    @Test
    fun sliderWaitsForRelease() {
        renderSpeed()
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        slider.performTouchInput {
            down(center)
            moveTo(Offset(width * 0.75f, center.y))
        }
        rule.runOnIdle { assertTrue(changes.isEmpty()) }
        slider.performTouchInput { up() }
        rule.runOnIdle {
            assertTrue(changes.single().first > 1f)
            assertEquals(2f, changes.single().second)
        }
    }

    @Test
    fun speedSectionRestoresValuesAndLanLocksBothTheSwitchAndChoices() {
        sound = PlaybackSoundState(speed = 1.5f, pitch = 1.1f)
        settings = settings.copy(speedPitchLinked = false)
        renderSpeed()
        val toggle = text(AppR.string.audio_effects_section_switch_speed)
        toggle.performClick()
        chip("1.50x").assertIsSelected().assertIsNotEnabled()
        toggle.performClick()
        rule.runOnIdle {
            assertEquals(listOf(1f to 1f, 1.5f to 1.1f), changes)
            lanActive = true
        }
        toggle.assertIsNotEnabled()
        chip("1.00x").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(2, changes.size) }
    }

    @Test
    fun switchingOutputUsesTheNewDeviceProfileAndLeavesPresetManagementInSettings() {
        val headphones = AudioEffectsOutput(AudioOutputRoute.BLUETOOTH, "Headphones")
        val speaker = AudioEffectsOutput(AudioOutputRoute.BLUETOOTH, "Speaker")
        val preset = AudioEffectsUserPreset("user_test", "My preset", AudioEffectsSound())
        output = headphones
        settings = AudioEffectsSettings(perOutputEnabled = true, userPresets = listOf(preset))
            .withDeviceBinding(headphones, true).withDeviceBinding(speaker, true)
        rule.setContent {
            MaterialTheme {
                Column { QuickPresetControls(settings, output, remember(output) { editor() }) }
            }
        }
        text(AppR.string.audio_effects_preset_rock).performClick()
        rule.runOnIdle { output = speaker }
        text(AppR.string.audio_effects_preset_tab_mine).performClick()
        rule.onNodeWithText(preset.name).performClick()
        rule.onNodeWithContentDescription(context.getString(AppR.string.audio_effects_delete_preset)).assertDoesNotExist()
        text(AppR.string.audio_effects_save_preset).assertDoesNotExist()
        text(AppR.string.audio_effects_master).performClick()
        rule.runOnIdle {
            val first = settings.profileFor(headphones.route, headphones.deviceKey)
            val second = settings.profileFor(speaker.route, speaker.deviceKey)
            assertTrue(first.enabled)
            assertEquals("rock", first.presetId)
            assertEquals(preset.id, second.presetId)
            assertTrue(!second.enabled)
        }
    }
}
