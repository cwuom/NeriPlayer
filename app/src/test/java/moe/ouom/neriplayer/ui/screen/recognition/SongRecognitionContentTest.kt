package moe.ouom.neriplayer.ui.screen.recognition

import android.app.Application
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.recognition.RecognizedTrack
import moe.ouom.neriplayer.ui.viewmodel.recognition.RecognitionInput
import moe.ouom.neriplayer.platform.recognition.session.RecognitionPhase
import moe.ouom.neriplayer.platform.recognition.session.RecognitionProblem
import moe.ouom.neriplayer.platform.recognition.session.SongRecognitionState
import moe.ouom.neriplayer.ui.viewmodel.recognition.message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h900dp")
class SongRecognitionContentTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var state by mutableStateOf(SongRecognitionState())
    private var input by mutableStateOf(RecognitionInput.MICROPHONE)
    private val done = mutableListOf<String>()

    @Before
    fun covers() = bindSongCovers()

    @Test
    fun `one button starts and stops the listening`() {
        show()
        rule.onNodeWithContentDescription(text(R.string.song_recognition_start_microphone)).performClick()
        state = SongRecognitionState(RecognitionPhase.LISTENING)
        rule.onNodeWithText(text(R.string.song_recognition_listening)).assertIsDisplayed()
        rule.onNodeWithContentDescription(text(R.string.song_recognition_stop)).performClick()
        assertEquals(listOf("start", "stop"), done)
    }

    @Test
    fun `each input explains itself`() {
        show()
        rule.onNodeWithText(text(R.string.song_recognition_input_system)).performClick()
        assertEquals(listOf("SYSTEM_AUDIO"), done)
        input = RecognitionInput.SYSTEM_AUDIO
        rule.onNodeWithText(text(R.string.song_recognition_hint_system)).assertIsDisplayed()
        input = RecognitionInput.FILE
        rule.onNodeWithText(text(R.string.song_recognition_hint_file)).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [28])
    fun `other apps are not offered where the system cannot record them`() {
        show()
        rule.onAllNodesWithText(text(R.string.song_recognition_input_system)).assertCountEquals(0)
        rule.onNodeWithText(text(R.string.song_recognition_input_file)).performClick()
        assertEquals(listOf("FILE"), done)
    }

    @Test
    fun `the results keep their order and one tap plays that version`() {
        state = SongRecognitionState(songs = recognizedSamples())
        show()
        val titles = recognizedSamples().map { it.song.name }
        titles.forEach { rule.onNodeWithText(it).assertIsDisplayed() }
        val tops = titles.map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        rule.onNodeWithText(text(CoreCommonR.string.lyrics_match_confidence_high)).assertIsDisplayed()

        rule.onNodeWithText(titles[1]).performScrollTo().performClick()
        assertEquals(listOf("play ${titles[1]}"), done)
    }

    @Test
    fun `the cover and the button play the best match`() {
        state = SongRecognitionState(songs = recognizedSamples())
        show()
        val best = recognizedSamples().first().song.name
        rule.onNodeWithContentDescription(text(R.string.song_recognition_play, best)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.player_play)).performClick()
        rule.onNodeWithContentDescription(text(CoreCommonR.string.nowplaying_favorite)).performClick()
        assertEquals(listOf("play $best", "play $best", "favorite $best"), done)
    }

    @Test
    fun `after a result the next song is one tap away`() {
        show()
        rule.onAllNodesWithText(text(R.string.song_recognition_again)).assertCountEquals(0)
        state = SongRecognitionState(songs = recognizedSamples().take(1))
        rule.onAllNodesWithText(text(R.string.song_recognition_others)).assertCountEquals(0)
        rule.onNodeWithText(text(R.string.song_recognition_again)).performScrollTo().performClick()
        assertEquals(listOf("start"), done)
        state = SongRecognitionState(RecognitionPhase.WAITING)
        rule.onNodeWithText(text(R.string.song_recognition_waiting)).assertIsDisplayed()
        rule.onAllNodesWithText(recognizedSamples().first().song.name).assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w900dp-h400dp-land")
    fun `on its side the page still shows the button, the result and the choices`() {
        show()
        rule.onNodeWithContentDescription(text(R.string.song_recognition_start_microphone)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.song_recognition_input_file)).assertIsDisplayed()
        state = SongRecognitionState(songs = recognizedSamples())
        rule.onNodeWithText(recognizedSamples().first().song.name).assertIsDisplayed()
        rule.onNodeWithContentDescription(text(R.string.song_recognition_play, recognizedSamples().first().song.name)).assertIsDisplayed()
    }

    /** 又矮又窄的小窗里，三个按钮都要点得到 */
    @Test
    @Config(qualifiers = "w420dp-h400dp")
    fun `a small window keeps every action of the best match`() {
        state = SongRecognitionState(songs = recognizedSamples().take(1))
        show()
        val best = recognizedSamples().first().song.name
        rule.onNodeWithContentDescription(text(CoreCommonR.string.nowplaying_favorite)).performScrollTo().performClick()
        rule.onNodeWithText(text(CoreCommonR.string.player_play)).performScrollTo().performClick()
        assertEquals(listOf("favorite $best", "play $best"), done)
        val more = rule.onNodeWithContentDescription(text(CoreCommonR.string.cd_more_actions)).fetchSemanticsNode()
        assertTrue("${more.size}", more.size.width >= more.size.height)
    }

    @Test
    fun `the source cannot be changed while listening`() {
        state = SongRecognitionState(RecognitionPhase.LISTENING)
        show()
        rule.onNodeWithText(text(R.string.song_recognition_input_file)).assertIsNotEnabled().performClick()
        assertTrue("$done", done.isEmpty())
        state = SongRecognitionState()
        rule.onNodeWithText(text(R.string.song_recognition_input_file)).assertIsEnabled().performClick()
        assertEquals(listOf("FILE"), done)
    }

    @Test
    fun `trying again in the middle of the shake puts the button back in the middle`() {
        show()
        val button = rule.onNodeWithContentDescription(text(R.string.song_recognition_start_microphone))
        fun left() = button.getUnclippedBoundsInRoot().left.value
        val middle = left()
        rule.mainClock.autoAdvance = false
        state = SongRecognitionState(problem = RecognitionProblem.NO_MATCH)
        // 每次量位置之前会先等界面收到新状态，所以一帧一帧地看
        val shaken = (1..30).any {
            rule.mainClock.advanceTimeByFrame()
            abs(left() - middle) > 4f
        }
        assertTrue(shaken)
        state = SongRecognitionState()
        repeat(60) {
            rule.waitForIdle()
            rule.mainClock.advanceTimeByFrame()
        }
        assertEquals(middle, left(), 0.01f)
    }

    @Test
    fun `a refused permission leads to the system settings`() {
        state = SongRecognitionState(problem = RecognitionProblem.PERMISSION_DENIED)
        show()
        rule.onNodeWithText(text(R.string.song_recognition_permission)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.storage_open_system_settings)).performClick()
        rule.runOnIdle {
            assertEquals(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                shadowOf(rule.activity).nextStartedActivity.action
            )
        }
    }

    @Test
    fun `every reason for having no song is spelled out`() {
        show()
        val messages = RecognitionProblem.entries.map { problem ->
            state = SongRecognitionState(problem = problem)
            val message = checkNotNull(state.message(rule.activity.resources))
            rule.onNodeWithText(message).assertIsDisplayed()
            message
        }
        // 每种原因都要有自己的说法
        assertEquals(messages.size, messages.distinct().size)

        state = SongRecognitionState(unplayable = RecognizedTrack(title = "晨雾", artist = "林夏", confidence = 90))
        rule.onNodeWithText(text(R.string.song_recognition_unplayable, "晨雾 - 林夏")).assertIsDisplayed()
    }

    private fun show() = rule.setContent {
        MaterialTheme {
            SongRecognitionContent(
                state = state,
                input = input,
                soundprint = MutableStateFlow(halfASoundprint()),
                snackbar = SnackbarHostState(),
                songActions = recordingActions { action, song -> done += "$action ${song.name}" },
                actions = SongRecognitionActions({ done += "back" }, { done += "start" }, { done += "stop" }, { done += it.name })
            )
        }
    }

    private fun text(id: Int, vararg arguments: Any) = rule.activity.getString(id, *arguments)
}
