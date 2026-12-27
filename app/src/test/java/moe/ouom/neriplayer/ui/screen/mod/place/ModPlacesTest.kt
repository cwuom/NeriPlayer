package moe.ouom.neriplayer.ui.screen.mod.place

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Duration
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.mod.manifest.ModBarButton
import moe.ouom.neriplayer.mod.manifest.ModCard
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.ui.component.playlist.PlaylistSelectionActions
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.screen.mod.page.any
import moe.ouom.neriplayer.ui.screen.tab.library.LocalArtistGridCard
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 模组放进应用自己的页面里的菜单、按钮和卡片 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
class ModPlacesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeModPages()
    private val playlist = ModSubject.Collection(ModSubject.PLAYLIST, "netease", "1", "歌单")
    private val song = SongItem(1, "晴天", "", "", 0, 1, null, channelId = "netease", audioId = "1")
    private var taps = 0

    // 单独跑这个类时没有别的测试替它准备，封面查找会报错
    @Before
    fun bindMediaHost() = LocalMediaHostAccess.bind(
        downloads = AndroidLocalMediaDownloads,
        covers = AndroidLocalMediaCovers,
        crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
    )

    private fun install(contributions: ModContributions) {
        `when`(fake.mods.manager.pageFor(any(), any())).thenAnswer { it.arguments[0] }
        fake.installed.value = listOf(
            fake.mod(contributions = contributions.copy(pages = listOf(ModPageSpec("report", "听歌报告"))), permissions = setOf("ui.page", "ui.bar", "ui.menu"))
        )
    }

    private fun show(content: @Composable () -> Unit) {
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSongMenuMods provides fake.mods, LocalModMenu provides rememberModMenu(fake.mods)) {
                    Box {
                        content()
                        ModMenuOverlay()
                    }
                }
            }
        }
        settle()
    }

    private fun settle(millis: Long = 1_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        rule.waitForIdle()
    }

    private fun more() = rule.onNodeWithContentDescription("更多操作")

    @Test
    fun aRowOpensTheMenuWithALongPress() {
        install(ModContributions(menu = listOf(ModMenuItem("m", "算一算", targets = listOf("playlist")))))
        show {
            Column {
                Text("我的歌单", Modifier.modClickable({ playlist }) { taps++ })
                Text("我的专辑", Modifier.modClickable({ playlist.copy(kind = ModSubject.ALBUM) }) { taps++ })
            }
        }
        rule.onNodeWithText("我的歌单").performClick()
        assertEquals(1, taps)
        rule.onNodeWithText("我的歌单").performTouchInput { longClick() }
        settle()
        rule.onNodeWithText("算一算").assertIsDisplayed().performClick()
        settle()
        verify(fake.mods).runMenuItem("a.b", "m", playlist)
        rule.onNodeWithText("算一算").assertDoesNotExist()
        rule.onNodeWithText("我的专辑").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
    }

    @Test
    fun anArtistOfTheLocalLibraryHasTheMenuToo() {
        install(ModContributions(menu = listOf(ModMenuItem("m", "算一算", targets = listOf("artist")))))
        val artist = LocalArtistSummary("林俊杰", listOf(song))
        show { LocalArtistGridCard(artist, { taps++ }, offlineMode = true) }
        rule.onNodeWithText("林俊杰").performClick()
        assertEquals(1, taps)
        rule.onNodeWithText("林俊杰").performTouchInput { longClick() }
        settle()
        rule.onNodeWithText("算一算").assertIsDisplayed().performClick()
        settle()
        verify(fake.mods).runMenuItem("a.b", "m", artist.modSubject())
    }

    @Test
    fun theSelectionBarHandsOverWhatIsPicked() {
        var picked by mutableStateOf(emptyList<SongItem>())
        install(ModContributions(menu = listOf(ModMenuItem("m", "算一算", targets = listOf("songs")))))
        show {
            PlaylistSelectionActions(
                allSelected = false, onToggleSelectAll = {}, canExport = false, onExport = {}, selectedSongs = { picked }
            )
        }
        more().assertIsNotEnabled()
        picked = listOf(song)
        settle()
        more().performClick()
        settle()
        rule.onNodeWithText("算一算").performClick()
        settle()
        verify(fake.mods).runMenuItem("a.b", "m", ModSubject.Songs(listOf(song)))
    }

    @Test
    fun theSelectionBarIsAsBeforeWithoutMods() {
        fake.installed.value = emptyList()
        show {
            PlaylistSelectionActions(
                allSelected = false, onToggleSelectAll = {}, canExport = false, onExport = {}, selectedSongs = { error("nobody asked") }
            )
            ModMoreButton { error("nobody asked") }
        }
        more().assertDoesNotExist()
    }

    @Test
    fun aListThatUsesTheLongPressGetsAButton() {
        install(ModContributions(menu = listOf(ModMenuItem("m", "算一算", targets = listOf("playlist")))))
        show { ModMoreButton { playlist } }
        more().performClick()
        settle()
        rule.onNodeWithText("算一算").performClick()
        settle()
        verify(fake.mods).runMenuItem("a.b", "m", playlist)
    }

    @Test
    fun theTopOfADetailPageCollectsEverythingInOneMenu() {
        install(
            ModContributions(
                buttons = listOf(ModBarButton("b", "playlist.top", "看报告", page = fake.link.target), ModBarButton("c", "playlist.top", "问脚本")),
                menu = listOf(ModMenuItem("m", "算一算", targets = listOf("playlist")))
            )
        )
        show { Row { ModSubjectActions(playlist) } }
        for (title in listOf("看报告", "问脚本", "算一算")) {
            // 都是模组加的，用模组的图标，和应用自己的三个点分得开
            rule.onNodeWithContentDescription("模组").performClick()
            settle()
            rule.onNodeWithText(title).performClick()
            settle()
        }
        verify(fake.mods).openPage("a.b", fake.link.target, playlist)
        verify(fake.mods).pressBar("a.b", "c", playlist)
        verify(fake.mods).runMenuItem("a.b", "m", playlist)
    }

    @Test
    fun thePlayerButtonStaysAwayWhenThereIsNoRoom() {
        install(ModContributions(buttons = listOf(ModBarButton("b", "player.top", "这首歌"))))
        var fits by mutableStateOf(false)
        show { ModPlayerButton(fits, 48.dp) }
        rule.onNodeWithContentDescription("这首歌").assertDoesNotExist()
        fits = true
        settle()
        rule.onNodeWithContentDescription("这首歌").performClick()
        verify(fake.mods).pressBar("a.b", "b", null)
    }

    @Test
    fun aCardOnlyTakesRoomOnceItHasSomething() {
        install(ModContributions(cards = listOf(ModCard("c", "home", fake.link.target, "今天听了什么"))))
        fake.state.value = ModPageState("听歌报告", loading = true)
        show { Column(Modifier.fillMaxWidth().testTag("around")) { ModCards(ModCardPlaces.HOME, offlineMode = false) } }
        rule.onNodeWithTag("around").assertHeightIsEqualTo(0.dp)
        fake.state.value = ModPageState("听歌报告", error = IOException("断网了"))
        settle()
        rule.onNodeWithTag("around").assertHeightIsEqualTo(0.dp)
        fake.state.value = ModPageState("听歌报告", List(9) { ListBlock("l$it", listOf(PageRow("1", "第 $it 块"))) }, ready = true)
        settle()
        rule.onNodeWithText("第 0 块").assertIsDisplayed()
        rule.onNodeWithText("第 8 块").assertDoesNotExist()
        rule.onNodeWithText("今天听了什么").performClick()
        verify(fake.mods).openPage("a.b", fake.link.target)
        fake.installed.value = listOf(fake.installed.value.single().copy(enabled = false))
        settle()
        rule.onNodeWithTag("around").assertHeightIsEqualTo(0.dp)
    }

    @Test
    fun comingBackShowsTheSameCardAgain() {
        install(ModContributions(cards = listOf(ModCard("c", "playlist", fake.link.target))))
        fake.state.value = ModPageState("听歌报告", listOf(ListBlock("l", listOf(PageRow("1", "晴天")))), ready = true)
        var visible by mutableStateOf(true)
        var about by mutableStateOf(playlist)
        show { if (visible) ModSubjectCards(about, inset = 20.dp, offlineMode = false) }
        rule.onNodeWithText("晴天").assertIsDisplayed()
        visible = false
        settle()
        about = playlist.copy(songCount = 30)
        visible = true
        rule.waitForIdle()
        rule.onNodeWithText("晴天").assertIsDisplayed()
        verify(fake.mods.manager, times(1)).pageFor(fake.link.target, playlist)
        about = playlist.copy(id = "2")
        settle()
        verify(fake.mods.manager, times(1)).pageFor(fake.link.target, playlist.copy(id = "2"))
    }

    @Test
    fun cardsAboveAListScrollAwayWithIt() {
        install(ModContributions(cards = listOf(ModCard("c", "library", fake.link.target))))
        fake.state.value = ModPageState("听歌报告", listOf(ListBlock("l", listOf(PageRow("1", "晴天")))), ready = true)
        show {
            ModCardColumn(ModCardPlaces.LIBRARY, canScroll = { true }) {
                LazyColumn(Modifier.testTag("list")) { items(40) { Text("$it", Modifier.fillMaxWidth().height(60.dp)) } }
            }
        }
        rule.onNodeWithText("晴天").assertIsDisplayed()
        rule.onNodeWithTag("list").performTouchInput { down(center); repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, -60f)) }; up() }
        settle()
        assertEquals(false, runCatching { rule.onNodeWithText("晴天").assertIsDisplayed() }.isSuccess)
    }
}
