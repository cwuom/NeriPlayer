package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.testing.emptyPlayHistory
import moe.ouom.neriplayer.testing.startTestContainer
import moe.ouom.neriplayer.ui.screen.mod.list.FakeListMods
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 模组答得慢时，页面先按原来的顺序显示，上次放的那首就在眼前。答完以后它被排到了后面 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h1200dp")
class LocalPlaylistLastPlayedTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val library by lazy { LocalPlaylistRepository.getInstance(context) }
    private val songs = List(60) { SongItem(8_820_000L + it, "第 $it 首", "歌手", "专辑", 1L, 200_000L, null) }
    private var playlistId = 0L

    @Before
    fun seed() {
        startTestContainer(context)
        runBlocking {
            check(library.awaitInitialized())
            playlistId = library.createPlaylistWithPreparedSongs("要整理的歌单", songs).id
        }
        emptyPlayHistory().record(songs[1])
    }

    @After
    fun clean() = runBlocking<Unit> {
        library.deletePlaylist(playlistId)
        emptyPlayHistory()
    }

    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun thePageFollowsTheLastSongToWhereAModPutsIt() {
        val answer = CountDownLatch(1)
        val mods = FakeListMods { items, _ -> answer.await(20, TimeUnit.SECONDS); items.drop(30) + items.take(30) }
        rule.setContent {
            mods.Provide { MaterialTheme { LocalPlaylistDetailScreen(playlistId, onBack = {}, onDeleted = {}, offlineMode = true) } }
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
