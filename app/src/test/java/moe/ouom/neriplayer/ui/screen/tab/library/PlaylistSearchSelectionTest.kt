package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistSearchSelectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun initializeContainer() {
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }

    @Test
    fun `a selection from the previous result is not counted or deleted after the result changes`() {
        // 两批结果不相交且一样多：只比数量会把旧的 alpha 当成“已全选”
        val selection = PlaylistMatches(setOf("beta"))
            .selection(selected = setOf("alpha"), displayedKeys = listOf("beta"))

        assertTrue(selection.keys.isEmpty())
        assertFalse(selection.allSelected)
        assertEquals(setOf("beta"), selection.toggleAll())
        assertEquals(setOf("beta"), selection.toggle("beta"))
    }

    @Test
    fun `rows of a pending search can be neither selected nor acted on`() {
        val selection = PlaylistMatches(setOf("alpha"), pending = true)
            .selection(selected = setOf("alpha"), displayedKeys = listOf("alpha"))

        assertTrue(selection.keys.isEmpty())
        assertFalse(selection.allSelected)
        assertEquals("a pending row must not change the selection", setOf("alpha"), selection.toggle("alpha"))
        assertEquals(setOf("alpha"), selection.toggleAll())
    }

    @Test
    fun `selecting a visible row keeps only rows that are on screen`() {
        val selection = PlaylistMatches(setOf("beta", "gamma"))
            .selection(selected = setOf("alpha", "beta"), displayedKeys = listOf("beta", "gamma"))

        assertEquals(setOf("beta"), selection.keys)
        assertEquals(setOf("beta", "gamma"), selection.toggle("gamma"))
        assertEquals(emptySet<String>(), selection.toggle("beta"))
    }

    @Test
    fun `a row from the previous search cannot be selected and deleted after the next result arrives`() {
        val gate = SearchGate()
        val deleted = CopyOnWriteArrayList<Long>()
        val playlists = listOf(
            LocalPlaylist(id = ALPHA_ID, name = "Alpha", songs = GatedSongs(gate, mutableListOf(song(1L, "Someone")))),
            LocalPlaylist(id = BETA_ID, name = "Beta")
        )
        composeRule.setContent {
            MaterialTheme {
                LocalPlaylistList(
                    playlists = playlists,
                    listState = rememberLazyListState(),
                    onCreate = {},
                    onClick = {},
                    onArtistClick = {},
                    onDelete = { deleted += it },
                    offlineMode = true
                )
            }
        }
        val search = composeRule.onNode(hasSetTextAction())
        search.performTextReplacement("alpha")
        awaitGone("Beta")

        try {
            gate.armed.set(true)
            search.performTextReplacement("beta")
            composeRule.waitForIdle()
            assertTrue("second search did not start", gate.started.await(5, TimeUnit.SECONDS))
            composeRule.onNodeWithText("Alpha").performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(selectedCount(1)).assertDoesNotExist()
        } finally {
            gate.release.countDown()
        }

        awaitGone("Alpha")
        composeRule.onNodeWithText("Beta").performTouchInput { longClick() }
        composeRule.onNodeWithText(selectedCount(1)).assertExists()
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.common_delete_selected)).performClick()
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.action_delete)).performClick()
        composeRule.runOnIdle { assertEquals(listOf(BETA_ID), deleted.toList()) }
    }

    private fun selectedCount(count: Int): String =
        application.resources.getQuantityString(AppR.plurals.common_selected_count, count, count)

    private fun awaitGone(label: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasText(label)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun song(id: Long, artist: String) = SongItem(
        id = id,
        name = "Track $id",
        artist = artist,
        album = "",
        albumId = 0L,
        durationMs = 0L,
        coverUrl = null
    )

    private class SearchGate {
        val armed = AtomicBoolean(false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    /** 只在后台搜索读歌曲时停住，封面等其他读取照常返回 */
    private class GatedSongs(
        private val gate: SearchGate,
        private val source: MutableList<SongItem>
    ) : AbstractMutableList<SongItem>() {
        override val size: Int
            get() = source.size

        override fun get(index: Int): SongItem {
            val searching = Thread.currentThread().stackTrace.any {
                it.methodName.startsWith("matchesLocalPlaylistSearch")
            }
            if (searching && gate.armed.get()) {
                gate.started.countDown()
                check(gate.release.await(10, TimeUnit.SECONDS))
            }
            return source[index]
        }

        override fun add(index: Int, element: SongItem) = source.add(index, element)

        override fun removeAt(index: Int): SongItem = source.removeAt(index)

        override fun set(index: Int, element: SongItem): SongItem = source.set(index, element)
    }

    private companion object {
        const val ALPHA_ID = 101L
        const val BETA_ID = 102L
    }
}
