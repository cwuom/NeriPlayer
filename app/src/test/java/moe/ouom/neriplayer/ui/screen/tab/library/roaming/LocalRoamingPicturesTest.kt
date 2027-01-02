package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.roaming.RoamingSourceCoverage
import moe.ouom.neriplayer.core.roaming.RoamingState
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.roaming.RoamingCatalog
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.roaming.RoamingKind
import moe.ouom.neriplayer.data.roaming.RoamingScene
import moe.ouom.neriplayer.data.roaming.of
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 漫游分区在两种外观里的样子：能漫游、正在漫游、歌不够、选范围和自动歌单 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-w400dp-h860dp-port-xhdpi")
class LocalRoamingPicturesTest {
    @get:Rule(order = 0)
    val app = SettingsAppRule()

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var page by mutableStateOf("ready")
    private val sad = RoamingChoice(RoamingFeeling.SAD, RoamingScene.STUDY, setOf(RoamingKind.Instrumental, RoamingKind.Genre("民谣")))
    private val actions = LocalRoamingActions({}, {}, {}, {}, {})

    @Test
    fun `the tab in the clean look is drawn for comparison`() = draw("clean", UiStyle.Clean, dark = false)

    @Test
    fun `the tab in the material look is drawn for comparison`() = draw("material", UiStyle.Material, dark = true)

    private fun draw(name: String, style: UiStyle, dark: Boolean) {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = dark, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = style, animateColors = false) {
                Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onSurface) { Box(Modifier.fillMaxSize()) { Page() } }
            }
        }
        for (shown in listOf("ready", "playing", "locked", "sources", "mix")) {
            rule.runOnIdle { page = shown }
            rule.waitForIdle()
            rule.runOnUiThread { PagePictures.save("local-roaming-$name-$shown", rule.activity.window.decorView) }
        }
        rule.runOnIdle { page = "ready" }
        rule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("自动歌单"))
        // 场景里也有这两个词，卡片排在最后。选靠上的两张，下面的会被托盘盖住
        rule.onAllNodesWithText("学习").onLast().performTouchInput { longClick() }
        rule.onAllNodesWithText("咖啡馆").onLast().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("已选 2 项").assertIsDisplayed()
        rule.runOnUiThread { PagePictures.save("local-roaming-$name-selecting", rule.activity.window.decorView) }
    }

    @Composable
    private fun Page() = when (page) {
        "ready" -> Tab(RoamingChoice(), samples(analyzed = 96))
        "playing" -> Tab(sad.copy(sources = setOf("local:1", "local:2")), samples(analyzed = 96), RoamingState(sad))
        "locked" -> Tab(RoamingChoice(), samples(analyzed = 12, missing = 300))
        "sources" -> RoamingSourcePicker("漫游范围", "完成", playlists, setOf("local:2"), true) {}
        else -> LocalRoamingMixContent(
            sad.copy(scene = null, kinds = emptySet()), RoamingMixPage(samples(analyzed = 24).tracks.map { it.song }, cover = null), saving = false, offlineMode = false,
            snackbar = remember { SnackbarHostState() }, actions = RoamingMixActions({}, {}, {}, {}, {})
        )
    }

    @Composable
    private fun Tab(choice: RoamingChoice, catalog: RoamingCatalog<SongItem>, state: RoamingState<RoamingChoice> = RoamingState()) =
        LocalRoamingContent(choice, catalog, state, actions, rememberLazyListState()) {}

    private val playlists = listOf("我喜欢的音乐" to 182, "通勤路上" to 46, "下雨天" to 23, "Piano at Night" to 31).mapIndexed { index, (name, total) ->
        RoamingSourceCoverage("local:${index + 1}", name, total / (index + 1), total, emptyList())
    }

    private fun samples(analyzed: Int, missing: Int = 0): RoamingCatalog<SongItem> {
        val names = listOf("没有寄出的信" to "林夏", "Paper Boats" to "June Harbor", "晚风" to "南方小城", "雨の向こう" to "海辺の灯")
        val moods = listOf(MusicMood.Sad, MusicMood.Calm, MusicMood.Happy, MusicMood.Healing, MusicMood.Energetic)
        val genres = listOf("流行-华语流行", "纯音乐", "民谣", "流行-日本流行", "摇滚", "电子")
        val songs = List(analyzed + missing) { index ->
            val (name, artist) = names[index % names.size]
            SongItem(index.toLong(), name, artist, "晴天的尾巴", 1L, 200_000L + index * 1_000L, null)
        }
        return RoamingCatalog.of(songs, songs.take(analyzed).withIndex().associate { (index, song) ->
            song.stableKey() to TrackMood(
                listOf(MoodShare(moods[index % moods.size], 1f)), listOf(genres[index % genres.size]), source = InsightSource.Local
            )
        })
    }
}
