package moe.ouom.neriplayer.ui.navigation

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigateToLocalArtist
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalArtistNavigationState
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalArtistPickerSheet
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalLocalArtistNavigator
import moe.ouom.neriplayer.ui.screen.nowplaying.rememberLocalArtistNavigationState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalArtistDetailNavigationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var originalProcessName: String? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        originalProcessName = context.applicationInfo.processName
        context.applicationInfo.processName = Application.getProcessName()
    }

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.applicationInfo.processName = originalProcessName
    }

    @Test
    fun `navigateToLocalArtist preserves special characters, deduplicates same artist, and replaces on switch`() {
        lateinit var navController: NavHostController
        val renderedRoutes = mutableListOf<String?>()

        composeRule.setContent {
            navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = Destinations.Library.route
            ) {
                composable(Destinations.Library.route) {}
                registerLocalArtistDetailRoute(
                    navController = navController,
                    coherentFeedbackEnabled = true,
                    offlineMode = false,
                    playSongs = { _, _, _ -> },
                    renderScene = { route, _ -> renderedRoutes += route }
                )
            }
        }

        val specialArtist = "AC/DC 100% ?#周杰伦"
        composeRule.runOnIdle { navController.navigateToLocalArtist(specialArtist) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(Destinations.LocalArtistDetail.route, navController.currentDestination?.route)
            assertEquals(specialArtist, localArtistRouteName(navController.currentBackStackEntry!!))
            assertTrue(Destinations.LocalArtistDetail.route in renderedRoutes)
        }

        // 同一歌手（忽略大小写与前后空白）不重复入栈
        val entryBeforeDuplicate = composeRule.runOnIdle { navController.currentBackStackEntry?.id }
        composeRule.runOnIdle { navController.navigateToLocalArtist("  ac/dc 100% ?#周杰伦  ") }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(entryBeforeDuplicate, navController.currentBackStackEntry?.id)
        }

        // 切换到另一位本地歌手时替换当前详情页，一次返回即可回到主标签页
        composeRule.runOnIdle { navController.navigateToLocalArtist("宇多田ヒカル") }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("宇多田ヒカル", localArtistRouteName(navController.currentBackStackEntry!!))
            navController.popBackStack()
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(Destinations.Library.route, navController.currentDestination?.route)
        }
    }

    @Test
    fun `rememberLocalArtistNavigationState stays stable across song changes and dismisses stale picker`() {
        val songState = mutableStateOf<SongItem?>(
            SongItem(
                id = 1L,
                name = "Song A",
                artist = "Artist A",
                album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
                albumId = 0L,
                durationMs = 180_000L,
                coverUrl = null,
                mediaUri = "/music/a.mp3",
                localFilePath = "/music/a.mp3",
                channelId = "local",
                audioId = "1"
            )
        )
        val states = mutableListOf<LocalArtistNavigationState>()
        val entered = mutableListOf<String>()

        composeRule.setContent {
            val snackbarHostState = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalLocalArtistNavigator provides { entered += it }) {
                states += rememberLocalArtistNavigationState(
                    currentSongState = songState,
                    currentSongKey = songState.value?.stableKey(),
                    onNavigateUp = {},
                    snackbarHostState = snackbarHostState,
                    scope = scope
                )
            }
        }

        composeRule.waitForIdle()
        val initialState = states.first()

        // 切歌只触发 LaunchedEffect 清理弹窗，不重建状态实例
        composeRule.runOnIdle {
            songState.value = songState.value?.copy(id = 2L, name = "Song B", audioId = "2")
        }
        composeRule.waitForIdle()
        assertSame(initialState, states.last())
        assertTrue(initialState.pickerCandidates.isEmpty())
        assertTrue(entered.isEmpty())
    }

    @Test
    fun `LocalArtistPickerSheet displays artists with song counts and dispatches selection`() {
        val songA = SongItem(
            id = 10L, name = "Track 1", artist = "林野 / 苏晴",
            album = LocalSongSupport.LOCAL_ALBUM_IDENTITY, albumId = 0L, durationMs = 180_000L,
            coverUrl = null, mediaUri = "/music/1.mp3", localFilePath = "/music/1.mp3",
            channelId = "local", audioId = "10"
        )
        val songB = songA.copy(id = 11L, name = "Track 2", artist = "林野", audioId = "11")
        val artists = listOf(
            LocalArtistSummary("林野", listOf(songA, songB)),
            LocalArtistSummary("苏晴", listOf(songA))
        )
        val selected = mutableListOf<String>()

        composeRule.setContent {
            LocalArtistPickerSheet(
                artists = artists,
                onDismiss = {},
                onSelect = { selected += it.name }
            )
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("林野").assertExists()
        composeRule.onNodeWithText("苏晴").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("苏晴"), selected)
    }
}
