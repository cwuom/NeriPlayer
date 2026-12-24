package moe.ouom.neriplayer.mod.page

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 页面从脚本到应用的整条路，用真正的脚本引擎 */
class ModPagesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() = HostEngine.require()

    private fun run(script: String, vararg tags: String, test: suspend CoroutineScope.(ModTestHarness) -> Unit) = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            harness.install(neri(script.trimIndent(), "permission ui.page", *tags))
            test(harness)
        }
    }

    private suspend fun ModTestHarness.open(page: String, params: JsonObject = JsonObject(emptyMap())): ModPageView =
        manager.pages.open(ID, ModPageTarget(page, params)).also { it.load() }

    private inline fun <reified T : ModBlock> ModPageView.first(): T = state.value.blocks.filterIsInstance<T>().first()

    private suspend fun ModPageView.change(key: String, value: JsonPrimitive, submit: Boolean = false) = edit(key, value)?.let { settle(it, submit) }

    private suspend fun ModPageView.tap(name: String, value: JsonPrimitive? = null) =
        checkNotNull(PageOutline.find(state.value, name)) { "no $name in ${state.value}" }.let { touch ->
            if (touch.control) change(touch.id, value ?: touch.value as JsonPrimitive, submit = true)
            else press(checkNotNull(touch.action.run), value ?: touch.value)
        }

    @Test
    fun aPageShowsItsBlocksAndTapsReachTheScript() = run(
        """
        neri.ui.page({
          id: 'home', title: 'Mine', icon: 'M4 4H20V20H4Z',
          load: async (params, page) => ({
            title: 'Hello ' + params.name,
            actions: [{ title: 'Reload', onClick: () => page.refresh() }],
            blocks: [
              'plain words',
              false,
              [{ type: 'heading', text: 'List' }],
              { type: 'list', items: ['one', { title: 'two', detail: 'more', onClick: () => page.update('state', { text: 'two was tapped' }) }] },
              { type: 'text', id: 'state', text: 'waiting' },
              { type: 'switch', id: 'quiet', title: 'Quiet', value: true, onChange: (value) => page.update('state', { text: 'quiet ' + value }) },
            ],
          }),
        })
        """
    ) { harness ->
        val spec = checkNotNull(harness.manager.find(ID)).contributions.pages.single()
        assertEquals("Mine", spec.title)
        assertEquals("M4 4H20V20H4Z", spec.icon?.layers?.single()?.path)

        val view = harness.open("home", buildJsonObject { put("name", "Neri") })
        val state = view.state.value
        assertNull(harness.log(ID), state.error)
        assertEquals("Hello Neri", state.title)
        assertEquals(listOf("text", "heading", "list", "text", "switch"), state.blocks.map(ModBlock::type))
        assertEquals(listOf("one", "two"), view.first<ListBlock>().items.map(PageRow::title))
        assertNull("a row without a handler does nothing", view.first<ListBlock>().items[0].action)

        view.tap("two")
        harness.waitFor("the update") { state.blocks != view.state.value.blocks }
        assertEquals("two was tapped", (view.state.value.blocks[3] as TextBlock).text)
        view.tap("Quiet")
        assertEquals("the value goes to the script", "quiet false", (view.state.value.blocks[3] as TextBlock).text)
        assertEquals("the switch shows what the user chose", false, view.first<SwitchBlock>().isOn)
        assertTrue(view.state.value.running.isEmpty())
        view.close()
    }

    @Test
    fun controlsFollowTheUserUntilTheScriptSaysOtherwise() = run(
        """
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => [
          { type: 'switch', id: 'stubborn', title: 'S', value: false, onChange: () => page.refresh() },
          { type: 'switch', id: 'broken', title: 'B', value: false, onChange: () => { throw new Error('no way') } },
          { type: 'select', id: 'free', title: 'F', options: ['x', 'y'], onChange: () => { page.refresh() } },
          { type: 'input', id: 'words', value: page.state.words ?? '', onChange: (value) => { page.state.words = value; page.refresh() }, onSubmit: () => page.update('words', { value: '' }) },
          { type: 'text', id: 'said', text: 'said ' + page.state.words },
        ] })
        """
    ) { harness ->
        val view = harness.open("a")
        fun switch(id: String) = (view.state.value.blocks.first { it.key == id } as SwitchBlock).isOn
        val refused = async { view.change("stubborn", JsonPrimitive(true)) }
        harness.waitFor("the tap") { switch("stubborn") }
        refused.await()
        assertFalse("the script drew the old value again", switch("stubborn"))
        assertTrue("no way" in runCatching { view.change("broken", JsonPrimitive(true)) }.exceptionOrNull()?.message.orEmpty())
        assertFalse(switch("broken"))
        view.change("free", JsonPrimitive("y"))
        view.load()
        assertEquals("a control without a value keeps its own", JsonPrimitive("y"), view.first<SelectBlock>().value)
        for (text in listOf("a", "ab", "abc")) view.change("words", JsonPrimitive(text))
        harness.waitFor("the last text") { (view.state.value.blocks.last() as TextBlock).text == "said abc" }
        assertEquals("abc", view.first<InputBlock>().value)
        view.change("words", JsonPrimitive("abc"), submit = true)
        assertEquals("the script can empty it", "", view.first<InputBlock>().value)
        view.change("nothing", JsonPrimitive(1))
    }

    @Test
    fun handlersOfTheLastTwoVersionsWorkAndOlderOnesReload() = run(
        """
        let loads = 0
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => {
          loads += 1
          const mine = loads
          return [{ type: 'button', title: 'Tap', onClick: () => page.update('n', { text: 'tapped ' + mine }) }, { type: 'text', id: 'n', text: 'load ' + mine }]
        } })
        """
    ) { harness ->
        val view = harness.open("a")
        val first = checkNotNull(view.first<ButtonsBlock>().items.single().action?.run)
        view.load()
        assertEquals("load 2", view.first<TextBlock>().text)
        view.press(first)
        assertEquals("a tap that was on its way still counts", "tapped 1", view.first<TextBlock>().text)
        view.load()
        view.press(first)
        assertEquals("a handler that is gone loads the page again", "load 4", view.first<TextBlock>().text)
    }

    @Test
    fun aRestartedScriptLoadsThePageAgain() = run(
        """
        let taps = 0
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => [
          { type: 'button', title: 'Tap', onClick: () => { taps += 1; return page.update('n', { text: 'tap ' + taps }) } }, { type: 'text', id: 'n', text: 'fresh' },
        ] })
        """
    ) { harness ->
        val view = harness.open("a")
        view.tap("Tap")
        assertEquals("tap 1", view.first<TextBlock>().text)
        harness.manager.setEnabled(ID, false)
        view.load()
        assertTrue("the page of a mod that is off says so", view.state.value.error is IOException)
        assertEquals("what was there stays", "tap 1", view.first<TextBlock>().text)
        harness.manager.setEnabled(ID, true)
        view.tap("Tap")
        assertEquals("fresh", view.first<TextBlock>().text)
        assertNull(view.state.value.error)
        view.tap("Tap")
        assertEquals("tap 1", view.first<TextBlock>().text)
    }

    @Test
    fun aChangeReachesAScriptThatWasRestarted() = run(
        """
        let on = false
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => [
          { type: 'switch', id: 's', title: 'S', value: on, onChange: (value) => { on = value; return page.refresh() } }, 'on ' + on,
        ] })
        """
    ) { harness ->
        val view = harness.open("a")
        harness.manager.setEnabled(ID, false)
        harness.manager.setEnabled(ID, true)
        view.change("s", JsonPrimitive(true))
        assertEquals("on true", view.first<TextBlock>().text)
        assertTrue(view.first<SwitchBlock>().isOn)
    }

    @Test
    fun manyUpdatesAreMergedAndTheLastOneWins() = run(
        """
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => [
          { type: 'button', title: 'Go', onClick: async () => {
            for (let i = 1; i <= 500; i += 1) page.update('bar', { value: i / 500, title: 'step ' + i })
            await page.update('missing', { title: 'x' })
          } },
          { type: 'progress', id: 'bar', value: 0 },
        ] })
        """
    ) { harness ->
        val view = harness.open("a")
        val started = System.nanoTime()
        view.tap("Go")
        assertEquals("step 500", view.first<ProgressBlock>().title)
        assertEquals(1f, view.first<ProgressBlock>().value)
        assertTrue("500 updates do not take 500 turns", System.nanoTime() - started < 2_000_000_000L)
        assertTrue("there is no block with the id missing" in harness.log(ID))
    }

    @Test
    fun aSlowLoadCanShowSomethingFirstAndOnlyTheLastOneCounts() = run(
        """
        const waits = [80, 10]
        neri.ui.page({ id: 'a', title: 'A', load: async (params, page) => {
          page.show([{ type: 'progress' }])
          const wait = waits.shift() ?? 0
          await new Promise((resolve) => setTimeout(resolve, wait))
          return [{ type: 'text', text: 'after ' + wait }, { type: 'button', title: 'Twice', onClick: () => Promise.all([page.refresh(), page.refresh()]) }]
        } })
        """
    ) { harness ->
        val view = harness.manager.pages.open(ID, ModPageTarget("a"))
        val slow = async { view.load() }
        harness.waitFor("the first content") { view.state.value.blocks.any { it is ProgressBlock } }
        assertTrue(view.state.value.loading)
        view.load()
        slow.await()
        assertEquals("the later load is what stays", "after 10", view.first<TextBlock>().text)
        view.tap("Twice")
        harness.waitFor("the refresh") { view.first<TextBlock>().text == "after 0" }
    }

    @Test
    fun longListsAreReadPageByPage() = run(
        """
        let broken = true
        neri.ui.page({ id: 'a', title: 'A', load: () => [
          { type: 'list', id: 'long', items: [{ id: 'x', title: '1' }, { id: 'x', title: '2' }], more: async (page) => {
            if (page === 3 && broken) { broken = false; throw new Error('offline') }
            return { items: [{ id: 'x', title: 'page ' + page, onClick: () => console.log('tapped ' + page) }], hasMore: page < 3 }
          } },
        ] })
        """
    ) { harness ->
        val view = harness.open("a")
        view.more("long")
        assertEquals(listOf("1", "2", "page 2"), view.first<ListBlock>().items.map(PageRow::title))
        assertEquals("keys stay different", 3, view.first<ListBlock>().items.map(PageRow::key).toSet().size)
        view.more("long")
        assertTrue(checkNotNull(view.first<ListBlock>().paging).failed)
        assertTrue("offline" in harness.log(ID))
        view.more("long")
        assertNull(view.first<ListBlock>().paging)
        assertEquals("page 3", view.first<ListBlock>().items.last().title)
        view.tap("page 2")
        harness.waitFor("the tap") { "tapped 2" in harness.log(ID) }
        view.more("long")
        view.more("unknown")
    }

    @Test
    fun timersRunOnlyWhileThePageIsSeen() = run(
        """
        let ticks = 0
        neri.ui.page({ id: 'a', title: 'A', refreshOnShow: true, load: (params, page) => {
          page.interval(1, () => { ticks += 1; page.state.last = ticks; return page.update('n', { text: 'tick ' + ticks }) })
          page.cleanup(() => console.log('cleaned'))
          return [{ type: 'text', id: 'n', text: 'start' }]
        } })
        """
    ) { harness ->
        val view = harness.open("a")
        harness.waitFor("a tick") { view.first<TextBlock>().text.startsWith("tick") }
        view.setShown(false)
        harness.waitFor("quiet") { val seen = view.first<TextBlock>().text; Thread.sleep(300); seen == view.first<TextBlock>().text }
        view.setShown(true)
        harness.waitFor("a fresh page") { "cleaned" in harness.log(ID) }
        harness.waitFor("another tick") { view.first<TextBlock>().text.startsWith("tick") }
        view.close()
        harness.waitFor("the last cleanup") { harness.log(ID).split("cleaned").size == 3 }
    }

    /** 看不见的时候内容过期了，回来重新载入，新登记的定时也要动起来 */
    @Test
    fun timersGoOnAfterThePageWasRenewedWhileHidden() = run(
        """
        let loads = 0
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => {
          let ticks = 0
          const load = ++loads
          page.interval(1, () => page.update('n', { text: `load ${"$"}{load} tick ${"$"}{++ticks}` }))
          return [{ type: 'text', id: 'n', text: 'start' }]
        } })
        """
    ) { harness ->
        val view = harness.open("a")
        view.setShown(false)
        view.renew()
        view.setShown(true)
        harness.waitFor("the timers of the second load") { view.first<TextBlock>().text.startsWith("load 2 tick") }
    }

    /** 慢的一次还没载入完就换成了新的一次，它后来登记的定时、收尾和改动都不能混进新的页面 */
    @Test
    fun aLoadThatWasReplacedLeavesNothingBehind() = run(
        """
        let loads = 0
        neri.ui.page({ id: 'a', title: 'A', load: async (params, page) => {
          const mine = ++loads
          console.log('started ' + mine)
          if (mine === 2) await new Promise((done) => setTimeout(done, 300))
          page.interval(1, () => console.log('tick ' + mine))
          page.cleanup(() => console.log('clean ' + mine))
          if (mine === 2) {
            await page.update('n', { text: 'too late' })
            await page.show(['too late'])
          }
          console.log('done ' + mine)
          return [
            { type: 'text', id: 'n', text: 'page ' + mine },
            { type: 'button', title: 'Again', onClick: async () => { await page.refresh(); await page.update('n', { text: 'changed' }) } },
          ]
        } })
        """
    ) { harness ->
        fun count(line: String) = harness.log(ID).split(line).size - 1
        val view = harness.open("a")
        val slow = async { view.load() }
        harness.waitFor("the slow load") { count("started 2") == 1 }
        view.load()
        slow.await()
        harness.waitFor("the end of the slow load") { count("done 2") == 1 }
        assertEquals("its cleanup has nobody else to run it", 1, count("clean 2"))
        val before = count("tick 3")
        harness.waitFor("the timer of the page") { count("tick 3") >= before + 2 }
        assertEquals("a replaced load has no timer", 0, count("tick 2"))
        assertEquals("page 3", view.first<TextBlock>().text)
        view.tap("Again")
        harness.waitFor("a change after loading again") { view.first<TextBlock>().text == "changed" }
        view.close()
        harness.waitFor("the last cleanup") { count("clean 4") == 1 }
        assertEquals(listOf(1, 1, 1), listOf(count("clean 1"), count("clean 2"), count("clean 3")))
    }

    /** 用户走得比 load 快时，它后来登记的也要收拾 */
    @Test
    fun cleaningUpStillHappensWhenTheUserLeftEarly() = run(
        """
        neri.ui.page({ id: 'a', title: 'A', load: async (params, page) => {
          console.log('started')
          await new Promise((done) => setTimeout(done, 300))
          page.cleanup(() => { throw new Error('broken') })
          page.cleanup(() => console.log('cleaned'))
          return ['a']
        } })
        """
    ) { harness ->
        val view = harness.manager.pages.open(ID, ModPageTarget("a"))
        val loading = async { view.load() }
        harness.waitFor("the start") { "started" in harness.log(ID) }
        view.close()
        harness.waitFor("the cleanup") { "cleaned" in harness.log(ID) }
        assertTrue("one that fails does not stop the others", "broken" in harness.log(ID))
        loading.cancel()
    }

    /** 上一次留下的东西要在新的一次开始之前收拾好 */
    @Test
    fun cleaningUpHappensBeforeThePageLoadsAgain() = run(
        """
        let loads = 0
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => {
          const mine = ++loads
          console.log('load ' + mine)
          page.state.active = mine
          page.cleanup(() => { throw new Error('broken') })
          page.cleanup(() => console.log('clean ' + page.state.active))
          return ['page ' + mine]
        } })
        """
    ) { harness ->
        val view = harness.open("a")
        view.load()
        assertEquals("page 2", view.first<TextBlock>().text)
        view.close()
        fun steps() = Regex("(load|clean) \\d").findAll(harness.log(ID)).map { it.value }.toList()
        harness.waitFor("the last cleanup") { steps().size == 4 }
        assertEquals(listOf("load 1", "clean 1", "load 2", "clean 2"), steps())
        assertTrue("one that fails does not stop the others", "broken" in harness.log(ID))
    }

    @Test
    fun songsAreRealAndPicturesStayWithinTheHosts() = run(
        """
        neri.ui.page({ id: 'a', title: 'A', load: async (params, page) => {
          const { items } = await neri.player.queue()
          return [
            { type: 'songs', items: [...items, { id: '9', title: 'Own' }, { source: 'nowhere', id: '1', title: 'Lost' }], onClick: (song) => console.log('song ' + song.title) },
            { type: 'image', url: 'https://img.example.com/a.jpg' },
            { type: 'image', url: 'https://elsewhere.example.org/a.jpg' },
            { type: 'playlists', items: [{ id: 'p1', title: 'Mix', songCount: 3, secret: 'x' }] },
            { type: 'hologram' },
          ]
        } })
        """,
        "permission player.read", "permission network img.example.com"
    ) { harness ->
        val view = harness.open("a")
        val songs = view.first<SongsBlock>()
        assertEquals(listOf("晴天", "我的录音", "Own"), songs.items.map { it.name })
        assertEquals("a local song is the one in the app", harness.services.localSong, songs.items[1])
        val images = view.state.value.blocks.filterIsInstance<ImageBlock>()
        assertTrue(checkNotNull(images[0].url).startsWith("https://img.example.com/a.jpg"))
        assertNull(images[1].url)
        val cover = view.first<CoversBlock>().items.single()
        assertEquals(3, cover.count)
        assertEquals(setOf("id", "title", "songCount"), cover.action?.open?.playlist?.keys)
        assertEquals("an unknown block is left out", 5 - 1, view.state.value.blocks.size)
        for (problem in listOf("1 songs were not recognized", "elsewhere.example.org", "no block type 'hologram'")) assertTrue(problem, problem in harness.log(ID))
        view.tap("我的录音")
        harness.waitFor("the song") { "song 我的录音" in harness.log(ID) }
    }

    @Test
    fun albumsAndArtistsOpenTheirOwnPages() = run(
        """
        neri.ui.page({ id: 'a', title: 'A', load: () => [
          { type: 'button', title: 'Album', open: { album: { id: '1', title: 'T', secret: 'x' } } },
          { type: 'button', title: 'Artist', onClick: () => neri.ui.openPage({ artist: { id: '2', name: 'N' } }) },
          { type: 'button', title: 'Nothing', open: { params: {} } },
        ] })
        """
    ) { harness ->
        val view = harness.open("a")
        val buttons = view.state.value.blocks.filterIsInstance<ButtonsBlock>().flatMap { it.items }
        assertEquals(setOf("id", "title"), buttons[0].action?.open?.album?.keys)
        assertNull(buttons[2].action?.open)
        view.tap("Artist")
        assertEquals(listOf("""page:$ID::{"id":"2","name":"N"}"""), harness.services.calls)
        assertEquals("""{"album":{"id":"1","title":"T"}}""", PageOutline.describe(checkNotNull(buttons[0].action?.open)).toString())
    }

    @Test
    fun otherPagesOpenOnlyAfterATap() = run(
        """
        neri.ui.page({ id: 'a', title: 'A', load: async (params, page) => {
          const early = await page.open('b').catch((error) => error.message)
          return [
            { type: 'text', text: early },
            { type: 'button', title: 'Open', onClick: () => page.open('b', { id: 7 }) },
            { type: 'button', title: 'Lost', onClick: () => page.open('c') },
            { type: 'list', items: [{ title: 'Direct', open: { page: 'b', params: { id: 8 } } }] },
            { type: 'button', title: 'Back', onClick: () => page.back() },
          ]
        } })
        neri.ui.page({ id: 'b', title: 'B', load: ({ id }) => 'x' })
        """
    ) { harness ->
        val view = harness.open("a")
        assertTrue(view.first<TextBlock>().text, "right after the user tapped" in view.first<TextBlock>().text)
        view.tap("Open")
        assertEquals(listOf("""page:$ID:b:{"id":7}"""), harness.services.calls)
        val failed = runCatching { view.tap("Lost") }.exceptionOrNull()
        assertTrue("$failed", "there is no page c" in failed?.message.orEmpty())
        assertEquals(ModPageTarget("b", buildJsonObject { put("id", 8) }), view.first<ListBlock>().items.single().action?.open)
        assertFalse(view.state.value.finished)
        view.tap("Back")
        assertTrue(view.state.value.finished)
        val wrong = harness.open("b")
        assertTrue("a page has to return blocks", "array of blocks" in wrong.state.value.error?.message.orEmpty())
        val unknown = harness.open("nothing")
        assertTrue("there is no page nothing" in unknown.state.value.error?.message.orEmpty())
    }

    /** 自己画音源的那个标签，和应用的歌单对齐 */
    @Test
    fun aPageCanStandInForTheTabOfItsOwnSource() = run(
        """
        neri.source({ name: 'S', search: () => [], playlists: () => [] })
        neri.ui.page({ id: 'a', title: 'Page A', inset: 32, load: () => [] })
        neri.ui.page({ id: 'b', title: 'Page B', load: () => [] })
        for (const inset of ['wide', 500, 7]) {
          try { neri.ui.page({ id: 'c', title: 'Page C', inset, load: () => [] }) } catch (error) { console.log(error.message) }
        }
        neri.ui.tab({ place: 'library', page: 'nowhere', source: true })
        neri.ui.tab({ place: 'library', page: 'a', source: true })
        neri.ui.tab({ place: 'library', page: 'b', title: 'Second', source: true })
        neri.ui.tab({ place: 'explore', page: 'b' })
        """,
        "permission ui.bar", "permission source"
    ) { harness ->
        fun mods() = harness.manager.mods.value
        fun placed() = (ModBars.tabs(mods(), ModBars.LIBRARY_TAB) + ModBars.tabs(mods(), ModBars.EXPLORE_TAB)).map { it.title to it.forSource }
        assertEquals(listOf(32f, null), mods().single().contributions.pages.map { it.inset })
        assertEquals(3, harness.log(ID).lines().count { "the inset of a page is between 8 and 64" in it })
        assertEquals("one page stands in, the other keeps its own tab", listOf("Page A" to true, "Second" to false, "Page B" to false), placed())
        harness.manager.setGranted(ID, ModPermission.Source, false)
        assertEquals("without the source it is a tab like any other", listOf("Page A" to false, "Second" to false, "Page B" to false), placed())
    }

    @Test
    fun aPageCanBeInBothPlacesWithoutNamingItsTabs() = run(
        """
        neri.ui.page({ id: 'a', title: 'Page A', load: () => [] })
        neri.ui.tab({ place: 'library', page: 'a' })
        const remove = neri.ui.tab({ place: 'explore', page: 'a', title: 'There' })
        neri.ui.tab({ place: 'library', page: 'a', title: 'Here' })
        neri.menu({ id: 'less', title: 'Less', onClick: () => remove() })
        """,
        "permission ui.bar", "permission ui.menu"
    ) { harness ->
        fun placed() = listOf(ModBars.LIBRARY_TAB, ModBars.EXPLORE_TAB).map { place -> ModBars.tabs(harness.manager.mods.value, place).map(PlacedTab::title) }
        assertEquals(listOf(listOf("Here"), listOf("There")), placed())
        assertEquals("one id each, whatever came first", listOf("a"), harness.manager.mods.value.single().contributions.tabs.map { it.id }.distinct())
        harness.manager.runMenuItem(ID, "less", harness.services.song)
        assertEquals("only its own tab goes away", listOf(listOf("Here"), emptyList()), placed())
    }

    /** 分页的歌曲只有前面几页点得到，AI 工具说的要和屏幕上一样 */
    @Test
    fun theOutlineOnlyOffersWhatCanBeReached() {
        val songs = (1..30L).map { SongItem(it, "Song $it", "", "", 1, 1_000, null) }
        val pages = SongsBlock("l", songs, action = ModPageAction(run = 1), paging = ModPaging(1), paged = true)
        fun has(block: SongsBlock, name: String) = PageOutline.find(ModPageState("t", listOf(block), ready = true), name) != null
        assertEquals(listOf(true, false, true), listOf(has(pages, "Song 28"), has(pages, "Song 29"), has(pages.copy(paged = false), "Song 29")))
        val told = PageOutline.describe(ModPageState("t", listOf(pages), ready = true)).toString()
        assertFalse(told, "more" in told)
    }

    @Test
    fun buttonsAndTabsAreKeptWithoutRunningTheScript() = run(
        """
        neri.ui.page({ id: 'a', title: 'Page A', load: () => [] })
        neri.ui.button({ id: 'one', place: 'home.top', title: 'One', page: 'a', params: { from: 'home' }, badge: 3 })
        neri.ui.button({ id: 'two', place: 'library.top', title: 'Two', badge: true, onClick: () => neri.ui.toast('two') })
        const remove = neri.ui.button({ id: 'three', place: 'moon', title: 'Three', page: 'a' })
        neri.ui.tab({ place: 'library', page: 'a' })
        neri.ui.tab({ place: 'library', page: 'unknown' })
        neri.menu({ id: 'less', title: 'Less', onClick: () => remove() })
        """,
        "permission ui.bar", "permission ui.menu", "permission ui.toast"
    ) { harness ->
        fun mods() = harness.manager.mods.value
        val home = ModBars.buttons(mods(), ModBars.HOME).single()
        assertEquals(ModPageTarget("a", buildJsonObject { put("from", "home") }), home.button.page)
        assertEquals("3", home.button.badge)
        assertEquals("a dot without a number", "", ModBars.buttons(mods(), ModBars.LIBRARY).single().button.badge)
        assertEquals(listOf("Page A"), ModBars.tabs(mods(), ModBars.LIBRARY_TAB).map(PlacedTab::title))
        assertTrue("there is no place 'moon'" in harness.log(ID))
        assertEquals(3, mods().single().contributions.buttons.size)
        harness.manager.runMenuItem(ID, "less", harness.services.song)
        harness.waitFor("one less") { mods().single().contributions.buttons.size == 2 }

        harness.manager.pressBar(ID, "two")
        assertEquals("toast:Test:two", harness.services.calls.single())
        harness.manager.setGranted(ID, ModPermission.Page, false)
        assertTrue("a button for a page needs the page", ModBars.buttons(mods(), ModBars.HOME).isEmpty())
        assertTrue(ModBars.tabs(mods(), ModBars.LIBRARY_TAB).isEmpty())
        assertEquals(1, ModBars.buttons(mods(), ModBars.LIBRARY).size)
        harness.manager.setGranted(ID, ModPermission.Bar, false)
        assertTrue(ModBars.buttons(mods(), ModBars.LIBRARY).isEmpty())
    }

    /** 同一页放在两个位置是两个标签。换上新的以后，旧的那个收回函数不能把新的也收走 */
    @Test
    fun aTabIsKnownByItsPlaceAndId() = run(
        """
        neri.ui.page({ id: 'a', title: 'Page A', load: () => [] })
        const removeOld = neri.ui.tab({ id: 'weekly', place: 'library', page: 'a', title: 'Old' })
        neri.ui.tab({ id: 'weekly', place: 'explore', page: 'a', title: 'Found' })
        neri.ui.tab({ place: 'explore', page: 'a', title: 'By page' })
        const removeNew = neri.ui.tab({ id: 'weekly', place: 'library', page: 'a', title: 'New' })
        neri.menu({ id: 'old', title: 'Old', onClick: () => { removeOld(); neri.ui.toast('done') } })
        neri.menu({ id: 'new', title: 'New', onClick: () => removeNew() })
        """,
        "permission ui.bar", "permission ui.menu", "permission ui.toast"
    ) { harness ->
        fun titles(place: String) = ModBars.tabs(harness.manager.mods.value, place).map(PlacedTab::title)
        assertEquals(listOf("New"), titles(ModBars.LIBRARY_TAB))
        assertEquals(listOf("Found", "By page"), titles(ModBars.EXPLORE_TAB))
        harness.manager.runMenuItem(ID, "old", harness.services.song)
        harness.waitFor("the old button to finish") { "toast:Test:done" in harness.services.calls }
        assertEquals(listOf("New"), titles(ModBars.LIBRARY_TAB))
        harness.manager.runMenuItem(ID, "new", harness.services.song)
        harness.waitFor("the tab to go") { titles(ModBars.LIBRARY_TAB).isEmpty() }
        assertEquals(listOf("Found", "By page"), titles(ModBars.EXPLORE_TAB))
    }

    @Test
    fun anOpenPageKeepsTheScriptAndAClosedOneLetsItGo() = run(
        "neri.ui.page({ id: 'a', title: 'A', load: () => ['hello'] })"
    ) { harness ->
        val view = harness.open("a")
        assertTrue(harness.manager.pages.isWatching(ID))
        view.setShown(false)
        assertFalse(harness.manager.pages.isWatching(ID))
        view.setShown(true)
        assertTrue(harness.manager.pages.isWatching(ID))
        view.close()
        assertFalse(harness.manager.pages.isWatching(ID))
    }

    @Test
    fun aTrialTellsWhatThePageLooksLike() = run(
        """
        neri.ui.page({ id: 'a', title: 'A', load: (params, page) => ({ title: params.q ?? 'none', blocks: [
          { type: 'stats', items: [{ title: 'Songs', value: 12 }] },
          { type: 'search', id: 'find', onSubmit: (text) => page.show({ title: 'found ' + text, blocks: [{ type: 'empty', title: 'Nothing' }] }) },
          { type: 'list', items: [{ title: 'Other', open: 'a' }, { title: 'Ask', onClick: () => page.open('a') }] },
        ] }) })
        neri.ui.button({ id: 'hi', place: 'home.top', title: 'Hi', onClick: () => console.log('hi there') })
        """,
        "permission ui.bar"
    ) { harness ->
        val trials = ModTrials(harness.manager)
        val mod = checkNotNull(harness.manager.find(ID))
        assertEquals(listOf("page.a", "bar.hi"), trials.of(mod).map { it.key })
        suspend fun look(given: String) =
            trials.run(ID, trials.of(mod).first(), "", null, kotlinx.serialization.json.Json.parseToJsonElement(given) as JsonObject, moe.ouom.neriplayer.mod.broker.ModTrigger.Trial)
        val seen = look("""{"params":{"q":"hey"}}""")
        assertNull(seen.error)
        for (part in listOf(""""title":"hey"""", "Songs · 12", """"id":"find"""", "Other")) assertTrue("$part in ${seen.value}", part in seen.value.toString())
        val found = look("""{"tap":"find","value":"abc"}""").value.toString()
        assertTrue(found, "found abc" in found && "Nothing" in found)
        assertEquals("""{"opens":{"page":"a","params":{}}}""", look("""{"tap":"Other"}""").value.toString())
        assertNull(look("""{"tap":"Ask"}""").error)
        assertTrue("an AI tool never moves the user to another page", harness.services.calls.isEmpty())
        assertTrue("would open a" in harness.log(ID))
        assertTrue("nothing to tap" in look("""{"tap":"zzz"}""").error.orEmpty())
        assertNull(trials.run(ID, trials.of(mod).last(), "", null).error)
        harness.waitFor("the button") { "hi there" in harness.log(ID) }
        assertFalse(harness.manager.pages.isWatching(ID))
    }
}
