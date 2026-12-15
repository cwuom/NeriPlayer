package moe.ouom.neriplayer.data.local.audioimport

import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.Locale
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.isMediaStoreUri
import moe.ouom.neriplayer.data.model.SongItem

internal const val LOCAL_SIDECAR_INDEX_MAX_ENTRIES = 8_192

internal val lyricExtensions = listOf("lrc", "txt")
internal val imageExtensions = listOf("jpg", "jpeg", "png", "webp")
internal val coverNames = listOf("cover", "folder", "front")

internal fun isLocalSidecarIndexCandidate(name: String): Boolean {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return extension in lyricExtensions ||
        extension in imageExtensions ||
        extension == "json"
}

internal fun buildKnownSidecarReferencesForSongs(
    songs: List<SongItem>,
    knownSidecarReferences: Map<String, LocalKnownSidecarReferences?>
): Map<String, LocalKnownSidecarReferences?> {
    if (songs.isEmpty()) return knownSidecarReferences

    val resolved = HashMap<String, LocalKnownSidecarReferences?>(knownSidecarReferences)
    val directoryIndexes = HashMap<String, LocalSidecarDirectoryIndex>()
    val legacyRoot = File(LEGACY_DOWNLOAD_ROOT)

    fun index(directory: File): LocalSidecarDirectoryIndex {
        val key = directory.absolutePath
        return directoryIndexes.getOrPut(key) {
            val filesByName = directory.listFiles { file ->
                file.isFile && isLocalSidecarIndexCandidate(file.name)
            }
                ?.asSequence()
                ?.take(LOCAL_SIDECAR_INDEX_MAX_ENTRIES)
                .orEmpty()
                .mapNotNull { file ->
                    file.name.takeIf(String::isNotBlank)?.let { name ->
                        name.lowercase(Locale.ROOT) to file.absolutePath
                    }
                }
                .toMap()
            val metadataByAudioName = buildLocalSidecarMetadataIndex(filesByName)
            LocalSidecarDirectoryIndex(
                filesByName = filesByName,
                metadataByAudioName = metadataByAudioName
            )
        }
    }

    fun isInside(file: File, directory: File): Boolean {
        val filePath = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        val directoryPath = runCatching { directory.canonicalPath }
            .getOrElse { directory.absolutePath }
            .trimEnd(File.separatorChar)
        return filePath == directoryPath ||
            filePath.startsWith(directoryPath + File.separatorChar)
    }

    songs.forEach { song ->
        val key = song.mediaUri ?: return@forEach
        val existing = resolved[key]
        val mediaStoreSource = runCatching { key.toUri() }
            .getOrNull()
            ?.let(::isMediaStoreUri) == true
        val localFile = if (mediaStoreSource) {
            null
        } else {
            song.localFilePath
                ?.takeIf { it.isNotBlank() && !it.startsWith("content://") }
                ?.let { path ->
                    if (path.startsWith("/")) {
                        File(path)
                    } else {
                        runCatching { path.toUri().path }
                            .getOrNull()
                            ?.takeIf { it.startsWith("/") }
                            ?.let(::File)
                    }
                }
                ?: key.takeIf { it.startsWith("/") }
                    ?.let(::File)
        }
        val parent = localFile?.parentFile ?: return@forEach
        val baseName = localFile.nameWithoutExtension
        val searchDirectories = buildList {
            if (isInside(localFile, legacyRoot)) {
                add(File(legacyRoot, "Lyrics"))
            }
            add(File(parent, "Lyrics"))
            add(parent)
            if (isInside(localFile, legacyRoot)) {
                add(legacyRoot)
            }
        }.distinctBy(File::getAbsolutePath)
        val indexes = searchDirectories.map(::index)

        fun find(kind: LyricSidecarKind): String? {
            val names = lyricSidecarNames(baseName, kind)
            return indexes.firstNotNullOfOrNull { directoryIndex ->
                names.firstNotNullOfOrNull { name ->
                    directoryIndex.filesByName[name.lowercase()]
                }
            }
        }

        val metadataReference =
            searchDirectories.firstNotNullOfOrNull { directory ->
                index(directory).metadataByAudioName[localFile.name.lowercase(Locale.ROOT)]
            }
        resolved[key] = LocalKnownSidecarReferences(
            lyrics = NearbyLyricReferences(
                original = existing?.lyrics?.original
                    ?: find(LyricSidecarKind.ORIGINAL),
                translated = existing?.lyrics?.translated
                    ?: find(LyricSidecarKind.TRANSLATED),
                romanized = existing?.lyrics?.romanized
                    ?: find(LyricSidecarKind.ROMANIZED)
            ),
            metadata = existing?.metadata ?: metadataReference,
            cover = existing?.cover
        )
    }
    return resolved
}

internal fun buildDocumentCoverIndex(
    children: Collection<QueriedFolderChild>
): Map<String, String> {
    val index = HashMap<String, String>(children.size.coerceAtMost(4_096))
    children.asSequence()
        .filter { child -> !child.isDirectory }
        .filter { child -> isLocalSidecarIndexCandidate(child.displayName) }
        .take(LOCAL_SIDECAR_INDEX_MAX_ENTRIES)
        .forEach { child ->
            val name = child.displayName
                .takeIf(String::isNotBlank)
                ?.lowercase(Locale.ROOT)
                ?: return@forEach
            if (imageExtensions.none { extension ->
                name.substringAfterLast('.', "").equals(extension, ignoreCase = true)
                }
            ) {
                return@forEach
            }
            index.putIfAbsent(name, child.documentUri.toString())
        }
    return index
}

internal fun buildSafCoverIndex(
    children: Collection<DocumentFile>
): Map<String, String> {
    val index = HashMap<String, String>(children.size.coerceAtMost(4_096))
    children.asSequence()
        .filter(DocumentFile::isFile)
        .filter { child -> child.name?.let(::isLocalSidecarIndexCandidate) == true }
        .take(LOCAL_SIDECAR_INDEX_MAX_ENTRIES)
        .forEach { child ->
            val name = child.name
                ?.takeIf(String::isNotBlank)
                ?.lowercase(Locale.ROOT)
                ?: return@forEach
            if (imageExtensions.none { extension ->
                name.substringAfterLast('.', "").equals(extension, ignoreCase = true)
                }
            ) {
                return@forEach
            }
            index.putIfAbsent(name, child.uri.toString())
        }
    return index
}

internal fun buildDocumentNameIndex(
    children: Collection<QueriedFolderChild>
): Map<String, String> {
    return children.asSequence()
        .filterNot(QueriedFolderChild::isDirectory)
        .filter { child -> isLocalSidecarIndexCandidate(child.displayName) }
        .take(LOCAL_SIDECAR_INDEX_MAX_ENTRIES)
        .map { child -> child.displayName.lowercase() to child.documentUri.toString() }
        .toMap()
}

internal fun buildDocumentMetadataIndex(
    children: Collection<QueriedFolderChild>
): Map<String, String> {
    val best = HashMap<String, Pair<Int, String>>()
    children.asSequence()
        .filterNot(QueriedFolderChild::isDirectory)
        .filter { child -> isLocalSidecarIndexCandidate(child.displayName) }
        .take(LOCAL_SIDECAR_INDEX_MAX_ENTRIES)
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

internal fun buildSafDocumentNameIndex(
    children: Collection<DocumentFile>
): Map<String, String> {
    return children.asSequence()
        .filter(DocumentFile::isFile)
        .filter { child -> child.name?.let(::isLocalSidecarIndexCandidate) == true }
        .take(LOCAL_SIDECAR_INDEX_MAX_ENTRIES)
        .mapNotNull { child ->
            child.name
                ?.takeIf(String::isNotBlank)
                ?.lowercase()
                ?.let { name -> name to child.uri.toString() }
        }
        .toMap()
}

internal fun buildSafDocumentMetadataIndex(
    children: Collection<DocumentFile>
): Map<String, String> {
    val best = HashMap<String, Pair<Int, String>>()
    children.asSequence()
        .filter(DocumentFile::isFile)
        .filter { child -> child.name?.let(::isLocalSidecarIndexCandidate) == true }
        .take(LOCAL_SIDECAR_INDEX_MAX_ENTRIES)
        .forEach { child ->
            val displayName = child.name ?: return@forEach
            val audioName = ManagedDownloadTreeNaming.metadataAudioName(displayName)
                ?: return@forEach
            val key = audioName.lowercase(Locale.ROOT)
            val ordinal = ManagedDownloadTreeNaming.metadataNameOrdinal(
                actualName = displayName,
                audioName = audioName
            ) ?: Int.MAX_VALUE
            val previous = best[key]
            if (previous == null || ordinal < previous.first ||
                (ordinal == previous.first && child.uri.toString() < previous.second)
            ) {
                best[key] = ordinal to child.uri.toString()
            }
        }
    return best.mapValues { (_, value) -> value.second }
}

internal fun resolveKnownSidecarReferences(
    directIndex: Map<String, String>,
    nestedIndex: Map<String, String>,
    rootLyricsIndex: Map<String, String> = emptyMap(),
    displayName: String,
    baseName: String,
    metadataIndex: Map<String, String>? = null
): LocalKnownSidecarReferences {
    fun find(names: List<String>): String? {
        return names.firstNotNullOfOrNull { name ->
            rootLyricsIndex[name.lowercase()]
                ?: nestedIndex[name.lowercase()]
                ?: directIndex[name.lowercase()]
        }
    }

    val original = find(lyricSidecarNames(baseName, LyricSidecarKind.ORIGINAL))
    val translated = find(lyricSidecarNames(baseName, LyricSidecarKind.TRANSLATED))
    val romanized = find(lyricSidecarNames(baseName, LyricSidecarKind.ROMANIZED))
    val metadata = if (metadataIndex != null) {
        metadataIndex[displayName.lowercase(Locale.ROOT)]
    } else {
        selectMetadataSidecarReference(directIndex, displayName)
    }
    return LocalKnownSidecarReferences(
        lyrics = NearbyLyricReferences(
            original = original,
            translated = translated,
            romanized = romanized
        ),
        metadata = metadata
    )
}

internal fun lyricSidecarNames(baseName: String, kind: LyricSidecarKind): List<String> {
    val prefixes = when (kind) {
        LyricSidecarKind.ORIGINAL -> listOf(baseName)
        LyricSidecarKind.TRANSLATED -> listOf("${baseName}_trans")
        LyricSidecarKind.ROMANIZED -> listOf(
            "${baseName}_roma",
            "${baseName}_romalrc",
            "${baseName}_romanized"
        )
    }
    return buildList {
        prefixes.forEach { prefix ->
            lyricExtensions.forEach { extension -> add("$prefix.$extension") }
            add("$prefix.lrc.txt")
        }
    }
}

internal fun findNearbyDocumentCoverReference(
    directCoverIndex: Map<String, String>,
    nestedCoverIndex: Map<String, String>,
    rootCoverIndex: Map<String, String>,
    baseName: String
): String? = findNearbyIndexedCoverReference(listOf(directCoverIndex, nestedCoverIndex, rootCoverIndex), baseName)

internal fun findNearbySafCoverReference(
    directCoverIndex: Map<String, String>,
    nestedCoverIndex: Map<String, String>,
    rootCoverIndex: Map<String, String>,
    baseName: String
): String? = findNearbyIndexedCoverReference(listOf(directCoverIndex, nestedCoverIndex, rootCoverIndex), baseName)

private fun findNearbyIndexedCoverReference(
    indexes: List<Map<String, String>>,
    baseName: String
): String? {
    return indexes.firstNotNullOfOrNull { index -> findCoverNamed(index, baseName) }
        ?: coverNames.firstNotNullOfOrNull { coverName -> findCoverNamedInAny(indexes, coverName) }
}

private fun findCoverNamed(index: Map<String, String>, name: String): String? {
    return imageExtensions.firstNotNullOfOrNull { extension -> index["$name.$extension".lowercase()] }
}

private fun findCoverNamedInAny(indexes: List<Map<String, String>>, name: String): String? {
    return imageExtensions.firstNotNullOfOrNull { extension ->
        val key = "$name.$extension".lowercase()
        indexes.firstNotNullOfOrNull { index -> index[key] }
    }
}

internal fun copyNearbySidecars(sourceFile: File, targetFile: File) {
    buildNearbySidecarCopyPlans(
        sourceFile = sourceFile,
        targetFile = targetFile,
        lyricExtensions = lyricExtensions,
        imageExtensions = imageExtensions,
        coverNames = coverNames
    ).forEach { plan ->
        copyIfExists(plan.source, plan.target)
    }
}

internal fun copyIfExists(source: File, target: File) {
    if (!source.exists() || target.exists()) {
        return
    }
    runCatching {
        target.parentFile?.mkdirs()
        source.copyTo(target, overwrite = false)
    }.onFailure {
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "Failed to copy sidecar ${source.absolutePath}: ${it.message}")
    }
}
