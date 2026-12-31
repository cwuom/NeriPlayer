package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.app.Application
import android.content.Context
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.ui.pictures.PagePictures
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NeteaseSourceLinkSheetTest {
    @get:Rule val compose = createComposeRule()

    private val title = ApplicationProvider.getApplicationContext<Context>().getString(AppR.string.playlist_source_link_title)
    private val source = PlaylistSyncSource(10L, "netease:playlist:50", PlaylistSyncSourceType.NETEASE_PLAYLIST, 50L, displayName = "Evening")
    private var changed: Pair<Long, Boolean>? = null
    private lateinit var window: View

    private fun show(target: Long? = null) {
        compose.setContent {
            window = LocalView.current.rootView
            MaterialTheme {
                Surface {
                    PlaylistSourceSyncSheetContent(
                        playlistName = "Sleep",
                        config = PlaylistSyncConfig(10L, sources = listOf(source, source.copy(
                            sourceType = PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER,
                            remoteId = 51L, sourceKey = "bili:fav:51", displayName = "Videos"
                        ))),
                        loading = false, syncing = false, offlineMode = false, resultMessage = null,
                        onSyncNow = {}, onToggleAutoSync = {}, onToggleSource = { _, _ -> },
                        onRemoveSource = { _, _ -> }, onOpenPicker = {}, neteaseTarget = target,
                        onToggleTarget = { id, enabled -> changed = id to enabled }
                    )
                }
            }
        }
    }

    @Test
    fun writingIsOffByDefaultAndOnlyOfferedForNetEase() {
        show()
        compose.runOnIdle { PagePictures.save("playlist-netease-source", window) }
        compose.onNodeWithContentDescription("$title · Videos").assertDoesNotExist()
        compose.onNodeWithContentDescription("$title · Evening").assertIsOff().performClick()
        assertEquals(50L to true, changed)
    }

    @Test
    fun writingCanBeStoppedIndependently() {
        show(50L)
        compose.onNodeWithContentDescription("$title · Evening").assertIsOn().performClick()
        assertEquals(50L to false, changed)
    }
}
