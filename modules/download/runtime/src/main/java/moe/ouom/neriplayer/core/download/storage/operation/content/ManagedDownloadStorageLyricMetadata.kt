package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.facade.resolveManagedAudioDisplayName
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal class ManagedDownloadStorageLyricsFastMetadata(
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry
) {
    internal fun readDownloadedMetadataFast(
        context: Context,
        root: RootHandle,
        song: SongItem,
        audioName: String? = null
    ): DownloadedAudioMetadata? {
        val resolvedAudioName = audioName
            ?: resolveManagedAudioDisplayName(context, song)
            ?: return null
        val metadataName = "$resolvedAudioName$METADATA_SUFFIX"
        val entry = when (root) {
            is RootHandle.FileRoot -> {
                val candidates = buildList {
                    add(File(root.dir, metadataName))
                    root.dir.listFiles()
                        ?.filter { file ->
                            ManagedDownloadTreeNaming.metadataNameOrdinal(
                                actualName = file.name,
                                audioName = resolvedAudioName
                            ) != null
                        }
                        ?.sortedWith(
                            compareBy<File>(
                                { ManagedDownloadTreeNaming.metadataNameOrdinal(it.name, resolvedAudioName) ?: Int.MAX_VALUE },
                                { it.name }
                            )
                        )
                        ?.forEach(::add)
                    song.localFilePath
                        ?.takeIf { it.startsWith("/") }
                        ?.let(::File)
                    ?.parentFile
                        ?.let { parent ->
                            add(File(parent, metadataName))
                            parent.listFiles()
                                ?.filter { file ->
                                    ManagedDownloadTreeNaming.metadataNameOrdinal(file.name, resolvedAudioName) != null
                                }
                                ?.sortedWith(
                                    compareBy<File>(
                                        { ManagedDownloadTreeNaming.metadataNameOrdinal(it.name, resolvedAudioName) ?: Int.MAX_VALUE },
                                        { it.name }
                                    )
                                )
                                ?.forEach(::add)
                        }
                }
                candidates.firstOrNull { it.isFile }
                    ?.toStoredEntry()
            }
            is RootHandle.TreeRoot -> {
                findTreeSiblingByNameFast(
                    context = context,
                    root = root,
                    song = song,
                    childName = metadataName,
                    nameMatches = { actualName ->
                        ManagedDownloadTreeNaming.metadataNameOrdinal(actualName, resolvedAudioName) != null
                    }
                )
                    ?: treeChildRegistry.peekTreeChild(root.tree, metadataName)
                        ?.toStoredEntry()
            }
        } ?: return null
        return readTextInternal(context, entry.reference)
            ?.let(::parseDownloadedAudioMetadataJson)
    }

    internal fun findTreeSiblingByNameFast(
        context: Context,
        root: RootHandle.TreeRoot,
        song: SongItem,
        childName: String,
        nameMatches: (String) -> Boolean = { actualName ->
            actualName.equals(childName, ignoreCase = true)
        }
    ): StoredEntry? {
        val parent = findTreeParentDocumentFast(context, root, song) ?: return null
        val children = try {
            treeChildRegistry.cachedTreeChildren(
                context = context,
                parent = parent,
                maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
            )
        } catch (error: SecurityException) {
            throw error
        } catch (error: Exception) {
            NPLogger.d(
                "ManagedDownloadLyricsPerf",
                "fast lyric sibling query failed parent=${parent.uri}, " +
                    "error=${error.message}"
            )
            emptyList()
        }
        return children
            .firstOrNull { child -> nameMatches(child.name) }
            ?.toStoredEntry()
    }
}

internal fun findTreeParentDocumentFast(
    context: Context,
    root: RootHandle.TreeRoot,
    song: SongItem
): DocumentFile? {
    val sourceUri = listOfNotNull(song.mediaUri, song.localFilePath)
        .firstOrNull { it.startsWith("content://", ignoreCase = true) }
        ?.let { runCatching { it.toUri() }.getOrNull() }
        ?: return null
    val path = try {
        DocumentsContract.findDocumentPath(context.contentResolver, sourceUri)?.path
    } catch (error: SecurityException) {
        throw error
    } catch (error: Exception) {
        NPLogger.d(
            "ManagedDownloadLyricsPerf",
            "fast lyric parent path failed source=$sourceUri, error=${error.message}"
        )
        null
    } ?: return null
    val treeDocumentId = try {
        DocumentsContract.getTreeDocumentId(root.tree.uri)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    }
    if (treeDocumentId == null || path.firstOrNull() != treeDocumentId) {
        NPLogger.d(
            "ManagedDownloadLyricsPerf",
            "fast lyric parent path mismatch root=$treeDocumentId, path=$path, " +
                "source=$sourceUri"
        )
        return null
    }
    val parentDocumentId = path.dropLast(1).lastOrNull()?.takeIf(String::isNotBlank)
        ?: return null
    val parentUri = try {
        DocumentsContract.buildDocumentUriUsingTree(root.tree.uri, parentDocumentId)
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        null
    } ?: return null
    return (
        // 保留 provider 返回的父文档 URI, 避免 fromTreeUri 将不规范 provider 的子目录折叠到根
        DocumentFile.fromSingleUri(context, parentUri)
            ?: DocumentFile.fromTreeUri(context, parentUri)
        ).also { parent ->
            if (parent == null) {
                NPLogger.d(
                    "ManagedDownloadLyricsPerf",
                    "fast lyric parent document unresolved uri=$parentUri, source=$sourceUri"
                )
            }
        }
}
