@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.resolve

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.playbackLogReference
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.media.LocalPlaybackMediaResolver
import moe.ouom.neriplayer.core.player.policy.audio.mergeLocalPlaybackAudioInfoWithRemoteQuality
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.url.refresh.CurrentPlaybackMediaOwner
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.storage.PlayerLocalPlaybackResolution as LocalPlaybackReferenceResolution
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.StoragePermissionEvents
import moe.ouom.neriplayer.core.player.url.buildLocalPlaybackAudioInfo
import moe.ouom.neriplayer.core.player.url.logLocalPlaybackRetry

private const val LOCAL_PLAYBACK_RESOLUTION_RETRY_COUNT = 6
private const val LOCAL_PLAYBACK_RESOLUTION_RETRY_DELAY_MS = 50L
private const val LOCAL_PLAYBACK_RESOLUTION_RETRY_MAX_DELAY_MS = 250L

internal class LocalPlaybackUrls(
    private val engine: PlayerEngineHandles,
    private val downloads: () -> PlayerDownloadAccess,
    private val nowPlaying: NowPlayingStateOwner,
    private val currentMedia: CurrentPlaybackMediaOwner,
    private val storagePermissionEvents: StoragePermissionEvents,
    private val events: PlaybackUrlEventsPort,
    private val libraryCopy: (SongItem) -> SongItem? = { null }
) {
    internal suspend fun resolvePermittedLocalPlaybackWithRetry(
        song: SongItem,
        sourceContext: ResolvedLocalMediaSource?
    ): LocalPlaybackReferenceResolution {
        val rawLocalReference = sourceContext?.reference
        var resolution = downloads().resolvePermittedLocalPlayback(
            context = engine.application,
            song = song,
            rawLocalReference = rawLocalReference,
            sourceContext = sourceContext
        )
        repeat(LOCAL_PLAYBACK_RESOLUTION_RETRY_COUNT) { retryIndex ->
            if (!shouldRetryLocalPlaybackResolution(song, resolution, downloads)) {
                return resolution
            }
            val retryNumber = retryIndex + 1
            val delayMs = (LOCAL_PLAYBACK_RESOLUTION_RETRY_DELAY_MS * retryNumber)
                .coerceAtMost(LOCAL_PLAYBACK_RESOLUTION_RETRY_MAX_DELAY_MS)
            logLocalPlaybackRetry(
                song, resolution, retryNumber, LOCAL_PLAYBACK_RESOLUTION_RETRY_COUNT, delayMs, "direct"
            )
            delay(delayMs.milliseconds)
            resolution = downloads().resolvePermittedLocalPlayback(
                context = engine.application,
                song = song,
                rawLocalReference = rawLocalReference,
                sourceContext = sourceContext
            )
        }
        return resolution
    }

    internal suspend fun checkLocalCache(
        song: SongItem,
        sideEffects: RefreshResolverSideEffects = RefreshResolverSideEffects()
    ): SongUrlResult? {
        val context = engine.application
        val localResolution = resolveIndexedLocalPlaybackWithRetry(context, song)
        val localReference = when (localResolution) {
            is LocalPlaybackReferenceResolution.Playable -> localResolution.reference
            LocalPlaybackReferenceResolution.NotIndexed -> libraryCopyReference(song) ?: return null
            LocalPlaybackReferenceResolution.Missing -> {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "checkLocalCache: indexed download is explicitly missing; allow remote fallback: " +
                        "song=${song.name}"
                )
                sideEffects.scanLocalFiles {
                    downloads().scanLocalFiles(context, forceRefresh = true)
                }
                libraryCopyReference(song) ?: return null
            }
            is LocalPlaybackReferenceResolution.PermissionLost ->
                return storagePermissionEvents.reportIndexedPermissionLost(song, localResolution.evidence, sideEffects)
            is LocalPlaybackReferenceResolution.TemporarilyUnavailable -> {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "checkLocalCache: indexed download is temporarily unavailable; " +
                        "remote fallback is blocked: song=${song.name}, " +
                        "evidence=${localResolution.evidence}"
                )
                sideEffects.emitError {
                    events.postPlayerEvent(
                        PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.error_no_play_url))
                    )
                }
                return SongUrlResult.Failure
            }
        }
        val durationMs = if (song.durationMs <= 0L) {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                val localUri = localReference.toUri()
                when (localUri.scheme?.lowercase()) {
                    "content", "android.resource" -> retriever.setDataSource(context, localUri)
                    "file" -> retriever.setDataSource(localUri.path)
                    null, "" -> retriever.setDataSource(localReference)
                    else -> retriever.setDataSource(context, localUri)
                }
                retriever.extractMetadata(
                    android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L
            } catch (error: Exception) {
                NPLogger.fallback("NERI-PlayerManager", "read local duration failed: ${playbackLogReference(localReference)}", error)
                null
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            null
        }
        val localAudioInfo = buildLocalPlaybackAudioInfo(localReference.toUri(), engine.application)
        return SongUrlResult.Success(
            url = localReference,
            durationMs = durationMs,
            audioInfo = mergeLocalPlaybackAudioInfoWithRemoteQuality(
                localAudioInfo = localAudioInfo,
                previousAudioInfo = currentMedia.audioInfo.value
                    ?.takeIf { nowPlaying.currentSong.value?.sameIdentityAs(song) == true }
            )
        )
    }

    /** 现在播放会用的本机文件，没有或暂时读不到就为空；只查看，不重试，也不提示 */
    internal suspend fun fileUrl(song: SongItem): String? {
        if (LocalSongSupport.isLocalSong(song, engine.application)) return libraryFileUrl(song)
        val indexed = downloads().resolveIndexedLocalPlaybackReference(engine.application, song)
        return (indexed as? LocalPlaybackReferenceResolution.Playable)?.reference ?: libraryCopyReference(song)
    }

    /**
     * 下载目录里没有这首歌时，再看本地音乐库里有没有它的副本。
     * 副本读不到就当作没有，照常走在线音源，不提示错误
     */
    private suspend fun libraryCopyReference(song: SongItem): String? {
        val url = libraryFileUrl(libraryCopy(song) ?: return null)
        NPLogger.d(
            "NERI-PlayerManager",
            "checkLocalCache: local library copy for song=${song.name}: reference=${playbackLogReference(url)}"
        )
        return url
    }

    private suspend fun libraryFileUrl(song: SongItem): String? {
        val sourceContext = LocalPlaybackMediaResolver.sourceContext(song, engine.application)
        val resolution = downloads().resolvePermittedLocalPlayback(
            context = engine.application,
            song = song,
            rawLocalReference = sourceContext?.reference,
            sourceContext = sourceContext
        )
        val reference = (resolution as? LocalPlaybackReferenceResolution.Playable)?.reference
        return reference?.let { LocalPlaybackMediaResolver.playableUrl(it) ?: it }
    }

    private suspend fun resolveIndexedLocalPlaybackWithRetry(
        context: android.content.Context,
        song: SongItem
    ): LocalPlaybackReferenceResolution {
        var resolution = downloads().resolveIndexedLocalPlaybackReference(context, song)
        repeat(LOCAL_PLAYBACK_RESOLUTION_RETRY_COUNT) { retryIndex ->
            if (!shouldRetryLocalPlaybackResolution(song, resolution, downloads)) {
                return resolution
            }
            val retryNumber = retryIndex + 1
            val delayMs = (LOCAL_PLAYBACK_RESOLUTION_RETRY_DELAY_MS * retryNumber)
                .coerceAtMost(LOCAL_PLAYBACK_RESOLUTION_RETRY_MAX_DELAY_MS)
            logLocalPlaybackRetry(
                song, resolution, retryNumber, LOCAL_PLAYBACK_RESOLUTION_RETRY_COUNT, delayMs, "indexed"
            )
            delay(delayMs.milliseconds)
            resolution = downloads().resolveIndexedLocalPlaybackReference(context, song)
        }
        return resolution
    }
}

internal fun String.toLocalPlaybackUri(): Uri? {
    return if (startsWith("/")) {
        Uri.fromFile(File(this))
    } else {
        runCatching { toUri() }.getOrNull()
    }
}

internal fun shouldRetryLocalPlaybackResolution(
    song: SongItem,
    resolution: LocalPlaybackReferenceResolution,
    downloadSource: () -> PlayerDownloadAccess = { PlayerDependencies.downloads }
): Boolean {
    return when (resolution) {
        is LocalPlaybackReferenceResolution.TemporarilyUnavailable -> true
        LocalPlaybackReferenceResolution.Missing -> with(downloadSource()) {
            hasDownloadedSongCached(song) || hasRecentlyCompletedAudio(song) || isSongDownloadActive(song.stableKey())
        }
        LocalPlaybackReferenceResolution.NotIndexed,
        is LocalPlaybackReferenceResolution.PermissionLost,
        is LocalPlaybackReferenceResolution.Playable -> false
    }
}
