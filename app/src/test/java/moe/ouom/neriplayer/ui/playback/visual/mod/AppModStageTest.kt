package moe.ouom.neriplayer.ui.playback.visual.mod

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModDateRange
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModMenuItem
import moe.ouom.neriplayer.mod.manifest.ModScheduledLayer
import moe.ouom.neriplayer.mod.manifest.ModUiContributions
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock

/** 保存以后核对外观的那一遍。编译着色器和画图要用真正的显卡，在模拟器上试 */
@RunWith(AndroidJUnit4::class)
class AppModStageTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val stage = AppModStage(context, mock(ModManager::class.java))

    private fun problems(ui: ModUiContributions, menu: List<ModMenuItem> = emptyList()): List<String> = runBlocking {
        val mod = InstalledMod(ModManifest("a.b", ModKind.Neri, "Test"), sha256 = "", contributions = ModContributions(menu = menu, ui = ui))
        stage.problems(mod).map { it.message }
    }

    @Test
    fun appTextsAreFoundByWordingAndByName() = runBlocking {
        val wording = context.getString(CoreCommonR.string.action_cancel)
        assertTrue(stage.texts(wording).any { it.name == "action_cancel" && it.text == wording })
        assertTrue(stage.texts("action_can").any { it.name == "action_cancel" })
        val all = stage.texts("")
        assertTrue("${all.size} texts", all.size > 1_000)
        assertTrue("texts on permission screens are not offered", all.none { it.name.startsWith("mod_") || it.name.startsWith("mcp_") })
    }

    /** 正式包的资源表开头和中间都有空缺，以前第一个就没有，结果一条文字也查不到 */
    @Test
    fun missingNumbersDoNotEndTheList() {
        val table = mapOf(101 to "a", 103 to "b", 700 to "c", 5_000 to "too far away")
        assertEquals(listOf("a", "b", "c"), AppModStage.numbered(100, table::get))
    }

    /** 名字写错、占位符对不上的文字平时只是不生效，写模组的人看不出原因 */
    @Test
    fun textsThatWouldBeIgnoredAreReported() {
        val texts = mapOf(
            "action_cancel" to "Never mind", "not_a_text" to "x", "mod_install" to "Safe", "cover_preview_zoom_percent" to "%1\$s"
        )
        val found = problems(ModUiContributions(texts = mapOf("*" to texts)))
        assertEquals(found.toString(), 3, found.size)
        assertTrue(found.toString(), found.any { it.startsWith("text cover_preview_zoom_percent is not used") })
        assertTrue(found.toString(), "text not_a_text does not exist in this version of the app" in found)
        assertTrue(found.toString(), "text mod_install cannot be changed by mods" in found)
    }

    @Test
    fun iconsAreCheckedEverywhereTheyAreUsed() {
        val broken = ModIcon(listOf(ModIconLayer("M0 0K9 9")))
        val fine = ModIcon(listOf(ModIconLayer("M0 0H24V24Z")))
        val unknownColour = ModIcon(listOf(ModIconLayer("M0 0H24V24Z", color = "red")))
        val found = problems(
            ModUiContributions(
                icons = mapOf("nav.home" to fine, "nav.explore" to unknownColour),
                schedule = listOf(ModScheduledLayer(listOf(ModDateRange("12-25")), icons = mapOf("home.title" to unknownColour)))
            ), listOf(ModMenuItem("go", "Go", broken))
        )
        assertTrue(found.toString(), found.any { it.startsWith("icon nav.explore") } && found.any { it.startsWith("icon home.title") })
        assertTrue(found.toString(), found.any { it.startsWith("icon of menu item go") })
        assertTrue(found.toString(), found.none { "nav.home" in it })
    }
}
