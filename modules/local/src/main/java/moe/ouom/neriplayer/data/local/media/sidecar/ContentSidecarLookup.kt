package moe.ouom.neriplayer.data.local.media.sidecar

import moe.ouom.neriplayer.data.local.media.LEGACY_DOWNLOAD_ROOT
import moe.ouom.neriplayer.data.local.media.LOCAL_METADATA_SUFFIX
import moe.ouom.neriplayer.data.local.media.LocalMetadataSidecar
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverCache
import moe.ouom.neriplayer.data.local.media.cover.FileCoverLookup
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.document.DocumentChild
import moe.ouom.neriplayer.data.local.media.document.DocumentTree
import moe.ouom.neriplayer.data.local.media.document.DocumentTreeCache
import moe.ouom.neriplayer.data.local.media.document.LOCAL_MEDIA_TAG
import moe.ouom.neriplayer.data.local.media.document.documentChildFromUri
import moe.ouom.neriplayer.data.local.media.document.findDocumentParentId
import moe.ouom.neriplayer.data.local.media.inspection.resolveInspectableLocalMedia
import moe.ouom.neriplayer.data.local.media.inspection.stableKey
import moe.ouom.neriplayer.data.local.media.isExternalStorageDocumentUri
import moe.ouom.neriplayer.data.local.media.isMediaStoreSidecarReference
import moe.ouom.neriplayer.data.local.media.isMediaStoreUri
import moe.ouom.neriplayer.data.local.media.isReadableLocalFile
import moe.ouom.neriplayer.data.local.media.isUsableCoverReference
import moe.ouom.neriplayer.data.local.media.localMediaReadUri
import moe.ouom.neriplayer.data.local.media.shouldUseDocumentSidecarMutation
import moe.ouom.neriplayer.data.local.media.tags.readTextContentImpl
import android.provider.OpenableColumns
import java.util.Locale
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.download.DownloadLibraryEntry
import moe.ouom.neriplayer.data.model.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import org.json.JSONObject
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey as songStableKey
import moe.ouom.neriplayer.data.model.SongItem

internal class ContentSidecarLookup(
    private val documentTree: DocumentTree,
    private val documentCache: DocumentTreeCache,
    private val fileCoverLookup: FileCoverLookup,
    private val embeddedCoverCache: EmbeddedCoverCache
) {
    internal fun readLocalMetadataSidecarFast(
        context: Context,
        song: SongItem,
        metadataReference: String? = null
    ): LocalMetadataSidecar? {
        return try {
            val explicitReference = (
                metadataReference
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
            )
            if (explicitReference != null && !isMediaStoreSidecarReference(explicitReference)) {
                readTextContentImpl(context, explicitReference)
                    ?.let { raw -> parseLocalMetadataSidecarImpl(explicitReference, raw) }
                    ?.let { return it }
            }

            val sourceUri = song.localMediaReadUri(context)
            val file = song.localFilePath
                ?.takeIf { it.isNotBlank() && !it.startsWith("content://", ignoreCase = true) }
                ?.let(::File)
                ?.takeIf(File::isFile)
            if (file != null) {
                val metadataFile = File(
                    file.parentFile ?: return null,
                    file.name + LOCAL_METADATA_SUFFIX
                )
                val reference = metadataFile
                    .takeIf { shouldProbeAbsoluteMetadataSidecarImpl(sourceUri, it) }
                    ?.absolutePath
                if (reference != null) {
                    readTextContentImpl(context, reference)
                        ?.let { raw -> parseLocalMetadataSidecarImpl(reference, raw) }
                        ?.let { return it }
                }
            }

            val resolvedSourceUri = sourceUri ?: return null
            val resolved = runCatching {
                resolveInspectableLocalMedia(
                    context = context,
                    uri = resolvedSourceUri,
                    allowDescriptorFallback = false
                )
            }.getOrNull() ?: return null
            readLocalMetadataSidecar(
                context = context,
                sourceUri = resolvedSourceUri,
                file = resolved.file,
                displayName = resolved.displayName
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: SecurityException) {
            documentCache.invalidateSafReadCaches()
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "SAF 本地 metadata sidecar 权限不可用，降级为空: " +
                    "song=${song.songStableKey()}, message=${error.message}"
            )
            null
        } catch (error: Exception) {
            NPLogger.w(
                LOCAL_MEDIA_TAG,
                "本地 metadata sidecar 读取失败，降级为空: " +
                    "song=${song.songStableKey()}, " +
                    "type=${error::class.simpleName}, message=${error.message}"
            )
            null
        }
    }

    internal fun readLocalMetadataSidecar(
        context: Context,
        sourceUri: Uri,
        file: File?,
        displayName: String
    ): LocalMetadataSidecar? {
        val reference = resolveLocalMetadataReference(
            context = context,
            sourceUri = sourceUri,
            file = file,
            displayName = displayName
        )?.takeUnless(::isMediaStoreSidecarReference) ?: return null
        readTextContentImpl(context, reference)
            ?.let { raw -> parseLocalMetadataSidecarImpl(reference, raw) }
            ?.let { return it }

        // SAF 文件可能同时暴露出不可直接读取的绝对路径，失败后重新走文档树
        if (sourceUri.scheme.equals("content", ignoreCase = true) && file != null) {
            val documentReference = resolveLocalMetadataReference(
                context = context,
                sourceUri = sourceUri,
                file = null,
                displayName = displayName
            )?.takeUnless { it == reference || isMediaStoreSidecarReference(it) }
            if (documentReference != null) {
                readTextContentImpl(context, documentReference)
                    ?.let { raw -> parseLocalMetadataSidecarImpl(documentReference, raw) }
                    ?.let { return it }
            }
        }
        return null
    }

    internal fun resolveLocalMetadataReference(
        context: Context,
        sourceUri: Uri,
        file: File?,
        displayName: String
    ): String? {
        val localFile = file.takeUnless {
            shouldUseDocumentSidecarMutation(sourceUri)
        }
        localFile?.let { resolvedFile ->
            val target = File(
                resolvedFile.parentFile ?: return@let,
                resolvedFile.name + LOCAL_METADATA_SUFFIX
            )
            if (shouldProbeAbsoluteMetadataSidecarImpl(sourceUri, target)) {
                return target.absolutePath
            }
        }
        val navigation = documentTree.resolveLocalDocumentNavigation(context, sourceUri) ?: return null
        val parentChildren = documentTree.queryDocumentChildren(
            context = context,
            baseUri = navigation.treeUri ?: navigation.baseUri,
            parentDocumentId = navigation.parentDocumentId
        )
        val metadataName = displayName + LOCAL_METADATA_SUFFIX
        return findDocumentSidecarChild(parentChildren, metadataName)?.uri ?: localFile?.let { resolvedFile ->
            val target = resolvedFile.parentFile
                ?.let { parent -> File(parent, resolvedFile.name + LOCAL_METADATA_SUFFIX) }
                ?: return@let null
            target.absolutePath.takeIf {
                shouldProbeAbsoluteMetadataSidecarImpl(sourceUri, target)
            }
        }
    }

    internal fun findNearbyLyricReferences(
        context: Context,
        uri: Uri,
        file: File?,
        displayName: String
    ): NearbyLyricReferences {
        return resolveContentSidecarReferences(
            context = context,
            sourceUri = uri,
            file = file,
            displayName = displayName
        ).lyricReferences
    }

    internal fun resolveContentSidecarReferences(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        file: File? = null,
        forMutation: Boolean = false
    ): ContentSidecarReferences {
        val localFile = file.takeUnless {
            shouldUseDocumentSidecarMutation(sourceUri)
        }
        val localFiles = findNearbyLyricFilesImpl(localFile)
        val localReferences = NearbyLyricReferences(
            original = localFiles.original?.absolutePath,
            translated = localFiles.translated?.absolutePath,
            romanized = localFiles.romanized?.absolutePath,
            lookupComplete = localFiles.lookupComplete
        )
        if (!sourceUri.scheme.equals("content", ignoreCase = true)) {
            return ContentSidecarReferences(
                metadataReference = localMetadataReference(localFile),
                lyricReferences = localReferences
            )
        }

        val navigation = documentTree.resolveLocalDocumentNavigation(context, sourceUri)
            ?: return ContentSidecarReferences(
                metadataReference = localMetadataReference(localFile),
                lyricReferences = localReferences
            )
        val parentDocumentId = navigation.parentDocumentId
            ?: return ContentSidecarReferences(
                metadataReference = localMetadataReference(localFile),
                lyricReferences = localReferences
            )
        val baseUri = navigation.treeUri ?: navigation.baseUri
        val mutationParentChildren = if (forMutation) {
            documentTree.queryDocumentChildrenForMutation(context, baseUri, parentDocumentId)
                ?: return ContentSidecarReferences(
                    metadataReference = null,
                    lyricReferences = NearbyLyricReferences(null, null, null),
                    mutationParentChildren = emptyList()
                )
        } else null
        val parentChildren = mutationParentChildren ?: documentTree.queryDocumentChildren(
            context = context,
            baseUri = baseUri,
            parentDocumentId = parentDocumentId
        )
        val audioBaseName = displayName.substringBeforeLast('.', displayName)
        val directReferences = resolveDocumentLyricReferences(
            children = parentChildren,
            baseName = audioBaseName
        )
        val lyricsDirectory = findManagedSidecarDirectory(parentChildren, "Lyrics")
        val nestedChildren = lyricsDirectory?.let {
            documentTree.queryDocumentChildren(context, baseUri, it.documentId)
        }.orEmpty()
        val nestedReferences = resolveDocumentLyricReferences(
            children = nestedChildren,
            baseName = audioBaseName
        )
        val metadataName = displayName + LOCAL_METADATA_SUFFIX
        val metadataReference = findDocumentSidecarChild(parentChildren, metadataName)?.uri
            ?: localMetadataReference(localFile)
        return ContentSidecarReferences(
            metadataReference = metadataReference,
            lyricReferences = NearbyLyricReferences(
                original = nestedReferences.original ?: directReferences.original
                    ?: localFiles.original?.absolutePath,
                translated = nestedReferences.translated ?: directReferences.translated
                    ?: localFiles.translated?.absolutePath,
                romanized = nestedReferences.romanized ?: directReferences.romanized
                    ?: localFiles.romanized?.absolutePath,
                lookupComplete = documentCache.isDocumentChildrenLookupComplete(baseUri, parentDocumentId) &&
                    (lyricsDirectory == null || documentCache.isDocumentChildrenLookupComplete(baseUri, lyricsDirectory.documentId))
            ),
            mutationParentChildren = mutationParentChildren,
            mutationParentChildrenFresh = mutationParentChildren != null
        )
    }

    internal fun resolveCachedEditableLyricsReferences(
        context: Context,
        sourceUri: Uri,
        displayName: String
    ): ContentSidecarReferences? {
        val metadataReference = resolveCachedEditableMetadataReference(
            context, sourceUri, displayName
        ) ?: return null
        val navigation = documentTree.resolveLocalDocumentNavigation(context, sourceUri) ?: return null
        val parentId = navigation.parentDocumentId ?: return null
        val baseUri = navigation.treeUri ?: navigation.baseUri
        val cachedParentChildren = documentCache.readFreshCompleteChildren(baseUri, parentId) ?: return null
        val cachedDirectoryUri = findManagedSidecarDirectory(cachedParentChildren, "Lyrics")?.uri?.toUri()
            ?: return null
        val sourceId = runCatching { DocumentsContract.getDocumentId(sourceUri) }
            .getOrNull() ?: return null
        val source = documentChildFromUri(context, sourceUri, false)
            ?.takeIf { child ->
                !child.isDirectory && child.documentId == sourceId &&
                    child.displayName == displayName
            } ?: return null
        if (findDocumentParentId(context, sourceUri) != parentId) return null
        val lyricsDirectory = documentChildFromUri(context, cachedDirectoryUri, true)?.takeIf { child ->
            child.isDirectory && isManagedSidecarDirectoryNameImpl(child.displayName, "Lyrics") &&
                findDocumentParentId(context, cachedDirectoryUri) == parentId
        } ?: return null
        val verifiedParentChildren = cachedParentChildren.map { child ->
            when (child.uri) {
                source.uri -> source
                lyricsDirectory.uri -> lyricsDirectory
                else -> child
            }
        }
        val adjacent = resolveDocumentLyricReferences(
            verifiedParentChildren, displayName.substringBeforeLast('.', displayName)
        )
        fun validateCachedDocumentReference(reference: String): Boolean {
            val expected = verifiedParentChildren.firstOrNull { it.uri == reference } ?: return false
            val uri = reference.toUri()
            if (uri.authority != sourceUri.authority) return false
            val actual = documentChildFromUri(context, uri, false) ?: return false
            return !actual.isDirectory && actual.documentId == expected.documentId &&
                actual.displayName == expected.displayName && findDocumentParentId(context, uri) == parentId
        }
        if (listOfNotNull(adjacent.original, adjacent.translated, adjacent.romanized)
                .distinct().any { !validateCachedDocumentReference(it) }
        ) return null
        return ContentSidecarReferences(
            metadataReference = metadataReference,
            lyricReferences = adjacent,
            mutationParentChildren = verifiedParentChildren
        )
    }

    internal fun findNearbyCoverReference(
        context: Context,
        uri: Uri,
        file: File?,
        displayName: String,
        parentChildrenForMutation: List<DocumentChild>? = null
    ): String? {
        fun usable(reference: String?): String? {
            return reference?.takeIf { isUsableCoverReference(context, it, embeddedCoverCache) }
        }

        if (uri.scheme.equals("content", ignoreCase = true)) {
            val navigation = documentTree.resolveLocalDocumentNavigation(context, uri)
            val parentId = navigation?.parentDocumentId
            if (navigation != null && parentId != null) {
                val baseUri = navigation.treeUri ?: navigation.baseUri
        val parentChildren = parentChildrenForMutation ?: documentTree.queryDocumentChildren(context, baseUri, parentId)
        val baseName = displayName.substringBeforeLast('.', displayName)
        fun specific(children: Collection<DocumentChild>): String? {
            return imageExtensions.asSequence()
                .flatMap { extension ->
                    children.asSequence().filter { child ->
                        !child.isDirectory &&
                            coverSidecarNameMatches(child.displayName, baseName, extension)
                    }
                }
                .sortedWith(compareBy({
                    if (it.displayName.equals("$baseName.${it.displayName.substringAfterLast('.')}", ignoreCase = true)) {
                        0
                    } else {
                        1
                    }
                }, DocumentChild::displayName))
                .firstOrNull()
                ?.uri
        }
                usable(specific(parentChildren))?.let { return it }
                val coversDirectory = findManagedSidecarDirectory(parentChildren, "Covers")
                val coversChildren = coversDirectory?.let { directory ->
                    documentTree.queryDocumentChildren(context, baseUri, directory.documentId)
                }.orEmpty()
                usable(specific(coversChildren))?.let { return it }
                usable(coverFileNames.firstNotNullOfOrNull { coverName ->
                    imageExtensions.firstNotNullOfOrNull { extension ->
                        parentChildren.firstOrNull { child ->
                            !child.isDirectory && child.displayName.equals(
                                "$coverName.$extension",
                                ignoreCase = true
                            )
                        }?.uri
                    }
                })?.let { return it }
            }
        }
        val localFile = file.takeUnless {
            shouldUseDocumentSidecarMutation(uri)
        }
        return usable(fileCoverLookup.findNearbyCover(localFile)?.toURI()?.toString())
    }

    internal fun copyNearbyLyricSidecars(
        context: Context,
        sourceUri: Uri,
        sourceDisplayName: String,
        targetFile: File
    ) {
        if (!sourceUri.scheme.equals("content", ignoreCase = true)) {
            return
        }
        val references = findNearbyLyricReferences(
            context = context,
            uri = sourceUri,
            file = null,
            displayName = sourceDisplayName
        )
        val targetLyricFiles = findNearbyLyricFilesImpl(targetFile)
        val metadataReference = resolveLocalMetadataReference(
            context = context,
            sourceUri = sourceUri,
            file = null,
            displayName = sourceDisplayName
        )
        if (metadataReference != null) {
            copyLyricReference(
                context = context,
                reference = metadataReference,
                target = File(targetFile.parentFile ?: return, targetFile.name + LOCAL_METADATA_SUFFIX)
            )
        }
        listOf(
            Triple(references.original, targetLyricFiles.original, ""),
            Triple(references.translated, targetLyricFiles.translated, "_trans"),
            Triple(references.romanized, targetLyricFiles.romanized, "_roma")
        ).forEach { (reference, existingTarget, suffix) ->
            if (reference == null || existingTarget != null) {
                return@forEach
            }
            copyLyricReference(
                context = context,
                reference = reference,
                target = File(
                    targetFile.parentFile ?: return@forEach,
                    "${targetFile.nameWithoutExtension}$suffix.lrc"
                )
            )
        }
    }
}

internal fun JSONObject.optPresentLocalMetadataString(fieldName: String): String? {
    if (!has(fieldName) || isNull(fieldName)) return null
    return optString(fieldName)
}

internal fun shouldProbeAbsoluteMetadataSidecarImpl(
    sourceUri: Uri?,
    metadataFile: File
): Boolean {
    if (sourceUri?.let(::isExternalStorageDocumentUri) == true) return false
    if (!isReadableLocalFile(metadataFile)) return false
    if (sourceUri?.let(::isMediaStoreUri) != true) return true
    val legacyRoot = LEGACY_DOWNLOAD_ROOT.trimEnd(File.separatorChar)
    val path = metadataFile.absolutePath
    return path != legacyRoot && !path.startsWith(legacyRoot + File.separator)
}

internal fun shouldProbeRetrieverTextMetadataImpl(
    sourceReference: String?,
    file: File?
): Boolean {
    val normalized = sourceReference?.trim()?.lowercase(Locale.ROOT) ?: return true
    val isMediaStoreReference = normalized.startsWith("content://media/") ||
        normalized.startsWith("content://com.android.providers.media.documents/")
    if (!isMediaStoreReference) return true
    return file?.let(::isReadableLocalFile) == true
}

internal fun parseLocalMetadataSidecarImpl(
    reference: String,
    raw: String
): LocalMetadataSidecar? {
    return runCatching {
        val root = JSONObject(raw)
        LocalMetadataSidecar(
            reference = reference,
            sourceModifiedAtMs = root.optPositiveLong("sourceModifiedAtMs"),
            name = root.optPresentLocalMetadataString("name"),
            artist = root.optPresentLocalMetadataString("artist"),
            album = root.optPresentLocalMetadataString("album")
                ?: root.optPresentLocalMetadataString("identityAlbum"),
            customName = root.optPresentLocalMetadataString("customName"),
            customArtist = root.optPresentLocalMetadataString("customArtist"),
            originalName = root.optPresentLocalMetadataString("originalName"),
            originalArtist = root.optPresentLocalMetadataString("originalArtist"),
            stableKey = root.optPresentLocalMetadataString("stableKey"),
            songId = root.optNonZeroLong("songId"),
            channelId = root.optPresentLocalMetadataString("channelId"),
            audioId = root.optPresentLocalMetadataString("audioId"),
            subAudioId = root.optPresentLocalMetadataString("subAudioId"),
            youtubeContentLabel = YouTubeContentLabel.fromName(root.optPresentLocalMetadataString("youtubeContentLabel")),
            playlistContextId = root.optPresentLocalMetadataString("playlistContextId"),
            coverPath = root.optPresentLocalMetadataString("coverPath"),
            coverUrl = root.optPresentLocalMetadataString("coverUrl"),
            originalCoverUrl = root.optPresentLocalMetadataString("originalCoverUrl"),
            customCoverUrl = root.optPresentLocalMetadataString("customCoverUrl"),
            durationMs = root.optLong("durationMs").coerceAtLeast(0L),
            hasLyricOverride = root.hasAnyKey("matchedLyric", "originalLyric"),
            hasTranslatedLyricOverride = root.hasAnyKey("matchedTranslatedLyric", "originalTranslatedLyric"),
            hasRomanizedLyricOverride = root.hasAnyKey("matchedRomanizedLyric", "originalRomanizedLyric"),
            matchedLyric = root.optPresentLocalMetadataString("matchedLyric"),
            matchedTranslatedLyric = root.optPresentLocalMetadataString(
                "matchedTranslatedLyric"
            ),
            originalLyric = root.optPresentLocalMetadataString("originalLyric"),
            originalTranslatedLyric = root.optPresentLocalMetadataString(
                "originalTranslatedLyric"
            ),
            matchedRomanizedLyric = root.optPresentLocalMetadataString(
                "matchedRomanizedLyric"
            ),
            originalRomanizedLyric = root.optPresentLocalMetadataString(
                "originalRomanizedLyric"
            )
        )
    }.onFailure {
        NPLogger.w(LOCAL_MEDIA_TAG, "parse local metadata sidecar failed for $reference: ${it.message}")
    }.getOrNull()
}

private fun JSONObject.optPositiveLong(key: String): Long? = optLong(key).takeIf { it > 0L }

private fun JSONObject.optNonZeroLong(key: String): Long? = optLong(key).takeIf { has(key) && it != 0L }

private fun JSONObject.hasAnyKey(vararg keys: String): Boolean = keys.any(::has)

internal fun buildLocalLyricsMetadataJsonImpl(
    existingRaw: String?,
    song: SongItem,
    clearMissingLyricFields: Boolean = false
): String {
    val root = existingRaw
        ?.takeIf(String::isNotBlank)
        ?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?: JSONObject()
    if (root.optLong("sourceModifiedAtMs", 0L) <= 0L) {
        song.sourceModifiedAtMs?.takeIf { it > 0L }?.let { root.put("sourceModifiedAtMs", it) }
    }
    updateLyricMetadataField(
        root = root,
        matchedKey = "matchedLyric",
        originalKey = "originalLyric",
        matchedValue = song.matchedLyric,
        originalValue = song.originalLyric,
        clearMissing = clearMissingLyricFields
    )
    updateLyricMetadataField(
        root = root,
        matchedKey = "matchedTranslatedLyric",
        originalKey = "originalTranslatedLyric",
        matchedValue = song.matchedTranslatedLyric,
        originalValue = song.originalTranslatedLyric,
        clearMissing = clearMissingLyricFields
    )
    updateLyricMetadataField(
        root = root,
        matchedKey = "matchedRomanizedLyric",
        originalKey = "originalRomanizedLyric",
        matchedValue = song.matchedRomanizedLyric,
        originalValue = song.originalRomanizedLyric,
        clearMissing = clearMissingLyricFields
    )
    updateRestorableLocalMetadataOverrides(root, song, writeMetadata = false,
        writeLyrics = true, clearMissingLyrics = clearMissingLyricFields)
    return root.toString()
}

internal fun buildEditableLocalMetadataJsonImpl(
    existingRaw: String?,
    song: SongItem,
    writeLyrics: Boolean,
    coverReference: String?,
    clearCoverReference: Boolean
): String {
    val root = existingRaw
        ?.takeIf(String::isNotBlank)
        ?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?: JSONObject()

    fun putValue(key: String, value: Any?) {
        if (value == null) {
            root.remove(key)
        } else {
            root.put(key, value)
        }
    }

    putValue("name", song.name)
    putValue("artist", song.artist)
    putValue("album", song.album)
    putValue("customName", song.customName)
    putValue("customArtist", song.customArtist)
    putValue("originalName", song.originalName)
    putValue("originalArtist", song.originalArtist)
    putValue("coverUrl", song.coverUrl)
    putValue("customCoverUrl", song.customCoverUrl)
    putValue("originalCoverUrl", song.originalCoverUrl)
    putValue("mediaUri", song.mediaUri)
    putValue("localFilePath", song.localFilePath)
    val stableKey = song.songStableKey()
    if (song.youtubeContentLabel != null || root.optPresentLocalMetadataString("stableKey") != stableKey) {
        putValue("youtubeContentLabel", song.youtubeContentLabel?.name)
    }
    putValue("stableKey", stableKey)
    putValue("songId", song.id)
    putValue("channelId", song.channelId)
    putValue("audioId", song.audioId)
    putValue("subAudioId", song.subAudioId)
    putValue("playlistContextId", song.playlistContextId)
    putValue("durationMs", song.durationMs)

    if (clearCoverReference) {
        root.remove("coverPath")
    } else if (coverReference != null) {
        putValue("coverPath", coverReference)
    }

    if (writeLyrics) {
        // 完整回写使用与音频和歌词侧载相同的当前值，已确认的空基线不能留下旧覆盖
        updateLyricMetadataField(
            root = root,
            matchedKey = "matchedLyric",
            originalKey = "originalLyric",
            matchedValue = song.matchedLyric ?: song.originalLyric,
            originalValue = song.originalLyric,
            clearMissing = true
        )
        updateLyricMetadataField(
            root = root,
            matchedKey = "matchedTranslatedLyric",
            originalKey = "originalTranslatedLyric",
            matchedValue = song.matchedTranslatedLyric ?: song.originalTranslatedLyric,
            originalValue = song.originalTranslatedLyric,
            clearMissing = true
        )
        updateLyricMetadataField(
            root = root,
            matchedKey = "matchedRomanizedLyric",
            originalKey = "originalRomanizedLyric",
            matchedValue = song.matchedRomanizedLyric ?: song.originalRomanizedLyric,
            originalValue = song.originalRomanizedLyric,
            clearMissing = true
        )
        putValue("matchedLyricSource", song.matchedLyricSource?.name)
        putValue("matchedSongId", song.matchedSongId)
        putValue("userLyricOffsetMs", song.userLyricOffsetMs)
    }
    updateRestorableLocalMetadataOverrides(root, song, writeMetadata = true,
        writeLyrics = writeLyrics, clearMissingLyrics = true)
    return root.toString()
}

private fun updateRestorableLocalMetadataOverrides(
    root: JSONObject,
    song: SongItem,
    writeMetadata: Boolean,
    writeLyrics: Boolean,
    clearMissingLyrics: Boolean
) {
    val restorable = root.optJSONObject("restorableMetadata") ?: return
    val overrides = restorable.optJSONObject("overrides") ?: JSONObject().also {
        restorable.put("overrides", it)
    }
    fun update(key: String, value: Any?) {
        if (value == null) overrides.remove(key) else overrides.put(key, value)
    }
    // 下载目录也读取嵌套覆盖值，必须与本次侧载提交一起更新，避免恢复后读回旧值
    if (writeMetadata) {
        update("title", song.customName)
        update("artist", song.customArtist)
        update("coverReference", song.customCoverUrl)
    }
    if (writeLyrics) {
        fun updateLyric(key: String, value: String?) {
            if (value != null || clearMissingLyrics) update(key, value)
        }
        updateLyric("originalLyric", song.matchedLyric)
        updateLyric("translatedLyric", song.matchedTranslatedLyric)
        updateLyric("romanizedLyric", song.matchedRomanizedLyric)
        update("userLyricOffsetMs", song.userLyricOffsetMs)
        root.put("userLyricOffsetMs", song.userLyricOffsetMs)
    }
}

internal fun updateLyricMetadataField(
    root: JSONObject,
    matchedKey: String,
    originalKey: String,
    matchedValue: String?,
    originalValue: String?,
    clearMissing: Boolean
) {
    matchedValue?.let { root.put(matchedKey, it) }
    originalValue?.let { root.put(originalKey, it) }
    if (clearMissing && matchedValue == null && originalValue == null) {
        root.remove(matchedKey)
        root.remove(originalKey)
    }
}

internal fun selectCachedEditableMetadataReference(
    snapshot: DownloadLibrarySnapshot?,
    sourceReference: String,
    displayName: String
): String? {
    if (snapshot?.rootEntriesComplete != true) return null
    val audio = snapshot.audioEntriesByLookupKey[sourceReference]
    if (audio == null || !isCachedEditableAudio(audio, sourceReference, displayName)) return null
    return contentMetadataReference(snapshot.metadataEntriesByAudioName[displayName], displayName)
}

private fun isCachedEditableAudio(
    audio: DownloadLibraryEntry,
    sourceReference: String,
    displayName: String
): Boolean {
    return !audio.isPendingAudioWrite && audio.name == displayName &&
        (sourceReference == audio.reference || sourceReference == audio.mediaUri)
}

private fun contentMetadataReference(metadata: DownloadLibraryEntry?, displayName: String): String? {
    if (metadata == null || metadata.name != displayName + LOCAL_METADATA_SUFFIX) return null
    return metadata.reference.takeIf { it.startsWith("content://", ignoreCase = true) }
}

internal fun resolveCachedEditableMetadataReference(
    context: Context,
    sourceUri: Uri,
    displayName: String
): String? {
    if (!sourceUri.scheme.equals("content", ignoreCase = true) ||
        !shouldUseDocumentSidecarMutation(sourceUri) &&
        !DocumentsContract.isDocumentUri(context, sourceUri) &&
        !DocumentsContract.isTreeUri(sourceUri)
    ) return null
    val reference = selectCachedEditableMetadataReference(
        snapshot = LocalMediaHostAccess.downloads.cachedDownloadLibrarySnapshot(
            context, restorePersisted = false
        ),
        sourceReference = sourceUri.toString(),
        displayName = displayName
    ) ?: return null
    val metadataUri = reference.toUri()
    if (metadataUri.authority != sourceUri.authority) return null
    val sourceParentId = findDocumentParentId(context, sourceUri) ?: return null
    if (sourceParentId != findDocumentParentId(context, metadataUri)) return null
    fun actualName(uri: Uri): String? = try {
        context.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
    if (actualName(sourceUri) != displayName ||
        actualName(metadataUri) != displayName + LOCAL_METADATA_SUFFIX
    ) return null
    return reference
}
