package moe.ouom.neriplayer.ui.screen.server.album

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ServerAlbumSongMenuTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun theMenuAlsoHoldsWhatModsAdd() {
        val mod = InstalledMod(
            ModManifest("a.b", ModKind.Neri, "我的模组", permissions = listOf("ui.menu")), "", enabled = true, grants = setOf("ui.menu"),
            contributions = ModContributions(menu = listOf(ModMenuItem("share", "做成卡片")))
        )
        val manager = mock(ModManager::class.java)
        `when`(manager.mods).thenReturn(MutableStateFlow(listOf(mod)))
        val mods = mock(AppMods::class.java)
        `when`(mods.manager).thenReturn(manager)
        val song = SongItem(1, "晴天", "周杰伦", "", 0, 1_000, null, channelId = "a.b", audioId = "1")
        rule.setContent {
            CompositionLocalProvider(LocalSongMenuMods provides mods) {
                MaterialTheme { ServerAlbumSongMenu(song, false, false, false, {}, {}, {}) }
            }
        }
        val more = ApplicationProvider.getApplicationContext<Application>().getString(CoreCommonR.string.cd_more_actions)
        rule.onNodeWithContentDescription(more).performClick()
        rule.onNodeWithText("做成卡片", useUnmergedTree = true).performClick()
        verify(mods).runMenuItem("a.b", "share", ModSubject.Song(song))
    }
}
