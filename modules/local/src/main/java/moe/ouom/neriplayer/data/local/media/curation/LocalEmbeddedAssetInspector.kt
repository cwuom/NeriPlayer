package moe.ouom.neriplayer.data.local.media.curation

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.inspection.inspectTagLibMetadata
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.model.SongItem

object LocalEmbeddedAssetInspector {
    private const val TAG = "LocalEmbeddedAssets"

    /** 文件不可读或容器不受 TagLib 支持时返回 null，调用方应把它当作"无法嵌入"而不是"缺失" */
    suspend fun inspect(context: Context, song: SongItem): LocalEmbeddedAssetState? =
        withContext(Dispatchers.IO) {
            song.localMediaUriCandidates(context).firstNotNullOfOrNull { candidate ->
                runCatchingNonCancellation { inspectCandidate(context, candidate) }
                    .onFailure { error ->
                        NPLogger.fallback(TAG, "inspect embedded assets failed", error)
                    }
                    .getOrNull()
            }
        }

    private fun inspectCandidate(context: Context, candidate: Uri): LocalEmbeddedAssetState? {
        val resolved = resolveInspectableLocalMedia(
            context = context,
            uri = candidate,
            allowDescriptorFallback = true
        )
        val metadata = inspectTagLibMetadata(
            context = context,
            uri = resolved.playableUri,
            file = resolved.file,
            includeEmbeddedAssets = true,
            includeEmbeddedLyrics = true,
            includeAudioProperties = false
        ) ?: return null
        return LocalEmbeddedAssetState(
            embeddedLyricBytes = metadata.lyrics?.trim()?.toByteArray()?.size ?: 0,
            embeddedCoverBytes = metadata.coverBytes?.size ?: 0,
            fileSizeBytes = resolved.file?.length()?.takeIf { it > 0L }
                ?: resolved.queried.sizeBytes?.takeIf { it > 0L },
            audioExtension = resolved.fileExtension
        )
    }
}
