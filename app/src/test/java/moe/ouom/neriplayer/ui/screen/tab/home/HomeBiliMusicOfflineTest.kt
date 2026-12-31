package moe.ouom.neriplayer.ui.screen.tab.home

import android.app.Application
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.bilibili.music.BiliMusicHotVideo
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeBiliMusicRankState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-rUS-w411dp-h850dp")
class HomeBiliMusicOfflineTest {
    @get:Rule val compose = createComposeRule()

    private var online by mutableStateOf(true)
    private var cardEnabled by mutableStateOf(true)

    /** 联网时加载到的内容在进入脱机模式后还留在状态里，不能因此继续显示 */
    @Test fun loadedSectionsDisappearOfflineAndComeBackOnline() {
        render(HomeUiState(
            biliMusicRank = HomeBiliMusicRankState(error = UiText.Literal("Chart failed")),
            biliMusicHot = HomeSectionState(items = listOf(video("Loaded video")))
        ))
        assertSections(visible = true, "Bilibili music chart", "Bilibili music hot", "Chart failed", "Loaded video")

        compose.runOnIdle { online = false }
        assertSections(visible = false, "Bilibili music chart", "Bilibili music hot", "Chart failed", "Loaded video")

        compose.runOnIdle { online = true }
        assertSections(visible = true, "Bilibili music chart", "Bilibili music hot", "Chart failed", "Loaded video")
    }

    @Test fun theDisabledCardStaysHiddenOnline() {
        cardEnabled = false
        render(HomeUiState(
            biliMusicRank = HomeBiliMusicRankState(loading = true),
            biliMusicHot = HomeSectionState(loading = true)
        ))
        assertSections(visible = false, "Bilibili music chart", "Bilibili music hot")
    }

    private fun assertSections(visible: Boolean, vararg texts: String) = texts.forEach { text ->
        compose.onNodeWithText(text, substring = true).run { if (visible) assertExists() else assertDoesNotExist() }
    }

    private fun video(title: String) = BiliMusicHotVideo(
        aid = 1L, bvid = "BV1", cid = 1L, title = title, coverUrl = "", durationSec = 60, uploader = "Uploader",
        uploaderMid = 1L, viewCount = 1L, danmakuCount = 1L, pubdateSec = 0L, tname = "Music"
    )

    private fun render(ui: HomeUiState) = compose.setContent {
        val env = HomeMajorSectionEnv(
            ui = ui, showContinue = false, showTrending = false, showRadar = false, showRecommended = false,
            showBiliMusic = cardEnabled, showOnlineFeeds = online, offlineMode = !online,
            continueShelf = remember { HomeContinueShelfState() }, radarPlaylistListState = rememberLazyListState(),
            loadingText = "Loading", registerKey = { it }
        )
        LazyVerticalGrid(columns = GridCells.Fixed(2)) { addHomeBiliMusicBlock(env) }
    }
}
