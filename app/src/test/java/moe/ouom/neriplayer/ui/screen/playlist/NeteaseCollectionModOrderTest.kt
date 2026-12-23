package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionDetailUiState
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.ui.screen.mod.list.FakeListMods
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NeteaseCollectionModOrderTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val tracks = List(3) { SongItem(it + 1L, "Track $it", "Artist", "Netease Album", 0L, 200_000L, null) }

    @Before
    fun setUp() {
        val application = context as Application
        application.applicationInfo.processName = Application.getProcessName()
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads, covers = AndroidLocalMediaCovers, crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
        )
    }

    @Test
    fun `an album is arranged by mods while its favorite keeps what the platform sent`() {
        val favorites = FavoritePlaylistRepository.getInstance(context)
        runBlocking { favorites.addFavorite(id = 11L, name = "Album", coverUrl = null, trackCount = 1, source = "neteaseAlbum", songs = tracks.take(1)) }
        val mods = FakeListMods { items, _ -> items.drop(1).map { it.copy(name = "Shown ${it.id}") } }
        val state = NeteaseCollectionDetailUiState(loading = false, header = NeteaseCollectionHeader(11L, true, "Album", "", 0L, 3), tracks = tracks)
        compose.setContent {
            mods.Provide { MaterialTheme { DetailScreen(loaded = state, playlistId = 11L, playlistSource = "neteaseAlbum", onRetry = {}) } }
        }

        compose.waitUntil(5_000L) { compose.onAllNodesWithText("Shown 2").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("netease/album-11"), mods.asked.distinct())
        compose.waitUntil(5_000L) { favorites.getFavorite(11L, "neteaseAlbum")?.songs?.size == 3 }
        compose.waitForIdle()
        assertEquals(tracks.map { it.name }, favorites.getFavorite(11L, "neteaseAlbum")?.songs?.map { it.name })
    }
}
