package moe.ouom.neriplayer.core.di.player

import moe.ouom.neriplayer.core.download.DownloadedSongMetadataSyncOutcome
import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.metadata.RestorableMetadataClearPolicy
import moe.ouom.neriplayer.core.download.policy.toPlaybackSongItem
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.core.player.download.playback.LocalPlaybackReferenceResolution
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.data.model.playback.storage.PlayerDownloadedArtwork
import moe.ouom.neriplayer.data.model.playback.storage.PlayerDownloadedLyrics
import moe.ouom.neriplayer.data.model.playback.storage.PlayerDownloadedMetadataSyncOutcome
import moe.ouom.neriplayer.data.model.playback.storage.PlayerLocalPlaybackResolution
import moe.ouom.neriplayer.data.model.playback.storage.PlayerMetadataClearRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.local.library.isOnMissingStorageVolume
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.local.media.source.ResolvedLocalMediaSource

internal object AppPlayerDownloads : PlayerDownloadAccess {
    override val downloadPresenceVersion get() = GlobalDownloadManager.downloadPresenceVersion
    override fun downloadedSongs(): List<SongItem> =
        GlobalDownloadManager.downloadedSongs.value.map { it.toPlaybackSongItem() }

    override fun hasDownloadedSongCached(song: SongItem): Boolean = GlobalDownloadManager.hasDownloadedSongCached(song)
    override fun findDownloadedSongCached(song: SongItem): PlayerDownloadedArtwork? =
        GlobalDownloadManager.findDownloadedSongCached(song)?.let { PlayerDownloadedArtwork(it.coverPath, it.coverUrl) }

    override fun isLikelyManagedDownloadSongFast(context: Context, song: SongItem): Boolean =
        ManagedDownloadStorage.isLikelyManagedDownloadSongFast(context, song)

    override fun scanLocalFiles(context: Context, forceRefresh: Boolean) {
        GlobalDownloadManager.scanLocalFiles(context, forceRefresh)
    }

    override fun getLocalPlaybackUri(context: Context, song: SongItem): String? =
        AudioDownloadManager.getLocalPlaybackUri(context, song)

    override suspend fun resolvePermittedLocalPlaybackUri(context: Context, song: SongItem, rawLocalReference: String?, sourceContext: ResolvedLocalMediaSource?): String? =
        AudioDownloadManager.resolvePermittedLocalPlaybackUri(context, song, rawLocalReference, sourceContext)

    override suspend fun resolveLocalWriteUri(context: Context, song: SongItem, rawLocalReference: String, sourceContext: ResolvedLocalMediaSource?): String? =
        AudioDownloadManager.resolveLocalWriteUri(context, song, rawLocalReference, sourceContext)

    override suspend fun resolvePermittedLocalPlayback(context: Context, song: SongItem, rawLocalReference: String?, sourceContext: ResolvedLocalMediaSource?): PlayerLocalPlaybackResolution =
        AudioDownloadManager.resolvePermittedLocalPlayback(context, song, rawLocalReference, sourceContext).toPlayerResolution()
            .whenStorageMissing(PlayerLocalPlaybackResolution.Missing) { isOnMissingStorageVolume(context, rawLocalReference) }

    override fun resolveIndexedLocalPlaybackReference(context: Context, song: SongItem): PlayerLocalPlaybackResolution =
        AudioDownloadManager.resolveIndexedLocalPlaybackReference(context, song).toPlayerResolution()
            .whenStorageMissing(PlayerLocalPlaybackResolution.NotIndexed) {
                isOnMissingStorageVolume(context, LocalMediaHostAccess.downloads.configuredDirectoryUri())
            }

    override fun hasRecentlyCompletedAudio(song: SongItem): Boolean = AudioDownloadManager.peekCompletedAudioReference(song) != null
    override fun invalidateCompletedAudioReference(song: SongItem) {
        AudioDownloadManager.invalidateCompletedAudioReference(song)
    }
    override fun isSongDownloadActive(songKey: String): Boolean = AudioDownloadManager.isSongDownloadActive(songKey)
    override fun isMissingReferenceFailure(error: Throwable): Boolean = ManagedDownloadReferenceLookup.isMissingFailure(error)
    override fun peekLocalCoverUri(song: SongItem): String? = AudioDownloadManager.peekLocalCoverUri(song)

    override suspend fun findCoverReferenceByFileName(context: Context, fileName: String, forceRefresh: Boolean, preferSidecarRefresh: Boolean): String? =
        ManagedDownloadStorage.findCoverReferenceByFileName(context, fileName, forceRefresh, preferSidecarRefresh)

    override fun getLyricsBundleFast(context: Context, song: SongItem, allowColdSafProbe: Boolean): PlayerDownloadedLyrics =
        AudioDownloadManager.getLyricsBundleFast(context, song, allowColdSafProbe).let {
            PlayerDownloadedLyrics(it.lyric, it.translatedLyric, it.romanizedLyric,
                it.hasOriginalSidecar, it.hasTranslatedSidecar, it.hasRomanizedSidecar)
        }

    override fun getLyricContent(context: Context, song: SongItem): String? = AudioDownloadManager.getLyricContent(context, song)
    override fun getTranslatedLyricContent(context: Context, song: SongItem): String? = AudioDownloadManager.getTranslatedLyricContent(context, song)
    override fun getRomanizedLyricContent(context: Context, song: SongItem): String? = AudioDownloadManager.getRomanizedLyricContent(context, song)

    override suspend fun syncDownloadedSongMetadataNow(song: SongItem, clearRestorableOverrides: PlayerMetadataClearRequest): PlayerDownloadedMetadataSyncOutcome =
        GlobalDownloadManager.syncDownloadedSongMetadataNow(song, clearRestorableOverrides.toDownloadPolicy()).toPlayerOutcome()

    override fun syncDownloadedSongMetadata(song: SongItem, clearRestorableOverrides: PlayerMetadataClearRequest) {
        GlobalDownloadManager.syncDownloadedSongMetadata(song, clearRestorableOverrides = clearRestorableOverrides.toDownloadPolicy())
    }
}

internal fun LocalPlaybackReferenceResolution.toPlayerResolution(): PlayerLocalPlaybackResolution = when (this) {
    is LocalPlaybackReferenceResolution.Playable -> PlayerLocalPlaybackResolution.Playable(reference)
    LocalPlaybackReferenceResolution.NotIndexed -> PlayerLocalPlaybackResolution.NotIndexed
    LocalPlaybackReferenceResolution.Missing -> PlayerLocalPlaybackResolution.Missing
    is LocalPlaybackReferenceResolution.TemporarilyUnavailable ->
        if (evidence is ManagedDownloadReferenceLookup.Result.PermissionLost) {
            PlayerLocalPlaybackResolution.PermissionLost(evidence.toString())
        } else {
            PlayerLocalPlaybackResolution.TemporarilyUnavailable(evidence.toString())
        }
}

/**
 * 存储卡或 U 盘没插着时，提供方报的是“暂时读不了”或者“没有授权”，照原样处理会反复重试、不肯在线播放，
 * 还会让用户重新授权。文件这会儿就是不在，换成 [absent]
 */
internal inline fun PlayerLocalPlaybackResolution.whenStorageMissing(
    absent: PlayerLocalPlaybackResolution,
    isStorageMissing: () -> Boolean
): PlayerLocalPlaybackResolution = when (this) {
    is PlayerLocalPlaybackResolution.Playable, PlayerLocalPlaybackResolution.NotIndexed -> this
    else -> if (isStorageMissing()) absent else this
}

internal fun PlayerMetadataClearRequest.toDownloadPolicy() = RestorableMetadataClearPolicy(title, artist, cover, lyrics, userLyricOffset)

internal fun DownloadedSongMetadataSyncOutcome.toPlayerOutcome(): PlayerDownloadedMetadataSyncOutcome =
    when (this) {
        DownloadedSongMetadataSyncOutcome.SUCCESS -> PlayerDownloadedMetadataSyncOutcome.SUCCESS
        DownloadedSongMetadataSyncOutcome.NOT_DOWNLOADED -> PlayerDownloadedMetadataSyncOutcome.NOT_DOWNLOADED
        DownloadedSongMetadataSyncOutcome.FAILED -> PlayerDownloadedMetadataSyncOutcome.FAILED
    }
