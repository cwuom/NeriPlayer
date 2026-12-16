package moe.ouom.neriplayer.core.download.storage.operation.content

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.DownloadedLyricsBundle
import moe.ouom.neriplayer.core.download.LyricKind
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.naming.candidateManagedDownloadBaseNames
import moe.ouom.neriplayer.core.download.storage.LEGACY_DOWNLOAD_ROOT_PATH
import moe.ouom.neriplayer.core.download.storage.LYRIC_SUBDIRECTORY
import moe.ouom.neriplayer.core.download.storage.TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.facade.normalizeManagedAudioFileName
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.ManagedDownloadStorageSettings
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootHandle as RootHandle
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.data.model.SongItem

internal class ManagedDownloadStorageLyricsSidecarLookup(
    private val settings: ManagedDownloadStorageSettings,
    private val treeChildRegistry: ManagedDownloadTreeChildRegistry
) {
    internal fun resolveLyricsBundleFromEntries(
        song: SongItem,
        candidateBaseNames: List<String> = buildManagedLyricBaseNames(song),
        lyricEntries: Collection<StoredEntry>,
        readText: (String) -> String?
    ): DownloadedLyricsBundle {
        return resolveLyricsBundleFromEntriesImpl(song, candidateBaseNames, lyricEntries, readText)
    }

    internal fun resolveLyricsBundleFromEntriesImpl(
        song: SongItem,
        candidateBaseNames: List<String> = buildManagedLyricBaseNames(song),
        lyricEntries: Collection<StoredEntry>,
        readText: (String) -> String?
    ): DownloadedLyricsBundle {
        val entriesByName = lyricEntries
            .asSequence()
            .filterNot(StoredEntry::isDirectory)
            .associateBy { it.name.lowercase() }

        fun read(kind: LyricKind): Pair<String?, Boolean> {
            val names = ManagedDownloadStorageNaming.buildLyricCandidateNames(
                songId = song.id.takeIf { it > 0L },
                candidateBaseNames = candidateBaseNames,
                kind = when (kind) {
                    LyricKind.ORIGINAL -> ManagedDownloadStorageNaming.LyricKind.ORIGINAL
                    LyricKind.TRANSLATED -> ManagedDownloadStorageNaming.LyricKind.TRANSLATED
                    LyricKind.ROMANIZED -> ManagedDownloadStorageNaming.LyricKind.ROMANIZED
                }
            )
            names.firstNotNullOfOrNull { name ->
                val entry = entriesByName[name.lowercase()] ?: return@firstNotNullOfOrNull null
                readText(entry.reference)?.let { content -> content to true }
            }?.let { return it }
            return null to false
        }

        val original = read(LyricKind.ORIGINAL)
        val translated = read(LyricKind.TRANSLATED)
        val romanized = read(LyricKind.ROMANIZED)
        return DownloadedLyricsBundle(
            lyric = original.first,
            translatedLyric = translated.first,
            romanizedLyric = romanized.first,
            hasOriginalSidecar = original.second,
            hasTranslatedSidecar = translated.second,
            hasRomanizedSidecar = romanized.second
        )
    }

    private data class LyricDirectoriesResult(
        val directories: List<DocumentFile>,
        val cacheIncomplete: Boolean
    )

    private fun findLyricDirectories(
        context: Context,
        lyricParents: List<DocumentFile>,
        forceRefresh: Boolean
    ): LyricDirectoriesResult {
        var cacheIncomplete = false
        val directories = lyricParents.asSequence()
            .mapNotNull { parent ->
                val children = try {
                    if (forceRefresh) {
                        treeChildRegistry.refreshTreeChildren(context, parent)
                    } else {
                        treeChildRegistry.cachedTreeChildren(
                            context = context,
                            parent = parent,
                            maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
                        )
                    }
                } catch (error: SecurityException) {
                    throw error
                } catch (error: Exception) {
                    NPLogger.fallback("ManagedDownloadLyricsPerf", "枚举歌词父目录失败: ${parent.uri}", error)
                    emptyList()
                }
                if (!forceRefresh && treeChildRegistry.peekTreeChildren(parent) == null) {
                    // 提供方返回不完整时不能把结果当作歌词不存在来缓存
                    cacheIncomplete = true
                }
                children.firstOrNull { child ->
                    child.isDirectory && child.name.equals(LYRIC_SUBDIRECTORY, ignoreCase = true)
                }?.let { directory ->
                    treeChildRegistry.toDocumentFile(context, parent, directory)
                        // 部分 provider 不声明标准 DocumentProvider, 但仍支持树子项查询
                        ?: DocumentFile.fromSingleUri(context, directory.documentUri)
                }
            }
            .distinctBy { directory -> directory.uri.toString() }
            .toList()
        return LyricDirectoriesResult(
            directories = directories,
            cacheIncomplete = cacheIncomplete
        )
    }

    private fun mergeSidecarBundles(
        primary: DownloadedLyricsBundle,
        fallback: DownloadedLyricsBundle
    ): DownloadedLyricsBundle {
        return DownloadedLyricsBundle(
            lyric = if (primary.hasOriginalSidecar) primary.lyric else fallback.lyric,
            translatedLyric = if (primary.hasTranslatedSidecar) {
                primary.translatedLyric
            } else {
                fallback.translatedLyric
            },
            romanizedLyric = if (primary.hasRomanizedSidecar) {
                primary.romanizedLyric
            } else {
                fallback.romanizedLyric
            },
            hasOriginalSidecar = primary.hasOriginalSidecar || fallback.hasOriginalSidecar,
            hasTranslatedSidecar = primary.hasTranslatedSidecar || fallback.hasTranslatedSidecar,
            hasRomanizedSidecar = primary.hasRomanizedSidecar || fallback.hasRomanizedSidecar
        )
    }

    internal fun readLyricsFromCachedTreeFast(
        context: Context,
        root: RootHandle.TreeRoot,
        song: SongItem,
        candidateBaseNames: List<String>,
        alreadyRead: Set<LyricKind>
    ): Map<LyricKind, Pair<String, Boolean>> {
        if (alreadyRead.size >= LyricKind.entries.size) {
            return emptyMap()
        }

        val lyricParents = listOf(root.tree, findTreeParentDocumentFast(context, root, song))
            .filterNotNull()
            .distinctBy { parent -> parent.uri.toString() }

        fun readBundle(
            lyricDirectories: List<DocumentFile>,
            forceRefresh: Boolean
        ): DownloadedLyricsBundle {
            return lyricDirectories.fold(DownloadedLyricsBundle(null, null, null)) { bundle, directory ->
                val entries = try {
                    val children = if (forceRefresh) {
                        treeChildRegistry.refreshTreeChildren(context, directory)
                    } else {
                        treeChildRegistry.cachedTreeChildren(
                            context = context,
                            parent = directory,
                            maxCacheAgeMs = TREE_CHILDREN_CACHE_VALIDATE_INTERVAL_MS
                        )
                    }
                    children.map { child -> child.toStoredEntry() }
                } catch (error: SecurityException) {
                    throw error
                } catch (error: Exception) {
                    NPLogger.fallback("ManagedDownloadLyricsPerf", "枚举歌词目录失败: ${directory.uri}", error)
                    emptyList()
                }
                mergeSidecarBundles(
                    primary = bundle,
                    fallback = resolveLyricsBundleFromEntries(
                        song = song,
                        candidateBaseNames = candidateBaseNames,
                        lyricEntries = entries,
                        readText = { reference -> readTextInternal(context, reference) }
                    )
                )
            }
        }

        fun hasAnySidecar(bundle: DownloadedLyricsBundle): Boolean {
            return bundle.hasOriginalSidecar ||
                bundle.hasTranslatedSidecar ||
                bundle.hasRomanizedSidecar
        }

        fun toResult(bundle: DownloadedLyricsBundle): Map<LyricKind, Pair<String, Boolean>> {
            return buildMap {
                if (LyricKind.ORIGINAL !in alreadyRead && bundle.hasOriginalSidecar) {
                    put(LyricKind.ORIGINAL, bundle.lyric.orEmpty() to true)
                }
                if (LyricKind.TRANSLATED !in alreadyRead && bundle.hasTranslatedSidecar) {
                    put(LyricKind.TRANSLATED, bundle.translatedLyric.orEmpty() to true)
                }
                if (LyricKind.ROMANIZED !in alreadyRead && bundle.hasRomanizedSidecar) {
                    put(LyricKind.ROMANIZED, bundle.romanizedLyric.orEmpty() to true)
                }
            }
        }

        val cachedDirectories = findLyricDirectories(context, lyricParents, forceRefresh = false)
        val cachedBundle = readBundle(cachedDirectories.directories, forceRefresh = false)
        if (hasAnySidecar(cachedBundle) && !cachedDirectories.cacheIncomplete) {
            return toResult(cachedBundle)
        }

        NPLogger.d(
            "ManagedDownloadLyricsPerf",
            "fast lyric negative cache refresh root=${root.tree.uri}, " +
                "directories=${cachedDirectories.directories.size}, " +
                "cacheIncomplete=${cachedDirectories.cacheIncomplete}, " +
                "source=${song.mediaUri}"
        )
        val refreshedDirectories = findLyricDirectories(context, lyricParents, forceRefresh = true)
        val refreshedBundle = readBundle(refreshedDirectories.directories, forceRefresh = true)
        if (!hasAnySidecar(refreshedBundle)) {
            NPLogger.d(
                "ManagedDownloadLyricsPerf",
                "fast lyric refresh miss root=${root.tree.uri}, " +
                    "directories=${refreshedDirectories.directories.size}, " +
                    "source=${song.mediaUri}"
            )
        }
        return toResult(refreshedBundle)
    }

    internal fun buildManagedLyricBaseNames(
        song: SongItem,
        audioName: String? = null
    ): List<String> {
        val fileName = audioName
            ?: normalizeManagedAudioFileName(song.localFileName)
            ?: normalizeManagedAudioFileName(song.localFilePath)
            ?: normalizeManagedAudioFileName(song.mediaUri)
        val fileBaseName = fileName
            ?.substringBeforeLast('.', fileName)
            ?.takeIf(String::isNotBlank)
        return buildList {
            addAll(candidateManagedDownloadBaseNames(song, settings.fileNameTemplate))
            fileBaseName?.let { addAll(candidateManagedDownloadBaseNames(it)) }
        }.distinct()
    }
}

internal fun readLyricsFromFileRootFast(
    context: Context,
    root: RootHandle.FileRoot,
    song: SongItem,
    candidateBaseNames: List<String>,
    alreadyRead: Set<LyricKind>
): Map<LyricKind, Pair<String, Boolean>> {
    val directories = buildList {
        add(File(root.dir, LYRIC_SUBDIRECTORY))
        add(root.dir)
        song.localFilePath
            ?.takeIf { it.startsWith("/") }
            ?.let { path ->
                val parent = File(path).parentFile
                if (parent != null) {
                    add(File(parent, LYRIC_SUBDIRECTORY))
                    add(parent)
                }
                val legacyRoot = File(LEGACY_DOWNLOAD_ROOT_PATH)
                if (isPathInside(path, legacyRoot.absolutePath)) {
                    add(File(legacyRoot, LYRIC_SUBDIRECTORY))
                }
            }
    }.distinctBy(File::getAbsolutePath)

    return readLyricsFromNamedFiles(
        context = context,
        directories = directories,
        candidateBaseNames = candidateBaseNames,
        alreadyRead = alreadyRead
    )
}

internal fun readLyricsFromNamedFiles(
    context: Context,
    directories: Collection<File>,
    candidateBaseNames: List<String>,
    alreadyRead: Set<LyricKind>
): Map<LyricKind, Pair<String, Boolean>> {
    fun read(kind: LyricKind): Pair<String, Boolean>? {
        if (kind in alreadyRead) return null
        val names = ManagedDownloadStorageNaming.buildLyricCandidateNames(
            songId = null,
            candidateBaseNames = candidateBaseNames,
            kind = when (kind) {
                LyricKind.ORIGINAL -> ManagedDownloadStorageNaming.LyricKind.ORIGINAL
                LyricKind.TRANSLATED -> ManagedDownloadStorageNaming.LyricKind.TRANSLATED
                LyricKind.ROMANIZED -> ManagedDownloadStorageNaming.LyricKind.ROMANIZED
            }
        )
        names.firstNotNullOfOrNull { name ->
            directories.asSequence()
                .map { directory -> File(directory, name) }
                .firstOrNull(File::isFile)
                ?.let { file ->
                    readTextInternal(context, file.absolutePath)
                        ?.let { content -> content to true }
                }
        }?.let { return it }
        return null
    }

    return buildMap {
        read(LyricKind.ORIGINAL)?.let { put(LyricKind.ORIGINAL, it) }
        read(LyricKind.TRANSLATED)?.let { put(LyricKind.TRANSLATED, it) }
        read(LyricKind.ROMANIZED)?.let { put(LyricKind.ROMANIZED, it) }
    }
}
