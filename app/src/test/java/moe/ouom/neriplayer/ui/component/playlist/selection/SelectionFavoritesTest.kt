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
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect
import moe.ouom.neriplayer.ui.feedback.AppFeedbackRule
import moe.ouom.neriplayer.ui.feedback.latestToast
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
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
    private val playlists = MutableStateFlow(emptyList<LocalPlaylist>())
    private var marks = 0L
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
        val added = writes(songs[0], songs[3])
        undoTakesOut(added)

        assertTrue(favorite(songs[0], songs[1], songs[3]))
        favoritesAre(songs[1], *added.toTypedArray())
        notice(application.resources.getQuantityString(R.plurals.selection_favorite_done, 2, 2))
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_undo)).performClick()

        notice(application.getString(CoreCommonR.string.favorite_removed))
        runBlocking { verify(repository).undoAddedSongs(FAVORITES, added) }
    }

    @Test
    fun `versions of the same song that become one favorite are counted once`() {
        favoritesAre()
        // 两个本地文件都对应到网易云的同一首歌
        val versions = songs.take(2).map { song ->
            val file = "/music/${song.id}.mp3"
            song.copy(
                album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, mediaUri = file, localFilePath = file,
                matchedLyricSource = MusicPlatform.CLOUD_MUSIC, matchedSongId = "42"
            )
        }
        writes(versions[0], versions[1], songs[2])

        assertTrue(favorite(versions[0], versions[1], songs[2]))

        notice(application.resources.getQuantityString(R.plurals.selection_favorite_done, 2, 2))
    }

    @Test
    fun `undo takes nothing out and says nothing when only later favorites are left`() {
        favoritesAre()
        val added = writes(songs[0])
        undoTakesOut(added, any = false)
        favorite(songs[0])
        favoritesAre(marked(songs[0]))

        composeRule.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_undo)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(application.getString(CoreCommonR.string.favorite_removed)).assertDoesNotExist()
        runBlocking { verify(repository, never()).removeSongsFromPlaylistByIdentity(anyLong(), anyList()) }
    }

    @Test
    fun `two batches of the same size can both be taken back`() {
        favoritesAre()
        val batches = listOf(writes(songs[0]), writes(songs[1])).onEach { undoTakesOut(it) }
        runBlocking { songs.take(2).forEach { favoriteSongs(application, repository, listOf(it)) } }
        favoritesAre(*batches.flatten().toTypedArray())

        repeat(2) {
            notice(application.resources.getQuantityString(R.plurals.selection_favorite_done, 1, 1))
            composeRule.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_undo)).performClick()
            composeRule.waitForIdle()
        }

        runBlocking { batches.forEach { verify(repository).undoAddedSongs(FAVORITES, it) } }
    }

    @Test
    fun `songs that are all favorites already are told so`() {
        favoritesAre(songs[0], songs[1])
        runBlocking { `when`(repository.addSongsToPlaylistWithResult(FAVORITES, emptyList())).thenReturn(LocalPlaylistSongAddResult(emptyList())) }

        assertTrue("nothing is left to do", favorite(songs[1], songs[0]))

        notice(application.getString(R.string.selection_favorite_already))
    }

    @Test
    fun `a write that fails is reported`() {
        favoritesAre()
        runBlocking { doAnswer { throw IOException("disk full") }.`when`(repository).addSongsToPlaylistWithResult(FAVORITES, songs.take(1)) }

        assertFalse(favorite(songs[0]))

        assertEquals("above a sheet that is still open", application.getString(CoreCommonR.string.server_action_failed), latestToast())
    }

    @Test
    fun `playlists that cannot be read are reported instead of dropping the songs`() {
        runBlocking { `when`(repository.awaitInitialized()).thenReturn(false) }

        assertFalse(favorite(songs[0]))

        assertEquals(application.getString(CoreCommonR.string.server_action_failed), latestToast())
    }

    private fun favoritesAre(vararg saved: SongItem) {
        playlists.value = listOf(LocalPlaylist(FAVORITES, "Favorites", saved.toMutableList()))
        `when`(repository.playlists).thenReturn(playlists)
        runBlocking { `when`(repository.awaitInitialized()).thenReturn(true) }
    }

    /** 仓库收下这几首，返回存进去的样子 */
    private fun writes(vararg missing: SongItem): List<SongItem> = missing.map(::marked).also { stored ->
        runBlocking { `when`(repository.addSongsToPlaylistWithResult(FAVORITES, missing.toList())).thenReturn(LocalPlaylistSongAddResult(stored)) }
    }

    private fun undoTakesOut(added: List<SongItem>, any: Boolean = true) =
        runBlocking { `when`(repository.undoAddedSongs(FAVORITES, added)).thenReturn(any) }

    /** 每次收藏仓库都会写上一个新的标记 */
    private fun marked(song: SongItem) = song.copy(syncMembershipTokens = listOf(SyncCausalToken("phone", ++marks)))

    private fun favorite(vararg chosen: SongItem): Boolean =
        runBlocking { favoriteSongs(application, repository, chosen.toList()) }.also { composeRule.waitForIdle() }

    private fun notice(text: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text).assertIsDisplayed()
    }

    private companion object {
        const val FAVORITES = FavoritesPlaylist.SYSTEM_ID
    }
}
