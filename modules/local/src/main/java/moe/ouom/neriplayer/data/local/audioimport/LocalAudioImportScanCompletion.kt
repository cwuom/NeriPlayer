package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.curation.FolderArtworkLocator
import moe.ouom.neriplayer.data.local.media.isExternalStorageDocumentUri
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase

internal const val COMPLETE_SCAN_PARALLELISM = 24
// 限制协程和临时结果数量，避免超大曲库放大内存占用
internal const val COMPLETE_SCAN_BATCH_SIZE = COMPLETE_SCAN_PARALLELISM * 4
// SAF 在几百首规模就可能因逐首容器解析超过刷新预算，超过阈值先返回
// 目录行和侧车元数据，嵌入标签在后台或详情页按需读取

// 超过小批量后不在刷新路径解析音频容器，避免大曲库拖慢首屏和扫描
internal const val COMPLETE_SCAN_METADATA_DEFER_THRESHOLD = 256

internal suspend fun completeScannedSongs(
    context: Context,
    songs: List<SongItem>,
    progress: LocalAudioScanProgressEmitter,
    visitedDirectories: Int,
    knownSidecarReferences: Map<String, LocalKnownSidecarReferences?> = emptyMap()
): CompletedScanSongs {
    if (songs.isEmpty()) {
        return CompletedScanSongs(
            songs = emptyList(),
            metadataDeferred = false
        )
    }
    val total = songs.size
    val indexedSidecarReferences = buildKnownSidecarReferencesForSongs(
        songs = songs,
        knownSidecarReferences = knownSidecarReferences
    )
    if (shouldDeferExpensiveScanMetadata(
            songCount = total,
            threshold = COMPLETE_SCAN_METADATA_DEFER_THRESHOLD
        )
    ) {
        val sidecarHydrated = hydrateDeferredScanSongs(context, songs, indexedSidecarReferences)
        progress.emit(
            phase = LocalAudioScanPhase.HYDRATING_METADATA,
            processed = total,
            total = total,
            discoveredSongs = total,
            visitedDirectories = visitedDirectories,
            force = true
        )
        return CompletedScanSongs(
            songs = sidecarHydrated,
            metadataDeferred = true
        )
    }
    val allowExpensiveFallback = !shouldDeferExpensiveScanMetadata(
        songCount = total,
        threshold = COMPLETE_SCAN_METADATA_DEFER_THRESHOLD
    )
    progress.emit(
        phase = LocalAudioScanPhase.HYDRATING_METADATA,
        processed = 0,
        total = total,
        discoveredSongs = total,
        visitedDirectories = visitedDirectories,
        force = true
    )
    val dispatcher = Dispatchers.IO.limitedParallelism(COMPLETE_SCAN_PARALLELISM)
    val completed = coroutineScope {
        val hydratedSongs = ArrayList<SongItem>(total)
        var processed = 0
        songs.chunked(COMPLETE_SCAN_PARALLELISM).forEach { batch ->
            val hydratedBatch = batch.map { song ->
                async(dispatcher) {
                    val knownReferences = song.mediaUri
                        ?.let(indexedSidecarReferences::get)
                    hydrateScannedSong(context, song, knownReferences, allowExpensiveFallback)
                }
            }.awaitAll()
            hydratedSongs += hydratedBatch
            processed += batch.size
            progress.emit(
                phase = LocalAudioScanPhase.HYDRATING_METADATA,
                processed = processed,
                total = total,
                discoveredSongs = total,
                visitedDirectories = visitedDirectories,
                force = true
            )
        }
        hydratedSongs
    }
    progress.emit(
        phase = LocalAudioScanPhase.HYDRATING_METADATA,
        processed = total,
        total = total,
        discoveredSongs = total,
        visitedDirectories = visitedDirectories,
        force = true
    )
    return CompletedScanSongs(
        songs = completed,
        metadataDeferred = false
    )
}

private fun hydrateScannedSong(
    context: Context,
    song: SongItem,
    knownReferences: LocalKnownSidecarReferences?,
    allowExpensiveFallback: Boolean
): SongItem {
    val canProbe = allowExpensiveFallback ||
        !song.localFilePath.isNullOrBlank() ||
        knownReferences != null
    return if (!canProbe) {
        song
    } else {
        try {
            val identityHydrated = if (
                allowExpensiveFallback && knownReferences?.metadata == null
            ) {
                hydrateLocalSongMetadata(
                    context = context,
                    song = song,
                    includeEmbeddedAssets = false
                )
            } else {
                hydrateLocalSongFromMetadataSidecar(
                    context = context,
                    song = song,
                    metadataReference = knownReferences?.metadata
                )
            }
            hydrateLocalSongTextMetadataWithKnownSidecars(
                context = context,
                song = identityHydrated,
                resolveCoverFallback = allowExpensiveFallback ||
                    !song.localFilePath.isNullOrBlank(),
                includeEmbeddedFallback = allowExpensiveFallback,
                includeEmbeddedCoverFallback = false,
                resolveDurationFallback = allowExpensiveFallback ||
                    !song.localFilePath.isNullOrBlank(),
                knownSidecarReferences = knownReferences
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w(
                LOCAL_AUDIO_IMPORT_TAG,
                "complete local scan metadata failed for ${song.name}: " +
                    error.message
            )
            song
        }
    }
}

private suspend fun hydrateDeferredScanSongs(
    context: Context,
    songs: List<SongItem>,
    indexedSidecarReferences: Map<String, LocalKnownSidecarReferences?>
): List<SongItem> {
    val total = songs.size
    // 大批量 content 条目只消费目录行和已知侧载，音频字节留到后续身份补全
    val dispatcher = Dispatchers.IO.limitedParallelism(COMPLETE_SCAN_PARALLELISM)
    return coroutineScope {
        val hydrated = ArrayList<SongItem>(total)
        // 不要为数万首歌曲同时保留 Deferred，分批仍保持输入顺序
        // 并让取消在批次边界及时生效
        songs.chunked(COMPLETE_SCAN_BATCH_SIZE).forEach { batch ->
            val hydratedBatch = batch.map { song ->
                async(dispatcher) {
                    val knownReferences = song.mediaUri
                        ?.let(indexedSidecarReferences::get)
                    val metadataReference = knownReferences?.metadata
                    val directFile = song.localFilePath
                        ?.takeUnless { it.startsWith("content://", ignoreCase = true) }
                        ?.let(::File)
                        ?.takeIf { it.isFile && it.canRead() }
                    val contentOnly = directFile == null && (
                        song.mediaUri?.startsWith("content://", ignoreCase = true) == true ||
                            song.localFilePath?.startsWith("content://", ignoreCase = true) == true
                        )
                    if (contentOnly) {
                        return@async hydrateLocalSongFromIndexedMetadataSidecar(context, song, metadataReference)
                    }
                    // 已知目录索引没有侧载时，完整的非 MP3 元数据不需要再逐曲查询
                    if (knownReferences != null && metadataReference == null &&
                        !isRawId3IdentityCandidate(song) && !needsLocalIdentityMetadataProbe(song)
                    ) {
                        return@async song
                    }
                    // MediaStore 的可读 Unicode 也可能已被系统误解码，MP3 需要核对原始标签
                    val canHydrateWithoutAudioProbe = metadataReference != null ||
                        !song.localFilePath.isNullOrBlank() || isRawId3IdentityCandidate(song)
                    if (!canHydrateWithoutAudioProbe ||
                        !isRawId3IdentityCandidate(song) && !shouldHydrateLocalSongFastIdentity(song, metadataReference)
                    ) {
                        song
                    } else {
                        hydrateLocalSongFastIdentity(
                            context = context,
                            song = song,
                            metadataReference = metadataReference
                        )
                    }
                }
            }.awaitAll()
            hydrated += hydratedBatch
        }
        hydrated
    }
}

internal suspend fun hydrateDeferredSongIdentities(context: Context, songs: List<SongItem>): List<SongItem> {
    val dispatcher = Dispatchers.IO.limitedParallelism(COMPLETE_SCAN_PARALLELISM)
    return songs.chunked(COMPLETE_SCAN_BATCH_SIZE).flatMap { batch ->
        coroutineScope {
            batch.map { song -> async(dispatcher) { hydrateLocalSongIdentityMetadata(context, song) } }.awaitAll()
        }
    }
}

fun mergeFolderScanResults(
    mediaStoreResult: LocalAudioImportResult?,
    safResult: LocalAudioImportResult
): LocalAudioImportResult = mergeFolderScanResults(mediaStoreResult, safResult, emptyMap())

internal fun mergeFolderScanResults(
    mediaStoreResult: LocalAudioImportResult?,
    safResult: LocalAudioImportResult,
    mediaPaths: Map<String, String>
): LocalAudioImportResult {
    if (mediaStoreResult == null) return safResult
    val mergedSongs = mediaStoreResult.songs.toMutableList()
    val mediaIndicesByKey = linkedMapOf<String, MutableSet<Int>>()
    val indexedPaths = mediaStoreResult.songs.map { indexedFolderPath(it, mediaPaths) }
    val indicesByPath = HashMap<String, Int>()
    mediaStoreResult.songs.forEachIndexed { index, song ->
        indexedPaths[index]?.let { key ->
            if (indicesByPath.putIfAbsent(key, index) != null) indicesByPath[key] = -1
        }
        LocalSongSupport.localDuplicateKeys(song).forEach { key ->
            mediaIndicesByKey.getOrPut(key) { linkedSetOf() }.add(index)
        }
    }
    val mediaFallbackCounts = mediaStoreResult.songs
        .mapNotNull(::folderScanFallbackKey)
        .groupingBy { it }
        .eachCount()
    val safFallbackCounts = safResult.songs
        .mapNotNull(::folderScanFallbackKey)
        .groupingBy { it }
        .eachCount()

    safResult.songs.forEach { safSong ->
        val path = folderScanDocumentKey(safSong)
        val pathMatch = path?.let(indicesByPath::get)
        val exactMatches = LocalSongSupport.localDuplicateKeys(safSong)
            .flatMap { key -> mediaIndicesByKey[key].orEmpty() }
            .distinct()
        val fallbackKey = folderScanFallbackKey(safSong)
        val matchedIndex = pathMatch ?: exactMatches.singleOrNull() ?: fallbackKey
            ?.takeIf { key ->
                mediaFallbackCounts[key] == 1 && safFallbackCounts[key] == 1
            }
            ?.let { key ->
                mediaStoreResult.songs.indexOfFirst { song ->
                    folderScanFallbackKey(song) == key
                }.takeIf { it >= 0 }
            }
        if (matchedIndex == null || matchedIndex < 0 ||
            path != null && indexedPaths[matchedIndex]?.let { it != path } == true
        ) {
            mergedSongs += safSong
        } else {
            val indexedSong = mergedSongs[matchedIndex]
            mergedSongs[matchedIndex] = mergeImportedSongMetadata(
                quickSong = if (pathMatch != null && indexedSong.mediaUri != safSong.mediaUri) {
                    indexedSong.copy(mediaUri = safSong.mediaUri)
                } else indexedSong,
                detailedSong = if (safResult.metadataDeferred) safSong.withIndexedIdentityOverGuess(indexedSong) else safSong
            )
        }
    }
    val metadataDeferred = mediaStoreResult.metadataDeferred || safResult.metadataDeferred
    val distinctSongs = distinctSongsPreservingOrder(mergedSongs)
    return LocalAudioImportResult(
        songs = if (metadataDeferred) distinctSongs else orderScannedSongs(distinctSongs),
        failedCount = mediaStoreResult.failedCount + safResult.failedCount,
        completed = mediaStoreResult.completed && safResult.completed,
        metadataDeferred = metadataDeferred
    )
}

internal fun folderScanPathKey(volume: String?, relative: String): String? {
    if (volume.isNullOrBlank() || ':' in volume || '/' in volume) return null
    if (relative.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
    return "${volume.lowercase(Locale.ROOT)}:$relative"
}

private fun indexedFolderPath(song: SongItem, mediaPaths: Map<String, String>): String? {
    val row = mediaPaths[song.mediaUri] ?: folderScanDocumentKey(song)
    val file = song.localFilePath?.let { FolderArtworkLocator.storagePathOf(it) }
        ?.let { folderScanPathKey(it.volumeId, it.relativePath) }
    if (row != null && file != null && row != file) return null
    return row ?: file
}

private fun folderScanDocumentKey(song: SongItem): String? {
    val reference = song.mediaUri ?: return null
    if (!reference.startsWith("content://$EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY/")) return null
    val documentId = runCatching {
        val uri = reference.toUri()
        if (!isExternalStorageDocumentUri(uri)) return null
        DocumentsContract.getDocumentId(uri)
    }.getOrNull() ?: return null
    val relative = documentId.substringAfter(':', "")
    if (song.localFileName != null && song.localFileName != relative.substringAfterLast('/')) return null
    return folderScanPathKey(documentId.substringBefore(':'), relative)
}

private fun folderScanFallbackKey(song: SongItem): String? {
    val fileName = song.localFileName.orEmpty().trim().lowercase(Locale.ROOT)
    if (fileName.isBlank() || song.durationMs <= 0L) return null
    return "$fileName|${song.durationMs}"
}

internal fun orderScannedSongs(songs: List<SongItem>): List<SongItem> {
    return songs
        .distinctBy { it.identity() }
        .sortedWith(localSongSourceModificationComparator())
}

/** 去重不再重复排序，供已经按来源时间排序的扫描结果使用 */
internal fun distinctSongsPreservingOrder(songs: List<SongItem>): List<SongItem> {
    return songs.distinctBy { it.identity() }
}
