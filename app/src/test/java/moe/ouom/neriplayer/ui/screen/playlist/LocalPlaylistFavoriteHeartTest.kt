package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.component.song.FavoriteHeartLook
import moe.ouom.neriplayer.ui.component.song.LocalFavoriteHeartLook
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalPlaylistDetailViewModel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class, qualifiers = "w430dp-h920dp-mdpi")
class LocalPlaylistFavoriteHeartTest {
    @get:Rule val compose = createComposeRule()
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val liked = SongItem(
        id = 1L, name = "Alpha", artist = "Artist", album = "Album", albumId = 1L,
        durationMs = 100_000L, coverUrl = null, channelId = "netease", audioId = "1"
    )
    private val other = liked.copy(id = 2L, name = "Beta", audioId = "2")
    private val favorites = LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "Favorites", mutableListOf(liked))
    private val mix = LocalPlaylist(77L, "Mix", mutableListOf(liked, other))

    @Test
    fun `the favorites playlist does not repeat a heart on every song`() {
        open(favorites)
        compose.onNodeWithText("Alpha").assertExists()
        hearts(0)
    }

    @Test
    fun `any other playlist marks the songs that are favorites`() {
        open(mix)
        compose.onNodeWithText("Beta").assertExists()
        hearts(1)
    }

    private fun hearts(count: Int) {
        val label = application.getString(CoreCommonR.string.favorite_added)
        compose.onAllNodesWithContentDescription(label, useUnmergedTree = true).assertCountEquals(count)
    }

    private fun open(playlist: LocalPlaylist) {
        startTestContainer(application)
        // JVM 上没有 AndroidKeyStore，真实的歌单仓库会拒绝写入
        val repository = mock(LocalPlaylistRepository::class.java)
        `when`(repository.playlists).thenReturn(MutableStateFlow(listOf(favorites, mix)))
        `when`(repository.initializationReadyFlow).thenReturn(MutableStateFlow(true))
        runBlocking { `when`(repository.awaitInitialized()).thenReturn(true) }
        val factory = viewModelFactory { initializer { LocalPlaylistDetailViewModel(application) { repository } } }
        compose.setContent {
            viewModel<LocalPlaylistDetailViewModel>(factory = factory)
            // 页面从全局的歌单仓库读本机收藏，测试里那份是空的，所以用网易云的收藏来点亮红心
            CompositionLocalProvider(LocalFavoriteHeartLook provides FavoriteHeartLook(neteaseIds = setOf(liked.id))) {
                MaterialTheme { LocalPlaylistDetailScreen(playlist.id, onBack = {}, offlineMode = true) }
            }
        }
    }
}
