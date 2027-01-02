package moe.ouom.neriplayer.core.download.manager.facade

import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadUserRequests
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.quality.DownloadQualityChoice
import moe.ouom.neriplayer.core.download.quality.DownloadQualityQuestions
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus

internal fun resolveSongLocationImpl(song: SongItem): String? {
    song.localFilePath
        ?.takeIf { it.isNotBlank() }
        ?.let { return it }

    val mediaUri = song.mediaUri?.takeIf { it.isNotBlank() } ?: return null
    return when {
        mediaUri.startsWith("/") -> mediaUri
        mediaUri.startsWith("file://") -> mediaUri
        mediaUri.startsWith("content://") -> mediaUri
        else -> null
    }
}

internal fun matchesExpectedDownloadFileNameImpl(
    song: SongItem,
    audio: StoredEntry
): Boolean {
    val baseNames = ManagedDownloadStorage.buildCandidateBaseNames(song)
    val audioBaseName = audio.nameWithoutExtension
    val normalizedAudioBaseName = audioBaseName.replace(Regex(" \\(\\d+\\)$"), "")
    return baseNames.any { candidate ->
        candidate == audioBaseName || candidate == normalizedAudioBaseName
    }
}

internal class DownloadTaskInteraction(
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadRuntime: DownloadRuntime,
    private val scope: CoroutineScope,
    private val taskStore: DownloadTaskStore,
    private val downloadUserRequests: DownloadUserRequests
) {
    internal fun resumeDownloadTaskImpl(context: Context, songKey: String) {
        val task = taskStore.findTask(songKey) ?: return
        if (
            task.status != DownloadStatus.CANCELLED &&
            task.status != DownloadStatus.FAILED &&
            task.status != DownloadStatus.WAITING_NETWORK &&
            task.progress?.stage != DownloadStage.WAITING_RETRY
        ) {
            return
        }

        val appContext = context.applicationContext
        val requestedAdmissionTicket = downloadAdmissionGate.openTicketOrNull()
        scope.launch {
            if (task.status == DownloadStatus.CANCELLED) {
                // 等于重新下载，先问音质。没选之前旧记录一点不动，选好以后走的是在歌单里再点一次下载的流程
                if (DownloadQualityQuestions.ask(appContext, listOf(task.song), isBatch = false, DownloadQualityChoice.Ask)) return@launch
                DownloadExecutionHosts.default.cancelForSong(
                    context = appContext,
                    songKey = songKey
                )
                if (
                    !downloadRuntime.awaitSongCancellationSettled(
                        songKey = songKey,
                        clearCancellationWhenSettled = false,
                        logProgress = false
                    )
                ) {
                    NPLogger.w(TAG, "取消中的下载仍未收敛，暂不恢复: song=${task.song.name}")
                    return@launch
                }
                DownloadExecutionRoomStore.purgeCancelled(appContext, setOf(songKey))
            }
            downloadCancellation.unmarkCancelled(songKey)
            downloadUserRequests.scheduleUserDownload(
                context = appContext,
                song = task.song,
                skipTrafficRiskPrompt = false,
                preserveStaging = task.status != DownloadStatus.CANCELLED,
                replacingAttemptId = task.attemptId,
                requestedAdmissionTicket = requestedAdmissionTicket,
                manualRetry = true,
                quality = DownloadQualityQuestions.previousChoice(appContext, songKey)
            )
        }
    }
}
