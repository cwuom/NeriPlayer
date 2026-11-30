package moe.ouom.neriplayer.ui.screen.tab.explore

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowseKey
import moe.ouom.neriplayer.platform.subsonic.repository.ServerBrowsePage
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository
import moe.ouom.neriplayer.ui.viewmodel.server.ServerExploreViewModel
import org.junit.After
import org.junit.Assert.assertEquals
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
        compose.onNodeWithText(label(CoreCommonR.string.server_explore_history_note)).assertIsDisplayed()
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

    private fun show(
        query: String = "",
        onPlaySongs: (List<SongItem>, Int) -> Unit = { _, _ -> },
        onAlbumClick: (ServerAlbum) -> Unit = {},
        onArtistClick: (ServerArtist) -> Unit = {},
        loader: (ServerBrowseKey) -> ServerBrowsePage
    ) {
        val accounts = Mockito.mock(SubsonicAccounts::class.java)
        Mockito.`when`(accounts.profiles).thenReturn(MutableStateFlow(listOf(first, second)))
        val repository = Mockito.mock(SubsonicRepository::class.java) { call ->
            when (call.method.name) {
                "getAccounts" -> accounts
                "browse" -> loader(call.arguments[0] as ServerBrowseKey).also { requests += call.arguments[0] as ServerBrowseKey }
                else -> null
            }
        }
        compose.runOnIdle { vm = ServerExploreViewModel(repository) }
        compose.setContent {
            MaterialTheme {
                ServerExploreContent(
                    query = query,
                    active = true,
                    isFavoriteSong = { false },
                    favoriteActionEnabled = false,
                    songActions = { _, _, _ -> noOpSongActions() },
                    onPlaySongs = onPlaySongs,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    vm = vm
                )
            }
        }
    }

    private fun noOpSongActions(): ExploreSongRowActions = ExploreSongRowActions(
        onClick = {}, onPlayNow = {}, onPlayNext = {}, onAddToQueueEnd = {},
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
}
