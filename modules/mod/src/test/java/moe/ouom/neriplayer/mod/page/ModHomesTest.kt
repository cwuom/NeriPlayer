package moe.ouom.neriplayer.mod.page

import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModHomesTest {
    private val takeover = ModHomeSpec(page = ModPageTarget("home"))

    private fun mod(id: String, home: ModHomeSpec? = takeover, turn: Long = 0L, vararg grants: ModPermission = arrayOf(ModPermission.Home, ModPermission.Page)) = InstalledMod(
        ModManifest("mod.$id", ModKind.Neri, id, permissions = grants.map(ModPermission::id)), "", enabled = true, homeTurn = turn,
        grants = grants.map(ModPermission::id).toSet(),
        contributions = ModContributions(pages = listOf(ModPageSpec("home", "Home")), home = home)
    )

    private fun owner(vararg mods: InstalledMod) = ModHomes.owner(mods.toList())?.manifest?.name
    private fun choose(mods: List<InstalledMod>, id: String?) = ModHomes.choose(mods, id, now = 50).let { turns ->
        mods.map { mod -> turns[mod.id]?.let { mod.copy(homeTurn = it) } ?: mod }
    }

    @Test
    fun theFirstOneAllowedHasHomeUntilItMayNotOrWantsNotAnyMore() {
        assertEquals("b", owner(mod("a", turn = 9), mod("b", turn = 3)))
        assertEquals("a", owner(mod("a", turn = 9), mod("b", turn = 3).copy(enabled = false)))
        assertEquals("a", owner(mod("a", turn = 9), mod("b", home = null, turn = 3)))
        assertEquals("a", owner(mod("a", turn = 9), mod("b", takeover, 3, ModPermission.Page)))
        assertNull("a page also needs the permission for pages", owner(mod("a", takeover, 1, ModPermission.Home)))
        assertNull("a page that is not there", owner(mod("a", ModHomeSpec(page = ModPageTarget("gone")), 1)))
        assertEquals("only putting it in order needs no page", "a", owner(mod("a", ModHomeSpec(order = listOf("x")), 1, ModPermission.Home)))
        assertEquals("not queued yet comes last", "b", owner(mod("a"), mod("b", turn = 3)))
    }

    @Test
    fun theUserDecidesAndTakingItBackStaysThatWay() {
        val mods = listOf(mod("a", turn = 9), mod("b", turn = 3))
        assertEquals("a", ModHomes.owner(choose(mods, "mod.a"))?.manifest?.name)
        val back = choose(mods, null)
        assertNull(ModHomes.owner(back))
        assertEquals("both can still be chosen", 2, ModHomes.asking(back).size)
        assertEquals("b", ModHomes.owner(choose(back, "mod.b"))?.manifest?.name)
        assertEquals("a mod declared again is not queued again", -1L, ModHomes.queued(back[0], 99).homeTurn)
        assertEquals(99L, ModHomes.queued(mod("c"), 99).homeTurn)
        assertEquals("nothing wanted, nothing queued", 0L, ModHomes.queued(mod("c", home = null), 99).homeTurn)
        assertEquals(0L, ModHomes.queued(mod("c", takeover, 0, ModPermission.Page), 99).homeTurn)
    }

    @Test
    fun sectionsAreArrangedAroundWhatTheUserHas() {
        val visible = listOf("continue", "trending", "radar", "recommended")
        fun arrange(order: List<String> = emptyList(), hidden: List<String> = emptyList()) = ModHomes.arrange(visible, ModHomeSpec(order = order, hidden = hidden))
        assertEquals(listOf("radar", "continue", "trending", "recommended"), arrange(order = listOf("radar", "radar", "nobody", "continue")))
        assertEquals(listOf("trending", "recommended"), arrange(hidden = listOf("radar", "continue", "nobody")))
        assertEquals(listOf("recommended", "continue"), arrange(listOf("recommended"), listOf("radar", "trending")))
        assertEquals("a section the user turned off does not come back", visible, arrange(order = listOf("continue", "bilibili")))
        assertEquals("hiding everything is not listened to, the order still is", listOf("radar", "continue", "trending", "recommended"), arrange(listOf("radar"), visible))
        assertTrue(ModHomes.hidesAll(visible, ModHomeSpec(hidden = visible + "x")))
        assertFalse(ModHomes.hidesAll(visible, ModHomeSpec(hidden = visible.drop(1))))
        assertFalse(ModHomes.hidesAll(emptyList(), ModHomeSpec()))
        assertEquals("without a mod everything is as the user left it", visible, arrange())
    }
}
