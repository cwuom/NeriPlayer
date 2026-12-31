package moe.ouom.neriplayer.ui.screen.playlist.lyrics

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.lyrics.LyricHit
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.lyrics.search.LyricExcerpt
import moe.ouom.neriplayer.testing.emptyPlayHistory
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalPlaylistDetailViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 本地歌单的页面自己会恢复上次的滚动位置，不能把定位到的歌又滚走 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class, qualifiers = "w430dp-h920dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalPlaylistLyricSearchTest {
    @get:Rule val compose = createComposeRule()
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val playlist = LocalPlaylist(id = 77L, name = "Lyric search", songs = MutableList(80) { song(it + 1) })
    private val played = mutableListOf<Pair<Int, String>>()
    private val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    @Before
    fun preparePlaylist() {
        startTestContainer(application)
        emptyPlayHistory()
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads, covers = AndroidLocalMediaCovers, crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
        )
        // JVM 上没有 AndroidKeyStore，真实的歌单仓库会拒绝写入
        val repository = mock(LocalPlaylistRepository::class.java)
        `when`(repository.playlists).thenReturn(MutableStateFlow(listOf(playlist)))
        `when`(repository.initializationReadyFlow).thenReturn(MutableStateFlow(true))
        runBlocking { `when`(repository.awaitInitialized()).thenReturn(true) }
        val viewModel = LocalPlaylistDetailViewModel(application, { null }, {}) { repository }
        ViewModelProvider.create(owner, viewModelFactory { initializer { viewModel } })[LocalPlaylistDetailViewModel::class]
    }

    @After
    fun clearViewModel() {
        compose.runOnIdle { owner.viewModelStore.clear() }
        emptyPlayHistory()
    }

    @Test
    fun `a line of lyrics finds the song and the whole playlist is played from it`() {
        show(LyricLocator())
        compose.waitUntil(WAIT_MS) { isShown("Song 80") || isShown("Song 1") }
        compose.onNodeWithContentDescription(application.getString(CoreCommonR.string.cd_search_songs)).performClick()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("drift past 41")

        compose.waitUntil(WAIT_MS) { isShown("Song 41") && isShown("Paper boats drift past 41") }
        compose.onNodeWithText("Song 41").performClick()

        compose.runOnIdle { assertEquals(listOf(80 to "Song 41"), played) }
    }

    @Test
    fun `the song from a lyric result is scrolled to and stays there`() {
        val locator = LyricLocator()
        val target = playlist.songs.first { it.name == "Song 41" }
        val hit = LyricHit(target, emptyList(), LyricExcerpt("Paper boats drift past 41", 6, 11))
        locator.locate(LyricPlace(playlist.name, LyricPlace.LOCAL, playlist.id), hit)
        // 打开歌单时本来会滚到上次放的那首
        AppContainer.playHistoryRepo.record(playlist.songs.first { it.name == "Song 20" })

        show(locator)

        compose.waitUntil(WAIT_MS) { isShown("Song 41") && isShown("Paper boats drift past 41") }
        compose.mainClock.advanceTimeBy(2_000L)
        compose.waitForIdle()
        assertTrue(isShown("Song 41"))
        assertFalse(isShown("Song 1"))
        assertFalse(isShown("Song 20"))
        assertFalse(isShown("Song 80"))
    }

    private fun show(locator: LyricLocator) = compose.setContent {
        CompositionLocalProvider(LocalLyricLocator provides locator, LocalViewModelStoreOwner provides owner) {
            MaterialTheme {
                LocalPlaylistDetailScreen(
                    playlistId = playlist.id, onBack = {}, offlineMode = true,
                    onSongClick = { songs, index -> played += songs.size to songs[index].name }
                )
            }
        }
    }

    private fun isShown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun song(number: Int) = SongItem(
        id = 7_000L + number, name = "Song $number", artist = "Artist", album = "Album", albumId = 0L, durationMs = 200_000L, coverUrl = null,
        matchedLyric = "[00:01.00]Paper boats drift past $number"
    )

    private companion object {
        const val WAIT_MS = 20_000L
    }
}
