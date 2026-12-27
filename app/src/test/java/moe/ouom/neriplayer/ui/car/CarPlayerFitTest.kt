package moe.ouom.neriplayer.ui.car

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.car.drive.CarDriveBar
import moe.ouom.neriplayer.ui.car.drive.CarDriveButtons
import moe.ouom.neriplayer.ui.car.drive.CarDrivePane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class CarPlayerFitTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val environment = CarTestEnvironment()
    private val song = carSong(1, "A song with quite a long name that needs more than one line")

    /** 这些屏上三个播放按钮以前比播放器还宽，最右边的“下一首”会被压扁 */
    @Test
    fun everyButtonOfThePlayerStaysRound() = check(smallest = 56) { wide ->
        val actions = CarPlayerActions(song, null, CarView.Pages) {}
        if (wide) CarPlayerPane(actions, Modifier.fillMaxHeight().width(carPlayerWidth(CarButtons, share = 0.36f, max = 340.dp)))
        else CarPlayerBar(actions, Modifier.fillMaxWidth().height(CarPlayerBarHeight).padding(horizontal = 12.dp))
    }

    @Test
    fun everyButtonStaysRoundWhileDriving() = check(smallest = 72) { wide ->
        if (wide) CarDrivePane(song, null, AppR.string.car_drive_empty, Modifier.fillMaxHeight().width(carPlayerWidth(CarDriveButtons, share = 0.46f, max = 420.dp)))
        else CarDriveBar(song, null, AppR.string.car_drive_empty, Modifier.fillMaxWidth().height(CarPlayerBarHeight).padding(horizontal = 12.dp))
    }

    private fun check(smallest: Int, player: @Composable (wide: Boolean) -> Unit) {
        var screen by mutableStateOf(Screens.first())
        rule.setContent {
            key(screen) { CarTestScreen(screen, environment) { Box(Modifier.padding(vertical = 8.dp)) { player(isWideCarScreen(screen.width, screen.height)) } } }
        }
        Screens.forEach { next ->
            rule.runOnIdle { screen = next }
            rule.waitForIdle()
            val least = with(carDensity(next.width, next.height, Density(1f, 1f))) { smallest.dp.toPx() }
            val buttons = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { it.size }
            assertTrue("$next shows its buttons", buttons.size >= 5)
            buttons.forEach {
                assertEquals("$next squeezes a button", it.width.toFloat(), it.height.toFloat(), 1f)
                assertTrue("$next has a button of $it", it.width >= least - 1)
            }
        }
    }

    private companion object {
        val Screens = listOf(
            IntSize(800, 480), IntSize(1024, 600), IntSize(1024, 768), IntSize(1200, 1000), IntSize(1280, 720), IntSize(1280, 800),
            IntSize(1920, 720), IntSize(1920, 1080), IntSize(2560, 1600), IntSize(1000, 1000), IntSize(768, 1024), IntSize(1080, 1920)
        )
    }
}
