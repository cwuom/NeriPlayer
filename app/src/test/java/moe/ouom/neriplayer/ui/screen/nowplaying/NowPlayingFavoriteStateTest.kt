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
    private val sent = mutableListOf<Sent>()
    private val failures = mutableListOf<String?>()
    private lateinit var heart: NowPlayingFavoriteState

    private class Sent(val like: Boolean, val onSavedHere: () -> Unit) {
        val answer = CompletableDeferred<NeteaseFavoriteWriteResult>()
    }

    @Test
    fun `saving on both sides lights the heart without waiting for NetEase`() {
        render(FavoriteTarget.BOTH)
        // 云端读到的收藏不影响红心，它只看本机
        rule.runOnIdle { account = NeteaseFavoriteSync.FavoriteState(9L, emptySet()) }

        tap()
        assertHeart(lit = true)
        saveHere(0, song)
        assertHeart(lit = true)

        tap()
        assertHeart(lit = false)
        saveHere(1)
        assertHeart(lit = false)

        answer(0, NeteaseFavoriteWriteResult.Saved)
        answer(1, NeteaseFavoriteWriteResult.Saved)
        assertHeart(lit = false)
        assertEquals(listOf(true, false), sent.map { it.like })
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `an earlier tap that finishes late does not change what the last one shows`() {
        render(FavoriteTarget.BOTH)
        tap()
        tap()
        assertHeart(lit = false)

        saveHere(0, song)
        assertHeart(lit = false)
        answer(0, NeteaseFavoriteWriteResult.Failed(null))
        assertHeart(lit = false)

        saveHere(1)
        assertHeart(lit = false)
    }

    @Test
    fun `a refusal keeps the heart this device saved and says why`() {
        render(FavoriteTarget.BOTH)
        tap()
        saveHere(0, song)

        answer(0, NeteaseFavoriteWriteResult.Failed("操作过于频繁"))

        assertHeart(lit = true)
        assertEquals(listOf<String?>("操作过于频繁"), failures)
    }

    @Test
    fun `the heart stays lit while the player's list is still catching up`() {
        render(FavoriteTarget.BOTH)
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { checkNotNull(heart.onRemoteClick)() }
        rule.mainClock.advanceTimeByFrame()
        rule.runOnUiThread { sent[0].onSavedHere() }
        sent[0].answer.complete(NeteaseFavoriteWriteResult.Failed(null))
        repeat(5) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(heart.liked)
        }

        rule.runOnUiThread { playlists = favorites(song) }
        rule.mainClock.autoAdvance = true
        assertHeart(lit = true)
        assertEquals(listOf<String?>(null), failures)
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
    fun `saving only on NetEase shows the last tap at once and takes it back when refused`() {
        render(FavoriteTarget.NETEASE)
        tap()
        assertHeart(lit = true)
        answer(0, NeteaseFavoriteWriteResult.Failed("操作过于频繁"))
        assertHeart(lit = false)
        assertEquals(listOf<String?>("操作过于频繁"), failures)

        tap()
        tap()
        assertHeart(lit = false)
        rule.runOnIdle { account = NeteaseFavoriteSync.FavoriteState(9L, setOf(1L)) }
        answer(1, NeteaseFavoriteWriteResult.Saved)
        assertHeart(lit = false)
        rule.runOnIdle { account = NeteaseFavoriteSync.FavoriteState(9L, emptySet()) }
        answer(2, NeteaseFavoriteWriteResult.Saved)
        assertHeart(lit = false)
        assertEquals(listOf(true, true, false), sent.map { it.like })
    }

    @Test
    fun `hearts kept on this device never go to NetEase`() {
        render(FavoriteTarget.LOCAL)
        rule.runOnIdle { assertNull(heart.onRemoteClick) }
    }

    @Test
    fun `the heart of a podcast episode only follows this device`() {
        val episode = song.copy(artist = "Night Harbour", album = "NeteaseNight Harbour")
        render(FavoriteTarget.NETEASE, episode)
        rule.runOnIdle { account = NeteaseFavoriteSync.FavoriteState(9L, setOf(1L)) }
        assertHeart(lit = false)
        rule.runOnIdle { assertNull(heart.onRemoteClick) }

        rule.runOnIdle { playlists = favorites(episode) }
        assertHeart(lit = true)
    }

    private fun render(target: FavoriteTarget, song: SongItem = this.song) {
        rule.setContent {
            heart = rememberNowPlayingFavorite(
                song, playlists, localPlaylistsReady = true, remoteActionsEnabled = true,
                netease = NowPlayingNeteaseAccount(target, account) { _, like, _, onSavedHere ->
                    Sent(like, onSavedHere).also { sent += it }.answer.await()
                }
            ) { failures += it }
        }
        assertHeart(lit = false)
    }

    private fun tap() = rule.runOnIdle { checkNotNull(heart.onRemoteClick)() }

    private fun saveHere(index: Int, vararg songs: SongItem) = rule.runOnIdle {
        playlists = favorites(*songs)
        sent[index].onSavedHere()
    }

    private fun answer(index: Int, result: NeteaseFavoriteWriteResult) =
        rule.runOnIdle { assertTrue(sent[index].answer.complete(result)) }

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
