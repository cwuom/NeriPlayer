package moe.ouom.neriplayer.ui.screen.server.album

import android.app.Application
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ServerAlbumSongMenuItemsTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val serverItems = listOf(
        CoreCommonR.string.server_rating, CoreCommonR.string.server_similar_play, CoreCommonR.string.server_share_link
    )

    private fun open(song: SongItem, serverAction: (() -> Unit)?) {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                Surface {
                    ServerAlbumSongMenu(
                        song, favorite = false, favoriteBusy = false, downloaded = false,
                        onFavorite = {}, onDownload = {}, onAddToPlaylist = {}, onPlayNext = {}, onAddToQueue = {},
                        onPlaySimilar = serverAction, onShare = serverAction
                    )
                }
            }
        }
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.cd_more_actions)).performClick()
        rule.onNodeWithText(context.getString(CoreCommonR.string.playlist_add_to)).assertIsDisplayed()
    }

    @Test
    fun `a song of a music server can be rated, shared and used to find similar songs`() {
        val ref = ServerSongRef("9e8a8fc4-1e35-4b5a-884d-8bb2423cc791", "a")
        open(SongItem(ref.numericId, "a", "", "", 0L, 1L, null, mediaUri = ref.mediaUri,
            channelId = ServerSongRef.CHANNEL, audioId = ref.audioId)) {}
        serverItems.forEach { rule.onNodeWithText(context.getString(it)).assertExists() }
    }

    @Test
    fun `a song of a mod is not offered what only a music server can do`() {
        val ref = ModSongRef("com.example.radio", "a")
        open(SongItem(ref.numericId, "a", "", "", 0L, 1L, null, mediaUri = ref.mediaUri,
            channelId = ModSongRef.CHANNEL, audioId = ref.audioId), serverAction = null)
        serverItems.forEach { rule.onNodeWithText(context.getString(it)).assertDoesNotExist() }
    }
}
