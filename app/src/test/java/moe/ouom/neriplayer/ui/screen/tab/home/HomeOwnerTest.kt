package moe.ouom.neriplayer.ui.screen.tab.home

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.mod.page.waitingFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class HomeOwnerTest {
    private val page = ModHomeSpec(page = ModPageTarget("front"))
    private val order = ModHomeSpec(order = listOf("radar"), hidden = listOf("continue"))
    private fun wants(home: ModHomeSpec?) = ModContributions(pages = listOf(ModPageSpec("front", "Front")), home = home)

    private fun mod(id: String = "a.b", home: ModHomeSpec? = page, grants: Set<String> = setOf("ui.home", "ui.page"), sha256: String = "1") = InstalledMod(
        ModManifest(id, ModKind.Neri, id, permissions = grants.toList()), sha256, enabled = true, grants = grants, contributions = wants(home), homeTurn = 1
    )

    @Test
    fun aPageReplacesHomeAndAnOrderOnlyArrangesIt() {
        assertNull(homeOwner(emptyList()))
        assertNull(homeOwner(listOf(mod(home = null))))
        val replaced = homeOwner(listOf(mod()))
        assertEquals("a.b", replaced?.page?.modId)
        assertEquals("front", replaced?.page?.target?.page)
        val arranged = homeOwner(listOf(mod(home = order)))
        assertEquals(order, arranged?.spec)
        assertNull(arranged?.page)
    }

    @Test
    fun aModThatStartsAgainKeepsHomeForAMoment() = runTest {
        val installed = MutableStateFlow(listOf(mod()))
        val seen = mutableListOf<String?>()
        backgroundScope.launch { homeOwners(installed, hold = 1.seconds).collect { seen += it?.manifest?.id } }
        runCurrent()
        assertEquals(listOf<String?>("a.b"), seen)

        installed.value = listOf(mod(sha256 = "2").copy(contributions = ModContributions()))
        advanceTimeBy(500)
        installed.value = listOf(mod(sha256 = "2"))
        advanceTimeBy(5_000)
        assertEquals("saving a mod while writing it does not flash the other Home", listOf<String?>("a.b"), seen)

        installed.value = listOf(mod(sha256 = "3").copy(contributions = ModContributions()))
        advanceTimeBy(1_100)
        assertEquals("a script that does not come back does not keep Home", listOf("a.b", null), seen)
    }

    @Test
    fun aModThatIsOffOrMayNotAnyMoreLosesHomeAtOnce() = runTest {
        val installed = MutableStateFlow(listOf(mod()))
        val seen = mutableListOf<String?>()
        backgroundScope.launch { homeOwners(installed, hold = 1.seconds).collect { seen += it?.manifest?.id } }
        runCurrent()
        for (gone in listOf(mod().copy(enabled = false), mod(grants = setOf("ui.page")), mod(home = null))) {
            assertFalse(isRestarting(listOf(gone), "a.b"))
            installed.value = listOf(gone)
            runCurrent()
            assertNull(seen.last())
            installed.value = listOf(mod())
            runCurrent()
            assertEquals("a.b", seen.last())
        }
        installed.value = emptyList()
        runCurrent()
        assertNull("uninstalled", seen.last())
        assertTrue(isRestarting(listOf(mod().copy(contributions = ModContributions())), "a.b"))
        assertFalse(isRestarting(listOf(mod("c.d").copy(contributions = ModContributions())), "a.b"))
    }

    @Test
    fun homeWaitsForTheListButNotForever() = runTest {
        val loaded = CompletableDeferred<Unit>()
        val manager = mock(ModManager::class.java)
        val installed = MutableStateFlow(emptyList<InstalledMod>())
        `when`(manager.mods).thenReturn(installed)
        `when`(manager.awaitLoaded()).then(waitingFor(loaded))
        val seen = mutableListOf<HomeTurn>()
        backgroundScope.launch { homeTurns(manager).collect { seen += it } }
        advanceTimeBy(500)
        assertTrue(seen.isEmpty())
        advanceTimeBy(500)
        assertEquals("the app's own Home does not wait longer", listOf(HomeTurn(known = true)), seen)
        installed.value = listOf(mod())
        loaded.complete(Unit)
        runCurrent()
        assertEquals("a.b", seen.last().owner?.manifest?.id)
    }

    @Test
    fun whatIsDrawnFollowsTheOwner() {
        assertEquals(HomeFace.Waiting, homeFace(HomeTurn(known = false)))
        assertEquals(HomeFace.App, homeFace(HomeTurn(known = true)))
        assertEquals(HomeFace.App, homeFace(HomeTurn(known = true, homeOwner(listOf(mod(home = order))))))
        val before = homeFace(HomeTurn(known = true, homeOwner(listOf(mod()))))
        val renamed = homeFace(HomeTurn(known = true, homeOwner(listOf(mod().let { it.copy(manifest = it.manifest.copy(name = "B")) }))))
        assertTrue(before is HomeFace.Page)
        assertEquals("the same page is not loaded again", before.key, renamed.key)
        assertEquals("three different faces", 3, setOf(before.key, HomeFace.App.key, HomeFace.Waiting.key).size)
    }

    @Test
    fun sectionsAreArrangedOnlyWhileAModAsksForIt() {
        val sections = listOf("continue", "radar", "trending")
        val asked = HomeArrangement(homeOwner(listOf(mod(home = order))), animated = true)
        assertEquals(sections, HomeArrangement.None.order(sections) { false })
        assertEquals(sections, HomeArrangement(owner = null, animated = true).order(sections))
        assertEquals(listOf("radar", "trending"), asked.order(sections))
        assertEquals("what has nothing to show does not count", listOf("continue"), asked.order(sections) { it == "continue" })
    }
}
