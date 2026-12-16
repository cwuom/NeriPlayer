package moe.ouom.neriplayer.ui.screen.tab.explore

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Duration
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicAccounts
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbumDiscovery
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.ServerLibraryCategory
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreState
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h1200dp")
class ServerExploreContentTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val first = SubsonicProfile("00000000-0000-0000-0000-000000000001", "First server", "https://first.test/", "user")
    private val second = first.copy(id = "00000000-0000-0000-0000-000000000002", label = "Second server")
    private val requests = mutableListOf<ServerBrowseKey>()
    private val hungRequests = mutableListOf<() -> Unit>()
    private lateinit var vm: ServerExploreViewModel

    @Before fun setUp() {
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads,
            covers = AndroidLocalMediaCovers,
            crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
        )
    }

    @After fun dispose() { if (::vm.isInitialized) compose.runOnIdle { vm.viewModelScope.cancel() } }

    @Test fun `discovery chips change server requests, open album, and random mix plays and shuffles`() {
        val clickedAlbums = mutableListOf<ServerAlbum>()
        val playedBatches = mutableListOf<Pair<List<SongItem>, Int>>()
        show(
            onPlaySongs = { songs, index -> playedBatches += songs to index },
            onAlbumClick = clickedAlbums::add
        ) { key ->
            val profile = if (key.profileId == first.id) first else second
            if (key.kind == "discover-random") ServerBrowsePage(songs = listOf(song(profile, "random-1", "${profile.label} track")))
            else page(key)
        }
        waitForAlbum("First server album")
        compose.onNodeWithText("Second server album").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("First server album").performClick()
        compose.runOnIdle { assertEquals("First server album", clickedAlbums.single().name) }
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_recent)).performClick()
        compose.waitUntil { requests.count { it.kind == "discover-recent" } == 2 }
        // 有专辑时不再常驻说明文字，只在空结果里解释来源
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_history_note)).assertDoesNotExist()
        compose.onNodeWithTag("serverExploreModes").performScrollToNode(hasText(label(CoreCommonR.string.server_explore_random)))
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_random)).performClick()
        compose.waitUntil { requests.count { it.kind == "discover-random" } == 2 }
        compose.onNodeWithText("First server track").assertIsDisplayed()
        compose.onAllNodesWithText(label(CoreCommonR.string.player_play_all)).onFirst().performClick()
        compose.runOnIdle {
            assertEquals(1, playedBatches.size)
            assertEquals("First server track", playedBatches.single().first.single().name)
            assertEquals(0, playedBatches.single().second)
        }
        compose.onNodeWithTag("serverRandomShuffle:${first.id}").performClick()
        compose.waitUntil { requests.count { it.kind == "discover-random" } == 3 }
        assertTrue(requests.all { it.offset == 0 })
    }

    @Test fun `failed server shows retry while another album stays usable and filter keeps its results`() {
        var failure = true
        show { key ->
            if (key.profileId == first.id && failure) throw IOException("unavailable")
            page(key)
        }
        waitForAlbum("Second server album")
        compose.onNodeWithText("Second server album").assertHasClickAction()
        compose.runOnIdle { failure = false }
        compose.onNodeWithText(label(CoreCommonR.string.action_retry)).performClick()
        waitForAlbum("First server album")
        val count = requests.size
        compose.onNodeWithTag(SERVER_EXPLORE_FILTER_TAG).performClick()
        compose.onNode(hasText(second.label) and isSelectable()).performClick()
        compose.onNodeWithText("First server album").assertDoesNotExist()
        compose.onNodeWithText("Second server album").assertIsDisplayed()
        compose.runOnIdle { assertEquals(count, requests.size) }
    }

    @Test fun `search query exposes songs albums and artists filters and forwards artist clicks`() {
        val clickedArtists = mutableListOf<ServerArtist>()
        show(query = "Oasis", onArtistClick = clickedArtists::add) { key ->
            val profile = if (key.profileId == first.id) first else second
            when (key.kind) {
                "search-artists" -> ServerBrowsePage(
                    artists = listOf(ServerArtist(profile.id, "artist-${profile.id}", "${profile.label} artist", null, 2))
                )
                else -> page(key)
            }
        }
        compose.runOnIdle { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400)) }
        compose.waitUntil(timeoutMillis = 5_000) { requests.count { it.kind == "search" } == 2 }
        compose.onNodeWithText(label(CoreCommonR.string.server_tab_artists)).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { requests.count { it.kind == "search-artists" } == 2 }
        compose.onNodeWithText("First server artist").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals("First server artist", clickedArtists.single().name) }
    }

    private fun mockRepository(
        profilesList: List<SubsonicProfile>,
        hangs: (ServerBrowseKey) -> Boolean = { false },
        loader: (ServerBrowseKey) -> ServerBrowsePage
    ): SubsonicRepository {
        val accounts = Mockito.mock(SubsonicAccounts::class.java)
        Mockito.`when`(accounts.profiles).thenReturn(MutableStateFlow(profilesList))
        return Mockito.mock(SubsonicRepository::class.java) { call ->
            when (call.method.name) {
                "getAccounts" -> accounts
                "browse" -> {
                    val key = call.arguments[0] as ServerBrowseKey
                    if (hangs(key)) {
                        // 留在途中的请求：先挂起，测试再决定何时放行。Mockito 的 arguments 不含 Continuation
                        requests += key
                        @Suppress("UNCHECKED_CAST")
                        val continuation = call.rawArguments.last() as Continuation<Any?>
                        hungRequests += { continuation.resume(loader(key)) }
                        COROUTINE_SUSPENDED
                    } else {
                        loader(key).also { requests += key }
                    }
                }
                else -> null
            }
        }
    }

    private fun show(
        query: String = "",
        songActions: (SongItem, List<SongItem>, Int) -> ExploreSongRowActions = { _, _, _ -> noOpSongActions() },
        onPlaySongs: (List<SongItem>, Int) -> Unit = { _, _ -> },
        onAlbumClick: (ServerAlbum) -> Unit = {},
        onArtistClick: (ServerArtist) -> Unit = {},
        listState: LazyListState? = null,
        scrollContextKey: String? = null,
        onScrollContextKeyChange: (String?) -> Unit = {},
        resolveSongSections: suspend (Map<String, List<SongItem>>) -> Map<String, List<SongItem>> = { it },
        loader: (ServerBrowseKey) -> ServerBrowsePage
    ) {
        val repository = mockRepository(listOf(first, second), loader = loader)
        compose.runOnIdle { vm = ServerExploreViewModel(repository) }
        compose.setContent {
            MaterialTheme {
                ServerExploreContent(
                    query = query,
                    active = true,
                    isFavoriteSong = { false },
                    favoriteActionEnabled = false,
                    songActions = songActions,
                    onPlaySongs = onPlaySongs,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    listState = listState ?: rememberLazyListState(),
                    scrollContextKey = scrollContextKey,
                    onScrollContextKeyChange = onScrollContextKeyChange,
                    resolveSongSections = resolveSongSections,
                    vm = vm
                )
            }
        }
    }

    private fun noOpSongActions(onClick: () -> Unit = {}): ExploreSongRowActions = ExploreSongRowActions(
        onClick = onClick, onPlayNow = {}, onPlayNext = {}, onAddToQueueEnd = {},
        onDownload = {}, onToggleFavorite = {}, onCopyInfo = {}
    )

    private fun song(profile: SubsonicProfile, id: String, title: String): SongItem {
        val ref = ServerSongRef(profile.id, id)
        return SongItem(
            id = ref.numericId,
            name = title,
            artist = "Artist",
            album = "Album",
            albumId = 0,
            durationMs = 180_000,
            coverUrl = null,
            channelId = ServerSongRef.CHANNEL,
            audioId = ref.audioId,
            mediaUri = ref.mediaUri
        )
    }

    private fun page(key: ServerBrowseKey): ServerBrowsePage {
        val profile = if (key.profileId == first.id) first else second
        return ServerBrowsePage(albums = listOf(ServerAlbum(profile.id, "album", "${profile.label} album", "Artist", null, 2)))
    }

    private fun waitForAlbum(name: String) {
        compose.waitUntil(timeoutMillis = 5_000) { vm.state.value.sections.any { it.page.albums.any { album -> album.name == name } } }
        compose.onNodeWithText(name).assertIsDisplayed()
    }

    private fun label(id: Int): String = context.getString(id)

    @Test fun `resolveSongSections skips empty album discovery and batches song overrides for display and playback`() {
        val playedBatches = mutableListOf<Pair<List<SongItem>, Int>>()
        val clickedActions = mutableListOf<Pair<SongItem, List<SongItem>>>()
        var resolveCallCount = 0
        show(
            songActions = { song, list, _ ->
                noOpSongActions { clickedActions += song to list }
            },
            onPlaySongs = { songs, index -> playedBatches += songs to index },
            resolveSongSections = { sections ->
                resolveCallCount += 1
                sections.mapValues { (_, songs) ->
                    songs.map { song ->
                        song.copy(customName = "Edited ${song.name}", customArtist = "Edited Artist")
                    }
                }
            }
        ) { key ->
            val profile = if (key.profileId == first.id) first else second
            if (key.kind == "discover-random") {
                ServerBrowsePage(songs = listOf(song(profile, "raw-1", "${profile.label} raw")))
            } else {
                page(key)
            }
        }
        waitForAlbum("First server album")
        compose.runOnIdle { assertEquals(0, resolveCallCount) }
        compose.onNodeWithTag("serverExploreModes").performScrollToNode(hasText(label(CoreCommonR.string.server_explore_random)))
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_random)).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            resolveCallCount == 1 &&
                compose.onAllNodesWithText("Edited First server raw").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Edited First server raw").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("Edited First server raw", clickedActions.single().first.customName)
            assertEquals("Edited First server raw", clickedActions.single().second.single().customName)
        }
        compose.onAllNodesWithText(label(CoreCommonR.string.player_play_all)).onFirst().performClick()
        compose.runOnIdle {
            assertEquals(1, playedBatches.size)
            assertEquals("Edited First server raw", playedBatches.single().first.single().customName)
            assertEquals(0, playedBatches.single().second)
        }
    }

    @Test fun `empty random mix renders inline shuffle button and refreshes`() {
        show { key ->
            if (key.kind == "discover-random") ServerBrowsePage() else page(key)
        }
        waitForAlbum("First server album")
        compose.onNodeWithTag("serverExploreModes").performScrollToNode(hasText(label(CoreCommonR.string.server_explore_random)))
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_random)).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            requests.count { it.kind == "discover-random" } == 2 &&
                vm.state.value.sections.all { !it.loading && it.page.songs.isEmpty() }
        }
        compose.onNodeWithTag("serverRandomEmptyShuffle:${first.id}").assertIsDisplayed().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            requests.count { it.kind == "discover-random" && it.profileId == first.id } == 2
        }
    }

    @Test fun `scroll context helpers and hoisted listState preserve offset across reattach and reset on filter change`() {
        val state = ServerExploreState(
            query = " jazz ",
            category = ServerLibraryCategory.ARTISTS,
            discovery = ServerAlbumDiscovery.RANDOM,
            selectedProfileId = first.id
        )
        assertEquals("jazz|ARTISTS|RANDOM|${first.id}", serverExploreScrollContextKey(" jazz ", state))
        assertFalse(shouldResetServerExploreScroll(null, "a"))
        assertFalse(shouldResetServerExploreScroll("a", "a"))
        assertTrue(shouldResetServerExploreScroll("a", "b"))

        val repository = mockRepository(listOf(first)) { key ->
            if (key.kind == "discover-random") {
                ServerBrowsePage(songs = listOf(song(first, "r1", "Random Track")))
            } else {
                ServerBrowsePage(
                    albums = (1..60).map { idx ->
                        ServerAlbum(first.id, "alb-$idx", "Album $idx", "Artist", null, 2)
                    }
                )
            }
        }
        compose.runOnIdle { vm = ServerExploreViewModel(repository) }
        val listState = LazyListState()
        var visible by mutableStateOf(true)
        var savedContextKey by mutableStateOf<String?>(null)
        compose.setContent {
            MaterialTheme {
                if (visible) {
                    ServerExploreContent(
                        query = "",
                        active = true,
                        isFavoriteSong = { false },
                        favoriteActionEnabled = false,
                        songActions = { _, _, _ -> noOpSongActions() },
                        listState = listState,
                        scrollContextKey = savedContextKey,
                        onScrollContextKeyChange = { savedContextKey = it },
                        vm = vm
                    )
                }
            }
        }
        waitForAlbum("Album 1")
        compose.runOnIdle { runBlocking { listState.scrollToItem(4) } }
        compose.waitForIdle()
        val scrolledIndex = listState.firstVisibleItemIndex
        assertTrue(scrolledIndex > 0)

        visible = false
        compose.waitForIdle()
        visible = true
        compose.waitForIdle()
        assertEquals(scrolledIndex, listState.firstVisibleItemIndex)

        compose.onNodeWithTag("serverExploreModes").performScrollToNode(hasText(label(CoreCommonR.string.server_explore_random)))
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_random)).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            vm.state.value.sections.any { it.page.songs.any { song -> song.name == "Random Track" } }
        }
        compose.waitForIdle()
        assertEquals(0, listState.firstVisibleItemIndex)
        assertEquals("|SONGS|RANDOM|", savedContextKey)
    }

    @Test fun `music server tab follows enabled profiles and stays hidden when the account store fails`() {
        val profiles = MutableStateFlow(listOf(first.copy(enabled = false)))
        var loads = 0
        val accounts = Mockito.mock(SubsonicAccounts::class.java) { call ->
            when (call.method.name) {
                "getProfiles" -> profiles
                "load" -> { loads++; throw IllegalStateException("keystore unavailable") }
                else -> null
            }
        }
        var enabled: Boolean? = null
        compose.setContent { enabled = rememberMusicServerSearchEnabled(accounts) }
        compose.runOnIdle {
            assertEquals(1, loads)
            assertEquals(false, enabled)
        }
        compose.runOnIdle { profiles.value = listOf(first.copy(enabled = false), second) }
        compose.runOnIdle { assertEquals(true, enabled) }
        compose.runOnIdle { profiles.value = emptyList() }
        compose.runOnIdle { assertEquals(false, enabled) }
    }

    @Test fun `empty history discovery explains its source and a single server swaps the filter for refresh`() {
        val repository = mockRepository(listOf(first)) { ServerBrowsePage() }
        compose.runOnIdle { vm = ServerExploreViewModel(repository) }
        compose.setContent {
            MaterialTheme {
                ServerExploreContent(
                    query = "", active = true, isFavoriteSong = { false }, favoriteActionEnabled = false,
                    songActions = { _, _, _ -> noOpSongActions() }, vm = vm
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { vm.state.value.sections.all { it.isEmptyResult } }
        compose.onNodeWithText(label(CoreCommonR.string.server_no_results)).assertIsDisplayed()
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_history_note)).assertDoesNotExist()
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_recent)).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { requests.any { it.kind == "discover-recent" } && vm.state.value.sections.all { it.isEmptyResult } }
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_history_note)).assertIsDisplayed()
        compose.onNodeWithTag(SERVER_EXPLORE_FILTER_TAG).assertDoesNotExist()
        val count = requests.size
        compose.onNodeWithContentDescription(label(CoreCommonR.string.server_refresh)).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { requests.size == count + 1 }
        assertEquals("discover-recent", requests.last().kind)
    }

    @Test fun `one visible server pages on scroll while several servers page on demand`() {
        show { key ->
            val profile = if (key.profileId == first.id) first else second
            ServerBrowsePage(
                albums = (0 until 2).map { ServerAlbum(profile.id, "album-${key.offset + it}", "${profile.label} ${key.offset + it}", "Artist", null, 2) },
                hasMore = key.offset < 4
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) { vm.state.value.sections.all { it.loaded && !it.loading } }
        // 两台服务器同屏时不自动翻页
        compose.runOnIdle { assertEquals(listOf(0, 0), requests.map { it.offset }) }
        compose.onAllNodesWithText(label(CoreCommonR.string.server_more)).onFirst().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { requests.any { it.profileId == first.id && it.offset == 2 } }
        compose.runOnIdle { assertTrue(requests.none { it.profileId == second.id && it.offset > 0 }) }
        compose.onNodeWithTag(SERVER_EXPLORE_FILTER_TAG).performClick()
        compose.onNode(hasText(second.label) and isSelectable()).performClick()
        // 只剩一台服务器后，滚到末尾自动加载到没有更多为止
        compose.waitUntil(timeoutMillis = 5_000) {
            vm.state.value.sections.first { it.profile.id == second.id }.let { !it.page.hasMore && !it.loading }
        }
        compose.runOnIdle {
            assertEquals(listOf(0, 2, 4), requests.filter { it.profileId == second.id }.map { it.offset })
            assertEquals(6, vm.state.value.sections.first { it.profile.id == second.id }.page.albums.size)
        }
        compose.onNodeWithText(label(CoreCommonR.string.server_more)).assertDoesNotExist()
    }

    @Test fun `paging cut short by leaving the tab resumes once the tab is active again`() {
        var hang = true
        val repository = mockRepository(listOf(first), hangs = { hang && it.offset > 0 }) { key ->
            ServerBrowsePage(
                albums = (0 until 2).map { ServerAlbum(first.id, "album-${key.offset + it}", "Album ${key.offset + it}", "Artist", null, 2) },
                hasMore = key.offset < 2
            )
        }
        compose.runOnIdle { vm = ServerExploreViewModel(repository) }
        var active by mutableStateOf(true)
        val listState = LazyListState()
        compose.setContent {
            MaterialTheme {
                ServerExploreContent(
                    query = "",
                    active = active,
                    isFavoriteSong = { false },
                    favoriteActionEnabled = false,
                    songActions = { _, _, _ -> noOpSongActions() },
                    listState = listState,
                    vm = vm
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { requests.map { it.offset } == listOf(0, 2) }
        // 下一页加载期间，列表末尾的加载行要一直在
        compose.waitForIdle()
        compose.runOnIdle { assertEquals("${first.id}:more", listState.layoutInfo.visibleItemsInfo.last().key) }
        // 下一页还在途中就切到别的来源：请求被取消，翻页行仍留在组合里
        hang = false
        active = false
        compose.waitForIdle()
        compose.runOnIdle {
            assertFalse(vm.state.value.active)
            assertTrue(vm.state.value.sections.none { it.loading })
            hungRequests.forEach { it() }
            hungRequests.clear()
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(listOf(0, 2), requests.map { it.offset })
            assertEquals(2, vm.state.value.sections.single().page.albums.size)
        }
        active = true
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) {
            vm.state.value.sections.single().let { !it.page.hasMore && !it.loading }
        }
        compose.runOnIdle {
            assertEquals(listOf(0, 2, 2), requests.map { it.offset })
            assertEquals(4, vm.state.value.sections.single().page.albums.size)
        }
    }
}
