package moe.ouom.neriplayer.ui.screen.playlist.completion

import android.app.Application
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.local.songinfo.OnlineSongInfoStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stats.TrackStat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [28], application = Application::class)
class SavedSongInfoProjectionTest {
    @get:Rule val composeRule = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a platform playlist follows what is saved and restored`() {
        val store = OnlineSongInfoStore(File(folder.root, "info.jsonl"), CoroutineScope(Dispatchers.IO))
        val listed = listOf(cloudSong(1, coverUrl = null), cloudSong(2))
        var shown = emptyList<SongItem>()
        composeRule.setContent {
            val songs = rememberWithSavedInfo(listed, store)
            SideEffect { shown = songs }
        }
        composeRule.runOnIdle { assertEquals(listed, shown) }

        runBlocking { store.remember(listed.first().copy(customCoverUrl = "https://album/cover.jpg")) }
        composeRule.runOnIdle { assertEquals(listOf("https://album/cover.jpg", null), shown.map { it.customCoverUrl }) }

        runBlocking { store.remember(listed.first()) }
        composeRule.runOnIdle { assertEquals(listed, shown) }
    }

    @Test
    fun `a ranking shows the name the song has now`() {
        val stat = TrackStat(
            id = 7L, name = "【4K】晴天MV", artist = "搬运工", album = "Bilibili|BV7", coverUrl = "https://video/7.jpg", durationMs = 1L,
            totalListenMs = 1L, playCount = 3, lastPlayedAt = 1L, firstPlayedAt = 1L, mediaUri = null, localFilePath = null,
            localFileName = null, customName = null, customArtist = null, customCoverUrl = null, identityKey = "7"
        )
        val shown = stat.showing(video(7).copy(customName = "晴天", customArtist = "周杰伦", customCoverUrl = "https://album/cover.jpg"))
        assertEquals(stat.copy(customName = "晴天", customArtist = "周杰伦", customCoverUrl = "https://album/cover.jpg"), shown)
    }
}
