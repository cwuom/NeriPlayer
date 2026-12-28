package moe.ouom.neriplayer.core.player.url.resolve

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.prefetch.GenericUrlPrefetchOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.StoragePermissionEventsPort
import moe.ouom.neriplayer.core.player.url.cache.PlaybackMediaItems
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

internal class LocalPlaybackResolverFixture(downloads: PlayerDownloadAccess) : PlaybackUrlEventsPort, StoragePermissionEventsPort {
    val events = mutableListOf<PlayerEvent>()
    override fun postPlayerEvent(event: PlayerEvent) {
        events += event
    }

    override fun getLocalizedString(resId: Int): String = "res-$resId"
    override fun getLocalizedString(resId: Int, vararg args: Any): String = getLocalizedString(resId)

    private val engine = mock(PlayerEngineHandles::class.java).also {
        `when`(it.application).thenReturn(ApplicationProvider.getApplicationContext<Application>())
    }
    private val currentMedia = CurrentPlaybackMediaOwner()
    private val permissions = StoragePermissionEvents(this)
    val netease = mock(NeteasePlaybackUrls::class.java)
    val mediaItems = mock(PlaybackMediaItems::class.java)
    val prefetch = mock(GenericUrlPrefetchOwner::class.java)
    val resolver = SongUrlResolver(
        engine = engine,
        currentMedia = currentMedia,
        playbackAttempt = PlaybackAttemptOwner(Any()) { 0L },
        listenTogetherGate = mock(ListenTogetherPlaybackGate::class.java),
        listenTogetherStreams = mock(ListenTogetherStreams::class.java),
        playbackMediaItems = mediaItems,
        completeCache = mock(CompletePlaybackCache::class.java),
        localPlayback = LocalPlaybackUrls(engine, { downloads }, NowPlayingStateOwner(), currentMedia, permissions, this),
        genericUrlPrefetch = prefetch,
        storagePermissionEvents = permissions,
        serverPlayback = mock(ServerPlayback::class.java),
        netease = netease,
        bili = mock(BiliPlaybackUrls::class.java),
        youtube = mock(YouTubePlaybackUrls::class.java),
        mods = mock(ModPlaybackUrls::class.java)
    )
}
