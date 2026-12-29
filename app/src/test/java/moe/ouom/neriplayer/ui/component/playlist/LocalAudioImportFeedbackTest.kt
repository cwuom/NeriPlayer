package moe.ouom.neriplayer.ui.component.playlist

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.ui.feedback.AppFeedbackHostEffect
import moe.ouom.neriplayer.ui.feedback.AppFeedbackRule
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportUiResult
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class LocalAudioImportFeedbackTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AppFeedbackRule()).around(composeRule)

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val repository = mock(LocalPlaylistRepository::class.java)
    private val added = listOf(
        SongItem(1L, "Song", "Artist", "Album", 1L, 1_000L, null).copy(syncMembershipTokens = listOf(SyncCausalToken("phone", 1L)))
    )

    @Before
    fun showNotices() = composeRule.setContent {
        val host = remember { SnackbarHostState() }
        AppFeedbackHostEffect(host)
        MaterialTheme { SnackbarHost(host) }
    }

    @Test
    fun `undoing an import takes back only what that import put into the library`() {
        undoTakesOut(LocalFilesPlaylist.SYSTEM_ID, any = true)

        showLocalAudioImportResult(application, repository, LocalAudioImportUiResult(1, failedCount = 0, addedSongs = added))
        pressUndo()

        notice(application.getString(AppR.string.local_audio_import_undone))
        // 按歌曲移除会把后来重新导入的同一个文件也拿掉
        runBlocking { verify(repository, never()).removeSongsFromPlaylistByIdentity(anyLong(), anyList()) }
    }

    @Test
    fun `songs that stay in the playlist are not reported as taken back`() {
        val playlist = LocalPlaylist(5L, "Road trip")
        undoTakesOut(playlist.id, any = false)

        showLocalAudioPlaylistAddResult(
            application, repository, LocalAudioImportUiResult(1, failedCount = 0, addedSongs = added), target = playlist
        )
        pressUndo()

        notice(application.getString(CoreCommonR.string.playlist_batch_export_undo_failed))
    }

    private fun undoTakesOut(playlistId: Long, any: Boolean) =
        runBlocking { `when`(repository.undoAddedSongs(playlistId, added)).thenReturn(any) }

    private fun pressUndo() {
        composeRule.waitForIdle()
        composeRule.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_undo)).performClick()
    }

    private fun notice(text: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text).assertIsDisplayed()
    }
}
