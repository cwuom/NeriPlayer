package moe.ouom.neriplayer.data.model.heartbeat

/**
 * 名单里的一条歌曲键说的可能是哪些身份键：老版本的写法换算成现在的，原样的也留着。
 *
 * 歌名是数字、歌手里又有竖线时，按名字记的键看起来和老写法一样，只留换算后的就对不上原来那首了
 */
fun dislikeSongKeys(key: String): Set<String> = setOfNotNull(key, canonicalSongKeyOrNull(key))

/**
 * 把「数字id|来源|音频标识」形式的稳定键还原成「播放来源:数字id」。
 *
 * 识别不出该格式时返回 `null`，由调用方原样透传（例如本地文件的
 * `local:/music/a.flac`），避免把别的键格式误读成同一首歌。
 */
fun canonicalSongKeyOrNull(sourceKey: String): String? {
    val parts = sourceKey.split('|', limit = 3)
    if (parts.size < 3) return null
    val id = parts[0].toLongOrNull() ?: return null
    val channel = parts[1].trim().lowercase()
    if (channel.isEmpty()) return null
    return "${canonicalSourceName(channel)}:$id"
}

/**
 * 稳定键里的来源段与歌曲的 `playbackSourceKey` 取值对齐。
 *
 * 那边只认 `bilibili` / `youtubeMusic` / `netease` / `local` 四个渠道值，其余一律兜底成本地歌：
 * 服务器歌曲的来源段是 `subsonic`、本地文件是 `__local_files__`，它们播放时都算 `local`。
 * 这里必须跟着走同样的兜底，否则同一首歌两侧仍会算出不同的键。
 */
private fun canonicalSourceName(channel: String): String = when (channel) {
    "bilibili", "bili" -> "bili"
    "youtube_music", "youtubemusic", "youtube", "ytmusic" -> "youtube"
    "netease" -> "netease"
    else -> "local"
}
