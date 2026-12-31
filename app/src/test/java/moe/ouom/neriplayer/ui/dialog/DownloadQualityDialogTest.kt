package moe.ouom.neriplayer.ui.dialog

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableSharedFlow
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.download.quality.DownloadQualityPlatform
import moe.ouom.neriplayer.core.download.quality.DownloadQualityRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModSourceLevels
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.ui.rememberTrafficRiskDownloadRequestState
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h900dp")
class DownloadQualityDialogTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val stored = DownloadAudioQualitySelection("exhigh", "high", "high", mapOf("com.example.other" to "standard"))
    private val chosen = mutableListOf<DownloadAudioQualitySelection>()
    private var dismissed = 0

    private fun show(songs: Int, platforms: List<DownloadQualityPlatform>, mods: List<ModSourceLevels> = emptyList()) {
        val request = DownloadQualityRequest(1L, List(songs) { song(it + 1L) }, songs > 1, platforms, mods, stored)
        rule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false
            ) {
                DownloadQualityDialog(request, onConfirm = { chosen += it }, onDismiss = { dismissed++ })
            }
        }
        rule.mainClock.advanceTimeBy(500L)
    }

    @Test
    fun `one source shows its levels at once and hands back the picked one`() {
        show(songs = 1, listOf(DownloadQualityPlatform.Netease))
        rule.onNodeWithText("Song 1").assertExists()

        rule.onNodeWithText(text(CoreCommonR.string.quality_lossless)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.download_quality_confirm)).performClick()

        assertEquals(listOf(stored.copy(neteaseQuality = "lossless")), chosen)
        assertEquals(0, dismissed)
    }

    @Test
    fun `cancelling picks nothing`() {
        show(songs = 1, listOf(DownloadQualityPlatform.Bilibili))
        rule.onNodeWithText(text(CoreCommonR.string.action_cancel)).performClick()
        assertEquals(1, dismissed)
        assertEquals(emptyList<DownloadAudioQualitySelection>(), chosen)
    }

    @Test
    fun `several sources are opened one at a time and keep what was not touched`() {
        val mod = ModSourceLevels(
            "com.example.demo", "Demo", listOf(ModLevelOption("standard"), ModLevelOption("mod:master", "Master", "24 bit")), "standard"
        )
        show(songs = 3, listOf(DownloadQualityPlatform.Netease, DownloadQualityPlatform.YouTube), listOf(mod))
        rule.onNodeWithText(context.resources.getQuantityString(AppR.plurals.library_song_count, 3, 3)).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.quality_lossless)).assertDoesNotExist()
        rule.onNodeWithText("24 bit").assertDoesNotExist()

        rule.onNodeWithText("Demo").performClick()
        rule.onNodeWithText("24 bit").assertExists()
        rule.onNodeWithText("Master").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("24 bit").assertDoesNotExist()
        rule.onNodeWithText("Master").assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.download_quality_confirm)).performClick()

        assertEquals(listOf(stored.copy(modQualities = stored.modQualities + ("com.example.demo" to "mod:master"))), chosen)
    }

    @Test
    fun `a dialog that was put aside comes back with what was picked`() {
        val requests = List(2) {
            DownloadQualityRequest(it + 1L, listOf(song(it + 1L)), false, listOf(DownloadQualityPlatform.Netease), emptyList(), stored)
        }
        var shown by mutableStateOf<DownloadQualityRequest?>(requests[0])
        rule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false
            ) { DownloadQualityDialogHost(shown, context) }
        }
        fun level(name: Int) = rule.onNode(isSelectable() and hasText(text(name)))
        level(CoreCommonR.string.quality_lossless).performClick()

        rule.runOnIdle { shown = null }
        rule.onNodeWithText("Song 1").assertDoesNotExist()
        rule.runOnIdle { shown = requests[0] }
        level(CoreCommonR.string.quality_lossless).assertIsSelected()

        rule.onNodeWithText(text(CoreCommonR.string.download_quality_confirm)).performClick()
        rule.runOnIdle { shown = requests[1] }
        rule.onNodeWithText("Song 2").assertExists()
        level(CoreCommonR.string.quality_very_high).assertIsSelected()

        rule.runOnIdle { shown = requests[0] }
        level(CoreCommonR.string.quality_very_high).assertIsSelected()
    }

    @Test
    fun `mobile data prompts wait for the one before them`() {
        lateinit var pending: MutableState<TrafficRiskDownloadRequest?>
        rule.setContent { pending = rememberTrafficRiskDownloadRequestState() }
        rule.waitForIdle()
        val prompts = GlobalDownloadManager.trafficRiskDownloadRequests as MutableSharedFlow<TrafficRiskDownloadRequest>
        val (first, second) = List(2) { TrafficRiskDownloadRequest(it + 1L, listOf(song(it + 1L)), TrafficNetworkType.MOBILE, false) }

        rule.runOnIdle { assertTrue(prompts.tryEmit(first) && prompts.tryEmit(second)) }
        rule.runOnIdle { assertEquals(first, pending.value) }
        rule.runOnIdle { pending.value = null }
        rule.runOnIdle { assertEquals(second, pending.value) }
    }

    private fun text(id: Int): String = context.getString(id)

    private fun song(id: Long) =
        SongItem(id = id, name = "Song $id", artist = "Artist", album = "Album", albumId = 0L, durationMs = 1_000L, coverUrl = null)
}
