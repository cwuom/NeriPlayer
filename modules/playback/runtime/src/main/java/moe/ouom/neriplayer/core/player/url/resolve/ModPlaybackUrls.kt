package moe.ouom.neriplayer.core.player.url.resolve

import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.qualityLabelForNetease
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 模组音源的取流入口：模组自己的歌，以及给平台歌曲换源 */
internal class ModPlaybackUrls(
    private val provider: () -> ModAudioProvider?,
    private val preferredQuality: () -> String,
    private val events: PlaybackUrlEventsPort
) {
    suspend fun resolveOwnSong(
        song: SongItem,
        suppressError: Boolean,
        sideEffects: RefreshResolverSideEffects,
        retryFollows: (SongUrlFailureKind) -> Boolean
    ): SongUrlResult {
        val failure = try {
            val mods = provider() ?: throw ModUnavailableException()
            return success(mods.resolve(song, preferredQuality()))
        } catch (error: IOException) {
            error
        }
        NPLogger.w(TAG, "mod source failed: id=${song.id}, song=${song.name}", failure)
        val missing = failure is ModUnavailableException
        val retrying = retryFollows(if (missing) SongUrlFailureKind.DEFINITIVE else SongUrlFailureKind.UNCONFIRMED)
        if (!suppressError && !retrying) sideEffects.emitError {
            events.postPlayerEvent(PlayerEvent.ShowError(
                if (missing) events.getLocalizedString(CoreCommonR.string.mod_song_unavailable)
                else events.getLocalizedString(CoreCommonR.string.mod_song_failed, failure.message.orEmpty())
            ))
        }
        return SongUrlResult.Failure
    }

    /** 平台放不了时会不会去问模组。问过但没拿到可能只是一时失败，还值得再试 */
    fun canRescue(song: SongItem): Boolean = provider()?.canReplace(song, unavailable = true) == true

    /** 不管平台自己放不放得了，都要先问模组 */
    fun goesFirst(song: SongItem): Boolean = provider()?.canReplace(song, unavailable = false) == true

    /** [result] 是不是模组主动换来的音源 */
    fun isPreferredReplacement(song: SongItem, result: SongUrlResult): Boolean =
        result is SongUrlResult.Success && result.audioInfo?.source == PlaybackAudioSource.MOD && goesFirst(song)

    /** 没有模组能换源时只做一次内存判断。换到的地址用独立缓存键，不会和平台自己的音频混在一起 */
    suspend fun replacement(song: SongItem, unavailable: Boolean): SongUrlResult.Success? {
        val mods = provider()?.takeIf { it.canReplace(song, unavailable) } ?: return null
        val stream = mods.replace(song, preferredQuality(), unavailable) ?: return null
        NPLogger.d(TAG, "mod replaced source: id=${song.id}, song=${song.name}, source=${stream.sourceName}, unavailable=$unavailable")
        return success(stream).copy(cacheKeyOverride = stream.cacheKey)
    }

    /** 平台自己的重试都用完还放不了才问模组，模组也没有时再提示平台的错误 */
    suspend fun rescuing(
        song: SongItem,
        allowed: Boolean,
        sideEffects: RefreshResolverSideEffects,
        platform: suspend (RefreshResolverSideEffects) -> SongUrlResult
    ): SongUrlResult {
        if (!allowed || !canRescue(song)) return platform(sideEffects)
        val errors = ArrayList<() -> Unit>()
        val result = platform(sideEffects.holdingErrors(errors))
        if (result is SongUrlResult.Success) return result
        replacement(song, unavailable = true)?.let { return it }
        errors.forEach(sideEffects::emitError)
        return result
    }

    private fun success(stream: ModStream): SongUrlResult.Success {
        val info = stream.audioInfo()
        return SongUrlResult.Success(
            url = stream.url,
            candidateUrls = stream.candidateUrls,
            durationMs = stream.durationMs,
            mimeType = stream.mimeType,
            representationIdentity = "mod:${stream.origin}",
            audioInfo = info.copy(qualityLabel = qualityLabelForNetease(stream.quality) { events.getLocalizedString(it) })
        )
    }

    private companion object {
        const val TAG = "NERI-ModPlayback"
    }
}
