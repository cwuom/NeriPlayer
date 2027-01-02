package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [28], application = Application::class)
class FavoriteSongLookupCompositionTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `editing another playlist keeps the prepared favorite index until favorites change`() {
        var reads = 0
        val songs = object : java.util.AbstractList<SongItem>() {
            override val size = 2_000
            override fun get(index: Int): SongItem {
                reads++
                return song(index + 1L)
            }
        }
        val favorites = LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "Favorites", songs)
        val other = LocalPlaylist(1L, "Other")
        var playlists by mutableStateOf(listOf(favorites, other))
        lateinit var latest: FavoriteSongLookup
        composeRule.setContent {
            val lookup = rememberFavoriteSongLookup(playlists, LocalContext.current)
            SideEffect { latest = lookup }
        }

        val original = composeRule.runOnIdle {
            assertTrue(latest.contains(song(2_000L)))
            reads = 0
            playlists = listOf(other.copy(name = "Renamed"), favorites)
            latest
        }
        composeRule.runOnIdle {
            assertEquals(0, reads)
            assertSame(original, latest)
            playlists = listOf(favorites.copy(songs = mutableListOf(song(3_000L))), other)
        }
        composeRule.runOnIdle {
            assertFalse(latest.contains(song(2_000L)))
            assertTrue(latest.contains(song(3_000L)))
            playlists = listOf(other)
        }
        composeRule.runOnIdle { assertFalse(latest.contains(song(3_000L))) }
    }

    @Test
    fun `lazy lists wait for the first row and replace the index when favorites arrive`() {
        var playlists by mutableStateOf(emptyList<LocalPlaylist>())
        lateinit var latest: Lazy<FavoriteSongLookup>
        composeRule.setContent {
            val lookup = rememberLazyFavoriteSongLookup(playlists, LocalContext.current)
            SideEffect { latest = lookup }
        }
        composeRule.runOnIdle {
            assertFalse(latest.isInitialized())
            assertFalse(latest.value.contains(song(1L)))
            playlists = listOf(LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "Favorites", mutableListOf(song(1L))))
        }
        composeRule.runOnIdle {
            assertFalse(latest.isInitialized())
            assertTrue(latest.value.contains(song(1L)))
        }
    }

    @Test
    fun `hearts keep the old index until the new one is ready`() {
        fun favorites(vararg ids: Long) =
            listOf(LocalPlaylist(FavoritesPlaylist.SYSTEM_ID, "Favorites", ids.map(::song).toMutableList()))
        var playlists by mutableStateOf(favorites(1L))
        val seen = mutableListOf<FavoriteSongLookup?>()
        composeRule.setContent {
            val lookup by rememberFavoriteHeartLookup(playlists, LocalContext.current)
            val current = lookup
            SideEffect { if (seen.lastOrNull() !== current || seen.isEmpty()) seen += current }
        }
        waitFor { seen.last()?.contains(song(1L)) == true }

        composeRule.runOnIdle { playlists = favorites(1L, 2L) }
        waitFor { seen.last()?.contains(song(2L)) == true }

        // 只有最开始没建好时是空的，之后一直有索引可用
        assertEquals(listOf(true, false, false), seen.map { it == null })
    }

    /** 索引在后台建好后要回主线程才会刷新界面，等的时候替它把主线程的活跑掉 */
    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntil(5_000) {
        composeRule.waitForIdle()
        condition()
    }

    private fun song(id: Long) = SongItem(
        id = id, name = "Song $id", artist = "Artist", album = "netease", albumId = 0L,
        durationMs = 60_000L, coverUrl = null, channelId = "netease", audioId = id.toString()
    )
}
