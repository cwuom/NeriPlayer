package moe.ouom.neriplayer.ui.bigscreen.library

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigMore
import moe.ouom.neriplayer.ui.car.CarTestEnvironment
import moe.ouom.neriplayer.ui.car.CarTestScreen
import moe.ouom.neriplayer.ui.component.focus.createRemoteControlRule
import moe.ouom.neriplayer.ui.i18n.UiText
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 服务器的专辑往往比歌单先到，歌单排在前面也要看得到 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 35], qualifiers = "w1280dp-h720dp-land-mdpi")
class BigLibraryGridTest {
    @get:Rule
    val rule = createRemoteControlRule()

    private val albums = albums(0..<60)
    private val nextAlbums = albums(60..<120)
    private var items by mutableStateOf(albums)
    private var more by mutableStateOf(BigMore(available = false, loading = false, load = {}))
    private lateinit var input: InputModeManager

    private fun albums(numbers: IntRange) = numbers.map { item("Album $it", ServerCollectionKind.ALBUM) }

    private fun playlist(name: String) = listOf(item(name, ServerCollectionKind.PLAYLIST))

    private fun item(name: String, kind: ServerCollectionKind) = BigLibraryItem(BigCollection.Server(ServerAlbum("home", name, name, "", null, 3, kind)), null)

    @Before
    fun showAlbums() {
        val environment = CarTestEnvironment()
        rule.setContent {
            input = LocalInputModeManager.current
            CarTestScreen(IntSize(1280, 720), environment) { BigLibraryGrid("Server", BigLibraryContent(items, more = more), 20.dp) }
        }
    }

    private fun playlistsArrive() {
        rule.runOnIdle { items = List(30) { item("Playlist $it", ServerCollectionKind.PLAYLIST) } + albums }
        rule.waitForIdle()
    }

    private fun card(name: String) = rule.onNode(isFocusable() and (hasText(name) or hasAnyDescendant(hasText(name))))

    private fun retryButton() = card(rule.activity.getString(AppR.string.home_feed_retry))

    /** 最后一行的重试按下去，正在等结果 */
    private fun pressRetry() {
        val waiting = BigMore(available = true, loading = true, load = {})
        rule.runOnIdle {
            input.requestInputMode(InputMode.Keyboard)
            more = BigMore(available = true, loading = false, load = { more = waiting }, error = UiText.Literal("No connection"))
        }
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(items.size)
        retryButton().requestFocus()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertSame(waiting, more) }
    }

    /** [loading] 是还有一部分没回来 */
    private fun retryBrings(result: List<BigLibraryItem>, loading: Boolean = false) {
        rule.runOnIdle {
            items = result
            more = BigMore(available = loading, loading = loading, load = {})
        }
        rule.waitForIdle()
    }

    private fun assertFocusOn(name: String) {
        card(name).assertIsFocused()
        card(name).assertIsDisplayed()
    }

    @Test
    fun retryingGoesToThePlaylistsInFront() {
        pressRetry()
        retryBrings(playlist("Playlist 0") + albums)
        assertFocusOn("Playlist 0")
        retryButton().assertDoesNotExist()
    }

    @Test
    fun retryingGoesToTheFirstAlbumOfTheNextPage() {
        pressRetry()
        retryBrings(albums + nextAlbums)
        assertFocusOn("Album 60")
    }

    /** 上次存下的歌单还在，服务器恢复以后给的往往一模一样 */
    @Test
    fun retryingWithNothingNewKeepsTheFocusInTheList() {
        pressRetry()
        retryBrings(albums)
        assertFocusOn("Album 59")
        retryButton().assertDoesNotExist()
    }

    @Test
    fun aPlaylistThatReplacedAnotherIsFound() {
        rule.runOnIdle { items = playlist("Old playlist") + albums }
        pressRetry()
        retryBrings(playlist("New playlist") + albums)
        assertFocusOn("New playlist")
    }

    @Test
    fun albumsThatComeFirstDoNotHideThePlaylists() {
        pressRetry()
        retryBrings(albums + nextAlbums, loading = true)
        retryButton().assertIsFocused()
        retryBrings(playlist("Playlist 0") + albums + nextAlbums)
        assertFocusOn("Playlist 0")
    }

    /** 另一台服务器迟迟不回，不能一直占着焦点；已经落到专辑上以后也不再挪走 */
    @Test
    fun aSlowServerDoesNotHoldTheFocus() {
        pressRetry()
        retryBrings(albums + nextAlbums, loading = true)
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitForIdle()
        assertFocusOn("Album 60")
        retryBrings(playlist("Playlist 0") + albums + nextAlbums)
        assertFocusOn("Album 60")
    }

    @Test
    fun anotherFailureLeavesTheFocusOnTheButton() {
        pressRetry()
        rule.runOnIdle { more = BigMore(available = true, loading = false, load = {}, error = UiText.Literal("No connection")) }
        rule.waitForIdle()
        retryButton().assertIsFocused()
        pressRetry()
        retryBrings(playlist("Playlist 0") + albums)
        assertFocusOn("Playlist 0")
    }

    @Test
    fun aCardThatTookTheFocusDuringTheRetryKeepsIt() {
        pressRetry()
        card("Album 59").requestFocus()
        retryBrings(playlist("Playlist 0") + albums)
        assertFocusOn("Album 59")
    }

    @Test
    fun aListThatWasScrolledDuringTheRetryStaysWhereItIs() {
        pressRetry()
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        retryBrings(playlist("Playlist 0") + albums)
        rule.onNodeWithText("Album 20").assertIsDisplayed()
        rule.onNodeWithText("Playlist 0").assertDoesNotExist()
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
        val first = card("Album 0")
        first.requestFocus()
        first.assertIsFocused()
        playlistsArrive()
        first.assertIsFocused()
        first.assertIsDisplayed()
    }
}
