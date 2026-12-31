package moe.ouom.neriplayer.data.local.media.source

import moe.ouom.neriplayer.data.identity.remoteDownloadIdentityOrNull
import moe.ouom.neriplayer.data.model.SongItem

private const val REMOVABLE_VOLUME = "(?i:[a-f0-9]{4}-[a-f0-9]{4}|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})"
private val storageRoot = Regex("^/storage/(emulated/[0-9]+|$REMOVABLE_VOLUME)/")
private val audioItem = Regex(
    "content://media/(?:external|external_primary|internal|$REMOVABLE_VOLUME)/audio/media/(?:0|[1-9][0-9]{0,18})"
)

internal fun isMediaStoreAudioReference(reference: String?): Boolean =
    reference != null && reference.startsWith("content://media/") &&
        audioItem.matches(reference) && reference.substringAfterLast('/').toLongOrNull() != null

internal fun SongItem.mediaStoreAudioUri(): String? = mediaUri?.takeIf(::isMediaStoreAudioReference)

// external 是合并视图，只有绝对路径能确定具体存储卷时才能和分卷地址互认
private fun String.mediaVolume(path: String?): String {
    val volume = substringAfter("content://media/").substringBefore('/').lowercase()
    if (volume != "external" || path == null) return volume
    val root = storageRoot.find(path)?.groupValues?.get(1) ?: return volume
    return if (root.startsWith("emulated/")) "external_primary" else root.lowercase()
}

internal fun SongItem.mediaStoreRowKey(): String? {
    val uri = mediaStoreAudioUri() ?: return null
    return "${uri.mediaVolume(localFilePath)}/${uri.substringAfterLast('/')}"
}

internal fun scannedMediaStoreFilesByPath(songs: List<SongItem>): Map<String, SongItem> {
    val byPath = HashMap<String, SongItem>()
    val ambiguous = HashSet<String>()
    for (song in songs) {
        val path = song.localFilePath ?: continue
        if (!path.startsWith('/') || !isMediaStoreAudioReference(song.mediaUri)) continue
        val previous = byPath.putIfAbsent(path, song) ?: continue
        if (previous.mediaUri != song.mediaUri && previous.mediaStoreRowKey() != song.mediaStoreRowKey()) {
            ambiguous.add(path)
        }
    }
    ambiguous.forEach(byPath::remove)
    return byPath
}

// 同名文件被另一首歌替换后，不能把旧来源和用户编辑带过去
private fun SongItem.matchesScannedFile(scanned: SongItem): Boolean {
    val path = localFilePath ?: return false
    if (!path.startsWith('/') || path != scanned.localFilePath) return false
    val source = remoteDownloadIdentityOrNull() ?: return true
    val discovered = scanned.remoteDownloadIdentityOrNull() ?: return true
    return source == discovered
}

/** 媒体库重建后行号可能重新分配，只有两次扫描都记录了同一绝对路径才能换地址 */
internal fun withRefreshedMediaStoreReference(current: SongItem, scanned: SongItem): SongItem? {
    val previous = current.mediaStoreAudioUri() ?: return null
    val replacement = scanned.mediaStoreAudioUri() ?: return null
    if (previous == replacement || !current.matchesScannedFile(scanned)) return null
    if (previous.mediaVolume(current.localFilePath) != replacement.mediaVolume(scanned.localFilePath)) return null
    return current.copy(
        mediaUri = replacement,
        explicitLocalSourceReference = replacement.takeIf { current.explicitLocalSourceReference == previous }
    )
}

/** 媒体库重建后，其他歌单或播放队列可能还记着已分给另一首歌的旧编号 */
internal fun SongItem.hasConflictingMediaStorePath(other: SongItem): Boolean {
    val path = localFilePath ?: return false
    val otherPath = other.localFilePath ?: return false
    if (path == otherPath || !path.startsWith('/') || !otherPath.startsWith('/')) return false
    return isMediaStoreAudioReference(mediaUri) && isMediaStoreAudioReference(other.mediaUri)
}
