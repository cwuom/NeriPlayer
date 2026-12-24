package moe.ouom.neriplayer.ui.screen.tab.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.di.downloadedLibraryTrackCount
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.data.playlist.usage.buildLocalPlaylistUsageLookup
import moe.ouom.neriplayer.data.playlist.usage.resolveLocalPlaylistUsageId

/** 本地歌单、歌手和下载内容变化后，更新首页“继续播放”里对应卡片的名称、封面和数量 */
@Composable
internal fun SyncLocalUsageCards(
    usageEntries: List<UsageEntry>,
    localPlaylists: List<LocalPlaylist>,
    localPlaylistSnapshotVersion: Int,
    downloadedSongs: List<SongItem>,
    downloadedCoverCandidates: List<SongItem>
) {
    val hasPlaylistCard = usageEntries.any { it.source == PlaylistUsageRepository.SOURCE_LOCAL }
    val hasArtistCard = usageEntries.any { it.source == PlaylistUsageRepository.SOURCE_LOCAL_ARTIST }
    // 下载目录读完却是空的时候歌曲列表不会再变，要靠就绪状态再同步一次
    val downloadsReady by GlobalDownloadManager.downloadedSongCatalogReady.collectAsStateWithLifecycle()
    LaunchedEffect(hasPlaylistCard, hasArtistCard, localPlaylistSnapshotVersion, downloadedSongs, downloadsReady) {
        if (!hasPlaylistCard && !hasArtistCard) return@LaunchedEffect
        withContext(Dispatchers.Default) {
            if (hasPlaylistCard) {
                AppContainer.playlistUsageRepo.syncLocalEntries(
                    playlists = localPlaylists,
                    localFilesCoverCandidates = downloadedCoverCandidates,
                    localFilesTrackCount = downloadedLibraryTrackCount(
                        downloadedSongs, downloadsReady, GlobalDownloadManager.downloadedSongs.value
                    ),
                    resolveLocalMetadataFallback = false
                )
            }
            if (hasArtistCard) {
                AppContainer.playlistUsageRepo.syncLocalArtistEntries(
                    playlists = localPlaylists,
                    resolveLocalMetadataFallback = false
                )
            }
        }
    }
}

/** “继续播放”里没有封面可用的本地歌单，按编号找到现在的内容 */
@Composable
internal fun rememberLocalPlaylistUsageLookup(
    usageEntries: List<UsageEntry>, localPlaylists: List<LocalPlaylist>, localPlaylistSnapshotVersion: Int
): State<Map<Long, LocalPlaylist>> {
    val context = LocalContext.current.applicationContext
    val wanted = remember(usageEntries, context) {
        usageEntries.asSequence().take(HomeContinueEntryLimit)
            .filter { it.source == PlaylistUsageRepository.SOURCE_LOCAL && shouldValidateHomeContinueCoverReference(it.picUrl) }
            .mapTo(linkedSetOf()) { resolveLocalPlaylistUsageId(it, context) }
    }
    return produceState(emptyMap(), localPlaylistSnapshotVersion, wanted, context) {
        value = if (wanted.isEmpty()) emptyMap() else withContext(Dispatchers.Default) {
            buildLocalPlaylistUsageLookup(localPlaylists, context, wanted, maxSongsPerPlaylist = HomeLocalPlaylistCoverCandidateLimit)
        }
    }
}
