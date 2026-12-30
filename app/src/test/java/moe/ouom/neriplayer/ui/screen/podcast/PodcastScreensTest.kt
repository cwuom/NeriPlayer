package moe.ouom.neriplayer.ui.screen.podcast

import android.app.Application
import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.podcast.PodcastReadStateRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastCategory
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastProgram
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.platform.netease.mapping.toSongItem
import moe.ouom.neriplayer.platform.netease.podcast.NeteasePodcastRepository
import moe.ouom.neriplayer.testing.emptyPlayHistory
import moe.ouom.neriplayer.ui.screen.playlist.playlistPlayLabelRes
import moe.ouom.neriplayer.ui.screen.tab.home.ContinueSection
import moe.ouom.neriplayer.ui.screen.tab.home.HomeContinueShelfState
import moe.ouom.neriplayer.ui.screen.tab.home.HomeMajorSectionEnv
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import moe.ouom.neriplayer.ui.theme.NeriTheme
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.OK
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.detail
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.episodes
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.found
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.foundEpisodes
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.radio
import moe.ouom.neriplayer.ui.viewmodel.podcast.FakePodcastRequests.Companion.radios
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastListViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastCategoriesState
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSectionState
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastShelfState
import moe.ouom.neriplayer.ui.viewmodel.podcast.HomePodcastSource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastCategorySource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastListSource
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastDiscoverViewModel
import moe.ouom.neriplayer.ui.viewmodel.podcast.PodcastLibraryViewModel
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeSectionState
import moe.ouom.neriplayer.ui.viewmodel.tab.HomeUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h1400dp-mdpi")
class PodcastScreensTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val requests = FakePodcastRequests()
    private val repository = NeteasePodcastRepository(requests, Dispatchers.Unconfined)
    private val readState = PodcastReadStateRepository(context.getSharedPreferences("podcast-ui-test", Context.MODE_PRIVATE))
    private val opened = ArrayList<Long>()
    private val sections = ArrayList<PodcastListSource>()
    private val played = ArrayList<Pair<List<Long>, Int>>()
    private val opener = PodcastOpener({ opened += it.id }, { songs, index -> played += songs.map { it.id } to index }, { sections += it })

    private fun show(style: UiStyle = UiStyle.Clean, content: @Composable () -> Unit) {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "#6750A4", uiStyle = style, animateColors = false) {
                CompositionLocalProvider(LocalPodcastOpener provides opener, content = content)
            }
        }
        rule.waitForIdle()
    }

    private fun showLibrary(style: UiStyle = UiStyle.Clean, offlineMode: Boolean = false) {
        val library = PodcastLibraryViewModel(repository, readState, MutableStateFlow(requests.account)) { 0L }
        show(style) { PodcastLibraryTab(rememberPodcastTabState(offlineMode, library), offlineMode, canPull = true, library) }
    }

    private val query = mutableStateOf("")
    private val selected = mutableStateOf(true)
    private val discoverList = LazyListState()

    private fun showExplore(active: Boolean = true, remembered: Flow<(SongItem) -> Long> = flowOf { 0L }) {
        val vm = PodcastDiscoverViewModel(repository, remembered, Dispatchers.Unconfined)
        show { PodcastExploreTab(query.value, active, selected.value, discoverList, remember { LazyListState() }, canPull = true, vm = vm) }
    }

    private fun search(word: String) {
        query.value = word
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
    }

    /** 停下输入后要等一会儿才搜，走的是主线程的时钟 */
    private fun waitPastTheSearchDelay() {
        rule.waitForIdle()
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        rule.waitForIdle()
    }

    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)
    private fun tap(text: String) = rule.onNodeWithText(text).performClick().also { rule.waitForIdle() }
    private fun count(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun tapButton(id: Int) = rule.onNodeWithContentDescription(text(id)).performClick().also { rule.waitForIdle() }

    private val browse: suspend (String) -> String = { call ->
        when {
            call == "categories" -> """{"code":200,"categories":[{"id":3,"name":"Stories"}]}"""
            call == "recommended" -> radios(8L)
            call == "recommended:3" -> radios(6L)
            call.startsWith("hot:3") -> radios(4L)
            call.startsWith("hot") -> radios(1L)
            call.startsWith("search radios") -> found(9L)
            call.startsWith("search episodes") -> foundEpisodes(5L, 6L)
            else -> radios(1L, 2L, episodes = 12)
        }
    }

    @Test
    fun withoutAnAccountTheLibraryOnlyShowsTheSignInHint() {
        requests.answer = browse
        showLibrary()
        rule.onNodeWithText(text(CoreCommonR.string.podcast_sign_in_hint)).assertIsDisplayed()
        assertEquals("nothing to filter", 0, rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        assertEquals("browsing is on the explore page", emptyList<String>(), requests.calls)
    }

    @Test
    fun discoverStartsWithSomethingToListenTo() {
        requests.answer = browse
        showExplore()
        tap("Podcast 1")
        assertEquals(listOf(1L), opened)
    }

    @Test
    fun subscriptionsShowNewEpisodesUntilAllAreRead() {
        requests.account = "a"
        requests.answer = browse
        readState.sync(listOf(radio(1L, episodes = 9), radio(2L, episodes = 12)))
        showLibrary()
        val new = context.resources.getQuantityString(CoreCommonR.plurals.podcast_new_episodes, 3, 3)
        assertEquals(1, count(new))

        rule.onNode(hasSetTextAction()).performTextInput("host 2")
        rule.waitForIdle()
        assertEquals("the filter also looks at the host", 0, count("Podcast 1"))
        tap("Podcast 2")
        assertEquals(listOf(2L), opened)
        rule.onNode(hasSetTextAction()).performTextInput("xyz")
        rule.waitForIdle()
        rule.onNodeWithText(text(CoreCommonR.string.podcast_search_empty)).assertIsDisplayed()
    }

    @Test
    fun markingEverythingAsReadTakesTheBadgesAway() {
        requests.account = "a"
        requests.answer = browse
        readState.sync(listOf(radio(1L, episodes = 11), radio(2L, episodes = 12)))
        showLibrary(UiStyle.Material)
        val new = context.resources.getQuantityString(CoreCommonR.plurals.podcast_new_episodes, 1, 1)
        assertEquals(1, count(new))
        tap(text(CoreCommonR.string.podcast_mark_all_read))
        assertEquals(0, count(new))
        assertEquals("the button is only there when it does something", 0, count(text(CoreCommonR.string.podcast_mark_all_read)))
    }

    @Test
    fun anEmptyLibraryPointsToDiscoverAndAFailureCanBeRetried() {
        requests.account = "a"
        requests.answer = { FakePodcastRequests.REJECTED }
        showLibrary()
        requests.answer = { radios() }
        tap(text(CoreCommonR.string.server_retry))
        rule.onNodeWithText(text(CoreCommonR.string.podcast_subscriptions_empty)).assertIsDisplayed()
    }

    @Test
    fun offlineLibrarySaysSoInsteadOfLoadingForever() {
        requests.account = "a"
        showLibrary(offlineMode = true)
        rule.onNodeWithText(text(CoreCommonR.string.home_section_offline_unavailable)).assertIsDisplayed()
        assertEquals(emptyList<String>(), requests.calls)
    }

    @Test
    fun aCategoryChangesThePopularListAndHidesTheRecommendations() {
        requests.answer = browse
        showExplore()
        assertEquals(1, count(text(CoreCommonR.string.podcast_recommended)))
        tap("Stories")
        assertEquals(0, count(text(CoreCommonR.string.podcast_recommended)))
        assertEquals(0, count("Podcast 1"))
        assertEquals("the recommendations of the category follow", 1, count("Podcast 6"))
        tap("Podcast 4")
        assertEquals(listOf(4L), opened)
    }

    @Test
    fun aFoundEpisodePlaysAndAFoundPodcastOpens() {
        requests.answer = browse
        showExplore()
        search("night")
        rule.waitUntil(5_000) { count("Episode 6") == 1 }
        tap("Episode 6")
        assertEquals(listOf(listOf(1005L, 1006L) to 1), played)
        tap("Podcast 9")
        assertEquals(listOf(9L), opened)
        search("")
        assertEquals("back to browsing", 1, count(text(CoreCommonR.string.podcast_recommended)))
    }

    @Test
    fun theNextPageOfFoundEpisodesLoadsAtTheEnd() {
        requests.answer = { call ->
            when (call) {
                "search episodes:night" -> foundEpisodes(*LongArray(20) { it + 1L }, more = true)
                "search episodes:night:20" -> foundEpisodes(21L)
                else -> browse(call)
            }
        }
        showExplore()
        search("night")
        rule.waitUntil(5_000) { count("Episode 1") == 1 }
        val list = rule.onAllNodes(hasScrollToKeyAction()).onFirst()
        list.performScrollToKey("episode:1020")
        rule.waitUntil(5_000) { "search episodes:night:20" in requests.calls }
        rule.waitUntil(5_000) { runCatching { list.performScrollToKey("episode:1021") }.isSuccess }
        rule.onNodeWithText("Episode 21").assertIsDisplayed()
    }

    @Test
    fun aFoundEpisodeSaysWhereItWasLeft() {
        requests.answer = browse
        showExplore(remembered = flowOf { song -> if (song.id == 1005L) 120_000L else 0L })
        search("night")
        rule.waitUntil(5_000) { count(text(CoreCommonR.string.podcast_resume_at, "02:00")) == 1 }
    }

    @Test
    fun aKindThatCouldNotBeFoundHasItsOwnRetry() {
        requests.answer = { call -> if (call.startsWith("search radios")) FakePodcastRequests.REJECTED else browse(call) }
        showExplore()
        search("night")
        rule.waitUntil(5_000) { count("Episode 6") == 1 }
        requests.answer = browse
        tap(text(CoreCommonR.string.server_retry))
        rule.waitUntil(5_000) { count("Podcast 9") == 1 }
        assertEquals(1, count("Episode 6"))
    }

    @Test
    fun nothingFoundSaysSoAndAFailureCanBeRetried() {
        requests.answer = { call -> if (call.startsWith("search")) FakePodcastRequests.REJECTED else browse(call) }
        showExplore()
        search("night")
        rule.waitUntil(5_000) { count(text(CoreCommonR.string.server_retry)) == 1 }
        requests.answer = { call -> if (call.startsWith("search radios")) found() else foundEpisodes() }
        tap(text(CoreCommonR.string.server_retry))
        rule.waitUntil(5_000) { count(text(CoreCommonR.string.podcast_search_empty)) == 1 }
    }

    @Test
    fun aPageBesideTheOneBeingReadDoesNotSearch() {
        requests.answer = browse
        query.value = "night"
        showExplore(active = false)
        waitPastTheSearchDelay()
        assertEquals(0, requests.calls.count { it.startsWith("search") })
    }

    /** 从「链接」划过来还没停下时，输入框里是别的平台的分享文字 */
    @Test
    fun aLinkIsNotSearchedWhileTheSwipeHasNotSettled() {
        requests.answer = browse
        query.value = "https://example.test/v/1"
        selected.value = false
        showExplore()
        waitPastTheSearchDelay()
        assertEquals(0, requests.calls.count { it.startsWith("search") })

        selected.value = true
        search("night")
        rule.waitUntil(5_000) { count("Episode 6") == 1 }
        assertEquals(setOf("search radios:night", "search episodes:night"), requests.calls.filter { it.startsWith("search") }.toSet())
    }

    @Test
    fun recommendationsThatArriveLateStillShowAtTheTop() {
        val late = CompletableDeferred<Unit>()
        requests.answer = { call -> if (call == "recommended") late.await(); if (call.startsWith("hot")) radios(*LongArray(30) { it + 100L }) else browse(call) }
        val vm = PodcastDiscoverViewModel(NeteasePodcastRepository(requests, Dispatchers.IO), flowOf { 0L })
        show { PodcastExploreTab("", true, true, discoverList, remember { LazyListState() }, canPull = true, vm = vm) }
        rule.waitUntil(5_000) { count("Podcast 100") == 1 }
        late.complete(Unit)
        rule.waitUntil(5_000) { count(text(CoreCommonR.string.podcast_recommended)) == 1 }
        rule.onNodeWithText(text(CoreCommonR.string.podcast_recommended)).assertIsDisplayed()
        assertEquals("the list did not move", 0, discoverList.firstVisibleItemIndex)
    }

    private fun showDetail(
        answer: suspend (String) -> String,
        offlineMode: Boolean = false,
        remembered: Flow<(SongItem) -> Long> = flowOf { 0L }
    ) {
        requests.answer = answer
        val vm = PodcastDetailViewModel(radio(1L), repository, readState, remembered, Dispatchers.Unconfined, onDetail = {}) { 0L }
        show { PodcastDetailScreen(radio(1L), {}, { songs, index -> played += songs.map { it.id } to index }, offlineMode, vm) }
    }

    @Test
    fun aPodcastListsItsEpisodesWithDateAndPlaysAndCanBeSubscribed() {
        requests.account = "a"
        showDetail({ call ->
            when {
                call.startsWith("radio") -> detail(radio(1L).copy(category = "Stories", subCount = 1200, description = "About the pier"))
                call.startsWith("programs") -> episodes(5L, 6L)
                else -> OK
            }
        })
        val plays = rule.onAllNodesWithText("Dec 25, 2025", substring = true).fetchSemanticsNodes()
        assertEquals("every episode says when it came out", 2, plays.size)
        rule.onNodeWithText(context.resources.getQuantityString(CoreCommonR.plurals.podcast_episode_count, 10, 10)).assertExists()
        tap("Episode 6")
        assertEquals(listOf(listOf(1005L, 1006L) to 1), played)

        tapButton(CoreCommonR.string.podcast_subscribe)
        rule.onNodeWithContentDescription(text(CoreCommonR.string.podcast_unsubscribe)).assertIsDisplayed()
        assertEquals("subscribe:1", requests.calls.last())
    }

    @Test
    fun anUnfinishedEpisodeShowsHowFarItWasHeardAsSoonAsThatIsKnown() {
        val remembered = MutableStateFlow<(SongItem) -> Long> { 0L }
        showDetail({ call -> if (call.startsWith("programs")) episodes(5L, 6L) else detail(radio(1L)) }, remembered = remembered)
        val heard = text(CoreCommonR.string.podcast_resume_at, "02:00")
        assertEquals("nothing heard yet", 0, count(heard))
        remembered.value = { song -> if (song.id == 1005L) 120_000L else 0L }
        rule.waitForIdle()
        rule.onNodeWithText(heard).assertIsDisplayed()
        assertEquals("the date stays next to it", 2, rule.onAllNodesWithText("Dec 25, 2025", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun anEpisodeOnALaterPageIsNotReplacedByAnOlderOne() {
        val history = emptyPlayHistory()
        fun hear(id: Long, now: Long) =
            history.record(NeteasePodcastProgram(id, id + 1000L, "Episode $id", "Podcast 1").toSongItem(), now)
        hear(30L, now = 1_000L)
        hear(120L, now = 2_000L)
        rule.waitUntil(5_000) { history.historyFlow.value.size == 2 }
        showDetail({ call ->
            if (call.startsWith("programs")) episodes(*LongArray(40) { it + 1L }, more = true) else detail(radio(1L))
        })
        val mark = text(CoreCommonR.string.playlist_last_played)
        rule.waitForIdle()
        rule.onNodeWithText("Episode 1").assertIsDisplayed()
        assertEquals("episode 30 is not the last one", 0, count("Episode 30") + count(mark))

        hear(30L, now = 3_000L)
        rule.waitUntil(5_000) { count(mark) == 1 }
        rule.onNodeWithText("Episode 30").assertIsDisplayed()
    }

    /** 历史里的单集只带播客的名字。同名的另一档也打开过时，分不清是谁的，就只看已经加载的 */
    @Test
    fun anEpisodeOfAnotherPodcastWithTheSameNameDoesNotHideTheMark() {
        val history = emptyPlayHistory()
        fun hear(id: Long, now: Long) =
            history.record(NeteasePodcastProgram(id, id + 1000L, "Episode $id", "Podcast 1").toSongItem(), now)
        hear(30L, now = 1_000L)
        hear(700L, now = 2_000L)
        rule.waitUntil(5_000) { history.historyFlow.value.size == 2 }
        val usage = AppContainer.playlistUsageRepo
        val podcasts = PlaylistUsageRepository.SOURCE_NETEASE_PODCAST
        check(runBlocking { usage.awaitInitialized() })
        try {
            showDetail({ call ->
                if (call.startsWith("programs")) episodes(*LongArray(40) { it + 1L }, more = true) else detail(radio(1L))
            })
            val mark = text(CoreCommonR.string.playlist_last_played)
            usage.recordOpen(1L, "Podcast 1", null, 40, source = podcasts)
            usage.recordOpen(3L, "Podcast 3", null, 40, source = podcasts)
            rule.waitForIdle()
            assertEquals("it may be further down in this one", 0, count(mark))

            usage.recordOpen(2L, "Podcast 1", null, 40, source = podcasts)
            rule.waitUntil(5_000) { count(mark) == 1 }
            rule.onNodeWithText("Episode 30").assertIsDisplayed()
        } finally {
            listOf(1L, 2L, 3L).forEach { usage.removeEntry(it, podcasts) }
        }
    }

    @Test
    fun theMenuTurnsTheOrderAround() {
        showDetail({ call -> if (call.startsWith("radio")) detail(radio(1L)) else episodes(5L) })
        val buttons = rule.onAllNodesWithContentDescription(text(CoreCommonR.string.cd_more_actions))
        val tops = buttons.fetchSemanticsNodes().map { it.boundsInRoot.top }
        buttons[tops.indexOf(tops.min())].performClick()
        rule.waitForIdle()
        rule.onNodeWithText(text(CoreCommonR.string.podcast_oldest_first), useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals("programs:1:0:oldest", requests.calls.last())
    }

    @Test
    fun aPodcastOpenedOfflineExplainsTheEmptyPage() {
        showDetail({ error("offline") }, offlineMode = true)
        rule.onNodeWithText(text(CoreCommonR.string.home_section_offline_unavailable)).assertExists()
        assertEquals(emptyList<String>(), requests.calls)
    }

    @Test
    fun playingAllFetchesTheRestFirst() {
        showDetail({ call ->
            when (call) {
                "programs:1:0:newest" -> episodes(*LongArray(40) { it + 1L }, more = true)
                "programs:1:100:newest" -> episodes(41L, 42L, more = true)
                "programs:1:200:newest" -> episodes(43L)
                else -> detail(radio(1L))
            }
        })
        assertEquals("only the first page is loaded so far", 1, requests.calls.count { it.startsWith("programs") })
        playAll()
        assertEquals(List(43) { it + 1001L } to 0, played.single())
    }

    @Test
    fun playingAllUsesWhatIsThereWhenTheRestFails() {
        showDetail({ call ->
            when (call) {
                "programs:1:0:newest" -> episodes(*LongArray(40) { it + 1L }, more = true)
                "programs:1:100:newest" -> FakePodcastRequests.REJECTED
                else -> detail(radio(1L))
            }
        })
        playAll()
        assertEquals(List(40) { it + 1001L } to 0, played.single())
    }

    @Test
    fun goingOfflineKeepsTheEpisodesAndAsksForNothing() {
        val offline = mutableStateOf(false)
        requests.answer = { call -> if (call.startsWith("programs")) episodes(5L, 6L, more = call.contains(":0:")) else detail(radio(1L)) }
        val vm = PodcastDetailViewModel(radio(1L), repository, readState, flowOf { 0L }, Dispatchers.Unconfined, onDetail = {}) { 0L }
        show { PodcastDetailScreen(radio(1L), {}, { songs, index -> played += songs.map { it.id } to index }, offline.value, vm) }
        offline.value = true
        rule.waitForIdle()
        val before = requests.calls.size
        vm.refresh()
        playAll()
        assertEquals(before, requests.calls.size)
        assertEquals(listOf(1005L, 1006L) to 0, played.single())
    }

    private fun playAll() {
        rule.onNodeWithText(text(playlistPlayLabelRes(shuffleEnabled = false))).performClick()
        rule.waitUntil(5_000) { played.isNotEmpty() }
    }

    @Test
    fun theLibraryChecksForUpdatesEachTimeItIsShown() {
        requests.account = "a"
        requests.answer = browse
        var now = 0L
        val library = PodcastLibraryViewModel(repository, readState, MutableStateFlow(requests.account)) { now }
        val page = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        page.lifecycle.currentState = Lifecycle.State.RESUMED
        show { CompositionLocalProvider(LocalLifecycleOwner provides page) { rememberPodcastTabState(offlineMode = false, library) } }
        assertEquals(listOf("subscriptions"), requests.calls)
        // 切到别的标签页只会停下，页面还在
        rule.runOnIdle { page.lifecycle.currentState = Lifecycle.State.STARTED }
        now += 31 * 60_000L
        rule.waitForIdle()
        assertEquals("nobody is looking", 1, requests.calls.size)
        rule.runOnIdle { page.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertEquals(2, requests.calls.size)
    }

    @Test
    fun goingOfflineStopsTheLibraryEvenWhenAnotherTabIsShown() {
        requests.account = "a"
        requests.answer = { awaitCancellation() }
        val offline = mutableStateOf(false)
        val library = PodcastLibraryViewModel(repository, readState, MutableStateFlow(requests.account)) { 0L }
        val page = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        page.lifecycle.currentState = Lifecycle.State.RESUMED
        show { CompositionLocalProvider(LocalLifecycleOwner provides page) { rememberPodcastTabState(offline.value, library) } }
        rule.runOnIdle { page.lifecycle.currentState = Lifecycle.State.STARTED }
        assertEquals(true, library.uiState.value.refreshing)
        offline.value = true
        rule.waitForIdle()
        assertEquals(false, library.uiState.value.refreshing)
        offline.value = false
        rule.waitForIdle()
        assertEquals("nobody is looking", 1, requests.calls.size)
    }

    private fun homeEnv(vararg states: HomePodcastSectionState, online: Boolean = true) = HomeMajorSectionEnv(
        ui = HomeUiState(podcastSections = states.toList()), showContinue = false, showTrending = false, showRadar = false,
        showRecommended = false, showBiliMusic = false, showOnlineFeeds = online, continueShelf = HomeContinueShelfState(),
        radarPlaylistListState = LazyListState(), loadingText = "Loading", registerKey = { it }
    )

    @Test
    fun theHomeShelfOpensAPodcastOrTheFullList() {
        val hot = HomePodcastShelfState(HomePodcastSource.HOT, HomeSectionState(listOf(radio(1L))))
        val recommended = HomePodcastShelfState(HomePodcastSource.RECOMMENDED, HomeSectionState(loading = true))
        val env = mutableStateOf(homeEnv(hot, recommended))
        show { LazyVerticalGrid(GridCells.Fixed(2)) { addHomePodcastBlock(env.value) } }
        rule.onNodeWithText("Podcast 1", useUnmergedTree = true).performClick()
        tap(text(CoreCommonR.string.podcast_hot))
        assertEquals(listOf(1L), opened)
        assertEquals(listOf(HomePodcastSource.HOT), sections)
        rule.onNodeWithText(text(CoreCommonR.string.podcast_recommended)).assertIsDisplayed()

        env.value = homeEnv(hot, online = false)
        rule.waitForIdle()
        assertEquals("offline there is nothing to open", 0, count(text(CoreCommonR.string.podcast_hot)))
    }

    @Test
    fun theContinueShelfCountsEpisodesForAPodcastAndSongsForAPlaylist() {
        fun entry(id: Long, name: String, count: Int, source: String) =
            UsageEntry(id, name, null, count, source = source, lastOpened = 0L, openCount = 1)
        val podcast = PlaylistUsageRepository.SOURCE_NETEASE_PODCAST
        val entries = listOf(entry(1L, "Night Talks", 12, podcast), entry(2L, "Songs for rain", 1, "netease"), entry(3L, "Count unknown", 1, podcast))
        val tapped = ArrayList<String>()
        show { ContinueSection(entries, emptyMap(), emptyList(), { tapped += it.source }, rememberLazyListState(), offlineMode = true) }

        rule.onNodeWithText(context.resources.getQuantityString(CoreCommonR.plurals.podcast_episode_count, 12, 12)).assertIsDisplayed()
        rule.onNodeWithText(context.resources.getQuantityString(AppR.plurals.home_song_count_format, 1, 1)).assertIsDisplayed()
        rule.onNodeWithText(text(CoreCommonR.string.podcast_tab)).assertIsDisplayed()
        rule.onNodeWithText(context.resources.getQuantityString(CoreCommonR.plurals.podcast_episode_count, 1, 1)).assertDoesNotExist()
        tap("Night Talks")
        assertEquals(listOf(podcast), tapped)
    }

    @Test
    fun tappingACategoryOnTheHomePageOpensItsList() {
        val stories = NeteasePodcastCategory(3L, "Stories")
        show { LazyVerticalGrid(GridCells.Fixed(2)) { addHomePodcastBlock(homeEnv(HomePodcastCategoriesState(listOf(stories)))) } }
        rule.onNodeWithText(text(CoreCommonR.string.podcast_categories)).assertIsDisplayed()
        tap("Stories")
        assertEquals(listOf(PodcastCategorySource(stories)), sections)
    }

    @Test
    fun aCategoryPageIsNamedAfterItAndOpensAPodcast() {
        requests.answer = browse
        showHomeList(PodcastCategorySource(NeteasePodcastCategory(3L, "Stories")))
        rule.onNodeWithText("Stories").assertIsDisplayed()
        rule.onNodeWithText("Podcast 4", useUnmergedTree = true).performClick()
        assertEquals(listOf(4L), opened)
    }

    private fun showHomeList(source: PodcastListSource, offline: MutableState<Boolean> = mutableStateOf(false)) {
        val vm = HomePodcastListViewModel(source, repository) { 0L }
        show {
            val grid = remember { LazyGridState() }
            HomePodcastListScreen(source, {}, { opened += it.id }, grid, offline.value, vm)
        }
    }

    @Test
    fun scrollingTheFullListLoadsMoreAndAFailureStaysBelowIt() {
        requests.answer = { call -> if (call == "hot:all:0") radios(1L, 2L, more = true) else FakePodcastRequests.REJECTED }
        showHomeList(HomePodcastSource.HOT)
        assertEquals(1, count("Podcast 2"))
        requests.answer = { radios(3L) }
        tap(text(CoreCommonR.string.server_retry))
        assertEquals(listOf("hot:all:0", "hot:all:30", "hot:all:30"), requests.calls)
        rule.onNodeWithText("Podcast 3", useUnmergedTree = true).performClick()
        assertEquals(listOf(3L), opened)
    }

    @Test
    fun theFullListLoadsRetriesAndOpens() {
        requests.answer = { FakePodcastRequests.REJECTED }
        showHomeList(HomePodcastSource.HOT)
        rule.onNodeWithText(text(CoreCommonR.string.podcast_hot)).assertIsDisplayed()
        requests.answer = { radios(1L, 2L) }
        tap(text(CoreCommonR.string.server_retry))
        rule.onNodeWithText("Podcast 2", useUnmergedTree = true).performClick()
        assertEquals(listOf(2L), opened)
    }

    @Test
    fun theFullListSaysWhenThereIsNothingOrNoNetwork() {
        val offline = mutableStateOf(true)
        requests.answer = { radios() }
        showHomeList(HomePodcastSource.RECOMMENDED, offline)
        rule.onNodeWithText(text(CoreCommonR.string.home_section_offline_unavailable)).assertIsDisplayed()
        offline.value = false
        rule.waitForIdle()
        rule.onNodeWithText(text(CoreCommonR.string.home_section_empty)).assertIsDisplayed()
    }

    @Test
    fun aPodcastIsRestoredWithWhatTheListKnew() {
        val radio = NeteasePodcastRadio(1L, "Podcast", "https://example.test/1.jpg", "Host", programCount = 7)
        assertEquals(radio, restorePodcastRadio(radio.toSaveMap()))
        assertEquals(null, restorePodcastRadio(null))
        assertEquals(null, restorePodcastRadio(mapOf("id" to 1L)))
        assertEquals(null, restorePodcastRadio(mapOf("id" to 0L, "name" to "Podcast")))
    }
}
