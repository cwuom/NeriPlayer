package moe.ouom.neriplayer.engine.together

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import moe.ouom.neriplayer.api.ltw.http.ListenTogetherApi
import moe.ouom.neriplayer.api.ltw.ws.ListenTogetherWebSocketClient
import moe.ouom.neriplayer.data.ltw.ListenTogetherSessionManager
import moe.ouom.neriplayer.data.ltw.mapping.ListenTogetherSongMapper
import moe.ouom.neriplayer.data.ltw.platform.ListenTogetherPlatformHost
import moe.ouom.neriplayer.data.ltw.playback.ListenTogetherPlaybackHost
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource

/** 装好安卓那一整套一起听；网络客户端是这个模块自己的事，不让外面看见 */
class TogetherSessions {
    private val http = TrafficCount.client(TrafficSource.ROOMS).build()
    private val api = ListenTogetherApi(http)

    fun open(
        playback: ListenTogetherPlaybackHost,
        platform: ListenTogetherPlatformHost,
        songs: ListenTogetherSongMapper,
        main: CoroutineDispatcher,
        isMainThread: () -> Boolean
    ): ListenTogetherSessionManager = ListenTogetherSessionManager(
        api = api,
        webSocketClient = ListenTogetherWebSocketClient(http.newBuilder().pingInterval(PING_SECONDS, TimeUnit.SECONDS).build()),
        playback = playback,
        platform = platform,
        songMapper = songs,
        ioDispatcher = Dispatchers.Default,
        mainDispatcher = main,
        isMainThread = isMainThread
    )

    /** null 表示这个地址能用，否则是安卓那边的原因代码 */
    suspend fun problemWith(server: String): String? = api.testServerAvailability(server).let { result -> if (result.ok) null else result.message.orEmpty() }

    private companion object {
        const val PING_SECONDS = 15L
    }
}
