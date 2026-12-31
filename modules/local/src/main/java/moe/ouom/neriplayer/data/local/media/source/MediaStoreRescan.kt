package moe.ouom.neriplayer.data.local.media.source

import moe.ouom.neriplayer.data.model.SongItem

private const val REMOVABLE_VOLUME = "(?i:[a-f0-9]{4}-[a-f0-9]{4}|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})"
private val audioItem = Regex(
    "content://media/(?:external|external_primary|internal|$REMOVABLE_VOLUME)/audio/media/(?:0|[1-9][0-9]{0,18})"
)

internal fun isMediaStoreAudioReference(reference: String?): Boolean =
    reference != null && reference.startsWith("content://media/") &&
        audioItem.matches(reference) && reference.substringAfterLast('/').toLongOrNull() != null

internal fun scannedMediaStoreFilesByPath(songs: List<SongItem>): Map<String, SongItem> {
    val byPath = HashMap<String, SongItem>()
    val ambiguous = HashSet<String>()
    for (song in songs) {
        val path = song.localFilePath ?: continue
        if (!path.startsWith('/') || !isMediaStoreAudioReference(song.mediaUri)) continue
        val previous = byPath.putIfAbsent(path, song) ?: continue
        if (previous.mediaUri != song.mediaUri) ambiguous.add(path)
    }
    ambiguous.forEach(byPath::remove)
    return byPath
}

/** 媒体库重建后行号可能重新分配，只有两次扫描都记录了同一绝对路径才能换地址 */
internal fun withRefreshedMediaStoreReference(current: SongItem, scanned: SongItem): SongItem? {
    val path = current.localFilePath ?: return null
    if (!path.startsWith('/') || path != scanned.localFilePath) return null
    val previous = current.mediaUri
    val replacement = scanned.mediaUri
    if (previous == replacement || !isMediaStoreAudioReference(previous) || !isMediaStoreAudioReference(replacement)) {
        return null
    }
    return current.copy(
        mediaUri = replacement,
        explicitLocalSourceReference = replacement.takeIf { current.explicitLocalSourceReference == previous }
    )
}
