package moe.ouom.neriplayer.core.player.url.resolve

import android.os.SystemClock
import java.io.IOException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.core.player.url.qualityLabelForNetease
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModNetworkException
import moe.ouom.neriplayer.data.model.extension.ModSongRefusedException
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.data.model.extension.ModUnavailableException
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackQualityOption
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 模组的歌只能试听时单独存的那一份 */
internal fun isModPreviewCacheKey(key: String): Boolean = key.startsWith("mod-") && key.endsWith(PREVIEW_SUFFIX)

/** 音质编号里不会有这个符号 */
private const val PREVIEW_SUFFIX = "~preview"

/** 模组音源的取流入口：模组自己的歌，以及给平台歌曲换源 */
internal class ModPlaybackUrls(
    private val provider: () -> ModAudioProvider?,
    private val preferredQuality: (SongItem) -> String,
    private val isOnline: () -> Boolean,
    private val events: PlaybackUrlEventsPort,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    /** 要告诉模组的情况在 [budget] 里，模组说的原因也记在里面。[saved] 按缓存键找已经完整存好的文件 */
    suspend fun resolveOwnSong(
        song: SongItem,
        suppressError: Boolean,
        sideEffects: RefreshResolverSideEffects,
        budget: SongUrlRetryBudget,
        retryNumber: Int,
        saved: suspend (cacheKey: String) -> SongUrlResult.Success? = { null }
    ): SongUrlResult {
        val mods = provider()
        val failure = try {
            return success((mods ?: throw ModUnavailableException()).resolve(song, preferredQuality(song), budget.modRequest))
        } catch (error: IOException) {
            error
        }
        NPLogger.w(TAG, "mod source failed: id=${song.id}, song=${song.name}, reason=${budget.modRequest.reason.id}", failure)
        budget.limit = (failure as? ModSongRefusedException)?.limit
        val retrying = budget.recordFailure(kindOf(failure), retryNumber)
        savedElsewhere(song, retrying, saved)?.let { return it }
        val offline = !retrying && !tellsWhy(failure) && !isOnline() && mods?.worksOffline(song) != true
        // 没有网时播放器会停下来等，不用再说一遍
        if (!suppressError && !retrying && !offline) sideEffects.emitError { events.postPlayerEvent(errorOf(failure)) }
        return SongUrlResult.Failure
    }

    /** 来源降过档的文件按真正的音质存着，想要的那一档没有存。来源给不出地址时放它，总比放不了好 */
    private suspend fun savedElsewhere(
        song: SongItem, retrying: Boolean, saved: suspend (String) -> SongUrlResult.Success?
    ): SongUrlResult.Success? {
        if (retrying && isOnline()) return null
        return provider()?.otherCacheKeys(song, preferredQuality(song))?.firstNotNullOfOrNull { saved(it) }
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
        val stream = mods.replace(song, preferredQuality(song), unavailable) ?: return null
        NPLogger.d(TAG, "mod replaced source: id=${song.id}, song=${song.name}, source=${stream.sourceName}, unavailable=$unavailable")
        return success(stream)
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
        val preview = stream.preview != null
        return SongUrlResult.Success(
            url = stream.url,
            candidateUrls = stream.candidateUrls,
            // 试听的时长不是这首歌的时长
            durationMs = stream.durationMs.takeUnless { preview },
            mimeType = stream.mimeType,
            noticeMessage = stream.notice ?: events.getLocalizedString(CoreCommonR.string.player_netease_preview_only).takeIf { preview },
            // 播放列表的大小不是声音的大小
            expectedContentLength = stream.file.size.takeIf { stream.playlistUrls.isEmpty() },
            representationIdentity = listOfNotNull("mod", stream.origin, stream.file.id ?: stream.file.md5).joinToString(":"),
            audioInfo = described(stream),
            // 按真正拿到的音质存，以后有了更好的才会去取。试听单独存一份，能听整首时不会接着它放
            cacheKeyOverride = if (preview) "${stream.cacheKey}$PREVIEW_SUFFIX" else stream.cacheKey,
            isPreviewClip = preview,
            noticeAction = stream.action,
            expiresAtMs = stream.file.expiresInMs?.let { clock() + it - minOf(EXPIRY_MARGIN_MS, it / 2) },
            playlistUrls = stream.playlistUrls
        )
    }

    /** 四个通用档位没有名字的，用应用自己的叫法 */
    private fun described(stream: ModStream): PlaybackAudioInfo {
        fun labelOf(key: String) = qualityLabelForNetease(key) { events.getLocalizedString(it) }
        val info = stream.audioInfo()
        return info.copy(
            qualityLabel = info.qualityLabel ?: labelOf(stream.quality),
            qualityOptions = stream.choices.map { PlaybackQualityOption(it.key, it.title ?: labelOf(it.key), it.detail) }
        )
    }

    /** 模组说得出原因的，和手机有没有网没有关系 */
    private fun tellsWhy(failure: IOException) = failure is ModSongRefusedException || failure is ModUnavailableException

    private fun kindOf(failure: IOException): SongUrlFailureKind = when {
        tellsWhy(failure) -> SongUrlFailureKind.DEFINITIVE
        failure is ModNetworkException -> SongUrlFailureKind.TRANSIENT
        // 模组卡住时每试一次都要等很久，只再试一次
        else -> SongUrlFailureKind.UNCONFIRMED
    }

    private fun errorOf(failure: IOException): PlayerEvent.ShowError = when (failure) {
        is ModSongRefusedException -> PlayerEvent.ShowError(failure.userMessage ?: events.getLocalizedString(refusedText(failure)), failure.action)
        is ModUnavailableException -> PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.mod_song_unavailable))
        is ModNetworkException -> PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.player_playback_network_error))
        else -> PlayerEvent.ShowError(events.getLocalizedString(CoreCommonR.string.mod_song_failed, failure.message.orEmpty()))
    }

    private fun refusedText(refused: ModSongRefusedException): Int =
        if (refused.action?.login == true) CoreCommonR.string.mod_play_sign_in else CoreCommonR.string.mod_play_refused

    private companion object {
        const val TAG = "NERI-ModPlayback"

        /** 提前这么久就当地址已经失效，免得刚好在用的时候断掉 */
        const val EXPIRY_MARGIN_MS = 10_000L
    }
}
