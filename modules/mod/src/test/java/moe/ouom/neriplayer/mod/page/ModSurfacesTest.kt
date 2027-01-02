package moe.ouom.neriplayer.mod.page

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import moe.ouom.neriplayer.mod.broker.ModSnackbarTone
import moe.ouom.neriplayer.mod.hook.ModSignal
import moe.ouom.neriplayer.mod.hook.report
import moe.ouom.neriplayer.mod.manifest.ModHomeSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.runtime.ModCallException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 提示条、首页、别处页面里的一块和带内容块的弹窗，用真正的脚本引擎 */
class ModSurfacesTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() = HostEngine.require()

    private fun run(script: String, vararg tags: String, test: suspend CoroutineScope.(ModTestHarness) -> Unit) = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            harness.install(neri(script.trimIndent(), *tags))
            test(harness)
        }
    }

    private val ModTestHarness.mod get() = checkNotNull(manager.find(ID))
    private suspend fun ModTestHarness.click(item: String) = manager.runMenuItem(ID, item, services.song)

    @Test
    fun aSnackbarSaysHowItEndedAndItsButtonDoesWhatItSays() = run(
        """
        const show = (id, definition) => neri.menu({ id, title: id, onClick: async () => console.log(id, await neri.ui.snackbar(definition)) })
        show('plain', 'Saved')
        show('undo', { text: 'Removed', icon: 'Star', tone: 'success', duration: 'long', action: { title: 'Undo', onClick: () => console.log('undone') } })
        show('page', { text: 'Done', duration: 99999, action: { title: 'Look', page: 'more', params: { a: 1 } } })
        show('broken', { text: 'x', action: { title: 'Go', onClick: () => { throw new Error('nope') } } })
        show('wrong', { text: 'x', tone: 'loud' })
        show('empty', { text: ' ' })
        neri.menu({ id: 'no-click', title: 'x', onClick: () => neri.ui.snackbar({ text: 'x', action: { title: 'Go' } }) })
        neri.ui.page({ id: 'more', title: 'More', load: () => [] })
        """, "permission ui.toast", "permission ui.menu", "permission ui.page"
    ) { harness ->
        harness.click("plain")
        assertTrue("plain timeout" in harness.log(ID))
        harness.services.snackbarEnd = { ModSnackbarEnd.Action }
        for (item in listOf("undo", "page", "broken")) harness.click(item)
        val (plain, undo, page) = harness.services.snackbars
        assertEquals("Saved" to 4_000L, plain.text to plain.millis)
        assertEquals("Undo" to ModSnackbarTone.Success, undo.action to undo.tone)
        assertEquals(8_000L, undo.millis)
        assertTrue("the name of an icon is drawn", checkNotNull(undo.icon).layers.single().path.length > 10)
        assertEquals("never longer than 15 seconds", 15_000L, page.millis)
        assertTrue("undone" in harness.log(ID))
        assertTrue(harness.services.calls.toString(), harness.services.calls.any { it == "page:$ID:more:{\"a\":1}" })
        assertTrue("the end is known even if the button failed", "broken action" in harness.log(ID) && "nope" in harness.log(ID))
        assertThrows(ModCallException::class.java) { runBlocking { harness.click("no-click") } }
        assertTrue("loud" in assertThrows(ModCallException::class.java) { runBlocking { harness.click("wrong") } }.message.orEmpty())
        assertTrue("text" in assertThrows(ModCallException::class.java) { runBlocking { harness.click("empty") } }.message.orEmpty())
        harness.manager.setGranted(ID, ModPermission.Toast, false)
        assertThrows(ModCallException::class.java) { runBlocking { harness.click("plain") } }
    }

    @Test
    fun snackbarsWaitInLineButNotForever() = run(
        """
        neri.menu({ id: 'many', title: 'x', onClick: async () => {
          const ends = await Promise.allSettled([1, 2, 3, 4, 5, 6].map((n) => neri.ui.snackbar('' + n)))
          console.log(ends.map((end) => end.value ?? end.reason.message).join('|'))
        } })
        neri.menu({ id: 'flood', title: 'x', onClick: async () => { for (let i = 0; i < 200; i++) await neri.ui.snackbar('x') } })
        """, "permission ui.toast", "permission ui.menu"
    ) { harness ->
        val gate = CompletableDeferred<Unit>()
        harness.services.snackbarEnd = { gate.await(); ModSnackbarEnd.Dismissed }
        val clicked = launch { harness.click("many") }
        harness.waitFor("four in line") { harness.services.snackbars.size == 4 }
        gate.complete(Unit)
        clicked.join()
        assertEquals(4, "dismissed".toRegex().findAll(harness.log(ID)).count())
        assertTrue("already waiting" in harness.log(ID))
        assertThrows(ModCallException::class.java) { runBlocking { harness.click("flood") } }
        assertTrue(harness.services.snackbars.size <= 124)
    }

    @Test
    fun homeIsGivenTakenAndGivenBack() = run(
        """
        neri.ui.page({ id: 'front', title: 'Front', load: (params, page) => ({ blocks: [
          { type: 'button', id: 'go', title: 'Go', onClick: () => page.update('says', { text: 'went' }) }, { type: 'text', id: 'says', text: 'hi ' + params.name },
        ] }) })
        neri.ui.home({ page: 'front', params: { name: 'you' } })
        neri.menu({ id: 'back', title: 'x', onClick: () => neri.ui.home(null) })
        neri.menu({ id: 'order', title: 'x', onClick: async () => {
          neri.ui.home({ order: ['radar'], hidden: ['continue'] })
          console.log(JSON.stringify(await neri.ui.homeSections()))
        } })
        neri.menu({ id: 'wrong', title: 'x', onClick: () => neri.ui.home({}) })
        """, "permission ui.home", "permission ui.page", "permission ui.menu"
    ) { harness ->
        val manager = harness.manager
        fun owner() = ModHomes.owner(manager.mods.value)?.id
        assertEquals(ID, owner())
        assertTrue(harness.mod.homeTurn > 0)
        assertEquals(ModHomeSpec(ModPageTarget("front", buildJsonObject { put("name", "you") })), harness.mod.contributions.home)

        val target = checkNotNull(harness.mod.contributions.home?.page)
        val view = manager.pages.openHome(ID, target)
        view.restore()
        assertFalse("there is nothing to restore the first time", view.state.value.ready)
        view.load()
        val saved = File(folder.root, "$ID/home.json")
        harness.waitFor("the frame on disk") { saved.exists() }
        view.close()

        val again = manager.pages.openHome(ID, target)
        again.restore()
        assertEquals("the page is there before the script ran", "hi you", (again.state.value.find("says") as TextBlock).text)
        val run = checkNotNull((again.state.value.find("go") as ButtonsBlock).items.single().action?.run)
        assertTrue("a number no script ever gives out", run < 0)
        again.press(run)
        assertTrue("the first tap only loads the page", checkNotNull((again.state.value.find("go") as ButtonsBlock).items.single().action?.run) > 0)
        again.press(checkNotNull((again.state.value.find("go") as ButtonsBlock).items.single().action?.run))
        assertEquals("went", (again.state.value.find("says") as TextBlock).text)
        again.close()
        val other = manager.pages.openHome(ID, target.copy(params = JsonObject(emptyMap())))
        other.restore()
        assertFalse("another page is not mistaken for this one", other.state.value.ready)
        other.close()

        manager.homeDesk.choose(null)
        assertNull(owner())
        manager.homeDesk.choose(ID)
        assertEquals(ID, owner())
        manager.setEnabled(ID, false)
        assertNull(owner())
        manager.setEnabled(ID, true)
        harness.waitFor("Home again") { owner() == ID }
        manager.setGranted(ID, ModPermission.Home, false)
        assertEquals(null to 0L, owner() to harness.mod.homeTurn)
        manager.setGranted(ID, ModPermission.Home, true)
        assertEquals(ID, owner())

        harness.click("order")
        harness.waitFor("the new wish") { harness.mod.contributions.home?.page == null }
        assertEquals(ModHomeSpec(order = listOf("radar"), hidden = listOf("continue")), harness.mod.contributions.home)
        assertTrue("""[{"id":"continue","title":"继续播放","visible":true},{"id":"radar","title":"私人雷达","visible":false}]""" in harness.log(ID))
        manager.homeDesk.checkHidden(ID, listOf("continue"), ModHomeSpec(hidden = listOf("continue")))
        assertTrue("hide every section" in harness.log(ID))
        assertThrows(ModCallException::class.java) { runBlocking { harness.click("wrong") } }
        harness.click("back")
        harness.waitFor("nothing wanted") { harness.mod.contributions.home == null }
        assertNull(owner())
    }

    @Test
    fun aHomeThatFailsSaysWhyInTheLog() = run(
        "neri.ui.page({ id: 'front', title: 'Front', load: () => { throw new Error('no luck') } })\nneri.ui.home('front')",
        "permission ui.home", "permission ui.page"
    ) { harness ->
        val view = harness.manager.pages.openHome(ID, ModPageTarget("front"))
        view.load()
        assertTrue(view.state.value.error != null && !view.state.value.ready)
        assertTrue("no luck" in harness.log(ID))
        view.close()
    }

    /** 有人报告卡片里的 page 只有 update，这里把每种叫法都走一遍 */
    @Test
    fun aCardHandsItsPageEveryWayToChange() = run(
        """
        let loads = 0
        neri.ui.page({ id: 'facts', title: 'Facts', hidden: true, load: (params, page) => {
          loads += 1
          console.log('has ' + ['show', 'refresh', 'update', 'open', 'back', 'interval', 'cleanup'].map((name) => typeof page[name]).join())
          if (loads === 1) {
            neri.on('app.visible', ({ visible }) => visible ? page.refresh() : page.show(['shown']))
            return []
          }
          return ['load ' + loads]
        } })
        neri.ui.card({ place: 'home', page: 'facts' })
        """, "permission ui.page", "permission ui.bar", "permission device.state"
    ) { harness ->
        val manager = harness.manager
        val card = ModBars.cards(manager.mods.value, "home").single()
        val view = manager.pages.open(ID, manager.pageFor(card.target, null)).also { it.load() }
        fun text() = (view.state.value.blocks.singleOrNull() as? TextBlock)?.text
        assertTrue("a card may start out empty", view.state.value.ready && view.state.value.blocks.isEmpty())
        assertTrue(harness.log(ID), "has " + List(7) { "function" }.joinToString(",") in harness.log(ID))
        manager.report(ModSignal.Visible(false))
        harness.waitFor("page.show in a card") { text() == "shown" }
        manager.report(ModSignal.Visible(true))
        harness.waitFor("page.refresh in a card") { text() == "load 2" }
        view.close()
    }

    @Test
    fun aHiddenPageStillOpensButIsNotListed() = run(
        """
        neri.ui.page({ id: 'main', title: 'Main', load: () => [] })
        neri.ui.page({ id: 'card', title: 'Card', hidden: true, load: () => ['inside'] })
        neri.ui.page({ id: 'odd', title: 'Odd', hidden: 'yes', load: () => [] })
        """, "permission ui.page"
    ) { harness ->
        assertEquals(listOf("main", "card", "odd"), ModBars.pages(harness.mod).map { it.id })
        assertEquals(listOf("main", "odd"), ModBars.listedPages(harness.mod).map { it.id })
        val view = harness.manager.pages.open(ID, ModPageTarget("card")).also { it.load() }
        assertEquals("inside", (view.state.value.blocks.single() as TextBlock).text)
        view.close()
    }

    @Test
    fun cardsMenusAndButtonsKnowWhatTheyAreOn() = run(
        """
        neri.ui.page({ id: 'facts', title: 'Facts', load: (params) => ['about ' + params.album?.title] })
        const gone = neri.ui.card({ id: 'x', place: 'player', page: 'facts' })
        neri.ui.card({ place: 'album', page: 'facts', title: 'Facts' })
        neri.ui.card({ place: 'somewhere', page: 'facts' })
        neri.ui.card({ place: 'album', page: 'missing' })
        gone()
        neri.menu({ id: 'any', title: 'Any', targets: ['song', 'songs', 'playlist'], onClick: (value, target) => console.log(target, Array.isArray(value) ? value.length : value.title) })
        neri.menu({ id: 'old', title: 'Old', onClick: (...given) => console.log('old', given.length, given[0].title) })
        neri.ui.button({ id: 'top', place: 'playlist.top', title: 'Top', onClick: (playlist) => console.log('pressed on', playlist.platform, playlist.title, playlist.coverUrl) })
        neri.ui.button({ id: 'home', place: 'home.top', title: 'Home', onClick: (on) => console.log('nothing:', on) })
        """, "permission ui.page", "permission ui.menu", "permission ui.bar"
    ) { harness ->
        val manager = harness.manager
        val card = ModBars.cards(manager.mods.value, "album").single()
        assertEquals("Facts" to "facts", card.title to card.target.page)
        assertTrue(ModBars.cards(manager.mods.value, "player").isEmpty())
        assertTrue("somewhere" in harness.log(ID))
        val missing = Regex("there is no page \"missing\"")
        assertEquals("told once, however often the script declares something", 1, missing.findAll(harness.log(ID)).count())
        val album = ModSubject.Collection(ModSubject.ALBUM, "netease", "3", "Blue", coverUrl = "file:///sdcard/a.jpg")
        val view = manager.pages.open(ID, manager.pageFor(card.target, album)).also { it.load() }
        assertEquals("about Blue", (view.state.value.blocks.single() as TextBlock).text)
        view.close()
        assertEquals(card.target, manager.pageFor(card.target, null))

        val song = harness.services.song
        manager.runMenuItem(ID, "any", song)
        manager.runMenuItem(ID, "any", ModSubject.Songs(listOf(song, song)))
        val playlist = ModSubject.Collection(ModSubject.PLAYLIST, "netease", "5", "Mine", coverUrl = "content://a", creator = "me", songCount = 2)
        manager.runMenuItem(ID, "any", playlist)
        manager.runMenuItem(ID, "old", song)
        manager.pressBar(ID, "top", playlist)
        manager.pressBar(ID, "home")
        for (line in listOf("song ${song.name}", "songs 2", "playlist Mine", "old 1 ${song.name}", "pressed on netease Mine undefined", "nothing: undefined")) {
            assertTrue("$line in ${harness.log(ID)}", line in harness.log(ID))
        }
        val (any, old) = harness.mod.contributions.menu
        assertTrue(any.appliesTo(playlist) && any.appliesTo(ModSubject.Song(song)) && !any.appliesTo(album))
        assertTrue(old.appliesTo(ModSubject.Song(song)) && !old.appliesTo(playlist))
        val only = any.copy(sources = listOf("bilibili"))
        assertFalse(only.appliesTo(playlist))

        val trials = ModTrials(manager)
        suspend fun attempt(key: String, given: JsonObject = JsonObject(emptyMap())) =
            trials.run(ID, checkNotNull(trials.find(harness.mod, key)), "", null, given).also { assertNull(it.error, it.error) }
        attempt("menu.any", JsonObject(mapOf("playlist" to JsonObject(mapOf("title" to JsonPrimitive("Written"))))))
        attempt("bar.top")
        assertTrue("playlist Written" in harness.log(ID) && "pressed on netease Sample" in harness.log(ID))
    }

    @Test
    fun aDialogCanHoldBlocksAndAnswersWithTheirValues() = run(
        """
        neri.menu({ id: 'ask', title: 'Ask', onClick: async () => {
          const answer = await neri.ui.dialog({ title: 'Setup', style: 'sheet', blocks: (page) => [
            { type: 'chips', id: 'kinds', multiple: true, options: ['a', 'b'], value: ['a'] },
            { type: 'view', items: [{ type: 'switch', id: 'loud', title: 'Loud' }] },
            { type: 'button', title: 'Skip', onClick: () => page.back('skipped') },
          ] })
          console.log('answer', JSON.stringify(answer))
        } })
        """, "permission ui.dialog", "permission ui.menu", "permission ui.page"
    ) { harness ->
        val manager = harness.manager
        harness.services.nobodyAnswers = false
        harness.services.answer = JsonPrimitive("ok")
        harness.click("ask")
        val dialog = harness.services.dialogs.single()
        val target = checkNotNull(dialog.page)
        assertTrue("not a page anyone else can open", harness.mod.contributions.pages.isEmpty())
        val late = manager.pages.open(ID, target)
        late.load()
        assertTrue("closed with the dialog", late.state.value.error != null)
        late.close()
        assertTrue("""answer "ok"""" in harness.log(ID))

        harness.services.dialogs.clear()
        harness.services.nobodyAnswers = true
        val clicked = launch { runCatching { harness.click("ask") } }
        harness.waitFor("the dialog") { harness.services.dialogs.isNotEmpty() }
        val view = manager.pages.open(ID, checkNotNull(harness.services.dialogs.single().page)).also { it.load() }
        view.edit("loud", JsonPrimitive(true))?.let { view.settle(it) }
        assertEquals("""{kinds=["a"], loud=true}""", view.state.value.values().toString())
        view.press(checkNotNull((view.state.value.blocks.last() as ButtonsBlock).items.single().action?.run))
        assertEquals(true to JsonPrimitive("skipped"), view.state.value.finished to view.state.value.answer)
        clicked.cancel()
        manager.setGranted(ID, ModPermission.Page, false)
        harness.services.nobodyAnswers = false
        val refused = assertThrows(ModCallException::class.java) { runBlocking { harness.click("ask") } }
        assertTrue(refused.message, "ui.page" in refused.message.orEmpty())
    }

    @Test
    fun aButtonInADialogCanAskAgain() = run(
        """
        const ask = (title, more) => neri.ui.dialog({ title, ...more })
        neri.menu({ id: 'ask', title: 'Ask', onClick: async () => {
          await ask('Setup', { blocks: (page) => [
            { type: 'button', id: 'sure', title: 'Sure', onClick: async () => console.log('inside', JSON.stringify(await ask('Sure?'))) },
            { type: 'button', id: 'twice', title: 'Twice', onClick: () => ask('Again', { blocks: [] }) },
          ] })
        } })
        """, "permission ui.dialog", "permission ui.menu", "permission ui.page"
    ) { harness ->
        harness.services.nobodyAnswers = true
        val clicked = launch { runCatching { harness.click("ask") } }
        harness.waitFor("the dialog") { harness.services.dialogs.isNotEmpty() }
        val view = harness.manager.pages.open(ID, checkNotNull(harness.services.dialogs.single().page)).also { it.load() }
        suspend fun press(id: String) = view.press(checkNotNull((view.state.value.find(id) as ButtonsBlock).items.single().action?.run))
        harness.services.nobodyAnswers = false
        harness.services.answer = JsonPrimitive("yes")
        press("sure")
        assertTrue(harness.log(ID), """inside "yes"""" in harness.log(ID))
        val twice = assertThrows(ModCallException::class.java) { runBlocking { press("twice") } }
        assertTrue(twice.message, "page.back()" in twice.message.orEmpty())
        view.close()
        clicked.cancel()
        clicked.join()
        harness.manager.setEnabled(ID, false)
        harness.manager.setEnabled(ID, true)
        harness.services.answer = null
        harness.click("ask")
        assertEquals("a dialog that went away with its mod blocks nothing", "Setup", harness.services.dialogs.last().title)
    }

    @Test
    fun aPageCanChangeWhatIsInsideAView() = run(
        """
        neri.ui.page({ id: 'p', title: 'P', load: (params, page) => [
          { type: 'view', id: 'box', items: [
            { type: 'text', id: 'inner', text: 'a' },
            { type: 'switch', id: 'on', title: 'On', onChange: (value) => page.update('box', { style: { alpha: 0.5 }, items: [{ type: 'text', id: 'inner', text: 'now ' + value }, { type: 'text', id: 'outside' }] }) },
          ] },
          { type: 'text', id: 'outside', text: 'z' },
        ] })
        """, "permission ui.page"
    ) { harness ->
        val view = harness.manager.pages.open(ID, ModPageTarget("p")).also { it.load() }
        view.edit("on", JsonPrimitive(true))?.let { view.settle(it) }
        val box = view.state.value.find("box") as ViewBlock
        assertEquals(0.5f, box.style.alpha)
        assertEquals("now true", (view.state.value.find("inner") as TextBlock).text)
        assertEquals("z", (view.state.value.find("outside") as TextBlock).text)
        assertNotEquals("a name used elsewhere on the page is not taken twice", "outside", box.inside.last().key)
        val seen = PageOutline.describe(view.state.value).toString()
        assertTrue(seen, "now true" in seen)
        view.close()
    }
}
