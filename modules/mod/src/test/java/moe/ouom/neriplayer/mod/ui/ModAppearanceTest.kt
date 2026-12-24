package moe.ouom.neriplayer.mod.ui

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import moe.ouom.neriplayer.mod.manifest.ModBackground
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModDateRange
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModScheduledLayer
import moe.ouom.neriplayer.mod.manifest.ModTheme
import moe.ouom.neriplayer.mod.manifest.ModUiContributions
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModAppearanceTest {
    private val everything = ModUiContributions(
        background = ModBackground(speed = 2f),
        effects = mapOf(
            "snow" to ModEffect("a"), "rain" to ModEffect("b"), "fog" to ModEffect("c"), "stars" to ModEffect("d"),
            "ripple" to ModEffect("e", ModEffect.SLOT_COVER), "future" to ModEffect("f", "some.later.slot")
        ),
        texts = mapOf("*" to mapOf("a" to "any", "b" to "any"), "zh" to mapOf("a" to "zh"), "zh-TW" to mapOf("a" to "tw"))
    )

    private fun mod(id: String, ui: ModUiContributions = everything, enabled: Boolean = true, granted: Boolean = true): InstalledMod {
        val permissions = listOf(ModPermission.Background, ModPermission.Effect, ModPermission.Text).map(ModPermission::id)
        return InstalledMod(
            ModManifest(id, ModKind.Neri, id, permissions = permissions), sha256 = "", enabled = enabled,
            grants = if (granted) permissions.toSet() else emptySet(), contributions = ModContributions(ui = ui)
        )
    }

    @Test
    fun nothingIsAppliedWithoutARunningModAndItsPermission() {
        assertSame(ModAppearance.None, ModAppearance.of(emptyList(), emptySet(), TODAY))
        assertSame(ModAppearance.None, ModAppearance.of(listOf(mod("a.a", enabled = false)), emptySet(), TODAY))
        assertEquals(ModAppearance.None, ModAppearance.of(listOf(mod("a.a", granted = false)), emptySet(), TODAY))
    }

    @Test
    fun firstModWinsAndLayersAreCapped() {
        val second = mod("b.b", everything.copy(background = ModBackground(speed = 9f), texts = mapOf("*" to mapOf("a" to "b", "c" to "b"))))
        val appearance = ModAppearance.of(listOf(mod("a.a"), second), emptySet(), TODAY)
        assertEquals("a.a", appearance.background?.modId)
        assertEquals(listOf("snow", "rain", "fog"), appearance.layers.map { it.id })
        assertEquals("ripple", appearance.cover?.id)
        assertEquals(mapOf("a" to "any", "b" to "any", "c" to "b"), appearance.texts("en"))
        assertEquals("zh", appearance.texts("zh-CN")["a"])
        assertEquals("tw", appearance.texts("zh-TW")["a"])
        assertTrue(ModAppearance.None.texts("zh").isEmpty())
    }

    @Test
    fun languagesWithoutTheirOwnTextUseTheOneForAllAndThenEnglish() {
        val texts = mapOf(
            "en" to mapOf("a" to "en", "b" to "en"), "*" to mapOf("b" to "any"), "ja" to mapOf("c" to "ja"),
            "zh-TW" to mapOf("a" to "tw"), "zh" to mapOf("a" to "zh", "c" to "zh")
        )
        val appearance = ModAppearance(texts = texts)
        assertEquals(mapOf("a" to "en", "b" to "any", "c" to "ja"), appearance.texts("ja-JP"))
        assertEquals(mapOf("a" to "en", "b" to "any"), appearance.texts("fr"))
        assertEquals(mapOf("a" to "en", "b" to "en"), appearance.texts("en-US"))
        assertEquals(mapOf("a" to "tw", "b" to "any", "c" to "zh"), appearance.texts("zh-Hant-HK"))
        assertEquals(mapOf("a" to "zh", "b" to "any", "c" to "zh"), appearance.texts("zh-CN"))
    }

    @Test
    fun theModThatWasTurnedOnLastIsInFront() {
        val older = mod("a.a").copy(activatedAt = 1)
        val newer = mod("b.b", everything.copy(background = ModBackground(speed = 9f))).copy(activatedAt = 2)
        assertEquals("b.b", ModAppearance.of(listOf(older, newer), emptySet(), TODAY).background?.modId)
    }

    @Test
    fun iconsAreMergedByPlaceAndNeedTheirPermission() {
        fun withIcons(id: String, turnedOn: Long, vararg slots: String): InstalledMod {
            val plain = mod(id, ModUiContributions(icons = slots.associateWith { ModIcon(emptyList()) })).copy(activatedAt = turnedOn)
            return plain.copy(
                manifest = plain.manifest.copy(permissions = listOf(ModPermission.Icon.id)), grants = setOf(ModPermission.Icon.id)
            )
        }
        val older = withIcons("a.a", 1, "nav.home", "home.title")
        val newer = withIcons("b.b", 2, "nav.home")
        val owners = ModAppearance.of(listOf(older, newer), emptySet(), TODAY).icons.mapValues { it.value.modId }
        assertEquals(mapOf("nav.home" to "b.b", "home.title" to "a.a"), owners)
        assertTrue(ModAppearance.of(listOf(older.copy(grants = emptySet())), emptySet(), TODAY).icons.isEmpty())
    }

    @Test
    fun theThemeOfTheModInFrontIsUsed() {
        fun withTheme(id: String, turnedOn: Long, theme: String?, holiday: String? = null): InstalledMod {
            val ui = ModUiContributions(
                theme = theme?.let(::ModTheme),
                schedule = listOfNotNull(holiday?.let { ModScheduledLayer(listOf(ModDateRange("03-20", "03-20")), theme = ModTheme(it)) })
            )
            return mod(id, ui).copy(activatedAt = turnedOn).let {
                it.copy(manifest = it.manifest.copy(permissions = listOf(ModPermission.Theme.id)), grants = setOf(ModPermission.Theme.id))
            }
        }
        fun color(vararg mods: InstalledMod) = ModAppearance.of(mods.toList(), emptySet(), TODAY).theme?.seedHex
        val older = withTheme("a.a", 1, "#112233")
        assertEquals("112233", color(older))
        assertEquals("AABBCC", color(older, withTheme("b.b", 2, "#aabbcc")))
        assertEquals("a broken color is skipped", "112233", color(older, withTheme("b.b", 2, "red")))
        assertEquals("today comes first", "445566", color(withTheme("a.a", 1, "#112233", holiday = "#445566")))
        assertNull(color(older.copy(grants = emptySet())))
    }

    @Test
    fun backdropsShareTheLimitWithOverlays() {
        val ui = ModUiContributions(effects = mapOf("moon" to ModEffect("m", ModEffect.SLOT_BACKDROP)) + everything.effects)
        assertEquals(
            listOf("moon", "snow", "rain"), ModAppearance.of(listOf(mod("a.a", ui)), emptySet(), TODAY).layers.map { it.id }
        )
    }

    @Test
    fun theCoverMotionNeedsThePermissionForEffects() {
        val cube = ModUiContributions(
            coverMotion = ModCoverMotion("cube"),
            schedule = listOf(ModScheduledLayer(listOf(ModDateRange("12-25")), coverMotion = ModCoverMotion("flip")))
        )
        val both = listOf(mod("a.a", ModUiContributions()), mod("b.b", cube), mod("c.c", ModUiContributions(coverMotion = ModCoverMotion("fade"))))
        assertEquals("cube", ModAppearance.of(both, emptySet(), TODAY).coverMotion?.style)
        assertEquals("flip", ModAppearance.of(both, emptySet(), "2026-12-25").coverMotion?.style)
        assertNull(ModAppearance.of(listOf(mod("b.b", cube, granted = false)), emptySet(), TODAY).coverMotion)
    }

    @Test
    fun scheduledLayersCoverTheUsualLookOnlyOnTheirDays() {
        val ui = everything.copy(
            schedule = listOf(
                ModScheduledLayer(
                    dates = listOf(ModDateRange("12-24", "12-26")), background = ModBackground(speed = 0.5f),
                    effects = mapOf("tree" to ModEffect("t")), texts = mapOf("*" to mapOf("a" to "merry"))
                )
            )
        )
        val festive = ModAppearance.of(listOf(mod("a.a", ui)), emptySet(), "2026-12-25")
        assertEquals(0.5f, festive.background?.background?.speed)
        assertEquals("tree", festive.layers.first().id)
        assertEquals(mapOf("a" to "merry", "b" to "any"), festive.texts("en"))
        assertEquals(
            ModAppearance.of(listOf(mod("a.a")), emptySet(), TODAY), ModAppearance.of(listOf(mod("a.a", ui)), emptySet(), "2026-12-27")
        )
    }

    @Test
    fun dateRangesMayRepeatEveryYearAndCrossNewYear() {
        val newYear = ModDateRange("12-31", "01-01")
        assertEquals(
            listOf(true, true, false, false),
            listOf("2026-12-31", "2027-01-01", "2027-01-02", "2026-12-30").map { it in newYear }
        )
        val lunar = ModDateRange("2027-02-05", "2027-02-13")
        assertEquals(listOf(true, false, false), listOf("2027-02-06", "2027-02-14", "2028-02-06").map { it in lunar })
        assertTrue("2027-06-01" in ModDateRange("06-01"))
    }

    @Test
    fun stoppedEffectStaysOffUntilItsShaderChanges() {
        val stopped = setOf(OwnedEffect("a.a", "snow", ModEffect("a")).key)
        assertEquals(listOf("rain", "fog", "stars"), ModAppearance.of(listOf(mod("a.a")), stopped, TODAY).layers.map { it.id })
        val fixed = mod("a.a", ModUiContributions(effects = mapOf("snow" to ModEffect("a2"))))
        assertEquals(listOf("snow"), ModAppearance.of(listOf(fixed), stopped, TODAY).layers.map { it.id })
    }

    @Test
    fun stoppedBackgroundShaderFallsBackToItsParameters() {
        val own = mod("a.a", ModUiContributions(background = ModBackground(shader = "s", speed = 2f)))
        val shader = checkNotNull(ModAppearance.of(listOf(own), emptySet(), TODAY).background?.shader)
        assertEquals(ModEffect.SLOT_BACKGROUND, shader.effect.slot)
        val stopped = checkNotNull(ModAppearance.of(listOf(own), setOf(shader.key), TODAY).background)
        assertNull(stopped.shader)
        assertEquals(2f, stopped.background.speed)
    }

    @Test
    fun uniformsAreMatchedAgainstTheShaderSource() {
        val uniforms = ShaderUniforms(
            """
            uniform float2 resolution; // uniform float hidden;
            uniform shader image;
            uniform half4 tint;
            uniform  float   speed ;
            /* uniform float gone; */ uniform vec3 color;
            """.trimIndent()
        )
        assertTrue(uniforms.declares("resolution"))
        assertEquals(setOf("image"), uniforms.inputs)
        assertFalse(uniforms.declares("hidden") || uniforms.declares("gone") || uniforms.declares("image"))
        val values = uniforms.values(buildJsonObject {
            put("speed", true)
            put("tint", "#80FF0000")
            put("color", "#0000FF")
            put("unknown", 1)
            putJsonArray("resolution") { add(1); add(2); add(3) }
        })
        assertEquals(setOf("speed", "tint", "color"), values.keys)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 128f / 255f), values.getValue("tint"), 1e-6f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f), values.getValue("color"), 1e-6f)
        assertTrue(uniforms.values(null).isEmpty())
        assertTrue(uniforms.values(buildJsonObject { put("speed", JsonPrimitive("fast")) }).isEmpty())
        assertNull(ModColors.parse("red"))
    }

    @Test
    fun replacedTextMustKeepItsPlaceholders() {
        assertTrue(TextOverrides.isUsable("共 %d 首", "%1\$d 首歌"))
        assertTrue(TextOverrides.isUsable("%1\$s by %2\$s", "%2\$s：%1\$s"))
        assertTrue(TextOverrides.isUsable("100%% done", "完成 100%%"))
        assertFalse(TextOverrides.isUsable("共 %d 首", "很多首"))
        assertFalse(TextOverrides.isUsable("共 %d 首", "共 %s 首"))
        assertFalse(TextOverrides.isUsable("plain", "now %s"))
        assertTrue(TextOverrides.isUsable("%1$.1f 倍", "速度 %1$.1f"))
        assertFalse("%d with a precision crashes", TextOverrides.isUsable("%d 首", "%.1d 首"))
        assertFalse(TextOverrides.isUsable("%1$.1f 倍", "%1\$f"))
        assertFalse("a lone percent sign crashes the formatter", TextOverrides.isUsable("共 %d 首", "%d 首，占 5%"))
        assertTrue(TextOverrides.isUsable("plain", "省下 50%"))
        assertFalse(TextOverrides.isUsable("plain", "x".repeat(TextOverrides.MAX_CHARS + 1)))
        assertTrue(TextOverrides.isProtected("mod_permission_network"))
    }

    private companion object {
        const val TODAY = "2026-03-20"
    }
}
