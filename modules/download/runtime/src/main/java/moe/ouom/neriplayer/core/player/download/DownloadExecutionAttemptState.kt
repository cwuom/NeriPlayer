package moe.ouom.neriplayer.core.player.download

import java.io.File
import java.io.IOException
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.data.model.extension.ModRejectedUrl
import moe.ouom.neriplayer.network.range.ChunkRequestIOException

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
) {
    /** 本次正在用的来源 */
    var activeSource: ResolvedDownloadSource? = null

    /** 上一个地址失败后换到的备用地址，下一轮直接用它，不再解析 */
    private var spareSource: ResolvedDownloadSource? = null

    /** 模组给的地址都被拒绝以后交回去的那个，每次下载只再要一次 */
    var rejectedUrl: ModRejectedUrl? = null
        private set

    /** 换到备用地址。备用的也用完时，模组的歌回去再要一个新地址 */
    fun moveOn(error: Exception, fromMod: Boolean): Boolean {
        if (error !is IOException) return false
        return moveToSpareSource() || fromMod && error is ChunkRequestIOException && giveBack(error.responseCode)
    }

    private fun giveBack(status: Int): Boolean {
        val failed = activeSource?.takeIf { rejectedUrl == null } ?: return false
        rejectedUrl = ModRejectedUrl(failed.url, status)
        return true
    }

    fun takeSpareSource(): ResolvedDownloadSource? = spareSource.also { spareSource = null }

    /** 还有备用地址时换过去并返回 true */
    fun moveToSpareSource(): Boolean {
        val failed = activeSource ?: return false
        val next = failed.candidateUrls.firstOrNull() ?: return false
        spareSource = failed.copy(url = next, candidateUrls = failed.candidateUrls.drop(1))
        return true
    }
}
