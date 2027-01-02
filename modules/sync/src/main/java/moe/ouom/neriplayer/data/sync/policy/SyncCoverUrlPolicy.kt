package moe.ouom.neriplayer.data.sync.policy

import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncSong

private val deviceUriPrefixes = listOf("content:", "file:", "android.resource:")

fun isLocalMediaUri(mediaUri: String?): Boolean = isDeviceMediaUri(mediaUri) || isComputerMediaUri(mediaUri)

/** 手机自己打得开的地址。手机上哪些歌算本地歌曲、歌曲存成哪个键都看它，放宽了旧版存下的歌就对不上了 */
fun isDeviceMediaUri(mediaUri: String?): Boolean {
    if (mediaUri.isNullOrBlank()) return false
    // 每次同步要检查上万个封面地址，直接看协议前缀，不解析整个地址
    return mediaUri[0] == '/' || deviceUriPrefixes.any { mediaUri.startsWith(it, ignoreCase = true) }
}

/** 旧桌面版写进云端的电脑路径。它的本地歌曲编号是 local: 加文件路径 */
fun isComputerMediaUri(mediaUri: String?): Boolean {
    if (mediaUri.isNullOrBlank()) return false
    return mediaUri[0] == '\\' || hasDriveLetter(mediaUri) || mediaUri.startsWith("local:", ignoreCase = true)
}

private fun hasDriveLetter(path: String): Boolean =
    path.length > 2 && path[1] == ':' && (path[2] == '\\' || path[2] == '/') && path[0].uppercaseChar() in 'A'..'Z'

/** 桌面端把本地歌曲的路径也写进统计的身份键，光看地址认不全 */
fun describesLocalFile(identityKey: String, id: Long, album: String, mediaUri: String?): Boolean =
    isLocalMediaUri(mediaUri) || holdsLocalFile(identityKey, "$id|$album|")

/**
 * 身份键是“编号|专辑|地址”，专辑名和文件名里都可能有竖线，所以先按 [prefix] 找地址从哪里开始。
 * 专辑后来改过名、对不上时才按竖线分，这时专辑叫 local: 什么的在线歌曲不能算进来，它末尾是网址或空的
 */
private fun holdsLocalFile(identityKey: String, prefix: String): Boolean {
    if (identityKey.startsWith(prefix)) return isLocalMediaUri(identityKey.substring(prefix.length))
    val end = identityKey.substringAfterLast('|')
    if (isLocalMediaUri(end)) return true
    return end.isNotBlank() && "://" !in end && isLocalMediaUri(identityKey.split('|', limit = 3).getOrNull(2))
}

private val onlineAlbums = listOf("netease", "bilibili")

/** 旧桌面版给在线歌曲也写过电脑上的缓存文件，去掉路径还是那首歌；说不出是哪首在线歌曲的才是电脑里的文件，返回 null */
fun SyncSong.withoutLocalPath(): SyncSong? = when {
    !isLocalMediaUri(mediaUri) -> this
    namesOnlineSong(id, album, channelId, audioId) -> copy(mediaUri = null)
    else -> null
}

/** 看得出是哪首在线歌曲，地址写的是什么都不影响 */
fun namesOnlineSong(id: Long, album: String, channelId: String?, audioId: String?): Boolean {
    val channel = channelId.orEmpty().trim()
    if (channel.isNotEmpty()) return !channel.equals("local", ignoreCase = true)
    // 很早的版本不写来源，看专辑名
    return (id != 0L || !audioId.isNullOrBlank()) && onlineAlbums.any { album.startsWith(it, ignoreCase = true) }
}

/** 把 [current] 里 [stays] 的那些放回合并结果，各自跟在原来前面那首的后面 */
fun <T, K> List<T>.keepingFollowers(current: List<T>, stays: (T) -> Boolean, keyOf: (T) -> K): List<T> {
    if (current.none(stays)) return this
    val keys = mapTo(HashSet(), keyOf)
    val followers = LinkedHashMap<K?, MutableList<T>>()
    var anchor: K? = null
    for (item in current) {
        if (stays(item)) followers.getOrPut(anchor) { ArrayList() } += item else if (keyOf(item) in keys) anchor = keyOf(item)
    }
    return followers[null].orEmpty() + flatMap { listOf(it) + followers.remove(keyOf(it)).orEmpty() }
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
