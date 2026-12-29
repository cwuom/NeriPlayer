package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LocalPlaylistSyncSupportingTextTest {
    @get:Rule val compose = createComposeRule()
    private val resources = ApplicationProvider.getApplicationContext<Application>().resources
    private var config by mutableStateOf<PlaylistSyncConfig?>(null)

    @Test
    fun `the card only promises the sources that really sync by themselves`() {
        compose.setContent { MaterialTheme { LocalPlaylistSyncSupportingText(songCount = 3, config = config, syncing = false) } }
        val songs = resources.getQuantityString(AppR.plurals.library_song_count, 3, 3)
        fun shows(next: PlaylistSyncConfig?, text: String) {
            compose.runOnIdle { config = next }
            compose.onNodeWithText(text).assertExists()
        }

        shows(null, songs)
        shows(config(source(1), source(2)), "$songs · ${resources.getString(AppR.string.playlist_source_sync_card_badge, 2)}")
        shows(config(source(1), source(2, enabled = false)), "$songs · ${resources.getString(AppR.string.playlist_source_sync_card_badge, 1)}")
        shows(config(source(1, enabled = false)), songs)
        shows(config(source(1), autoSync = false), songs)
        shows(
            config(source(1, status = PlaylistSyncSourceStatus.AUTH_REQUIRED), autoSync = false),
            "$songs · ${resources.getString(AppR.string.playlist_source_sync_card_error)}"
        )
    }

    private fun config(vararg sources: PlaylistSyncSource, autoSync: Boolean = true) =
        PlaylistSyncConfig(playlistId = 10L, autoSyncEnabled = autoSync, sources = sources.toList())

    private fun source(id: Long, enabled: Boolean = true, status: PlaylistSyncSourceStatus = PlaylistSyncSourceStatus.SUCCESS) =
        PlaylistSyncSource(
            playlistId = 10L, sourceKey = "netease:playlist:$id", sourceType = PlaylistSyncSourceType.NETEASE_PLAYLIST,
            remoteId = id, displayName = "Source $id", enabled = enabled, lastStatus = status
        )
}
