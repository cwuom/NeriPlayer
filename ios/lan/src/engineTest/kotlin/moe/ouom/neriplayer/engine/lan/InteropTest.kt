package moe.ouom.neriplayer.engine.lan

import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lan.LAN_PROTOCOL_VERSION
import moe.ouom.neriplayer.data.model.lan.LanMessage
import moe.ouom.neriplayer.lanltw.core.LanClock
import moe.ouom.neriplayer.lanltw.media.LanMediaDownload
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanMediaStreamInput
import moe.ouom.neriplayer.lanltw.media.LanReadableMedia
import moe.ouom.neriplayer.data.model.lan.LanFileResource
import moe.ouom.neriplayer.lanltw.transport.LanWebSocketClient
import moe.ouom.neriplayer.lanltw.transport.LanWebSocketServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 安卓用的服务器库（在 JVM 上跑）和苹果平台的替身互相连一次。
 *
 * 两个进程用同一个目录碰头：一边把 `NERI_LAN_SERVE` 设成它，另一边设 `NERI_LAN_VISIT`；都没设就跳过
 */
class InteropTest {
    private val clock = LanClock { android.os.SystemClock.elapsedRealtimeNanos() / 1e6 }
    private val content = ByteArray(3_000_000) { (it * 31 + it / 256).toByte() }
    private val long = "歌".repeat(20_000)

    private fun meetingPlace(name: String): String? = System.getenv(name)?.ifBlank { null }

    private suspend fun awaitFile(file: File) = withTimeout(60.seconds) {
        while (!file.isFile || file.length() == 0L) delay(50)
        file.readText()
    }

    @Test
    fun serve() = runBlocking {
        val folder = File(meetingPlace("NERI_LAN_SERVE") ?: return@runBlocking)
        val received = Channel<Pair<String, LanMessage>>(Channel.UNLIMITED)
        val left = Channel<String>(Channel.UNLIMITED)
        lateinit var server: LanWebSocketServer
        server = LanWebSocketServer("room", "secret", clock, onJoin = { peer, name, isHost, _ -> server.sendTo(peer, LanMessage("WELCOME", name = name, code = isHost.toString())) },
            onMessage = { peer, message -> if (message.type != "NTP_REQUEST") received.trySend(peer to message) }, onLeave = { left.trySend(it) }, onFatal = {})
        val media = LanMediaServer()
        try {
            server.start()
            media.start(30_000, true)
            val (source, hash) = LanReadableMedia.fingerprint { ByteArrayInputStream(content) }
            val id = UUID.randomUUID().toString()
            media.publishBorrowed(id, source, "audio/flac")
            // 整份的不分段，分段取的是边下边分享的那种
            val stream = UUID.randomUUID().toString()
            media.publishStream(stream, "audio/flac", content.size.toLong()) { offset, _ ->
                LanMediaStreamInput(ByteArrayInputStream(content, offset.toInt(), content.size - offset.toInt()), content.size - offset)
            }
            File(folder, "address").writeText("${server.ready.await()} ${media.listeningPort} ${media.grant("guest")} $id $hash $stream")
            // 很长的一条要能完整来回，中间夹着的短消息顺序不能乱
            val (peer, first) = withTimeout(30.seconds) { received.receive() }
            assertEquals(long, first.name)
            server.sendTo(peer, LanMessage("ECHO", name = first.name))
            repeat(50) { index -> assertEquals("$index", withTimeout(5.seconds) { received.receive() }.second.code) }
            awaitFile(File(folder, "downloaded"))
            server.destroyRoom()
            withTimeout(10.seconds) { left.receive() }
            awaitFile(File(folder, "done"))
        } finally {
            server.stop(500)
            media.stop()
        }
        Unit
    }

    @Test
    fun visit() = runBlocking {
        val folder = File(meetingPlace("NERI_LAN_VISIT") ?: return@runBlocking)
        val address = awaitFile(File(folder, "address")).split(' ')
        val (port, mediaPort, token, id, hash) = address
        val http = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
        val messages = Channel<LanMessage>(Channel.UNLIMITED)
        val closed = Channel<Boolean>(Channel.UNLIMITED)
        val client = LanWebSocketClient(http, clock)
        client.connect("http://127.0.0.1:$port/ws", LanMessage("HELLO", protocolVersion = LAN_PROTOCOL_VERSION, roomId = "room", name = "访客", hostToken = "secret"),
            onOpen = {}, onMessage = { message, _ -> messages.trySend(message) }, onFailure = { closed.trySend(false) }, onRoomClosed = { closed.trySend(true) })
        val welcome = withTimeout(10.seconds) { messages.receive() }
        assertEquals(listOf("WELCOME", "访客", "true"), listOf(welcome.type, welcome.name, welcome.code))
        client.send(LanMessage("NTP_REQUEST", t0 = clock.nowMs(), probeGroupId = 1, probeGroupIndex = 0))
        val probe = withTimeout(10.seconds) { messages.receive() }
        assertEquals("NTP_RESPONSE", probe.type)
        assertTrue(checkNotNull(probe.t2) >= checkNotNull(probe.t1))
        assertTrue(client.send(LanMessage("BIG", name = long)))
        assertEquals(long, withTimeout(10.seconds) { messages.receive() }.name)
        repeat(50) { assertTrue(client.send(LanMessage("COUNT", code = "$it"))) }

        val control = "http://127.0.0.1:$port/ws".toHttpUrl()
        val directory = File(folder, "downloads")
        val file = LanMediaDownload(http).fetchResource(control, mediaPort.toInt(), token, LanFileResource(id, hash, content.size.toLong(), "audio/flac"), directory, 10_000_000)
        assertContentEquals(content, file.readBytes())
        val url = LanEndpoint(control.toString(), mediaPort.toInt(), token).url(address.last())
        fun request(range: String?, bearer: String = token) = Request.Builder().url(url).header("Authorization", "Bearer $bearer").header("Accept-Encoding", "identity")
            .also { request -> range?.let { request.header("Range", it) } }.build()
        // 一个成员最多同时取两路，再多会被请回去等
        val parts = listOf(1_000_000 until 1_500_000, 2_999_990 until 3_000_000).map { range ->
            async(Dispatchers.Default) {
                http.newCall(request("bytes=${range.first}-${range.last}")).execute().use { response ->
                    assertEquals(206, response.code)
                    assertEquals("bytes ${range.first}-${range.last}/${content.size}", response.header("Content-Range"))
                    range to response.body.bytes()
                }
            }
        }.awaitAll()
        for ((range, bytes) in parts) assertContentEquals(content.copyOfRange(range.first, range.last + 1), bytes)
        assertEquals(401, http.newCall(request(null, bearer = "wrong")).execute().use { it.code })
        assertEquals(416, http.newCall(request("bytes=9000000-")).execute().use { it.code })
        File(folder, "downloaded").writeText("yes")
        assertTrue(withTimeout(10.seconds) { closed.receive() }, "房间解散要和断线分得开")
        client.close()
        assertNotNull(File(folder, "done").writeText("yes"))
        Unit
    }
}
