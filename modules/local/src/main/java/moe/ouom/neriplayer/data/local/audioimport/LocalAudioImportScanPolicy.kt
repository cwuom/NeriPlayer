package moe.ouom.neriplayer.data.local.audioimport

import java.util.Locale
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.local.media.isMediaStoreSidecarReference
import moe.ouom.neriplayer.data.local.media.isMediaStoreUri
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.model.SongItem

fun <T> Result<T>.getOrRethrowCancellation(
    onFailure: (Throwable) -> Unit
): T? {
    return fold(
        onSuccess = { it },
        onFailure = { error ->
            if (error is CancellationException) throw error
            onFailure(error)
            null
        }
    )
}

fun shouldKeepMediaStoreAudioRow(
    hasResolvedFile: Boolean,
    hasProviderAudioReference: Boolean,
    hasReadableMediaStoreReference: Boolean
): Boolean {
    return hasResolvedFile ||
        hasProviderAudioReference ||
        hasReadableMediaStoreReference
}

fun shouldFallbackToDocumentFileAfterTraversalFailure(error: Throwable): Boolean {
    return error !is CancellationException
}

fun shouldProbeMediaStoreContentReference(
    rowOrdinal: Int,
    hasResolvedFile: Boolean,
    probeLimit: Int = 256
): Boolean {
    return hasResolvedFile || rowOrdinal in 1..probeLimit
}

fun hasUsableMediaStoreContentReference(
    rowOrdinal: Int,
    hasResolvedFile: Boolean,
    probeSucceeded: Boolean,
    probeLimit: Int = 256
): Boolean {
    return hasResolvedFile ||
        !shouldProbeMediaStoreContentReference(
            rowOrdinal = rowOrdinal,
            hasResolvedFile = false,
            probeLimit = probeLimit
        ) || probeSucceeded
}

fun shouldDeferExpensiveScanMetadata(
    songCount: Int,
    threshold: Int = 256
): Boolean {
    return songCount > threshold
}

fun shouldHydrateLocalSongFastIdentity(
    song: SongItem,
    metadataReference: String?
): Boolean {
    if (!metadataReference.isNullOrBlank() &&
        !isMediaStoreSidecarReference(metadataReference)
    ) {
        return true
    }
    val source = song.localMediaUri()
    if (source != null) {
        return !isMediaStoreUri(source) ||
            needsLocalIdentityMetadataProbe(song)
    }
    return if (isMediaStoreSourceReference(song.mediaUri)) {
        needsLocalIdentityMetadataProbe(song)
    } else {
        true
    }
}

internal fun isMediaStoreSourceReference(reference: String?): Boolean {
    val normalized = reference?.trim()?.lowercase(Locale.ROOT) ?: return false
    return normalized.startsWith("content://media/") ||
        normalized.startsWith("content://com.android.providers.media.documents/")
}
