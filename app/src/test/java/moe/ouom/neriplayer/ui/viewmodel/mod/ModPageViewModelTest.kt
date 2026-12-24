package moe.ouom.neriplayer.ui.viewmodel.mod

import androidx.lifecycle.ViewModelStore
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTab
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.ModPageView
import moe.ouom.neriplayer.mod.page.PageEdit
import moe.ouom.neriplayer.ui.screen.mod.page.FakeModPages
import moe.ouom.neriplayer.ui.screen.mod.page.waitingFor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

@OptIn(ExperimentalCoroutinesApi::class)
class ModPageViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val fake = FakeModPages()
    private val view = fake.view

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun run(test: suspend TestScope.(ModPageViewModel) -> Unit) = runTest(dispatcher) {
        val page = ModPageViewModel(fake.link, fake.mods)
        runCurrent()
        test(page)
    }

    /** 用户改了一下以后要交给脚本的那一份 */
    private fun edit(key: String, text: String): PageEdit = mock(PageEdit::class.java).also { `when`(view.edit(key, JsonPrimitive(text))).thenReturn(it) }

    @Test
    fun aPageLoadsAgainWhenTheModChanges() = run { page ->
        verify(view).renew()
        assertEquals("听歌报告", page.owner)
        fake.installed.value = listOf(fake.mod().copy(accountAt = 5L))
        runCurrent()
        verify(view).renew()
        fake.installed.value = listOf(fake.mod(sha256 = "2"))
        runCurrent()
        verify(view, times(2)).renew()
        assertTrue(page.available)
    }

    /** 在应用里改了歌单，只有代替音源的那一页要重新载入。看不见的时候也要记下，回来才不是旧的 */
    @Test
    fun aPageOfTheSourceFollowsThePlaylists() = run {
        fun edit(id: String) = fake.edited.tryEmit(id).also { dispatcher.scheduler.runCurrent() }
        edit("a.b")
        verify(view).renew()
        val mod = fake.mod()
        val tab = ModPageTab("report", "explore", fake.link.target, source = true)
        val pages = mod.contributions.pages + ModPageSpec("first", "占着标签的")
        val source = mod.copy(grants = mod.grants + "source", manifest = mod.manifest.copy(permissions = mod.manifest.permissions + "source"))
        fun place(vararg tabs: ModPageTab) {
            fake.installed.value = listOf(source.copy(contributions = ModContributions(pages = pages, tabs = tabs.toList(), source = ModSourceSpec("Demo"))))
            dispatcher.scheduler.runCurrent()
        }
        place(ModPageTab("first", "explore", ModPageTarget("first"), source = true), tab)
        edit("a.b")
        verify(view).renew()
        place(tab)
        edit("c.d")
        verify(view).renew()
        edit("a.b")
        verify(view, times(2)).renew()
    }

    /** 上一个账号的标题、内容和没填完的输入不能留在页面上，它还没做完的事也不能写到新的页面上 */
    @Test
    fun anotherAccountGetsAPageOfItsOwn() = run { page ->
        val mine = fake.mod().copy(accountName = "me", signedInAt = 1L)
        val next = List(3) { index -> mock(ModPageView::class.java).also { `when`(it.state).thenReturn(MutableStateFlow(ModPageState("$index"))) } }
        `when`(fake.pages.open(fake.link.modId, fake.link.target)).thenReturn(next[0], next[1], next[2])
        fake.state.value = ModPageState("signed out")
        fake.installed.value = listOf(mine)
        runCurrent()
        verify(view).close()
        verify(next[0]).renew()
        assertEquals(next[0].state, page.state)
        for (same in listOf(mine.copy(accountAt = 9L), mine.copy(accountName = "new nickname"))) {
            fake.installed.value = listOf(same)
            runCurrent()
        }
        assertEquals("the sign-in was only renewed", next[0].state, page.state)

        val hanging = CompletableDeferred<Unit>()
        doAnswer(waitingFor(hanging)).`when`(next[0]).press(7L, null)
        page.act(ModPageAction(run = 7L))
        page.setShown("library", true)
        page.setShown("library", false)
        fake.installed.value = listOf(mine.copy(signedInAt = 2L))
        runCurrent()
        assertEquals(next[1].state, page.state)
        verify(next[0], never()).close()
        hanging.complete(Unit)
        verify(next[0]).close()
        inOrder(next[1]).run {
            verify(next[1]).setShown(false)
            verify(next[1]).renew()
        }
        fake.installed.value = listOf(fake.mod().copy(signedInAt = 2L))
        runCurrent()
        assertEquals("signed out", next[2].state, page.state)
    }

    /** 弹窗里的内容是脚本刚交上来的，登录以后没有办法再要一次 */
    @Test
    fun aDialogKeepsItsContentWhenTheUserSignsIn() = runTest(dispatcher) {
        ModPageViewModel(fake.link, fake.mods, PageUse.Dialog)
        runCurrent()
        fake.installed.value = listOf(fake.mod().copy(accountName = "me", signedInAt = 1L))
        runCurrent()
        verify(view).renew()
        verify(view, never()).close()
    }

    @Test
    fun aPageThatIsGoneSaysSoButNotWhileItIsBeingSaved() = run { page ->
        fake.installed.value = listOf(fake.mod(contributions = ModContributions()))
        advanceTimeBy(500)
        assertTrue("saving takes a moment", page.available)
        advanceTimeBy(600)
        assertFalse(page.available)
        fake.installed.value = listOf(fake.mod(permissions = emptySet()))
        advanceTimeBy(2_000)
        assertFalse("a permission that was taken back", page.available)
        fake.installed.value = listOf(fake.mod())
        runCurrent()
        assertTrue(page.available)
    }

    @Test
    fun typingIsToldOnceItStops() = run { page ->
        val (first, second) = edit("name", "a") to edit("name", "ab")
        page.type("name", "a")
        advanceTimeBy(200)
        page.type("name", "ab")
        advanceTimeBy(200)
        verify(view, never()).settle(second)
        advanceTimeBy(200)
        verify(view, never()).settle(first)
        verify(view).settle(second)
        val done = edit("name", "abc")
        page.type("name", "abc")
        page.submit("name", "abc")
        advanceTimeBy(1_000)
        verify(view).settle(done, true)
        verify(view, never()).settle(done)
    }

    @Test
    fun aButtonSeesWhatWasJustTyped() = run { page ->
        val typed = edit("name", "a")
        page.type("name", "a")
        page.act(ModPageAction(run = 7L), JsonPrimitive(1))
        inOrder(view).run {
            verify(view).settle(typed)
            verify(view).press(7L, JsonPrimitive(1))
        }
        advanceTimeBy(1_000)
        verify(view, times(1)).settle(typed)
    }

    @Test
    fun aButtonWaitsUntilTheChangeIsStored() = run { page ->
        val (stored, hanging) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
        val (changed, stuck) = edit("name", "a") to edit("name", "b")
        doAnswer(waitingFor(stored)).`when`(view).settle(changed)
        doAnswer(waitingFor(hanging)).`when`(view).settle(stuck)
        page.change("name", JsonPrimitive("a"))
        page.act(ModPageAction(run = 7L))
        verify(view, never()).press(7L, null)
        stored.complete(Unit)
        verify(view).press(7L, null)

        page.change("name", JsonPrimitive("b"))
        page.act(ModPageAction(run = 8L))
        verify(view, never()).press(8L, null)
        hanging.complete(Unit)
        verify(view).press(8L, null)
    }

    @Test
    fun leavingThePageFinishesWhatWasStarted() = runTest(dispatcher) {
        val owner = ViewModelStore()
        val page = ModPageViewModel(fake.link, fake.mods)
        owner.put("page", page)
        runCurrent()
        val done = CompletableDeferred<Unit>()
        val typed = edit("name", "a")
        doAnswer(waitingFor(done)).`when`(view).press(7L, null)
        page.act(ModPageAction(run = 7L))
        page.type("name", "a")
        owner.clear()
        verify(view).settle(typed, false)
        verify(view).setShown(false)
        verify(view, never()).close()
        done.complete(Unit)
        verify(view).close()
    }

    @Test
    fun aQuietPageClosesAtOnce() = run { page ->
        ViewModelStore().apply { put("page", page) }.clear()
        verify(view).close()
        verify(view, never()).setShown(false)
    }

    @Test
    fun aTargetOpensWithoutTheScript() = run { page ->
        val target = ModPageTarget("artist")
        page.act(ModPageAction(open = target))
        verify(fake.mods).openPage("a.b", target)
        verify(view, never()).press(0L, null)
        page.change("nothing", JsonPrimitive(true))
        val switched = mock(PageEdit::class.java)
        `when`(view.edit("quiet", JsonPrimitive(true))).thenReturn(switched)
        page.change("quiet", JsonPrimitive(true))
        verify(view).settle(switched, false)
    }

    /** 同一页放在媒体库和探索里，没在看的那一个不能把正在看的停下 */
    @Test
    fun aPageInTwoTabsIsSeenAsLongAsOneOfThemIs() = run { page ->
        page.setShown("library", true)
        page.setShown("explore", false)
        page.setShown("explore", true)
        page.setShown("library", false)
        runCurrent()
        runBlocking { verify(view, never()).setShown(false) }
        page.setShown("explore", false)
        runCurrent()
        runBlocking { verify(view).setShown(false) }
    }

    @Test
    fun theRestGoesStraightToThePage() = run { page ->
        fake.state.value = ModPageState("A", listOf(InputBlock("name", "input", value = "x")), error = IOException("offline"))
        assertEquals("x", page.textOf("name"))
        assertEquals("", page.textOf("other"))
        page.refresh()
        assertTrue(page.pulling)
        runCurrent()
        assertFalse(page.pulling)
        page.retry()
        page.more("list")
        page.setShown(this, false)
        page.dismissError()
        runCurrent()
        runBlocking {
            verify(view, times(2)).load()
            verify(view).more("list")
            verify(view).setShown(false)
        }
        verify(view).dismissError()
    }

    @Test
    fun homeShowsItsLastLookFirst() = runTest(dispatcher) {
        ModPageViewModel(fake.link, fake.mods, PageUse.Home)
        runCurrent()
        inOrder(view).run {
            verify(view).restore()
            verify(view).renew()
        }
    }

    @Test
    fun aDialogNeedsThePermissionButNoRegisteredPage() = runTest(dispatcher) {
        val none = ModContributions()
        fake.installed.value = listOf(fake.mod(contributions = none))
        val dialog = ModPageViewModel(fake.link, fake.mods, PageUse.Dialog)
        advanceTimeBy(2_000)
        assertTrue(dialog.available)
        verify(view, never()).restore()
        fake.installed.value = listOf(fake.mod(contributions = none, permissions = setOf("ui.dialog")))
        advanceTimeBy(2_000)
        assertFalse(dialog.available)
    }

    @Test
    fun aLinkIsAskedAboutBeforeItOpens() = run { page ->
        page.openLink("https://example.com/news")
        verify(fake.mods).openLink("a.b", "https://example.com/news")
    }
}
