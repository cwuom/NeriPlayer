package moe.ouom.neriplayer.ui.screen.playlist.detail

import android.app.Application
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import moe.ouom.neriplayer.util.format.formatDuration
import org.junit.Assert.assertEquals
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

    private fun song(index: Int, minutes: Long = 3) =
        SongItem(8_810_001L + index, "Song $index", "Artist $index", "Album", 1L, minutes * 60_000L, null)

    private fun played(index: Int, at: Long = 1L) = LastPlayedSong(songs[index].stableKey(), at, "Last played")

    private fun page(restoration: StateRestorationTester? = null) {
        val content: @Composable () -> Unit = {
            AutoScrollToLastPlayedOnce(list, last, shown, itemsBefore = 1, scrollKey = "page")
            LazyColumn(Modifier.fillMaxWidth().height(500.dp), list, contentPadding = PaddingValues(bottom = 100.dp)) {
                item { Box(Modifier.height(50.dp)) }
                itemsIndexed(shown, key = { _, song -> song.id }) { _, song -> Text(song.name, Modifier.height(50.dp)) }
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
        last = played(5)
        page()
        assertEquals("song 5 is in sight", 0, firstShown())

        for ((name, change) in mapOf<String, suspend () -> Unit>(
            "the user is further down" to { list.scrollToItem(12); last = played(40) },
            "tapped after the page was opened" to { last = played(40, at = System.currentTimeMillis() + 60_000L) }
        )) {
            rule.runOnIdle { last = null; list = LazyListState() }
            rule.waitForIdle()
            runBlocking { rule.runOnIdle { runBlocking { change() } } }
            assertEquals(name, if (name.startsWith("the user")) 12 else 0, firstShown())
        }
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
    fun `the mark says how far a long song got and leaves while it plays`() {
        runBlocking {
            assertTrue(AppContainer.playHistoryRepo.awaitInitialized())
            AppContainer.settingsRepo.setRememberLongFormPlaybackProgress(true)
        }
        val history = AppContainer.playHistoryRepo
        history.clear()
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
        assertNull("the row is highlighted already", mark?.hintFor(long.stableKey()))
        assertEquals("the page still knows where to go", long.stableKey(), mark?.stableKey)
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
