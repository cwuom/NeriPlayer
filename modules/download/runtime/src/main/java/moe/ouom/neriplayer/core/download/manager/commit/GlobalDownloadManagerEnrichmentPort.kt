package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.manager.recovery.invalidCoreAudioReason
import moe.ouom.neriplayer.core.download.manager.recovery.requeueInvalidCoreAudio
import moe.ouom.neriplayer.data.model.SongItem

internal object GlobalDownloadManagerEnrichmentPort : DownloadEnrichmentPort {
    override suspend fun requeueInvalidCoreAudio(
        context: Context,
        song: SongItem,
        operationId: String,
        audioReference: String?,
        expectedLeaseId: String?,
        reason: String,
        directoryLeaseOwned: Boolean
    ): Boolean =
        GlobalDownloadManager.requeueInvalidCoreAudio(
            context,
            song,
            operationId,
            audioReference,
            expectedLeaseId,
            reason,
            directoryLeaseOwned
        )

    override suspend fun invalidCoreAudioReason(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        operationId: String
    ): String? =
        GlobalDownloadManager.invalidCoreAudioReason(
            context = context,
            song = song,
            audio = audio,
            operationId = operationId
        )
}
