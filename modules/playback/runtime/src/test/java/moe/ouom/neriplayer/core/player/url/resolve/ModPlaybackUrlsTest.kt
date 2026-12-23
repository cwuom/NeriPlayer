package moe.ouom.neriplayer.core.player.url.resolve

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.runtime.source.retrySongUrlResolution
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAction
import moe.ouom.neriplayer.data.model.extension.ModFileInfo
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModNetworkException
import moe.ouom.neriplayer.data.model.extension.ModPreview
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.extension.ModUrlRequest
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.PlaybackQualityOption
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModPlaybackUrlsTest {
    private val audio = FakeModAudio()
    private val shown = mutableListOf<PlayerEvent.ShowError>()
    private var online = true
    private var stored = emptyMap<String, SongUrlResult.Success>()
    private val events = object : PlaybackUrlEventsPort {
        override fun getLocalizedString(resId: Int, vararg args: Any): String = "res-$resId"
        override fun postPlayerEvent(event: PlayerEvent) {
            shown += event as PlayerEvent.ShowError
        }
    }
    private val urls = ModPlaybackUrls({ audio }, { "exhigh" }, { online }, events, { 1_000L })

    private suspend fun resolve(budget: SongUrlRetryBudget = SongUrlRetryBudget(), suppressError: Boolean = false): SongUrlResult =
        retrySongUrlResolution(budget.maxRetries, shouldRetry = budget::allowsRetry) { attempt ->
            urls.resolveOwnSong(SONG, suppressError, RefreshResolverSideEffects(), budget, attempt + 1) { stored[it] }
        }

    private suspend fun played(stream: ModStream): SongUrlResult.Success {
        audio.own = { stream }
        return resolve() as SongUrlResult.Success
    }

    private suspend fun failing(error: IOException, budget: SongUrlRetryBudget = SongUrlRetryBudget()): Int {
        audio.requests.clear()
        shown.clear()
        audio.own = { throw error }
        assertEquals(SongUrlResult.Failure, resolve(budget))
        return audio.requests.size
    }

    @Test
    fun `how often a failure is tried again depends on what it was`() = runTest {
        assertEquals("a dropped connection counts like on the platforms", 6, failing(ModNetworkException("reset")))
        assertEquals("one more try for a mod that hangs", 2, failing(IOException(SocketTimeoutException("slow"))))
        assertEquals("the mod has already said why", 1, failing(ModSongRefusedException("member")))
        assertEquals(1, failing(ModUnavailableException()))
    }

    @Test
    fun `every failure is explained once in its own words`() = runTest {
        val action = ModAction("a.b", login = true)
        failing(ModSongRefusedException("login", "Sign in to listen", action))
        assertEquals(listOf(PlayerEvent.ShowError("Sign in to listen", action)), shown)
        failing(ModSongRefusedException("login", action = action))
        assertEquals("res-${CoreCommonR.string.mod_play_sign_in}", shown.single().message)
        failing(ModSongRefusedException("region"))
        assertEquals("res-${CoreCommonR.string.mod_play_refused}", shown.single().message)
        failing(ModUnavailableException())
        assertEquals("res-${CoreCommonR.string.mod_song_unavailable}", shown.single().message)
        failing(ModNetworkException("reset"))
        assertEquals("res-${CoreCommonR.string.player_playback_network_error}", shown.single().message)
    }

    @Test
    fun `without a network only what the mod itself knows is shown`() = runTest {
        online = false
        failing(ModNetworkException("reset"))
        assertTrue("the player already waits for the network", shown.isEmpty())
        failing(ModSongRefusedException("purchase", "Not in your library"))
        assertEquals("Not in your library", shown.single().message)
        audio.offline = true
        failing(ModNetworkException("reset"))
        assertEquals("a server at home has nothing to do with the internet", 1, shown.size)
    }

    @Test
    fun `the mod learns why it is asked and what failed before`() = runTest {
        val request = ModUrlRequest(ModUrlReason.Refresh, ModRejectedUrl("https://cdn.example/old", 403))
        failing(ModSongRefusedException("limit", "Too many"), SongUrlRetryBudget(modRequest = request))
        assertEquals(listOf(request), audio.requests)
    }

    @Test
    fun `the reason is kept for the mods that decide what happens next`() = runTest {
        val budget = SongUrlRetryBudget()
        failing(ModSongRefusedException("member", "Members only"), budget)
        assertEquals(PlaybackLimit(PlaybackLimit.Kind.Refused, "member", "Members only"), budget.limit)
        assertEquals(SongUrlFailureKind.DEFINITIVE, budget.lastFailureKind)
        failing(ModUnavailableException(), budget)
        assertNull("an old reason does not stick to a new failure", budget.limit)
    }

    @Test
    fun `a file stored at another level is played when the source gives nothing`() = runTest {
        val copy = SongUrlResult.Success("http://offline.cache/mod-1-standard")
        audio.otherKeys = listOf("mod-1-high", "mod-1-standard", "mod-1-hires")
        stored = mapOf("mod-1-standard" to copy, "mod-1-hires" to SongUrlResult.Success("http://offline.cache/mod-1-hires"))
        audio.own = { throw ModNetworkException("reset") }
        online = false
        assertEquals("the closest one below, and without waiting", copy, resolve())
        assertEquals(1, audio.requests.size)
        online = true
        audio.requests.clear()
        assertEquals("the source gets all its chances first", copy, resolve())
        assertEquals(6, audio.requests.size)
        assertTrue("it plays, so there is nothing to explain", shown.isEmpty())
        stored = emptyMap()
        failing(ModNetworkException("reset"))
        assertEquals(1, shown.size)
    }

    @Test
    fun `a clip is never stored as the whole song`() = runTest {
        val clip = played(STREAM.copy(preview = ModPreview(30_000, 90_000), notice = "60 seconds", durationMs = 60_000))
        assertTrue(clip.isPreviewClip)
        assertTrue(isModPreviewCacheKey(clip.cacheKeyOverride!!))
        assertEquals("60 seconds", clip.noticeMessage)
        assertNull("the length of the clip is not the length of the song", clip.durationMs)
        assertEquals(ModPreview(30_000, 90_000), clip.audioInfo?.limit?.preview)
        assertEquals("res-${CoreCommonR.string.player_netease_preview_only}", played(STREAM.copy(preview = ModPreview())).noticeMessage)

        val whole = played(STREAM.copy(durationMs = 200_000))
        assertFalse(whole.isPreviewClip)
        assertEquals("under the quality it really has, a better one is asked for later", "mod-a", whole.cacheKeyOverride)
        assertNull(whole.noticeMessage)
        assertEquals(200_000L, whole.durationMs)
        for (key in listOf("mod-a", "netease-1-exhigh~preview")) assertFalse(key, isModPreviewCacheKey(key))
    }

    @Test
    fun `what the mod knows about the file reaches cache and refresh`() = runTest {
        val known = played(STREAM.copy(file = ModFileInfo(id = "f1", size = 5_000, md5 = "ab", expiresInMs = 600_000)))
        assertEquals(5_000L, known.expectedContentLength)
        assertEquals("mod:a.b:f1", known.representationIdentity)
        assertEquals("a new address is fetched a little early", 1_000L + 600_000 - 10_000, known.expiresAtMs)
        assertEquals("half of a very short time is still usable", 1_000L + 5_000, played(STREAM.copy(file = ModFileInfo(expiresInMs = 10_000))).expiresAtMs)
        assertEquals("mod:a.b:ab", played(STREAM.copy(file = ModFileInfo(md5 = "ab"))).representationIdentity)
        assertEquals("mod:a.b", played(STREAM).representationIdentity)
        val list = played(STREAM.copy(playlistUrls = setOf(STREAM.url), file = ModFileInfo(size = 900)))
        assertNull("the size of a list says nothing about the sound", list.expectedContentLength)
    }

    @Test
    fun `levels carry the mod's own names and the common ones the app's`() = runTest {
        val choices = listOf(ModLevelOption("exhigh"), ModLevelOption("mod:master", "Master", "192 kHz"))
        val master = played(STREAM.copy(quality = "mod:master", choices = choices)).audioInfo!!
        assertEquals("Master", master.qualityLabel)
        assertEquals("exhigh" to "mod:master", master.qualityOptions.let { it[0].key to it[1].key })
        assertEquals(PlaybackQualityOption("mod:master", "Master", "192 kHz"), master.qualityOptions[1])
        val common = played(STREAM.copy(quality = "exhigh", choices = choices)).audioInfo!!
        assertEquals("the same name everywhere", common.qualityOptions[0].label, common.qualityLabel)
    }

    private companion object {
        val STREAM = ModStream("https://cdn.example/a.flac", quality = "lossless", sourceName = "demo", cacheKey = "mod-a", origin = "a.b")
        val SONG = ModSongRef("a.b", "1").let { ref ->
            SongItem(ref.numericId, "song", "artist", "album", 0L, 1_000L, null, ref.mediaUri, channelId = "mod", audioId = ref.audioId)
        }
    }
}
