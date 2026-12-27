package moe.ouom.neriplayer.data.model.settings.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModHomeSectionsTest {
    private val defaults = HomeMajorSectionIds.DEFAULT_ORDER
    private val daily = modHomeKey("test.a", "daily, new: 1")
    private val charts = modHomeKey("test.b", "charts")

    @Test
    fun `any section id survives being stored between commas`() {
        assertFalse("," in daily)
        assertEquals("test.a", modOfHomeKey(daily))
        assertTrue(isModHomeKey(daily))
        assertEquals(listOf(daily) + defaults, parseHomeOrderWithMods(daily, defaults))
    }

    @Test
    fun `sections that were never moved go behind continue listening`() {
        val shown = homeOrderWithMods(defaults, listOf(daily, charts))
        assertEquals(listOf("continue", daily, charts), shown.take(3))
        assertEquals(defaults, shown.filterNot(::isModHomeKey))
        assertEquals(listOf(daily, "radar"), homeOrderWithMods(listOf("radar"), listOf(daily)))
    }

    @Test
    fun `an order saved before mods could add sections is kept as it was`() {
        val saved = "bilibili,radar,continue"
        assertEquals(parseHomeSectionOrder(saved, defaults), parseHomeOrderWithMods(saved, defaults))
        assertEquals(defaults, parseHomeOrderWithMods(null, defaults))
        assertEquals(
            "a section added later does not push a mod section around",
            listOf(daily, "continue", "radar", "trending", "podcast", "recommended", charts, "bilibili"),
            parseHomeOrderWithMods("$daily,radar,trending,recommended,$charts,bilibili", defaults)
        )
        assertEquals(defaults, homeOrderWithMods(parseHomeOrderWithMods("$daily,gone", defaults), emptyList()))
    }

    @Test
    fun `a mod that is off keeps its place and an uninstalled one does not`() {
        val saved = listOf(daily, "continue", charts, "radar", "trending", "recommended", "bilibili")
        val visible = homeOrderWithMods(saved, listOf(charts))
        assertFalse(daily in visible)

        val moved = homeOrderAfterReorder(saved, listOf("radar", charts, "continue", "trending", "recommended", "bilibili")) { true }
        assertEquals(listOf(daily, "radar", charts, "continue", "trending", "recommended", "bilibili"), moved)
        assertFalse(daily in homeOrderAfterReorder(saved, visible) { false })
    }

    @Test
    fun `places kept for sections that are gone are limited`() {
        val gone = List(500) { modHomeKey("test.a", "$it") }
        assertEquals(200 + defaults.size, homeOrderAfterReorder(gone + defaults, defaults) { true }.size)
    }

    @Test
    fun `hiding and showing touches only one section`() {
        val one = hiddenModHomeAfter(null, daily, visible = false)
        val both = hiddenModHomeAfter(one, charts, visible = false)
        assertEquals(setOf(daily, charts), parseHiddenModHome(both))
        assertEquals(setOf(charts), parseHiddenModHome(hiddenModHomeAfter(both, daily, visible = true)))
        assertEquals("built-in ids are kept elsewhere", emptySet<String>(), parseHiddenModHome("radar"))
    }
}
