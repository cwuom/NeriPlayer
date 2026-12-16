package moe.ouom.neriplayer.data.local.media.lyrics

import moe.ouom.neriplayer.data.local.media.DirectLocalLyricsInspection
import moe.ouom.neriplayer.data.local.media.LEGACY_DOWNLOAD_ROOT
import moe.ouom.neriplayer.data.local.media.LOCAL_LYRICS_CACHE_TTL_MS
import moe.ouom.neriplayer.data.local.media.LOCAL_LYRICS_LOOKUP_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.LOCAL_LYRICS_PERF_LOG_LIMIT
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_SUFFIX
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.LocalLyricsScanMetadata
import moe.ouom.neriplayer.data.local.media.NearbyLyricFiles
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.document.LocalAssetCacheInvalidation
import moe.ouom.neriplayer.data.local.media.document.removeCacheKeys
import moe.ouom.neriplayer.data.local.media.embeddedLyricsReadOptions
import moe.ouom.neriplayer.data.local.media.inspection.ResolvedInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.inspection.inspectTagLibMetadata
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.isLocalLyricsSourceResolved
import moe.ouom.neriplayer.data.local.media.isMediaStoreSidecarReference
import moe.ouom.neriplayer.data.local.media.isReadableLocalFile
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.local.media.originalLocalLyricBaseline
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.sidecar.findNearbyLyricFilesImpl
import moe.ouom.neriplayer.data.local.media.sidecar.lyricExtensions
import moe.ouom.neriplayer.data.local.media.sidecar.lyricSidecarNames
import moe.ouom.neriplayer.data.local.media.sidecar.parseLocalMetadataSidecarImpl
import moe.ouom.neriplayer.data.local.media.tags.TagLibMetadata
import moe.ouom.neriplayer.data.local.media.tags.readTextContentImpl
import moe.ouom.neriplayer.data.local.media.tags.readTextFileImpl
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import java.io.File
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.io.isFileInsideDirectory
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.media.metadata.inspectLyricsFromKnownReferences
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem

internal fun resolveEffectiveLocalLyricContent(
    sidecarContent: String?,
    embeddedContent: String?
): String? {
    return sidecarContent ?: embeddedContent?.takeIf(String::isNotBlank)
}

internal fun resolveEffectiveLocalLyricPath(
    reference: String?,
    content: String?
): String? {
    return reference?.takeIf { content != null }
}

internal fun resolveLocalLyricContentByPriority(
    sidecarContent: String?,
    embeddedContent: String?,
    metadataFallback: String?
): String? {
    return sidecarContent ?: embeddedContent?.takeIf(String::isNotBlank)
        ?: metadataFallback
}

internal fun shouldRebuildLyricSidecarsImpl(
    expectedOriginal: Boolean,
    expectedTranslated: Boolean,
    expectedRomanized: Boolean,
    hasOriginalSidecar: Boolean,
    hasTranslatedSidecar: Boolean,
    hasRomanizedSidecar: Boolean
): Boolean {
    return (expectedOriginal && !hasOriginalSidecar) ||
        (expectedTranslated && !hasTranslatedSidecar) ||
        (expectedRomanized && !hasRomanizedSidecar)
}

internal fun resolveLocalLyricsTargetDirectoryImpl(
    file: File,
    nearby: NearbyLyricFiles,
    legacyRoot: File = File(LEGACY_DOWNLOAD_ROOT),
    isLegacyDownload: Boolean = runCatching {
        isFileInsideDirectory(file, legacyRoot)
    }.getOrDefault(false)
): File {
    val parent = file.parentFile ?: return file
    if (isLegacyDownload) {
        return File(legacyRoot, "Lyrics")
    }
    val lyricsDirectory = File(parent, "Lyrics")
    if (lyricsDirectory.isDirectory) {
        return lyricsDirectory
    }
    return nearby.original?.parentFile
        ?: nearby.translated?.parentFile
        ?: nearby.romanized?.parentFile
        ?: parent
}

internal interface EmbeddedLyricsProbe {
    fun resolve(context: Context, uri: Uri): ResolvedInspectableLocalMedia
    fun inspect(context: Context, media: ResolvedInspectableLocalMedia): TagLibMetadata?
}

internal object AndroidEmbeddedLyricsProbe : EmbeddedLyricsProbe {
    override fun resolve(context: Context, uri: Uri): ResolvedInspectableLocalMedia =
        resolveInspectableLocalMedia(context, uri, allowDescriptorFallback = true)

    override fun inspect(context: Context, media: ResolvedInspectableLocalMedia): TagLibMetadata? {
        val options = embeddedLyricsReadOptions
        return inspectTagLibMetadata(
            context = context,
            uri = media.playableUri,
            file = media.file,
            includeEmbeddedAssets = options.includeEmbeddedAssets,
            includeEmbeddedLyrics = options.includeEmbeddedLyrics,
            includeAudioProperties = options.includeAudioProperties
        )
    }
}

internal fun inspectEmbeddedLyricsImpl(context: Context, song: SongItem): LocalLyricsScanMetadata? =
    inspectEmbeddedLyricsImpl(context, song, AndroidEmbeddedLyricsProbe)

internal fun inspectEmbeddedLyricsImpl(
    context: Context,
    song: SongItem,
    probe: EmbeddedLyricsProbe
): LocalLyricsScanMetadata? {
    song.localMediaUriCandidates().forEach { sourceUri ->
        val resolved = try {
            probe.resolve(context, sourceUri)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback(LOCAL_MEDIA_TAG, "embedded lyrics source cannot be opened: $sourceUri", error)
            null
        } ?: return@forEach
        val metadata = try {
            probe.inspect(context, resolved)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback(LOCAL_MEDIA_TAG, "embedded lyrics cannot be parsed: $sourceUri", error)
            null
        } ?: return@forEach
        return LocalLyricsScanMetadata(
            lyric = metadata.lyrics,
            translatedLyric = metadata.translatedLyrics,
            romanizedLyric = metadata.romanizedLyrics,
            embeddedLyric = metadata.lyrics,
            embeddedTranslatedLyric = metadata.translatedLyrics,
            embeddedRomanizedLyric = metadata.romanizedLyrics,
            embeddedSourceResolved = true
        )
    }
    return null
}

internal fun inspectLyricsFromDirectFile(
    file: File
): DirectLocalLyricsInspection {
    val metadataFile = File(
        file.parentFile ?: return DirectLocalLyricsInspection(
            original = null,
            translated = null,
            romanized = null,
            metadataOriginal = null,
            metadataTranslated = null,
            metadataRomanized = null,
            hasOriginalSidecar = false,
            hasTranslatedSidecar = false,
            hasRomanizedSidecar = false
        ),
        file.name + LOCAL_METADATA_SUFFIX
    )
    val localMetadata = if (metadataFile.isFile) {
        readTextFileImpl(metadataFile)?.let {
            parseLocalMetadataSidecarImpl(metadataFile.absolutePath, it)
        }
    } else {
        null
    }
    val nearbyFiles = findNearbyLyricFilesImpl(file)
    fun read(reference: File?): String? {
        return reference?.let(::readTextFileImpl)
    }
    val nearbyLyric = read(nearbyFiles.original)
    val nearbyTranslatedLyric = read(nearbyFiles.translated)
    val nearbyRomanizedLyric = read(nearbyFiles.romanized)
    return DirectLocalLyricsInspection(
        original = nearbyLyric,
        translated = nearbyTranslatedLyric,
        romanized = nearbyRomanizedLyric,
        metadataOriginal = localMetadata?.takeIf { it.hasLyricOverride }?.lyric,
        metadataTranslated = localMetadata
            ?.takeIf { it.hasTranslatedLyricOverride }
            ?.translatedLyric,
        metadataRomanized = localMetadata
            ?.takeIf { it.hasRomanizedLyricOverride }
            ?.romanizedLyric,
        hasOriginalSidecar = nearbyFiles.original != null && nearbyLyric != null,
        hasTranslatedSidecar = nearbyFiles.translated != null && nearbyTranslatedLyric != null,
        hasRomanizedSidecar = nearbyFiles.romanized != null && nearbyRomanizedLyric != null,
        originalSidecarResolved = nearbyLyric != null || nearbyFiles.original == null && nearbyFiles.lookupComplete,
        translatedSidecarResolved = nearbyTranslatedLyric != null || nearbyFiles.translated == null && nearbyFiles.lookupComplete,
        romanizedSidecarResolved = nearbyRomanizedLyric != null || nearbyFiles.romanized == null && nearbyFiles.lookupComplete
    )
}

internal fun mergeLyricsInspections(
    primary: DirectLocalLyricsInspection?,
    fallback: DirectLocalLyricsInspection?
): DirectLocalLyricsInspection? {
    if (primary == null) return fallback
    if (fallback == null) return primary
    return DirectLocalLyricsInspection(
        original = if (primary.hasOriginalSidecar) primary.original else fallback.original,
        translated = if (primary.hasTranslatedSidecar) {
            primary.translated
        } else {
            fallback.translated
        },
        romanized = if (primary.hasRomanizedSidecar) {
            primary.romanized
        } else {
            fallback.romanized
        },
        metadataOriginal = primary.metadataOriginal ?: fallback.metadataOriginal,
        metadataTranslated = primary.metadataTranslated ?: fallback.metadataTranslated,
        metadataRomanized = primary.metadataRomanized ?: fallback.metadataRomanized,
        hasOriginalSidecar = primary.hasOriginalSidecar || fallback.hasOriginalSidecar,
        hasTranslatedSidecar = primary.hasTranslatedSidecar || fallback.hasTranslatedSidecar,
        hasRomanizedSidecar = primary.hasRomanizedSidecar || fallback.hasRomanizedSidecar,
        originalSidecarResolved = if (primary.hasOriginalSidecar) primary.originalSidecarResolved
            else primary.originalSidecarResolved && fallback.originalSidecarResolved,
        translatedSidecarResolved = if (primary.hasTranslatedSidecar) primary.translatedSidecarResolved
            else primary.translatedSidecarResolved && fallback.translatedSidecarResolved,
        romanizedSidecarResolved = if (primary.hasRomanizedSidecar) primary.romanizedSidecarResolved
            else primary.romanizedSidecarResolved && fallback.romanizedSidecarResolved
    )
}

internal fun buildLocalLyricsCacheKey(
    song: SongItem,
    source: Uri?,
    includeEmbeddedFallback: Boolean,
    includeStoredFallback: Boolean
): String {
    val localFile = song.localFilePath?.let(::File)
    val localFileState = localFile?.let {
        "${it.length()}:${it.lastModified()}:${it.parentFile?.lastModified()}"
    }.orEmpty()
    return listOf(
        song.sourceStableKey,
        song.localFilePath,
        song.localFileName,
        source?.toString(),
        includeEmbeddedFallback,
        includeStoredFallback,
        localLyricsModelState(song),
        localFileState,
        localLyricsCacheState(localFile)
    ).joinToString("|")
}

internal fun localLyricsModelState(song: SongItem): String {
    return listOf(
        song.matchedLyric,
        song.matchedTranslatedLyric,
        song.matchedRomanizedLyric,
        song.originalLyric,
        song.originalTranslatedLyric,
        song.originalRomanizedLyric
    ).joinToString("|") { value ->
        value?.let { "${it.length}:${it.hashCode()}" }.orEmpty()
    }
}

internal fun localLyricsCacheState(localFile: File?): String {
    val actualFile = localFile ?: return ""
    val parent = actualFile.parentFile ?: return ""
    val legacyRoot = File(LEGACY_DOWNLOAD_ROOT)
    val isLegacyDownload = runCatching {
        isFileInsideDirectory(actualFile, legacyRoot)
    }.getOrDefault(false)
    val searchDirectories = buildList {
        if (isLegacyDownload) add(File(legacyRoot, "Lyrics"))
        add(File(parent, "Lyrics"))
        add(parent)
    }.distinctBy(File::getAbsolutePath)
    val files = buildList {
        add(File(parent, actualFile.name + LOCAL_METADATA_SUFFIX))
        LyricKind.entries.forEach { kind ->
            searchDirectories.forEach { directory ->
                addAll(
                    lyricSidecarNames(
                        baseName = actualFile.nameWithoutExtension,
                        kind = kind,
                        extensions = lyricExtensions
                    ).map { name -> File(directory, name) }
                )
            }
        }
    }
    return files.joinToString(",") { file ->
        "${file.absolutePath}:${file.length()}:${file.lastModified()}"
    }
}

internal fun readNearbyLyricContent(
    context: Context,
    reference: String?,
    label: String
): String? {
    return reference?.let {
        readTextContentImpl(context, it)
            ?: run {
                NPLogger.w(LOCAL_MEDIA_TAG, "read $label failed for $it")
                null
            }
    }
}

internal class LyricsLookupCache {
    private val localLyricsLookupCache = object : LinkedHashMap<String, LocalLyricsCacheEntry>(
        LOCAL_LYRICS_LOOKUP_CACHE_LIMIT,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, LocalLyricsCacheEntry>
        ): Boolean {
            return size > LOCAL_LYRICS_LOOKUP_CACHE_LIMIT
        }
    }

    fun getFresh(cacheKey: String, onHit: (LocalLyricsScanMetadata) -> Unit): LocalLyricsScanMetadata? =
        synchronized(localLyricsLookupCache) {
            val cached = localLyricsLookupCache[cacheKey] ?: return@synchronized null
            if (System.currentTimeMillis() - cached.cachedAtMs <= LOCAL_LYRICS_CACHE_TTL_MS) {
                onHit(cached.value)
                return@synchronized cached.value
            }
            localLyricsLookupCache.remove(cacheKey)
            null
        }

    fun put(cacheKey: String, result: LocalLyricsScanMetadata) {
        synchronized(localLyricsLookupCache) {
            localLyricsLookupCache[cacheKey] = LocalLyricsCacheEntry(
                value = result,
                cachedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun removeKeys(predicate: (String) -> Boolean) = removeCacheKeys(localLyricsLookupCache, predicate)

    fun clear() {
        synchronized(localLyricsLookupCache) { localLyricsLookupCache.clear() }
    }
}

internal class LyricsInspectionLog {
    private val localLyricsPerfLogCount = AtomicInteger()

    internal fun logLyricsInspection(
        song: SongItem,
        source: Uri?,
        stage: String,
        startedAt: Long,
        result: LocalLyricsScanMetadata
    ) {
        if (localLyricsPerfLogCount.getAndIncrement() >= LOCAL_LYRICS_PERF_LOG_LIMIT) {
            return
        }
        NPLogger.d(
            "LocalLyricsPerf",
            "song=${song.name}, stage=$stage, elapsed=" +
                "${SystemClock.elapsedRealtime() - startedAt}ms, " +
                "originalSidecar=${result.hasOriginalSidecar}, " +
                "translatedSidecar=${result.hasTranslatedSidecar}, " +
                "romanizedSidecar=${result.hasRomanizedSidecar}, " +
                "source=${source ?: song.localFilePath ?: song.mediaUri}"
        )
    }

    @VisibleForTesting
    fun setCount(count: Int) = localLyricsPerfLogCount.set(count)

    @VisibleForTesting
    fun count(): Int = localLyricsPerfLogCount.get()
}

internal class LocalLyricsReader(
    private val sidecarLookup: ContentSidecarLookup,
    private val cacheInvalidation: LocalAssetCacheInvalidation,
    private val lyricsLog: LyricsInspectionLog,
    private val lyricsCache: LyricsLookupCache,
    private val embeddedLyricsProbe: EmbeddedLyricsProbe = AndroidEmbeddedLyricsProbe
) {
    internal fun needsLyricSidecarRepair(
        context: Context,
        song: SongItem
    ): Boolean {
        val expectedOriginal = song.matchedLyric ?: song.originalLyric
        val expectedTranslated = song.matchedTranslatedLyric
            ?: song.originalTranslatedLyric
        val expectedRomanized = song.matchedRomanizedLyric
            ?: song.originalRomanizedLyric
        if (expectedOriginal.isNullOrBlank() && expectedTranslated.isNullOrBlank() && expectedRomanized.isNullOrBlank()) {
            return false
        }
        val inspected = runCatching {
            inspectLyricsFast(
                context = context,
                song = song,
                includeStoredFallback = false,
                includeEmbeddedFallback = false,
                forceRefresh = true
            )
        }.getOrElse { error ->
            NPLogger.w(LOCAL_MEDIA_TAG, "check lyric sidecar repair failed: ${error.message}")
            return true
        }
        return shouldRebuildLyricSidecarsImpl(
            expectedOriginal = !expectedOriginal.isNullOrBlank(),
            expectedTranslated = !expectedTranslated.isNullOrBlank(),
            expectedRomanized = !expectedRomanized.isNullOrBlank(),
            hasOriginalSidecar = inspected.hasOriginalSidecar,
            hasTranslatedSidecar = inspected.hasTranslatedSidecar,
            hasRomanizedSidecar = inspected.hasRomanizedSidecar
        )
    }

    internal fun inspectLyricsFast(
        song: SongItem,
        includeStoredFallback: Boolean = true
    ): LocalLyricsScanMetadata {
        return inspectLyricsFast(
            context = null,
            song = song,
            includeStoredFallback = includeStoredFallback,
            includeEmbeddedFallback = false,
            knownSidecarReferences = null,
            forceRefresh = false
        )
    }

    internal fun inspectLyricsFast(
        context: Context?,
        song: SongItem,
        includeStoredFallback: Boolean = true,
        includeEmbeddedFallback: Boolean = context != null,
        knownSidecarReferences: LocalKnownSidecarReferences? = null,
        forceRefresh: Boolean = false
    ): LocalLyricsScanMetadata {
        val startedAt = SystemClock.elapsedRealtime()
        if (forceRefresh) {
            cacheInvalidation.clearLyricsLookupCache()
        }
        val stored = if (includeStoredFallback) {
            LocalLyricsScanMetadata(
                lyric = song.matchedLyric ?: song.originalLyric,
                translatedLyric = song.matchedTranslatedLyric
                    ?: song.originalTranslatedLyric,
                romanizedLyric = song.matchedRomanizedLyric
                    ?: song.originalRomanizedLyric
            )
        } else {
            LocalLyricsScanMetadata(null, null, null)
        }

        val source = song.localMediaUri()
        val rawContentSource = song.mediaUri?.startsWith("content://", ignoreCase = true) == true ||
            song.localFilePath?.startsWith("content://", ignoreCase = true) == true
        val contentSource = source?.scheme.equals("content", ignoreCase = true) || rawContentSource
        val directFile = song.localFilePath
            ?.takeIf(String::isNotBlank)
            ?.takeUnless { it.startsWith("content://", ignoreCase = true) }
            ?.let(::File)
            ?.takeIf(::isReadableLocalFile)
            ?: source
                ?.takeIf { !it.scheme.equals("content", ignoreCase = true) }
                ?.takeIf { it.scheme.equals("file", ignoreCase = true) }
                ?.path
                ?.let(::File)
                ?.takeIf(::isReadableLocalFile)
        // 当媒体同时有可读绝对路径和 MediaStore content URI 时，绝对路径才是
        // Lyrics/Covers 的权威来源。跳过一次昂贵的 provider 查询，也避免权限
        // 变化让编辑入口错误地读到旧的媒体索引
        // content URI 没有可靠的文件时间戳，因此只保留很短的缓存
        // 避免每帧重复扫描 Provider，同时让外部编辑或删除在下一次交互时可见
        val cacheable = knownSidecarReferences == null
        val cacheKey = buildLocalLyricsCacheKey(
            song = song,
            source = source,
            includeEmbeddedFallback = includeEmbeddedFallback,
            includeStoredFallback = includeStoredFallback
        )
        if (cacheable && !forceRefresh) {
            lyricsCache.getFresh(cacheKey) { cached ->
                lyricsLog.logLyricsInspection(song, source, "cache", startedAt, cached)
            }?.let { return it }
        }

        val (directScanned, contentScanned) = readNearbyLyrics(
            context, song, source, knownSidecarReferences, directFile, contentSource
        )
        val resolvedScan = mergeLyricsInspections(
            primary = directScanned,
            fallback = contentScanned
        )
        val needsEmbeddedFallback = context != null && includeEmbeddedFallback && (
            resolvedScan == null ||
                !resolvedScan.hasOriginalSidecar ||
                !resolvedScan.hasTranslatedSidecar ||
                !resolvedScan.hasRomanizedSidecar
            )
        val embedded = context?.takeIf { needsEmbeddedFallback }?.let { embeddedContext ->
            try {
                inspectEmbeddedLyricsImpl(embeddedContext, song, embeddedLyricsProbe)
            } catch (error: CancellationException) {
                throw error
            } catch (error: SecurityException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(LOCAL_MEDIA_TAG, "fast embedded lyrics inspection failed for $source: ${error.message}")
                null
            }
        }
        val result = buildLyricsScanResult(resolvedScan, embedded, stored)
        if (cacheable && !forceRefresh) {
            lyricsCache.put(cacheKey, result)
        }
        lyricsLog.logLyricsInspection(
            song = song,
            source = source,
            stage = when {
                directFile != null -> "file"
                contentScanned != null -> "saf"
                embedded != null -> "embedded"
                else -> "stored"
            },
            startedAt = startedAt,
            result = result
        )
        return result
    }

    internal fun inspectLyricsFromContentUri(
        context: Context,
        sourceUri: Uri,
        displayName: String
    ): DirectLocalLyricsInspection {
        val references = sidecarLookup.resolveContentSidecarReferences(
            context = context,
            sourceUri = sourceUri,
            displayName = displayName
        )
        val metadata = references.metadataReference
            ?.takeUnless(::isMediaStoreSidecarReference)
            ?.let { reference ->
                readTextContentImpl(context, reference)?.let { raw ->
                    parseLocalMetadataSidecarImpl(reference, raw)
                }
            }
        fun read(reference: String?): String? {
            return reference
                ?.takeUnless(::isMediaStoreSidecarReference)
                ?.let { readTextContentImpl(context, it) }
        }
        val original = read(references.lyricReferences.original)
        val translated = read(references.lyricReferences.translated)
        val romanized = read(references.lyricReferences.romanized)
        return DirectLocalLyricsInspection(
            original = original,
            translated = translated,
            romanized = romanized,
            metadataOriginal = metadata?.takeIf { it.hasLyricOverride }?.lyric,
            metadataTranslated = metadata
                ?.takeIf { it.hasTranslatedLyricOverride }
                ?.translatedLyric,
            metadataRomanized = metadata
                ?.takeIf { it.hasRomanizedLyricOverride }
                ?.romanizedLyric,
            hasOriginalSidecar = references.lyricReferences.original != null && original != null,
            hasTranslatedSidecar = references.lyricReferences.translated != null &&
                translated != null,
            hasRomanizedSidecar = references.lyricReferences.romanized != null && romanized != null,
            originalSidecarResolved = original != null || references.lyricReferences.original == null && references.lyricReferences.lookupComplete,
            translatedSidecarResolved = translated != null || references.lyricReferences.translated == null && references.lyricReferences.lookupComplete,
            romanizedSidecarResolved = romanized != null || references.lyricReferences.romanized == null && references.lyricReferences.lookupComplete
        )
    }

    private fun readNearbyLyrics(
        context: Context?,
        song: SongItem,
        source: Uri?,
        knownSidecarReferences: LocalKnownSidecarReferences?,
        directFile: File?,
        contentSource: Boolean
    ): Pair<DirectLocalLyricsInspection?, DirectLocalLyricsInspection?> {

        val directScanned = if (knownSidecarReferences != null && context != null) {
            try {
                inspectLyricsFromKnownReferences(
                    context = context,
                    references = knownSidecarReferences
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: SecurityException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(LOCAL_MEDIA_TAG, "known local lyrics inspection failed for $source: ${error.message}")
                null
            }
        } else if (directFile != null) {
            try {
                inspectLyricsFromDirectFile(
                    file = directFile
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: SecurityException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(LOCAL_MEDIA_TAG, "fast local lyrics inspection failed for $source: ${error.message}")
                null
            }
        } else {
            null
        }

        val shouldProbeContentSource = directFile == null && knownSidecarReferences == null
        val contentScanned = if (
            context != null &&
            contentSource &&
            source != null &&
            shouldProbeContentSource
        ) {
            try {
                inspectLyricsFromContentUri(
                    context = context,
                    sourceUri = source,
                    displayName = LocalMediaHostAccess.downloads.resolveManagedAudioDisplayName(
                        context = context,
                        song = song
                    ) ?: source.lastPathSegment.orEmpty()
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: SecurityException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(LOCAL_MEDIA_TAG, "fast SAF lyrics inspection failed for $source: ${error.message}")
                null
            }
        } else {
            null
        }
        return directScanned to contentScanned
    }
}

private fun buildLyricsScanResult(
    resolvedScan: DirectLocalLyricsInspection?,
    embedded: LocalLyricsScanMetadata?,
    stored: LocalLyricsScanMetadata
): LocalLyricsScanMetadata {
    return LocalLyricsScanMetadata(
        lyric = resolvedScan?.original
            ?: embedded?.lyric
            ?: resolvedScan?.metadataOriginal
            ?: stored.lyric,
        translatedLyric = resolvedScan?.translated
            ?: embedded?.translatedLyric
            ?: resolvedScan?.metadataTranslated
            ?: stored.translatedLyric,
        romanizedLyric = resolvedScan?.romanized
            ?: embedded?.romanizedLyric
            ?: resolvedScan?.metadataRomanized
            ?: stored.romanizedLyric,
        hasOriginalSidecar = resolvedScan?.hasOriginalSidecar == true,
        hasTranslatedSidecar = resolvedScan?.hasTranslatedSidecar == true,
        hasRomanizedSidecar = resolvedScan?.hasRomanizedSidecar == true,
        embeddedLyric = embedded?.lyric,
        embeddedTranslatedLyric = embedded?.translatedLyric,
        embeddedRomanizedLyric = embedded?.romanizedLyric,
        sourceResolved = isLocalLyricsSourceResolved(
            scannedSource = resolvedScan != null,
            embeddedSource = embedded != null
        ),
        embeddedSourceResolved = embedded != null,
        originalLyricBaseline = originalLocalLyricBaseline(
            resolvedScan?.original, resolvedScan?.originalSidecarResolved == true,
            embedded?.embeddedLyric, embedded?.embeddedSourceResolved == true
        ),
        translatedLyricBaseline = originalLocalLyricBaseline(
            resolvedScan?.translated, resolvedScan?.translatedSidecarResolved == true,
            embedded?.embeddedTranslatedLyric, embedded?.embeddedSourceResolved == true
        ),
        romanizedLyricBaseline = originalLocalLyricBaseline(
            resolvedScan?.romanized, resolvedScan?.romanizedSidecarResolved == true,
            embedded?.embeddedRomanizedLyric, embedded?.embeddedSourceResolved == true
        )
    )
}
