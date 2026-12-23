package moe.ouom.neriplayer.ui.screen.tab.settings.home

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.ModScriptLoader
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h1400dp-xhdpi")
class SettingsHomeTakeoverTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeModPages()
    private val page = ModHomeSpec(page = ModPageTarget("report"))
    private val order = ModHomeSpec(order = listOf("radar"))
    private var taps = 0

    @Before
    fun settings() {
        `when`(fake.manager.agreedOptions).thenReturn(MutableSharedFlow())
        `when`(fake.mods.scripts).thenReturn(mock(ModScriptLoader::class.java))
        runBlocking { `when`(fake.manager.settings("a.b")).thenReturn(mapOf("cards" to JsonPrimitive(true))) }
    }

    private fun mod(home: ModHomeSpec? = page, id: String = "a.b", name: String = "听歌报告", turn: Long = 1L, settings: Boolean = true): InstalledMod = fake.mod(
        contributions = ModContributions(pages = listOf(ModPageSpec("report", "听歌报告")), home = home), permissions = setOf("ui.page", "ui.home")
    ).let { base ->
        val own = if (settings) listOf(ModSetting("cards", ModSettingType.Switch, "大一点的卡片")) else emptyList()
        base.copy(manifest = base.manifest.copy(id = id, name = name, settings = own), homeTurn = turn)
    }

    private fun show(vararg installed: InstalledMod) {
        fake.installed.value = installed.toList()
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalSongMenuMods provides fake.mods) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        SettingsHomeSections { Text("首页各部分的顺序", Modifier.clickable { taps++ }) }
                    }
                }
            }
        }
        settle()
    }

    private fun settle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        rule.waitForIdle()
    }

    private fun text(id: Int, vararg args: Any) = rule.activity.getString(id, *args)
    private fun count(text: String, expected: Int) = rule.onAllNodesWithText(text).assertCountEquals(expected)

    @Test
    fun withoutAModThereAreOnlyTheUsualRows() {
        show(mod(home = null))
        rule.onNodeWithText("首页各部分的顺序").performClick()
        assertEquals(1, taps)
        count(text(CoreCommonR.string.mod_home_title), 0)
        count("大一点的卡片", 0)
    }

    @Test
    fun aModThatReplacesHomeBlocksTheRowsAndBringsItsOwn() {
        show(mod())
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_title)).assertIsDisplayed()
        val note = text(CoreCommonR.string.mod_home_replaced, "听歌报告")
        rule.onNodeWithText(note).assertIsDisplayed()
        count("首页各部分的顺序", 0)
        rule.onNodeWithContentDescription(note).assertIsNotEnabled().performClick()
        assertEquals("a tap does not get through", 0, taps)

        rule.onNodeWithText("大一点的卡片").performClick()
        settle()
        runBlocking { verify(fake.manager).setSetting("a.b", "cards", JsonPrimitive(false)) }
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_own)).performClick()
        verify(fake.desk).choose(null)

        fake.installed.value = listOf(mod(turn = -1L))
        settle()
        rule.onNodeWithText("首页各部分的顺序").performClick()
        assertEquals("everything is as before", 1, taps)
        count("大一点的卡片", 0)
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_free)).assertIsDisplayed()
        rule.onNodeWithText("听歌报告").performClick()
        verify(fake.desk).choose("a.b")

        fake.installed.value = emptyList()
        settle()
        count(text(CoreCommonR.string.mod_home_title), 0)
    }

    @Test
    fun severalModsCanBeChosenFrom() {
        show(mod(turn = 1L), mod(id = "c.d", name = "早上好", turn = 2L, settings = false))
        rule.onNodeWithText("听歌报告").assertIsSelected()
        rule.onNodeWithText("早上好").performClick()
        verify(fake.desk).choose("c.d")
        fake.installed.value = listOf(mod(turn = 2L), mod(id = "c.d", name = "早上好", turn = 1L, settings = false))
        settle()
        rule.onNodeWithText("早上好").assertIsSelected()
        count("大一点的卡片", 0)
    }

    @Test
    fun aModThatOnlyArrangesLeavesTheRowsUsable() {
        show(mod(order))
        rule.onNodeWithText(text(CoreCommonR.string.mod_home_arranged, "听歌报告")).assertIsDisplayed()
        rule.onNodeWithText("首页各部分的顺序").performClick()
        assertEquals(1, taps)
        rule.onNodeWithText("大一点的卡片").assertIsDisplayed()
    }

    @Test
    fun whoIsAskedAndWhoHasIt() {
        val one = homeTakeover(listOf(mod(), mod(home = null, id = "x.y")))
        assertEquals(1, one.asking.size)
        assertTrue(one.replaced)
        assertFalse("nothing to choose from", one.pickable)
        assertTrue(homeTakeover(listOf(mod(turn = -1L))).pickable)
        assertFalse(homeTakeover(listOf(mod(order))).replaced)
        assertTrue(homeTakeover(emptyList()).asking.isEmpty())
    }
}
