package moe.ouom.neriplayer.core.player.dlna.session.trackend

import moe.ouom.neriplayer.core.player.dlna.protocol.UpnpControlClient
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState

/**
 * 估算当前曲目还剩多久播完。
 *
 * 渲染器只按秒上报 RelTime，直接用采样值最多差 1 秒；这里把秒数跳变的时刻对齐到单调时钟，误差约为半个轮询间隔。
 */
internal class DlnaTrackEndClock {
    private var trackGen = -1L
    private var seekSequence = -1L
    private var positionMs = -1L
    private var positionReachedMonoMs = 0L
    private var lastPollMonoMs = 0L
    private var durationTrackGen = -1L
    private var reportedDurationMs = 0L

    fun observe(
        pollTrackGen: Long,
        pollSeekSequence: Long,
        transport: DlnaTransportState?,
        position: UpnpControlClient.PositionInfo?,
        nowMonoMs: Long
    ) {
        val previousPollMonoMs = lastPollMonoMs
        lastPollMonoMs = nowMonoMs
        if (durationTrackGen != pollTrackGen) {
            durationTrackGen = pollTrackGen
            reportedDurationMs = 0L
        }
        // 部分渲染器会间歇上报 TrackDuration=0，保留这首歌最近一次有效的时长
        if (position != null && position.durationMs > 0L) reportedDurationMs = position.durationMs
        if (transport != DlnaTransportState.PLAYING) {
            trackGen = -1L
            return
        }
        if (position?.positionReported != true) return
        val sameRun = trackGen == pollTrackGen && seekSequence == pollSeekSequence
        val advancedMs = position.positionMs - positionMs
        if (sameRun && advancedMs == 0L) return
        // 正常推进时秒数跳变落在两次轮询之间，取中点；换歌、seek 或位置跳跃时从本次采样重新起算
        positionReachedMonoMs = if (sameRun && advancedMs in 1L..MAX_SMOOTH_ADVANCE_MS) {
            (previousPollMonoMs + nowMonoMs) / 2
        } else {
            nowMonoMs
        }
        trackGen = pollTrackGen
        seekSequence = pollSeekSequence
        positionMs = position.positionMs
    }

    /**
     * 没有当前曲目的采样，或位置已经停住不再推进时返回 null。
     * 元数据时长可能比实际音频短，提前切歌宁可切晚：取元数据与渲染器上报中较长的一个。
     */
    fun remainingMs(pollTrackGen: Long, pollSeekSequence: Long, metadataDurationMs: Long, nowMonoMs: Long): Long? {
        if (trackGen != pollTrackGen || seekSequence != pollSeekSequence) return null
        val durationMs = maxOf(metadataDurationMs, reportedDurationMs)
        if (positionMs <= 0L || durationMs <= 0L) return null
        val sinceReachedMs = nowMonoMs - positionReachedMonoMs
        if (sinceReachedMs > STALLED_AFTER_MS) return null
        return durationMs - positionMs - sinceReachedMs
    }

    private companion object {
        const val MAX_SMOOTH_ADVANCE_MS = 2_000L
        const val STALLED_AFTER_MS = 2_000L
    }
}
