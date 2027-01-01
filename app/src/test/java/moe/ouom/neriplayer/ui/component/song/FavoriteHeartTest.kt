package moe.ouom.neriplayer.ui.component.song

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FavoriteHeartTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun likedSongShowsAHeart() {
        rule.setContent { MaterialTheme { FavoriteHeart(liked = true) } }
        rule.onAllNodesWithContentDescription("Favorited").assertCountEquals(1)
    }

    @Test
    fun unlikedSongShowsNothing() {
        rule.setContent { MaterialTheme { FavoriteHeart(liked = false) } }
        rule.onAllNodesWithContentDescription("Favorited").assertCountEquals(0)
    }

    @Test
    fun `resolve heart liked merges local and netease by source`() {
        // 并集：任一满足即亮
        assertFalse(resolveFavoriteHeartLiked(localLiked = false, neteaseLiked = false, source = FavoriteHeartSource.BOTH))
        assertTrue(resolveFavoriteHeartLiked(localLiked = true, neteaseLiked = false, source = FavoriteHeartSource.BOTH))
        assertTrue(resolveFavoriteHeartLiked(localLiked = false, neteaseLiked = true, source = FavoriteHeartSource.BOTH))
        assertTrue(resolveFavoriteHeartLiked(localLiked = true, neteaseLiked = true, source = FavoriteHeartSource.BOTH))
        // 只看本地
        assertFalse(resolveFavoriteHeartLiked(localLiked = false, neteaseLiked = true, source = FavoriteHeartSource.LOCAL))
        assertTrue(resolveFavoriteHeartLiked(localLiked = true, neteaseLiked = false, source = FavoriteHeartSource.LOCAL))
        // 只看网易云
        assertFalse(resolveFavoriteHeartLiked(localLiked = true, neteaseLiked = false, source = FavoriteHeartSource.NETEASE))
        assertTrue(resolveFavoriteHeartLiked(localLiked = false, neteaseLiked = true, source = FavoriteHeartSource.NETEASE))
    }

    @Test
    fun `netease liked checks the original netease song id`() {
        val neteaseSong = SongItem(
            id = 1L, name = "Track", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 0L, coverUrl = null, channelId = "netease", audioId = "123"
        )
        assertTrue(isNeteaseLiked(neteaseSong, setOf(123L)))
        assertFalse(isNeteaseLiked(neteaseSong, setOf(456L)))
        // 未登录/未同步时为 null
        assertFalse(isNeteaseLiked(neteaseSong, null))

        val localSong = SongItem(
            id = 2L, name = "Local", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 0L, coverUrl = null,
            channelId = "local", localFilePath = "/storage/emulated/0/Music/local.mp3"
        )
        assertFalse(isNeteaseLiked(localSong, setOf(2L)))
    }
}
