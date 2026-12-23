package moe.ouom.neriplayer.ui.screen.playlist.completion

import android.app.Application
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.identity.stableKey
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
    fun `a ranking shows the name the song has now instead of the one it was played with`() {
        val store = OnlineSongInfoStore(File(folder.root, "info.jsonl"), CoroutineScope(Dispatchers.IO))
        val online = video(7)
        val stats = listOf(played(online, "认错了"), played(video(8), "七里香"))
        var shown = emptyList<TrackStat>()
        composeRule.setContent {
            val songs = rememberSongsAsSaved(stats, store)
            SideEffect { shown = stats.mapIndexed { index, stat -> stat.showing(songs[index]) } }
        }
        composeRule.runOnIdle { assertEquals(stats, shown) }

        runBlocking { store.remember(online.copy(customName = "晴天", customArtist = "周杰伦", customCoverUrl = "https://album/cover.jpg")) }
        composeRule.runOnIdle {
            assertEquals(stats[0].copy(customName = "晴天", customArtist = "周杰伦", customCoverUrl = "https://album/cover.jpg"), shown[0])
            assertEquals("nothing newer is known about it", stats[1], shown[1])
        }

        runBlocking { store.remember(online) }
        composeRule.runOnIdle { assertEquals(listOf(null, "七里香"), shown.map { it.customName }) }
    }

    private fun played(song: SongItem, customName: String) = TrackStat(
        id = song.id, name = song.name, artist = song.artist, album = song.album, coverUrl = song.coverUrl, durationMs = 1L,
        totalListenMs = 1L, playCount = 3, lastPlayedAt = 1L, firstPlayedAt = 1L, mediaUri = null, localFilePath = null,
        localFileName = null, customName = customName, customArtist = null, customCoverUrl = null, identityKey = song.stableKey()
    )
}
