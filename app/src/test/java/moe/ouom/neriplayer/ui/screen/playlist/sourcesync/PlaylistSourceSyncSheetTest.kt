package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceAuthRequiredException
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class PlaylistSourceSyncSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `empty state shows select sources CTA and invokes picker`() {
        var openedPicker = false
        composeRule.setContent {
            MaterialTheme {
                PlaylistSourceSyncSheetContent(
                    playlistName = "Mixed",
                    config = null,
                    loading = false,
                    syncing = false,
                    offlineMode = false,
                    resultMessage = null,
                    onSyncNow = {},
                    onToggleAutoSync = {},
                    onToggleSource = { _, _ -> },
                    onRemoveSource = { _, _ -> },
                    onOpenPicker = { openedPicker = true }
                )
            }
        }

        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_empty_title)).assertExists()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_select_sources)).performClick()
        assertTrue(openedPicker)
    }

    @Test
    fun `bound sources render status and remove confirmation passes keep or delete choice`() {
        var syncNowClicked = false
        var removedCall: Pair<String, Boolean>? = null
        val config = PlaylistSyncConfig(
            playlistId = 10L,
            autoSyncEnabled = true,
            sources = listOf(
                PlaylistSyncSource(
                    playlistId = 10L,
                    sourceKey = "bili:fav:123",
                    sourceType = PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER,
                    remoteId = 123L,
                    displayName = "Bili Exclusive",
                    lastTrackCount = 12,
                    lastStatus = PlaylistSyncSourceStatus.INCOMPLETE
                )
            )
        )

        composeRule.setContent {
            MaterialTheme {
                PlaylistSourceSyncSheetContent(
                    playlistName = "Mixed",
                    config = config,
                    loading = false,
                    syncing = false,
                    offlineMode = false,
                    resultMessage = "3 songs added",
                    onSyncNow = { syncNowClicked = true },
                    onToggleAutoSync = {},
                    onToggleSource = { _, _ -> },
                    onRemoveSource = { key, removeSongs -> removedCall = key to removeSongs },
                    onOpenPicker = {}
                )
            }
        }

        composeRule.onNodeWithText("Bili Exclusive").assertExists()
        composeRule.onNodeWithText("3 songs added").assertExists()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_status_incomplete)).assertExists()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_now)).performClick()
        assertTrue(syncNowClicked)

        composeRule.onNodeWithContentDescription(context.getString(AppR.string.playlist_source_sync_remove_source))
            .performClick()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_remove_with_songs))
            .performClick()
        assertEquals("bili:fav:123" to true, removedCall)
    }

    @Test
    fun `a sync sheet that could not be opened says so and can be tried again`() {
        val attempts = AtomicInteger()
        composeRule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "4F6BED") {
                PlaylistSourceSyncSheet(
                    playlistId = 10L,
                    playlistName = "Mixed",
                    offlineMode = false,
                    onDismissRequest = {},
                    access = rememberPlaylistSourceSyncAccess(ready = { null }) {
                        attempts.incrementAndGet()
                        error("the keystore is broken")
                    }
                )
            }
        }
        val failed = context.getString(AppR.string.playlist_source_sync_status_failed)
        composeRule.waitUntil(10_000L) { composeRule.onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, attempts.get())

        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_retry))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(10_000L) { attempts.get() == 2 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(failed).assertExists()
    }

    @Test
    fun `picker shows offline notice when offline`() {
        composeRule.setContent {
            MaterialTheme {
                PlaylistSourcePickerContent(
                    selectedTab = PlaylistSyncSourceType.NETEASE_PLAYLIST,
                    onSelectTab = {},
                    searchQuery = "",
                    onSearchQueryChange = {},
                    offlineMode = true,
                    loggedIn = true,
                    loading = false,
                    errorMessage = null,
                    candidates = emptyList(),
                    selectedKeys = emptySet(),
                    onToggleCandidate = {},
                    onRefresh = {},
                    onConfirm = {},
                    onCancel = {}
                )
            }
        }

        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_offline_notice)).assertExists()
    }

    @Test
    fun `sources cannot be edited until the saved ones are loaded`() {
        composeRule.setContent {
            MaterialTheme {
                PlaylistSourceSyncSheetContent(
                    playlistName = "Mixed",
                    config = null,
                    loading = true,
                    syncing = false,
                    offlineMode = false,
                    resultMessage = null,
                    onSyncNow = {},
                    onToggleAutoSync = {},
                    onToggleSource = { _, _ -> },
                    onRemoveSource = { _, _ -> },
                    onOpenPicker = {}
                )
            }
        }

        composeRule.onNodeWithText("Mixed").assertExists()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_empty_title)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_select_sources)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_add_sources)).assertDoesNotExist()
    }

    @Test
    fun `picker keeps bound sources first and appends new ones in the order they were picked`() {
        val bound = (1L..6L).map { source(remoteId = it) }
        var confirmed: List<String>? = null
        showPicker(
            existing = bound,
            load = { listOf(candidate(9L), candidate(8L), candidate(1L)) },
            onConfirm = { picked -> confirmed = picked.map { it.sourceKey } }
        )

        composeRule.onNodeWithText("List 9").performClick()
        composeRule.onNodeWithText("List 8").performClick()
        composeRule.onNodeWithText("List 1").performClick()
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_picker_confirm, 7)).performClick()

        assertEquals(listOf(2L, 3L, 4L, 5L, 6L, 9L, 8L).map { "netease:playlist:$it" }, confirmed)
    }

    @Test
    fun `picker keeps the save button on screen in a short window`() {
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.size(width = 320.dp, height = 320.dp)) {
                    PlaylistSourcePickerContent(
                        selectedTab = PlaylistSyncSourceType.NETEASE_PLAYLIST,
                        onSelectTab = {},
                        searchQuery = "",
                        onSearchQueryChange = {},
                        offlineMode = false,
                        loggedIn = true,
                        loading = false,
                        errorMessage = null,
                        candidates = (1L..30L).map(::candidate),
                        selectedKeys = emptySet(),
                        onToggleCandidate = {},
                        onRefresh = {},
                        onConfirm = {},
                        onCancel = {}
                    )
                }
            }
        }

        val save = composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_picker_confirm, 0))
        save.assertIsDisplayed()
        save.assertHeightIsAtLeast(20.dp)
        assertTrue(save.getUnclippedBoundsInRoot().bottom <= 320.dp)
    }

    @Test
    fun `picker explains a failed load and loads again on retry`() {
        var attempts = 0
        showPicker(
            existing = emptyList(),
            load = {
                attempts += 1
                when (attempts) {
                    1 -> throw PlaylistSourceAuthRequiredException()
                    2 -> throw IllegalStateException()
                    else -> listOf(candidate(9L))
                }
            }
        )
        val retry = context.getString(CoreCommonR.string.action_retry)

        composeRule.onNodeWithText(context.getString(AppR.string.playlist_source_sync_status_auth_required)).assertExists()
        composeRule.onNodeWithText(retry).performClick()
        // 没有错误文字的异常也不能显示成“没有找到歌单”
        composeRule.onNodeWithText(context.getString(AppR.string.playlist_error_unknown)).assertExists()
        composeRule.onNodeWithText(retry).performClick()
        composeRule.onNodeWithText("List 9").assertExists()
        assertEquals(3, attempts)
    }

    private fun showPicker(
        existing: List<PlaylistSyncSource>,
        load: suspend (PlaylistSyncSourceType) -> List<PlaylistSyncSourceCandidate>,
        onConfirm: (List<PlaylistSyncSourceCandidate>) -> Unit = {}
    ) = composeRule.setContent {
        MaterialTheme {
            PlaylistSourcePickerSheet(
                existingSources = existing,
                offlineMode = false,
                hasLogin = { true },
                loadCandidates = load,
                onConfirm = onConfirm,
                onDismissRequest = {}
            )
        }
    }

    private fun candidate(remoteId: Long) =
        PlaylistSyncSourceCandidate(PlaylistSyncSourceType.NETEASE_PLAYLIST, remoteId, displayName = "List $remoteId")

    private fun source(remoteId: Long) = PlaylistSyncSource(
        playlistId = 10L,
        sourceKey = "netease:playlist:$remoteId",
        sourceType = PlaylistSyncSourceType.NETEASE_PLAYLIST,
        remoteId = remoteId,
        displayName = "List $remoteId"
    )
}
