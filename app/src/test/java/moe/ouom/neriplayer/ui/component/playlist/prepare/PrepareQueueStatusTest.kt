package moe.ouom.neriplayer.ui.component.playlist.prepare

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.prepare.PrepareAdmission
import moe.ouom.neriplayer.core.player.prepare.PrepareProgress
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class PrepareQueueStatusTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var progress by mutableStateOf(PrepareProgress())
    private var automatic by mutableStateOf<SongItem?>(null)
    private val tapped = mutableListOf<String>()

    private fun render() = rule.setContent {
        MaterialTheme {
            PrepareQueueStatus(
                progress, automatic,
                SongPrepareActions(
                    onStart = { PrepareAdmission(0, 0) }, onStarted = {},
                    onPause = { tapped += "pause" }, onResume = { tapped += "resume" }, onClear = { tapped += "clear" }
                )
            )
        }
    }

    private fun text(id: Int, vararg args: Any) = rule.onNodeWithText(context.getString(id, *args))

    @Test
    fun anEmptyQueueSaysSoUnlessSomethingRunsByItself() {
        render()
        text(CoreCommonR.string.song_prepare_idle).assertExists()
        rule.runOnIdle { automatic = song("晴天") }
        text(CoreCommonR.string.song_prepare_automatic, "晴天").assertExists()
        text(CoreCommonR.string.song_prepare_idle).assertDoesNotExist()
    }

    @Test
    fun theQueueShowsTheSongAndWhatComesNext() {
        progress = PrepareProgress(total = 9, finished = 2, song = song("晴天"), upcoming = listOf(song("七里香"), song("稻香")))
        render()
        text(CoreCommonR.string.song_prepare_progress, 2, 9).assertExists()
        rule.onNodeWithText("晴天").assertExists()
        text(CoreCommonR.string.song_prepare_upcoming, "七里香 · 稻香").assertExists()
        text(CoreCommonR.string.player_pause).performClick()
        text(CoreCommonR.string.song_prepare_clear).performClick()
        rule.runOnIdle { assertEquals(listOf("pause", "clear"), tapped) }
    }

    private fun song(name: String) = SongItem(name.hashCode().toLong(), name, "", "", 0L, 1_000L, null)
}
