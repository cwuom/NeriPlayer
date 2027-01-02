package moe.ouom.neriplayer.ui.component.song

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartColors
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    private val neteaseSong = SongItem(
        id = 1L, name = "Track", artist = "Artist", album = "Album", albumId = 0L,
        durationMs = 0L, coverUrl = null, channelId = "netease", audioId = "123"
    )

    @Test
    fun `the heart follows both the local favorites and the NetEase likes`() {
        var liked by mutableStateOf(false)
        var look by mutableStateOf(FavoriteHeartLook())
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalFavoriteHeartLook provides look) {
                    SongTitleWithFavoriteHeart(neteaseSong, liked, TextStyle.Default)
                }
            }
        }
        fun hearts(count: Int) {
            rule.onNodeWithText("Track").assertIsDisplayed()
            rule.onAllNodesWithContentDescription("Favorited").assertCountEquals(count)
        }

        hearts(0)
        liked = true
        hearts(1)
        liked = false
        hearts(0)
        look = look.copy(neteaseIds = setOf(123L), filled = false)
        hearts(1)
    }

    @Test
    fun `no heart when they are turned off or the whole page is favorites`() {
        var allLiked by mutableStateOf(false)
        var look by mutableStateOf(FavoriteHeartLook(neteaseIds = setOf(123L)))
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalFavoriteHeartLook provides look) {
                    FavoriteHeartScope(allLiked) { SongTitleWithFavoriteHeart(neteaseSong, true, TextStyle.Default) }
                }
            }
        }
        fun hearts(count: Int) {
            rule.onNodeWithText("Track").assertIsDisplayed()
            rule.onAllNodesWithContentDescription("Favorited").assertCountEquals(count)
        }

        hearts(1)
        allLiked = true
        hearts(0)
        allLiked = false
        hearts(1)
        look = look.copy(enabled = false)
        hearts(0)
    }

    @Test
    fun `each source only looks at its own favorites`() {
        val here = FavoriteHeartLook(source = FavoriteHeartSource.LOCAL, neteaseIds = setOf(123L))
        assertTrue(here.marks(neteaseSong, localLiked = true))
        assertFalse(here.marks(neteaseSong, localLiked = false))

        val netease = here.copy(source = FavoriteHeartSource.NETEASE)
        assertTrue(netease.marks(neteaseSong, localLiked = false))
        assertFalse(netease.copy(neteaseIds = setOf(456L)).marks(neteaseSong, localLiked = true))

        val both = here.copy(source = FavoriteHeartSource.BOTH)
        assertTrue(both.marks(neteaseSong, localLiked = false))
        assertTrue(both.copy(neteaseIds = null).marks(neteaseSong, localLiked = true))
        assertFalse(both.copy(neteaseIds = null).marks(neteaseSong, localLiked = false))
    }

    @Test
    fun `a file without a NetEase origin never matches a NetEase like`() {
        val localSong = SongItem(
            id = 2L, name = "Local", artist = "Artist", album = "Album", albumId = 0L,
            durationMs = 0L, coverUrl = null, channelId = "local", localFilePath = "/storage/emulated/0/Music/local.mp3"
        )
        assertFalse(FavoriteHeartLook(neteaseIds = setOf(2L)).marks(localSong, localLiked = false))
    }

    @Test
    fun `the default color is softer than the player heart and stays readable on both themes`() {
        val onDark = favoriteHeartColor(FavoriteHeartColors.DEFAULT, darkSurface = true)
        val onLight = favoriteHeartColor(FavoriteHeartColors.DEFAULT, darkSurface = false)

        listOf(onDark, onLight).forEach { assertTrue("$it", it.chroma() < Color(0xFFFF3B00).chroma() * 0.6f) }
        // 图标和底色至少要有 3:1 的对比
        assertTrue(contrast(onDark, Color(0xFF1C1B1F)) >= 3f)
        assertTrue(contrast(onLight, Color(0xFFF3EDF7)) >= 3f)
        assertNotEquals(onDark, onLight)
    }

    @Test
    fun `a chosen color is used as it is on both themes`() {
        listOf(true, false).forEach { dark ->
            assertEquals(Color(0xFFFF3B00), favoriteHeartColor("FF3B00", dark))
            assertEquals(favoriteHeartColor(FavoriteHeartColors.DEFAULT, dark), favoriteHeartColor("nonsense", dark))
        }
    }

    @Test
    fun `the theme choice changes together with the theme`() {
        var primary by mutableStateOf(Color(0xFF3366CC))
        var heart = Color.Unspecified
        rule.setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = primary)) { heart = favoriteHeartColor(FavoriteHeartColors.THEME) }
        }
        rule.runOnIdle {
            assertEquals(Color(0xFF3366CC), heart)
            primary = Color(0xFF2E7D32)
        }
        rule.runOnIdle { assertEquals(Color(0xFF2E7D32), heart) }
    }

    private fun Color.chroma(): Float = maxOf(red, green, blue) - minOf(red, green, blue)

    private fun contrast(first: Color, second: Color): Float {
        val (dark, light) = listOf(first.luminance(), second.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }
}
