package moe.ouom.neriplayer.data.sync.mapping

import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import android.content.Context
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.isSyncableRemoteSong
import moe.ouom.neriplayer.data.sync.identity.identity
import moe.ouom.neriplayer.data.model.SongIdentity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.sync.CoverUrlMapper
import moe.ouom.neriplayer.data.sync.policy.keepingFollowers
import moe.ouom.neriplayer.data.model.sync.toLegacyLyricRecoveryCandidateOrNull

fun SyncFavoritePlaylist.Companion.fromFavoritePlaylist(playlist: FavoritePlaylist, context: Context? = null, optimizeLegacyLyrics: Boolean = false): SyncFavoritePlaylist {
    val mapper = context?.let { CoverUrlMapper.getInstance(it) }
    if (playlist.isDeleted) return deletedFavoritePlaylist(playlist, mapper)
    val syncedSongs = playlist.songs.mapNotNull { SyncSong.fromSongItemOrNull(it, context, optimizeLegacyLyrics) }
    val hasFilteredLocalSongs = syncedSongs.size != playlist.songs.size
    val syncedCoverUrl = sanitizeCoverUrlForSync(playlist.coverUrl, mapper)
        ?: syncedSongs.firstOrNull()?.coverUrl
    return SyncFavoritePlaylist(
        id = playlist.id,
        name = playlist.name,
        coverUrl = syncedCoverUrl,
        trackCount = if (hasFilteredLocalSongs) {
            syncedSongs.size
        } else {
            maxOf(playlist.trackCount, syncedSongs.size)
        },
        source = playlist.source,
        songs = syncedSongs,
        addedTime = playlist.addedTime,
        modifiedAt = playlist.modifiedAt,
        isDeleted = false,
        sortOrder = playlist.sortOrder,
        browseId = playlist.browseId,
        playlistId = playlist.playlistId,
        subtitle = playlist.subtitle
    )
}

fun SyncFavoritePlaylist.toFavoritePlaylist(
    existing: FavoritePlaylist? = null,
    retainLegacyCandidate: (SyncSong) -> Unit = {}
): FavoritePlaylist {
    val existingSongs = existing?.songs.orEmpty().associateBy {
        it.toLegacyLyricRecoveryCandidateOrNull()?.let(retainLegacyCandidate)
        it.identity()
    }
    return FavoritePlaylist(
        id = id,
        name = name,
        coverUrl = sanitizeCoverUrlForSync(coverUrl),
        trackCount = trackCount,
        source = source,
        browseId = browseId,
        playlistId = playlistId,
        subtitle = subtitle,
        songs = songs.map { song -> song.toSongItem(existingSongs[song.identity()]) }.keepingLocalFiles(existing.takeUnless { isDeleted }),
        addedTime = addedTime,
        sortOrder = sortOrder,
        modifiedAt = modifiedAt,
        isDeleted = isDeleted
    )
}

/** 旧桌面版传来的电脑文件不再同步，没删过的还留在这台设备的收藏里 */
private fun List<SongItem>.keepingLocalFiles(existing: FavoritePlaylist?): List<SongItem> {
    val current = existing?.songs ?: return this
    val keys = mapTo(HashSet()) { it.identity() }
    return keepingFollowers(current, { !it.isSyncableRemoteSong() && !it.isListedIn(keys) }) { it.identity() }
}

/** 在线歌曲也可能带着电脑上的缓存路径，去掉路径以后认得出的就是同一首 */
private fun SongItem.isListedIn(keys: Set<SongIdentity>): Boolean = identity() in keys || copy(mediaUri = null).identity() in keys

private fun deletedFavoritePlaylist(playlist: FavoritePlaylist, mapper: CoverUrlMapper?): SyncFavoritePlaylist {
    return SyncFavoritePlaylist(
        id = playlist.id,
        name = playlist.name,
        coverUrl = sanitizeCoverUrlForSync(playlist.coverUrl, mapper),
        trackCount = 0,
        source = playlist.source,
        songs = emptyList(),
        addedTime = playlist.addedTime,
        modifiedAt = playlist.modifiedAt,
        isDeleted = true,
        sortOrder = playlist.sortOrder,
        browseId = playlist.browseId,
        playlistId = playlist.playlistId,
        subtitle = playlist.subtitle
    )
}
