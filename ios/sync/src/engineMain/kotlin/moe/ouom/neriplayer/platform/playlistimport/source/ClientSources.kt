package moe.ouom.neriplayer.platform.playlistimport.source

import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient

internal class NeteaseImportSource(private val client: NeteaseClient) {
    suspend fun playlist(id: Long): RemoteImportPlaylist? = client.bridge.list { neteasePlaylist(id) }
    suspend fun album(id: Long): RemoteImportPlaylist? = client.bridge.list { neteaseAlbum(id) }
}

internal class BiliImportSource(private val client: BiliClient) {
    suspend fun favorite(mediaId: Long): RemoteImportPlaylist? = client.bridge.list { biliFavorite(mediaId) }
}
