package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.util.Locale
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences

internal const val MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_PER_DIRECTORY = 8_192
internal const val MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_TOTAL = 65_536
internal const val MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES = 512
internal const val MEDIA_STORE_SIDECAR_INDEX_MAX_ENTRIES = 8_192
internal val LOCAL_AUDIO_FILE_EXTENSIONS = setOf(
    "aac",
    "aif",
    "aiff",
    "alac",
    "amr",
    "ape",
    "flac",
    "m4a",
    "m4b",
    "m4p",
    "mid",
    "midi",
    "mka",
    "mp3",
    "oga",
    "ogg",
    "opus",
    "wav",
    "wma"
)
internal val MEDIA_STORE_SIDECAR_PRIORITY_EXTENSIONS = setOf(
    "lrc",
    "txt",
    "json",
    "jpg",
    "jpeg",
    "png",
    "webp"
)

internal fun isAudioDocumentChild(child: QueriedFolderChild): Boolean {
    if (child.mimeType.startsWith("audio/", ignoreCase = true)) return true
    return child.displayName.substringAfterLast('.', "")
        .lowercase(Locale.ROOT) in LOCAL_AUDIO_FILE_EXTENSIONS
}

/**
 * 大目录只保留解析旁车真正需要的条目，避免一次扫描把整个目录复制到长期缓存
 */
fun boundMediaStoreSidecarChildrenForCache(
    children: List<QueriedFolderChild>,
    maxEntries: Int = MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_PER_DIRECTORY
): List<QueriedFolderChild> {
    if (maxEntries <= 0 || children.isEmpty()) return emptyList()
    if (children.size <= maxEntries) return children

    fun isEssential(child: QueriedFolderChild): Boolean {
        return child.isDirectory || isAudioDocumentChild(child)
    }

    fun isSidecar(child: QueriedFolderChild): Boolean {
        return !child.isDirectory &&
            child.displayName.substringAfterLast('.', "")
                .lowercase(Locale.ROOT) in MEDIA_STORE_SIDECAR_PRIORITY_EXTENSIONS
    }

    val prioritized = children.asSequence()
        .filter(::isEssential)
        .take(maxEntries)
        .toList()
    if (prioritized.size == maxEntries) return prioritized

    val sidecars = children.asSequence()
        .filter { child -> !isEssential(child) && isSidecar(child) }
        .take(maxEntries - prioritized.size)
        .toList()
    if (prioritized.size + sidecars.size == maxEntries) {
        return prioritized + sidecars
    }

    val remaining = maxEntries - prioritized.size - sidecars.size
    return prioritized + sidecars + children.asSequence()
        .filter { child -> !isEssential(child) && !isSidecar(child) }
        .take(remaining)
        .toList()
}

internal class MediaStoreSidecarResolver(
    private val context: Context,
    private val folderUri: Uri,
    selectedRelativePath: String
) {
    internal data class SidecarChildrenQueryResult(
        val children: List<QueriedFolderChild>,
        val truncated: Boolean
    )

    internal val selectedPath = selectedRelativePath
    internal val selectedSegments = splitStoragePath(selectedRelativePath)
    internal val childrenCache = HashMap<String, List<QueriedFolderChild>>()
    internal var cachedChildrenCount = 0
    internal val directoryCache = HashMap<String, DirectorySidecarIndex?>()
    internal val rootLyricsIndex: Map<String, String> by lazy {
        val root = directoryIndex(emptyList()) ?: return@lazy emptyMap()
        root.lyricsIndex
    }
    internal val rootCoverIndex: Map<String, String> by lazy {
        val root = directoryIndex(emptyList()) ?: return@lazy emptyMap()
        root.coverIndex
    }

    fun resolve(
        relativePath: String?,
        displayName: String
    ): LocalKnownSidecarReferences? {
        val directory = directoryFor(relativePath) ?: return null
        val baseName = displayName.substringBeforeLast('.', displayName)
        val resolved = resolveSidecarReferences(
            directIndex = directory.directIndex,
            nestedIndex = directory.lyricsIndex,
            rootLyricsIndex = rootLyricsIndex,
            displayName = displayName,
            baseName = baseName,
            metadataIndex = directory.metadataIndex
        )
        return resolved
    }

    fun resolveAudioReference(
        relativePath: String?,
        displayName: String
    ): String? {
        val directory = directoryFor(relativePath) ?: return null
        return directory.audioIndex[displayName.lowercase(Locale.ROOT)]
    }

    fun resolveNearbyCoverReference(
        relativePath: String?,
        displayName: String
    ): String? {
        val directory = directoryFor(relativePath) ?: return null
        val baseName = displayName.substringBeforeLast('.', displayName)
        val extensions = listOf("jpg", "jpeg", "png", "webp")

        fun findSpecific(index: Map<String, String>): String? {
            return extensions.firstNotNullOfOrNull { extension ->
                index["$baseName.$extension".lowercase(Locale.ROOT)]
            }
        }

        findSpecific(directory.directIndex)?.let { return it }
        findSpecific(directory.coverIndex)?.let { return it }
        findSpecific(rootCoverIndex)?.let { return it }
        return listOf("cover", "folder", "front").firstNotNullOfOrNull { coverName ->
            extensions.firstNotNullOfOrNull { extension ->
                directory.directIndex["$coverName.$extension".lowercase(Locale.ROOT)]
                    ?: directory.coverIndex["$coverName.$extension".lowercase(Locale.ROOT)]
                    ?: rootCoverIndex["$coverName.$extension".lowercase(Locale.ROOT)]
            }
        }
    }

    internal fun directoryFor(relativePath: String?): DirectorySidecarIndex? {
        val rowSegments = splitStoragePath(relativePath ?: selectedPath)
        if (rowSegments.size < selectedSegments.size ||
            rowSegments.take(selectedSegments.size) != selectedSegments
        ) {
            return null
        }
        return directoryIndex(rowSegments.drop(selectedSegments.size))
    }

    internal fun resolveSidecarReferences(
        directIndex: Map<String, String>,
        nestedIndex: Map<String, String>,
        rootLyricsIndex: Map<String, String>,
        displayName: String,
        baseName: String,
        metadataIndex: Map<String, String>
    ): LocalKnownSidecarReferences {
        fun find(names: List<String>): String? {
            return names.firstNotNullOfOrNull { name ->
                rootLyricsIndex[name.lowercase(Locale.ROOT)]
                    ?: nestedIndex[name.lowercase(Locale.ROOT)]
                    ?: directIndex[name.lowercase(Locale.ROOT)]
            }
        }

        fun lyricNames(prefix: String): List<String> {
            return listOf("lrc", "txt").flatMap { extension ->
                listOf("$prefix.$extension", "$prefix.lrc.txt")
            }
        }
        val original = find(lyricNames(baseName))
        val translated = find(lyricNames("${baseName}_trans"))
        val romanized = find(
            lyricNames(baseName + "_roma") +
                lyricNames(baseName + "_romalrc") +
                lyricNames(baseName + "_romanized")
        )
        return LocalKnownSidecarReferences(
            lyrics = NearbyLyricReferences(
                original = original,
                translated = translated,
                romanized = romanized
            ),
            metadata = metadataIndex[displayName.lowercase(Locale.ROOT)]
        )
    }

    internal fun buildDocumentNameIndex(
        children: Collection<QueriedFolderChild>
    ): Map<String, String> {
        return children.asSequence()
            .filterNot(QueriedFolderChild::isDirectory)
            .filter { child ->
                child.displayName.substringAfterLast('.', "")
                    .lowercase(Locale.ROOT) in MEDIA_STORE_SIDECAR_PRIORITY_EXTENSIONS
            }
            .take(MEDIA_STORE_SIDECAR_INDEX_MAX_ENTRIES)
            .map { child -> child.displayName.lowercase(Locale.ROOT) to child.documentUri.toString() }
            .toMap()
    }

    internal fun buildDocumentAudioIndex(
        children: Collection<QueriedFolderChild>
    ): Map<String, String> {
        return children.asSequence()
            .filter(::isAudioDocumentChild)
            .take(MEDIA_STORE_SIDECAR_INDEX_MAX_ENTRIES)
            .map { child -> child.displayName.lowercase(Locale.ROOT) to child.documentUri.toString() }
            .toMap()
    }

    internal fun directoryIndex(relativeSegments: List<String>): DirectorySidecarIndex? {
        val cacheKey = relativeSegments.joinToString("/") { it.lowercase(Locale.ROOT) }
        if (cacheKey in directoryCache) return directoryCache[cacheKey]

        var directoryUri = folderUri
        relativeSegments.forEach { segment ->
            val child = children(directoryUri).firstOrNull {
                it.isDirectory && it.displayName.equals(segment, ignoreCase = true)
            }
            if (child == null) {
                if (directoryCache.size < MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES) {
                    directoryCache[cacheKey] = null
                }
                return null
            }
            directoryUri = child.documentUri
        }

        val directChildren = children(directoryUri)
        val lyricsDirectory = directChildren.firstOrNull {
            it.isDirectory && it.displayName.equals("Lyrics", ignoreCase = true)
        }
        val lyricsChildren = lyricsDirectory?.let { children(it.documentUri) }.orEmpty()
        val coversDirectory = directChildren.firstOrNull {
            it.isDirectory && it.displayName.equals("Covers", ignoreCase = true)
        }
        val coversChildren = coversDirectory?.let { children(it.documentUri) }.orEmpty()
        val resolved = DirectorySidecarIndex(
            directIndex = buildDocumentNameIndex(directChildren),
            lyricsIndex = buildDocumentNameIndex(lyricsChildren),
            coverIndex = buildDocumentNameIndex(coversChildren),
            metadataIndex = buildDocumentMetadataIndex(directChildren),
            audioIndex = buildDocumentAudioIndex(directChildren)
        )
        if (directoryCache.size < MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES) {
            directoryCache[cacheKey] = resolved
        }
        return resolved
    }

    internal fun buildDocumentMetadataIndex(
        children: Collection<QueriedFolderChild>
    ): Map<String, String> {
        val best = HashMap<String, Pair<Int, String>>()
        children.asSequence()
            .filterNot(QueriedFolderChild::isDirectory)
            .take(MEDIA_STORE_SIDECAR_INDEX_MAX_ENTRIES)
            .forEach { child ->
                val audioName = ManagedDownloadTreeNaming.metadataAudioName(child.displayName)
                    ?: return@forEach
                val key = audioName.lowercase(Locale.ROOT)
                val ordinal = ManagedDownloadTreeNaming.metadataNameOrdinal(
                    actualName = child.displayName,
                    audioName = audioName
                ) ?: Int.MAX_VALUE
                val previous = best[key]
                if (previous == null || ordinal < previous.first ||
                    (ordinal == previous.first && child.documentUri.toString() < previous.second)
                ) {
                    best[key] = ordinal to child.documentUri.toString()
                }
            }
        return best.mapValues { (_, value) -> value.second }
    }

    internal fun children(parentUri: Uri): List<QueriedFolderChild> {
        val key = parentUri.toString()
        childrenCache[key]?.let { return it }
        val documentId = runCatching { DocumentsContract.getDocumentId(parentUri) }
            .getOrElse {
                runCatching { DocumentsContract.getTreeDocumentId(parentUri) }.getOrNull()
            }
        if (documentId.isNullOrBlank()) return emptyList()
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(parentUri, documentId)
        }.getOrNull() ?: return emptyList()
        val queryResult = runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID
                )
                val nameIndex = cursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                )
                val mimeIndex = cursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                )
                if (idIndex < 0 || nameIndex < 0 || mimeIndex < 0) {
                    error("DocumentsProvider returned an incomplete child projection")
                }
                var truncated = false
                val result = buildList {
                    while (cursor.moveToNext()) {
                        if (size >= MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_PER_DIRECTORY) {
                            // 旁车索引只服务于快速首屏，巨型目录交给后续按需解析
                            truncated = true
                            break
                        }
                        val childId = cursor.getString(idIndex)
                            ?.takeIf(String::isNotBlank)
                            ?: continue
                        val childName = cursor.getString(nameIndex)
                            ?.takeIf(String::isNotBlank)
                            ?: continue
                        val mimeType = cursor.getString(mimeIndex).orEmpty()
                        val isDirectory = mimeType ==
                            DocumentsContract.Document.MIME_TYPE_DIR
                        val extension = childName.substringAfterLast('.', "")
                            .lowercase(Locale.ROOT)
                        if (!isDirectory &&
                            extension !in MEDIA_STORE_SIDECAR_PRIORITY_EXTENSIONS &&
                            !mimeType.startsWith("audio/", ignoreCase = true) &&
                            extension !in LOCAL_AUDIO_FILE_EXTENSIONS
                        ) {
                            continue
                        }
                        add(
                            QueriedFolderChild(
                                documentUri = DocumentsContract.buildDocumentUriUsingTree(
                                    parentUri,
                                    childId
                                ),
                                displayName = childName,
                                mimeType = mimeType,
                                isDirectory = isDirectory
                            )
                        )
                    }
                }
                if (truncated) {
                    NPLogger.d(
                        TAG,
                        "MediaStore sidecar directory query truncated at " +
                            "$MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_PER_DIRECTORY: uri=$key"
                    )
                }
                SidecarChildrenQueryResult(
                    children = result,
                    truncated = truncated
                )
            }
        }
        if (queryResult.isFailure) {
            val error = queryResult.exceptionOrNull()
            NPLogger.d(TAG, "MediaStore sidecar index unavailable: ${error?.message}")
            return emptyList()
        }
        val queried = queryResult.getOrNull() ?: run {
            NPLogger.d(TAG, "MediaStore sidecar index unavailable: null cursor")
            return emptyList()
        }
        val result = queried.children
        if (queried.truncated) {
            // 截断结果只作为本次解析的有界快照缓存，避免每首歌重复触发 Binder
            // 查询，完整性仍保持未知，后续刷新会重新建立索引
            val remainingCapacity = (
                MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_TOTAL - cachedChildrenCount
            ).coerceAtLeast(0)
            if (childrenCache.size < MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES &&
                result.size <= remainingCapacity
            ) {
                childrenCache[key] = result
                cachedChildrenCount += result.size
            }
            return result
        }
        val previousSize = childrenCache[key]?.size ?: 0
        if (key !in childrenCache &&
            childrenCache.size >= MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES
        ) {
            NPLogger.d(
                TAG,
                "MediaStore sidecar directory cache limit reached: " +
                    "directories=${childrenCache.size}, uri=$key"
            )
            return result
        }
        val remainingCapacity = (
            MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_TOTAL -
                cachedChildrenCount + previousSize
            ).coerceAtLeast(0)
        val bounded = boundMediaStoreSidecarChildrenForCache(
            children = result,
            maxEntries = minOf(
                MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_PER_DIRECTORY,
                remainingCapacity
            )
        )
        if (bounded.size < result.size) {
            NPLogger.d(
                TAG,
                "MediaStore sidecar directory cache bounded: " +
                    "uri=$key, children=${result.size}, cached=${bounded.size}"
            )
        }
        if (bounded.size < result.size) {
            // 裁剪结果只能用于判断是否值得缓存，不能作为真实目录结果返回
            // 否则未命中的音频会被误判为不存在
            return result
        }
        childrenCache[key] = result
        cachedChildrenCount += result.size - previousSize
        return result
    }

    internal data class DirectorySidecarIndex(
        val directIndex: Map<String, String>,
        val lyricsIndex: Map<String, String>,
        val coverIndex: Map<String, String>,
        val metadataIndex: Map<String, String>,
        val audioIndex: Map<String, String>
    )

    internal companion object {
        const val TAG = "LocalAudioImport"
        fun splitStoragePath(path: String): List<String> {
            return Uri.decode(path)
                .split('/')
                .map(String::trim)
                .filter(String::isNotBlank)
        }
    }
}
