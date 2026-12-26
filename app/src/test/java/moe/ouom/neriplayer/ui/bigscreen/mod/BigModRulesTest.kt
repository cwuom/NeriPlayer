package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.ui.text.input.KeyboardType
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.mod.BundledMods
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModLoginField
import moe.ouom.neriplayer.mod.manifest.ModLoginSpec
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSetting
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.manifest.ModWebLogin
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.mod.account.ModLoginWay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BigModRulesTest {
    private fun mod(id: String, kind: ModKind = ModKind.Neri, bundled: Boolean = false, permissions: List<String> = emptyList()) =
        InstalledMod(ModManifest(id, kind, id, permissions = permissions), sha256 = "", bundled = bundled)

    private val host = mod(BundledMods.LX_HOST, bundled = true)
    private val mine = mod("a.b")
    private val script = mod("lx.one", ModKind.Lx)
    private val snow = mod("neri.snow", bundled = true, permissions = listOf(ModPermission.Effect.id))

    @Test
    fun `scripts are listed with their host and not among the other mods`() {
        val groups = BigModGroups(listOf(host, mine, script, snow), car = false)
        assertEquals(listOf(script), groups.scripts)
        assertEquals(host, groups.host)
        assertEquals(listOf(mine), groups.installed)
        assertEquals(listOf(snow), groups.bundled)
    }

    /** 自己装的照样列出来，不然在车上连卸载的地方都没有 */
    @Test
    fun `a car leaves out the bundled effects and nothing else`() {
        val effect = mod("c.d", permissions = listOf(ModPermission.Effect.id))
        val groups = BigModGroups(listOf(host, effect, snow), car = true)
        assertTrue(groups.bundled.isEmpty())
        assertEquals(listOf(effect), groups.installed)
        assertNull(BigModGroups(listOf(mine), car = true).host)
    }

    private fun slider(min: Double, max: Double, step: Double) = ModSetting("k", ModSettingType.Slider, "k", min = min, max = max, step = step)

    @Test
    fun `a slider takes at most forty presses and lands on the mod's own steps`() {
        assertEquals(1.0, bigModSliderStep(slider(0.0, 10.0, 1.0)), 0.0)
        assertEquals(5.0, bigModSliderStep(slider(0.0, 200.0, 1.0)), 0.0)
        assertEquals(0.025, bigModSliderStep(slider(0.0, 1.0, 0.0)), 1e-9)
        listOf(slider(-12.0, 12.0, 0.5), slider(0.0, 1.0, 0.01), slider(20.0, 20_000.0, 1.0)).forEach {
            val step = bigModSliderStep(it)
            assertTrue((it.max - it.min) / step <= 40.0001)
            val own = step / it.step
            assertTrue("$own", abs(own - own.roundToInt()) < 1e-6)
        }
    }

    @Test
    fun `scanning a code comes first because typing is slow`() {
        val fields = listOf(ModLoginField("name", "Name"))
        val all = ModLoginSpec(fields = fields, qr = true, web = ModWebLogin("https://example.com"))
        assertEquals(ModLoginWay.Code, bigModLoginWays(all).first())
        assertEquals(listOf(ModLoginWay.Form), bigModLoginWays(ModLoginSpec(fields = fields)))
    }

    @Test
    fun `a password stays hidden on the big screen`() {
        fun type(kind: String) = bigModLoginField(ModLoginField("k", "K", kind)).type
        assertEquals(KeyboardType.Password, type(ModLoginField.TYPE_PASSWORD))
        assertEquals(KeyboardType.Uri, type(ModLoginField.TYPE_SERVER))
        assertEquals(KeyboardType.Text, type(ModLoginField.TYPE_TEXT))
    }
}
