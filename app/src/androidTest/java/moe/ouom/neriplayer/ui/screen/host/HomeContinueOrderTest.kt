package moe.ouom.neriplayer.ui.screen.host

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.playback.start.PlaybackStartWatch
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 用真实的记录走一遍：只点开卡片不挪位置，在它的页面里点了歌才到最前 */
@RunWith(AndroidJUnit4::class)
class HomeContinueOrderTest {
    @get:Rule
    val compose = createComposeRule()

    private val token = UUID.randomUUID().toString().take(6)
    private val usage by lazy { AppContainer.playlistUsageRepo }
    private val library by lazy { LocalPlaylistRepository.getInstance(InstrumentationRegistry.getInstrumentation().targetContext) }
    private val playlists = mutableListOf<LocalPlaylist>()

    @Before
    fun seed() {
        assumeComposeHostAvailable()
        val now = System.currentTimeMillis()
        runBlocking {
            check(library.awaitInitialized())
            listOf("Older", "Newer").forEachIndexed { index, name ->
                val song = SongItem(now + index, "$name song $token", "Artist", "Album", 0L, 180_000L, null)
                playlists += library.createPlaylistWithPreparedSongs("$name $token", listOf(song))
            }
        }
        playlists.forEachIndexed { index, playlist ->
            usage.recordOpen(playlist.id, playlist.name, null, 1, source = PlaylistUsageRepository.SOURCE_LOCAL, now = now - 60_000L + index)
        }
        compose.waitUntil(20_000L) { cards().size == 2 }
    }

    @After
    fun clean() {
        playlists.forEach { playlist ->
            runBlocking { library.deletePlaylist(playlist.id) }
            usage.removeEntry(playlist.id, PlaylistUsageRepository.SOURCE_LOCAL)
        }
    }

    @Test
    fun aCardMovesToTheFrontWhenItsOwnPageStartsPlaying() {
        val (older, newer) = playlists
        val homeShown = mutableStateOf(true)
        val played = mutableListOf<String>()
        var admits = false
        compose.setContent {
            val entries by usage.frequentPlaylistsFlow.collectAsStateWithLifecycle()
            val tabs = rememberSaveableStateHolder()
            MaterialTheme {
                if (homeShown.value) tabs.SaveableStateProvider("home") {
                    HomeHostScreen(
                        showTrendingCard = false,
                        showRadarCard = false,
                        showRecommendedCard = false,
                        showBilibiliCard = false,
                        homeUsageEntries = entries.filter { entry -> playlists.any { it.id == entry.id } },
                        offlineMode = true,
                        onSongClickWithSourceRoute = { songs, index, _ ->
                            played += songs[index].name
                            val onStarting = PlaybackStartWatch.take()
                            if (admits) onStarting?.invoke()
                        }
                    )
                }
            }
        }
        waitForText(older.name)
        compose.onNode(hasText(older.name) and hasClickAction()).performClick()
        val song = older.songs.single().name
        waitForText(song)
        compose.waitUntil(20_000L) { cards().single { it.id == older.id }.openCount == 2 }
        assertEquals("opening a card leaves it in its place", listOf(newer.id, older.id), cards().map { it.id })

        compose.runOnIdle { homeShown.value = false }
        compose.waitForIdle()
        compose.runOnIdle { homeShown.value = true }
        waitForText(song)
        compose.onNodeWithText(song).performClick()
        compose.waitUntil(20_000L) { played.size == 1 }
        compose.runOnIdle { admits = true }
        assertEquals("the player turned it down", newer.id, cards().first().id)
        compose.onNodeWithText(song).performClick()

        compose.waitUntil("the card moves to the front", 20_000L) { cards().first().id == older.id }
        assertEquals(listOf(song, song), compose.runOnIdle { played.toList() })
        assertEquals("playing is not another open", 2, cards().first().openCount)
    }

    private fun cards() = usage.frequentPlaylistsFlow.value.filter { entry -> playlists.any { it.id == entry.id } }

    private fun waitForText(text: String) =
        compose.waitUntil(20_000L) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
}
