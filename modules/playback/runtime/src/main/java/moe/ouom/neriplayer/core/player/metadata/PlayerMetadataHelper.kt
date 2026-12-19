package moe.ouom.neriplayer.core.player.metadata

import moe.ouom.neriplayer.data.local.media.isMediaStoreCoverReference
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.sync.nextLyricSyncRevision

internal fun shouldSkipSongMetadataMutation(
    currentSong: SongItem,
    updatedSong: SongItem,
    writeLyrics: Boolean,
    writeLocalMetadata: Boolean = false
): Boolean {
    return !writeLyrics && !writeLocalMetadata && currentSong == updatedSong
}

internal fun firstUsableLocalCoverReference(vararg candidates: () -> String?): String? =
    candidates.asSequence().map { it() }.firstOrNull { reference ->
        !reference.isNullOrBlank() &&
            !reference.startsWith("http://", ignoreCase = true) &&
            !reference.startsWith("https://", ignoreCase = true) &&
            !isMediaStoreCoverReference(reference)
    }

internal fun SongItem.withUpdatedLyricsPreservingOriginal(
    newLyrics: String? = matchedLyric,
    newTranslatedLyric: String? = matchedTranslatedLyric,
    newRomanizedLyric: String? = matchedRomanizedLyric,
    userEdited: Boolean = true,
    revision: Long = if (userEdited) nextLyricSyncRevision(lyricSyncRevision, System.currentTimeMillis()) else lyricSyncRevision,
    captureMatchedOriginals: Boolean = true
): SongItem {
    val canCaptureMatchedLyrics = captureMatchedOriginals && (!userEdited || lyricSyncEdited != true)
    return copy(
        matchedLyric = newLyrics,
        matchedTranslatedLyric = newTranslatedLyric,
        matchedRomanizedLyric = newRomanizedLyric,
        lyricSyncEdited = userEdited,
        lyricSyncRevision = revision,
        originalLyric = originalLyric ?: matchedLyric.takeIf { canCaptureMatchedLyrics },
        originalTranslatedLyric = originalTranslatedLyric
            ?: matchedTranslatedLyric.takeIf { canCaptureMatchedLyrics },
        originalRomanizedLyric = originalRomanizedLyric
            ?: matchedRomanizedLyric.takeIf { canCaptureMatchedLyrics }
    )
}

internal fun normalizeCustomMetadataValue(
    desiredValue: String?,
    baseValue: String?
): String? {
    val normalizedDesired = desiredValue?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: return null
    return normalizedDesired.takeIf { it != baseValue }
}

internal fun shouldWriteLocalCoverMetadata(
    restoreBaseCover: Boolean,
    nextCustomCover: String?,
    previousCustomCover: String?
): Boolean {
    return restoreBaseCover ||
        nextCustomCover != previousCustomCover
}

internal fun resolveLocalCoverWriteReference(
    restoreBaseCover: Boolean,
    requestedCoverReference: String?,
    restoredBaseCoverReference: String?
): String? {
    val reference = if (restoreBaseCover) {
        restoredBaseCoverReference
    } else {
        requestedCoverReference
    }
    return reference?.trim()?.takeIf(String::isNotBlank)?.takeUnless(::isMediaStoreCoverReference)
}

internal fun shouldMaterializeRemoteLocalCover(
    isLocalSong: Boolean,
    requestedCoverReference: String?,
    restoreBaseCover: Boolean,
    persistManualRemoteCover: Boolean
): Boolean {
    return isLocalSong &&
        (restoreBaseCover || persistManualRemoteCover) &&
        requestedCoverReference?.trim()?.isRemoteCoverReference() == true
}

internal fun resolveRestoredBaseCoverUrl(
    originalCoverUrl: String?,
    baseCoverUrl: String?,
    currentCustomCoverUrl: String?,
    preferredLocalCoverUrl: String? = null,
    requestedRestoreCoverUrl: String? = null,
    localOnly: Boolean = false
): String? {
    if (originalCoverUrl == "") return null
    val requestedRestoreCover = requestedRestoreCoverUrl
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.takeUnless(::isMediaStoreCoverReference)
    val preferredLocalCover = preferredLocalCoverUrl
        ?.trim()
        ?.takeIf { it.isNotBlank() && !it.isRemoteCoverReference() }
        ?.takeUnless(::isMediaStoreCoverReference)
    val customCover = currentCustomCoverUrl?.trim()?.takeIf { it.isNotBlank() }
        ?.takeUnless(::isMediaStoreCoverReference)
    val originalCover = originalCoverUrl
        ?.trim()
        ?.takeIf { it.isNotBlank() && it != customCover }
        ?.takeUnless(::isMediaStoreCoverReference)
    val baseCover = baseCoverUrl
        ?.trim()
        ?.takeIf { it.isNotBlank() && it != customCover }
        ?.takeUnless(::isMediaStoreCoverReference)
    if (localOnly) {
        return requestedRestoreCover
            ?.takeUnless(String::isRemoteCoverReference)
            ?: preferredLocalCover ?: originalCover
            ?.takeUnless(String::isRemoteCoverReference)
            ?: baseCover?.takeUnless(String::isRemoteCoverReference)
    }
    return requestedRestoreCover ?: preferredLocalCover ?: originalCover ?: baseCover ?: customCover.takeIf {
        originalCover == null && baseCover == null
    }
}

private fun String.isRemoteCoverReference(): Boolean {
    return startsWith("http://", ignoreCase = true) ||
        startsWith("https://", ignoreCase = true)
}

internal enum class LocalMetadataWritePlaybackAction {
    NONE,
    RELEASE_ONLY,
    RELEASE_AND_RESUME
}

internal fun resolveLocalMetadataWritePlaybackAction(
    isCurrentSong: Boolean,
    hasActiveMedia: Boolean,
    shouldResumePlayback: Boolean
): LocalMetadataWritePlaybackAction = when {
    !isCurrentSong || !hasActiveMedia -> LocalMetadataWritePlaybackAction.NONE
    shouldResumePlayback -> LocalMetadataWritePlaybackAction.RELEASE_AND_RESUME
    else -> LocalMetadataWritePlaybackAction.RELEASE_ONLY
}
