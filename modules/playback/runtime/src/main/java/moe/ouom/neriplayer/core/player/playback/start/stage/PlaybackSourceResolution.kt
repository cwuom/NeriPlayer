package moe.ouom.neriplayer.core.player.playback.start.stage

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.core.player.ltw.ListenTogetherPlaybackGate
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.playback.start.ModPlaybackGate
import moe.ouom.neriplayer.core.player.playback.start.limitOf
import moe.ouom.neriplayer.core.player.policy.pending.shouldApplyResolvedMedia
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshResolverSideEffects
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlRetryBudget
import moe.ouom.neriplayer.core.player.url.ListenTogetherStreams
import moe.ouom.neriplayer.core.player.url.mergeListenTogetherFallbackResult
import moe.ouom.neriplayer.core.player.url.resolve.SongUrlResolver
import moe.ouom.neriplayer.data.model.extension.ModLimitAnswer
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.data.model.playback.SongUrlResult

/** 找地址的结果，接下来怎么办由它决定 */
internal sealed interface PlaybackSourceOutcome {
    class Playable(val media: SongUrlResult.Success) : PlaybackSourceOutcome

    /** 放不了，或者没有地址可放。[stops] 表示模组要求停在这里 */
    class Unplayable(val result: SongUrlResult, val limit: PlaybackLimit?, val stops: Boolean) : PlaybackSourceOutcome

    /** 模组不让放，跳到下一首 */
    class Refused(val limit: PlaybackLimit? = null) : PlaybackSourceOutcome

    /** 能放，但模组要求停在这里 */
    class Stopped(val media: SongUrlResult.Success) : PlaybackSourceOutcome

    /** 等的工夫又换了歌 */
    data object Outdated : PlaybackSourceOutcome
}

/** 问模组放不放，同时找播放地址 */
internal class PlaybackSourceResolution(
    private val playerPreferences: PlayerPreferencesOwner,
    private val playbackAttempt: PlaybackAttemptOwner,
    private val listenTogetherGate: ListenTogetherPlaybackGate,
    private val listenTogetherStreams: ListenTogetherStreams,
    private val songUrlResolver: SongUrlResolver,
    private val modGate: ModPlaybackGate,
) {
    /** 投送时先问完再去取地址 */
    suspend fun mayCast(request: PlaybackStartRequest): Boolean =
        modGate.unlessRefused(request.song, asks = { asksMods(request) }) { true } ?: false

    suspend fun resolve(request: PlaybackStartRequest, scope: CoroutineScope): PlaybackSourceOutcome {
        val song = request.song
        modGate.chooseQuality?.invoke(song, playsAlone(request))
        val budget = SongUrlRetryBudget()
        val errors = ArrayList<() -> Unit>()
        val sideEffects = RefreshResolverSideEffects()
        val localResult = modGate.unlessRefused(song, { asksMods(request) }) {
            songUrlResolver.resolveSongUrl(
                song = song,
                deferNeteaseAutoBiliAlternates = playerPreferences.quality.neteaseAutoSourceSwitchEnabled && playsAlone(request),
                playbackRequestTokenOverride = request.requestToken,
                shouldApplyCacheMutation = { isCurrent(request, scope) },
                sideEffects = if (modGate.asksWhenLimited) sideEffects.holdingErrors(errors) else sideEffects,
                retryBudget = budget
            )
        } ?: return PlaybackSourceOutcome.Refused()
        val result = mergeListenTogetherFallbackResult(
            localResult = localResult,
            listenTogetherFallback = listenTogetherStreams.listenTogetherFallbackResult(song),
            preferredQualityKey = listenTogetherStreams.listenTogetherPreferredQualityKey(song)
        )
        val limit = limitOf(result, budget)
        val answer = modGate.whenLimited(song, limit) { asksMods(request) }
        if (!isCurrent(request, scope)) {
            NPLogger.d(
                "NERI-PlayerManager",
                "播放请求已过期，跳过本次 URL 解析结果: song=${song.name}, requestToken=${request.requestToken}, " +
                    "currentToken=${playbackAttempt.requestToken}, active=${scope.isActive}"
            )
            return PlaybackSourceOutcome.Outdated
        }
        if (answer == ModLimitAnswer.Skip) return PlaybackSourceOutcome.Refused(limit)
        errors.forEach(sideEffects::emitError)
        return outcomeOf(result, limit, stops = answer == ModLimitAnswer.Stop)
    }

    private fun outcomeOf(result: SongUrlResult, limit: PlaybackLimit?, stops: Boolean): PlaybackSourceOutcome = when {
        result !is SongUrlResult.Success -> PlaybackSourceOutcome.Unplayable(result, limit, stops)
        stops -> PlaybackSourceOutcome.Stopped(result)
        else -> PlaybackSourceOutcome.Playable(result)
    }

    private fun isCurrent(request: PlaybackStartRequest, scope: CoroutineScope): Boolean =
        shouldApplyResolvedMedia(request.requestToken, playbackAttempt.requestToken) && scope.isActive

    /** 和别人一起听时放什么是大家的事，不问模组 */
    private fun asksMods(request: PlaybackStartRequest): Boolean =
        !LanPlaybackBinding.active && playsAlone(request)

    private fun playsAlone(request: PlaybackStartRequest): Boolean =
        request.playsForUser && !listenTogetherGate.isActive()
}
