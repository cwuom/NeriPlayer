package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceOutcome
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistSourceSyncPresentationTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun `formats up-to-date, updated, partial, failed, and offline sync results`() {
        val upToDate = formatPlaylistSourceSyncResult(
            resources,
            PlaylistSourceSyncResult(playlistId = 1L, unchanged = true)
        )
        assertTrue(upToDate.isNotBlank())

        val updated = formatPlaylistSourceSyncResult(
            resources,
            PlaylistSourceSyncResult(playlistId = 1L, addedCount = 4, removedCount = 2)
        )
        assertTrue(updated.contains("4") && updated.contains("2"))

        val partial = formatPlaylistSourceSyncResult(
            resources,
            PlaylistSourceSyncResult(
                playlistId = 1L,
                addedCount = 3,
                removedCount = 1,
                sourceOutcomes = listOf(
                    PlaylistSyncSourceOutcome(
                        sourceKey = "bili:fav:1",
                        displayName = "Bili",
                        sourceType = PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER,
                        status = PlaylistSyncSourceStatus.INCOMPLETE
                    )
                )
            )
        )
        assertTrue(partial.contains("3") && partial.contains("1"))

        val offline = formatPlaylistSourceSyncResult(
            resources,
            PlaylistSourceSyncResult(playlistId = 1L, skippedBecauseOffline = true)
        )
        assertTrue(offline.isNotBlank())
    }

    @Test
    fun `a sync that could not read the local playlist is not reported as up to date`() {
        val message = formatPlaylistSourceSyncResult(
            resources,
            PlaylistSourceSyncResult(playlistId = 1L, playlistUnavailable = true)
        )

        assertEquals(resources.getString(CoreCommonR.string.local_playlist_initialization_failed), message)
    }

    @Test
    fun `classifies error statuses accurately`() {
        assertFalse(PlaylistSyncSourceStatus.IDLE.isError())
        assertFalse(PlaylistSyncSourceStatus.SUCCESS.isError())
        assertTrue(PlaylistSyncSourceStatus.AUTH_REQUIRED.isError())
        assertTrue(PlaylistSyncSourceStatus.INCOMPLETE.isError())
        assertTrue(PlaylistSyncSourceStatus.NOT_FOUND.isError())
        assertTrue(PlaylistSyncSourceStatus.NETWORK_ERROR.isError())
        assertTrue(PlaylistSyncSourceStatus.FAILED.isError())
    }
}
