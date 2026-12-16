package moe.ouom.neriplayer.data.local.refresh

import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem

internal const val MUSIC = "/storage/emulated/0/Music"

internal fun fileSong(
    path: String?,
    mediaUri: String? = path,
    modifiedAtMs: Long? = 1_000_000L,
    name: String = path?.substringAfterLast('/')?.substringBeforeLast('.') ?: "song"
): SongItem {
    val id = (path ?: mediaUri).hashCode().toLong()
    return SongItem(
        id = id,
        name = name,
        artist = "artist",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        albumId = 0L,
        durationMs = 180_000L,
        coverUrl = null,
        mediaUri = mediaUri,
        localFileName = path?.substringAfterLast('/'),
        localFilePath = path,
        channelId = "local",
        audioId = id.toString(),
        sourceModifiedAtMs = modifiedAtMs
    )
}

internal fun mediaStoreUri(id: Int) = "content://media/external/audio/media/$id"

internal class FakeLibraryStorage : LocalLibraryStorage {
    var audioReadable = true
    var pathsTrusted = true
    val readableTrees = mutableSetOf<String>()
    val existingPaths = mutableSetOf<String>()
    val lockedPaths = mutableSetOf<String>()
    val privateRoots = mutableSetOf<String>()
    val unmountedRoots = mutableSetOf<String>()
    val volumes = mutableSetOf("external_primary")
    val contents = mutableMapOf<String, LocalLibraryFileState>()
    var onExists: (String) -> Unit = {}

    override fun canReadAudio() = audioReadable
    override fun canReadTree(treeUri: String) = treeUri in readableTrees
    override fun trustsFilePaths() = pathsTrusted
    override fun exists(path: String): Boolean {
        onExists(path)
        return path in existingPaths
    }
    override fun canOpen(path: String) = path in existingPaths && path !in lockedPaths
    override fun isAppPrivate(path: String) = privateRoots.any(path::startsWith)
    override fun isRestricted(path: String) = "/Android/data/" in path
    override fun isVolumeMounted(path: String) = unmountedRoots.none(path::startsWith)
    override fun mountedVolumes(): Set<String> = volumes.toSet()
    override fun openContent(reference: String) = contents[reference] ?: LocalLibraryFileState.MISSING
    override fun isMediaStoreReference(reference: String) = reference.startsWith("content://media/")
}
