package moe.ouom.neriplayer.core.download.host.media

import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import android.content.Context
import java.io.File
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.data.model.download.naming.ParsedManagedDownloadFileName
import moe.ouom.neriplayer.core.download.naming.candidateManagedDownloadFileNameTemplates
import moe.ouom.neriplayer.core.download.naming.parseManagedDownloadBaseName
import moe.ouom.neriplayer.core.download.storage.root.ManagedDownloadRootResolver
import moe.ouom.neriplayer.core.download.storage.snapshot.CURRENT_SNAPSHOT_CACHE_FILE_NAME
import moe.ouom.neriplayer.data.local.media.source.LocalMediaCoverAccess
import moe.ouom.neriplayer.data.local.media.source.LocalMediaDownloadAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadLibraryEntry
import moe.ouom.neriplayer.data.model.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.storage.facade.isKnownManagedDownloadDocumentId as storageIsKnownManagedDownloadDocumentId
import moe.ouom.neriplayer.core.download.storage.facade.isManagedDownloadRelativePath as storageIsManagedDownloadRelativePath
import moe.ouom.neriplayer.core.download.storage.facade.resolveManagedAudioDisplayName as storageResolveManagedAudioDisplayName

// 三个同名顶层函数用别名导入：不加别名时成员函数会解析成自身，无限递归
object AndroidLocalMediaDownloads : LocalMediaDownloadAccess {
    override val snapshotCacheFileName: String
        get() = CURRENT_SNAPSHOT_CACHE_FILE_NAME

    override fun defaultRootDirectory(context: Context): File = ManagedDownloadRootResolver.defaultRootDirectory(context)
    override fun configuredDirectoryUri(): String? = ManagedDownloadStorage.configuredDirectoryUri()
    override fun currentDownloadFileNameTemplate(): String? = ManagedDownloadStorage.currentDownloadFileNameTemplate()
    override fun cachedDownloadLibrarySnapshot(context: Context, restorePersisted: Boolean): DownloadLibrarySnapshot? =
        ManagedDownloadStorage.cachedDownloadLibrarySnapshot(context, restorePersisted)

    override suspend fun buildDownloadLibrarySnapshot(context: Context, forceRefresh: Boolean): DownloadLibrarySnapshot =
        ManagedDownloadStorage.buildDownloadLibrarySnapshot(context, forceRefresh)

    override fun peekDownloadedAudio(song: SongItem): DownloadLibraryEntry? = ManagedDownloadStorage.peekDownloadedAudio(song)
    override fun peekCoverReference(audio: DownloadLibraryEntry): String? {
        require(audio is StoredEntry)
        return ManagedDownloadStorage.peekCoverReference(audio)
    }

    override fun toPlayableUri(reference: String?): String? = ManagedDownloadStorage.toPlayableUri(reference)
    override fun isKnownManagedDownloadDocumentId(documentId: String, treeDocumentId: String?): Boolean =
        storageIsKnownManagedDownloadDocumentId(documentId, treeDocumentId)

    override fun isManagedDownloadRelativePath(relativePath: String?, treeDocumentId: String?): Boolean =
        storageIsManagedDownloadRelativePath(relativePath, treeDocumentId)

    override fun resolveManagedAudioDisplayName(context: Context, song: SongItem): String? =
        storageResolveManagedAudioDisplayName(context, song)

    override fun isLikelyManagedDownloadSong(context: Context, song: SongItem): Boolean =
        ManagedDownloadStorage.isLikelyManagedDownloadSong(context, song)

    override fun candidateFileNameTemplates(activeTemplate: String?): List<String> =
        candidateManagedDownloadFileNameTemplates(activeTemplate)

    override fun parseBaseName(baseName: String, template: String?): ParsedManagedDownloadFileName? =
        parseManagedDownloadBaseName(baseName, template)
}

object AndroidLocalMediaCovers : LocalMediaCoverAccess {
    override fun peekLocalCoverUri(song: SongItem): String? = AudioDownloadManager.playbackCoordinator.peekLocalCoverUri(song)
    override fun getLocalCoverUri(context: Context, song: SongItem, resolveLocalMediaFallback: Boolean): String? =
        AudioDownloadManager.playbackCoordinator.getLocalCoverUri(context, song, resolveLocalMediaFallback)
}
