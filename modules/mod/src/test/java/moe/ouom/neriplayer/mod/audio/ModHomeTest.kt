package moe.ouom.neriplayer.mod.audio

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.store.ModStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModHomeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val home get() = harness.manager.home
    private val shown get() = home.sections.value[ID]?.map { it.title }

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(home: String) = harness.install(
        neri("let asked = 0\nneri.source({ name: 'Demo', search: async () => [], $home })", "permission source")
    )

    private val counting = "home: async () => [{ id: 'daily', title: 'Daily ' + ++asked, type: 'songs', items: [{ id: 1, title: 'S' }] }]"

    @Test
    fun whatWasShownLastIsThereBeforeTheScriptRuns() = runBlocking {
        install(counting)
        home.refresh(force = false)
        assertEquals(listOf("Daily 1"), shown)
        assertEquals(0, home.loading.value)

        harness.waitFor("the list of mods on disk") { ModStore(folder.root).loadAll().any(ModHome::hasHome) }
        val again = harness.create()
        assertTrue(again.home.sections.value.isEmpty())
        again.home.open()
        assertEquals("Daily 1", again.home.sections.value[ID]!!.single().title)
        assertEquals("S", again.home.sections.value[ID]!!.single().songs.single().name)
    }

    @Test
    fun aFreshAnswerIsNotAskedForAgainUnlessTheUserWants() = runBlocking {
        install(counting)
        home.refresh(force = false)
        home.refresh(force = false)
        assertEquals(listOf("Daily 1"), shown)
        home.refresh(force = true)
        assertEquals(listOf("Daily 2"), shown)
        harness.clock.addAndGet(31 * 60 * 1000L)
        home.refresh(force = false)
        assertEquals(listOf("Daily 3"), shown)
    }

    @Test
    fun aFailureKeepsWhatIsThereAndIsTriedAgain() = runBlocking {
        install("home: async () => { if (++asked === 2) throw new Error('down'); return [{ title: 'Try ' + asked, items: [{ id: 1, title: 'P' }] }] }")
        home.refresh(force = false)
        home.refresh(force = true)
        assertEquals(listOf("Try 1"), shown)
        home.refresh(force = true)
        assertEquals(listOf("Try 3"), shown)
    }

    @Test
    fun modsWithoutHomeOrTurnedOffAreLeftAlone() = runBlocking {
        val mod = install("explore: async () => []")
        assertTrue(!ModHome.hasHome(mod))
        home.open()
        home.refresh(force = true)
        assertTrue(home.sections.value.isEmpty())
        val with = install(counting)
        assertTrue(ModHome.hasHome(with) && !ModHome.hasHome(with.copy(enabled = false)) && !ModHome.hasHome(with.copy(grants = emptySet())))
    }

    @Test
    fun aBrokenCopyIsJustEmpty() = runBlocking {
        install(counting)
        folder.root.walk().first { it.isDirectory && it.name == ID }.resolve("home-sections.json").writeText("""{"answer":"junk"}""")
        home.open()
        assertEquals(emptyList<String>(), shown)
    }
}
