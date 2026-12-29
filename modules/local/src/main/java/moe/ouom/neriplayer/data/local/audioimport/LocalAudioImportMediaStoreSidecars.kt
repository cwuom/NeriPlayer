package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.util.Locale
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences

internal const val MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_PER_DIRECTORY = 8_192
internal const val MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_TOTAL = 65_536
internal const val MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES = 512
internal const val MEDIA_STORE_SIDECAR_MAX_FAILED_QUERIES = 8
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
    internal val childrenCache = LinkedHashMap<String, SidecarChildrenQueryResult>(16, 0.75f, true)
    internal var cachedChildrenCount = 0
    private var failedQueries = 0
    private val failedDirectories = HashSet<String>()
    internal val directoryCache = LinkedHashMap<String, DirectorySidecarIndex?>(16, 0.75f, true)

    internal data class RowReferences(
        val audio: String?,
        val sidecars: LocalKnownSidecarReferences?,
        val cover: String?
    )

    fun resolveRow(relativePath: String?, displayName: String): RowReferences? {
        val directory = directoryFor(relativePath) ?: return null
        val root = if (directory.isRoot) directory else directoryIndex(emptyList())
        val baseName = displayName.substringBeforeLast('.', displayName)
        val references = resolveSidecarReferences(
            directIndex = directory.directIndex,
            nestedIndex = directory.lyricsIndex,
            rootLyricsIndex = root?.lyricsIndex.orEmpty(),
            displayName = displayName,
            baseName = baseName,
            metadataIndex = directory.metadataIndex
        )
        // 只有完整索引才能证明旁车不存在，部分结果仍可提供已找到的引用
        val lyrics = references.lyrics
        val known = directory.complete && root?.complete == true || references.metadata != null ||
            lyrics.original != null || lyrics.translated != null || lyrics.romanized != null
        return RowReferences(
            audio = directory.audioIndex[displayName.lowercase(Locale.ROOT)],
            sidecars = references.takeIf { known },
            cover = resolveNearbyCoverReference(directory, root?.coverIndex.orEmpty(), baseName)
        )
    }

    private fun resolveNearbyCoverReference(
        directory: DirectorySidecarIndex,
        rootCoverIndex: Map<String, String>,
        baseName: String
    ): String? {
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
            val parent = children(directoryUri) ?: return null
            val child = parent.children.firstOrNull {
                it.isDirectory && it.displayName.equals(segment, ignoreCase = true)
            }
            if (child == null) {
                // 截断的目录里没列出来，再问一次也是同样的结果
                cacheDirectory(cacheKey, null)
                return null
            }
            directoryUri = child.documentUri
        }

        val direct = children(directoryUri) ?: return null
        var complete = !direct.truncated
        var failed = false
        fun nested(name: String): List<QueriedFolderChild> {
            val folder = direct.children.firstOrNull {
                it.isDirectory && it.displayName.equals(name, ignoreCase = true)
            } ?: return emptyList()
            val result = children(folder.documentUri)
            if (result == null) failed = true
            if (result == null || result.truncated) complete = false
            return result?.children.orEmpty()
        }
        val resolved = DirectorySidecarIndex(
            directIndex = buildDocumentNameIndex(direct.children),
            lyricsIndex = buildDocumentNameIndex(nested("Lyrics")),
            coverIndex = buildDocumentNameIndex(nested("Covers")),
            metadataIndex = buildDocumentMetadataIndex(direct.children),
            audioIndex = buildDocumentAudioIndex(direct.children),
            complete = complete,
            isRoot = relativeSegments.isEmpty()
        )
        if (!failed || failedQueries >= MEDIA_STORE_SIDECAR_MAX_FAILED_QUERIES) cacheDirectory(cacheKey, resolved)
        return resolved
    }

    private fun cacheDirectory(key: String, index: DirectorySidecarIndex?) {
        directoryCache[key] = index
        if (directoryCache.size > MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES) {
            directoryCache.remove(directoryCache.keys.first())
        }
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

    internal fun children(parentUri: Uri): SidecarChildrenQueryResult? {
        val key = parentUri.toString()
        childrenCache[key]?.let { return it }
        if (!mayQuery(key)) return null
        val documentId = runCatching { DocumentsContract.getDocumentId(parentUri) }
            .getOrElse {
                runCatching { DocumentsContract.getTreeDocumentId(parentUri) }.getOrNull()
            }
        if (documentId.isNullOrBlank()) return null
        val childrenUri = runCatching {
            DocumentsContract.buildChildDocumentsUriUsingTree(parentUri, documentId)
        }.getOrNull() ?: return null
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
        val queried = queryResult.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.d(TAG, "MediaStore sidecar index unavailable: ${error.message}")
            null
        }
        if (queried == null) {
            recordFailedQuery(key)
            return null
        }
        childrenCache[key] = queried
        cachedChildrenCount += queried.children.size
        while (childrenCache.size > MEDIA_STORE_SIDECAR_CACHE_MAX_DIRECTORIES ||
            cachedChildrenCount > MEDIA_STORE_SIDECAR_CACHE_MAX_CHILDREN_TOTAL
        ) {
            val oldest = childrenCache.entries.iterator()
            cachedChildrenCount -= oldest.next().value.children.size
            oldest.remove()
        }
        return queried
    }

    /** 偶尔失败会重试，重试次数由所有目录共用；没问过的目录总能问一次，一个坏目录不会连累其他目录 */
    private fun mayQuery(key: String): Boolean =
        key !in failedDirectories || failedQueries < MEDIA_STORE_SIDECAR_MAX_FAILED_QUERIES

    private fun recordFailedQuery(key: String) {
        failedQueries++
        failedDirectories += key
    }

    internal data class DirectorySidecarIndex(
        val directIndex: Map<String, String>,
        val lyricsIndex: Map<String, String>,
        val coverIndex: Map<String, String>,
        val metadataIndex: Map<String, String>,
        val audioIndex: Map<String, String>,
        val complete: Boolean,
        val isRoot: Boolean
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
