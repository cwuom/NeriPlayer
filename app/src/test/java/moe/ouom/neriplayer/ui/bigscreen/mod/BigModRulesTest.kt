package moe.ouom.neriplayer.ui.bigscreen.mod

import androidx.compose.ui.text.input.KeyboardType
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonPrimitive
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
import moe.ouom.neriplayer.ui.screen.mod.sliderValue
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
    fun `every value the mod allows can be picked one press at a time`() {
        var clock = 0L
        val setting = slider(0.0, 200.0, 1.0)
        val pace = BigSliderPace(setting) { clock }
        repeat(30) {
            clock += 1_000
            assertEquals(1.0, pace.stride(1), 0.0)
        }
    }

    @Test
    fun `pressing on and on takes longer strides that stay on the mod's steps`() {
        listOf(slider(0.0, 200.0, 1.0), slider(-12.0, 12.0, 0.5), slider(20.0, 20_000.0, 1.0)).forEach { setting ->
            var clock = 0L
            val pace = BigSliderPace(setting) { clock }
            var value = setting.min
            var presses = 0
            while (value < setting.max) {
                clock += 100
                val stride = pace.stride(1)
                val own = stride / setting.step
                assertTrue("$own", abs(own - own.roundToInt()) < 1e-6)
                value += stride
                presses++
            }
            assertTrue("$presses presses", presses <= 30)
            clock += 100
            assertEquals("turning back starts small again", setting.step, pace.stride(-1), 0.0)
        }
    }

    @Test
    fun `a slider without steps moves in hundredths`() = assertEquals(0.01, BigSliderPace(slider(0.0, 1.0, 0.0)) { 0L }.stride(1), 1e-9)

    @Test
    fun `an old value that is no usable number falls back into the range`() {
        val setting = slider(1.0, 5.0, 1.0)
        assertEquals(1.0, setting.sliderValue(JsonPrimitive("NaN")), 0.0)
        assertEquals(1.0, setting.sliderValue(JsonPrimitive("Infinity")), 0.0)
        assertEquals(1.0, setting.sliderValue(JsonPrimitive("text")), 0.0)
        assertEquals(1.0, setting.sliderValue(null), 0.0)
        assertEquals(5.0, setting.sliderValue(JsonPrimitive(1e300)), 0.0)
        assertEquals(3.0, setting.sliderValue(JsonPrimitive(3)), 0.0)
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
