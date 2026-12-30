package moe.ouom.neriplayer.ui.screen

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.nowplaying.edit.rememberSongBeingEdited
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class EditedSongCopyTest {
    @get:Rule val rule = createComposeRule()

    private val online = SongItem(8L, "Song", "Artist", "Netease", 2L, 60_000L, null, channelId = "netease", audioId = "8")
    private val download = online.copy(
        mediaUri = "/music/8.flac", localFilePath = "/music/8.flac", localFileName = "8.flac", sourceStableKey = online.stableKey()
    )
    private val playing = MutableStateFlow<SongItem?>(download)
    private val queue = MutableStateFlow(listOf(download, online))
    private var edited: SongItem? = null

    @Before
    fun openSheet() {
        // 编辑框拿到的歌就是在播的歌
        rule.setContent {
            val shown by playing.collectAsState()
            edited = shown?.let { rememberSongBeingEdited(it, playing, queue) }
        }
        rule.runOnIdle { assertEquals(download, edited) }
    }

    @Test
    fun `the sheet stays on its copy when playback moves on to the other copy`() {
        playing.value = online
        rule.runOnIdle { assertEquals(download, edited) }

        val saved = download.copy(customName = "Saved meanwhile")
        queue.value = listOf(saved, online)
        rule.runOnIdle { assertEquals("its own changes still arrive", saved, edited) }

        queue.value = listOf(online)
        rule.runOnIdle { assertEquals("the copy left the queue", download.localFilePath, edited?.localFilePath) }
    }

    @Test
    fun `another song takes over the sheet as before`() {
        val next = online.copy(id = 9L, audioId = "9", name = "Next")

        playing.value = next
        rule.runOnIdle { assertEquals(next, edited) }

        playing.value = online
        rule.runOnIdle { assertEquals("the sheet opened again for the online copy", online, edited) }
    }
}
