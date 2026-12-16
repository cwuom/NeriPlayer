package moe.ouom.neriplayer.data.local.library

import moe.ouom.neriplayer.data.model.SongItem

internal const val TEST_PRIMARY_ROOT = "/storage/emulated/0"

internal fun localSong(
    path: String,
    album: String = "",
    artist: String = "Artist",
    name: String = path.substringAfterLast('/').substringBeforeLast('.'),
    addedAt: Long = 0L
): SongItem = SongItem(
    id = path.hashCode().toLong(),
    name = name,
    artist = artist,
    album = album,
    albumId = 0L,
    durationMs = 60_000L,
    coverUrl = null,
    mediaUri = path,
    localFilePath = path,
    localFileName = path.substringAfterLast('/'),
    addedAt = addedAt
)

internal fun directoryOfPath(song: SongItem): String? =
    localSongDirectory(song, primaryRoot = TEST_PRIMARY_ROOT)
