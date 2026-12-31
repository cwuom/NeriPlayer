package moe.ouom.neriplayer.data.local.audioimport

import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.inspection.inspectQuickImpl
import moe.ouom.neriplayer.data.local.media.inspection.inspectTagLibMetadata
import moe.ouom.neriplayer.data.local.media.sidecar.parseLocalMetadataSidecarImpl
import moe.ouom.neriplayer.data.local.media.tags.ContainerMetadata
import moe.ouom.neriplayer.data.local.media.tags.readTextContentImpl
import moe.ouom.neriplayer.data.local.media.inspection.resolveDurationFastImpl
import moe.ouom.neriplayer.data.local.media.inspection.toSongItemImpl
import android.content.Context
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.CoverReferenceValidation
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_SUFFIX
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.LocalMetadataSidecar
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.isExternalStorageDocumentUri
import moe.ouom.neriplayer.data.local.media.isMediaStoreSidecarReference
import moe.ouom.neriplayer.data.local.media.isNeteaseManagedSourceStableKey
import moe.ouom.neriplayer.data.local.media.isUsableCoverReference
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.localMediaReadUri
import moe.ouom.neriplayer.data.local.media.normalizeLocalAlbumIdentity
import moe.ouom.neriplayer.data.local.media.preferredLocalMediaReference
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.media.validateCoverReference
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalMediaDetails

internal fun mergeImportedSongMetadata(
    quickSong: SongItem,
    detailedSong: SongItem
): SongItem {
    val resolvedName = detailedSong.name
        .takeIf(::isReadableQuickImportedTitle)
        ?: quickSong.name
    val resolvedArtist = normalizeQuickImportedMetadata(detailedSong.artist)
        ?: quickSong.artist
    val resolvedAlbum = normalizeLocalAlbumIdentity(
        album = normalizeQuickImportedMetadata(detailedSong.album) ?: quickSong.album,
        usesFallbackAlbum = false,
        stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(
            detailedSong.sourceStableKey ?: quickSong.sourceStableKey
        )
    )
    val resolvedCoverUrl = selectMergedImportedCoverReference(
        quickCover = quickSong.coverUrl,
        detailedCover = detailedSong.coverUrl
    )
    val quickLocalPath = quickSong.localFilePath?.takeIf { it.isNotBlank() }
    val detailedLocalPath = detailedSong.localFilePath?.takeIf { it.isNotBlank() }
    val resolvedLocalPath = quickLocalPath ?: detailedLocalPath
    val shouldAdoptDetailedIdentity = quickLocalPath == null && detailedLocalPath != null
    val resolvedId = if (shouldAdoptDetailedIdentity) detailedSong.id else quickSong.id
    val resolvedAudioId = if (shouldAdoptDetailedIdentity) {
        detailedSong.audioId ?: detailedSong.id.toString()
    } else {
        quickSong.audioId ?: detailedSong.audioId
    }
    val resolvedMediaUri = preferredLocalMediaReference(
        localFilePath = resolvedLocalPath,
        mediaUri = quickSong.mediaUri ?: detailedSong.mediaUri
    ) ?: quickSong.mediaUri ?: detailedSong.mediaUri
    val resolvedSourceStableKey = quickSong.sourceStableKey ?: detailedSong.sourceStableKey

    return quickSong.copy(
        id = resolvedId,
        name = resolvedName,
        artist = resolvedArtist,
        album = resolvedAlbum,
        durationMs = detailedSong.durationMs.takeIf { it > 0L } ?: quickSong.durationMs,
        coverUrl = resolvedCoverUrl,
        matchedLyric = detailedSong.matchedLyric,
        matchedTranslatedLyric = detailedSong.matchedTranslatedLyric,
        matchedRomanizedLyric = detailedSong.matchedRomanizedLyric,
        originalName = resolveImportedOriginalText(
            quickSong.originalName, quickSong.name, detailedSong.originalName, quickSong.customName
        )
            ?: resolvedName,
        originalArtist = resolveImportedOriginalText(
            quickSong.originalArtist, quickSong.artist, detailedSong.originalArtist, quickSong.customArtist
        )
            ?: resolvedArtist,
        originalCoverUrl = if (quickSong.originalCoverUrl == "" || detailedSong.originalCoverUrl == "") "" else selectMergedImportedCoverReference(
            quickCover = quickSong.originalCoverUrl,
            detailedCover = detailedSong.originalCoverUrl
        ) ?: resolvedCoverUrl,
        originalLyric = quickSong.originalLyric ?: detailedSong.originalLyric,
        originalTranslatedLyric = quickSong.originalTranslatedLyric
            ?: detailedSong.originalTranslatedLyric,
        originalRomanizedLyric = quickSong.originalRomanizedLyric
            ?: detailedSong.originalRomanizedLyric,
        mediaUri = resolvedMediaUri,
        localFileName = quickSong.localFileName ?: detailedSong.localFileName,
        localFilePath = resolvedLocalPath,
        channelId = quickSong.channelId ?: detailedSong.channelId ?: "local",
        audioId = resolvedAudioId,
        sourceStableKey = resolvedSourceStableKey
    ).withEditedLyricsFrom(quickSong)
}

private fun SongItem.withEditedLyricsFrom(song: SongItem): SongItem {
    if (song.lyricSyncEdited != true) return this
    // 应用内匹配的歌词可能无法写入只读目录，重新读取文件时保留这些修改
    return copy(
        matchedLyric = song.matchedLyric ?: matchedLyric,
        matchedTranslatedLyric = song.matchedTranslatedLyric ?: matchedTranslatedLyric,
        matchedRomanizedLyric = song.matchedRomanizedLyric ?: matchedRomanizedLyric,
        matchedLyricSource = song.matchedLyricSource,
        matchedSongId = song.matchedSongId
    )
}

/** 读取 [original] 的标签期间，用户在 [current] 上的修改不能被读取结果盖掉；读取结果自己改动的字段照常生效 */
internal fun SongItem.withEditsSince(original: SongItem, current: SongItem): SongItem {
    fun <T> latest(field: (SongItem) -> T): T = field(if (field(this) == field(original)) current else this)
    val merged = copy(
        customName = latest(SongItem::customName),
        customArtist = latest(SongItem::customArtist),
        customCoverUrl = latest(SongItem::customCoverUrl),
        userLyricOffsetMs = latest(SongItem::userLyricOffsetMs)
    )
    // 恢复原歌词会清除编辑标记，所以只要歌词变过就整体沿用，不看标记
    return if (current.hasSameLyricsAs(original)) merged else merged.withMatchedLyricsFrom(current)
}

private fun SongItem.hasSameLyricsAs(other: SongItem): Boolean = withMatchedLyricsFrom(other) == this

/** 重新读取文件后，文件里没有歌词时保留 [entry] 在线匹配或手动编辑的歌词 */
internal fun SongItem.withMatchedLyricsOf(entry: SongItem): SongItem {
    val keepsOnlineMatch = entry.matchedLyricSource != null && matchedLyric == null
    if (entry.lyricSyncEdited != true && !keepsOnlineMatch) return this
    return withMatchedLyricsFrom(entry)
}

internal fun SongItem.withMatchedLyricsFrom(entry: SongItem): SongItem = copy(
    matchedLyric = entry.matchedLyric,
    matchedTranslatedLyric = entry.matchedTranslatedLyric,
    matchedRomanizedLyric = entry.matchedRomanizedLyric,
    matchedLyricSource = entry.matchedLyricSource,
    matchedSongId = entry.matchedSongId,
    lyricSyncRevision = entry.lyricSyncRevision,
    lyricSyncEdited = entry.lyricSyncEdited
)

internal fun hydrateLocalSongMetadata(
    context: Context,
    song: SongItem,
    includeEmbeddedAssets: Boolean = true,
    inspect: (Context, SongItem, Boolean) -> LocalMediaDetails? = { app, target, includeAssets ->
        if (includeAssets) LocalMediaSupport.inspect(app, target) else LocalMediaSupport.inspectMetadataOnly(app, target)
    }
): SongItem {
    if (!LocalSongSupport.isLocalSong(song, context)) {
        return song
    }
    val details = runCatching {
        inspect(context, song, includeEmbeddedAssets)
    }.getOrRethrowCancellation {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "hydrate local metadata failed for ${song.name}: ${it.message}")
    } ?: return song

    return mergeImportedSongMetadata(
        quickSong = song,
        detailedSong = toImportedSongItem(context, details)
    )
}

/**
 * 只补全标题、歌手和专辑, 用于快速扫描发现占位元信息的条目
 */
internal fun hydrateLocalSongIdentityMetadata(
    context: Context,
    song: SongItem
): SongItem {
    if (!LocalSongSupport.isLocalSong(song, context)) return song
    val sidecarHydrated = hydrateLocalSongFastIdentity(context, song)
    if (!needsLocalIdentityMetadataProbe(sidecarHydrated)) {
        return sidecarHydrated
    }
    val details = runCatching {
        LocalMediaSupport.inspectMetadataOnly(
            context = context,
            song = sidecarHydrated,
            resolveCoverFallback = false
        )
    }.getOrRethrowCancellation {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "hydrate local identity metadata failed for ${song.name}: ${it.message}")
    } ?: return sidecarHydrated
    return mergeImportedSongMetadata(
        quickSong = sidecarHydrated,
        detailedSong = toImportedSongItem(context, details)
    )
}

internal fun hydrateLocalSongTextMetadata(
    context: Context,
    song: SongItem,
    resolveCoverFallback: Boolean = true,
    includeEmbeddedFallback: Boolean = true,
    includeEmbeddedCoverFallback: Boolean = true,
    resolveDurationFallback: Boolean = true
): SongItem {
    val identityHydrated = hydrateLocalSongFastIdentity(context, song)
    return hydrateLocalSongTextMetadataWithKnownSidecars(
        context = context,
        song = identityHydrated,
        resolveCoverFallback = resolveCoverFallback,
        includeEmbeddedFallback = includeEmbeddedFallback,
        includeEmbeddedCoverFallback = includeEmbeddedCoverFallback,
        resolveDurationFallback = resolveDurationFallback,
        knownSidecarReferences = null
    )
}

internal fun hydrateLocalSongDurationMetadata(
    context: Context,
    song: SongItem
): SongItem {
    if (!LocalSongSupport.isLocalSong(song, context) || song.durationMs > 0L) {
        return song
    }
    val durationMs = song.localMediaReadUri(context)?.let { uri ->
        runCatching { resolveDurationFastImpl(context, uri) }
            .onFailure {
                NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "local duration probe unavailable for ${song.name}: ${it.message}")
            }
            .getOrDefault(0L)
    } ?: 0L
    return durationMs.takeIf { it > 0L }?.let { song.copy(durationMs = it) } ?: song
}

internal fun hydrateLocalSongTextMetadataWithKnownSidecars(
    context: Context,
    song: SongItem,
    resolveCoverFallback: Boolean = true,
    includeEmbeddedFallback: Boolean = true,
    includeEmbeddedCoverFallback: Boolean = true,
    resolveDurationFallback: Boolean = true,
    knownSidecarReferences: LocalKnownSidecarReferences? = null
): SongItem {
    if (!LocalSongSupport.isLocalSong(song, context)) {
        return song
    }
    val lyricMetadata = runCatching {
        LocalMediaSupport.inspectLyricsFast(
            context = context,
            song = song,
            includeStoredFallback = false,
            includeEmbeddedFallback = includeEmbeddedFallback,
            knownSidecarReferences = knownSidecarReferences
        )
    }.getOrRethrowCancellation {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "hydrate local text metadata failed for ${song.name}: ${it.message}")
    } ?: return song
    val existingCover = song.coverUrl.normalizeImportedCoverReference()
    val originalCover = if (song.originalCoverUrl == "") "" else
        song.originalCoverUrl.normalizeImportedCoverReference()
    val knownCover = knownSidecarReferences?.cover.normalizeImportedCoverReference()
    val nearbyCover = if (knownCover != null) {
        knownCover
    } else if (resolveCoverFallback && existingCover == null) {
        runCatching {
            LocalMediaSupport.resolveNearbyCoverUri(context, song)
                ?: LocalMediaSupport.peekCachedEmbeddedCoverUri(context, song)
                ?: includeEmbeddedCoverFallback
                    .takeIf { it }
                    ?.let { LocalMediaSupport.resolveCoverUri(context, song) }
        }.getOrNull()
    } else {
        null
    }
    val durationMs = if (song.durationMs > 0L || !resolveDurationFallback) {
        song.durationMs
    } else {
        runCatching {
            inspectQuickImpl(
                context = context,
                uri = song.localMediaReadUri(context) ?: return@runCatching 0L,
                includeAudioTrackInfo = true
            ).durationMs.takeIf { it > 0L } ?: 0L
        }.onFailure {
            NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "local duration fallback unavailable for ${song.name}: ${it.message}")
        }.getOrDefault(0L)
    }
    return song.copy(
        coverUrl = knownCover ?: existingCover ?: nearbyCover,
        originalCoverUrl = originalCover ?: knownCover ?: nearbyCover,
        durationMs = durationMs,
        matchedLyric = lyricMetadata.lyric ?: song.matchedLyric,
        matchedTranslatedLyric = lyricMetadata.translatedLyric
            ?: song.matchedTranslatedLyric,
        matchedRomanizedLyric = lyricMetadata.romanizedLyric
            ?: song.matchedRomanizedLyric,
        originalLyric = song.originalLyric ?: lyricMetadata.originalLyricBaseline,
        originalTranslatedLyric = song.originalTranslatedLyric
            ?: lyricMetadata.translatedLyricBaseline,
        originalRomanizedLyric = song.originalRomanizedLyric
            ?: lyricMetadata.romanizedLyricBaseline,
        matchedLyricSource = if (lyricMetadata.lyric != null) {
            null
        } else {
            song.matchedLyricSource
        },
        matchedSongId = if (lyricMetadata.lyric != null) {
            null
        } else {
            song.matchedSongId
        }
    ).withEditedLyricsFrom(song).let { LocalMediaSupport.retainEmbeddedSongCovers(context, it) }
}

/**
 * 只补全已经可直接访问的本地封面，避免扫描后台读取并持久化整段歌词
 */
internal fun hydrateLocalSongCoverMetadata(
    context: Context,
    song: SongItem
): SongItem = hydrateLocalSongCoverMetadataResult(context, song).song

internal fun hydrateLocalSongCoverMetadataResult(
    context: Context,
    song: SongItem
): LocalCoverHydrationResult {
    if (!LocalSongSupport.isLocalSong(song, context)) {
        return LocalCoverHydrationResult(song)
    }
    val existingCover = song.coverUrl
        ?.trim()
        ?.takeIf(String::isNotBlank)
    val existingCoverValidation = existingCover?.let {
        validateCoverReference(context, it)
    }
    val originalCover = song.originalCoverUrl
        ?.trim()
        ?.takeIf(String::isNotBlank)
    val originalCoverValidation = originalCover?.let {
        validateCoverReference(context, it)
    }
    if (existingCoverValidation == CoverReferenceValidation.USABLE) {
        if (originalCover == null || originalCoverValidation != CoverReferenceValidation.INVALID) {
            return LocalCoverHydrationResult(song)
        }
        return LocalCoverHydrationResult(song.copy(originalCoverUrl = existingCover))
    }
    val metadata = runCatching {
        LocalMediaSupport.readLocalMetadataSidecarFast(
            context = context,
            song = song
        )
    }.getOrNull()
    val resolvedCover = sequence<String?> {
        song.customCoverUrl?.let { yield(it) }
        metadata?.coverPath?.let { yield(it) }
        metadata?.customCoverUrl?.let { yield(it) }
        val managedCover = runCatching {
            resolveCachedManagedCoverReference(
                song = song,
                metadata = metadata ?: return@runCatching null
            )
        }.getOrNull()
        if (managedCover != null) yield(managedCover)
        val nearbyCover = runCatching {
            LocalMediaSupport.resolveNearbyCoverUri(context, song)
        }.getOrNull()
        if (nearbyCover != null) yield(nearbyCover)
        val mediaStoreCover = runCatching {
            LocalMediaSupport.peekMediaStoreAlbumArtUri(context, song)
        }.getOrNull()
        if (mediaStoreCover != null) yield(mediaStoreCover)
        val cachedEmbeddedCover = runCatching {
            LocalMediaSupport.peekCachedEmbeddedCoverUri(context, song)
        }.getOrNull()
        if (cachedEmbeddedCover != null) yield(cachedEmbeddedCover)
        val resolvedLocalCover = runCatching {
            LocalMediaSupport.resolveCoverUri(context, song)
        }.getOrNull()
        if (resolvedLocalCover != null) yield(resolvedLocalCover)
        metadata?.coverUrl?.let { yield(it) }
        metadata?.originalCoverUrl?.let { yield(it) }
        song.originalCoverUrl?.let { yield(it) }
        }
        .mapNotNull { candidate -> candidate?.trim()?.takeIf(String::isNotBlank) }
        .firstOrNull { isUsableCoverReference(context, it) }
    if (resolvedCover == null) {
        if (
            existingCoverValidation != CoverReferenceValidation.INVALID &&
            originalCoverValidation != CoverReferenceValidation.INVALID
        ) {
            return LocalCoverHydrationResult(song)
        }
        return LocalCoverHydrationResult(
            song = song.copy(
                coverUrl = existingCover
                    ?.takeUnless { existingCoverValidation == CoverReferenceValidation.INVALID },
                originalCoverUrl = if (song.originalCoverUrl == "") "" else originalCover
                    ?.takeUnless { originalCoverValidation == CoverReferenceValidation.INVALID }
            ),
            clearCoverUrl = existingCoverValidation == CoverReferenceValidation.INVALID,
            clearOriginalCoverUrl =
                originalCoverValidation == CoverReferenceValidation.INVALID
        )
    }
    val resolvedOriginalCover = if (song.originalCoverUrl == "" || metadata?.originalCoverUrl == "") "" else originalCover
        ?.trim()
        ?.takeIf(String::isNotBlank)
        ?.takeIf { isUsableCoverReference(context, it) }
        ?: resolvedCover
    return LocalCoverHydrationResult(
        song.copy(
            coverUrl = resolvedCover,
            originalCoverUrl = resolvedOriginalCover
        )
    )
}

internal fun hydrateLocalSongFastIdentity(
    context: Context,
    song: SongItem,
    metadataReference: String? = null
): SongItem {
    val shouldReadSidecar = shouldHydrateLocalSongFastIdentity(song, metadataReference)
    if (!isRawId3IdentityCandidate(song) && !shouldReadSidecar) {
        return song
    }
    val rawMetadata = readRawId3Identity(context, song)
    val adjacentMetadata = song.localFilePath?.takeUnless { it.startsWith("content://", ignoreCase = true) }
        ?.let(::File)?.let { file -> File(file.parentFile, file.name + LOCAL_METADATA_SUFFIX) }
        ?.takeIf(File::isFile)?.absolutePath
    val reference = metadataReference ?: adjacentMetadata
    val sidecarHydrated = if (shouldReadSidecar || reference != null) {
        hydrateLocalSongFromMetadataSidecar(context, song, reference)
    } else {
        song
    }
    return repairQuickIdentityFromFileName(hydrateLocalSongRawId3Identity(sidecarHydrated, rawMetadata, song))
}

internal fun toImportedSongItem(context: Context, details: LocalMediaDetails): SongItem {
    val mapped = toSongItemImpl(details)
    if (mapped.matchedLyric == null && mapped.matchedTranslatedLyric == null && mapped.matchedRomanizedLyric == null) {
        return mapped
    }
    val metadata = LocalMediaSupport.readLocalMetadataSidecarFast(context, mapped)
    val lyrics = runCatching {
        LocalMediaSupport.inspectLyricsFast(
            context = context,
            song = mapped,
            includeStoredFallback = false,
            forceRefresh = true
        )
    }.getOrRethrowCancellation {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "import original lyrics unavailable: ${it.message}")
    }
    return mapped.copy(
        originalLyric = metadata?.originalLyric ?: lyrics?.originalLyricBaseline,
        originalTranslatedLyric = metadata?.originalTranslatedLyric ?: lyrics?.translatedLyricBaseline,
        originalRomanizedLyric = metadata?.originalRomanizedLyric ?: lyrics?.romanizedLyricBaseline
    )
}

/** 先核对 MP3 原始标签；身份仍然只是文件名猜测时再读一次容器标签，其他格式只能靠这一步 */
internal fun hydrateScannedSongRawIdentity(
    context: Context,
    song: SongItem,
    readTags: (Context, SongItem) -> ContainerMetadata? = ::readTagLibIdentity
): SongItem {
    val rawHydrated = hydrateLocalSongRawId3Identity(song, readRawId3Identity(context, song), originalSnapshot = song)
    if (!isIdentityGuessedFromFileName(rawHydrated)) return rawHydrated
    return hydrateLocalSongRawId3Identity(rawHydrated, readTags(context, rawHydrated), originalSnapshot = rawHydrated)
}

/** 只读歌名、歌手和专辑，不碰封面、歌词和音频参数，批量导入时也够快 */
private fun readTagLibIdentity(context: Context, song: SongItem): ContainerMetadata? {
    val uri = song.localMediaReadUri(context) ?: return null
    val file = song.localFilePath?.takeUnless { it.startsWith("content://", ignoreCase = true) }?.let(::File)
    val tags = inspectTagLibMetadata(
        context = context,
        uri = uri,
        file = file,
        includeEmbeddedAssets = false,
        includeAudioProperties = false
    ) ?: return null
    return ContainerMetadata(title = tags.title, artist = tags.artist, album = tags.album)
}

internal fun hydrateLocalSongFromIndexedMetadataSidecar(
    context: Context,
    song: SongItem,
    metadataReference: String?
): SongItem {
    val reference = metadataReference?.trim()?.takeIf(String::isNotBlank)
        ?.takeUnless(::isMediaStoreSidecarReference) ?: return song
    val metadata = runCatching {
        readTextContentImpl(context, reference)
            ?.let { parseLocalMetadataSidecarImpl(reference, it) }
    }.getOrRethrowCancellation {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "indexed metadata sidecar unavailable: ${it.message}")
    } ?: return song
    return hydrateLocalSongFromMetadataSidecar(context, song, metadata)
}

internal fun hydrateLocalSongFromMetadataSidecar(
    context: Context,
    song: SongItem,
    metadataReference: String? = null
): SongItem {
    val metadata = runCatching {
        LocalMediaSupport.readLocalMetadataSidecarFast(
            context = context,
            song = song,
            metadataReference = metadataReference
        )
    }.getOrNull() ?: return song
    return hydrateLocalSongFromMetadataSidecar(context, song, metadata)
}

private fun hydrateLocalSongFromMetadataSidecar(
    context: Context,
    song: SongItem,
    metadata: LocalMetadataSidecar
): SongItem {
    val resolvedName = firstMeaningfulMetadataValue(
        metadata.customName,
        metadata.name,
        metadata.originalName
    )
    val resolvedArtist = firstMeaningfulMetadataValue(
        metadata.customArtist,
        metadata.artist,
        metadata.originalArtist
    )
    val resolvedAlbum = firstMeaningfulMetadataValue(metadata.album)?.let {
        normalizeLocalAlbumIdentity(
            album = it,
            usesFallbackAlbum = false,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(metadata.stableKey)
        )
    }
    val sidecarCover = firstMeaningfulMetadataValue(metadata.coverPath)
    val reboundCover = if (sidecarCover != null &&
        isPotentiallyStaleSafCoverReference(sidecarCover)
    ) {
        resolveCachedManagedCoverReference(song, metadata)
    } else {
        null
    }
    val metadataFallbackCover = listOf(
        metadata.customCoverUrl,
        metadata.coverUrl,
        metadata.originalCoverUrl
    )
        .mapNotNull(::normalizeQuickImportedMetadata)
        .mapNotNull { it.normalizeImportedCoverReference() }
        .firstOrNull { candidate -> !sameImportedCoverReference(candidate, sidecarCover) }
    val resolvedCover = selectHydratedLocalCoverReference(
        sidecarCover = sidecarCover,
        existingCover = song.coverUrl,
        reboundCover = reboundCover,
        metadataFallbackCover = metadataFallbackCover
    )
    val resolvedOriginalCover = if (metadata.originalCoverUrl == "") "" else selectHydratedLocalCoverReference(
        sidecarCover = metadata.originalCoverUrl.normalizeImportedCoverReference(),
        existingCover = song.originalCoverUrl,
        reboundCover = null,
        metadataFallbackCover = firstMeaningfulMetadataValue(
            metadata.originalCoverUrl,
            metadata.coverUrl
        )?.takeUnless { sameImportedCoverReference(it, sidecarCover) }
    )
    val metadataCoverForIdentity = listOf(
        metadata.customCoverUrl,
        metadata.coverUrl,
        metadata.originalCoverUrl
    )
        .mapNotNull(::normalizeQuickImportedMetadata)
        .mapNotNull { it.normalizeImportedCoverReference() }
        .firstOrNull { candidate -> !sameImportedCoverReference(candidate, sidecarCover) }
    val hasIdentity = resolvedName != null || resolvedArtist != null || resolvedAlbum != null ||
        firstMeaningfulMetadataValue(
            metadata.channelId,
            metadata.audioId,
            metadata.stableKey
        ) != null
    if (!hasIdentity && metadata.durationMs <= 0L && resolvedCover == null && metadata.sourceModifiedAtMs == null &&
        metadata.originalLyric == null && metadata.originalTranslatedLyric == null &&
        metadata.originalRomanizedLyric == null && metadata.youtubeContentLabel == null
    ) return LocalMediaSupport.retainEmbeddedSongCovers(context, song)
    // 授予目录写权限不会更新旧侧载，已有的应用内自定义信息继续优先
    val preferAppOverrides = (song.customName != null || song.customArtist != null || song.customCoverUrl != null) &&
        song.localMediaUri()?.let(::isExternalStorageDocumentUri) == true
    return LocalMediaSupport.retainEmbeddedSongCovers(context, song.copy(
        sourceModifiedAtMs = metadata.sourceModifiedAtMs ?: song.sourceModifiedAtMs,
        id = metadata.songId ?: song.id,
        name = resolvedName ?: song.name,
        artist = resolvedArtist ?: song.artist,
        album = resolvedAlbum ?: normalizeLocalAlbumIdentity(
            album = song.album,
            usesFallbackAlbum = song.album == LocalSongSupport.LOCAL_ALBUM_IDENTITY,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(
                metadata.stableKey ?: song.sourceStableKey
            )
        ),
        durationMs = metadata.durationMs.takeIf { it > 0L } ?: song.durationMs,
        coverUrl = resolvedCover ?: metadataCoverForIdentity
            ?: song.coverUrl.normalizeImportedCoverReference(),
        originalCoverUrl = resolvedOriginalCover
            ?: metadataCoverForIdentity
            ?: song.originalCoverUrl.normalizeImportedCoverReference()
            ?: resolvedCover,
        customName = firstMeaningfulMetadataValue(song.customName.takeIf { preferAppOverrides }, metadata.customName)
            ?: song.customName?.takeUnless(::isQuickMetadataPlaceholder),
        customArtist = firstMeaningfulMetadataValue(song.customArtist.takeIf { preferAppOverrides }, metadata.customArtist)
            ?: song.customArtist?.takeUnless(::isQuickMetadataPlaceholder),
        originalName = firstMeaningfulMetadataValue(metadata.originalName)
            ?: firstMeaningfulMetadataValue(song.originalName)
            ?: resolvedName,
        originalArtist = firstMeaningfulMetadataValue(metadata.originalArtist)
            ?: firstMeaningfulMetadataValue(song.originalArtist)
            ?: resolvedArtist,
        originalLyric = metadata.originalLyric ?: song.originalLyric,
        originalTranslatedLyric = metadata.originalTranslatedLyric ?: song.originalTranslatedLyric,
        originalRomanizedLyric = metadata.originalRomanizedLyric ?: song.originalRomanizedLyric,
        customCoverUrl = firstMeaningfulMetadataValue(song.customCoverUrl.takeIf { preferAppOverrides }, metadata.customCoverUrl)
            ?: song.customCoverUrl,
        channelId = metadata.channelId?.takeIf(String::isNotBlank) ?: song.channelId,
        audioId = metadata.audioId?.takeIf(String::isNotBlank) ?: song.audioId,
        subAudioId = metadata.subAudioId?.takeIf(String::isNotBlank) ?: song.subAudioId,
        youtubeContentLabel = metadata.youtubeContentLabel ?: song.youtubeContentLabel,
        playlistContextId = metadata.playlistContextId?.takeIf(String::isNotBlank)
            ?: song.playlistContextId,
        sourceStableKey = metadata.stableKey?.takeIf(String::isNotBlank)
            ?: song.sourceStableKey
    ))
}

internal fun resolveCachedManagedCoverReference(
    song: SongItem,
    metadata: LocalMetadataSidecar
): String? {
    val lookupSong = song.copy(
        id = metadata.songId ?: song.id,
        channelId = metadata.channelId ?: song.channelId,
        audioId = metadata.audioId ?: song.audioId,
        subAudioId = metadata.subAudioId ?: song.subAudioId,
        sourceStableKey = metadata.stableKey ?: song.sourceStableKey
    )
    val audio = runCatching {
        LocalMediaHostAccess.downloads.peekDownloadedAudio(lookupSong)
    }.getOrNull() ?: return null
    val reference = runCatching {
        LocalMediaHostAccess.downloads.peekCoverReference(audio)
    }.getOrNull()?.trim()?.takeIf(String::isNotBlank) ?: return null
    return LocalMediaHostAccess.downloads.toPlayableUri(reference) ?: reference
}
