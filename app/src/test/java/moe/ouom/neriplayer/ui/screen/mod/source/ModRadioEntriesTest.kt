package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.source.ModRadioMode
import moe.ouom.neriplayer.core.mod.source.ModRadioState
import moe.ouom.neriplayer.core.mod.source.ModRadioStation
import moe.ouom.neriplayer.core.mod.source.ModSourceActions
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.source.ModRadio
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.tab.explore.LocalShelfRows
import moe.ouom.neriplayer.ui.screen.tab.explore.ModPlaylistRow
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModRadioEntriesTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val installed = MutableStateFlow(listOf(InstalledMod(ModManifest("a.b", ModKind.Neri, "Demo"), "")))
    private val state = MutableStateFlow(ModRadioState())
    private val done = mutableListOf<String>()
    private val manager = mock(ModManager::class.java).also { `when`(it.mods).thenReturn(installed) }
    private val radio = mock(ModRadio::class.java, Answer { call -> if (call.method.name == "canStart") installed.value.isNotEmpty() else null })
    private val station = mock(ModRadioStation::class.java, Answer { call ->
        when (call.method.name) {
            "getState" -> state
            "start" -> null.also {
                done += "start"
                state.value = ModRadioState(call.arguments[0] as ModRadioMode, starting = true)
            }
            "stop" -> null.also {
                done += "stop"
                state.value = ModRadioState()
            }
            else -> null
        }
    })
    private val sources = mock(ModSourceActions::class.java, Answer { call ->
        when {
            call.method.name.startsWith("getStation") -> station
            call.method.name == "getRadio" -> radio
            else -> null
        }
    })
    private val mods = mock(AppMods::class.java).also {
        `when`(it.manager).thenReturn(manager)
        `when`(it.sources).thenReturn(sources)
    }
    private var offline by mutableStateOf(false)
    private var song by mutableStateOf(with(ModSongRef("a.b", "7")) { SongItem(numericId, "晴天", "", "", 0, 0, null, channelId = "mod", audioId = audioId) })

    private fun show(withMods: AppMods? = mods) = rule.setContent {
        MaterialTheme {
            CompositionLocalProvider(LocalSongMenuMods provides withMods) {
                Column {
                    ModRadioAction(song, offline)
                    ModRadioRow(mods, "a.b", offline)
                }
            }
        }
    }

    private fun missing(vararg texts: String) = texts.forEach { rule.onNodeWithText(it).assertDoesNotExist() }

    @Test
    fun bothEntriesStartTheirOwnRadio() {
        show()
        rule.onNodeWithText("播放相似歌曲").performClick()
        assertEquals("晴天", state.value.mode?.seed?.name)
        missing("播放相似歌曲", "开始漫游")
        state.value = ModRadioState()
        rule.onNodeWithText("开始漫游").performClick()
        assertEquals(ModRadioMode("a.b"), state.value.mode)
        assertEquals(listOf("start", "start"), done)
    }

    /** 图标占满封面的位置，文字才和下面的歌单对得齐 */
    @Test
    fun theRowLinesUpWithThePlaylistsBelowIt() {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                CompositionLocalProvider(LocalShelfRows provides true) {
                    Column {
                        ModRadioRow(mods, "a.b", offline)
                        ModPlaylistRow(ModPlaylist("a.b", "1", "我的歌单", songCount = 1), false) {}
                    }
                }
            }
        }
        val (radio, playlist) = listOf("开始漫游", "我的歌单").map { rule.onNodeWithText(it, useUnmergedTree = true).getBoundsInRoot().left.value }
        assertEquals("the margin, a cover and the gap", 104f, radio, 0.6f)
        assertEquals(playlist, radio, 0.6f)
    }

    @Test
    fun songsFromElsewhereAndSourcesWithoutRadioOfferNothing() {
        show()
        song = SongItem(1, "a", "", "netease", 0, 0, null)
        missing("播放相似歌曲")
        installed.value = emptyList()
        missing("开始漫游")
    }

    @Test
    fun beingOfflineStartsNothingButStillStops() {
        offline = true
        show(withMods = null)
        missing("播放相似歌曲", "开始漫游")
        state.value = ModRadioState(ModRadioMode("a.b"))
        rule.onNodeWithText("结束漫游").performClick()
        assertEquals(listOf("stop"), done)
    }
}
