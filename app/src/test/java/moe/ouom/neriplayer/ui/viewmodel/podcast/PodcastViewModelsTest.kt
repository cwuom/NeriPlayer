package moe.ouom.neriplayer.ui.viewmodel.podcast

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.local.podcast.PodcastReadStateRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastPage
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRequests
import moe.ouom.neriplayer.ui.i18n.UiText
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.OK
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.REJECTED
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.detail
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.episodes
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.found
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.foundEpisodes
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.radio
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.radios
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PodcastViewModelsTest {
    private val dispatcher = StandardTestDispatcher()
    private val requests = FakePodcastRequests(account = "a")
    private val repository = NeteasePodcastRepository(requests, dispatcher)
    private val readState = PodcastReadStateRepository(
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("podcast-vm-test", Context.MODE_PRIVATE)
    )
    private val account = MutableStateFlow<String?>("a")
    private val remembered = MutableStateFlow<(SongItem) -> Long> { 0L }
    private var now = 0L
    private val open = ArrayList<ViewModel>()
    private val details = ArrayList<NeteasePodcastRadio>()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        open.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) {
        try {
            block()
        } finally {
            open.forEach { it.viewModelScope.cancel() }
        }
    }

    private fun library() = PodcastLibraryViewModel(repository, readState, account) { now }.also { open += it }
    private fun discover() = PodcastDiscoverViewModel(repository, remembered, dispatcher).also { open += it }
    private val recentlyOpened = MutableStateFlow(emptyList<UsageEntry>())
    private fun detailOf(id: Long) = PodcastDetailViewModel(radio(id), repository, readState, remembered, dispatcher, details::add, recentlyOpened) { now }.also { open += it }

    private fun signIn(name: String?) {
        requests.account = name
        account.value = name
    }

    @Test
    fun `subscriptions load once the library opens and count what is new`() = test {
        requests.answer = { radios(1L, 2L, episodes = 10) }
        val vm = library()
        runCurrent()
        assertEquals("nobody has opened the library", emptyList<String>(), requests.calls)

        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(listOf(1L, 2L), vm.uiState.value.subscriptions?.map { it.id })
        assertEquals("a first look has no backlog", emptyMap<Long, Int>(), vm.uiState.value.unread)

        requests.answer = { radios(1L, 2L, episodes = 13) }
        vm.refresh()
        runCurrent()
        assertEquals(mapOf(1L to 3, 2L to 3), vm.uiState.value.unread)

        vm.markAllRead()
        runCurrent()
        assertEquals(emptyMap<Long, Int>(), vm.uiState.value.unread)
    }

    @Test
    fun `coming back asks again only after half an hour`() = test {
        val vm = library()
        vm.enter(offlineMode = false)
        runCurrent()
        now += 10 * 60_000L
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(1, requests.calls.size)

        now += 25 * 60_000L
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(2, requests.calls.size)
    }

    @Test
    fun `offline and signed out send nothing`() = test {
        val vm = library()
        vm.enter(offlineMode = true)
        vm.refresh()
        runCurrent()
        assertTrue(vm.uiState.value.signedIn)
        assertNull(vm.uiState.value.subscriptions)
        signIn(null)
        vm.enter(offlineMode = false)
        vm.refresh()
        runCurrent()
        assertFalse(vm.uiState.value.signedIn)
        assertEquals(emptyList<String>(), requests.calls)
    }

    @Test
    fun `switching the account replaces the list and stops the old request`() = test {
        requests.answer = { if (requests.account == "a") awaitCancellation() else radios(7L) }
        val vm = library()
        vm.enter(offlineMode = false)
        runCurrent()
        assertTrue(vm.uiState.value.refreshing)
        signIn("b")
        runCurrent()
        assertEquals(listOf(7L), vm.uiState.value.subscriptions?.map { it.id })
        assertFalse(vm.uiState.value.refreshing)

        signIn(null)
        runCurrent()
        assertNull(vm.uiState.value.subscriptions)
    }

    @Test
    fun `a failed refresh keeps the list and gives the reason`() = test {
        requests.answer = { radios(1L) }
        val vm = library()
        vm.enter(offlineMode = false)
        runCurrent()
        requests.answer = { REJECTED }
        vm.refresh()
        runCurrent()
        assertNotNull(vm.uiState.value.error)
        assertEquals(1, vm.uiState.value.subscriptions?.size)
    }

    @Test
    fun `discover shows categories and recommendations without an account`() = test {
        requests.account = null
        requests.answer = { call ->
            when (call) {
                "categories" -> """{"code":200,"categories":[{"id":3,"name":"Stories"}]}"""
                "recommended" -> radios(8L, 8L, 9L)
                else -> radios(1L, 2L, more = true)
            }
        }
        val vm = discover()
        vm.enter()
        vm.enter()
        runCurrent()
        vm.enter()
        runCurrent()
        assertEquals(listOf("categories", "hot:all:0", "recommended"), requests.calls.sorted())
        assertEquals("Stories", vm.uiState.value.categories.single().name)
        assertEquals(listOf(8L, 9L), vm.uiState.value.recommended.map { it.id })
        assertEquals(listOf(1L, 2L), vm.hot.value.items.map { it.id })

        requests.answer = { call -> if (call == "hot:3:30") radios(5L) else radios(4L, more = true) }
        vm.selectCategory(3L)
        vm.selectCategory(3L)
        assertEquals("the other category is gone at once", emptyList<Any>(), vm.hot.value.items)
        runCurrent()
        vm.loadMoreHot()
        runCurrent()
        assertEquals(listOf("hot:3:0", "hot:3:30"), requests.calls.takeLast(2))
        assertEquals(listOf(4L, 5L), vm.hot.value.items.map { it.id })
    }

    @Test
    fun `only the popular list reports that nothing could be loaded`() = test {
        requests.answer = { REJECTED }
        val vm = discover()
        vm.enter()
        runCurrent()
        assertNotNull(vm.hot.value.error)
        assertEquals(PodcastDiscoverUiState(opened = true), vm.uiState.value)

        requests.answer = { radios(1L) }
        vm.enter()
        runCurrent()
        assertEquals("coming back tries again", 1, vm.hot.value.items.size)
    }

    @Test
    fun `typing waits for a pause and searches podcasts and episodes together`() = test {
        requests.answer = { call -> if (call.startsWith("search radios")) found(1L) else foundEpisodes(5L) }
        val vm = discover()
        vm.search("n")
        advanceTimeBy(200)
        vm.search("night ")
        advanceTimeBy(401)
        runCurrent()
        assertEquals(listOf("search episodes:night", "search radios:night"), requests.calls.sorted())
        assertEquals(listOf(1L), vm.search.value.radios.map { it.id })
        assertEquals(listOf(1005L), vm.foundPrograms.value.items.map { it.songId })
        assertFalse(vm.search.value.searching)

        vm.search("  ")
        assertEquals(PodcastSearchUiState(query = "  "), vm.search.value)
        assertEquals(PodcastListState<NeteasePodcastProgram>(), vm.foundPrograms.value)
    }

    @Test
    fun `a search that failed runs again when the page comes back and a finished one does not`() = test {
        requests.answer = { REJECTED }
        val vm = discover()
        vm.search("night")
        advanceTimeBy(401)
        runCurrent()
        assertNotNull(vm.search.value.error)
        assertNotNull(vm.foundPrograms.value.error)

        requests.answer = { call -> if (call.startsWith("search radios")) found(1L) else foundEpisodes(5L) }
        vm.search("night")
        runCurrent()
        assertNull(vm.search.value.error)
        assertEquals(listOf(1L), vm.search.value.radios.map { it.id })
        assertEquals(1, vm.foundPrograms.value.items.size)

        val before = requests.calls.size
        vm.search("night")
        advanceTimeBy(1_000)
        assertEquals("nothing left to do", before, requests.calls.size)
    }

    @Test
    fun `when only one kind fails the other one shows and the missing one can be loaded alone`() = test {
        requests.answer = { call -> if (call.startsWith("search radios")) found(1L) else REJECTED }
        val vm = discover()
        vm.search("night")
        advanceTimeBy(401)
        runCurrent()
        assertNull(vm.search.value.error)
        assertEquals(1, vm.search.value.radios.size)
        assertNotNull(vm.foundPrograms.value.error)

        requests.answer = { foundEpisodes(5L) }
        vm.retryFoundPrograms()
        runCurrent()
        assertEquals(listOf(1005L), vm.foundPrograms.value.items.map { it.songId })
        assertEquals("from the start and only the episodes", "search episodes:night", requests.calls.last())
        assertEquals(1, vm.search.value.radios.size)

        requests.answer = { call -> if (call.startsWith("search radios")) REJECTED else foundEpisodes(6L) }
        vm.search("sky")
        advanceTimeBy(401)
        runCurrent()
        assertNotNull(vm.search.value.error)
        assertEquals(listOf(1006L), vm.foundPrograms.value.items.map { it.songId })

        vm.search("")
        val before = requests.calls.size
        vm.retrySearch()
        runCurrent()
        assertEquals("nothing to search for", before, requests.calls.size)
    }

    @Test
    fun `trying the shows again leaves the episodes and their pages alone`() = test {
        requests.answer = { call ->
            when {
                call.startsWith("search radios") -> REJECTED
                call.endsWith(":20") -> foundEpisodes(6L)
                else -> foundEpisodes(5L, more = true)
            }
        }
        val vm = discover()
        vm.search("night")
        advanceTimeBy(1_000)
        vm.loadMoreFoundPrograms()
        runCurrent()
        assertEquals(2, vm.foundPrograms.value.items.size)

        val before = requests.calls.size
        requests.answer = { call -> if (call.startsWith("search radios")) found(1L) else REJECTED }
        vm.retrySearch()
        assertTrue("the shows have a place of their own while they load", vm.search.value.waitingForRadios)
        runCurrent()
        assertEquals(listOf("search radios:night"), requests.calls.drop(before))
        assertEquals(listOf(1L), vm.search.value.radios.map { it.id })
        assertEquals(listOf(1005L, 1006L), vm.foundPrograms.value.items.map { it.songId })
    }

    @Test
    fun `a new word stops the old list at once`() = test {
        val late = CompletableDeferred<Unit>()
        requests.answer = { call -> if (call.startsWith("search radios")) found(1L) else foundEpisodes(5L, more = true) }
        val vm = PodcastDiscoverViewModel(
            NeteasePodcastRepository(object : NeteasePodcastRequests by requests {
                override suspend fun searchRadios(keyword: String, limit: Int): String {
                    if (keyword == "sky") late.await()
                    return requests.searchRadios(keyword, limit)
                }
            }, dispatcher), remembered, dispatcher
        ).also { open += it }
        vm.search("night")
        advanceTimeBy(1_000)
        assertTrue(vm.foundPrograms.value.hasMore)

        vm.loadMoreFoundPrograms()
        vm.search("sky")
        val before = requests.calls.size
        vm.loadMoreFoundPrograms()
        vm.retryFoundPrograms()
        runCurrent()
        assertEquals("the old word is not asked for again", before, requests.calls.size)
        assertEquals("what was found stays until the new results are here", PodcastListState(listOf(1005L)), vm.foundPrograms.value.let { state ->
            PodcastListState(state.items.map { it.songId }, state.loading, state.refreshing, state.hasMore, state.error)
        })

        // 播客迟迟不回来，单集先给看，上一个词的播客撤下
        advanceTimeBy(2_000)
        assertTrue(vm.search.value.waitingForRadios)
        assertEquals("sky", vm.search.value.found)
        assertEquals(1, vm.foundPrograms.value.items.size)
        vm.retrySearch()
        late.complete(Unit)
        runCurrent()
        assertFalse(vm.search.value.searching)
        assertEquals(1, vm.search.value.radios.size)
    }

    @Test
    fun `slow episodes do not hold back the shows`() = test {
        val waiting = ArrayDeque<Runnable>()
        val network = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
        }
        requests.answer = { call -> if (call.startsWith("search radios")) found(1L) else foundEpisodes(5L) }
        val vm = PodcastDiscoverViewModel(NeteasePodcastRepository(requests, network), remembered, dispatcher).also { open += it }
        vm.search("night")
        advanceTimeBy(500)
        waiting.removeFirst().run()
        runCurrent()
        assertEquals("both are shown together when the other one is just behind", emptyList<Any>(), vm.search.value.radios)
        advanceTimeBy(1_100)
        assertEquals(1, vm.search.value.radios.size)
        assertFalse(vm.search.value.searching)
        assertTrue(vm.foundPrograms.value.loading)

        vm.retrySearch()
        vm.search("night")
        waiting.removeFirst().run()
        runCurrent()
        assertEquals(listOf(1005L), vm.foundPrograms.value.items.map { it.songId })
        assertFalse(vm.foundPrograms.value.loading)
    }

    @Test
    fun `a cleared list waits for its first page`() = test {
        val pages = PodcastPages<Int>(backgroundScope, pageSize = 20) { it }
        pages.show(Result.success(NeteasePodcastPage(listOf(1), hasMore = true))) { NeteasePodcastPage(listOf(2)) }
        pages.showLoading()
        assertEquals(PodcastListState<Int>(loading = true), pages.state.value)
        pages.loadMore()
        pages.retry()
        runCurrent()
        assertEquals("nothing to load yet", PodcastListState<Int>(loading = true), pages.state.value)
        pages.show(Result.success(NeteasePodcastPage(listOf(3)))) { NeteasePodcastPage() }
        assertEquals(PodcastListState(listOf(3)), pages.state.value)
    }

    @Test
    fun `a category the server sends twice is shown once`() = test {
        requests.answer = { call -> if (call == "categories") FakePodcastRequests.categories(3L, 3L, 4L) else radios(1L) }
        val vm = discover()
        vm.enter()
        runCurrent()
        assertEquals(listOf(3L, 4L), vm.uiState.value.categories.map { it.id })
    }

    @Test
    fun `a first page without anything playable goes on to the next one`() = test {
        requests.answer = { call ->
            when (call) {
                "search episodes:night" -> foundEpisodes(more = true)
                "search episodes:night:20" -> foundEpisodes(7L)
                else -> found()
            }
        }
        val vm = discover()
        vm.search("night")
        advanceTimeBy(401)
        runCurrent()
        assertEquals(listOf(1007L), vm.foundPrograms.value.items.map { it.songId })
        assertFalse(vm.foundPrograms.value.loading)
    }

    /** 请求本身停不下来，换了词以后才等到网络错误 */
    @Test
    fun `an old page that fails late leaves the new list alone`() = test {
        val late = CompletableDeferred<Unit>()
        val pages = PodcastPages<Int>(backgroundScope, pageSize = 20) { it }
        pages.show(Result.success(NeteasePodcastPage(listOf(1), hasMore = true))) { withContext(NonCancellable) { late.await(); throw IOException("timeout") } }
        pages.loadMore()
        runCurrent()
        pages.show(Result.success(NeteasePodcastPage(listOf(2), hasMore = true))) { NeteasePodcastPage(listOf(3)) }
        late.complete(Unit)
        runCurrent()
        assertEquals(PodcastListState(listOf(2), hasMore = true), pages.state.value)
        pages.loadMore()
        runCurrent()
        assertEquals(PodcastListState(listOf(2, 3)), pages.state.value)
    }

    @Test
    fun `found episodes know where they were left`() = test {
        requests.answer = { call -> if (call.startsWith("search radios")) found() else foundEpisodes(5L, 6L) }
        remembered.value = { song -> if (song.id == 1005L) 120_000L else 0L }
        val vm = discover()
        backgroundScope.launch { vm.resumePositions.collect {} }
        vm.search("night")
        advanceTimeBy(1_000)
        assertEquals(mapOf(1005L to 120_000L), vm.resumePositions.value)
    }

    @Test
    fun `found episodes go on past the first twenty and a new word starts over`() = test {
        requests.answer = { call ->
            when (call) {
                "search episodes:night" -> foundEpisodes(5L, 6L, more = true)
                "search episodes:night:20" -> foundEpisodes(6L, 7L)
                "search episodes:sky" -> foundEpisodes(8L)
                else -> found(1L)
            }
        }
        val vm = discover()
        vm.search("night")
        advanceTimeBy(1_000)
        assertTrue(vm.foundPrograms.value.hasMore)
        vm.loadMoreFoundPrograms()
        runCurrent()
        assertEquals("one that shows up twice is kept once", listOf(1005L, 1006L, 1007L), vm.foundPrograms.value.items.map { it.songId })
        assertFalse(vm.foundPrograms.value.hasMore)

        vm.search("sky")
        advanceTimeBy(1_000)
        assertEquals(listOf(1008L), vm.foundPrograms.value.items.map { it.songId })
    }

    @Test
    fun `positions are worked out away from the main thread`() = test {
        val waiting = ArrayDeque<Runnable>()
        val background = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
        }
        requests.answer = { call -> if (call.startsWith("programs")) episodes(5L) else detail(radio(1L)) }
        var lookups = 0
        remembered.value = { lookups++; 120_000L }
        val vm = PodcastDetailViewModel(radio(1L), repository, readState, remembered, background, {}, recentlyOpened) { now }.also { open += it }
        backgroundScope.launch { vm.resumePositions.collect {} }
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals("the main thread does not look anything up", 0, lookups)

        while (waiting.isNotEmpty()) waiting.removeFirst().run()
        assertTrue(lookups > 0)
        runCurrent()
        assertEquals(mapOf(1005L to 120_000L), vm.resumePositions.value)
    }

    @Test
    fun `an open podcast knows where each unfinished episode was left`() = test {
        requests.answer = { call -> if (call.startsWith("programs")) episodes(5L, 6L, 7L) else detail(radio(1L)) }
        val vm = detailOf(1L)
        backgroundScope.launch { vm.resumePositions.collect {} }
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals("nothing was heard yet", emptyMap<Long, Long>(), vm.resumePositions.value)

        // 每期 5 分钟：听了 2 分钟的接着放，只听了 3 秒的和快放完的从头放
        val heard = mapOf(1005L to 120_000L, 1006L to 3_000L, 1007L to 280_000L)
        remembered.value = { song -> heard[song.id] ?: 0L }
        runCurrent()
        assertEquals(mapOf(1005L to 120_000L), vm.resumePositions.value)

        remembered.value = { 0L }
        runCurrent()
        assertEquals("turned off or cleared", emptyMap<Long, Long>(), vm.resumePositions.value)
    }

    private fun answerDetail(subscribed: Boolean = false, episodes: Int = 10): suspend (String) -> String = { call ->
        when {
            call.startsWith("radio") -> detail(radio(1L, episodes).copy(description = "About", subscribed = subscribed))
            call.startsWith("programs") -> episodes(5L, 6L)
            call == "subscriptions" -> radios(1L, 2L, episodes = episodes)
            else -> OK
        }
    }

    @Test
    fun `a podcast opens with its description and episodes and asks again after five minutes`() = test {
        requests.answer = answerDetail()
        val vm = detailOf(1L)
        vm.enter(offlineMode = true)
        runCurrent()
        assertEquals(emptyList<String>(), requests.calls)

        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals("About", vm.uiState.value.radio.description)
        assertEquals(listOf(1005L, 1006L), vm.programs.value.items.map { it.songId })

        now += 4 * 60_000L
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(2, requests.calls.size)
        now += 2 * 60_000L
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(4, requests.calls.size)
    }

    @Test
    fun `the home page only hears about details that arrived`() = test {
        requests.answer = { error("offline") }
        val vm = detailOf(1L)
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals("nothing is known yet", emptyList<NeteasePodcastRadio>(), details)

        requests.answer = { call -> if (call.startsWith("radio")) detail(radio(1L).copy(name = "Renamed", programCount = 42)) else episodes(5L) }
        vm.refresh()
        runCurrent()
        assertEquals(listOf("Renamed" to 42), details.map { it.name to it.programCount })

        requests.answer = { error("offline") }
        vm.refresh()
        runCurrent()
        assertEquals("the older answer is not passed on again", 1, details.size)
    }

    @Test
    fun `the order can be turned around`() = test {
        requests.answer = answerDetail()
        val vm = detailOf(1L)
        vm.enter(offlineMode = false)
        runCurrent()
        vm.setOldestFirst(true)
        vm.setOldestFirst(true)
        runCurrent()
        assertEquals(listOf("programs:1:0:newest", "programs:1:0:oldest"), requests.calls.filter { it.startsWith("programs") })
        assertTrue(vm.uiState.value.oldestFirst)
    }

    @Test
    fun `opening a subscribed podcast clears its updates`() = test {
        requests.answer = answerDetail(subscribed = true, episodes = 10)
        val library = library()
        library.enter(offlineMode = false)
        runCurrent()
        requests.answer = answerDetail(subscribed = true, episodes = 14)
        library.refresh()
        runCurrent()
        assertEquals(mapOf(1L to 4, 2L to 4), library.uiState.value.unread)

        val vm = detailOf(1L)
        vm.enter(offlineMode = true)
        runCurrent()
        assertEquals(mapOf(2L to 4), library.uiState.value.unread)
        assertTrue(vm.uiState.value.subscribed)
    }

    @Test
    fun `a new episode in the library is fetched even right after the podcast was opened`() = test {
        fun loads() = requests.calls.count { it.startsWith("programs") }
        requests.answer = answerDetail(subscribed = true, episodes = 10)
        val library = library()
        library.enter(offlineMode = false)
        runCurrent()
        val vm = detailOf(1L)
        vm.enter(offlineMode = false)
        runCurrent()
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals("nothing new", 1, loads())

        requests.answer = answerDetail(subscribed = true, episodes = 11)
        library.refresh()
        runCurrent()
        vm.enter(offlineMode = true)
        runCurrent()
        assertEquals("offline", 1, loads())
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(2, loads())
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals("already fetched", 2, loads())
    }

    @Test
    fun `a podcast that stayed open only asks again when there is something new`() = test {
        fun loads() = requests.calls.count { it.startsWith("programs") }
        requests.answer = answerDetail(subscribed = true, episodes = 10)
        val library = library()
        library.enter(offlineMode = false)
        runCurrent()
        val vm = detailOf(1L)
        vm.enter(offlineMode = false)
        runCurrent()
        now += 10 * 60_000L
        vm.resume(offlineMode = false)
        runCurrent()
        assertEquals("a long list keeps its place", 1, loads())

        requests.answer = answerDetail(subscribed = true, episodes = 12)
        library.refresh()
        runCurrent()
        vm.resume(offlineMode = true)
        runCurrent()
        assertEquals("offline", 1, loads())
        vm.resume(offlineMode = false)
        runCurrent()
        assertEquals(2, loads())
        assertEquals(mapOf(2L to 2), library.uiState.value.unread)

        signIn("b")
        requests.answer = answerDetail(subscribed = false)
        runCurrent()
        vm.resume(offlineMode = false)
        runCurrent()
        assertEquals("another account", 3, loads())
    }

    @Test
    fun `subscribing shows up in the library and a refusal puts the button back`() = test {
        requests.answer = answerDetail()
        val library = library()
        library.enter(offlineMode = false)
        val vm = detailOf(3L)
        runCurrent()
        val failures = ArrayList<UiText>()
        vm.toggleSubscription(onSignedOut = { error("signed in") }, onFailed = failures::add)
        runCurrent()
        assertTrue(vm.uiState.value.subscribed)
        assertFalse(vm.uiState.value.changingSubscription)
        assertEquals(listOf(3L, 1L, 2L), library.uiState.value.subscriptions?.map { it.id })

        requests.answer = { REJECTED }
        vm.toggleSubscription(onSignedOut = { error("signed in") }, onFailed = failures::add)
        runCurrent()
        assertEquals("unsubscribe:3", requests.calls.last())
        assertEquals(1, failures.size)
        assertTrue("still subscribed", vm.uiState.value.subscribed)
    }

    @Test
    fun `details that were asked for before subscribing do not undo it`() = test {
        val waiting = ArrayDeque<Runnable>()
        val network = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
        }
        requests.answer = answerDetail()
        val vm = PodcastDetailViewModel(radio(1L), NeteasePodcastRepository(requests, network), readState, onDetail = {}, recentlyOpened = recentlyOpened) { now }.also { open += it }
        vm.enter(offlineMode = false)
        runCurrent()
        val details = waiting.removeFirst()
        waiting.clear()
        vm.toggleSubscription(onSignedOut = { error("signed in") }, onFailed = { error("accepted") })
        runCurrent()
        waiting.removeFirst().run()
        runCurrent()
        assertTrue(vm.uiState.value.subscribed)

        details.run()
        runCurrent()
        assertEquals("About", vm.uiState.value.radio.description)
        assertTrue("the answer is older than the subscription", vm.uiState.value.subscribed)

        vm.refresh()
        runCurrent()
        waiting.removeFirst().run()
        runCurrent()
        assertFalse("a newer answer counts again", vm.uiState.value.subscribed)
    }

    @Test
    fun `another account asks again for its own subscription state`() = test {
        requests.answer = answerDetail(subscribed = true)
        val vm = detailOf(1L)
        vm.enter(offlineMode = false)
        runCurrent()
        assertTrue(vm.uiState.value.subscribed)

        requests.account = "b"
        requests.answer = answerDetail(subscribed = false)
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(4, requests.calls.size)
        assertFalse(vm.uiState.value.subscribed)
    }

    @Test
    fun `a subscription that finishes after switching accounts is not the new account's`() = test {
        val vm = detailOf(1L)
        requests.answer = { call -> if (call.startsWith("subscribe:")) requests.account = "b"; OK }
        vm.toggleSubscription(onSignedOut = {}, onFailed = { throw AssertionError("$it") })
        runCurrent()
        assertEquals(listOf("subscribe:1"), requests.calls)
        assertFalse(vm.uiState.value.subscribed)
        assertFalse("the button can be used again", vm.uiState.value.changingSubscription)
        assertNull("nothing is marked for the new account", readState.seen.value[1L])
    }

    @Test
    fun `unsubscribing forgets what was read`() = test {
        requests.answer = answerDetail(subscribed = true)
        val library = library()
        library.enter(offlineMode = false)
        val vm = detailOf(1L)
        runCurrent()
        assertEquals(setOf(1L, 2L), readState.seen.value.keys)
        vm.toggleSubscription(onSignedOut = { error("signed in") }, onFailed = { error("accepted") })
        runCurrent()
        assertEquals(setOf(2L), readState.seen.value.keys)
    }

    /** 列表里的单集写着播客的名字，记录里的歌单和这一档自己都不算 */
    @Test
    fun `only another podcast of the same name counts as a namesake`() = test {
        fun entry(id: Long, name: String, source: String = PlaylistUsageRepository.SOURCE_NETEASE_PODCAST) =
            UsageEntry(id, name, null, 1, source = source, lastOpened = 0L, openCount = 1)
        requests.answer = { call -> if (call.startsWith("programs")) episodes(5L) else radios(1L) }
        val vm = detailOf(1L)
        backgroundScope.launch { vm.hasNamesake.collect {} }
        vm.enter(offlineMode = false)
        runCurrent()
        val name = vm.programs.value.items.single().radioName
        recentlyOpened.value = listOf(entry(1L, name), entry(2L, "$name 2"), entry(3L, name, source = "netease"))
        runCurrent()
        assertFalse(vm.hasNamesake.value)
        recentlyOpened.value += entry(4L, name)
        runCurrent()
        assertTrue(vm.hasNamesake.value)
    }

    @Test
    fun `offline an open podcast sends nothing more`() = test {
        requests.answer = { call -> if (call.startsWith("programs")) episodes(5L, more = true) else radios(1L, more = true) }
        val vm = detailOf(1L)
        vm.enter(offlineMode = false)
        runCurrent()
        val before = requests.calls.size
        vm.enter(offlineMode = true)
        vm.refresh()
        vm.loadMore()
        vm.setOldestFirst(true)
        runCurrent()
        assertEquals(before, requests.calls.size)
        assertEquals("the list stays", 1, vm.programs.value.items.size)
        assertFalse(vm.uiState.value.oldestFirst)
    }

    @Test
    fun `the full popular list goes on past the first page and is kept for five minutes`() = test {
        requests.answer = { call -> if (call == "hot:all:0") radios(1L, 2L, more = true) else radios(3L) }
        val vm = HomePodcastListViewModel(HomePodcastSource.HOT, repository) { now }.also { open += it }
        vm.enter(offlineMode = true)
        runCurrent()
        assertEquals(emptyList<String>(), requests.calls)
        vm.enter(offlineMode = false)
        runCurrent()
        vm.loadMore()
        runCurrent()
        assertEquals(listOf("hot:all:0", "hot:all:30"), requests.calls)

        now += 4 * 60_000L
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals("coming back from a podcast", listOf(1L, 2L, 3L), vm.radios.value.items.map { it.id })
        assertEquals(2, requests.calls.size)
        now += 2 * 60_000L
        vm.enter(offlineMode = false)
        runCurrent()
        assertEquals(3, requests.calls.size)
    }

    @Test
    fun `subscribing needs an account`() = test {
        requests.account = null
        val vm = detailOf(1L)
        var asked = 0
        vm.toggleSubscription(onSignedOut = { asked++ }, onFailed = { error("not sent") })
        runCurrent()
        assertEquals(1, asked)
        assertEquals(emptyList<String>(), requests.calls)
    }
}
