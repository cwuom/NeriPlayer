package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.screen.mod.source.saved.ModTargetRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModPlaylistMenuTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val done = mutableListOf<String>()

    private fun tap(text: String) = rule.onNodeWithText(text).performClick()

    @Test
    fun theMenuOnlyHoldsWhatThePlatformCanDo() {
        var actions by mutableStateOf(ModPlaylistActions(share = true, rename = true, delete = true))
        rule.setContent {
            MaterialTheme { Column { ModPlaylistMenuItems(actions, { done += "close" }, { done += "share" }, { done += "rename" }, { done += "delete" }) } }
        }
        listOf("分享", "重命名歌单", "删除歌单").forEach(::tap)
        assertEquals(listOf("close", "share", "close", "rename", "close", "delete"), done)
        actions = ModPlaylistActions(share = false, rename = false, delete = false)
        for (text in listOf("分享", "重命名歌单", "删除歌单")) rule.onNodeWithText(text).assertDoesNotExist()
    }

    @Test
    fun deletingAsksFirst() {
        rule.setContent { MaterialTheme { ModPlaylistDeletionDialog("跑步", { done += "closed" }) { done += "deleted" } } }
        rule.onNodeWithText("删除「跑步」？").assertIsDisplayed()
        tap("取消")
        assertEquals(listOf("closed"), done)
        tap("删除")
        assertEquals(listOf("closed", "closed", "deleted"), done)
    }

    @Test
    fun everyKindOpensWhereItBelongs() {
        val targets = ModTargetKind.entries.filter(ModTargetKind::savable).map { ModTarget("a.b", it, it.id, "名字 ${it.id}") }
        val opened = mutableListOf<Any>()
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalModPlaylistOpener provides { opened += it }, LocalModCollectionOpener provides { opened += it }) {
                    val open = rememberModTargetOpener()
                    Column { targets.forEach { target -> ModTargetRow(target, offlineMode = false) { open(target) } } }
                }
            }
        }
        targets.forEach { tap(it.title) }
        val playlist = opened.first() as ModPlaylist
        assertEquals(listOf("playlist", "名字 playlist", false), listOf(playlist.id, playlist.title, playlist.editable))
        assertEquals(targets.drop(1), opened.drop(1))
        assertTrue(opened.size == 3)
    }
}
