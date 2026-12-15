package moe.ouom.neriplayer.core.player.lifecycle

import moe.ouom.neriplayer.core.player.engine.datasource.reusablePlaybackResourceCacheKey
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem

internal class StorageCacheRetentionPlan(
    recentSongs: List<SongItem>,
    currentSong: SongItem?,
    protectedKeys: Set<String>,
    val requestToken: Long,
    val preserveUnmapped: Boolean
) {
    val protectedKeys: Set<String> = protectedKeys + protectedKeys.mapNotNull(::reusablePlaybackResourceCacheKey)
    val currentSongKey: String? = currentSong?.stableKey()
    val retainedSongs: List<SongItem> = (recentSongs + listOfNotNull(currentSong)).distinctBy { it.stableKey() }
    val retainedCoverUrls: Set<String> = if (preserveUnmapped) {
        retainedSongs.flatMap { listOfNotNull(it.coverUrl, it.customCoverUrl, it.originalCoverUrl) }
            .filter(String::isNotBlank).toSet()
    } else emptySet()
}
