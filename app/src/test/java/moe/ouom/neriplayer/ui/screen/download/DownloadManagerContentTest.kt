package moe.ouom.neriplayer.ui.screen.download

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult
import moe.ouom.neriplayer.ui.component.playlist.selection.SELECTION_TRAY_TAG
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import moe.ouom.neriplayer.R as AppR

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp")
class DownloadManagerContentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 选中的歌会在托盘上露出封面 */
    @Before
    fun bindCovers() = LocalMediaHostAccess.bind(
        downloads = AndroidLocalMediaDownloads,
        covers = AndroidLocalMediaCovers,
        crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
    )

    private val alpha = downloadedSong(1, name = "Alpha Track", artist = "Aurora", album = "Northern")
    private val beta = downloadedSong(2, name = "Beta Track", artist = "Basil", album = "Southern")
    private val gamma = downloadedSong(3, name = "Gamma Track", artist = "Cyan", album = "Northern")

    private class DeleteCall(
        val songs: List<DownloadedSong>,
        val deleteEntireLibrary: Boolean,
        val onResult: (DownloadedSongDeleteResult) -> Unit
    )

    private class Callbacks {
        var backCount = 0
        var openProgressCount = 0
        var refreshCount = 0
        val played = mutableListOf<DownloadedSong>()
        val dismissedFailures = mutableListOf<Long>()
        val deleteCalls = mutableListOf<DeleteCall>()
    }

    private fun setContent(
        songs: List<DownloadedSong>,
        legacyPreviewClips: Map<String, Long> = emptyMap(),
        isRefreshing: Boolean = false,
        deleteProgress: DownloadedSongDeleteProgress? = null,
        callbacks: Callbacks = Callbacks()
    ): Callbacks {
        composeRule.setContent {
            TestContent(songs, legacyPreviewClips, isRefreshing, deleteProgress, callbacks)
        }
        return callbacks
    }

    @Composable
    private fun TestContent(
        songs: List<DownloadedSong>,
        legacyPreviewClips: Map<String, Long> = emptyMap(),
        isRefreshing: Boolean = false,
        deleteProgress: DownloadedSongDeleteProgress? = null,
        callbacks: Callbacks = Callbacks()
    ) {
        DownloadManagerContent(
            downloadedSongs = songs,
            legacyPreviewClips = legacyPreviewClips,
            isRefreshing = isRefreshing,
            deleteProgress = deleteProgress,
            deleteFailureDismissed = false,
            listState = LazyListState(),
            offlineMode = true,
            onBack = { callbacks.backCount++ },
            onOpenDownloadProgress = { callbacks.openProgressCount++ },
            onRefresh = { callbacks.refreshCount++ },
            onDismissDeleteFailure = { callbacks.dismissedFailures += it },
            onDeleteSongs = { selected, deleteEntireLibrary, onResult ->
                callbacks.deleteCalls += DeleteCall(selected, deleteEntireLibrary, onResult)
            },
            onPlaySong = { callbacks.played += it }
        )
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun plural(id: Int, count: Int, vararg args: Any): String =
        context.resources.getQuantityString(id, count, *args)

    @Test
    fun `offline downloads show the subtitle and play the original item`() {
        val song = alpha.copy(subtitle = "译名")
        val callbacks = setContent(listOf(song))
        composeRule.onNodeWithText("Alpha Track（译名）").assertIsDisplayed().performClick()
        assertEquals(listOf(song), callbacks.played)
    }

    @Test
    fun `renders library stats and songs and routes toolbar actions`() {
        val coveredBeta = beta.copy(coverUrl = "https://example.com/beta.jpg")
        val callbacks = setContent(
            songs = listOf(alpha, coveredBeta),
            legacyPreviewClips = mapOf(beta.filePath to beta.fileSize)
        )

        composeRule.onNodeWithText("Alpha Track").assertIsDisplayed()
        composeRule.onNodeWithText("Basil").assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()
        composeRule.onNodeWithText(string(CoreCommonR.string.download_legacy_preview_clip))
            .assertIsDisplayed()

        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_back)).performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.download_progress)).performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_refresh)).performClick()
        composeRule.onNodeWithText("Alpha Track").performClick()

        assertEquals(1, callbacks.backCount)
        assertEquals(1, callbacks.openProgressCount)
        assertEquals(1, callbacks.refreshCount)
        assertEquals(listOf(alpha), callbacks.played)
    }

    @Test
    fun `empty library and empty search show different hints`() {
        setContent(songs = listOf(alpha, beta))

        composeRule.onNodeWithText(string(CoreCommonR.string.download_search_hint))
            .performTextInput("northern")
        composeRule.onNodeWithText("Alpha Track").assertIsDisplayed()
        composeRule.onNodeWithText("Beta Track").assertDoesNotExist()

        composeRule.onNodeWithText("northern").performTextInput("-missing")
        composeRule.onNodeWithText(string(CoreCommonR.string.download_no_match)).assertIsDisplayed()
        composeRule.onNodeWithText(string(CoreCommonR.string.download_try_other_keywords))
            .assertIsDisplayed()
    }

    @Test
    fun `search query survives saved instance state restore`() {
        val tester = StateRestorationTester(composeRule)
        tester.setContent { TestContent(songs = listOf(alpha, beta)) }

        composeRule.onNodeWithText(string(CoreCommonR.string.download_search_hint))
            .performTextInput("northern")
        composeRule.onNodeWithText("Beta Track").assertDoesNotExist()

        tester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithText("northern").assertIsDisplayed()
        composeRule.onNodeWithText("Alpha Track").assertIsDisplayed()
        composeRule.onNodeWithText("Beta Track").assertDoesNotExist()
    }

    @Test
    fun `empty library shows download hint`() {
        setContent(songs = emptyList())

        composeRule.onNodeWithText(string(CoreCommonR.string.download_no_songs)).assertIsDisplayed()
        composeRule.onNodeWithText(string(CoreCommonR.string.download_songs_hint)).assertIsDisplayed()
    }

    @Test
    fun `selecting every song deletes the entire library and reports the result`() {
        val callbacks = setContent(songs = listOf(alpha, beta))

        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_multi_select))
            .performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_select_all))
            .performClick()
        composeRule.onNodeWithText(plural(AppR.plurals.download_selected_count, 2, 2))
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.download_delete_selected))
            .performClick()
        composeRule.onNodeWithText(plural(AppR.plurals.download_delete_selected_confirm, 2, 2))
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_delete)).performClick()

        val call = callbacks.deleteCalls.single()
        assertEquals(listOf(alpha, beta), call.songs)
        assertTrue(call.deleteEntireLibrary)
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_multi_select))
            .assertIsDisplayed()

        composeRule.runOnIdle {
            call.onResult(DownloadedSongDeleteResult(deletedSongs = call.songs, failedSongs = emptyList()))
        }
        composeRule.waitForIdle()
        assertEquals(
            plural(AppR.plurals.local_files_delete_downloaded_success, 2, 2),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun `long press selection deletes only chosen songs without full library flag`() {
        val callbacks = setContent(songs = listOf(alpha, beta, gamma))

        composeRule.onNodeWithText("Alpha Track").performTouchInput { longClick() }
        composeRule.onNodeWithText(plural(AppR.plurals.download_selected_count, 1, 1))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Gamma Track").performClick()
        composeRule.onNodeWithText(plural(AppR.plurals.download_selected_count, 2, 2))
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.download_delete_selected))
            .performClick()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_delete)).performClick()

        val call = callbacks.deleteCalls.single()
        assertEquals(listOf(alpha, gamma), call.songs)
        assertFalse(call.deleteEntireLibrary)
    }

    @Test
    fun `select all toggle clears the selection and exit leaves selection mode`() {
        setContent(songs = listOf(alpha, beta))

        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_multi_select))
            .performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_select_all))
            .performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_deselect_all))
            .performClick()
        composeRule.onNodeWithText(plural(AppR.plurals.download_selected_count, 0, 0))
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.download_exit_selection))
            .performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_multi_select))
            .assertIsDisplayed()
    }

    @Test
    fun `chosen downloads can go to the play queue`() {
        setContent(songs = listOf(alpha, beta))
        composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertDoesNotExist()

        composeRule.onNodeWithText("Beta Track").performTouchInput { longClick() }

        composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()
        composeRule.onNodeWithText(string(AppR.string.selection_queue_next)).assertIsDisplayed()
        composeRule.onNodeWithText(string(AppR.string.selection_queue_end)).assertIsDisplayed()
        composeRule.onNodeWithText("Beta Track").performClick()
        composeRule.onNodeWithTag(SELECTION_TRAY_TAG).assertDoesNotExist()
    }

    @Test
    fun `cancelling multi delete keeps the selection`() {
        val callbacks = setContent(songs = listOf(alpha, beta))

        composeRule.onNodeWithText("Beta Track").performTouchInput { longClick() }
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.download_delete_selected))
            .performClick()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_cancel)).performClick()

        assertTrue(callbacks.deleteCalls.isEmpty())
        composeRule.onNodeWithText(plural(AppR.plurals.download_selected_count, 1, 1))
            .assertIsDisplayed()
    }

    @Test
    fun `single delete confirms one song and shows partial failure message`() {
        val callbacks = setContent(songs = listOf(alpha, beta))

        composeRule.onNodeWithText("Alpha Track").assertIsDisplayed()
        firstSongDeleteButton().performClick()
        composeRule.onNodeWithText(string(CoreCommonR.string.download_delete_confirm, alpha.name))
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_delete)).performClick()

        val call = callbacks.deleteCalls.single()
        assertEquals(listOf(alpha), call.songs)
        assertFalse(call.deleteEntireLibrary)

        composeRule.runOnIdle {
            call.onResult(
                DownloadedSongDeleteResult(deletedSongs = listOf(alpha), failedSongs = listOf(beta))
            )
        }
        composeRule.waitForIdle()
        assertEquals(
            plural(CoreCommonR.plurals.local_files_delete_downloaded_partial, 1, 1, 1),
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun `cancelling single delete does not delete`() {
        val callbacks = setContent(songs = listOf(alpha))

        firstSongDeleteButton().performClick()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_cancel)).performClick()

        assertTrue(callbacks.deleteCalls.isEmpty())
        composeRule.onNodeWithText(string(CoreCommonR.string.download_delete_confirm, alpha.name))
            .assertDoesNotExist()
    }

    @Test
    fun `running deletion disables delete buttons`() {
        setContent(
            songs = listOf(alpha),
            deleteProgress = DownloadedSongDeleteProgress(
                deleteId = 7L,
                phase = DownloadedSongDeletePhase.DELETING_REFERENCES,
                requestedSongCount = 1,
                totalReferenceCount = 2,
                completedReferenceCount = 1,
                failedReferenceCount = 0
            )
        )

        firstSongDeleteButton().assertIsNotEnabled()
    }

    @Test
    fun `delete result messages cover cleanup success partial and failure`() {
        val resources = context.resources
        assertEquals(
            plural(AppR.plurals.local_files_delete_downloaded_cleanup_pending, 2, 2),
            downloadDeleteResultMessage(
                resources,
                DownloadedSongDeleteResult(listOf(alpha), listOf(beta), physicalCleanupPending = true)
            )
        )
        assertEquals(
            plural(AppR.plurals.local_files_delete_downloaded_success, 1, 1),
            downloadDeleteResultMessage(resources, DownloadedSongDeleteResult(listOf(alpha), emptyList()))
        )
        assertEquals(
            plural(CoreCommonR.plurals.local_files_delete_downloaded_partial, 2, 2, 1),
            downloadDeleteResultMessage(
                resources,
                DownloadedSongDeleteResult(listOf(alpha, gamma), listOf(beta))
            )
        )
        assertEquals(
            string(CoreCommonR.string.local_files_delete_downloaded_failed),
            downloadDeleteResultMessage(resources, DownloadedSongDeleteResult(emptyList(), listOf(beta)))
        )
    }

    @Test
    fun `filter matches custom and original metadata ignoring case`() {
        val renamed = alpha.copy(customName = "Renamed Song", customArtist = "Custom Singer", subtitle = "电影主题曲")
        val songs = listOf(renamed, beta, gamma)

        assertEquals(songs, filterDownloadedSongs(songs, "  "))
        assertEquals(listOf(renamed), filterDownloadedSongs(songs, "renamed"))
        assertEquals(listOf(renamed), filterDownloadedSongs(songs, "主题曲"))
        assertEquals(listOf(renamed), filterDownloadedSongs(songs, "zhutiqu"))
        assertEquals(listOf(renamed), filterDownloadedSongs(songs, "dyztq"))
        val chinese = beta.copy(name = "晴天", customName = "雨天")
        for (query in listOf("qingtian", "qt", "yutian", "Yu Tian")) {
            assertEquals(query, listOf(chinese), filterDownloadedSongs(listOf(renamed, chinese, gamma), query))
        }
        assertEquals(listOf(renamed), filterDownloadedSongs(songs, "custom singer"))
        assertEquals(listOf(renamed), filterDownloadedSongs(songs, "alpha"))
        assertEquals(listOf(beta), filterDownloadedSongs(songs, "BASIL"))
        assertEquals(listOf(renamed, gamma), filterDownloadedSongs(songs, "northern"))
    }

    @Test
    fun `selection state drops songs that disappeared from the library`() {
        val state = DownloadManagerSelectionState()
        state.startSelectionFrom(alpha)
        state.toggleSong(beta.deletionIdentity(), selected = true)

        state.sanitize(listOf(beta))
        assertTrue(state.selectionMode)
        assertEquals(setOf(beta.deletionIdentity()), state.selectedSongKeys)

        state.sanitize(emptyList())
        assertFalse(state.selectionMode)
        assertTrue(state.selectedSongKeys.isEmpty())
    }

    @Test
    fun `a song that finished downloading after select all is not deleted with the rest`() {
        fun deletesEverything(select: DownloadManagerSelectionState.() -> Unit): Boolean {
            var everything: Boolean? = null
            DownloadManagerSelectionState().apply {
                enterSelectionMode()
                toggleSelectAll(listOf(alpha, beta), listOf(alpha, beta), searching = false)
                select()
                confirmMultiDelete { songs, all ->
                    assertEquals(listOf(alpha, beta), songs)
                    everything = all
                }
            }
            return requireNotNull(everything)
        }

        assertTrue("nothing changed", deletesEverything { requestDeleteSelected(listOf(alpha, beta)) })
        assertFalse("before the question", deletesEverything {
            sanitize(listOf(alpha, beta, gamma))
            requestDeleteSelected(listOf(alpha, beta, gamma))
        })
        assertFalse("before the page noticed", deletesEverything { requestDeleteSelected(listOf(alpha, beta, gamma)) })
        assertFalse("while the question was open", deletesEverything {
            requestDeleteSelected(listOf(alpha, beta))
            sanitize(listOf(alpha, beta, gamma))
        })
    }

    @Test
    fun `select all during a search deletes only the songs the search shows`() {
        val callbacks = setContent(songs = listOf(alpha, beta, gamma))
        composeRule.onNodeWithText(string(CoreCommonR.string.download_search_hint)).performTextInput("northern")
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_multi_select)).performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_select_all)).performClick()

        composeRule.onNodeWithText(plural(AppR.plurals.download_selected_count, 2, 2)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.download_delete_selected)).performClick()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_delete)).performClick()

        val call = callbacks.deleteCalls.single()
        assertEquals(listOf(alpha, gamma), call.songs)
        assertFalse("the hidden song must stay", call.deleteEntireLibrary)
    }

    @Test
    fun `a search that happens to match every song does not cancel what is still downloading`() {
        val library = listOf(alpha, gamma)
        assertEquals("emptying the library also cancels running downloads", library to false, deleteAll(library, search = "northern"))
    }

    @Test
    fun `select all without a search still empties the library`() {
        val library = listOf(alpha, gamma)
        assertEquals(library to true, deleteAll(library, search = null))
    }

    /** 全选后删除，返回删了哪些歌、是不是按清空下载库来删 */
    private fun deleteAll(library: List<DownloadedSong>, search: String?): Pair<List<DownloadedSong>, Boolean> {
        val callbacks = setContent(songs = library)
        if (search != null) {
            composeRule.onNodeWithText(string(CoreCommonR.string.download_search_hint)).performTextInput(search)
        }
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_multi_select)).performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_select_all)).performClick()
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.download_delete_selected)).performClick()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_delete)).performClick()
        return callbacks.deleteCalls.single().let { it.songs to it.deleteEntireLibrary }
    }

    @Test
    fun `selecting every song through two searches is not a request to empty the library`() {
        val library = listOf(alpha, beta, gamma)
        var everything: Boolean? = null
        DownloadManagerSelectionState().apply {
            enterSelectionMode()
            toggleSelectAll(listOf(alpha, gamma), library, searching = true)
            toggleSelectAll(listOf(beta), library, searching = true)
            requestDeleteSelected(library)
            confirmMultiDelete { songs, all ->
                assertEquals(library, songs)
                everything = all
            }
        }
        assertEquals(false, everything)
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp")
    fun `songs can still be chosen in a small split screen while a song is playing`() {
        val library = List(8) { downloadedSong(it + 1L, name = "Song ${it + 1}", artist = "Artist", album = "Album") }
        composeRule.setContent {
            CompositionLocalProvider(LocalMiniPlayerHeight provides 64.dp) { TestContent(library) }
        }
        composeRule.onNodeWithContentDescription(string(CoreCommonR.string.action_multi_select)).performClick()

        fun show(song: Int) {
            composeRule.onNodeWithTag(DOWNLOAD_MANAGER_LIST_TAG).performScrollToKey(library[song - 1].deletionIdentity())
        }
        show(2)
        composeRule.onNodeWithText("Song 2").performClick()

        show(5)
        val next = composeRule.onNodeWithText("Song 5")
        val tray = composeRule.onNodeWithTag(SELECTION_TRAY_TAG).getUnclippedBoundsInRoot()
        val row = next.getUnclippedBoundsInRoot()
        assertTrue("the tray at ${tray.top} covers the song ending at ${row.bottom}", row.bottom <= tray.top)
        next.performClick()
        composeRule.onNodeWithText(plural(AppR.plurals.download_selected_count, 2, 2)).assertExists()
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp")
    fun `typing a search in a small window goes on after nothing matches`() {
        setContent(songs = listOf(alpha, beta))

        composeRule.onNodeWithText(string(CoreCommonR.string.download_search_hint)).performTextInput("alphax")
        composeRule.onNodeWithText(string(CoreCommonR.string.download_no_match)).assertExists()
        composeRule.onNodeWithText("alphax").assertIsFocused()

        composeRule.onNodeWithText("alphax").performTextReplacement("beta")
        composeRule.onNodeWithTag(DOWNLOAD_MANAGER_LIST_TAG).performScrollToNode(hasText("Beta Track"))
        composeRule.onNodeWithText("Beta Track").assertIsDisplayed()
        composeRule.onNodeWithText("Alpha Track").assertDoesNotExist()
    }

    @Test
    fun `selection state ignores delete requests without selected songs`() {
        val state = DownloadManagerSelectionState()
        state.enterSelectionMode()

        state.requestDeleteSelected(listOf(alpha))
        assertFalse(state.showMultiDeleteDialog)

        state.toggleSong("missing", selected = true)
        state.requestDeleteSelected(listOf(alpha))
        assertFalse(state.showMultiDeleteDialog)
        assertTrue(state.songsPendingDelete.isEmpty())

        state.confirmSingleDelete { error("no song pending") }
        assertNull(state.songToDelete)
        assertEquals(0, state.deletingSongCount)
    }

    private fun firstSongDeleteButton() =
        composeRule.onAllNodesWithContentDescription(string(CoreCommonR.string.download_delete))[0]

    private fun downloadedSong(
        id: Long,
        name: String,
        artist: String,
        album: String
    ) = DownloadedSong(
        id = id,
        name = name,
        artist = artist,
        album = album,
        filePath = "/music/$id.flac",
        fileSize = 1_000L * id,
        downloadTime = 1_700_000_000_000L + id
    )
}
