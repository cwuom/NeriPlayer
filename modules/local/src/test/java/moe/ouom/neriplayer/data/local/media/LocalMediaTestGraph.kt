package moe.ouom.neriplayer.data.local.media

import moe.ouom.neriplayer.data.local.media.cover.CoverLookupCache
import moe.ouom.neriplayer.data.local.media.cover.DirectoryFileIndexCache
import moe.ouom.neriplayer.data.local.media.cover.EmbeddedCoverCache
import moe.ouom.neriplayer.data.local.media.cover.FileCoverLookup
import moe.ouom.neriplayer.data.local.media.cover.LocalCoverResolver
import moe.ouom.neriplayer.data.local.media.document.DocumentTree
import moe.ouom.neriplayer.data.local.media.document.DocumentTreeCache
import moe.ouom.neriplayer.data.local.media.document.LocalAssetCacheInvalidation
import moe.ouom.neriplayer.data.local.media.inspection.LocalMediaScanner
import moe.ouom.neriplayer.data.local.media.lyrics.AndroidEmbeddedLyricsProbe
import moe.ouom.neriplayer.data.local.media.lyrics.EmbeddedLyricsProbe
import moe.ouom.neriplayer.data.local.media.lyrics.LocalLyricsReader
import moe.ouom.neriplayer.data.local.media.lyrics.LyricsInspectionLog
import moe.ouom.neriplayer.data.local.media.lyrics.LyricsLookupCache
import moe.ouom.neriplayer.data.local.media.metadata.DocumentSidecarWriter
import moe.ouom.neriplayer.data.local.media.metadata.EditableMediaTargets
import moe.ouom.neriplayer.data.local.media.metadata.LocalSidecarWriter
import moe.ouom.neriplayer.data.local.media.sidecar.ContentSidecarLookup
import moe.ouom.neriplayer.data.local.media.tags.EditableMetadataWriter
import moe.ouom.neriplayer.data.local.media.tags.EmbeddedTagTransaction

internal class LocalMediaTestGraph {
    val documentCache = DocumentTreeCache()
    val documentTree = DocumentTree(documentCache)
    val embeddedCoverCache = EmbeddedCoverCache()
    val coverCache = CoverLookupCache(embeddedCoverCache)
    val directoryIndex = DirectoryFileIndexCache()
    val fileCoverLookup = FileCoverLookup(coverCache, directoryIndex)
    private val lyricsCache = LyricsLookupCache()
    private val lyricsLog = LyricsInspectionLog()
    val cacheInvalidation = LocalAssetCacheInvalidation(coverCache, directoryIndex, documentCache, lyricsCache)
    val sidecarLookup = ContentSidecarLookup(documentTree, documentCache, fileCoverLookup, embeddedCoverCache)
    val coverResolver = LocalCoverResolver(sidecarLookup, coverCache, documentCache, embeddedCoverCache)
    val editableTargets = EditableMediaTargets(documentTree)
    val documentSidecarWriter = DocumentSidecarWriter(sidecarLookup, documentTree, documentCache, cacheInvalidation)
    val sidecarWriter = LocalSidecarWriter(
        sidecarLookup, documentSidecarWriter, documentTree, editableTargets, fileCoverLookup, cacheInvalidation
    )
    val lyricsReader = lyricsReader(AndroidEmbeddedLyricsProbe)
    val scanner = scanner(AndroidEmbeddedLyricsProbe)

    fun lyricsReader(probe: EmbeddedLyricsProbe): LocalLyricsReader =
        LocalLyricsReader(sidecarLookup, cacheInvalidation, lyricsLog, lyricsCache, probe)

    fun scanner(probe: EmbeddedLyricsProbe): LocalMediaScanner =
        LocalMediaScanner(sidecarLookup, embeddedCoverCache, coverResolver, probe)

    fun metadataWriter(embeddedTags: EmbeddedTagTransaction): EditableMetadataWriter =
        EditableMetadataWriter(
            sidecarLookup, documentSidecarWriter, editableTargets, embeddedTags, cacheInvalidation, sidecarWriter
        )
}
