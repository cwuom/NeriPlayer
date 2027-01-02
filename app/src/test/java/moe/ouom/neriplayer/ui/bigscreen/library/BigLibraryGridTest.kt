package moe.ouom.neriplayer.ui.bigscreen.library

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.car.CarTestEnvironment
import moe.ouom.neriplayer.ui.car.CarTestScreen
import moe.ouom.neriplayer.ui.component.focus.createRemoteControlRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 服务器的专辑往往比歌单先到，歌单排在前面也要看得到 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w1280dp-h720dp-land-mdpi")
class BigLibraryGridTest {
    @get:Rule
    val rule = createRemoteControlRule()

    private val albums = List(60) { item("Album $it", ServerCollectionKind.ALBUM) }
    private var items by mutableStateOf(albums)
    private lateinit var input: InputModeManager

    private fun item(name: String, kind: ServerCollectionKind) = BigLibraryItem(BigCollection.Server(ServerAlbum("home", name, name, "", null, 3, kind)), null)

    @Before
    fun showAlbums() {
        val environment = CarTestEnvironment()
        rule.setContent {
            input = LocalInputModeManager.current
            CarTestScreen(IntSize(1280, 720), environment) { BigLibraryGrid("Server", BigLibraryContent(items), 20.dp) }
        }
    }

    private fun playlistsArrive() {
        rule.runOnIdle { items = List(30) { item("Playlist $it", ServerCollectionKind.PLAYLIST) } + albums }
        rule.waitForIdle()
    }

    @Test
    fun playlistsThatArriveLateAreOnScreen() {
        rule.onNodeWithText("Album 0").assertIsDisplayed()
        playlistsArrive()
        rule.onNodeWithText("Playlist 0").assertIsDisplayed()
    }

    @Test
    fun aListThatWasScrolledStaysWhereItIs() {
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(40)
        rule.onNodeWithText("Album 40").assertIsDisplayed()
        playlistsArrive()
        rule.onNodeWithText("Album 40").assertIsDisplayed()
    }

    @Test
    fun theCardInFocusDoesNotMoveAway() {
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        val first = rule.onNode(isFocusable() and (hasText("Album 0") or hasAnyDescendant(hasText("Album 0"))))
        first.requestFocus()
        first.assertIsFocused()
        playlistsArrive()
        first.assertIsFocused()
        first.assertIsDisplayed()
    }
}
