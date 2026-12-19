package moe.ouom.neriplayer.data.sync.policy

import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncSong

private val localUriPrefixes = listOf("content:", "file:", "android.resource:")

fun isLocalMediaUri(mediaUri: String?): Boolean {
    if (mediaUri.isNullOrBlank()) return false
    // 每次同步要检查上万个封面地址，直接看协议前缀，不解析整个地址
    return mediaUri.startsWith("/") || localUriPrefixes.any { mediaUri.startsWith(it, ignoreCase = true) }
}

fun sanitizeCoverUrlForSync(coverUrl: String?): String? {
    val remoteUrl = normalizedRemoteCoverUrl(coverUrl) ?: return null
    return normalizedRemoteCoverUrl(SyncCoverUrlProjection.project(remoteUrl))
}

private fun normalizedRemoteCoverUrl(raw: String?): String? {
    val normalized = raw?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return normalized.takeUnless(::isLocalMediaUri)
}

fun SyncSong.sanitizeCoverUrlsForSync(): SyncSong {
    val cover = sanitizeCoverUrlForSync(coverUrl)
    val custom = sanitizeCoverUrlForSync(customCoverUrl)
    val original = sanitizeCoverUrlForSync(originalCoverUrl)
    if (cover == coverUrl && custom == customCoverUrl && original == originalCoverUrl) return this
    return copy(
        coverUrl = cover,
        customCoverUrl = custom,
        originalCoverUrl = original
    )
}

fun SyncData.sanitizeLocalCoverUrls(): SyncData {
    return copy(
        playlists = playlists.map { playlist ->
            playlist.copy(songs = playlist.songs.map(SyncSong::sanitizeCoverUrlsForSync))
        },
        favoritePlaylists = favoritePlaylists.map { playlist ->
            playlist.copy(
                coverUrl = sanitizeCoverUrlForSync(playlist.coverUrl),
                songs = playlist.songs.map(SyncSong::sanitizeCoverUrlsForSync)
            )
        },
        recentPlays = recentPlays.map { play ->
            play.copy(song = play.song.sanitizeCoverUrlsForSync())
        },
        playbackStats = playbackStats.map { stat ->
            stat.copy(coverUrl = sanitizeCoverUrlForSync(stat.coverUrl))
        },
        playbackStatBuckets = playbackStatBuckets.map { bucket ->
            bucket.copy(coverUrl = sanitizeCoverUrlForSync(bucket.coverUrl))
        },
        playlistUsageStats = playlistUsageStats.map { stat ->
            stat.copy(coverUrl = sanitizeCoverUrlForSync(stat.coverUrl))
        }
    )
}
