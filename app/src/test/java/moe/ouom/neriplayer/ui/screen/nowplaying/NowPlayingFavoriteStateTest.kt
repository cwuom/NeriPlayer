package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteSync
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteWriteResult
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NowPlayingFavoriteStateTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val song = SongItem(
        id = 1L, name = "song", artist = "artist", album = "album", albumId = 0L,
        durationMs = 1_000L, coverUrl = null, channelId = "netease", audioId = "1"
    )
    private var playlists by mutableStateOf(favorites())
    private var account by mutableStateOf<NeteaseFavoriteSync.FavoriteState?>(null)
    private val sent = mutableListOf<Pair<Boolean, CompletableDeferred<NeteaseFavoriteWriteResult>>>()
    private val failures = mutableListOf<String?>()
    private lateinit var heart: NowPlayingFavoriteState

    @Test
    fun `saving on both sides lights the heart without waiting for NetEase`() {
        render(FavoriteTarget.BOTH)
        // 云端读到的收藏不影响红心，它只看本机
        rule.runOnIdle { account = NeteaseFavoriteSync.FavoriteState(9L, emptySet()) }

        tap()
        assertHeart(lit = true)
        saveHere(song)
        assertHeart(lit = true)

        tap()
        assertHeart(lit = false)
        saveHere()
        assertHeart(lit = false)

        answer(0, NeteaseFavoriteWriteResult.Saved)
        answer(1, NeteaseFavoriteWriteResult.Saved)
        assertHeart(lit = false)
        assertEquals(listOf(true, false), sent.map { it.first })
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a refusal keeps the heart this device saved and says why`() {
        render(FavoriteTarget.BOTH)
        tap()
        saveHere(song)

        answer(0, NeteaseFavoriteWriteResult.Failed("操作过于频繁"))

        assertHeart(lit = true)
        assertEquals(listOf<String?>("操作过于频繁"), failures)
    }

    @Test
    fun `the heart goes back when this device could not save it`() {
        render(FavoriteTarget.BOTH)
        tap()
        assertHeart(lit = true)

        answer(0, NeteaseFavoriteWriteResult.Failed(null))

        assertHeart(lit = false)
        assertEquals(listOf<String?>(null), failures)
    }

    @Test
    fun `saving only on NetEase shows the tap at once and takes it back when refused`() {
        render(FavoriteTarget.NETEASE)
        tap()
        assertHeart(lit = true)
        tap()
        assertEquals("one change at a time", 1, sent.size)

        answer(0, NeteaseFavoriteWriteResult.Failed("操作过于频繁"))
        assertHeart(lit = false)
        assertEquals(listOf<String?>("操作过于频繁"), failures)

        tap()
        rule.runOnIdle { account = NeteaseFavoriteSync.FavoriteState(9L, setOf(1L)) }
        answer(1, NeteaseFavoriteWriteResult.Saved)
        assertHeart(lit = true)
    }

    @Test
    fun `hearts kept on this device never go to NetEase`() {
        render(FavoriteTarget.LOCAL)
        rule.runOnIdle { assertNull(heart.onRemoteClick) }
    }

    private fun render(target: FavoriteTarget) {
        rule.setContent {
            heart = rememberNowPlayingFavorite(
                song, playlists, localPlaylistsReady = true, remoteActionsEnabled = true,
                netease = NowPlayingNeteaseAccount(target, account) { _, like, _ ->
                    CompletableDeferred<NeteaseFavoriteWriteResult>().also { sent += like to it }.await()
                }
            ) { failures += it }
        }
        assertHeart(lit = false)
    }

    private fun tap() = rule.runOnIdle { checkNotNull(heart.onRemoteClick)() }

    private fun saveHere(vararg songs: SongItem) = rule.runOnIdle { playlists = favorites(*songs) }

    private fun answer(index: Int, result: NeteaseFavoriteWriteResult) =
        rule.runOnIdle { assertTrue(sent[index].second.complete(result)) }

    private fun assertHeart(lit: Boolean) = rule.runOnIdle {
        if (lit) assertTrue(heart.liked) else assertFalse(heart.liked)
        assertTrue(heart.enabled)
    }

    private fun favorites(vararg songs: SongItem) = listOf(
        LocalPlaylist(
            id = FavoritesPlaylist.SYSTEM_ID, name = FavoritesPlaylist.currentName(context), songs = songs.toMutableList()
        )
    )
}
