package moe.ouom.neriplayer.platform.youtube.api.client

import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicSearchResult

/** 歌词匹配代码会用到的那一小部分；iOS 不从 YouTube 取歌词，永远没有结果 */
class YouTubeMusicClient {
    suspend fun search(@Suppress("UNUSED_PARAMETER") query: String, @Suppress("UNUSED_PARAMETER") limit: Int): List<YouTubeMusicSearchResult> = emptyList()
    suspend fun getLyrics(@Suppress("UNUSED_PARAMETER") videoId: String): YouTubeMusicLyrics? = null
}

class YouTubeMusicLyrics(val lyrics: String)

