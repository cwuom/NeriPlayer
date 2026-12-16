package moe.ouom.neriplayer.core.download.storage.operation.content

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.time.elapsedMillisSince
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.DownloadedLyricsBundle
import moe.ouom.neriplayer.core.download.LyricKind
import moe.ouom.neriplayer.core.download.storage.FAST_LYRICS_SLOW_LOG_MS
import moe.ouom.neriplayer.core.download.storage.LEGACY_DOWNLOAD_ROOT_PATH
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.MANAGED_DOWNLOAD_STORAGE_TAG as TAG
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageAssetWrites
import moe.ouom.neriplayer.core.download.storage.facade.ManagedDownloadStorageCatalogLookup
import moe.ouom.neriplayer.core.download.storage.facade.isMediaStoreSongWithinManagedRoot
import moe.ouom.neriplayer.core.download.storage.facade.resolveManagedAudioDisplayName
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.ManagedDownloadStorageDirectoryAccess
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSidecarSnapshot
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotBuilder
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotPublication
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSnapshotWarmup
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootUnavailableException
import moe.ouom.neriplayer.core.download.storage.sidecar.ManagedDownloadLyricStore
import moe.ouom.neriplayer.core.download.storage.snapshot.ManagedDownloadSnapshotCacheStore
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal class ManagedDownloadStorageLyrics(
    private val settings: ManagedDownloadStorageSettings,
    private val snapshotCacheStore: ManagedDownloadSnapshotCacheStore,
    private val assetWrites: ManagedDownloadStorageAssetWrites,
    private val catalogLookup: ManagedDownloadStorageCatalogLookup,
    private val directoryAccess: ManagedDownloadStorageDirectoryAccess,
    private val lyricsFastMetadata: ManagedDownloadStorageLyricsFastMetadata,
    private val lyricsSidecarLookup: ManagedDownloadStorageLyricsSidecarLookup,
    private val sidecarSnapshot: ManagedDownloadStorageSidecarSnapshot,
    private val snapshotBuilder: ManagedDownloadStorageSnapshotBuilder,
    private val snapshotPublication: ManagedDownloadStorageSnapshotPublication,
    private val snapshotWarmupOperations: ManagedDownloadStorageSnapshotWarmup
) {
    internal fun scheduleLyricsRefresh(context: Context) {
        snapshotWarmupOperations.scheduleSnapshotWarmup(context, refreshSidecars = true)
    }

    internal fun findLyricLocation(
        context: Context,
        songId: Long,
        candidateBaseNames: List<String>,
        translated: Boolean
    ): String? {
        return findLyricLocationImpl(context, songId, candidateBaseNames, translated)
    }

    internal fun writeLyrics(
        context: Context,
        songId: Long,
        baseName: String,
        content: String,
        translated: Boolean
    ): String? {
        return writeLyricsImpl(context, songId, baseName, content, translated)
    }

    internal fun writeRomanizedLyrics(
        context: Context,
        songId: Long,
        baseName: String,
        content: String
    ): String? {
        return writeRomanizedLyricsImpl(context, songId, baseName, content)
    }

    internal fun readLyrics(context: Context, song: SongItem, translated: Boolean): String? {
        val lyrics = readLyricsBundle(context, song)
        return if (translated) lyrics.translatedLyric else lyrics.lyric
    }

    internal fun readRomanizedLyrics(context: Context, song: SongItem): String? {
        return readLyricsBundle(context, song).romanizedLyric
    }

    internal fun readLyricsBundle(context: Context, song: SongItem): DownloadedLyricsBundle {
        return readLyricsBundleImpl(context, song)
    }

    internal fun readLyricsBundleFast(
        context: Context,
        song: SongItem,
        allowColdSafProbe: Boolean = true
    ): DownloadedLyricsBundle {
        return readLyricsBundleFastImpl(context, song, allowColdSafProbe)
    }

    internal fun resolveDownloadedLyricsBundle(
        context: Context,
        song: SongItem,
        snapshot: DownloadLibrarySnapshot,
        readText: (String) -> String?,
        exists: (Context, String?) -> Boolean
    ): DownloadedLyricsBundle {
        return resolveDownloadedLyricsBundleImpl(context, song, snapshot, readText, exists)
    }

    internal fun findRomanizedLyricLocation(
        context: Context,
        songId: Long,
        candidateBaseNames: List<String>
    ): String? {
        return findRomanizedLyricLocationImpl(context, songId, candidateBaseNames)
    }

    internal fun findLyricLocationImpl(
        context: Context,
        songId: Long,
        candidateBaseNames: List<String>,
        translated: Boolean
    ): String? {
        val snapshot = snapshotPublication.resolveSnapshotForIndexedLookup(context)
            ?: snapshotBuilder.buildDownloadLibrarySnapshotBlocking(context)
        return ManagedDownloadLyricStore.findLyricLocation(
            snapshot = snapshot,
            songId = songId,
            candidateBaseNames = candidateBaseNames,
            translated = translated
        )
    }

    internal fun writeLyricsImpl(
        context: Context,
        songId: Long,
        baseName: String,
        content: String,
        translated: Boolean
    ): String? {
        val fileNameByName = ManagedDownloadLyricStore.lyricFileName(baseName, translated)
        NPLogger.d(TAG, "写入歌词文件: fileName=$fileNameByName, translated=$translated, songId=$songId")
        return assetWrites.overwriteLyric(context, fileNameByName, content)
    }

    internal fun writeRomanizedLyricsImpl(
        context: Context,
        songId: Long,
        baseName: String,
        content: String
    ): String? {
        val fileName = ManagedDownloadLyricStore.romanizedLyricFileName(baseName)
        NPLogger.d(TAG, "写入音译歌词文件: fileName=$fileName, songId=$songId")
        return assetWrites.overwriteLyric(context, fileName, content)
    }

    internal fun readLyricsBundleImpl(context: Context, song: SongItem): DownloadedLyricsBundle {
        val fastLyrics = readLyricsBundleFastInternal(
            context = context,
            song = song,
            allowColdSafProbe = false
        )
        if (!hasManagedLocalReference(song)) {
            return fastLyrics
        }
        val cachedSnapshot = snapshotCacheStore.cachedSnapshot(
            context = context,
            restorePersisted = false
        )
        val cachedAudio = cachedSnapshot?.let { snapshot -> catalogLookup.findAudioEntry(snapshot, song) }
        if (cachedAudio != null) {
            if (hasCompleteLyricsSidecars(fastLyrics)) {
                return fastLyrics
            }

            // 音频索引可以比 Lyrics 目录先完成, 首轮读取必须补一次轻量侧载刷新
            NPLogger.d(
                "ManagedDownloadLyricsPerf",
                "playback lyric sidecar refresh: song=${song.name}, " +
                    "original=${fastLyrics.hasOriginalSidecar}, " +
                    "translated=${fastLyrics.hasTranslatedSidecar}, " +
                    "romanized=${fastLyrics.hasRomanizedSidecar}"
            )
            val refreshedSnapshot = sidecarSnapshot.refreshDownloadSidecarSnapshotBlocking(
                context = context,
                snapshot = cachedSnapshot,
                respectThrottle = true,
                refreshCovers = false
            )
            val refreshedLyrics = resolveDownloadedLyricsBundle(
                context = context,
                song = song,
                snapshot = refreshedSnapshot,
                readText = { reference -> readTextInternal(context, reference) },
                exists = { lookupContext, reference ->
                    inspectStorageReference(lookupContext, reference) ==
                        ManagedDownloadReferenceIo.AccessResult.Accessible
                }
            )
            val refreshedDirectLyrics = if (hasCompleteLyricsSidecars(refreshedLyrics)) {
                refreshedLyrics
            } else {
                // 索引刷新可能被 provider 节流或并发扫描保守地保留旧值，当前歌曲仍需直读
                readLyricsBundleFromManagedRootFast(
                    context = context,
                    song = song
                )
            }
            return mergeLyricsBundles(
                preferred = refreshedDirectLyrics,
                fallback = mergeLyricsBundles(
                    preferred = refreshedLyrics,
                    fallback = fastLyrics
                )
            )
        }

        NPLogger.d(
            "ManagedDownloadLyricsPerf",
            "playback lyric backfill waits indexed snapshot: cached=${cachedSnapshot != null}, " +
                "song=${song.name}"
        )
        snapshotBuilder.buildDownloadLibrarySnapshotBlocking(
            context = context,
            forceRefresh = cachedSnapshot != null
        )
        val completedLyrics = readLyricsBundleFastInternal(
            context = context,
            song = song,
            allowColdSafProbe = false
        )
        if (hasCompleteLyricsSidecars(completedLyrics)) {
            return completedLyrics
        }
        val directLyrics = readLyricsBundleFromManagedRootFast(
            context = context,
            song = song
        )
        val mergedLyrics = mergeLyricsBundles(
            preferred = directLyrics,
            fallback = completedLyrics
        )
        NPLogger.d(
            "ManagedDownloadLyricsPerf",
            "playback lyric backfill completed: original=${mergedLyrics.hasOriginalSidecar}, " +
                "translated=${mergedLyrics.hasTranslatedSidecar}, " +
                "romanized=${mergedLyrics.hasRomanizedSidecar}, song=${song.name}"
        )
        return mergedLyrics
    }

    internal fun readLyricsBundleFastImpl(
        context: Context,
        song: SongItem,
        allowColdSafProbe: Boolean = true
    ): DownloadedLyricsBundle {
        return readLyricsBundleFastInternal(
            context = context,
            song = song,
            allowColdSafProbe = allowColdSafProbe
        )
    }

    internal fun resolveDownloadedLyricsBundleImpl(
        context: Context,
        song: SongItem,
        snapshot: DownloadLibrarySnapshot,
        readText: (String) -> String?,
        exists: (Context, String?) -> Boolean
    ): DownloadedLyricsBundle {
        val resolvedAudio = catalogLookup.findAudioEntry(snapshot, song)
        val resolvedMetadata = resolvedAudio?.let { metadataForAudioEntry(snapshot, it) }

        fun readLyric(translated: Boolean): Pair<String?, Boolean> {
            val reference = ManagedDownloadLyricStore.resolveManagedLyricReference(
                context = context,
                snapshot = snapshot,
                song = song,
                resolvedAudio = resolvedAudio,
                resolvedMetadata = resolvedMetadata,
                translated = translated,
                fileNameTemplate = settings.fileNameTemplate,
                exists = exists
            )
            if (reference != null) {
                readText(reference)?.let { return it to true }
            }
            return (
                ManagedDownloadLyricStore.selectedEmbeddedLyric(resolvedMetadata, translated)
                    ?: ManagedDownloadLyricStore.fallbackEmbeddedLyric(resolvedMetadata, translated)
                ) to false
        }

        fun readRomanizedLyric(): Pair<String?, Boolean> {
            val reference = ManagedDownloadLyricStore.resolveManagedRomanizedLyricReference(
                context = context,
                snapshot = snapshot,
                song = song,
                resolvedAudio = resolvedAudio,
                resolvedMetadata = resolvedMetadata,
                fileNameTemplate = settings.fileNameTemplate,
                exists = exists
            )
            if (reference != null) {
                readText(reference)?.let { return it to true }
            }
            return (
                ManagedDownloadLyricStore.selectedEmbeddedRomanizedLyric(resolvedMetadata)
                    ?: ManagedDownloadLyricStore.fallbackEmbeddedRomanizedLyric(resolvedMetadata)
                ) to false
        }

        val original = readLyric(translated = false)
        val translated = readLyric(translated = true)
        val romanized = readRomanizedLyric()

        return DownloadedLyricsBundle(
            lyric = original.first,
            translatedLyric = translated.first,
            romanizedLyric = romanized.first,
            hasOriginalSidecar = original.second,
            hasTranslatedSidecar = translated.second,
            hasRomanizedSidecar = romanized.second
        )
    }

    internal fun findRomanizedLyricLocationImpl(
        context: Context,
        songId: Long,
        candidateBaseNames: List<String>
    ): String? {
        val snapshot = snapshotPublication.resolveSnapshotForIndexedLookup(context)
            ?: snapshotBuilder.buildDownloadLibrarySnapshotBlocking(context)
        return ManagedDownloadLyricStore.findRomanizedLyricLocation(
            snapshot = snapshot,
            songId = songId,
            candidateBaseNames = candidateBaseNames
        )
    }

    internal fun readLyricsBundleFastInternal(
        context: Context,
        song: SongItem,
        allowColdSafProbe: Boolean
    ): DownloadedLyricsBundle {
        // 原文、翻译和罗马字必须共用一次快照解析, 避免首屏重复查询下载目录
        val snapshot = snapshotCacheStore.cachedSnapshot(
            context = context,
            restorePersisted = false
        )
        if (snapshot == null) {
            snapshotWarmupOperations.scheduleSnapshotWarmup(context)
            val directSidecar = readLyricsBundleFromDirectSongPathFast(context, song)
            val coldSafSidecar = if (
                !allowColdSafProbe ||
                directSidecar.hasOriginalSidecar ||
                    directSidecar.hasTranslatedSidecar ||
                    directSidecar.hasRomanizedSidecar ||
                    !song.mediaUri.orEmpty().startsWith("content://", ignoreCase = true)
            ) {
                DownloadedLyricsBundle(null, null, null)
            } else {
                // 首次从 SAF 树恢复歌曲时没有可用索引, 仅查询当前歌曲的目录并缓存结果
                readLyricsBundleFromManagedRootFast(
                    context = context,
                    song = song
                )
            }
            return mergeLyricsBundles(
                preferred = mergeLyricsBundles(
                    preferred = directSidecar,
                    fallback = coldSafSidecar
                ),
                fallback = DownloadedLyricsBundle(
                    lyric = song.matchedLyric ?: song.originalLyric,
                    translatedLyric = song.matchedTranslatedLyric
                        ?: song.originalTranslatedLyric,
                    romanizedLyric = song.matchedRomanizedLyric
                        ?: song.originalRomanizedLyric
                )
            )
        }
        val indexed = resolveDownloadedLyricsBundle(
            context = context,
            song = song,
            snapshot = snapshot,
            readText = { reference -> readTextInternal(context, reference) },
            exists = { lookupContext, reference ->
                    inspectStorageReference(lookupContext, reference) ==
                    ManagedDownloadReferenceIo.AccessResult.Accessible
            }
        )
        val indexedBundle = DownloadedLyricsBundle(
            lyric = if (indexed.hasOriginalSidecar) {
                indexed.lyric
            } else {
                indexed.lyric ?: song.matchedLyric ?: song.originalLyric
            },
            translatedLyric = if (indexed.hasTranslatedSidecar) {
                indexed.translatedLyric
            } else {
                indexed.translatedLyric
                    ?: song.matchedTranslatedLyric
                    ?: song.originalTranslatedLyric
            },
            romanizedLyric = if (indexed.hasRomanizedSidecar) {
                indexed.romanizedLyric
            } else {
                indexed.romanizedLyric
                    ?: song.matchedRomanizedLyric
                    ?: song.originalRomanizedLyric
            },
            hasOriginalSidecar = indexed.hasOriginalSidecar,
            hasTranslatedSidecar = indexed.hasTranslatedSidecar,
            hasRomanizedSidecar = indexed.hasRomanizedSidecar
        )
        if (
            !allowColdSafProbe ||
                hasCompleteLyricsSidecars(indexedBundle)
        ) {
            return indexedBundle
        }

        // 编辑器需要识别用户刚刚新建或删除的 Lyrics 文件, 播放首屏不会走这条冷探测
        val directSidecar = readLyricsBundleFromManagedRootFast(
            context = context,
            song = song
        )
        return mergeLyricsBundles(
            preferred = directSidecar,
            fallback = indexedBundle
        )
    }

    internal fun readLyricsBundleFromDirectSongPathFast(
        context: Context,
        song: SongItem
    ): DownloadedLyricsBundle {
        val sourcePath = listOfNotNull(song.localFilePath, song.mediaUri)
            .asSequence()
            .mapNotNull { reference ->
                when {
                    reference.startsWith("/") -> reference
                    reference.startsWith("file:", ignoreCase = true) -> {
                        runCatching { reference.toUri().path }.getOrNull()
                    }
                    else -> null
                }
            }
            .firstOrNull()
            ?: return DownloadedLyricsBundle(null, null, null)
        val audioFile = File(sourcePath)
        val parent = audioFile.parentFile ?: return DownloadedLyricsBundle(null, null, null)
        val lyricDirectories = buildList {
            add(File(parent, LYRIC_SUBDIRECTORY))
            add(parent)
            if (isPathInside(sourcePath, LEGACY_DOWNLOAD_ROOT_PATH)) {
                add(File(LEGACY_DOWNLOAD_ROOT_PATH, LYRIC_SUBDIRECTORY))
            }
        }.distinctBy(File::getAbsolutePath)
        val candidateBaseNames = lyricsSidecarLookup.buildManagedLyricBaseNames(
            song = song,
            audioName = audioFile.name
        )
        val entries = readLyricsFromNamedFiles(
            context = context,
            directories = lyricDirectories,
            candidateBaseNames = candidateBaseNames,
            alreadyRead = emptySet()
        )
        return DownloadedLyricsBundle(
            lyric = entries[LyricKind.ORIGINAL]?.first,
            translatedLyric = entries[LyricKind.TRANSLATED]?.first,
            romanizedLyric = entries[LyricKind.ROMANIZED]?.first,
            hasOriginalSidecar = entries[LyricKind.ORIGINAL]?.second == true,
            hasTranslatedSidecar = entries[LyricKind.TRANSLATED]?.second == true,
            hasRomanizedSidecar = entries[LyricKind.ROMANIZED]?.second == true
        )
    }

    private fun resolveFastLyricRoot(context: Context, song: SongItem): RootHandle? {
        val configuredRoot = try {
            directoryAccess.resolveRootBlocking(context)
        } catch (error: SecurityException) {
            throw error
        } catch (error: IllegalStateException) {
            // 配置了 SAF 根目录时不能静默回退到其他根目录
            if (error is ManagedDownloadRootUnavailableException) {
                throw error
            }
            NPLogger.d(
                "ManagedDownloadLyricsPerf",
                "configured lyric root unavailable: ${error.message}"
            )
            null
        }
        val sourceTreeRoot = resolveSourceTreeRootFast(context, song)
        return when {
            sourceTreeRoot != null && (
                configuredRoot !is RootHandle.TreeRoot ||
                    configuredRoot.tree.uri != sourceTreeRoot.tree.uri
                ) -> {
                NPLogger.d(
                    "ManagedDownloadLyricsPerf",
                    "首屏歌词改用歌曲自身 SAF 根: source=${sourceTreeRoot.tree.uri}, " +
                        "configured=${configuredRoot?.javaClass?.simpleName}"
                )
                sourceTreeRoot
            }
            configuredRoot != null -> configuredRoot
            else -> sourceTreeRoot
        }
    }

    internal fun readLyricsBundleFromManagedRootFast(
        context: Context,
        song: SongItem
    ): DownloadedLyricsBundle {
        val startedAtNs = System.nanoTime()
        val root = resolveFastLyricRoot(context, song) ?: return DownloadedLyricsBundle(null, null, null)
        val audioName = resolveManagedAudioDisplayName(context, song)
        val candidateBaseNames = lyricsSidecarLookup.buildManagedLyricBaseNames(
            song = song,
            audioName = audioName
        )
        val metadata = lyricsFastMetadata.readDownloadedMetadataFast(
            context = context,
            root = root,
            song = song,
            audioName = audioName
        )
        val referenced = resolveLyricsBundleFromReferences(
            metadata = metadata,
            // 当前根 sidecar 由 directFiles 精确匹配，旧 URI 不能作为 provider 访问证据
            originalReference = null,
            translatedReference = null,
            romanizedReference = null,
            readText = { reference ->
                try {
                    readTextInternal(context, reference)
                } catch (error: SecurityException) {
                    throw error
                } catch (error: Exception) {
                    NPLogger.d(
                        TAG,
                        "首屏歌词引用读取失败: reference=$reference, " +
                            "error=${error.message}"
                    )
                    null
                }
            }
        )
        val values = buildMap {
            if (referenced.hasOriginalSidecar) {
                put(LyricKind.ORIGINAL, referenced.lyric to true)
            }
            if (referenced.hasTranslatedSidecar) {
                put(LyricKind.TRANSLATED, referenced.translatedLyric to true)
            }
            if (referenced.hasRomanizedSidecar) {
                put(LyricKind.ROMANIZED, referenced.romanizedLyric to true)
            }
        }.toMutableMap()

        val directFiles = when (root) {
            is RootHandle.FileRoot -> readLyricsFromFileRootFast(
                context = context,
                root = root,
                song = song,
                candidateBaseNames = candidateBaseNames,
                alreadyRead = emptySet()
            )
            is RootHandle.TreeRoot -> lyricsSidecarLookup.readLyricsFromCachedTreeFast(
                context = context,
                root = root,
                song = song,
                candidateBaseNames = candidateBaseNames,
                alreadyRead = emptySet()
            )
        }
        // Lyrics 文件优先, 即使 npmeta.json 中仍是旧引用或嵌入歌词
        directFiles.forEach { (kind, value) -> values[kind] = value }

        val result = DownloadedLyricsBundle(
            lyric = values[LyricKind.ORIGINAL]?.first ?: referenced.lyric,
            translatedLyric = values[LyricKind.TRANSLATED]?.first
                ?: referenced.translatedLyric,
            romanizedLyric = values[LyricKind.ROMANIZED]?.first
                ?: referenced.romanizedLyric,
            hasOriginalSidecar = values[LyricKind.ORIGINAL]?.second == true,
            hasTranslatedSidecar = values[LyricKind.TRANSLATED]?.second == true,
            hasRomanizedSidecar = values[LyricKind.ROMANIZED]?.second == true
        )
        val elapsedMs = elapsedMillisSince(startedAtNs)
        if (elapsedMs >= FAST_LYRICS_SLOW_LOG_MS) {
            NPLogger.d(
                "ManagedDownloadLyricsPerf",
                "fast lyric read elapsed=${elapsedMs}ms, root=${root::class.simpleName}, " +
                    "metadata=${metadata != null}, original=${result.hasOriginalSidecar}, " +
                    "translated=${result.hasTranslatedSidecar}, " +
                    "romanized=${result.hasRomanizedSidecar}, song=${song.name}"
            )
        }
        if (
            root is RootHandle.TreeRoot &&
                metadata == null &&
                !result.hasOriginalSidecar &&
                !result.hasTranslatedSidecar &&
                !result.hasRomanizedSidecar
        ) {
            NPLogger.d(
                "ManagedDownloadLyricsPerf",
                "fast lyric miss root=${root.tree.uri}, audio=$audioName, " +
                    "candidates=${candidateBaseNames.size}, source=${song.mediaUri}"
            )
            // 冷启动没有元信息引用时只显示已有字段, 完整目录索引放到后台
            snapshotWarmupOperations.scheduleSnapshotWarmup(context)
        }
        return result
    }
}

internal fun managedDownloadTreeUri(rawReference: String?): Uri? {
    return managedDownloadTreeReference(rawReference)
        ?.let { treeReference -> runCatching { treeReference.toUri() }.getOrNull() }
}

internal fun managedDownloadTreeReference(rawReference: String?): String? {
    return managedDownloadTreeReferenceImpl(rawReference)
}

internal fun resolveLyricsBundleFromReferences(
    metadata: DownloadedAudioMetadata?,
    originalReference: String?,
    translatedReference: String?,
    romanizedReference: String?,
    readText: (String) -> String?
): DownloadedLyricsBundle {
    return resolveLyricsBundleFromReferencesImpl(metadata, originalReference, translatedReference, romanizedReference, readText)
}

internal fun buildLyricCandidateNames(
    songId: Long?,
    candidateBaseNames: List<String>,
    translated: Boolean
): List<String> {
    return buildLyricCandidateNamesImpl(songId, candidateBaseNames, translated)
}

internal fun buildLyricCandidateNames(
    songId: Long?,
    candidateBaseNames: List<String>,
    kind: LyricKind
): List<String> {
    return buildLyricCandidateNamesImpl(songId, candidateBaseNames, kind)
}

internal fun managedDownloadTreeReferenceImpl(rawReference: String?): String? {
    val rawUri = rawReference?.trim()?.takeIf(String::isNotBlank) ?: return null
    val schemeEnd = rawUri.indexOf("://")
    if (schemeEnd <= 0 || !rawUri.regionMatches(0, "content", 0, schemeEnd, true)) {
        return null
    }
    val authorityStart = schemeEnd + 3
    val authorityEnd = rawUri.indexOf('/', authorityStart)
        .takeIf { it >= 0 }
        ?: rawUri.length
    if (authorityEnd <= authorityStart) {
        return null
    }
    val treeMarkerStart = rawUri.indexOf("/tree/", authorityStart, ignoreCase = true)
    if (treeMarkerStart >= 0) {
        val documentMarkerStart = rawUri.indexOf(
            "/document/",
            treeMarkerStart,
            ignoreCase = true
        )
        val treeEnd = if (documentMarkerStart >= 0) {
            documentMarkerStart
        } else {
            rawUri.length
        }
        val treeReference = rawUri.substring(0, treeEnd).trimEnd('/')
        val treeDocumentId = treeReference
            .substring(treeMarkerStart + "/tree/".length)
            .takeIf(String::isNotBlank)
            ?: return null
        val authority = rawUri.substring(authorityStart, authorityEnd)
            .takeIf(String::isNotBlank)
            ?: return null
        return "content://$authority/tree/$treeDocumentId"
    }

    val sourceUri = runCatching { rawUri.toUri() }.getOrNull() ?: return null
    val treeSegmentIndex = sourceUri.pathSegments.indexOfFirst { segment ->
        segment.equals("tree", ignoreCase = true)
    }
    val treeDocumentId = sourceUri.pathSegments
        .getOrNull(treeSegmentIndex.takeIf { it >= 0 }?.plus(1) ?: -1)
        ?.takeIf(String::isNotBlank)
        ?: runCatching { DocumentsContract.getTreeDocumentId(sourceUri) }
            .getOrNull()
            ?.takeIf(String::isNotBlank)
        ?: return null
    return "${sourceUri.scheme}://${sourceUri.authority}/tree/$treeDocumentId"
}

internal fun resolveLyricsBundleFromReferencesImpl(
    metadata: DownloadedAudioMetadata?,
    originalReference: String?,
    translatedReference: String?,
    romanizedReference: String?,
    readText: (String) -> String?
): DownloadedLyricsBundle {
    fun read(reference: String?): Pair<String?, Boolean> {
        val normalized = reference?.takeIf(String::isNotBlank)
            ?: return null to false
        val content = try {
            readText(normalized)
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.fallback(TAG, "读取歌词文件失败，按没有歌词处理: reference=$normalized", error)
            null
        }
        return content to (content != null)
    }

    val original = read(originalReference)
    val translated = read(translatedReference)
    val romanized = read(romanizedReference)
    return DownloadedLyricsBundle(
        lyric = original.first ?: metadata?.matchedLyric ?: metadata?.originalLyric,
        translatedLyric = translated.first
            ?: metadata?.matchedTranslatedLyric
            ?: metadata?.originalTranslatedLyric,
        romanizedLyric = romanized.first
            ?: metadata?.matchedRomanizedLyric
            ?: metadata?.originalRomanizedLyric,
        hasOriginalSidecar = original.second,
        hasTranslatedSidecar = translated.second,
        hasRomanizedSidecar = romanized.second
    )
}

internal fun buildLyricCandidateNamesImpl(
    songId: Long?,
    candidateBaseNames: List<String>,
    translated: Boolean
): List<String> {
    return ManagedDownloadStorageNaming.buildLyricCandidateNames(
        songId = songId,
        candidateBaseNames = candidateBaseNames,
        translated = translated
    )
}

internal fun buildLyricCandidateNamesImpl(
    songId: Long?,
    candidateBaseNames: List<String>,
    kind: LyricKind
): List<String> {
    return ManagedDownloadStorageNaming.buildLyricCandidateNames(
        songId = songId,
        candidateBaseNames = candidateBaseNames,
        kind = when (kind) {
            LyricKind.ORIGINAL -> ManagedDownloadStorageNaming.LyricKind.ORIGINAL
            LyricKind.TRANSLATED -> ManagedDownloadStorageNaming.LyricKind.TRANSLATED
            LyricKind.ROMANIZED -> ManagedDownloadStorageNaming.LyricKind.ROMANIZED
        }
    )
}

internal fun hasCompleteLyricsSidecars(bundle: DownloadedLyricsBundle): Boolean {
    return bundle.hasOriginalSidecar &&
        bundle.hasTranslatedSidecar &&
        bundle.hasRomanizedSidecar
}

internal fun mergeLyricsBundles(
    preferred: DownloadedLyricsBundle,
    fallback: DownloadedLyricsBundle
): DownloadedLyricsBundle {
    fun selectValue(
        preferredValue: String?,
        preferredHasSidecar: Boolean,
        fallbackValue: String?,
        fallbackHasSidecar: Boolean
    ): String? {
        return when {
            preferredHasSidecar -> preferredValue
            fallbackHasSidecar -> fallbackValue
            else -> preferredValue ?: fallbackValue
        }
    }

    return DownloadedLyricsBundle(
        lyric = selectValue(
            preferredValue = preferred.lyric,
            preferredHasSidecar = preferred.hasOriginalSidecar,
            fallbackValue = fallback.lyric,
            fallbackHasSidecar = fallback.hasOriginalSidecar
        ),
        translatedLyric = selectValue(
            preferredValue = preferred.translatedLyric,
            preferredHasSidecar = preferred.hasTranslatedSidecar,
            fallbackValue = fallback.translatedLyric,
            fallbackHasSidecar = fallback.hasTranslatedSidecar
        ),
        romanizedLyric = selectValue(
            preferredValue = preferred.romanizedLyric,
            preferredHasSidecar = preferred.hasRomanizedSidecar,
            fallbackValue = fallback.romanizedLyric,
            fallbackHasSidecar = fallback.hasRomanizedSidecar
        ),
        hasOriginalSidecar = preferred.hasOriginalSidecar || fallback.hasOriginalSidecar,
        hasTranslatedSidecar =
            preferred.hasTranslatedSidecar || fallback.hasTranslatedSidecar,
        hasRomanizedSidecar = preferred.hasRomanizedSidecar || fallback.hasRomanizedSidecar
    )
}

internal fun hasManagedLocalReference(song: SongItem): Boolean {
    return song.localFilePath?.isNotBlank() == true ||
        song.mediaUri?.startsWith("/", ignoreCase = false) == true ||
        song.mediaUri?.startsWith("file:", ignoreCase = true) == true ||
        song.mediaUri?.startsWith("content:", ignoreCase = true) == true
}

internal fun resolveSourceTreeRootFast(
    context: Context,
    song: SongItem
): RootHandle.TreeRoot? {
    val references = listOfNotNull(song.mediaUri, song.localFilePath)
    val directTreeUri = references.firstNotNullOfOrNull(::managedDownloadTreeUri)
    val treeUri = directTreeUri ?: inferLegacyDownloadTreeUri(context, references)
        ?: return null
    val tree = try {
        DocumentFile.fromTreeUri(context, treeUri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    } ?: return null
    return tree.takeIf { it.isDirectory }?.let(RootHandle::TreeRoot)
}

internal fun inferLegacyDownloadTreeUri(
    context: Context,
    references: Collection<String>
): Uri? {
    val hasLegacyPath = references.any(::isLegacyDownloadReference)
    val hasLegacyMediaStoreReference = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val mediaStoreReferences = references.asSequence()
            .filter { it.startsWith("content://", ignoreCase = true) }
            .mapNotNull { runCatching { it.toUri() }.getOrNull() }
            .filter { it.authority.equals("media", ignoreCase = true) }
            .toList()
        mediaStoreReferences.isNotEmpty() && isMediaStoreSongWithinManagedRoot(
            context = context,
            songReferences = mediaStoreReferences,
            treeDocumentId = null
        )
    } else {
        false
    }
    if (!hasLegacyPath && !hasLegacyMediaStoreReference) {
        return null
    }
    return context.contentResolver.persistedUriPermissions
        .asSequence()
        .filter { permission ->
            permission.isReadPermission &&
                DocumentsContract.isTreeUri(permission.uri) &&
                permission.uri.authority == "com.android.externalstorage.documents"
        }
        .map { permission -> permission.uri }
        .firstOrNull { uri ->
            runCatching { DocumentsContract.getTreeDocumentId(uri) }
                .getOrNull() == "primary:neriplayer-download"
        }
}

internal fun isLegacyDownloadReference(reference: String): Boolean {
    val raw = reference.trim()
    val path = when {
        raw.startsWith("/") -> raw
        raw.startsWith("file:", ignoreCase = true) -> {
            runCatching { raw.toUri().path }.getOrNull()
        }
        else -> null
    } ?: return false
    return isPathInside(path, LEGACY_DOWNLOAD_ROOT_PATH)
}

internal fun isPathInside(path: String, root: String): Boolean {
    val normalizedPath = path.trimEnd('/')
    val normalizedRoot = root.trimEnd('/')
    return normalizedPath == normalizedRoot || normalizedPath.startsWith("$normalizedRoot/")
}
