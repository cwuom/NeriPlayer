package moe.ouom.neriplayer.engine.lan

import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkClient
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkHost
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** 房主替大家取队列里的小封面，有人看到那一行才去取。[load] 给出 PNG */
class HostCovers(server: LanMediaServer, load: suspend (url: String, pixels: Int) -> ByteArray?) {
    private val host = LanQueueArtworkHost(server, load)

    fun update(queue: LanQueueState) = host.update(queue)
    fun close() = host.close()
}

/** 成员向房主要队列里的小封面，不用自己能上网 */
class GuestCovers internal constructor(http: OkHttpClient) {
    private val client = LanQueueArtworkClient(http)

    fun connect(endpoint: LanEndpoint) = client.setEndpoint(endpoint.controlUrl.toHttpUrl(), endpoint.port, endpoint.token)
    fun update(queue: LanQueueState) = client.update(queue)

    /** 队列里没有这张图时为空 */
    suspend fun load(url: String): ByteArray? = client.request(url)?.load()
    fun close() = client.close()
}
