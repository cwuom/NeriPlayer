package moe.ouom.neriplayer.ui.component.playlist.selection

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect
import moe.ouom.neriplayer.ui.feedback.AppFeedbackRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class SelectionFavoritesTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AppFeedbackRule()).around(composeRule)

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val songs = List(4) { SongItem(it + 1L, "Song $it", "Artist", "Album", 1L, 1_000L, null) }
    private val repository = mock(LocalPlaylistRepository::class.java)

    @Before
    fun showNotices() = composeRule.setContent {
        val host = remember { SnackbarHostState() }
        AppFeedbackHostEffect(host)
        MaterialTheme { SnackbarHost(host) }
    }

    @Test
    fun `only songs that are not favorites yet are added and undo takes just those back`() {
        favoritesAre(songs[1])
        val missing = listOf(songs[0], songs[3])
        runBlocking { `when`(repository.addSongsToPlaylistWithResult(FAVORITES, missing)).thenReturn(LocalPlaylistSongAddResult(missing)) }

        favorite(songs[0], songs[1], songs[3])
        notice(application.resources.getQuantityString(R.plurals.selection_favorite_done, 2, 2))
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_undo)).performClick()

        notice(application.getString(CoreCommonR.string.favorite_removed))
        runBlocking { verify(repository).removeSongsFromPlaylistByIdentity(FAVORITES, missing) }
    }

    @Test
    fun `two batches of the same size can both be taken back`() {
        favoritesAre()
        val batches = listOf(songs.take(1), songs.drop(1).take(1))
        runBlocking {
            batches.forEach { `when`(repository.addSongsToPlaylistWithResult(FAVORITES, it)).thenReturn(LocalPlaylistSongAddResult(it)) }
            batches.forEach { favoriteSongs(application, repository, it) }
        }

        repeat(2) {
            notice(application.resources.getQuantityString(R.plurals.selection_favorite_done, 1, 1))
            composeRule.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_undo)).performClick()
            composeRule.waitForIdle()
        }

        runBlocking { batches.forEach { verify(repository).removeSongsFromPlaylistByIdentity(FAVORITES, it) } }
    }

    @Test
    fun `songs that are all favorites already are told so`() {
        favoritesAre(songs[0], songs[1])
        runBlocking { `when`(repository.addSongsToPlaylistWithResult(FAVORITES, emptyList())).thenReturn(LocalPlaylistSongAddResult(emptyList())) }

        favorite(songs[1], songs[0])

        notice(application.getString(R.string.selection_favorite_already))
    }

    @Test
    fun `a write that fails is reported`() {
        favoritesAre()
        runBlocking { doAnswer { throw IOException("disk full") }.`when`(repository).addSongsToPlaylistWithResult(FAVORITES, songs.take(1)) }

        favorite(songs[0])

        notice(application.getString(CoreCommonR.string.server_action_failed))
    }

    @Test
    fun `playlists that cannot be read are reported instead of dropping the songs`() {
        runBlocking { `when`(repository.awaitInitialized()).thenReturn(false) }

        favorite(songs[0])

        notice(application.getString(CoreCommonR.string.server_action_failed))
    }

    private fun favoritesAre(vararg saved: SongItem) {
        `when`(repository.playlists).thenReturn(MutableStateFlow(listOf(LocalPlaylist(FAVORITES, "Favorites", saved.toMutableList()))))
        runBlocking { `when`(repository.awaitInitialized()).thenReturn(true) }
    }

    private fun favorite(vararg chosen: SongItem) {
        runBlocking { favoriteSongs(application, repository, chosen.toList()) }
        composeRule.waitForIdle()
    }

    private fun notice(text: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text).assertIsDisplayed()
    }

    private companion object {
        const val FAVORITES = FavoritesPlaylist.SYSTEM_ID
    }
}
