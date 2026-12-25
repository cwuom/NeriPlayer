package moe.ouom.neriplayer.core.player

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.playback.PlaybackFailureRecoveryOwner
import moe.ouom.neriplayer.core.player.playback.PlaybackFailureRecoveryPort
import moe.ouom.neriplayer.core.player.playback.PlaybackResolutionFailure
import moe.ouom.neriplayer.core.player.url.playbackFailureSongDescription
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.mods.ModFailureGate
import moe.ouom.neriplayer.core.player.mods.PlayerModSignals
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.ModRecovery
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit
import moe.ouom.neriplayer.common.R as CoreCommonR

private val modFailureGate = ModFailureGate { PlayerDependencies.repositories.modGate }

internal val playbackFailureRecoveryOwner = PlaybackFailureRecoveryOwner(
    object : PlaybackFailureRecoveryPort {
        override val requestToken: Long get() = PlayerManager.playbackRequestToken
        override val resumePlaybackRequested: Boolean get() = PlayerManager.resumePlaybackRequested

        override fun reportResolutionFailure(failure: PlaybackResolutionFailure) {
            val songDescription = PlayerManager.currentSongFlow.value?.let {
                playbackFailureSongDescription(it, PlayerManager.playbackRequestToken)
            } ?: "no current song"
            when (failure) {
                PlaybackResolutionFailure.LOGIN_REQUIRED -> {
                    PlayerManager.playbackDemand.clear("play_at_index_requires_login")
                    NPLogger.w(
                        "NERI-PlayerManager",
                        "Requires login to play: $songDescription"
                    )
                    PlayerManager.postPlayerEvent(
                        PlayerEvent.ShowLoginPrompt(
                            PlayerManager.getLocalizedString(CoreCommonR.string.player_playback_login_required)
                        )
                    )
                }
                PlaybackResolutionFailure.URL_UNAVAILABLE -> {
                    PlayerManager.playbackDemand.clear("play_at_index_failure")
                    NPLogger.e(
                        "NERI-PlayerManager",
                        "获取播放地址失败: LocalPlaybackTrace stage=url_failure $songDescription"
                    )
                }
            }
        }

        override fun reportQueueRefused() =
            PlayerManager.postPlayerEvent(PlayerEvent.ShowError(PlayerManager.getLocalizedString(CoreCommonR.string.player_queue_refused_by_mod)))

        override fun recordFailure() {
            PlayerManager.playbackAttempt.recordPlayFailure()
        }

        override fun stopPreservingQueue() {
            PlayerManager.stopPlaybackPreservingQueue(clearMediaUrl = true)
        }

        override fun advanceAfterFailure(reason: String, commandSource: PlaybackCommandSource) {
            PlayerManager.advanceAfterPlaybackFailure(reason, commandSource)
        }

        override suspend fun invalidateCache(
            key: String,
            reason: String,
            shouldApplyMutation: () -> Boolean
        ) {
            PlayerManager.invalidateCachedResourceForPlaybackRecovery(key, reason, shouldApplyMutation)
        }

        override fun holdForLostSource(reason: String, canSkip: Boolean): Boolean =
            PlayerManager.sourceHold.holdIfSourceLost(reason, canSkip)

        override fun tellMods(failure: ModFailure, limit: PlaybackLimit?) {
            PlayerManager.currentSongFlow.value?.let { PlayerModSignals.onSongFailed(it, failure, limit) }
        }

        override fun askMods(failure: ModFailure, decide: (ModRecovery) -> Unit): Boolean {
            val song = PlayerManager.currentSongFlow.value ?: return false
            // 和别人一起听时放什么是大家的事，不问模组
            if (PlayerScriptPort.queueIsShared) return false
            return modFailureGate.ask(PlayerManager.mainScope, song, failure, PlayerManager.playbackAttempt.consecutivePlayFailures, decide)
        }

        override fun retryCurrent(commandSource: PlaybackCommandSource) = PlayerManager.songPlaybackStart.playAtIndex(
            PlayerManager.currentIndex, resumePositionMs = PlayerManager.playbackPositionFlow.value, commandSource = commandSource
        )
    }
)
