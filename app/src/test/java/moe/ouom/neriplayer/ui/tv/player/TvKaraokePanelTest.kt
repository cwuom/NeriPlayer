package moe.ouom.neriplayer.ui.tv.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.karaoke.KaraokeController
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class TvKaraokePanelTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    /** 开着的时候模型载入失败，就没有能用的模型了，开关还得在 */
    @Test
    fun karaokeCanBeTurnedOffWhenItsModelStopsWorking() {
        val controller = mock(KaraokeController::class.java)
        `when`(controller.state).thenReturn(MutableStateFlow(KaraokeUiState(enabled = true)))
        rule.setContent { TvKaraokePanel(controller) }
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.karaoke_download)).assertExists()
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.karaoke_title)).performSemanticsAction(SemanticsActions.OnClick)
        verify(controller).setEnabled(false)
    }
}
