package moe.ouom.neriplayer.ui.bigscreen.mod

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Duration
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.audio.LxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ButtonsBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.bigscreen.shell.BigNavigator
import moe.ouom.neriplayer.ui.bigscreen.shell.BigPage
import moe.ouom.neriplayer.ui.bigscreen.shell.BigSection
import moe.ouom.neriplayer.ui.bigscreen.shell.LocalBigScreen
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class BigModPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeModPages()
    private val navigator = BigNavigator(mutableStateOf(BigSection.entries.first()))

    @Before
    fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        rule.waitForIdle()
    }

    private fun show() {
        fake.state.value = ModPageState(
            "Report", listOf(
                ListBlock("l", listOf(PageRow("1", "First", action = ModPageAction(run = 1L)))),
                ButtonsBlock("b", "button", listOf(ModPageButton("Clear", action = ModPageAction(run = 2L))))
            ), ready = true
        )
        rule.setContent {
            val environment = BigEnvironment(rule.activity, rememberCoroutineScope(), navigator, BigPanelState(), mock(AppPlaybackActions::class.java)) {}
            MaterialTheme { CompositionLocalProvider(LocalBigScreen provides environment, LocalSongMenuMods provides fake.mods) { BigModPage(fake.link) } }
        }
        settle()
    }

    private fun press(key: Key) {
        rule.onRoot().performKeyInput { pressKey(key) }
        settle()
    }

    /** 页面里的控件本来给手指用，只用方向键和确定键也要走得到、按得动 */
    @Test
    fun theRemoteReachesEverythingOnThePage() {
        show()
        rule.onNodeWithText("First").assertExists()
        repeat(6) {
            press(Key.DirectionDown)
            press(Key.DirectionCenter)
        }
        runBlocking {
            verify(fake.view, atLeastOnce()).press(1L, null)
            verify(fake.view, atLeastOnce()).press(2L, null)
        }
    }

    /** 页面里点了又打开同一种页，退一步要回到上一层，不是把两层一起关掉 */
    @Test
    fun aPageOpenedFromItselfDoesNotStackUp() {
        val other = ModPageLink("a.b", ModPageTarget("other"))
        listOf(fake.link, fake.link, other, fake.link).forEach { navigator.open(BigPage.Mod(it)) }
        assertEquals("the same link right on top opens once", 3, navigator.depth)
        assertEquals("each level has its own key", 4, navigator.pageKeys.toSet().size)
        navigator.back()
        assertEquals(other, (navigator.page as BigPage.Mod).link)
    }

    @Test
    fun aPageThatClosesItselfGoesBackOneStep() {
        navigator.open(BigPage.Mod(fake.link))
        show()
        assertEquals(BigPage.Mod(fake.link), navigator.page)
        fake.state.value = fake.state.value.copy(finished = true)
        settle()
        assertEquals(false, navigator.canGoBack)
    }

    /** 音源里的歌单和专辑由应用来画，别的才是模组页 */
    @Test
    fun listsFromASourceOpenLikeTheOnesInTheLibrary() {
        val catalog = ModCatalog(fake.manager, mock(LxPlatforms::class.java))
        val playlist = ModPlaylist("a.b", "1", "List", editable = false)
        val album = ModAlbum("a.b", "2", "Album")
        fun page(target: ModPageTarget) = bigPageOf(ModPageLink("a.b", target), catalog)
        assertEquals(BigPage.Songs(BigCollection.ModList(playlist)).key, page(ModPageTarget(playlist = playlist.link())).key)
        assertEquals(BigPage.Songs(BigCollection.ModRecord(album)).key, page(ModPageTarget(album = album.link())).key)
        val artist = ModPageTarget(artist = ModArtist("a.b", "3", "One").link())
        assertEquals(BigPage.Mod(ModPageLink("a.b", artist)), page(artist))
        assertEquals(BigPage.Mod(fake.link), page(fake.link.target))
    }
}
