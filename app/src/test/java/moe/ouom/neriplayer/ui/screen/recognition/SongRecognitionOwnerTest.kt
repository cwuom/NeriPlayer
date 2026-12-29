package moe.ouom.neriplayer.ui.screen.recognition

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.platform.recognition.session.RecognitionProblem
import moe.ouom.neriplayer.ui.viewmodel.recognition.RecognitionInput
import moe.ouom.neriplayer.ui.viewmodel.recognition.SongRecognitionViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 识别归窗口所有：按了返回再打开，还是同一次识别 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class SongRecognitionOwnerTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navigation: NavHostController
    private var shown: SongRecognitionViewModel? = null

    @Test
    fun `going back and opening the page again finds the same recognition`() {
        val first = open()
        first.choose(RecognitionInput.FILE)
        rule.runOnIdle { navigation.popBackStack() }
        rule.waitForIdle()

        val second = open()
        assertSame(first, second)
        assertEquals(RecognitionInput.FILE, second.input.value)
    }

    @Test
    fun `a problem already seen is gone the next time but survives a trip to the system settings`() {
        val recognition = open()
        rule.runOnIdle {
            recognition.report(RecognitionProblem.PERMISSION_DENIED)
            recognition.onHidden(appVisible = false)
            assertEquals(RecognitionProblem.PERMISSION_DENIED, recognition.state.value.problem)

            recognition.onHidden(appVisible = true)
            assertNull(recognition.state.value.problem)
        }
    }

    private fun open(): SongRecognitionViewModel {
        shown = null
        if (!::navigation.isInitialized) {
            rule.setContent {
                navigation = rememberNavController()
                NavHost(navigation, startDestination = "explore") {
                    composable("explore") {}
                    composable("recognition") { shown = songRecognitionViewModel() }
                }
            }
        }
        rule.runOnIdle { navigation.navigate("recognition") }
        rule.waitForIdle()
        return checkNotNull(shown)
    }
}
