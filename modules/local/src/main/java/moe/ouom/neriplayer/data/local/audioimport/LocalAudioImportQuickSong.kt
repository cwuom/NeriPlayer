package moe.ouom.neriplayer.data.local.audioimport

import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.inspection.inspectQuickImpl
import moe.ouom.neriplayer.data.local.media.cover.mediaStoreAlbumArtUri
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.security.MessageDigest
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.isNeteaseManagedSourceStableKey
import moe.ouom.neriplayer.data.local.media.normalizeLocalAlbumIdentity
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.model.SongItem

internal fun computeStableSongId(source: String): Long {
    val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
    var stableId = 0L
    for (index in 0 until Long.SIZE_BYTES) {
        stableId = (stableId shl 8) or (digest[index].toLong() and 0xffL)
    }
    return stableId
}

internal fun buildQuickImportedSong(
    seed: QuickImportedSongSeed,
    unknownArtistLabel: String
): SongItem {
    val resolvedSource = seed.localFile?.absolutePath ?: seed.sourceRef
    val resolvedDisplayName = seed.localFile?.name ?: seed.displayName
    val fallbackTitle = resolvedDisplayName.substringBeforeLast('.').ifBlank {
        resolvedDisplayName.ifBlank {
            resolvedSource.substringAfterLast(File.separatorChar, resolvedSource)
        }
    }
    val parsedFileName = parseFileNameMetadata(resolvedDisplayName)
    val queriedTitle = normalizeQuickImportedMetadata(seed.title)
        ?.takeIf(::isReadableQuickImportedTitle)
    val resolvedParsedTitle = resolveParsedTitleFallback(
        currentTitle = queriedTitle,
        fallbackTitle = fallbackTitle,
        fileTitle = fallbackTitle,
        parsed = parsedFileName
    )
    val resolvedTitle = resolvedParsedTitle
        ?: queriedTitle
        ?: fallbackTitle
    val queriedArtist = normalizeQuickImportedMetadata(seed.artist)
    val resolvedArtist = resolveParsedArtistFallback(
        currentArtist = queriedArtist,
        fallbackArtist = unknownArtistLabel,
        parsed = parsedFileName
    ) ?: queriedArtist
        ?: unknownArtistLabel
    val resolvedAlbumSeed = resolveParsedAlbumFallback(
        currentAlbum = normalizeQuickImportedMetadata(seed.album),
        fallbackAlbum = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        parsed = parsedFileName
    ) ?: normalizeQuickImportedMetadata(seed.album)
    val resolvedAlbum = normalizeLocalAlbumIdentity(
        album = resolvedAlbumSeed,
        usesFallbackAlbum = resolvedAlbumSeed.isNullOrBlank(),
        stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(seed.sourceStableKey)
    )
    val stableId = computeStableSongId(seed.stableIdentitySource ?: resolvedSource)
    val filesystemCreation = seed.localFile?.let(::resolveFilesystemCreationObservation)
    val seedIsNonCreationTime = isNonCreationTimestampSource(seed.sourceAddedAtSource)
    val useFilesystemCreation = filesystemCreation != null &&
        (seed.sourceAddedAt == null || seedIsNonCreationTime)
    val sourceAddedAt = resolveScannedSourceAddedAt(
        preferredTimestampMs = if (useFilesystemCreation) filesystemCreation.timestampMs else seed.sourceAddedAt,
        fallbackTimestampMs = filesystemCreation?.timestampMs
    )
    val logicalCreatedAt = sourceAddedAt.takeIf { it > 0L && (!seedIsNonCreationTime || useFilesystemCreation) }
    val createdAtSource = if (useFilesystemCreation) "FILESYSTEM_BIRTH" else seed.sourceAddedAtSource
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?: when {
            seed.sourceAddedAt?.let { it > 0L } == true -> "PROVIDER_NATIVE"
            filesystemCreation != null -> "FILESYSTEM_BIRTH"
            else -> "UNKNOWN"
        }
    val createdAtConfidence = if (useFilesystemCreation) filesystemCreation.confidence else seed.sourceAddedAtConfidence
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?: when (createdAtSource) {
            "FILESYSTEM_BIRTH" -> filesystemCreation?.confidence ?: "EXACT"
            "PROVIDER_NATIVE" -> "PROVIDER_REPORTED"
            "MTIME_FALLBACK" -> "INFERRED"
            else -> "UNKNOWN"
        }

    return SongItem(
        id = stableId,
        name = resolvedTitle,
        artist = resolvedArtist,
        album = resolvedAlbum,
        albumId = 0L,
        durationMs = seed.durationMs?.takeIf { it > 0L } ?: 0L,
        coverUrl = seed.nearbyCoverUri.normalizeImportedCoverReference()
            ?: seed.mediaStoreCoverUri.normalizeImportedCoverReference(),
        mediaUri = preferredLocalMediaReference(
            localFilePath = seed.localFile?.absolutePath,
            mediaUri = seed.sourceRef
        ) ?: resolvedSource,
        originalName = resolvedTitle,
        originalArtist = resolvedArtist,
        originalCoverUrl = seed.nearbyCoverUri.normalizeImportedCoverReference()
            ?: seed.mediaStoreCoverUri.normalizeImportedCoverReference(),
        matchedLyric = seed.matchedLyric,
        matchedTranslatedLyric = seed.matchedTranslatedLyric,
        matchedRomanizedLyric = seed.matchedRomanizedLyric,
        originalLyric = seed.originalLyric,
        originalTranslatedLyric = seed.originalTranslatedLyric,
        originalRomanizedLyric = seed.originalRomanizedLyric,
        localFileName = resolvedDisplayName.ifBlank { null },
        localFilePath = seed.localFile?.absolutePath,
        channelId = "local",
        audioId = stableId.toString(),
        sourceStableKey = seed.sourceStableKey,
        addedAt = sourceAddedAt,
        sourceModifiedAtMs = seed.sourceModifiedAtMs.toValidTimestampMsOrNull()
            ?: seed.localFile?.lastModified().toValidTimestampMsOrNull()
            ?: seed.sourceAddedAt.takeIf {
                isModificationTimestampSource(seed.sourceAddedAtSource)
            }.toValidTimestampMsOrNull(),
        logicalCreatedAtMs = logicalCreatedAt,
        createdAtSource = createdAtSource,
        createdAtConfidence = createdAtConfidence
    )
}

internal fun buildQuickFolderScannedSong(
    candidate: FolderScanCandidate,
    unknownArtistLabel: String
): SongItem {
    return buildQuickImportedSong(
        seed = QuickImportedSongSeed(
            sourceRef = candidate.uri.toString(),
            displayName = candidate.displayName
                ?.takeIf(String::isNotBlank)
                ?: candidate.uri.lastPathSegment
                ?: candidate.uri.toString(),
            title = null,
            artist = null,
            album = null,
            durationMs = candidate.durationMs,
            sourceAddedAt = candidate.sourceAddedAt,
            sourceAddedAtSource = candidate.sourceAddedAtSource,
            sourceAddedAtConfidence = candidate.sourceAddedAtConfidence,
            nearbyCoverUri = candidate.nearbyCoverUri
        ),
        unknownArtistLabel = unknownArtistLabel
    )
}

fun buildQuickImportedSong(
    context: Context,
    uri: Uri,
    resolveNearbyCover: Boolean = true
): SongItem {
    val resolvedFile = resolveSourceFile(context, uri)
    val queryInfo = queryQuickImportedAudioInfo(context, uri)
    val filesystemCreation = resolvedFile
        ?.let(::resolveFilesystemCreationObservation)
    val durationMs = queryInfo.durationMs?.takeIf { it > 0L }
        ?: runCatching {
            inspectQuickImpl(
                context = context,
                uri = uri,
                includeAudioTrackInfo = true
            ).durationMs.takeIf { it > 0L }
        }.onFailure {
            NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "quick duration fallback unavailable for $uri: ${it.message}")
        }.getOrNull()
    val displayName = resolvedFile?.name
        ?: queryInfo.displayName
        ?: uri.lastPathSegment
        ?: uri.toString()
    val nearbyCoverUri = if (resolveNearbyCover) {
        LocalMediaSupport.findNearbyCover(resolvedFile)?.toURI()?.toString()
    } else {
        null
    }
    val lyrics = runCatching {
        LocalMediaSupport.inspectLyricsForScan(context, uri)
    }.getOrRethrowCancellation {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "quick local lyrics inspection failed for $uri: ${it.message}")
    }

    return buildQuickImportedSong(
        seed = QuickImportedSongSeed(
            sourceRef = uri.toString(),
            displayName = displayName,
            title = queryInfo.title,
            artist = queryInfo.artist,
            album = queryInfo.album,
            durationMs = durationMs,
            sourceAddedAt = filesystemCreation?.timestampMs ?: queryInfo.sourceAddedAt,
            sourceModifiedAtMs = queryInfo.sourceModifiedAtMs,
            sourceAddedAtSource = filesystemCreation?.let { "FILESYSTEM_BIRTH" }
                ?: queryInfo.sourceAddedAtSource,
            sourceAddedAtConfidence = filesystemCreation?.confidence
                ?: queryInfo.sourceAddedAtConfidence,
            localFile = resolvedFile,
            nearbyCoverUri = nearbyCoverUri,
            mediaStoreCoverUri = queryInfo.mediaStoreCoverUri,
            matchedLyric = lyrics?.lyric,
            matchedTranslatedLyric = lyrics?.translatedLyric,
            matchedRomanizedLyric = lyrics?.romanizedLyric,
            originalLyric = lyrics?.lyric,
            originalTranslatedLyric = lyrics?.translatedLyric,
            originalRomanizedLyric = lyrics?.romanizedLyric
        ),
        unknownArtistLabel = context.getString(CoreCommonR.string.music_unknown_artist)
    )
}

internal fun queryQuickImportedAudioInfo(context: Context, uri: Uri): QuickImportedAudioInfo {
    if (!uri.scheme.equals("content", ignoreCase = true)) {
        return QuickImportedAudioInfo()
    }

    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.DURATION,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DATE_MODIFIED
            ),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) {
                return@use QuickImportedAudioInfo()
            }
            val dateAddedIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
            val dateModifiedIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val dateAddedSeconds = dateAddedIndex
                .takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let(cursor::getLong)
            val dateModifiedSeconds = dateModifiedIndex
                .takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let(cursor::getLong)
            val sourceAddedAtSource = when {
                dateAddedSeconds?.let { it > 0L } == true -> "MEDIASTORE_DATE_ADDED"
                dateModifiedSeconds?.let { it > 0L } == true -> "MEDIASTORE_DATE_MODIFIED"
                else -> "UNKNOWN"
            }
            QuickImportedAudioInfo(
                sourceModifiedAtMs = dateModifiedSeconds.toEpochMillisOrNull(),
                title = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getString),
                artist = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getString),
                album = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getString),
                durationMs = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getLong),
                sourceAddedAt = resolveMediaStoreSourceAddedAt(
                    dateAddedSeconds = dateAddedSeconds,
                    dateModifiedSeconds = dateModifiedSeconds
                ),
                sourceAddedAtSource = sourceAddedAtSource,
                sourceAddedAtConfidence = when (sourceAddedAtSource) {
                    "MEDIASTORE_DATE_ADDED" -> "PROVIDER_REPORTED"
                    "MEDIASTORE_DATE_MODIFIED" -> "INFERRED"
                    else -> "UNKNOWN"
                },
                mediaStoreCoverUri = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getLong)
                    ?.takeIf { it > 0L }
                    ?.let(::mediaStoreAlbumArtUri),
                displayName = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    .takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getString)
            )
        } ?: QuickImportedAudioInfo()
    }.getOrElse {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "Quick metadata query failed for $uri: ${it.message}")
        QuickImportedAudioInfo()
    }
}
