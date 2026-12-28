package moe.ouom.neriplayer.core.player.lifecycle.engine

import android.app.Application
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.playback.PlaybackFailureRecoveryOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackCandidateFailover
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackProgressOwner
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.ServerPlayback
import moe.ouom.neriplayer.core.player.url.cache.PlaybackUrlCache
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefresher
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MissingLocalPlaybackRecoveryTest {
    @Test
    fun `a missing local file invalidates the completed copy and refreshes it without switching sources`() {
        val url = "file:///storage/emulated/0/Music/song.flac"
        val song = SongItem(7L, "song", "artist", "__local_files__", 0L, 180_000L, null, mediaUri = url)
        val error = PlaybackException("missing", null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        val engine = mock(PlayerEngineHandles::class.java)
        `when`(engine.application).thenReturn(ApplicationProvider.getApplicationContext<Application>())
        val progress = mock(PlaybackProgressOwner::class.java)
        `when`(progress.pendingSeekPositionOrNull()).thenReturn(4_200L)
        val downloads = mock(PlayerDownloadAccess::class.java)
        val candidates = mock(PlaybackCandidateFailover::class.java)
        val refresher = mock(PlaybackUrlRefresher::class.java)
        `when`(refresher.tryBeginUrlRefreshAfterPlaybackError(error, song, false)).thenReturn(true)
        val handler = PlaybackPlayerErrorHandling(
            engine = engine,
            runtimeSession = mock(PlayerRuntimeSession::class.java),
            nowPlaying = NowPlayingStateOwner().apply { publishCurrentSong(song) },
            playbackAttempt = PlaybackAttemptOwner(Any()) { 0L },
            playbackResume = PlaybackResumeOwner {}.apply { updateResumeRequested(true) },
            playbackStatus = PlaybackStatusOwner(),
            playbackProgressOwner = progress,
            playbackStartupWatchdog = mock(PlaybackStartupWatchdog::class.java),
            playbackRuntimeWatchdog = mock(PlaybackRuntimeWatchdog::class.java),
            playbackCandidates = candidates,
            serverPlayback = mock(ServerPlayback::class.java),
            currentMedia = CurrentPlaybackMediaOwner().apply { publishMediaUrl(url) },
            urlRefresher = refresher,
            urlCache = mock(PlaybackUrlCache::class.java),
            playbackFailureRecoveryOwner = mock(PlaybackFailureRecoveryOwner::class.java),
            downloads = { downloads },
            events = mock(PlaybackUrlEventsPort::class.java),
            port = mock(PlaybackPlayerErrorPort::class.java)
        )

        handler.handlePlayerError(error)

        verifyNoInteractions(candidates)
        val recovery = inOrder(downloads, refresher)
        recovery.verify(downloads).invalidateCompletedAudioReference(song)
        recovery.verify(refresher).refreshCurrentSongUrlImpl(
            resumePositionMs = 4_200L,
            allowFallback = false,
            reason = "playback_error_${error.errorCodeName}",
            bypassCooldown = true,
            fallbackSeekPositionMs = 4_200L,
            resumePlaybackAfterRefresh = true,
            resumedPlaybackCommandSource = PlaybackCommandSource.LOCAL,
            allowLocalSongRecovery = true,
            rejected = ModRejectedUrl(url)
        )
    }
}
