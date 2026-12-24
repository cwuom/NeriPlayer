package moe.ouom.neriplayer.ui.screen.tab.settings.component.playback

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModQualityLevel
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModQualityPicks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModQualityRowsTest {
    @get:Rule
    val rule = createComposeRule()

    private val source = ModSourceSpec("示例音源", listOf("standard", "master"), levels = listOf(ModQualityLevel("master", "臻品母带", "192 kHz / 24 bit", "hires")))
    private val permission = ModPermission.Source.id
    private val mod = InstalledMod(
        ModManifest("a.b", ModKind.Neri, "示例", permissions = listOf(permission)), "", enabled = true, grants = setOf(permission),
        contributions = ModContributions(source = source), quality = ModQualityPicks(cellular = "standard", download = "gone")
    )

    private fun choices(vararg mods: InstalledMod, use: ModQualityUse = ModQualityUse.Stream) = modQualityChoices(mods.toList(), use)

    @Test
    fun onlyRunningSourcesWithNamesOfTheirOwnAreListed() {
        assertEquals(listOf("示例音源"), choices(mod).map { it.name })
        val common = mod.copy(contributions = ModContributions(source = source.copy(qualities = listOf("standard", "hires"), levels = emptyList())))
        for (other in listOf(common, mod.copy(enabled = false), mod.copy(grants = emptySet()), mod.copy(contributions = ModContributions()))) {
            assertTrue(choices(other).isEmpty())
        }
    }

    @Test
    fun aSourceWithAnIconLooksLikeTheBuiltInPlatforms() {
        val icon = ModIcon(listOf(ModIconLayer("M4 4h16v16h-16z")))
        val drawn = mod.copy(contributions = ModContributions(source = source.copy(icon = icon)))
        assertEquals(listOf(icon, null), choices(drawn, mod).map { it.icon })
        rule.setContent { MaterialTheme { Column { ModQualityRows(choices(drawn)) { _, _ -> } } } }
        rule.onNodeWithText("示例音源").assertExists()
        rule.onNodeWithText("示").assertDoesNotExist()
    }

    @Test
    fun everyUseHasItsOwnChoice() {
        assertNull(choices(mod).single().picked)
        assertEquals("standard", choices(mod, use = ModQualityUse.Cellular).single().picked?.id)
        assertNull("a level the mod no longer has", choices(mod, use = ModQualityUse.Download).single().picked)
    }

    @Test
    fun aLevelIsPickedByTheNameTheModGaveItAndCanBeGivenBack() {
        var current by mutableStateOf(mod)
        val picked = mutableListOf<String?>()
        rule.setContent {
            MaterialTheme {
                Column {
                    ModQualityRows(choices(current)) { modId, level ->
                        picked += "$modId $level"
                        current = current.copy(quality = current.quality.with(ModQualityUse.Stream, level))
                    }
                }
            }
        }
        val follow = ApplicationProvider.getApplicationContext<Application>().getString(CoreCommonR.string.mod_quality_follow)
        rule.onNodeWithText(follow).assertExists()
        rule.onNodeWithText("示例音源").performClick()
        rule.onNodeWithText("192 kHz / 24 bit").assertExists()
        rule.onNodeWithText("臻品母带").performClick()
        rule.onNodeWithText("192 kHz / 24 bit").assertDoesNotExist()
        rule.onNodeWithText("臻品母带").assertExists()

        rule.onNodeWithText("示例音源").performClick()
        rule.onNodeWithText(follow).performClick()
        rule.onNodeWithText(follow).assertExists()
        rule.runOnIdle { assertEquals(listOf<String?>("a.b master", "a.b null"), picked) }
    }
}
