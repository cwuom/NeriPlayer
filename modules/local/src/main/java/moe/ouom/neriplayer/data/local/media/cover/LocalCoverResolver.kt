package moe.ouom.neriplayer.data.local.media.cover

import moe.ouom.neriplayer.data.local.media.DIRECTORY_COVER_LOOKUP_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.DIRECTORY_FILE_INDEX_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.DIRECTORY_FILE_INDEX_CACHE_TTL_MS
import moe.ouom.neriplayer.data.local.media.DIRECTORY_FILE_INDEX_MAX_CHILDREN
import moe.ouom.neriplayer.data.local.media.EDITABLE_COVER_JPEG_QUALITIES
import moe.ouom.neriplayer.data.local.media.LOCAL_COVER_LOOKUP_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.MAX_EMBEDDED_COVER_CACHE_BYTES
import moe.ouom.neriplayer.data.local.media.MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX
import moe.ouom.neriplayer.data.local.media.MEDIA_STORE_AUTHORITY
import moe.ouom.neriplayer.data.local.media.NEARBY_COVER_LOOKUP_CACHE_LIMIT
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.DocumentTreeCache
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.document.removeCacheKeys
import moe.ouom.neriplayer.data.local.media.inspection.ResolvedInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.inspection.openTagLibDescriptor
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.inspection.stableKey
import moe.ouom.neriplayer.data.local.media.isMediaStoreAuthority
import moe.ouom.neriplayer.data.local.media.isUsableCoverFile
import moe.ouom.neriplayer.data.local.media.isUsableCoverReference
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.local.media.localMediaUriCandidates
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.sidecar.coverFileNames
import moe.ouom.neriplayer.data.local.media.sidecar.coverSidecarNameMatches
import moe.ouom.neriplayer.data.local.media.sidecar.imageExtensions
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import com.kyant.taglib.TagLib
import java.io.ByteArrayOutputStream
import moe.ouom.neriplayer.data.local.media.cache.EmbeddedCoverCacheUsage
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import java.io.File
import java.util.LinkedHashMap
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey as songStableKey
import moe.ouom.neriplayer.data.model.SongItem

internal fun mediaStoreAlbumArtUri(albumId: Long): String {
    require(albumId > 0L) { "albumId must be positive" }
    return "content://$MEDIA_STORE_AUTHORITY/external/audio/albumart/$albumId"
}

internal fun nearbyCoverLookupKey(file: File, parent: File, baseName: String): String {
    return "${parent.absolutePath}|${parent.lastModified()}|${file.length()}|$baseName"
}

internal fun directoryCoverLookupKey(parent: File): String {
    return "${parent.absolutePath}|${parent.lastModified()}"
}

internal fun resolveCoverReferenceByPriorityImpl(
    sidecarReference: String?,
    embeddedReference: String?,
    fallbackReference: String? = null
): String? {
    return sequenceOf(sidecarReference, embeddedReference, fallbackReference)
        .firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotBlank) }
}

internal fun embeddedCoverCacheLookupKeysImpl(song: SongItem): List<String> {
    val localUri = song.localMediaUri()
    return listOfNotNull(
        song.localFilePath,
        localUri
            ?.takeIf { uri -> uri.scheme.equals("file", ignoreCase = true) }
            ?.path,
        song.mediaUri,
        localUri?.toString()
    )
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
}

internal fun localCoverLookupKey(uri: Uri, resolved: ResolvedInspectableLocalMedia): String {
    val file = resolved.file
    return buildString {
        append(file?.absolutePath ?: uri.toString())
        append('|')
        append(file?.length() ?: resolved.queried.sizeBytes ?: -1L)
        append('|')
        append(file?.lastModified() ?: resolved.queried.lastModifiedMs ?: -1L)
    }
}

private fun imageExtensionOf(name: String): String? {
    val dot = name.lastIndexOf('.')
    if (dot < 0) return null
    val length = name.length - dot - 1
    return imageExtensions.firstOrNull { extension ->
        extension.length == length && name.regionMatches(dot + 1, extension, 0, length, ignoreCase = true)
    }
}

internal class DirectoryFileIndexCache {
    /** 大目录只保留有界的热缓存，避免扫描歌曲越多内存和 GC 越来越高 */
    private val directoryFileIndexCache = object : LinkedHashMap<String, DirectoryFileIndex>(
        DIRECTORY_FILE_INDEX_CACHE_LIMIT,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, DirectoryFileIndex>
        ): Boolean {
            return size > DIRECTORY_FILE_INDEX_CACHE_LIMIT
        }
    }

    internal fun directoryFileIndex(directory: File): DirectoryFileIndex {
        val cacheKey = directory.absolutePath
        val directoryLastModifiedMs = directory.lastModified()
        val nowElapsedMs = SystemClock.elapsedRealtime()
        synchronized(directoryFileIndexCache) {
            directoryFileIndexCache[cacheKey]?.let { cached ->
                val fresh = cached.directoryLastModifiedMs == directoryLastModifiedMs &&
                    nowElapsedMs - cached.cachedAtElapsedMs <= DIRECTORY_FILE_INDEX_CACHE_TTL_MS
                if (fresh) return cached
            }
        }

        // 列举失败通常是暂时的权限或文件系统问题，空结果不能写进缓存
        // 先按名字筛选，避免对每首音频和每份歌词都访问文件系统
        val candidates = directory.listFiles { _, name ->
            name.equals("Covers", ignoreCase = true) || imageExtensionOf(name) != null
        } ?: return DirectoryFileIndex(
            directoryLastModifiedMs = directoryLastModifiedMs,
            cachedAtElapsedMs = nowElapsedMs,
            files = emptyList(),
            directories = emptyList()
        )
        val indexedFiles = ArrayList<File>()
        val indexedDirectories = ArrayList<File>()
        for (child in candidates) {
            if (indexedFiles.size + indexedDirectories.size >= DIRECTORY_FILE_INDEX_MAX_CHILDREN) break
            if (child.name.equals("Covers", ignoreCase = true)) {
                if (child.isDirectory) indexedDirectories += child
            } else if (child.isFile) {
                indexedFiles += child
            }
        }
        val entry = DirectoryFileIndex(
            directoryLastModifiedMs = directoryLastModifiedMs,
            cachedAtElapsedMs = nowElapsedMs,
            files = indexedFiles,
            directories = indexedDirectories
        )
        // 大目录只缓存封面候选，避免每首歌再次遍历整个目录
        synchronized(directoryFileIndexCache) {
            directoryFileIndexCache[cacheKey] = entry
        }
        return entry
    }

    fun removeKeys(predicate: (String) -> Boolean) = removeCacheKeys(directoryFileIndexCache, predicate)

    fun clear() {
        synchronized(directoryFileIndexCache) { directoryFileIndexCache.clear() }
    }

    @VisibleForTesting
    fun keys(): Set<String> = synchronized(directoryFileIndexCache) { directoryFileIndexCache.keys.toSet() }
}

internal class CoverLookupCache(
    private val embeddedCoverCache: EmbeddedCoverCache
) {
    private val localCoverLookupCache = object : LinkedHashMap<String, String?>(
        LOCAL_COVER_LOOKUP_CACHE_LIMIT,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>): Boolean {
            return size > LOCAL_COVER_LOOKUP_CACHE_LIMIT
        }
    }

    private val nearbyCoverLookupCache = object : LinkedHashMap<String, String?>(
        NEARBY_COVER_LOOKUP_CACHE_LIMIT,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>): Boolean {
            return size > NEARBY_COVER_LOOKUP_CACHE_LIMIT
        }
    }

    private val directoryCoverLookupCache = object : LinkedHashMap<String, String?>(
        DIRECTORY_COVER_LOOKUP_CACHE_LIMIT,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>): Boolean {
            return size > DIRECTORY_COVER_LOOKUP_CACHE_LIMIT
        }
    }

    internal fun cachedNearbyCover(cacheKey: String): FilePathCacheHit? {
        synchronized(nearbyCoverLookupCache) {
            return nearbyCoverLookupCache[cacheKey]?.let(::FilePathCacheHit)
        }
    }

    internal fun rememberNearbyCover(cacheKey: String, cover: File?) {
        val coverPath = cover?.absolutePath ?: return
        synchronized(nearbyCoverLookupCache) {
            nearbyCoverLookupCache[cacheKey] = coverPath
        }
    }

    internal fun cachedDirectoryCover(cacheKey: String): FilePathCacheHit? {
        synchronized(directoryCoverLookupCache) {
            return directoryCoverLookupCache[cacheKey]?.let(::FilePathCacheHit)
        }
    }

    internal fun rememberDirectoryCover(cacheKey: String, cover: File?) {
        val coverPath = cover?.absolutePath ?: return
        synchronized(directoryCoverLookupCache) {
            directoryCoverLookupCache[cacheKey] = coverPath
        }
    }

    internal fun cachedLocalCoverLookup(
        context: Context,
        cacheKey: String
    ): LocalCoverCacheHit? {
        val coverUri = synchronized(localCoverLookupCache) {
            if (!localCoverLookupCache.containsKey(cacheKey)) return null
            localCoverLookupCache[cacheKey]
        }
        if (coverUri == null) {
            // 没有封面时不保留负缓存，避免后续写入或恢复元信息后永远跳过重试
            synchronized(localCoverLookupCache) {
                localCoverLookupCache.remove(cacheKey)
            }
            return null
        }
        if (!isUsableCoverReference(context, coverUri, embeddedCoverCache)) {
            synchronized(localCoverLookupCache) {
                if (localCoverLookupCache[cacheKey] == coverUri) {
                    localCoverLookupCache.remove(cacheKey)
                }
            }
            return null
        }
        return embeddedCoverCache.retainEmbeddedCoverReference(context, coverUri)?.let(::LocalCoverCacheHit)
    }

    internal fun rememberLocalCoverLookup(cacheKey: String, coverUri: String?) {
        val normalizedCoverUri = coverUri
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        synchronized(localCoverLookupCache) {
            localCoverLookupCache[cacheKey] = normalizedCoverUri
        }
    }

    internal fun invalidateLocalCoverLookupCache(
        context: Context,
        uri: Uri,
        resolved: ResolvedInspectableLocalMedia?
    ) {
        val prefixes = listOfNotNull(resolved?.file?.absolutePath, uri.toString()).map { "$it|" }
        synchronized(localCoverLookupCache) {
            localCoverLookupCache.keys.removeAll { key -> prefixes.any(key::startsWith) }
        }
        embeddedCoverCacheKeys(uri.toString(), resolved?.resolvedPath).forEach { cacheKey ->
            embeddedCoverCache.deleteEmbeddedCoverCache(context, cacheKey)
        }
    }

    fun removeLocalKeys(predicate: (String) -> Boolean) = removeCacheKeys(localCoverLookupCache, predicate)
    fun removeNearbyKeys(predicate: (String) -> Boolean) = removeCacheKeys(nearbyCoverLookupCache, predicate)
    fun removeDirectoryKeys(predicate: (String) -> Boolean) = removeCacheKeys(directoryCoverLookupCache, predicate)

    fun clear() {
        synchronized(localCoverLookupCache) { localCoverLookupCache.clear() }
        synchronized(nearbyCoverLookupCache) { nearbyCoverLookupCache.clear() }
        synchronized(directoryCoverLookupCache) { directoryCoverLookupCache.clear() }
    }

    @VisibleForTesting
    fun localEntries(): Map<String, String?> = synchronized(localCoverLookupCache) { LinkedHashMap(localCoverLookupCache) }

    @VisibleForTesting
    fun directoryKeys(): Set<String> = synchronized(directoryCoverLookupCache) { directoryCoverLookupCache.keys.toSet() }
}

internal class FileCoverLookup(
    private val coverCache: CoverLookupCache,
    private val directoryIndex: DirectoryFileIndexCache
) {
    internal fun findNearbyCoverUncached(parent: File, baseName: String): File? {
        findCoverSidecarInDirectory(parent, baseName)?.let { return it }

        val coverDir = findCoversDirectory(parent)
        if (coverDir != null) {
            findCoverSidecarInDirectory(coverDir, baseName)?.let { return it }
        }

        findDirectoryCover(parent)?.let { return it }

        return null
    }

    internal fun findCoverSidecarInDirectory(directory: File, baseName: String): File? {
        // 常用封面名先直接探测，避免大目录里每首歌都触发一次完整遍历
        imageExtensions.forEach { extension ->
            File(directory, "$baseName.$extension")
                .takeIf(File::isFile)
                ?.let { return it }
        }
        val children = directoryIndex.directoryFileIndex(directory).files
        return children.asSequence()
            .filter { child ->
                val name = child.name
                val extension = imageExtensionOf(name) ?: return@filter false
                coverSidecarNameMatches(name, baseName, extension) && child.isFile
            }
            .minByOrNull { child -> child.name }
            ?.takeIf(File::isFile)
    }

    internal fun findCoversDirectory(parent: File): File? {
        val canonical = File(parent, "Covers")
        if (canonical.isDirectory) return canonical
        // 大小写目录名都兼容，刚创建的旁车目录可以马上被发现
        File(parent, "covers").takeIf(File::isDirectory)?.let { return it }
        return directoryIndex.directoryFileIndex(parent).directories.firstOrNull { child ->
            child.isDirectory && child.name.equals("Covers", ignoreCase = true)
        }
    }

    internal fun findDirectoryCover(parent: File): File? {
        val cacheKey = directoryCoverLookupKey(parent)
        coverCache.cachedDirectoryCover(cacheKey)?.let { hit ->
            return hit.path?.let(::File)?.takeIf { it.exists() }
        }

        val cover = coverFileNames.firstNotNullOfOrNull { candidate ->
            imageExtensions.firstNotNullOfOrNull { ext ->
                File(parent, "$candidate.$ext").takeIf { it.exists() }
            }
        }
        coverCache.rememberDirectoryCover(cacheKey, cover)
        return cover
    }

    internal fun findNearbyCover(file: File?): File? {
        val actualFile = file ?: return null
        val parent = actualFile.parentFile ?: return null
        val baseName = actualFile.nameWithoutExtension
        val cacheKey = nearbyCoverLookupKey(actualFile, parent, baseName)
        coverCache.cachedNearbyCover(cacheKey)?.let { hit ->
            return hit.path?.let(::File)?.takeIf { it.exists() }
        }

        val cover = findNearbyCoverUncached(parent, baseName)
        coverCache.rememberNearbyCover(cacheKey, cover)
        return cover
    }
}

internal class LocalCoverResolver(
    private val sidecarLookup: ContentSidecarLookup,
    private val coverCache: CoverLookupCache,
    private val documentCache: DocumentTreeCache,
    private val embeddedCoverCache: EmbeddedCoverCache
) {
    /**
     * MediaStore 条目仅复用自身已经提取的内嵌图片，不使用共享专辑封面
     */
    internal fun peekMediaStoreAlbumArtUri(context: Context, song: SongItem): String? {
        val source = song.localMediaUri() ?: return null
        return peekMediaStoreAlbumArtUri(context, source)
    }

    /**
     * 列表恢复时只检查已经生成的缩略图, 避免重新打开音频并解析内嵌图片
     */
    internal fun peekCachedEmbeddedCoverUri(context: Context, song: SongItem): String? {
        return embeddedCoverCacheLookupKeysImpl(song)
            .asSequence()
            .flatMap { key -> sequenceOf(key, "$key#taglib") }
            .firstNotNullOfOrNull { key -> embeddedCoverCache.findCachedEmbeddedCover(context, key) }
    }

    internal fun resolveCoverUri(context: Context, song: SongItem): String? {
        return song.localMediaUriCandidates(context)
            .asSequence()
            .mapNotNull { candidate -> resolveCoverUri(context, candidate) }
            .map(String::trim)
            .filter(String::isNotEmpty)
            .firstOrNull { isUsableCoverReference(context, it, embeddedCoverCache) }
    }

    internal fun resolveNearbyCoverUri(context: Context, song: SongItem): String? {
        return try {
            resolveNearbyCoverUriInternal(context, song)
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            documentCache.invalidateSafReadCaches()
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "SAF 封面只读探测失败，降级为空: song=${song.songStableKey()}, " +
                    "message=${error.message}"
            )
            null
        } catch (error: Exception) {
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "本地封面只读探测失败，降级为空: song=${song.songStableKey()}, " +
                    "type=${error::class.simpleName}, message=${error.message}"
            )
            null
        }
    }

    internal fun peekMediaStoreAlbumArtUri(context: Context, source: Uri): String? {
        if (!isMediaStoreAuthority(source.authority)) {
            return null
        }
        // 保留调用入口，只返回这首音频已经提取的图片，避免共享专辑封面串到其它歌
        return peekCachedEmbeddedCoverUri(context, source)
    }

    internal fun peekCachedEmbeddedCoverUri(context: Context, source: Uri): String? {
        return listOfNotNull(source.toString(), source.path)
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .asSequence()
            .flatMap { key -> sequenceOf(key, "$key#taglib") }
            .firstNotNullOfOrNull { key -> embeddedCoverCache.findCachedEmbeddedCover(context, key) }
    }

    internal fun resolveCoverUri(context: Context, uri: Uri): String? {
        return try {
            val resolved = runCatching {
                resolveInspectableLocalMedia(
                    context = context,
                    uri = uri,
                    allowDescriptorFallback = true
                )
            }.getOrElse {
                NPLogger.w(LOCAL_MEDIA_TAG, "resolve cover source failed for $uri: ${it.message}")
                return null
            }
            val cacheKey = localCoverLookupKey(uri, resolved)
            coverCache.cachedLocalCoverLookup(context, cacheKey)?.let { cached ->
                cached.coverUri?.let { return it }

                // 不要缓存空的邻近封面结果，用户可以在不重启应用的情况下补入同目录封面
                sidecarLookup.findNearbyCoverReference(
                    context = context,
                    uri = uri,
                    file = resolved.file,
                    displayName = resolved.displayName
                )?.takeIf { isUsableCoverReference(context, it, embeddedCoverCache) }?.let { nearbyCover ->
                    coverCache.rememberLocalCoverLookup(cacheKey, nearbyCover)
                    return nearbyCover
                }
                return null
            }

            val resolvedCover = sequence {
                sidecarLookup.findNearbyCoverReference(
                    context = context,
                    uri = uri,
                    file = resolved.file,
                    displayName = resolved.displayName
                )?.let { yield(it) }
                embeddedCoverCache.findCachedEmbeddedCover(context, resolved.resolvedPath ?: uri.toString())
                    ?.let { yield(it) }
                embeddedCoverCache.findCachedEmbeddedCover(context, "${resolved.resolvedPath ?: uri}#taglib")
                    ?.let { yield(it) }
                embeddedCoverCache.extractEmbeddedCoverWithRetriever(context, uri, resolved)?.let { yield(it) }
                embeddedCoverCache.extractEmbeddedCoverWithTagLib(context, uri, resolved)?.let { yield(it) }
            }.firstOrNull { isUsableCoverReference(context, it, embeddedCoverCache) }
            coverCache.rememberLocalCoverLookup(cacheKey, resolvedCover)
            resolvedCover
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            documentCache.invalidateSafReadCaches()
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "SAF 封面解析权限不可用，降级为空: uri=$uri, message=${error.message}"
            )
            null
        } catch (error: Exception) {
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "本地封面解析失败，降级为空: uri=$uri, " +
                    "type=${error::class.simpleName}, message=${error.message}"
            )
            null
        }
    }

    internal fun resolveNearbyCoverUriInternal(context: Context, song: SongItem): String? {
        // 即使 MediaStore 无法直接暴露同级 Covers 目录，元数据侧载仍保存权威的 SAF 封面引用
        runCatching {
            sidecarLookup.readLocalMetadataSidecarFast(context = context, song = song)
                ?.coverPath
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?.takeIf { isUsableCoverReference(context, it, embeddedCoverCache) }
        }.getOrNull()?.let { return it }

        val uri = song.localMediaUriCandidates(context).firstOrNull()
        val directFile = song.localFilePath
            ?.takeIf(String::isNotBlank)
            ?.takeUnless { it.startsWith("content://", ignoreCase = true) }
            ?.let(::File)
            ?.takeIf(File::isFile)
        if (uri != null && uri.scheme.equals("content", ignoreCase = true)) {
            val contentUri: Uri = uri
            val resolved = runCatching {
                resolveInspectableLocalMedia(
                    context = context,
                    uri = contentUri,
                    allowDescriptorFallback = false
                )
            }.getOrNull()
            resolved?.let {
                sidecarLookup.findNearbyCoverReference(
                    context = context,
                    uri = contentUri,
                    file = it.file,
                    displayName = it.displayName
                )
            }?.let { return it }
        }
        if (directFile != null) {
            return sidecarLookup.findNearbyCoverReference(
                context = context,
                uri = Uri.fromFile(directFile),
                file = directFile,
                displayName = directFile.name
            )
        }
        if (uri == null) return null
        val resolved = runCatching {
            resolveInspectableLocalMedia(
                context = context,
                uri = uri,
                allowDescriptorFallback = false
            )
        }.getOrNull() ?: return null
        return sidecarLookup.findNearbyCoverReference(
            context = context,
            uri = uri,
            file = resolved.file,
            displayName = resolved.displayName
        )
    }
}

internal fun embeddedCoverCacheKeys(
    uri: String,
    resolvedPath: String?
): List<String> {
    val baseKey = resolvedPath ?: uri
    return listOf(baseKey, "$baseKey#taglib")
}

internal fun embeddedCoverCacheKeys(
    uri: Uri,
    resolved: ResolvedInspectableLocalMedia
): List<String> = embeddedCoverCacheKeys(uri.toString(), resolved.resolvedPath)

internal const val EMBEDDED_COVER_DIRECTORY = "local_audio_covers"

internal fun embeddedCoverFileName(uriKey: String): String = "${stableKey(uriKey)}.jpg"

internal fun embeddedCoverFile(context: Context, uriKey: String): File =
    File(File(context.filesDir, EMBEDDED_COVER_DIRECTORY), embeddedCoverFileName(uriKey))

internal fun readPictureWithRetriever(context: Context, resolved: ResolvedInspectableLocalMedia): ByteArray? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, resolved.playableUri)
        retriever.embeddedPicture
    } finally {
        runCatching { retriever.release() }
    }
}

internal fun readPictureWithTagLib(context: Context, uri: Uri, resolved: ResolvedInspectableLocalMedia): ByteArray? =
    openTagLibDescriptor(context, resolved.playableUri, resolved.file)?.use { descriptor ->
        runCatching {
            val metadata = TagLib.getMetadata(descriptor.dup().detachFd(), true)
            metadata?.pictures
                ?.firstOrNull { it.pictureType.equals("Front Cover", ignoreCase = true) }
                ?.data
                ?: metadata?.pictures?.firstOrNull()?.data
        }.getOrElse {
            NPLogger.w(LOCAL_MEDIA_TAG, "TagLib cover failed for $uri: ${it.message}")
            null
        }
    }

private fun ensureEmbeddedCoverDirectory(directory: File): Boolean {
    if (directory.isDirectory || directory.mkdirs()) return true
    NPLogger.w(LOCAL_MEDIA_TAG, "create embedded cover cache directory failed: ${directory.path}")
    return false
}

private fun writeEmbeddedCoverCache(file: File, parent: File, bytes: ByteArray) {
    val tempFile = File(parent, ".${file.name}.tmp")
    tempFile.writeBytes(bytes)
    if (!tempFile.renameTo(file)) {
        file.writeBytes(bytes)
        tempFile.delete()
    }
}

internal fun compactEmbeddedCoverForCache(sourceBytes: ByteArray): ByteArray? {
    val bounds = decodeEmbeddedCoverBounds(sourceBytes) ?: return null
    if (sourceBytes.size <= MAX_EMBEDDED_COVER_CACHE_BYTES) return sourceBytes
    return downsampleEmbeddedCoverForCache(sourceBytes, bounds)
}

internal fun decodeEmbeddedCoverBounds(sourceBytes: ByteArray): BitmapFactory.Options? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, bounds)
    return bounds.takeIf { it.outWidth > 0 && it.outHeight > 0 }
}

private fun downsampleEmbeddedCoverForCache(
    sourceBytes: ByteArray,
    bounds: BitmapFactory.Options
): ByteArray? {
    var targetDimension = MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX
    repeat(3) {
        val options = BitmapFactory.Options().apply {
            inSampleSize = embeddedCoverCacheSampleSizeImpl(
                width = bounds.outWidth,
                height = bounds.outHeight,
                targetDimension = targetDimension
            )
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, options)
            ?: return null
        try {
            encodeEmbeddedCoverForCache(bitmap)?.let { return it }
        } finally {
            bitmap.recycle()
        }
        targetDimension = (targetDimension / 2).coerceAtLeast(1)
    }
    return null
}

internal fun encodeEmbeddedCoverForCache(bitmap: Bitmap): ByteArray? {
    return ByteArrayOutputStream().use { output ->
        EDITABLE_COVER_JPEG_QUALITIES.forEach { quality ->
            output.reset()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                return@forEach
            }
            val encoded = output.toByteArray()
            if (encoded.isNotEmpty() && encoded.size <= MAX_EMBEDDED_COVER_CACHE_BYTES) {
                return@use encoded
            }
        }
        null
    }
}

internal fun embeddedCoverCacheSampleSizeImpl(
    width: Int,
    height: Int,
    targetDimension: Int = MAX_EMBEDDED_COVER_CACHE_DIMENSION_PX
): Int {
    if (width <= 0 || height <= 0 || targetDimension <= 0) return 1

    var sampleSize = 1
    while (
        width.toLong() / sampleSize > targetDimension ||
            height.toLong() / sampleSize > targetDimension
    ) {
        sampleSize = sampleSize shl 1
    }
    return sampleSize
}

internal class EmbeddedCoverCache {
    private val embeddedCoverCacheLock = Any()

    private val usage = EmbeddedCoverCacheUsage(embeddedCoverCacheLock)

    internal fun retainEmbeddedCoverReference(context: Context, reference: String?): String? =
        usage.retain(context, reference)

    internal fun isEmbeddedCoverInUse(file: File): Boolean = usage.isInUse(file)

    internal fun retainEmbeddedSongCovers(context: Context, song: SongItem): SongItem =
        usage.retainSong(context, song)

    internal fun deleteEmbeddedCoverCache(context: Context, cacheKey: String) {
        val cacheFile = embeddedCoverFile(context, cacheKey)
        if (cacheFile.isFile && !cacheFile.delete()) {
            NPLogger.w(LOCAL_MEDIA_TAG, "clear stale embedded cover cache failed: ${cacheFile.name}")
        }
    }

    internal fun extractEmbeddedCoverWithRetriever(
        context: Context,
        uri: Uri,
        resolved: ResolvedInspectableLocalMedia
    ): String? {
        val uriKey = resolved.resolvedPath ?: uri.toString()
        findCachedEmbeddedCover(context, uriKey)?.let { return it }
        return try {
            saveEmbeddedCover(context, uriKey, readPictureWithRetriever(context, resolved))
        } catch (error: Exception) {
            NPLogger.w(LOCAL_MEDIA_TAG, "resolve embedded cover failed for $uri: ${error.message}")
            null
        }
    }

    internal fun extractEmbeddedCoverWithTagLib(
        context: Context,
        uri: Uri,
        resolved: ResolvedInspectableLocalMedia
    ): String? {
        val uriKey = "${resolved.resolvedPath ?: uri}#taglib"
        findCachedEmbeddedCover(context, uriKey)?.let { return it }
        return saveEmbeddedCover(context, uriKey, readPictureWithTagLib(context, uri, resolved))
    }

    internal fun findCachedEmbeddedCover(context: Context, uriKey: String): String? = synchronized(embeddedCoverCacheLock) {
        val file = embeddedCoverFile(context, uriKey)
        if (!file.isFile || file.length() <= 0L) return null
        if (!isUsableCoverFile(file)) {
            if (!file.delete()) {
                NPLogger.w(LOCAL_MEDIA_TAG, "remove invalid embedded cover cache failed: ${file.name}")
            }
            return null
        }
        // 复用旧图也改变代次，避免并发回收删除刚被扫描或播放重新使用的文件
        if (!file.setLastModified(maxOf(System.currentTimeMillis(), file.lastModified() + 1))) return null
        retainEmbeddedCoverReference(context, file.toURI().toString())
    }

    internal fun saveEmbeddedCover(context: Context, uriKey: String, embeddedPicture: ByteArray?): String? {
        if (embeddedPicture == null || embeddedPicture.isEmpty()) return null
        findCachedEmbeddedCover(context, uriKey)?.let { return it }
        val file = embeddedCoverFile(context, uriKey)
        val parent = file.parentFile ?: return null
        if (!ensureEmbeddedCoverDirectory(parent)) return null
        val cacheBytes = compactEmbeddedCoverForCache(embeddedPicture) ?: return null
        return synchronized(embeddedCoverCacheLock) {
            writeEmbeddedCoverCache(file, parent, cacheBytes)
            retainEmbeddedCoverReference(context, file.toURI().toString())
        }
    }

    fun fileAccessMonitor(): Any = embeddedCoverCacheLock
}
