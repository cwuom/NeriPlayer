package moe.ouom.neriplayer.core.player.dlna.session.trackend

import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.core.player.dlna.session.DLNA_TRACK_START_SETTLE_MS
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastStateMachine
import moe.ouom.neriplayer.core.player.dlna.session.DlnaSeekState
import moe.ouom.neriplayer.core.player.dlna.session.DlnaTransportProgress
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState

/**
 * 为 [DlnaCastStateMachine] 维护曲尾基线和回绕计数，用来识别播完仍报 PLAYING、
 * 把 RelTime 拉回 00:00 重播同一 URI 的渲染器（小米/小爱等）。
 */
internal class DlnaReplayDetector(
    private val progress: DlnaTransportProgress,
    private val seek: DlnaSeekState
) {
    data class Sample(
        val transport: DlnaTransportState,
        val positionMs: Long,
        val durationMs: Long,
        val trackUri: String?,
        val positionReported: Boolean,
        val seekSequence: Long,
        val nowMonoMs: Long
    )

    /**
     * 记录一次轮询。返回 false 表示采样跨过了 seek 或仍是 seek 前的旧位置，不能参与曲末判定。
     */
    fun record(sample: Sample, canDetectReplay: Boolean): Boolean {
        if (!isSettled(sample)) {
            progress.resetPlayingRewindPolls()
            return false
        }
        // 缺位置或正在切换的一轮说明不了什么，保留已有的回绕候选
        if (!sample.positionReported || sample.transport == DlnaTransportState.TRANSITIONING) return true
        if (sample.transport != DlnaTransportState.PLAYING) {
            progress.resetPlayingRewindPolls()
            return true
        }
        if (canDetectReplay && isReplay(sample)) {
            // 冻结曲尾基线，等状态机判定
            progress.recordPlayingRewindPoll(sample.positionMs)
            return true
        }
        progress.resetPlayingRewindPolls()
        if (sample.positionMs > 0L) {
            progress.recordLastPlayingSample(sample.positionMs, sample.nowMonoMs)
            progress.recordPlayingTrackUri(sample.trackUri)
        }
        return true
    }

    private fun isSettled(sample: Sample): Boolean {
        if (sample.seekSequence != seek.seekSequence) return false
        if (!seek.isSeekInFlight(sample.nowMonoMs)) return true
        // 切换中上报的位置不算数，之后可能还会读到 seek 前的位置
        if (!sample.positionReported || sample.transport != DlnaTransportState.PLAYING) return false
        if (seek.matchesPendingSeekTarget(sample.positionMs)) {
            seek.clearPendingSeek()
            return true
        }
        // 拖到曲尾后可能还没采到目标位置就已经播完重播，这时的基线就是 seek 目标；
        // 从目标到曲尾的时间还没走完，或位置没有比 seek 前更靠前时，只是 seek 尚未生效
        val expectedPositionMs = progress.lastPlayingPositionMs + sample.nowMonoMs - progress.lastPlayingSampleMonoMs
        return seek.isSeekAccepted() &&
            sample.positionMs < progress.positionBeforeSeekMs &&
            sample.durationMs in 1L..expectedPositionMs &&
            isReplay(sample)
    }

    /** 刚换歌时 RelTime 可能还停在上一首的曲尾，不能当成新歌的进度、基线或起播证据 */
    fun isLeftoverOfPreviousTrack(position: UpnpControlClient.PositionInfo?, nowMonoMs: Long): Boolean {
        val startedAtMs = progress.playCommandSentBootMs
        return position?.positionReported == true &&
            startedAtMs > 0L &&
            nowMonoMs - startedAtMs < DLNA_TRACK_START_SETTLE_MS &&
            position.positionMs > progress.playCommandStartPosMs + DLNA_TRACK_START_SETTLE_MS
    }

    private fun isReplay(sample: Sample): Boolean =
        DlnaCastStateMachine.isPlayingPositionRewind(
            positionMs = sample.positionMs,
            lastPlayingPositionMs = progress.lastPlayingPositionMs,
            durationMs = sample.durationMs,
            trackUri = sample.trackUri,
            lastPlayingTrackUri = progress.lastPlayingTrackUri
        ) || (progress.consecutivePlayingRewindPolls > 0 &&
            DlnaCastStateMachine.isPlayingPositionRewindConfirmation(
                positionMs = sample.positionMs,
                candidatePositionMs = progress.playingRewindCandidatePositionMs,
                durationMs = sample.durationMs,
                trackUri = sample.trackUri,
                candidateTrackUri = progress.lastPlayingTrackUri
            ))
}
