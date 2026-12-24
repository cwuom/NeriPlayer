package moe.ouom.neriplayer.core.download

import java.io.File
import moe.ouom.neriplayer.data.model.SongItem

data class PendingResumableDownload(
    val song: SongItem,
    val workingFile: File,
    val operationId: String? = null
)

internal data class CancelledPendingDownloadOperation(
    val stableKey: String,
    val operationId: String
)

internal data class WorkingResumeFingerprint(
    val sourceUrl: String? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val expectedContentLength: Long? = null,
    /** 来源给文件的编号，见 ResolvedDownloadSource */
    val contentId: String? = null
) {
    val validator: String?
        get() = etag?.trim()?.takeIf { value ->
            value.length >= 2 &&
                !value.startsWith("W/", ignoreCase = true) &&
                value.startsWith('"') &&
                value.endsWith('"')
        }
}

internal data class PendingDownloadQueueEntry(
    val stableKey: String,
    val song: SongItem,
    val order: Int,
    val queuedAtMs: Long,
    val operationId: String? = null,
    val requiresWifiNetwork: Boolean = true
)
