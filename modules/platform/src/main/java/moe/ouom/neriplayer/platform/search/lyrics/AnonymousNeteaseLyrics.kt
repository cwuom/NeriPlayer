package moe.ouom.neriplayer.platform.search.lyrics

import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

/** 登录过的客户端发什么请求都带着账号的 Cookie，[client] 要给一个没登录的，用到时才创建 */
fun anonymousNeteaseLyrics(client: () -> NeteaseClient): LyricSongSource {
    val anonymous by lazy(client)
    return NeteaseLyricSongSource { words, type, limit ->
        anonymous.searchSongsCancellable(words, limit = limit, type = type, usePersistedCookies = false)
    }
}
