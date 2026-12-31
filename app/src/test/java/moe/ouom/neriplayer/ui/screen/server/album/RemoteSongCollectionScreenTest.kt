package moe.ouom.neriplayer.ui.screen.server.album

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableSharedFlow
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommand
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.ui.screen.mod.list.FakeListMods
import moe.ouom.neriplayer.ui.screen.playlist.detail.LastPlayedSong
import moe.ouom.neriplayer.ui.screen.playlist.playlistPlayLabelRes
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h1200dp")
class RemoteSongCollectionScreenTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val songs = List(3) { SongItem(it + 1L, "歌曲 $it", "歌手", "专辑", 0L, 200_000L, null, channelId = "a.b", audioId = "$it") }
    private val played = ArrayList<Int>()
    private val commands = MutableSharedFlow<PlaybackCommand>(extraBufferCapacity = 8)

    private fun command(type: String, source: PlaybackCommandSource = PlaybackCommandSource.LOCAL) = commands.tryEmit(PlaybackCommand(type, source))

    private fun show(description: String, onRemove: ((List<SongItem>, () -> Unit) -> Unit)? = null) {
        val page = RemoteSongCollection(
            "mod-album:a.b:1", "叶惠美", "", null, songs, loading = false, error = null, onRetry = {},
            about = RemoteCollectionAbout(emptyList(), description), onRemove = onRemove
        )
        rule.setContent {
            FakeListMods { items, _ -> items }.Provide { MaterialTheme { RemoteSongCollectionScreen(page, {}, { _, index -> played += index }, false) } }
        }
        rule.waitForIdle()
    }

    private fun tap(description: Int) = rule.onNodeWithContentDescription(context.getString(description)).performClick()

    /** 每首歌后面也有同名的按钮，最上面的才是顶栏那个 */
    private fun openMenu() {
        val buttons = rule.onAllNodesWithContentDescription(context.getString(CoreCommonR.string.cd_more_actions))
        val tops = buttons.fetchSemanticsNodes().map { it.boundsInRoot.top }
        buttons[tops.indexOf(tops.min())].performClick()
        rule.waitForIdle()
    }

    private fun shown(text: String) = rule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun theDescriptionWaitsInTheMenu() {
        show(" 第四张专辑 \n")
        assertEquals("the songs come first", 0, shown("第四张专辑"))
        openMenu()
        rule.onNodeWithText("详情", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("第四张专辑", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("the menu is closed", 0, shown("详情"))
    }

    @Test
    fun withoutADescriptionThereIsNothingToOpen() {
        show(" ")
        openMenu()
        rule.onNodeWithText(context.getString(CoreCommonR.string.download_manager), useUnmergedTree = true).assertExists()
        assertEquals(0, shown("详情"))
    }

    /** 模组答得慢，页面先按原来的顺序显示，上次放的那首就在眼前。答完以后它被排到了后面 */
    @Test
    fun thePageFollowsTheLastSongToWhereAModPutsIt() {
        val answer = CountDownLatch(1)
        val mods = FakeListMods { items, _ -> answer.await(10, TimeUnit.SECONDS); items.drop(30) + items.take(30) }
        val many = List(60) { songs[0].copy(id = 100L + it, name = "第 $it 首", audioId = "$it") }
        val page = RemoteSongCollection(
            "netease-podcast:1", "播客", "", null, many, loading = false, error = null, onRetry = {},
            lastPlayed = LastPlayedSong(many[1].stableKey(), hint = null)
        )
        rule.setContent { mods.Provide { MaterialTheme { RemoteSongCollectionScreen(page, {}, { _, _ -> }, false) } } }
        rule.waitUntil(5_000) { mods.asked.size == 1 }
        rule.waitForIdle()
        rule.onNodeWithText("第 1 首", useUnmergedTree = true).assertIsDisplayed()

        answer.countDown()
        rule.waitUntil("the last song is the first row", 5_000) { shown("第 0 首") == 0 && shown("第 1 首") == 1 }
    }

    /** 两页的播客：点了播放以后才给第二页。返回放出来的队列 */
    private fun playPagedPodcast(mods: FakeListMods): List<List<SongItem>> {
        val queues = ArrayList<List<SongItem>>()
        val page = mutableStateOf<RemoteSongCollection?>(null)
        fun collection(songs: List<SongItem>, onLoadMore: (() -> Unit)?) = RemoteSongCollection(
            "netease-podcast:1", "播客", "", null, songs, loading = false, error = null, onRetry = {}, onLoadMore = onLoadMore, playsWhole = true
        )
        // 屏幕很高，滚到底的那一项也会来取
        var pressed = false
        page.value = collection(songs.take(2)) { if (pressed) page.value = collection(songs, onLoadMore = null) }
        rule.setContent {
            mods.Provide { MaterialTheme { RemoteSongCollectionScreen(page.value!!, {}, { queue, _ -> queues += queue }, false) } }
        }
        rule.waitUntil(5_000) { mods.asked.size == 1 }
        rule.waitForIdle()
        pressed = true
        rule.onNodeWithText(context.getString(playlistPlayLabelRes(shuffleEnabled = false))).performClick()
        rule.waitUntil(5_000) { mods.asked.size == 2 }
        rule.waitForIdle()
        return queues
    }

    @Test
    fun playingAllWaitsUntilAModHasArrangedTheLastPage() {
        val answer = CountDownLatch(1)
        val queues = playPagedPodcast(FakeListMods { items, _ ->
            if (items.size == songs.size) answer.await(10, TimeUnit.SECONDS)
            items.reversed()
        })
        assertEquals("the last page is not in the list yet", 0, queues.size)

        answer.countDown()
        rule.waitUntil(5_000) { queues.isNotEmpty() }
        assertEquals(songs.reversed().map { it.id }, queues.single().map { it.id })
    }

    @Test
    fun playingAllAlsoWaitsWhenTheLastPageIsAlreadyHere() {
        val answer = CountDownLatch(1)
        val queues = ArrayList<List<SongItem>>()
        val mods = FakeListMods { items, _ ->
            if (items.size == songs.size) answer.await(10, TimeUnit.SECONDS)
            items.reversed()
        }
        fun collection(songs: List<SongItem>) = RemoteSongCollection(
            "netease-podcast:1", "播客", "", null, songs, loading = false, error = null, onRetry = {}, playsWhole = true
        )
        val page = mutableStateOf(collection(songs.take(2)))
        rule.setContent {
            mods.Provide { MaterialTheme { RemoteSongCollectionScreen(page.value, {}, { queue, _ -> queues += queue }, false) } }
        }
        rule.waitUntil(5_000) { mods.asked.size == 1 }
        rule.waitForIdle()
        page.value = collection(songs)
        rule.waitForIdle()
        rule.waitUntil(5_000) { mods.asked.size == 2 }
        rule.onNodeWithText(context.getString(playlistPlayLabelRes(shuffleEnabled = false))).performClick()
        rule.waitForIdle()
        assertEquals("the mod has not answered for the whole list", 0, queues.size)

        answer.countDown()
        rule.waitUntil(5_000) { queues.isNotEmpty() }
        assertEquals(songs.reversed().map { it.id }, queues.single().map { it.id })
    }

    /** 等着取完一个列表的时候，在别的页面放了别的歌 */
    @Test
    fun playingAllGivesUpWhenSomethingElseIsPlayed() {
        fun collection(onLoadMore: (() -> Unit)?) = RemoteSongCollection(
            "netease-podcast:1", "播客", "", null, songs, loading = false, error = null, onRetry = {}, onLoadMore = onLoadMore, playsWhole = true
        )
        val page = mutableStateOf(collection {})
        val queue = mutableStateOf(songs.take(1))
        lateinit var playAll: CollectionPlayAll
        rule.setContent {
            playAll = rememberCollectionPlayAll(page.value, ready = true, queue = queue.value, commands = commands, onFailed = {}) { played += 0 }
        }
        rule.runOnIdle { playAll.start(false) }
        queue.value = songs.take(1).map { it.copy(name = "补全以后的名字") }
        rule.runOnIdle { assertEquals("the same song is still playing", true, playAll.busy) }

        queue.value = songs.takeLast(1)
        rule.runOnIdle { assertEquals(false, playAll.busy) }
        page.value = collection(onLoadMore = null)
        rule.runOnIdle { assertEquals(emptyList<Int>(), played) }

        rule.runOnIdle { playAll.start(false) }
        rule.runOnIdle { assertEquals("the button still works", listOf(0), played) }
    }

    /** 漫游电台自己往后补歌，不是用户放了别的 */
    @Test
    fun playingAllIsNotCalledOffWhenTheQueueOnlyGrows() {
        val queue = mutableStateOf(songs.take(1))
        lateinit var playAll: CollectionPlayAll
        val page = RemoteSongCollection(
            "netease-podcast:1", "播客", "", null, songs, loading = false, error = null, onRetry = {}, onLoadMore = {}, playsWhole = true
        )
        rule.setContent {
            playAll = rememberCollectionPlayAll(page, ready = true, queue = queue.value, commands = commands, onFailed = {}) { played += 0 }
        }
        rule.runOnIdle { playAll.start(false) }
        queue.value = songs
        rule.runOnIdle { assertEquals("the station only added songs", true, playAll.busy) }

        rule.runOnIdle { playAll.cancel() }
        queue.value = emptyList()
        rule.runOnIdle { playAll.start(false) }
        rule.runOnIdle { assertEquals(true, playAll.busy) }
        queue.value = songs
        rule.runOnIdle { assertEquals("something was played into an empty queue", false, playAll.busy) }
    }

    /** 队列里还是那些歌，只是用户点了其中一首 */
    @Test
    fun playingAllGivesUpWhenASongIsChosenFromTheQueue() {
        lateinit var playAll: CollectionPlayAll
        val page = RemoteSongCollection(
            "netease-podcast:1", "播客", "", null, songs, loading = false, error = null, onRetry = {}, onLoadMore = {}, playsWhole = true
        )
        rule.setContent {
            playAll = rememberCollectionPlayAll(page, ready = true, queue = songs, commands = commands, onFailed = {}) { played += 0 }
        }
        rule.runOnIdle { playAll.start(false) }
        rule.runOnIdle { command("NEXT") }
        rule.runOnIdle { command("PLAY_FROM_QUEUE", PlaybackCommandSource.REMOTE_SYNC) }
        rule.runOnIdle { assertEquals("the queue only moved on", true, playAll.busy) }

        rule.runOnIdle { command("PLAY_FROM_QUEUE") }
        rule.runOnIdle { assertEquals(false, playAll.busy) }

        rule.runOnIdle { playAll.start(false) }
        rule.runOnIdle { assertEquals("an earlier choice does not count again", true, playAll.busy) }
        assertEquals(emptyList<Int>(), played)
    }

    @Test
    fun playingAllStartsWhenAModLeavesTheListAsItWas() {
        val queues = playPagedPodcast(FakeListMods { items, _ -> items.take(1) })
        rule.waitUntil(5_000) { queues.isNotEmpty() }
        assertEquals(listOf(songs.first().id), queues.single().map { it.id })
    }

    @Test
    fun songsAreChosenWithTheButtonAboveThem() {
        show("")
        tap(CoreCommonR.string.playlist_multi_select)
        rule.onNodeWithText("歌曲 1", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals("a tap chooses the song", emptyList<Int>(), played)
        assertEquals(1, shown(context.resources.getQuantityString(AppR.plurals.common_selected_count, 1, 1)))
        assertEquals("the chosen song can be queued", 1, shown(context.getString(AppR.string.selection_queue_next)))
        tap(CoreCommonR.string.cd_exit_select)
        rule.waitForIdle()
        assertEquals("the tray leaves with the selection", 0, shown(context.getString(AppR.string.selection_queue_next)))
        rule.onNodeWithText("歌曲 1", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals(1, played.size)
    }

    @Test
    fun chosenSongsLeaveAListThatCanBeChangedOnceTheUserAgrees() {
        var agreed: (() -> Unit)? = null
        val removed = ArrayList<List<SongItem>>()
        show("", onRemove = { songs, onAgreed -> removed += songs; agreed = onAgreed })
        tap(CoreCommonR.string.playlist_multi_select)
        for (index in listOf(2, 0)) rule.onNodeWithText("歌曲 $index", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        tap(CoreCommonR.string.mod_removal_confirm)
        rule.waitForIdle()
        assertEquals("in the order of the page", listOf(listOf(songs[0], songs[2])), removed)
        assertEquals("the songs stay chosen until then", 1, shown(context.getString(AppR.string.selection_queue_next)))
        rule.runOnIdle { agreed!!.invoke() }
        rule.waitForIdle()
        assertEquals(0, shown(context.getString(AppR.string.selection_queue_next)))
    }
}
