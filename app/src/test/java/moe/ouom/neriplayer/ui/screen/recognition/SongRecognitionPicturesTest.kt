package moe.ouom.neriplayer.ui.screen.recognition

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.recognition.RecognitionInput
import moe.ouom.neriplayer.platform.recognition.session.RecognitionPhase
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 两种外观各留三张图：还没开始、正在听、有结果 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-w400dp-h860dp-port-xhdpi")
class SongRecognitionPicturesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(SongRecognitionState())

    @Before
    fun covers() = bindSongCovers()

    @Test
    fun `the page in the clean look is drawn for comparison`() = draw("clean", UiStyle.Clean, dark = false)

    @Test
    fun `the page in the material look is drawn for comparison`() = draw("material", UiStyle.Material, dark = true)

    private fun draw(name: String, style: UiStyle, dark: Boolean) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = dark, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = style, animateColors = false) {
                Box(Modifier.background(MaterialTheme.colorScheme.background)) {
                    SongRecognitionContent(
                        state = state,
                        input = RecognitionInput.MICROPHONE,
                        soundprint = MutableStateFlow(halfASoundprint()),
                        snackbar = SnackbarHostState(),
                        songActions = recordingActions { _, _ -> },
                        actions = SongRecognitionActions({}, {}, {}, {})
                    )
                }
            }
        }
        val shown = mapOf(
            "idle" to SongRecognitionState(),
            "listening" to SongRecognitionState(RecognitionPhase.LISTENING),
            "results" to SongRecognitionState(songs = recognizedSamples())
        )
        for ((part, next) in shown) {
            state = next
            rule.mainClock.advanceTimeBy(1_500)
            next.songs.forEach { rule.onNodeWithText(it.song.name).assertIsDisplayed() }
            rule.runOnUiThread { PagePictures.save("song-recognition-$name-$part", rule.activity.window.decorView) }
        }
    }
}
