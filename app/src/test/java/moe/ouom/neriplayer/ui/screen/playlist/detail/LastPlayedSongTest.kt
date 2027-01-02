package moe.ouom.neriplayer.ui.screen.playlist.detail

import android.app.Application
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.biliVideoNumberOrNull
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.testing.emptyPlayHistory
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import moe.ouom.neriplayer.util.format.formatDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 一屏十行，每行 50dp，歌曲前面有一项页头 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h900dp-mdpi")
class LastPlayedSongTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val songs = List(60) { song(it) }
    private var shown by mutableStateOf(songs)
    private var last by mutableStateOf<LastPlayedSong?>(null)
    private var list by mutableStateOf(LazyListState())
    private var searching by mutableStateOf(false)
    private var locating by mutableStateOf(false)
    private var refreshing by mutableStateOf(false)
    private var visit by mutableIntStateOf(1)
    private var open by mutableStateOf(true)
    private val current = MutableStateFlow<SongItem?>(null)

    private fun song(index: Int, minutes: Long = 3) =
        SongItem(8_810_001L + index, "Song $index", "Artist $index", "Album", 1L, minutes * 60_000L, null)

    private fun played(index: Int, checked: Boolean = true) =
        LastPlayedSong(songs[index].stableKey(), "Last played", checked)

    /** [open] 为假时去了别的页面，这一页存下的状态还在 */
    private fun page(restoration: StateRestorationTester? = null, lastPlayed: @Composable () -> LastPlayedSong? = { last }) {
        val content: @Composable () -> Unit = {
            val pages = rememberSaveableStateHolder()
            if (open) pages.SaveableStateProvider("page") {
                AutoScrollToLastPlayedOnce(
                    list, lastPlayed(), shown, itemsBefore = 1, scrollKey = "page $visit",
                    searching = searching, locating = locating, refreshing = refreshing, currentSong = current
                )
                LazyColumn(Modifier.testTag("list").fillMaxWidth().height(500.dp), list, contentPadding = PaddingValues(bottom = 100.dp)) {
                    item { Box(Modifier.height(50.dp)) }
                    itemsIndexed(shown, key = { _, song -> song.id }) { _, song -> Text(song.name, Modifier.height(50.dp)) }
                }
            }
        }
        restoration?.setContent(content) ?: rule.setContent(content)
        rule.waitForIdle()
    }

    private fun firstShown() = rule.runOnIdle { list.firstVisibleItemIndex }

    @Test
    fun `the page opens with the last song as the first row`() {
        page()
        assertEquals("nothing is known yet", 0, firstShown())
        last = played(30)
        assertEquals("song 30 is the first row", 31, firstShown())
        rule.onNodeWithText("Song 30").assertIsDisplayed()

        last = played(50)
        assertEquals("only once", 31, firstShown())
    }

    @Test
    fun `it waits for a song that loads later`() {
        shown = songs.take(5)
        last = played(30)
        page()
        assertEquals(0, firstShown())
        shown = songs
        assertEquals(31, firstShown())
    }

    /** 存下的旧列表里没有最近放的那首。先按旧的跳，新的到了再改过来 */
    @Test
    fun `a saved list is shown at once and the fresh one corrects it`() {
        refreshing = true
        shown = songs.filterIndexed { index, _ -> index != 12 }
        last = played(30)
        page()
        assertEquals("song 30 from the saved list", 30, firstShown())

        rule.runOnIdle { shown = songs; refreshing = false; last = played(30, checked = false) }
        assertEquals("song 12 came in above, song 30 is still the first row", 31, firstShown())
        rule.runOnIdle { last = played(12) }
        assertEquals("but song 12 was played later", 13, firstShown())
        rule.runOnIdle { last = played(50) }
        assertEquals("the fresh list counts once", 13, firstShown())
    }

    @Test
    fun `the fresh list keeps the place when the last song is the same`() {
        refreshing = true
        shown = songs.drop(5)
        last = played(30)
        page()
        assertEquals(26, firstShown())
        rule.runOnIdle { shown = songs; refreshing = false }
        assertEquals("five songs came in above", 31, firstShown())
    }

    @Test
    fun `a list touched while the fresh one loads is left alone`() {
        openSavedListAndSwipe()
        val place = firstShown()
        assertTrue("further down", place > 31)
        rule.runOnIdle { refreshing = false; last = played(50) }
        assertEquals(place, firstShown())
    }

    @Test
    fun `also when it was brought back to the top`() {
        openSavedListAndSwipe()
        rule.runOnIdle { runBlocking { list.scrollToItem(0) } }
        rule.runOnIdle { refreshing = false; last = played(50) }
        assertEquals(0, firstShown())
    }

    /** 滑的时候还不知道上次放的是哪首，知道时手指早就离开、列表也回到了顶上 */
    @Test
    fun `a list touched before the last song is known is left alone`() {
        page()
        rule.onNodeWithTag("list").performTouchInput { swipeUp(durationMillis = 400) }
        rule.waitForIdle()
        assertTrue("moved", firstShown() > 0)
        rule.runOnIdle { runBlocking { list.scrollToItem(0) } }
        rule.runOnIdle { last = played(30) }
        assertEquals(0, firstShown())
    }

    /** 历史要等一会儿才记下点的歌，新的列表可能先到，查出来的就还是更早放过的 */
    @Test
    fun `a song tapped while the fresh list loads ends the jump`() {
        current.value = songs[30]
        refreshing = true
        last = played(30)
        page()
        assertEquals(31, firstShown())
        rule.runOnIdle { current.value = songs[33] }
        rule.runOnIdle { refreshing = false; last = played(50) }
        assertEquals(31, firstShown())
    }

    /** App 刚启动就进了歌单，播放器这时才恢复出上次那首 */
    @Test
    fun `a song brought back at startup was not tapped`() {
        page()
        rule.runOnIdle { current.value = songs[30] }
        rule.runOnIdle { last = played(30) }
        assertEquals(31, firstShown())
    }

    @Test
    fun `also when it was tapped on another page`() {
        current.value = songs[30]
        refreshing = true
        page()
        rule.runOnIdle { open = false }
        rule.runOnIdle { current.value = songs[33] }
        rule.runOnIdle { open = true }
        rule.runOnIdle { refreshing = false; last = played(50) }
        assertEquals(0, firstShown())
    }

    /** 播放中每隔十几秒记一次进度，“放过的时间”跟着变，可是没有人点过歌 */
    @Test
    fun `a song that just plays on does not end the jump`() {
        val history = emptyPlayHistory()
        current.value = songs[12]
        refreshing = true
        shown = songs - songs[12]
        history.record(songs[30], now = 1_000L)
        history.record(songs[12], now = 2_000L)
        page { rememberLastPlayedSong(shown, playing = songs[12]) }
        rule.waitUntil("song 30 from the saved list", WAIT_MS) { list.firstVisibleItemIndex == 30 }

        val now = System.currentTimeMillis() + 60_000L
        history.checkpointRememberedPlaybackPosition(songs[12], 60_000L, now)
        rule.waitUntil("the position is saved", WAIT_MS) { history.historyWithLatestPosition().first().playedAt == now }
        rule.runOnIdle { shown = songs; refreshing = false }
        rule.waitForIdle()
        rule.waitUntil("song 12 is in the fresh list", WAIT_MS) { list.firstVisibleItemIndex == 13 }
    }

    private fun openSavedListAndSwipe() {
        refreshing = true
        last = played(30)
        page()
        assertEquals(31, firstShown())
        rule.onNodeWithTag("list").performTouchInput { swipeUp(durationMillis = 400) }
        rule.waitForIdle()
    }

    /** 换了列表而还没查完时，小标签留着，但查出来的还不能算数 */
    @Test
    fun `the mark stays while a new list is looked up but does not count yet`() {
        val history = emptyPlayHistory()
        var listed by mutableStateOf(songs.take(3))
        val marks = mutableListOf<Pair<Int, LastPlayedSong?>>()
        rule.setContent { MaterialTheme { rememberLastPlayedSong(listed, playing = null).let { marks += listed.size to it } } }
        history.record(songs[1], now = 1_000L)
        history.record(songs[4], now = 2_000L)
        rule.waitUntil(WAIT_MS) { marks.last().second?.checked == true }

        rule.runOnIdle { marks.clear(); listed = songs.take(6) }
        rule.waitForIdle()
        rule.waitUntil(WAIT_MS) { marks.lastOrNull()?.second?.checked == true }
        assertEquals("the new list has a later one", songs[4].stableKey(), marks.last().second?.stableKey)
        val first = marks.first().second
        assertNotNull("the mark does not blink", first?.hintFor(songs[1].stableKey()))
        assertEquals("it was found in the old list", false, first?.checked)
    }

    @Test
    fun `returning to the page scrolls again after stale rows are replaced`() {
        last = played(30)
        var visible by mutableStateOf(true)
        var loaded by mutableStateOf(true)
        rule.setContent {
            if (visible) {
                val rows = if (loaded) songs else emptyList()
                AutoScrollToLastPlayedOnce(list, last, rows, itemsBefore = 1, scrollKey = "page")
                LazyColumn(Modifier.fillMaxWidth().height(500.dp), list) {
                    item { Box(Modifier.height(50.dp)) }
                    itemsIndexed(rows, key = { _, song -> song.id }) { _, song -> Text(song.name, Modifier.height(50.dp)) }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(31, firstShown())

        rule.runOnIdle { visible = false }
        rule.waitForIdle()
        rule.runOnIdle {
            list = LazyListState()
            loaded = false
            visible = true
        }
        rule.waitForIdle()
        assertEquals("the loading list is back at the top", 0, firstShown())
        rule.runOnIdle { loaded = true }
        rule.waitForIdle()
        assertEquals("the full list is positioned again", 31, firstShown())
    }

    @Test
    fun `a song in sight, a list the user moved and a song tapped on this page stay where they are`() {
        current.value = songs[5]
        last = played(5)
        page()
        assertEquals("song 5 is in sight", 0, firstShown())

        for ((name, change) in mapOf<String, suspend () -> Unit>(
            "the user is further down" to { list.scrollToItem(12); last = played(40) },
            "tapped after the page was opened" to { current.value = songs[40]; last = played(40) }
        )) {
            rule.runOnIdle { visit++; last = null; list = LazyListState() }
            rule.waitForIdle()
            runBlocking { rule.runOnIdle { runBlocking { change() } } }
            assertEquals(name, if (name.startsWith("the user")) 12 else 0, firstShown())
        }
    }

    /** 搜索时屏幕上只有搜到的歌，按整个列表算出来的行号是错的。搜完清空也不再跳，用户已经自己找过了 */
    @Test
    fun `a search started before the last song is known keeps the list still`() {
        searching = true
        page()
        last = played(30)
        assertEquals(0, firstShown())
        searching = false
        assertEquals("nor after the search is cleared", 0, firstShown())
    }

    /** 转屏以后要找的歌已经取走了，也不能再跳到上次放的那首 */
    @Test
    fun `a page opened to find another song leaves the place to it`() {
        val restoration = StateRestorationTester(rule)
        locating = true
        last = played(30)
        page(restoration)
        assertEquals(0, firstShown())

        rule.runOnIdle { locating = false }
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(0, firstShown())
    }

    @Test
    fun `a finger on the list ends the jump for good`() {
        var scope: CoroutineScope? = null
        rule.mainClock.autoAdvance = false
        last = played(30)
        rule.setContent {
            scope = rememberCoroutineScope()
            AutoScrollToLastPlayedOnce(list, last, shown, itemsBefore = 1, scrollKey = "page")
            LazyColumn(Modifier.fillMaxWidth().height(500.dp), list) {
                item { Box(Modifier.height(50.dp)) }
                itemsIndexed(shown, key = { _, song -> song.id }) { _, song -> Text(song.name, Modifier.height(50.dp)) }
            }
        }
        rule.mainClock.advanceTimeUntil { list.firstVisibleItemIndex == 31 }

        // 刚跳过去的那一帧就被手指拖回顶部
        val drag = rule.runOnUiThread {
            scope!!.launch { list.scroll(MutatePriority.UserInput) { scrollBy(-10_000f); awaitCancellation() } }
        }
        repeat(20) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(0, list.firstVisibleItemIndex)
        rule.runOnUiThread { drag.cancel() }
        rule.mainClock.autoAdvance = true

        shown = songs + song(60)
        assertEquals("a new page of songs does not pull it away", 0, firstShown())
    }

    private fun video(aid: Long, bvid: String? = null, cid: Long? = null, author: String = "Uploader") = SongItem(
        aid, "Video $aid", author, buildBiliSongAlbum(cid, bvid), 0L, 3_600_000L, null,
        channelId = "bilibili", audioId = aid.toString(), subAudioId = cid?.toString()
    )

    @Test
    fun `only a video of somebody else is certain not to come later`() {
        assertTrue(video(170099L).mayBeFrom("Uploader"))
        assertTrue("renamed by the user", video(170099L).copy(artist = "New name", originalArtist = "Uploader").mayBeFrom("Uploader"))
        assertTrue("a part takes its author from the title", video(170099L, cid = 7L, author = "Singer").mayBeFrom("Uploader"))
        assertFalse(video(170099L, author = "Somebody else").mayBeFrom("Uploader"))
        assertFalse("a song from another place", songs[3].copy(artist = "Uploader").mayBeFrom("Uploader"))
    }

    @Test
    fun `an unfinished collection opens at the last video only when it is certain`() {
        val history = emptyPlayHistory()
        val rows = List(12) { video(170001L + it) }
        var hasMore by mutableStateOf(true)
        var target: LastPlayedSong? = null
        rule.setContent {
            MaterialTheme {
                val loaded = rememberLastPlayedSong(rows, playing = null, rowKey = SongItem::biliVideoNumberOrNull)
                target = rememberBiliJumpTarget(rows, "Uploader", loaded, hasMore)
            }
        }
        var time = 0L
        fun play(song: SongItem, name: String, expected: SongItem?) {
            history.record(song, now = ++time * 1_000L)
            rule.waitUntil(name, WAIT_MS) {
                history.historyFlow.value.firstOrNull()?.playedAt == time * 1_000L && target?.stableKey == expected?.stableKey()
            }
        }
        play(rows[9], "a loaded video", expected = rows[9])
        play(video(170099L), "another video of the uploader may come later", expected = null)
        play(rows[7], "a loaded one again", expected = rows[7])
        play(video(180001L, author = "Somebody else"), "a video of somebody else changes nothing", expected = rows[7])
        play(video(180002L, cid = 7L, author = "From the title"), "a part does not say whose it is", expected = null)
        rule.runOnIdle { hasMore = false }
        rule.waitForIdle()
        assertEquals("everything is loaded", rows[7].stableKey(), target?.stableKey)
    }

    @Test
    fun `a part of a video marks the row of the whole video`() {
        val history = emptyPlayHistory()
        val rows = listOf(video(170002L), video(170001L, "BV17x411w7KC"), video(170003L))
        var playing by mutableStateOf<SongItem?>(null)
        var mark: LastPlayedSong? = null
        rule.setContent { MaterialTheme { mark = rememberLastPlayedSong(rows, playing, rowKey = SongItem::biliVideoNumberOrNull) } }
        history.record(rows[1], now = 1_000L)
        history.updateRememberedPlaybackPosition(rows[1], 754_000L, now = 1_000L)
        history.record(rows[0], now = 2_000L)
        rule.waitUntil(WAIT_MS) { mark?.stableKey == rows[0].stableKey() }

        val part = video(170001L, "BV17x411w7KC", cid = 42L)
        history.record(part, now = 3_000L)
        rule.waitUntil(WAIT_MS) { mark?.stableKey == rows[1].stableKey() }
        assertEquals(
            "the time belongs to the whole video, not to this part",
            context.getString(CoreCommonR.string.playlist_last_played), mark?.hintFor(rows[1].stableKey())
        )

        rule.runOnIdle { playing = part }
        rule.waitForIdle()
        assertEquals(
            "the playing row says so",
            context.getString(CoreCommonR.string.player_now_playing), mark?.hintFor(rows[1].stableKey())
        )
        rule.runOnIdle { playing = rows[2] }
        rule.waitForIdle()
        assertNotNull(mark?.hintFor(rows[1].stableKey()))
    }

    @Test
    fun `a row behind the mini player does not count as seen`() {
        last = played(8)
        page()
        assertTrue("song 8 was under the bottom padding", firstShown() > 0)
    }

    @Test
    fun `turning the phone does not jump again`() {
        val restoration = StateRestorationTester(rule)
        last = played(30)
        page(restoration)
        assertEquals(31, firstShown())
        rule.runOnIdle { runBlocking { list.scrollToItem(0) } }
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(0, firstShown())
    }

    @Test
    fun `the mark says how far a long song got and says now playing while it plays`() {
        runBlocking { AppContainer.settingsRepo.setRememberLongFormPlaybackProgress(true) }
        val history = emptyPlayHistory()
        val long = song(1, minutes = 60)
        val listed = listOf(songs[0], long, songs[2])
        history.record(songs[0], now = 1_000L)
        var playing by mutableStateOf<SongItem?>(null)
        var mark: LastPlayedSong? = null
        rule.setContent { MaterialTheme { mark = rememberLastPlayedSong(listed, playing) } }

        val plain = context.getString(CoreCommonR.string.playlist_last_played)
        rule.waitUntil(WAIT_MS) { mark?.hintFor(songs[0].stableKey()) == plain }
        assertNull("other rows are not marked", mark?.hintFor(long.stableKey()))

        history.record(long, now = 2_000L)
        history.updateRememberedPlaybackPosition(long, 754_000L)
        val heard = context.getString(CoreCommonR.string.podcast_resume_at, formatDuration(754_000L))
        rule.waitUntil(WAIT_MS) { mark?.hintFor(long.stableKey()) == heard }
        assertNull(mark?.hintFor(songs[0].stableKey()))

        rule.runOnIdle { playing = long }
        rule.waitForIdle()
        assertEquals(
            "the playing row says so",
            context.getString(CoreCommonR.string.player_now_playing), mark?.hintFor(long.stableKey())
        )
        assertEquals("the page still knows where to go", long.stableKey(), mark?.stableKey)
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
