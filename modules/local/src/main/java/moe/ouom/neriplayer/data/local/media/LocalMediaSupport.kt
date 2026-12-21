/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.data.local.media/LocalMediaSupport
 * Updated: 2026/3/23
 */

package moe.ouom.neriplayer.data.local.media

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import com.kyant.taglib.PropertyMap
import java.io.File
import moe.ouom.neriplayer.data.local.media.cover.CoverLookupCache
import moe.ouom.neriplayer.data.local.media.cover.DirectoryFileIndexCache
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverCache
import moe.ouom.neriplayer.data.local.media.cover.FileCoverLookup
import moe.ouom.neriplayer.data.local.media.cover.LocalCoverResolver
import moe.ouom.neriplayer.data.local.media.document.DocumentChild
import moe.ouom.neriplayer.data.local.media.document.DocumentTree
import moe.ouom.neriplayer.data.local.media.document.DocumentTreeCache
import moe.ouom.neriplayer.data.local.media.document.LocalAssetCacheInvalidation
import moe.ouom.neriplayer.data.local.media.inspection.LocalMediaScanner
import moe.ouom.neriplayer.data.local.media.inspection.inspectQuickImpl
import moe.ouom.neriplayer.data.local.media.inspection.queryContentInfo
import moe.ouom.neriplayer.data.local.media.inspection.resolveDurationFastImpl
import moe.ouom.neriplayer.data.local.media.inspection.resolveMediaStoreDurationsFastImpl
import moe.ouom.neriplayer.data.local.media.inspection.toSongItemImpl
import moe.ouom.neriplayer.data.local.media.lyrics.LocalLyricsReader
import moe.ouom.neriplayer.data.local.media.lyrics.LyricsInspectionLog
import moe.ouom.neriplayer.data.local.media.lyrics.LyricsLookupCache
import moe.ouom.neriplayer.data.local.media.lyrics.inspectEmbeddedLyricsImpl
import moe.ouom.neriplayer.data.local.media.metadata.DocumentSidecarWriter
import moe.ouom.neriplayer.data.local.media.metadata.EditableMediaTargets
import moe.ouom.neriplayer.data.local.media.metadata.LocalMediaCompanionTransaction
import moe.ouom.neriplayer.data.local.media.metadata.LocalSidecarWriter
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.sidecar.localCoverSidecarNameImpl
import moe.ouom.neriplayer.data.local.media.sidecar.parseLocalMetadataSidecarImpl
import moe.ouom.neriplayer.data.local.media.tags.ContainerMetadata
import moe.ouom.neriplayer.data.local.media.tags.EditableMetadataWriter
import moe.ouom.neriplayer.data.local.media.tags.EmbeddedMetadataPropertyPlan
import moe.ouom.neriplayer.data.local.media.tags.EmbeddedTagTransaction
import moe.ouom.neriplayer.data.local.media.tags.hasExpectedPropertyMapValuesImpl
import moe.ouom.neriplayer.data.local.media.tags.parseId3FileMetadataImpl
import moe.ouom.neriplayer.data.local.media.tags.parseWaveMetadataImpl
import moe.ouom.neriplayer.data.local.media.tags.readTextContentImpl
import moe.ouom.neriplayer.data.local.media.tags.readTextFileImpl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.data.model.local.LocalMediaDetails
// 使用别名避免门面方法递归调用自身
import moe.ouom.neriplayer.data.local.media.cover.mediaStoreAlbumArtUri as localMediaStoreAlbumArtUri
// 使用别名避免门面方法递归调用自身
import moe.ouom.neriplayer.data.local.media.document.documentParentCacheKey as localDocumentParentCacheKey
// 使用别名避免门面方法递归调用自身
import moe.ouom.neriplayer.data.local.media.downloadDirectory as localDownloadDirectory
// 使用别名避免门面方法递归调用自身
import moe.ouom.neriplayer.data.local.media.inspection.resolveLocalFile as localResolveLocalFile
// 使用别名避免门面方法递归调用自身
import moe.ouom.neriplayer.data.local.media.prepareShareableFile as localPrepareShareableFile
// 使用别名避免门面方法递归调用自身
import moe.ouom.neriplayer.data.local.media.sidecar.resolveCachedEditableMetadataReference as localResolveCachedEditableMetadataReference
// 使用别名避免门面方法递归调用自身
import moe.ouom.neriplayer.data.local.media.sidecar.selectCachedEditableMetadataReference as localSelectCachedEditableMetadataReference

object LocalMediaSupport {
    private val documentCache = DocumentTreeCache()
    private val directoryIndex = DirectoryFileIndexCache()
    private val embeddedCoverCache = EmbeddedCoverCache()
    private val lyricsCache = LyricsLookupCache()
    private val lyricsLog = LyricsInspectionLog()
    private val documentTree = DocumentTree(documentCache)
    private val coverCache = CoverLookupCache(embeddedCoverCache)
    private val fileCoverLookup = FileCoverLookup(coverCache, directoryIndex)
    private val cacheInvalidation = LocalAssetCacheInvalidation(coverCache, directoryIndex, documentCache, lyricsCache)
    private val editableTargets = EditableMediaTargets(documentTree)
    private val embeddedTags = EmbeddedTagTransaction(coverCache)
    private val sidecarLookup = ContentSidecarLookup(documentTree, documentCache, fileCoverLookup, embeddedCoverCache)
    private val coverResolver = LocalCoverResolver(sidecarLookup, coverCache, documentCache, embeddedCoverCache)
    private val lyricsReader = LocalLyricsReader(sidecarLookup, cacheInvalidation, lyricsLog, lyricsCache)
    private val documentSidecarWriter = DocumentSidecarWriter(sidecarLookup, documentTree, documentCache, cacheInvalidation)
    private val scanner = LocalMediaScanner(sidecarLookup, embeddedCoverCache, coverResolver)
    private val sidecarWriter = LocalSidecarWriter(
        sidecarLookup,
        documentSidecarWriter,
        documentTree,
        editableTargets,
        fileCoverLookup,
        cacheInvalidation
    )
    private val metadataWriter = EditableMetadataWriter(
        sidecarLookup,
        documentSidecarWriter,
        editableTargets,
        embeddedTags,
        cacheInvalidation,
        sidecarWriter
    )

    internal fun clearCoverLookupCache() = cacheInvalidation.clearCoverLookupCache()
    internal fun embeddedCoverFileAccessMonitor(): Any = embeddedCoverCache.fileAccessMonitor()
    internal fun isEmbeddedCoverInUse(file: File): Boolean = embeddedCoverCache.isEmbeddedCoverInUse(file)
    internal fun retainEmbeddedCoverReference(context: Context, reference: String?): String? =
        embeddedCoverCache.retainEmbeddedCoverReference(context, reference)
    internal fun retainEmbeddedSongCovers(context: Context, song: SongItem): SongItem =
        embeddedCoverCache.retainEmbeddedSongCovers(context, song)
    internal fun inspectLyricsForScan(context: Context, uri: Uri): LocalLyricsScanMetadata = scanner.inspectLyricsForScan(context, uri)
    internal fun copyNearbyLyricSidecars(context: Context, sourceUri: Uri, sourceDisplayName: String, targetFile: File) =
        sidecarLookup.copyNearbyLyricSidecars(context, sourceUri, sourceDisplayName, targetFile)

    @VisibleForTesting
    internal fun cacheDocumentChildrenForTest(baseUri: Uri, parentDocumentId: String, children: List<DocumentChild>) =
        documentCache.cacheDocumentChildren(baseUri, parentDocumentId, children)

    fun inspect(context: Context, song: SongItem): LocalMediaDetails? = scanner.inspect(context, song)

    fun inspectMetadataOnly(
        context: Context,
        song: SongItem,
        resolveCoverFallback: Boolean = true
    ): LocalMediaDetails? = scanner.inspectMetadataOnly(context, song, resolveCoverFallback)

    suspend fun writeEditableMetadata(
        context: Context,
        song: SongItem,
        coverReference: String? = song.customCoverUrl,
        writeCover: Boolean = coverReference != null,
        writeLyrics: Boolean = false,
        embeddedPropertyMapOverride: PropertyMap? = null,
        requiredEmbeddedPropertyKeys: Set<String> = emptySet(),
        persistCompanionSidecars: Boolean = true,
        embeddedPropertyPlanFactory: ((PropertyMap) -> EmbeddedMetadataPropertyPlan)? = null,
        /** false 时只回写歌词和封面，文件里的标题、艺人保持原样 */
        writeSongInfo: Boolean = true
    ): LocalMediaMetadataWriteOutcome =
        metadataWriter.writeEditableMetadata(context, song, coverReference, writeCover, writeLyrics, embeddedPropertyMapOverride, requiredEmbeddedPropertyKeys, persistCompanionSidecars, embeddedPropertyPlanFactory, writeSongInfo)

    suspend fun writeLocalLyricsSidecars(
        context: Context,
        song: SongItem,
        persistMetadata: Boolean = false
    ): Boolean = sidecarWriter.writeLocalLyricsSidecars(context, song, persistMetadata)

    suspend fun writeLocalMetadataSidecar(
        context: Context,
        song: SongItem,
        writeLyrics: Boolean = false,
        coverReference: String? = null,
        clearCoverReference: Boolean = false, writeSongInfo: Boolean = true
    ): Boolean = sidecarWriter.writeLocalMetadataSidecar(context, song, writeLyrics, coverReference, clearCoverReference, writeSongInfo)

    /**
     * 检查歌词侧载是否被外部删除，编辑器保存时需要据此重建文件
     */
    fun needsLyricSidecarRepair(context: Context, song: SongItem): Boolean =
        lyricsReader.needsLyricSidecarRepair(context, song)

    suspend fun writeLocalCoverSidecar(
        context: Context,
        song: SongItem,
        coverReference: String?,
        writeCover: Boolean,
        stableIdentityKey: String? = null
    ): Boolean = sidecarWriter.writeLocalCoverSidecar(context, song, coverReference, writeCover, stableIdentityKey)

    /**
     * 只读取歌词相关字段，避免歌词首屏触发 TagLib、封面和音频轨道解析
     */
    fun inspectLyricsFast(
        song: SongItem,
        includeStoredFallback: Boolean = true
    ): LocalLyricsScanMetadata = lyricsReader.inspectLyricsFast(song, includeStoredFallback)

    fun inspectLyricsFast(
        context: Context?,
        song: SongItem,
        includeStoredFallback: Boolean = true,
        includeEmbeddedFallback: Boolean = context != null,
        knownSidecarReferences: LocalKnownSidecarReferences? = null,
        forceRefresh: Boolean = false
    ): LocalLyricsScanMetadata =
        lyricsReader.inspectLyricsFast(context, song, includeStoredFallback, includeEmbeddedFallback, knownSidecarReferences, forceRefresh)

    fun inspectEmbeddedLyrics(
        context: Context,
        song: SongItem
    ): LocalLyricsScanMetadata? = inspectEmbeddedLyricsImpl(context, song)

    fun clearLyricsLookupCache() = cacheInvalidation.clearLyricsLookupCache()

    fun invalidateSongAssetCaches(song: SongItem) = cacheInvalidation.invalidateSongAssetCaches(song)

    fun invalidateSafReadCaches() = documentCache.invalidateSafReadCaches()

    fun resolveLocalFile(context: Context, uri: Uri): File? = localResolveLocalFile(context, uri)

    fun mediaStoreDisplayName(context: Context, uri: Uri): String? {
        if (!isMediaStoreUri(uri)) return null
        return queryContentInfo(context, uri).displayName?.takeIf {
            it.isNotBlank() && it != "." && it != ".." && '/' !in it && '\\' !in it
        }
    }

    fun inspectQuick(
        context: Context,
        uri: Uri,
        includeAudioTrackInfo: Boolean = false
    ): LocalMediaDetails = inspectQuickImpl(context, uri, includeAudioTrackInfo)

    /**
     * 只读取 Provider 或音频轨头暴露的时长
     */
    fun resolveDurationFast(context: Context, uri: Uri): Long = resolveDurationFastImpl(context, uri)

    fun resolveMediaStoreDurationsFast(
        context: Context,
        sources: List<Uri>
    ): Map<String, Long> = resolveMediaStoreDurationsFastImpl(context, sources)

    fun inspectMetadataOnly(
        context: Context,
        uri: Uri,
        resolveCoverFallback: Boolean = true
    ): LocalMediaDetails = scanner.inspectMetadataOnly(context, uri, resolveCoverFallback)

    fun resolveCoverUri(context: Context, song: SongItem): String? = coverResolver.resolveCoverUri(context, song)

    /**
     * 只查找本地 Covers 或同目录封面，不打开音频解析内嵌图片
     */
    fun resolveNearbyCoverUri(context: Context, song: SongItem): String? = coverResolver.resolveNearbyCoverUri(context, song)

    /**
     * MediaStore 条目仅复用自身已经提取的内嵌图片，不使用共享专辑封面
     */
    fun peekMediaStoreAlbumArtUri(context: Context, song: SongItem): String? = coverResolver.peekMediaStoreAlbumArtUri(context, song)

    fun peekMediaStoreAlbumArtUri(context: Context, source: Uri): String? = coverResolver.peekMediaStoreAlbumArtUri(context, source)

    fun mediaStoreAlbumArtUri(albumId: Long): String = localMediaStoreAlbumArtUri(albumId)

    /**
     * 列表恢复时只检查已经生成的缩略图, 避免重新打开音频并解析内嵌图片
     */
    fun peekCachedEmbeddedCoverUri(context: Context, song: SongItem): String? = coverResolver.peekCachedEmbeddedCoverUri(context, song)

    fun peekCachedEmbeddedCoverUri(context: Context, source: Uri): String? = coverResolver.peekCachedEmbeddedCoverUri(context, source)

    fun resolveCoverUri(context: Context, uri: Uri): String? = coverResolver.resolveCoverUri(context, uri)

    fun inspect(context: Context, uri: Uri): LocalMediaDetails = scanner.inspect(context, uri)

    fun toSongItem(details: LocalMediaDetails): SongItem = toSongItemImpl(details)

    suspend fun shareSongFile(context: Context, song: SongItem): Boolean = shareSongFileImpl(context, song)

    fun downloadDirectory(context: Context): File = localDownloadDirectory(context)

    // 优先直接分享受控目录中的文件，无法直出时再复制到缓存 staging 后分享
    fun prepareShareableFile(context: Context, sourceFile: File): File = localPrepareShareableFile(context, sourceFile)

    fun readTextContent(context: Context, reference: String): String? = readTextContentImpl(context, reference)

    fun readTextFile(file: File): String? = readTextFileImpl(file)

    fun readLocalMetadataSidecarFast(
        context: Context,
        song: SongItem,
        metadataReference: String? = null
    ): LocalMetadataSidecar? = sidecarLookup.readLocalMetadataSidecarFast(context, song, metadataReference)

    fun parseLocalMetadataSidecar(
        reference: String,
        raw: String
    ): LocalMetadataSidecar? = parseLocalMetadataSidecarImpl(reference, raw)

    fun hasExpectedPropertyMapValues(
        actual: PropertyMap,
        expected: PropertyMap,
        requiredKeys: Set<String>
    ): Boolean = hasExpectedPropertyMapValuesImpl(actual, expected, requiredKeys)

    fun parseId3FileMetadata(file: File): ContainerMetadata? = parseId3FileMetadataImpl(file)

    fun parseWaveMetadata(file: File): ContainerMetadata? = parseWaveMetadataImpl(file)

    fun localCoverSidecarName(
        baseName: String,
        extension: String,
        stableIdentityKey: String?
    ): String = localCoverSidecarNameImpl(baseName, extension, stableIdentityKey)

    fun findNearbyCover(file: File?): File? = fileCoverLookup.findNearbyCover(file)

    fun queryDocumentChildrenForMutation(
        context: Context,
        baseUri: Uri,
        parentDocumentId: String?
    ): List<DocumentChild>? = documentTree.queryDocumentChildrenForMutation(context, baseUri, parentDocumentId)

    fun writeLocalLyricsMetadata(
        context: Context,
        sourceUri: Uri,
        file: File?,
        displayName: String,
        song: SongItem,
        knownReference: String? = null,
        writeFullMetadata: Boolean = false,
        writeLyricFields: Boolean = true,
        coverReference: String? = null,
        clearCoverReference: Boolean = false,
        companionTransaction: LocalMediaCompanionTransaction? = null,
        parentChildrenForMutation: List<DocumentChild>? = null,
        useVerifiedExistingReference: Boolean = false
    ): Boolean =
        documentSidecarWriter.writeLocalLyricsMetadata(context, sourceUri, file, displayName, song, knownReference, writeFullMetadata, writeLyricFields, coverReference, clearCoverReference, companionTransaction, parentChildrenForMutation, useVerifiedExistingReference)

    fun resolveLocalDocumentNavigation(
        context: Context,
        uri: Uri
    ): LocalDocumentNavigation? = documentTree.resolveLocalDocumentNavigation(context, uri)

    fun selectCachedEditableMetadataReference(
        snapshot: DownloadLibrarySnapshot?,
        sourceReference: String,
        displayName: String
    ): String? = localSelectCachedEditableMetadataReference(snapshot, sourceReference, displayName)

    fun resolveCachedEditableMetadataReference(
        context: Context,
        sourceUri: Uri,
        displayName: String
    ): String? = localResolveCachedEditableMetadataReference(context, sourceUri, displayName)

    fun invalidateDocumentChildrenCache(baseUri: Uri, parentDocumentId: String) =
        documentCache.invalidateDocumentChildrenCache(baseUri, parentDocumentId)

    fun documentParentCacheKey(baseUri: Uri, parentDocumentId: String): String = localDocumentParentCacheKey(baseUri, parentDocumentId)

    fun isStandaloneContentMetadataTarget(
        context: Context,
        sourceUri: Uri,
        localFile: File?
    ): Boolean = editableTargets.isStandaloneContentMetadataTarget(context, sourceUri, localFile)

    @VisibleForTesting
    fun expireDocumentChildrenCacheEntry(cacheKey: String) = documentCache.expireDocumentChildrenEntry(cacheKey)
}
