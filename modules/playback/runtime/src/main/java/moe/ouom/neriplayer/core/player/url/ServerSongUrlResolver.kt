@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import moe.ouom.neriplayer.platform.subsonic.api.subsonicErrorMessageRes
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.refresh.PlaybackUrlRefreshState
import moe.ouom.neriplayer.platform.subsonic.repository.SubsonicRepository

internal class ServerPlayback(
    private val repository: () -> SubsonicRepository?,
    private val engine: PlayerEngineHandles,
    private val nowPlaying: NowPlayingStateOwner,
    private val urlRefresh: PlaybackUrlRefreshState,
    private val port: ServerPlaybackPort
) {
    suspend fun hasUsableServerProfile(
        song: SongItem,
        sideEffects: RefreshResolverSideEffects
    ): Boolean {
        val accounts = repository()?.accounts
        val profile = try {
            accounts?.load()
            ServerSongRef.from(song)?.let { accounts?.profile(it.profileId) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (profile != null) return true
        sideEffects.emitError {
            port.postPlayerEvent(PlayerEvent.ShowError(port.getLocalizedString(CoreCommonR.string.server_unavailable)))
        }
        return false
    }

    // resolve authenticated resources only after checking the current local profile
    suspend fun resolveServerSongUrl(
        song: SongItem,
        forceRefresh: Boolean,
        sideEffects: RefreshResolverSideEffects
    ): SongUrlResult = try {
        val result = repository()
            ?.playback(song, forceRefresh) ?: SongUrlResult.Failure
        if (result is SongUrlResult.Success) {
            result.copy(audioInfo = result.audioInfo?.copy(
                qualityLabel = port.getLocalizedString(CoreCommonR.string.server_quality_original)))
        } else {
            sideEffects.emitError { port.postPlayerEvent(PlayerEvent.ShowError(port.getLocalizedString(CoreCommonR.string.server_unavailable))) }
            SongUrlResult.Failure
        }
    } catch (_: TimeoutCancellationException) {
        sideEffects.emitError { port.postPlayerEvent(PlayerEvent.ShowError(port.getLocalizedString(CoreCommonR.string.server_timeout))) }
        SongUrlResult.Failure
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SubsonicException) {
        sideEffects.emitError { port.postPlayerEvent(PlayerEvent.ShowError(port.getLocalizedString(subsonicErrorMessageRes(error)))) }
        SongUrlResult.Failure
    } catch (_: Exception) {
        sideEffects.emitError { port.postPlayerEvent(PlayerEvent.ShowError(port.getLocalizedString(CoreCommonR.string.server_request_failed))) }
        SongUrlResult.Failure
    }

    /** Preserve the current server track after transport retries so manual retry can resume it. */
    fun handleServerPlaybackError(error: Throwable): Boolean {
        val serverError = SubsonicException.find(error) ?: return false
        val failedSong = nowPlaying.currentSong.value
        val failedPosition = engine.player.currentPosition.coerceAtLeast(0L)
        port.pause()
        if (failedSong != null) {
            urlRefresh.rememberServerRecoveryPosition(AppQueueSongIdentity.stableKey(failedSong), failedPosition)
        }
        port.postPlayerEvent(PlayerEvent.ShowError(port.getLocalizedString(subsonicErrorMessageRes(serverError))))
        return true
    }
}

internal interface ServerPlaybackPort {
    fun postPlayerEvent(event: PlayerEvent)
    fun getLocalizedString(resId: Int): String
    fun pause()
}
