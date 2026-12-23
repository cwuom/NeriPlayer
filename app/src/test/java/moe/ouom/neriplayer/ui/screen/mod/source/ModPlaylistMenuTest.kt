package moe.ouom.neriplayer.ui.screen.mod.source

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.ui.screen.mod.source.saved.ModTargetRow
import org.junit.Assert.assertEquals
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
        val here = mutableListOf<ModPlaylist>()
        val pages = mutableListOf<ModPageTarget>()
        val opener = ModOpener({ here += it }) { _, page -> pages += page }
        rule.setContent {
            MaterialTheme { Column { targets.forEach { target -> ModTargetRow(target, offlineMode = false) { opener.target(target) } } } }
        }
        targets.forEach { tap(it.title) }
        val playlist = here.single()
        assertEquals(listOf("playlist", "名字 playlist", false), listOf(playlist.id, playlist.title, playlist.editable))
        fun JsonObject?.text(name: String) = this?.get(name)?.jsonPrimitive?.content
        assertEquals("album" to "名字 album", pages.first().album.let { it.text("id") to it.text("title") })
        assertEquals("artist" to "名字 artist", pages.last().artist.let { it.text("id") to it.text("name") })
        assertEquals(2, pages.size)
    }
}
