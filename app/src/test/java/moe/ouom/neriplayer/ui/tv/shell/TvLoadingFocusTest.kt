package moe.ouom.neriplayer.ui.tv.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import moe.ouom.neriplayer.ui.bigscreen.TouchableInput
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigButton
import moe.ouom.neriplayer.ui.bigscreen.component.BigFocusLayer
import moe.ouom.neriplayer.ui.bigscreen.component.BigLoading
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPage
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.bigSections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 平台歌单要等网络，等的这段时间里页面上没有按钮，也不能跑到别的栏目去 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 34, 35], qualifiers = "w960dp-h540dp-land")
class TvLoadingFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val playlist = BigPage.Songs(BigCollection.Songs("mix", "Paper Lanterns", emptyList()))
    private val navigator = BigNavigator(mutableStateOf(BigSection.Library))
    private var loading by mutableStateOf(true)
    private var covered by mutableStateOf(false)
    private var touched by mutableStateOf(false)
    private lateinit var input: InputModeManager
    private lateinit var focus: FocusManager

    @Before
    fun openAPlaylistFromTheLibrary() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.setContent {
            val system = LocalInputModeManager.current
            input = system
            focus = LocalFocusManager.current
            CompositionLocalProvider(LocalInputModeManager provides remember(system) { TouchableInput(system) { touched } }) {
                BigFocusLayer(covered) { TvPages(navigator, null, null, { covered }, {}, Modifier) { Page(it) } }
            }
            if (covered) BigButton("Player", {}, modifier = Modifier.testTag("player"))
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("card").requestFocus()
        press(Key.DirectionCenter)
    }

    @Composable
    private fun Page(page: BigPage) = when {
        page is BigPage.Root -> BigButton("Playlist", { navigator.open(playlist) }, modifier = Modifier.testTag("card"), focusKey = "card")
        loading -> BigLoading()
        else -> BigButton("Song", {}, modifier = Modifier.testTag("song"), focusKey = "song")
    }

    private fun press(key: Key) {
        rule.onRoot().performKeyInput { pressKey(key) }
        settle()
    }

    private fun settle(millis: Long = 1_000) {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(millis)
        rule.waitForIdle()
    }

    private fun assertStillOnThePlaylist() {
        assertEquals(BigSection.Library, navigator.section)
        assertEquals(playlist, navigator.page)
    }

    @Test
    fun theFirstSongGetsTheFocusOnceItIsThere() {
        assertStillOnThePlaylist()
        loading = false
        settle()
        assertStillOnThePlaylist()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    @Test
    fun impatientArrowKeysDoNotLeaveThePlaylist() {
        press(Key.DirectionLeft)
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        assertStillOnThePlaylist()
        loading = false
        settle()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    /** 等歌单的时候开过播放页，收起来以后还要接着等 */
    @Test
    fun theFirstSongStillGetsTheFocusAfterThePlayerWasOpen() {
        covered = true
        settle()
        rule.onNodeWithTag("player").requestFocus()
        settle()
        covered = false
        settle()
        assertStillOnThePlaylist()
        loading = false
        settle()
        assertStillOnThePlaylist()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    @Test
    fun aSongThatArrivesUnderThePlayerGetsTheFocusLater() {
        covered = true
        settle()
        rule.onNodeWithTag("player").requestFocus()
        loading = false
        settle()
        rule.onNodeWithTag("player").assertIsFocused()
        covered = false
        settle()
        assertStillOnThePlaylist()
        rule.onNodeWithTag("song").assertIsFocused()
    }

    /** 页面里的控件消失时，系统会把焦点丢到第一个能选的地方，也就是「首页」 */
    @Test
    fun focusThatFallsOnTheBarDoesNotSwitchTheSection() {
        rule.onNodeWithText(rule.activity.getString(BigSection.Home.labelRes)).requestFocus()
        settle()
        assertStillOnThePlaylist()
    }

    @Test
    fun walkingAlongTheBarStillSwitchesTheSection() {
        press(Key.DirectionUp)
        press(Key.DirectionLeft)
        assertNotEquals(BigSection.Library, navigator.section)
    }

    /** 还没停够就按了确定，返回以后不能过一会儿又跳回去 */
    @Test
    fun backStaysHomeAfterASectionWasOpenedInAHurry() {
        press(Key.DirectionUp)
        press(Key.DirectionLeft)
        assertEquals(BigSection.Home, navigator.section)
        rule.onRoot().performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionCenter)
        }
        settle()
        assertEquals(BigSection.Library, navigator.section)
        press(Key.DirectionUp)
        rule.onNodeWithText(rule.activity.getString(BigSection.Library.labelRes)).assertIsFocused()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertEquals(BigSection.Home, navigator.section)
        rule.onNodeWithText(rule.activity.getString(BigSection.Home.labelRes)).assertIsFocused()
    }

    /** 用空中鼠标点过以后哪里都没有焦点，返回键还是要能一级级退到首页 */
    @Test
    fun backStillLeadsHomeAfterATouch() {
        rule.runOnIdle {
            touched = true
            focus.clearFocus()
        }
        repeat(2) {
            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            settle()
        }
        assertEquals(BigPage.Root(BigSection.Home), navigator.page)
    }

    @Test
    fun theFocusedSectionStaysPutWhenOthersComeBack() {
        rule.runOnIdle { navigator.show(bigSections(localOnly = true)) }
        settle()
        press(Key.DirectionUp)
        press(Key.DirectionRight)
        assertEquals(BigSection.Settings, navigator.section)
        rule.runOnIdle { navigator.show(bigSections(localOnly = false)) }
        settle()
        assertEquals(BigSection.Settings, navigator.section)
        rule.onNodeWithText(rule.activity.getString(BigSection.Settings.labelRes)).assertIsFocused()
    }
}
