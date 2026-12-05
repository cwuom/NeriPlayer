package moe.ouom.neriplayer.core.player.download

import java.io.File
import moe.ouom.neriplayer.core.download.StoredEntry

/** 保存一次 operation 的可恢复状态，避免把大量局部变量塞进单个状态机 */
internal class DownloadExecutionAttemptState(
    var tempFile: File? = null,
    var storedAudio: StoredEntry? = null,
    val coreCommitTracker: DownloadCoreCommitTracker = DownloadCoreCommitTracker(),
    var cancellationCleanupAttempted: Boolean = false,
    var attemptNumber: Int = 1,
    var activeTransportKind: DownloadTransportKind? = null,
    var activeWorkingFileName: String? = null,
    var resumeMetadataAvailable: Boolean = true,
    var forceRefreshYouTubeSource: Boolean = false,
    var avoidYouTubeDirectSource: Boolean = false,
    /** 本次正在传输的 YouTube 来源, 403 时据此告诉解析端是哪条流被拒 */
    var activeYouTubeSourceUrl: String? = null,
    var youTubeSourceRejectedBefore: Boolean = false
)
