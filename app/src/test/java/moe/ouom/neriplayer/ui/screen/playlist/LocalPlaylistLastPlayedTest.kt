package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.testing.emptyPlayHistory
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.mod.list.FakeListMods
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalPlaylistDetailViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.annotation.Config

/** 模组答得慢时，页面先按原来的顺序显示，上次放的那首就在眼前。答完以后它被排到了后面 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h1200dp")
class LocalPlaylistLastPlayedTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val songs = List(60) { SongItem(8_820_000L + it, "第 $it 首", "歌手", "专辑", 1L, 200_000L, null) }
    private val playlist = LocalPlaylist(id = 8_820L, name = "要整理的歌单", songs = songs.toMutableList())

    /** JVM 上没有 AndroidKeyStore，真实的歌单仓库写不进去，页面的数据从这里给 */
    private val page = object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
        override val viewModelStore = ViewModelStore()
        override val defaultViewModelProviderFactory = viewModelFactory {
            initializer {
                val library = mock(LocalPlaylistRepository::class.java)
                `when`(library.playlists).thenReturn(MutableStateFlow(listOf(playlist)))
                `when`(library.initializationReadyFlow).thenReturn(MutableStateFlow(true))
                runBlocking { `when`(library.awaitInitialized()).thenReturn(true) }
                LocalPlaylistDetailViewModel(context, libraryRefresh = { null }, requestEnterSync = {}) { library }
            }
        }
    }

    @Before
    fun seed() {
        startTestContainer(context)
        emptyPlayHistory().record(songs[1])
    }

    @After
    fun clean() {
        rule.runOnIdle { page.viewModelStore.clear() }
        emptyPlayHistory()
    }

    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun thePageFollowsTheLastSongToWhereAModPutsIt() {
        val answer = CountDownLatch(1)
        val mods = FakeListMods { items, _ -> answer.await(20, TimeUnit.SECONDS); items.drop(30) + items.take(30) }
        rule.setContent {
            mods.Provide {
                MaterialTheme {
                    CompositionLocalProvider(LocalViewModelStoreOwner provides page) {
                        LocalPlaylistDetailScreen(playlist.id, onBack = {}, onDeleted = {}, offlineMode = true)
                    }
                }
            }
        }
        rule.waitUntil("the last song is marked", 10_000) {
            mods.asked.isNotEmpty() && shown(context.getString(CoreCommonR.string.playlist_last_played)) == 1
        }
        rule.waitForIdle()
        assertEquals("the page has not moved", 1, shown("第 0 首"))

        answer.countDown()
        rule.waitUntil("the last song is the first row", 10_000) { shown("第 0 首") == 0 && shown("第 1 首") == 1 }
    }
}
