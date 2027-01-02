package moe.ouom.neriplayer.data.local.lyrics

import moe.ouom.neriplayer.data.model.SongItem

/** 交给安卓规则的歌，平台标识写在地址那一格里 */
private const val NETEASE_SONG = "netease:"

/** 播放时取过的歌词按歌曲的标识存 */
internal const val PLAYED_LYRIC_KEY = "c:"

/** 这首歌在网易云的编号。iOS 下载下来的歌标识不变，不用另外去认 */
internal fun SongItem.neteaseLyricId(): Long? =
    mediaUri?.takeIf { it.startsWith(NETEASE_SONG) }?.removePrefix(NETEASE_SONG)?.toLongOrNull()?.takeIf { it > 0L }

/** 用户改过原文的歌，播放时完全不看取来的那份 */
internal fun SongItem.savedLyricKey(): String? = mediaUri?.takeIf { storedLyric() == null }?.let { PLAYED_LYRIC_KEY + it }
