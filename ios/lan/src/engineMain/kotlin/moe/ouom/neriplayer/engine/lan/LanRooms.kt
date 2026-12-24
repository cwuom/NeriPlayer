package moe.ouom.neriplayer.engine.lan

import android.content.Context
import java.io.File
import java.net.Proxy
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.data.model.lan.LanPermissions
import moe.ouom.neriplayer.lanltw.media.LanMediaDownload
import moe.ouom.neriplayer.lanltw.media.LanPresentationCodec
import moe.ouom.neriplayer.lanltw.playback.LanPlaybackPort
import moe.ouom.neriplayer.lanltw.session.LanSessionManager
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** 房主分享东西的地方：控制地址、媒体端口和进门时给的口令 */
data class LanEndpoint(val controlUrl: String, val port: Int, val token: String) {
    /** 某一份内容的完整地址，请求时要带上口令 */
    fun url(id: String): String =
        controlUrl.toHttpUrl().newBuilder().scheme("http").port(port).username("").password("").encodedPath("/media/$id").query(null).fragment(null).build().toString()
}

/** 装好安卓那一整套局域网房间；网络客户端是这个模块自己的事，不让外面看见 */
class LanRooms {
    private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
    private val downloader = LanMediaDownload(http)

    fun open(
        playback: LanPlaybackPort,
        cloudActive: () -> Boolean,
        saveNudge: (Int) -> Unit,
        loadPermissions: suspend () -> LanPermissions,
        savePermissions: (LanPermissions) -> Unit
    ): LanSessionManager = LanSessionManager(Context, http, playback, cloudActive, saveNudge, loadPermissions, savePermissions)

    /** 取一张封面，内容和房主说的对不上就抛异常 */
    suspend fun cover(from: LanEndpoint, resource: LanFileResource, directory: File): File =
        downloader.fetchResource(from.controlUrl.toHttpUrl(), from.port, from.token, resource, directory, LanPresentationCodec.MAX_BYTES)

    fun guestCovers(): GuestCovers = GuestCovers(http)
}
