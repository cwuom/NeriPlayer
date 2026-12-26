package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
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
                    syncing = false,
                    offlineMode = false,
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
                    syncing = false,
                    offlineMode = false,
                    onSyncNow = { syncNowClicked = true },
                    onToggleAutoSync = {},
                    onToggleSource = { _, _ -> },
                    onRemoveSource = { key, removeSongs -> removedCall = key to removeSongs },
                    onOpenPicker = {}
                )
            }
        }

        composeRule.onNodeWithText("Bili Exclusive").assertExists()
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
}
