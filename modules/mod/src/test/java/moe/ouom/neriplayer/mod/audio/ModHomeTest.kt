package moe.ouom.neriplayer.mod.audio

import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModManager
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
    private val shown get() = titles(harness.manager)

    private fun titles(manager: ModManager) = manager.home.sections.value[ID]?.of(manager.find(ID)!!)?.map { it.title }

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
        assertEquals(listOf("Daily 1"), titles(again))
        assertEquals("S", again.home.sections.value[ID]!!.of(again.find(ID)!!).single().songs.single().name)
    }

    /** 首页只剩模组放的内容时，标签和首页自己会同时来要 */
    @Test
    fun askingTwiceAtOnceIsOneRequest() = runBlocking {
        install("home: async () => { asked++; await new Promise((next) => setTimeout(next, 200)); return [{ title: 'Daily ' + asked, items: [{ id: 1, title: 'S' }] }] }")
        listOf(false, false, true).map { force -> launch { home.refresh(force) } }.joinAll()
        assertEquals(listOf("Daily 1"), shown)
        home.refresh(force = true)
        assertEquals("asked for later is asked again", listOf("Daily 2"), shown)
    }

    /** 换了账号以后没取到新的，也不能还是上一个账号的推荐。只是续期的话留着 */
    @Test
    fun anotherAccountNeverSeesTheOldSections() = runBlocking {
        harness.install(
            neri(
                """
                let visits = 0
                neri.source({ name: 'Demo', search: async () => [], login: { submit: async () => ({ name: 'a', session: ++visits }), logout: async () => {} },
                  home: async () => { if (visits === 2) throw new Error('down'); return [{ title: 'For ' + visits, items: [{ id: 1, title: 'P' }] }] } })
                """.trimIndent(), "permission source", "permission account"
            )
        )
        harness.manager.accounts.login(ID, emptyMap(), emptyList())
        home.refresh(force = false)
        assertEquals(listOf("For 1"), shown)
        val before = harness.manager.find(ID)!!
        assertEquals("renewed", 1, home.sections.value[ID]!!.of(before.copy(accountAt = 9L, accountName = "b")).size)
        harness.manager.accounts.login(ID, emptyMap(), emptyList())
        assertEquals(emptyList<String>(), shown)
        home.refresh(force = false)
        assertEquals("the new list could not be fetched", emptyList<String>(), shown)
        harness.waitFor("the list of mods on disk") { ModStore(folder.root).loadAll().any { it.signedInAt == harness.manager.find(ID)!!.signedInAt } }
        val again = harness.create()
        again.home.open()
        assertEquals("nor does it come back from the disk", emptyList<String>(), titles(again))
        harness.manager.accounts.login(ID, emptyMap(), emptyList())
        home.refresh(force = false)
        assertEquals(listOf("For 3"), shown)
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
        folder.root.walk().first { it.isDirectory && it.name == ID }.resolve("home-sections.json").writeText("""{"answer":"junk","signIn":null}""")
        home.open()
        assertEquals(emptyList<String>(), shown)
    }

    /** 早先存的没有写是哪个账号的，退出登录以后不能再拿出来 */
    @Test
    fun aCopyThatNamesNobodyIsNotShown() = runBlocking {
        install(counting)
        home.refresh(force = false)
        harness.waitFor("the list of mods on disk") { ModStore(folder.root).loadAll().any(ModHome::hasHome) }
        val copy = folder.root.walk().first { it.isDirectory && it.name == ID }.resolve("home-sections.json")
        val nameless = copy.readText().replace(Regex(""","signIn":\w+"""), "")
        assertTrue(nameless, "signIn" !in nameless && "Daily 1" in nameless)
        copy.writeText(nameless)
        val again = harness.create()
        again.home.open()
        assertEquals(emptyList<String>(), titles(again))
    }
}
