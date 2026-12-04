package moe.ouom.neriplayer.core.download.manager.recovery

import android.content.Context
import moe.ouom.neriplayer.core.download.FinalizedDownloadedAudioProbe
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.manager.commit.inspectFinalizedDownloadedAudio as inspectAudio

internal object GlobalDownloadManagerLegacyPreviewClipsPort : LegacyPreviewClipsPort {
    override suspend fun inspectFinalizedDownloadedAudio(context: Context, audio: StoredEntry): FinalizedDownloadedAudioProbe =
        inspectAudio(context, audio)
}
