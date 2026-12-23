package moe.ouom.neriplayer.core.player.dlna.session

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaAudioQualityReport
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaPlaybackSnapshot

internal data class LocalHandoffSnapshot(
    val positionMs: Long,
    val wasPlaying: Boolean
)

internal data class PendingCastRequest(
    val song: SongItem,
    val startPositionMs: Long,
    val autoPlay: Boolean,
    val trackGen: Long,
    /** 设备连上以后，开始投送前再问一次能不能放 */
    val admit: suspend () -> Boolean = { true }
)

internal data class PendingVolumeCommand(
    val deviceUdn: String,
    val connectionGen: Long,
    val volume: Int
)

internal data class QueuedNextTrack(
    val connectionGen: Long,
    val forGenerationId: Long,
    val queueRevision: Long,
    val song: SongItem,
    val snapshot: DlnaPlaybackSnapshot,
    val qualityReport: DlnaAudioQualityReport,
    // 预取时不发布音频信息，晋升为当前曲目时再发布，否则音质弹窗仍按上一首的来源写设置
    val audioInfo: PlaybackAudioInfo?,
    val streamUrl: String,
    val streamPath: String,
    val coverPath: String?,
    val didl: String,
    val sentToRenderer: Boolean,
    val rejectedByRenderer: Boolean = false
) {
    companion object {
        fun accepted(
            connectionGen: Long,
            forGenerationId: Long,
            queueRevision: Long,
            song: SongItem,
            snapshot: DlnaPlaybackSnapshot,
            qualityReport: DlnaAudioQualityReport,
            audioInfo: PlaybackAudioInfo?,
            streamUrl: String,
            streamPath: String,
            coverPath: String?,
            didl: String
        ) = QueuedNextTrack(
            connectionGen = connectionGen,
            forGenerationId = forGenerationId,
            queueRevision = queueRevision,
            song = song,
            snapshot = snapshot,
            qualityReport = qualityReport,
            audioInfo = audioInfo,
            streamUrl = streamUrl,
            streamPath = streamPath,
            coverPath = coverPath,
            didl = didl,
            sentToRenderer = true
        )

        fun notSent(
            connectionGen: Long,
            forGenerationId: Long,
            queueRevision: Long,
            song: SongItem,
            snapshot: DlnaPlaybackSnapshot,
            qualityReport: DlnaAudioQualityReport,
            audioInfo: PlaybackAudioInfo?,
            streamUrl: String = "",
            coverPath: String? = null,
            didl: String = ""
        ) = QueuedNextTrack(
            connectionGen = connectionGen,
            forGenerationId = forGenerationId,
            queueRevision = queueRevision,
            song = song,
            snapshot = snapshot,
            qualityReport = qualityReport,
            audioInfo = audioInfo,
            streamUrl = streamUrl,
            streamPath = "",
            coverPath = coverPath,
            didl = didl,
            sentToRenderer = false,
            rejectedByRenderer = true
        )
    }
}

/** 主动切到预取下一首的结果 */
internal enum class DlnaCutoverResult {
    /** 没有可用的预取曲目，渲染器状态未被改动 */
    NOT_READY,
    SWITCHED,

    /** 已经停掉旧曲目，但中途失败或被更新的操作取代 */
    INTERRUPTED
}

internal sealed interface DlnaUrlResolution {
    data class Success(val result: SongUrlResult.Success) : DlnaUrlResolution
    data object RequiresLogin : DlnaUrlResolution
    data class Failure(val customMessage: String? = null) : DlnaUrlResolution
}

// Hook callbacks invoked on main thread to keep PlayerManager in sync
internal interface PlayerSyncHost {
    fun onSwitchToDlnaPauseLocal(willAutoPlay: Boolean = true)
    fun onSwitchBackToLocal(resumePositionMs: Long, wasPlaying: Boolean)
    fun onDlnaPlaybackStateChanged(isPlaying: Boolean, positionMs: Long, durationMs: Long)
    fun onDlnaTrackEnded(generationId: Long)
    fun onDlnaGaplessTransitionedToNext(expectedSong: SongItem, audioInfo: PlaybackAudioInfo?)
    fun peekNextAutoTrack(): SongItem?
    fun onDlnaCastError(message: String)
    suspend fun resolveSongUrlForDlna(song: SongItem, forPrequeue: Boolean = false): DlnaUrlResolution
    fun currentSong(): SongItem?
    fun currentPositionMs(): Long
    fun isLocalPlaying(): Boolean
    // 一起听房间里由独立的 LAN 引擎发声并接管播放命令，此时投送会与房间音频同时出声
    fun castBlockedReason(): String? = null
}
