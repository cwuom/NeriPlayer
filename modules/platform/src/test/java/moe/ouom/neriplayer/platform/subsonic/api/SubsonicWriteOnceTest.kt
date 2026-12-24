package moe.ouom.neriplayer.platform.subsonic.api

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.platform.subsonic.auth.SubsonicProfile
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicWriteOnceTest {
    private val requests = Collections.synchronizedList(mutableListOf<String>())

    /** 收到请求后不回答就断开的方法，每个只断一次 */
    private val unanswered = Collections.synchronizedSet(mutableSetOf("getPlaylists", "updatePlaylist"))
    private val unavailable = Collections.synchronizedSet(mutableSetOf<String>())

    @Test
    fun `a playlist change whose answer is lost is not sent again`() = runBlocking {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                try { while (true) server.accept().let { socket -> thread(isDaemon = true) { socket.use(::answer) } } }
                catch (_: IOException) { }
            }
            val client = SubsonicClient(OkHttpClient())
            val profile = SubsonicProfile("server-a", "A", "http://127.0.0.1:${server.localPort}/", "me")

            // 先留下一条空闲连接，它断开时 OkHttp 才会自动重发
            client.call(profile, "password", "ping")
            client.call(profile, "password", "getPlaylists")
            assertEquals(listOf("ping", "getPlaylists", "getPlaylists"), requests.toList())

            requests.clear()
            assertTrue(runCatching { client.call(profile, "password", "updatePlaylist") }.isFailure)
            assertEquals(listOf("updatePlaylist"), requests.toList())

            // 服务器说马上重试时，读取可以重来，改动不行
            requests.clear()
            unavailable += listOf("getPlaylists", "updatePlaylist")
            client.call(profile, "password", "getPlaylists")
            assertTrue(runCatching { client.call(profile, "password", "updatePlaylist") }.isFailure)
            assertEquals(listOf("getPlaylists", "getPlaylists", "updatePlaylist"), requests.toList())
        }
    }

    private fun answer(socket: Socket) {
        val input = socket.getInputStream().bufferedReader()
        while (true) {
            val request = input.readLine() ?: return
            while (input.readLine().orEmpty().isNotEmpty()) Unit
            val method = request.substringAfter("/rest/").substringBefore(".view")
            requests += method
            if (unanswered.remove(method)) return
            val status = if (unavailable.remove(method)) "503 Busy\r\nRetry-After: 0" else "200 OK"
            val body = """{"subsonic-response":{"status":"ok"}}"""
            socket.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${body.length}\r\n\r\n$body").toByteArray())
        }
    }
}
