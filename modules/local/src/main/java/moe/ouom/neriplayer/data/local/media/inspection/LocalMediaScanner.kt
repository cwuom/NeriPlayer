package moe.ouom.neriplayer.data.local.media.inspection

import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata
import moe.ouom.neriplayer.data.local.media.LocalMetadataSidecar
import moe.ouom.neriplayer.data.local.media.NearbyLyricFiles
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverCache
import moe.ouom.neriplayer.data.local.media.cover.LocalCoverResolver
import moe.ouom.neriplayer.data.local.media.cover.resolveCoverReferenceByPriorityImpl
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.isNeteaseManagedSourceStableKey
import moe.ouom.neriplayer.data.local.media.isSupportedLocalMediaUri
import moe.ouom.neriplayer.data.local.media.isReadableLocalFile
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.local.media.source.isMediaStoreAudioReference
import moe.ouom.neriplayer.data.local.media.lyrics.AndroidEmbeddedLyricsProbe
import moe.ouom.neriplayer.data.local.media.lyrics.EmbeddedLyricsProbe
import moe.ouom.neriplayer.data.local.media.lyrics.readNearbyLyricContent
import moe.ouom.neriplayer.data.local.media.lyrics.resolveEffectiveLocalLyricPath
import moe.ouom.neriplayer.data.local.media.lyrics.resolveLocalLyricContentByPriority
import moe.ouom.neriplayer.data.local.media.normalizeLocalAlbumIdentity
import moe.ouom.neriplayer.data.local.media.originalLocalLyricBaseline
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.sidecar.findNearbyLyricFilesImpl
import moe.ouom.neriplayer.data.local.media.sidecar.shouldProbeRetrieverTextMetadataImpl
import moe.ouom.neriplayer.data.local.media.tags.ContainerMetadata
import moe.ouom.neriplayer.data.local.media.tags.TagLibMetadata
import moe.ouom.neriplayer.data.local.media.tags.parseContainerMetadata
import moe.ouom.neriplayer.data.local.media.tags.takeMeaningfulLocalMetadata
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.File
import kotlin.math.max
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalMediaDetails

internal class LocalMediaScanner(
    private val sidecarLookup: ContentSidecarLookup,
    private val embeddedCoverCache: EmbeddedCoverCache,
    private val coverResolver: LocalCoverResolver,
    private val embeddedLyricsProbe: EmbeddedLyricsProbe = AndroidEmbeddedLyricsProbe
) {
    internal fun inspect(context: Context, song: SongItem): LocalMediaDetails? {
        for (uri in inspectionCandidates(context, song)) {
            runCatching { inspect(context, uri) }
                .onSuccess { return it }
                .onFailure {
                    NPLogger.w(LOCAL_MEDIA_TAG, "inspect candidate failed for $uri: ${it.message}")
                }
        }
        return null
    }

    /** 文件删除重建后原来的内容地址会失效，路径还能读时改读路径，否则标题会退回地址末段的编号 */
    private fun inspectionCandidates(context: Context, song: SongItem): List<Uri> {
        val candidates = song.localMediaUriCandidates(context)
        val hasReadableFile = candidates.any { uri -> directFilePath(uri)?.let { isReadableLocalFile(File(it)) } == true }
        if (!hasReadableFile && !isMediaStoreAudioReference(song.mediaUri)) return candidates
        return candidates.filter { uri ->
            if (directFilePath(uri) != null) hasReadableFile else canOpenContent(context, uri)
        }
    }

    private fun canOpenContent(context: Context, uri: Uri): Boolean =
        runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } }.getOrNull() == true

    internal fun inspectMetadataOnly(
        context: Context,
        song: SongItem,
        resolveCoverFallback: Boolean = true
    ): LocalMediaDetails? {
        for (uri in inspectionCandidates(context, song)) {
            runCatching {
                inspectMetadataOnly(
                    context = context,
                    uri = uri,
                    resolveCoverFallback = resolveCoverFallback
                )
            }
                .onSuccess { return it }
                .onFailure {
                    NPLogger.w(LOCAL_MEDIA_TAG, "inspect metadata-only candidate failed for $uri: ${it.message}")
                }
        }
        return null
    }

    internal fun inspectLyricsForScan(
        context: Context,
        uri: Uri
    ): LocalLyricsScanMetadata {
        val resolved = embeddedLyricsProbe.resolve(context, uri)
        val localMetadata = sidecarLookup.readLocalMetadataSidecar(
            context = context,
            sourceUri = uri,
            file = resolved.file,
            displayName = resolved.displayName
        )
        val nearbyFiles = findNearbyLyricFilesImpl(resolved.file)
        val nearbyReferences = sidecarLookup.findNearbyLyricReferences(
            context = context,
            uri = uri,
            file = resolved.file,
            displayName = resolved.displayName
        )
        fun read(reference: String?, fallback: File?, label: String): String? {
            return readNearbyLyricContent(
                context = context,
                reference = reference ?: fallback?.absolutePath,
                label = label
            )
        }
        val nearbyLyric = read(
            nearbyReferences.original,
            nearbyFiles.original,
            "quick scan lyric"
        )
        val nearbyTranslatedLyric = read(
            nearbyReferences.translated,
            nearbyFiles.translated,
            "quick scan translated lyric"
        )
        val nearbyRomanizedLyric = read(
            nearbyReferences.romanized,
            nearbyFiles.romanized,
            "quick scan romanized lyric"
        )
        val needsEmbeddedLyrics =
            (nearbyLyric == null && localMetadata?.hasLyricOverride != true) ||
                (nearbyTranslatedLyric == null &&
                    localMetadata?.hasTranslatedLyricOverride != true) ||
                (nearbyRomanizedLyric == null &&
                    localMetadata?.hasRomanizedLyricOverride != true)
        val embedded = if (needsEmbeddedLyrics) {
            runCatching {
                embeddedLyricsProbe.inspect(context, resolved)
            }.onFailure {
                NPLogger.w(
                    LOCAL_MEDIA_TAG,
                    "quick scan embedded lyrics inspection failed for $uri: ${it.message}"
                )
            }.getOrNull()
        } else {
            null
        }
        return LocalLyricsScanMetadata(
            lyric = nearbyLyric
                ?: embedded?.lyrics
                ?: localMetadata?.takeIf { it.hasLyricOverride }?.lyric,
            translatedLyric = nearbyTranslatedLyric
                ?: embedded?.translatedLyrics
                ?: localMetadata?.takeIf { it.hasTranslatedLyricOverride }?.translatedLyric,
            romanizedLyric = nearbyRomanizedLyric
                ?: embedded?.romanizedLyrics
                ?: localMetadata?.takeIf { it.hasRomanizedLyricOverride }?.romanizedLyric,
            hasOriginalSidecar = nearbyLyric != null,
            hasTranslatedSidecar = nearbyTranslatedLyric != null,
            hasRomanizedSidecar = nearbyRomanizedLyric != null,
            embeddedLyric = embedded?.lyrics,
            embeddedTranslatedLyric = embedded?.translatedLyrics,
            embeddedRomanizedLyric = embedded?.romanizedLyrics,
            embeddedSourceResolved = embedded != null,
            originalLyricBaseline = originalLocalLyricBaseline(
                nearbyLyric, nearbyLyric != null ||
                    nearbyReferences.original == null && nearbyFiles.original == null && nearbyReferences.lookupComplete,
                embedded?.lyrics, embedded != null
            ),
            translatedLyricBaseline = originalLocalLyricBaseline(
                nearbyTranslatedLyric, nearbyTranslatedLyric != null ||
                    nearbyReferences.translated == null && nearbyFiles.translated == null && nearbyReferences.lookupComplete,
                embedded?.translatedLyrics, embedded != null
            ),
            romanizedLyricBaseline = originalLocalLyricBaseline(
                nearbyRomanizedLyric, nearbyRomanizedLyric != null ||
                    nearbyReferences.romanized == null && nearbyFiles.romanized == null && nearbyReferences.lookupComplete,
                embedded?.romanizedLyrics, embedded != null
            )
        )
    }

    internal fun inspectMetadataOnly(
        context: Context,
        uri: Uri,
        resolveCoverFallback: Boolean = true
    ): LocalMediaDetails {
        val resolved = resolveInspectableLocalMedia(
            context = context,
            uri = uri,
            allowDescriptorFallback = true
        )
        val queried = resolved.queried
        val file = resolved.file
        val containerMetadata = file?.let(::parseContainerMetadata)
        val tagLibMetadata = inspectTagLibMetadata(
            context = context,
            uri = resolved.playableUri,
            file = file,
            includeEmbeddedAssets = false,
            includeEmbeddedLyrics = true,
            includeAudioProperties = false
        )
        val retrieverMetadata = if (
            shouldProbeRetrieverTextMetadataImpl(resolved.playableUri.toString(), file)
        ) {
            readRetrieverTextMetadata(context, resolved.playableUri)
        } else {
            RetrieverTextMetadata()
        }
        val localMetadata = sidecarLookup.readLocalMetadataSidecar(
            context = context,
            sourceUri = uri,
            file = file,
            displayName = resolved.displayName
        )
        val title = pickReadableLocalTitle(
            sourceUri = uri,
            fallbackTitle = resolved.fallbackTitle,
            tagLibMetadata?.title,
            retrieverMetadata.title,
            containerMetadata?.title,
            queried.title,
            localMetadata?.customName,
            localMetadata?.name
        ) ?: resolved.fallbackTitle
        val artist = tagLibMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: retrieverMetadata.artist.takeMeaningfulLocalMetadata()
            ?: retrieverMetadata.albumArtist.takeMeaningfulLocalMetadata()
            ?: containerMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: queried.artist.takeMeaningfulLocalMetadata()
            ?: localMetadata?.customArtist.takeMeaningfulLocalMetadata()
            ?: localMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: context.getString(CoreCommonR.string.music_unknown_artist)
        val rawAlbum = tagLibMetadata?.album.takeMeaningfulLocalMetadata()
            ?: retrieverMetadata.album.takeMeaningfulLocalMetadata()
            ?: containerMetadata?.album.takeMeaningfulLocalMetadata()
            ?: queried.album.takeMeaningfulLocalMetadata()
            ?: localMetadata?.album.takeMeaningfulLocalMetadata()
        val usesFallbackAlbum = rawAlbum == null
        val resolvedAlbum = normalizeLocalAlbumIdentity(
            album = rawAlbum,
            usesFallbackAlbum = usesFallbackAlbum,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(tagLibMetadata?.sourceStableKey)
        )
        val lyrics = readMetadataOnlyLyrics(context, uri, resolved, tagLibMetadata, localMetadata)
        val coverUri = if (resolveCoverFallback) {
            runCatching {
                coverResolver.resolveCoverUri(context, uri)
            }.onFailure {
                NPLogger.w(LOCAL_MEDIA_TAG, "resolve metadata-only cover failed for $uri: ${it.message}")
            }.getOrNull()
        } else {
            null
        }

        return buildMetadataOnlyDetails(
            context, uri, resolved, tagLibMetadata, retrieverMetadata, containerMetadata,
            localMetadata, ScanIdentity(title, artist, resolvedAlbum, usesFallbackAlbum), lyrics, coverUri
        )
    }

    internal fun inspect(context: Context, uri: Uri): LocalMediaDetails {
        val resolved = resolveInspectableLocalMedia(context, uri)
        val file = resolved.file
        val playableUri = resolved.playableUri
        val displayName = resolved.displayName
        val containerMetadata = file?.let(::parseContainerMetadata)
        val tagLibMetadata = inspectTagLibMetadata(
            context = context,
            uri = playableUri,
            file = file
        )
        val nearbyCoverReference = sidecarLookup.findNearbyCoverReference(
            context = context,
            uri = uri,
            file = file,
            displayName = displayName
        )
        val nearbyLyricFiles = findNearbyLyricFilesImpl(file)
        val nearbyLyricReferences = sidecarLookup.findNearbyLyricReferences(
            context = context,
            uri = uri,
            file = file,
            displayName = displayName
        )
        val nearbyLyricContent = readNearbyLyricContent(
            context = context,
            reference = nearbyLyricReferences.original
                ?: nearbyLyricFiles.original?.absolutePath,
            label = "lyric"
        )
        val nearbyTranslatedLyricContent = readNearbyLyricContent(
            context = context,
            reference = nearbyLyricReferences.translated
                ?: nearbyLyricFiles.translated?.absolutePath,
            label = "translated lyric"
        )
        val nearbyRomanizedLyricContent = readNearbyLyricContent(
            context = context,
            reference = nearbyLyricReferences.romanized
                ?: nearbyLyricFiles.romanized?.absolutePath,
            label = "romanized lyric"
        )
        val localMetadata = sidecarLookup.readLocalMetadataSidecar(
            context = context,
            sourceUri = uri,
            file = file,
            displayName = displayName
        )
        val hasEffectiveExternalLyric = nearbyLyricContent != null
        val effectiveLyricContent = resolveLocalLyricContentByPriority(
            sidecarContent = nearbyLyricContent,
            embeddedContent = tagLibMetadata?.lyrics,
            metadataFallback = localMetadata?.takeIf { it.hasLyricOverride }?.lyric
        )
        val effectiveTranslatedLyricContent = resolveLocalLyricContentByPriority(
            sidecarContent = nearbyTranslatedLyricContent,
            embeddedContent = tagLibMetadata?.translatedLyrics,
            metadataFallback = localMetadata
                ?.takeIf { it.hasTranslatedLyricOverride }
                ?.translatedLyric
        )
        val effectiveRomanizedLyricContent = resolveLocalLyricContentByPriority(
            sidecarContent = nearbyRomanizedLyricContent,
            embeddedContent = tagLibMetadata?.romanizedLyrics,
            metadataFallback = localMetadata
                ?.takeIf { it.hasRomanizedLyricOverride }
                ?.romanizedLyric
        )

        val inputs = FullScanInputs(
            resolved, containerMetadata, tagLibMetadata, localMetadata, nearbyCoverReference,
            nearbyLyricFiles, nearbyLyricReferences, hasEffectiveExternalLyric, effectiveLyricContent,
            effectiveTranslatedLyricContent, effectiveRomanizedLyricContent
        )
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, playableUri)
            readWithRetriever(context, uri, retriever, inputs)
        } catch (error: Exception) {
            NPLogger.w(LOCAL_MEDIA_TAG, "inspect metadata fallback for $uri: ${error.message}")
            buildFallbackDetails(context, uri, inputs)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private data class ScanIdentity(
        val title: String,
        val artist: String,
        val album: String,
        val usesFallbackAlbum: Boolean
    )

    private data class MetadataOnlyLyrics(
        val nearby: String?,
        val original: String?,
        val translated: String?,
        val romanized: String?,
        val reference: String?
    )

    private fun readMetadataOnlyLyrics(
        context: Context,
        uri: Uri,
        resolved: ResolvedInspectableLocalMedia,
        tagLibMetadata: TagLibMetadata?,
        localMetadata: LocalMetadataSidecar?
    ): MetadataOnlyLyrics {
        val file = resolved.file
        val nearbyLyricFiles = findNearbyLyricFilesImpl(file)
        val nearbyLyricReferences = sidecarLookup.findNearbyLyricReferences(
            context = context,
            uri = uri,
            file = file,
            displayName = resolved.displayName
        )
        fun readLyric(reference: String?, fallback: File?, label: String): String? {
            return readNearbyLyricContent(
                context = context,
                reference = reference ?: fallback?.absolutePath,
                label = label
            )
        }
        val nearbyLyric = readLyric(
            reference = nearbyLyricReferences.original,
            fallback = nearbyLyricFiles.original,
            label = "metadata-only lyric"
        )
        val nearbyTranslatedLyric = readLyric(
            reference = nearbyLyricReferences.translated,
            fallback = nearbyLyricFiles.translated,
            label = "metadata-only translated lyric"
        )
        val nearbyRomanizedLyric = readLyric(
            reference = nearbyLyricReferences.romanized,
            fallback = nearbyLyricFiles.romanized,
            label = "metadata-only romanized lyric"
        )
        val effectiveLyric = resolveLocalLyricContentByPriority(
            sidecarContent = nearbyLyric,
            embeddedContent = tagLibMetadata?.lyrics,
            metadataFallback = localMetadata?.takeIf { it.hasLyricOverride }?.lyric
        )
        val effectiveTranslatedLyric = resolveLocalLyricContentByPriority(
            sidecarContent = nearbyTranslatedLyric,
            embeddedContent = tagLibMetadata?.translatedLyrics,
            metadataFallback = localMetadata
                ?.takeIf { it.hasTranslatedLyricOverride }
                ?.translatedLyric
        )
        val effectiveRomanizedLyric = resolveLocalLyricContentByPriority(
            sidecarContent = nearbyRomanizedLyric,
            embeddedContent = tagLibMetadata?.romanizedLyrics,
            metadataFallback = localMetadata
                ?.takeIf { it.hasRomanizedLyricOverride }
                ?.romanizedLyric
        )
        val lyricReference = nearbyLyricReferences.original
            ?: nearbyLyricFiles.original?.absolutePath
            ?: localMetadata?.reference?.takeIf { localMetadata.hasLyricOverride }
        return MetadataOnlyLyrics(
            nearbyLyric, effectiveLyric, effectiveTranslatedLyric, effectiveRomanizedLyric, lyricReference
        )
    }

    private fun buildMetadataOnlyDetails(
        context: Context,
        uri: Uri,
        resolved: ResolvedInspectableLocalMedia,
        tagLibMetadata: TagLibMetadata?,
        retrieverMetadata: RetrieverTextMetadata,
        containerMetadata: ContainerMetadata?,
        localMetadata: LocalMetadataSidecar?,
        identity: ScanIdentity,
        lyrics: MetadataOnlyLyrics,
        coverUri: String?
    ): LocalMediaDetails {
        val queried = resolved.queried
        val file = resolved.file
        val (title, artist, resolvedAlbum, usesFallbackAlbum) = identity
        return LocalMediaDetails(
            sourceUri = uri,
            displayName = resolved.displayName,
            title = title,
            artist = artist,
            album = resolvedAlbum,
            usesFallbackAlbum = usesFallbackAlbum,
            albumArtist = tagLibMetadata?.albumArtist
                ?: retrieverMetadata.albumArtist
                ?: containerMetadata?.albumArtist,
            composer = tagLibMetadata?.composer
                ?: retrieverMetadata.composer
                ?: containerMetadata?.composer,
            genre = tagLibMetadata?.genre
                ?: retrieverMetadata.genre
                ?: containerMetadata?.genre,
            year = tagLibMetadata?.year ?: retrieverMetadata.year ?: containerMetadata?.year,
            trackNumber = tagLibMetadata?.trackNumber
                ?: retrieverMetadata.trackNumber
                ?: containerMetadata?.trackNumber,
            discNumber = tagLibMetadata?.discNumber
                ?: retrieverMetadata.discNumber
                ?: containerMetadata?.discNumber,
            durationMs = tagLibMetadata?.durationMs
                ?: retrieverMetadata.durationMs
                ?: queried.durationMs
                ?: 0L,
            fileExtension = resolved.fileExtension,
            mimeType = queried.mimeType ?: retrieverMetadata.mimeType,
            audioMimeType = null,
            bitrateKbps = tagLibMetadata?.bitrateKbps ?: retrieverMetadata.bitrateKbps,
            sampleRateHz = tagLibMetadata?.sampleRateHz ?: retrieverMetadata.sampleRateHz,
            channelCount = tagLibMetadata?.channelCount,
            bitsPerSample = null,
            sizeBytes = queried.sizeBytes ?: file?.length(),
            lastModifiedMs = queried.lastModifiedMs ?: file?.lastModified(),
            filePath = file?.absolutePath ?: queried.filePath,
            coverUri = coverUri,
            coverSource = null,
            lyricContent = lyrics.original,
            lyricPath = resolveEffectiveLocalLyricPath(
                reference = lyrics.reference,
                content = lyrics.original
            ),
            lyricSource = when {
                lyrics.nearby != null -> context.getString(CoreCommonR.string.local_song_lyric_external)
                !lyrics.original.isNullOrBlank() -> context.getString(CoreCommonR.string.local_song_lyric_embedded)
                else -> null
            },
            originalTitle = title,
            originalArtist = tagLibMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: retrieverMetadata.artist.takeMeaningfulLocalMetadata()
                ?: containerMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: queried.artist.takeMeaningfulLocalMetadata()
                ?: localMetadata?.customArtist.takeMeaningfulLocalMetadata()
                ?: localMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: artist,
            embeddedCover = false,
            sourceStableKey = tagLibMetadata?.sourceStableKey,
            translatedLyricContent = lyrics.translated,
            romanizedLyricContent = lyrics.romanized
        )
    }

    private data class FullScanInputs(
        val resolved: ResolvedInspectableLocalMedia,
        val containerMetadata: ContainerMetadata?,
        val tagLibMetadata: TagLibMetadata?,
        val localMetadata: LocalMetadataSidecar?,
        val nearbyCoverReference: String?,
        val nearbyLyricFiles: NearbyLyricFiles,
        val nearbyLyricReferences: NearbyLyricReferences,
        val hasEffectiveExternalLyric: Boolean,
        val effectiveLyricContent: String?,
        val effectiveTranslatedLyricContent: String?,
        val effectiveRomanizedLyricContent: String?
    )

    private data class RetrieverDetails(
        val title: String,
        val artist: String,
        val resolvedAlbum: String,
        val usesFallbackAlbum: Boolean,
        val albumArtist: String?,
        val composer: String?,
        val genre: String?,
        val durationMs: Long,
        val mimeType: String?,
        val bitrateKbps: Int?,
        val sampleRateHz: Int?,
        val bitsPerSample: Int?,
        val year: Int?,
        val trackNumber: Int?,
        val discNumber: Int?,
        val audioTrackTechInfo: AudioTrackTechInfo?
    )

    private fun readWithRetriever(
        context: Context,
        uri: Uri,
        retriever: MediaMetadataRetriever,
        inputs: FullScanInputs
    ): LocalMediaDetails {
        val (resolved, containerMetadata, tagLibMetadata, localMetadata) = inputs
        val queried = resolved.queried
        val playableUri = resolved.playableUri
        val fallbackTitle = resolved.fallbackTitle
        val audioTrackTechInfo = inspectAudioTrackInfo(context, playableUri)
        val retrieverTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val rawTitle = pickReadableLocalTitle(
            sourceUri = uri,
            fallbackTitle = fallbackTitle,
            tagLibMetadata?.title,
            retrieverTitle,
            containerMetadata?.title,
            queried.title,
            localMetadata?.customName,
            localMetadata?.name
        )
        val title = rawTitle ?: fallbackTitle
        val artist = tagLibMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                .takeMeaningfulLocalMetadata()
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                .takeMeaningfulLocalMetadata()
            ?: containerMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: queried.artist.takeMeaningfulLocalMetadata()
            ?: localMetadata?.customArtist.takeMeaningfulLocalMetadata()
            ?: localMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: context.getString(CoreCommonR.string.music_unknown_artist)
        val rawAlbum = tagLibMetadata?.album.takeMeaningfulLocalMetadata()
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                .takeMeaningfulLocalMetadata()
            ?: containerMetadata?.album.takeMeaningfulLocalMetadata()
            ?: queried.album.takeMeaningfulLocalMetadata()
            ?: localMetadata?.album.takeMeaningfulLocalMetadata()
        val usesFallbackAlbum = rawAlbum == null
        val resolvedAlbum = normalizeLocalAlbumIdentity(
            album = rawAlbum,
            usesFallbackAlbum = usesFallbackAlbum,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(tagLibMetadata?.sourceStableKey)
        )
        val albumArtist = tagLibMetadata?.albumArtist
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            ?.takeIf { it.isNotBlank() }
            ?: containerMetadata?.albumArtist?.takeIf { it.isNotBlank() }
        val composer = tagLibMetadata?.composer
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)
            ?.takeIf { it.isNotBlank() }
            ?: containerMetadata?.composer?.takeIf { it.isNotBlank() }
        val genre = tagLibMetadata?.genre
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
            ?.takeIf { it.isNotBlank() }
            ?: containerMetadata?.genre?.takeIf { it.isNotBlank() }
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()
            ?: tagLibMetadata?.durationMs
            ?: queried.durationMs
            ?: 0L
        val mimeType = queried.mimeType
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                ?.takeIf { it.isNotBlank() }
        val bitrateKbps = audioTrackTechInfo?.bitrateKbps
            ?: tagLibMetadata?.bitrateKbps
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toIntOrNull()
                ?.let { max(0, (it + 500) / 1000) }
        val sampleRateHz = audioTrackTechInfo?.sampleRateHz
            ?: tagLibMetadata?.sampleRateHz
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull()
            } else {
                null
            }
        val bitsPerSample = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)
                ?.toIntOrNull()
        } else {
            null
        }
        val year = tagLibMetadata?.year
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
            ?.toIntOrNull()
            ?: containerMetadata?.year
        val trackNumber = tagLibMetadata?.trackNumber ?: parseIndexedMetadata(
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
        ) ?: containerMetadata?.trackNumber
        val discNumber = tagLibMetadata?.discNumber ?: (
            parseIndexedMetadata(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
            )
        ) ?: containerMetadata?.discNumber

        val metadata = RetrieverDetails(
            title, artist, resolvedAlbum, usesFallbackAlbum, albumArtist, composer, genre, durationMs,
            mimeType, bitrateKbps, sampleRateHz, bitsPerSample, year, trackNumber, discNumber, audioTrackTechInfo
        )
        return buildFullMediaDetails(context, uri, retriever, inputs, metadata)
    }

    private fun buildFullMediaDetails(
        context: Context,
        uri: Uri,
        retriever: MediaMetadataRetriever,
        inputs: FullScanInputs,
        metadata: RetrieverDetails
    ): LocalMediaDetails {
        val resolved = inputs.resolved
        val queried = resolved.queried
        val file = resolved.file
        val resolvedPath = resolved.resolvedPath
        val tagLibMetadata = inputs.tagLibMetadata
        val localMetadata = inputs.localMetadata
        val nearbyCoverReference = inputs.nearbyCoverReference
        val embeddedPicture = retriever.embeddedPicture
        val embeddedCoverUri = embeddedPicture
            ?.takeIf(ByteArray::isNotEmpty)
            ?.let { picture ->
                embeddedCoverCache.saveEmbeddedCover(context, resolvedPath ?: uri.toString(), picture)
            }
        val tagLibCoverUri = if (embeddedCoverUri == null) {
            tagLibMetadata?.coverBytes
                ?.takeIf { it.isNotEmpty() }
                ?.let { embeddedCoverCache.saveEmbeddedCover(context, "${resolvedPath ?: uri}#taglib", it) }
        } else {
            null
        }
        val effectiveNearbyCover = nearbyCoverReference

        return LocalMediaDetails(
            sourceUri = uri,
            displayName = resolved.displayName,
            title = metadata.title,
            artist = metadata.artist,
            album = metadata.resolvedAlbum,
            usesFallbackAlbum = metadata.usesFallbackAlbum,
            albumArtist = metadata.albumArtist,
            composer = metadata.composer,
            genre = metadata.genre,
            year = metadata.year,
            trackNumber = metadata.trackNumber,
            discNumber = metadata.discNumber,
            durationMs = metadata.durationMs,
            fileExtension = resolved.fileExtension,
            mimeType = metadata.mimeType,
            audioMimeType = metadata.audioTrackTechInfo?.audioMimeType,
            bitrateKbps = metadata.bitrateKbps,
            sampleRateHz = metadata.sampleRateHz,
            channelCount = metadata.audioTrackTechInfo?.channelCount,
            bitsPerSample = metadata.bitsPerSample,
            sizeBytes = queried.sizeBytes ?: file?.length() ?: resolveSizeFromAssetDescriptor(context, uri),
            lastModifiedMs = queried.lastModifiedMs ?: file?.lastModified(),
            filePath = file?.absolutePath ?: queried.filePath,
            coverUri = resolveCoverReferenceByPriorityImpl(
                sidecarReference = effectiveNearbyCover,
                embeddedReference = embeddedCoverUri ?: tagLibCoverUri
            ),
            coverSource = when {
                effectiveNearbyCover != null -> context.getString(CoreCommonR.string.local_song_cover_external)
                embeddedCoverUri != null || tagLibCoverUri != null -> {
                    context.getString(CoreCommonR.string.local_song_cover_embedded)
                }
                else -> null
            },
            lyricContent = inputs.effectiveLyricContent,
            lyricPath = resolveEffectiveLocalLyricPath(
                reference = inputs.nearbyLyricReferences.original
                    ?: inputs.nearbyLyricFiles.original?.absolutePath
                    ?: localMetadata?.reference?.takeIf { localMetadata.hasLyricOverride },
                content = inputs.effectiveLyricContent
            ),
            lyricSource = when {
                inputs.hasEffectiveExternalLyric -> context.getString(CoreCommonR.string.local_song_lyric_external)
                !inputs.effectiveLyricContent.isNullOrBlank() -> context.getString(CoreCommonR.string.local_song_lyric_embedded)
                else -> null
            },
            translatedLyricContent = inputs.effectiveTranslatedLyricContent,
            romanizedLyricContent = inputs.effectiveRomanizedLyricContent,
            originalTitle = metadata.title,
            originalArtist = tagLibMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: inputs.containerMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: queried.artist.takeMeaningfulLocalMetadata()
                ?: localMetadata?.customArtist.takeMeaningfulLocalMetadata()
                ?: localMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: metadata.artist,
            embeddedCover = embeddedCoverUri != null || tagLibCoverUri != null,
            sourceStableKey = tagLibMetadata?.sourceStableKey
        )
    }

    private fun buildFallbackDetails(
        context: Context,
        uri: Uri,
        inputs: FullScanInputs
    ): LocalMediaDetails {
        val resolved = inputs.resolved
        val queried = resolved.queried
        val file = resolved.file
        val resolvedPath = resolved.resolvedPath
        val tagLibMetadata = inputs.tagLibMetadata
        val localMetadata = inputs.localMetadata
        val nearbyCoverReference = inputs.nearbyCoverReference
        val containerMetadata = inputs.containerMetadata
        val fallbackTitle = resolved.fallbackTitle
        val rawTitle = pickReadableLocalTitle(
            sourceUri = uri,
            fallbackTitle = fallbackTitle,
            tagLibMetadata?.title,
            containerMetadata?.title,
            queried.title,
            localMetadata?.customName,
            localMetadata?.name
        )
        val title = rawTitle ?: fallbackTitle
        val artist = tagLibMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: containerMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: queried.artist.takeMeaningfulLocalMetadata()
            ?: localMetadata?.customArtist.takeMeaningfulLocalMetadata()
            ?: localMetadata?.artist.takeMeaningfulLocalMetadata()
            ?: context.getString(CoreCommonR.string.music_unknown_artist)
        val rawAlbum = tagLibMetadata?.album.takeMeaningfulLocalMetadata()
            ?: containerMetadata?.album.takeMeaningfulLocalMetadata()
            ?: queried.album.takeMeaningfulLocalMetadata()
            ?: localMetadata?.album.takeMeaningfulLocalMetadata()
        val usesFallbackAlbum = rawAlbum == null
        val resolvedAlbum = normalizeLocalAlbumIdentity(
            album = rawAlbum,
            usesFallbackAlbum = usesFallbackAlbum,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(tagLibMetadata?.sourceStableKey)
        )
        val tagLibCoverUri = tagLibMetadata?.coverBytes
            ?.takeIf { it.isNotEmpty() }
            ?.let { embeddedCoverCache.saveEmbeddedCover(context, "${resolvedPath ?: uri}#taglib", it) }

        return LocalMediaDetails(
            sourceUri = uri,
            displayName = resolved.displayName,
            title = title,
            artist = artist,
            album = resolvedAlbum,
            usesFallbackAlbum = usesFallbackAlbum,
            albumArtist = tagLibMetadata?.albumArtist ?: containerMetadata?.albumArtist,
            composer = tagLibMetadata?.composer ?: containerMetadata?.composer,
            genre = tagLibMetadata?.genre ?: containerMetadata?.genre,
            year = tagLibMetadata?.year ?: containerMetadata?.year,
            trackNumber = tagLibMetadata?.trackNumber ?: containerMetadata?.trackNumber,
            discNumber = tagLibMetadata?.discNumber ?: containerMetadata?.discNumber,
            durationMs = tagLibMetadata?.durationMs ?: queried.durationMs ?: 0L,
            fileExtension = resolved.fileExtension,
            mimeType = queried.mimeType,
            audioMimeType = null,
            bitrateKbps = tagLibMetadata?.bitrateKbps,
            sampleRateHz = tagLibMetadata?.sampleRateHz,
            channelCount = tagLibMetadata?.channelCount,
            bitsPerSample = null,
            sizeBytes = queried.sizeBytes ?: file?.length() ?: resolveSizeFromAssetDescriptor(context, uri),
            lastModifiedMs = queried.lastModifiedMs ?: file?.lastModified(),
            filePath = file?.absolutePath ?: queried.filePath,
            coverUri = resolveCoverReferenceByPriorityImpl(
                sidecarReference = nearbyCoverReference,
                embeddedReference = tagLibCoverUri
            ),
            coverSource = when {
                nearbyCoverReference != null -> {
                    context.getString(CoreCommonR.string.local_song_cover_external)
                }
                tagLibCoverUri != null -> context.getString(CoreCommonR.string.local_song_cover_embedded)
                else -> null
            },
            lyricContent = inputs.effectiveLyricContent,
            lyricPath = resolveEffectiveLocalLyricPath(
                reference = inputs.nearbyLyricReferences.original
                    ?: inputs.nearbyLyricFiles.original?.absolutePath
                    ?: localMetadata?.reference?.takeIf { localMetadata.hasLyricOverride },
                content = inputs.effectiveLyricContent
            ),
            lyricSource = when {
                inputs.hasEffectiveExternalLyric -> context.getString(CoreCommonR.string.local_song_lyric_external)
                !inputs.effectiveLyricContent.isNullOrBlank() -> context.getString(CoreCommonR.string.local_song_lyric_embedded)
                else -> null
            },
            translatedLyricContent = inputs.effectiveTranslatedLyricContent,
            romanizedLyricContent = inputs.effectiveRomanizedLyricContent,
            originalTitle = title,
            originalArtist = tagLibMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: containerMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: queried.artist.takeMeaningfulLocalMetadata()
                ?: localMetadata?.customArtist.takeMeaningfulLocalMetadata()
                ?: localMetadata?.artist.takeMeaningfulLocalMetadata()
                ?: artist,
            embeddedCover = tagLibCoverUri != null,
            sourceStableKey = tagLibMetadata?.sourceStableKey
        )
    }
}
