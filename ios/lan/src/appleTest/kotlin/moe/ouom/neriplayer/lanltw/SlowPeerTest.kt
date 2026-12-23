package moe.ouom.neriplayer.lanltw

import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.kmp.jdk.SocketTransport
import moe.ouom.neriplayer.kmp.jdk.Thread
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanReadableMedia

class SlowPeerTest {
    /** 请求断断续续地来，正文半天才取一点，都不能当成断线 */
    @Test
    fun slowPeersStillGetTheWholeFile() {
        val content = ByteArray(6_000_000) { (it * 13 + it / 997).toByte() }
        val id = "0123456789abcdef0123456789abcdef0123"
        val server = LanMediaServer()
        try {
            server.start(5_000, true)
            server.publishBorrowed(id, runBlocking { LanReadableMedia.fingerprint { ByteArrayInputStream(content) }.first }, "audio/flac")
            val request = "GET /media/$id HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer ${server.grant("guest")}\r\n\r\n".encodeToByteArray()
            SocketTransport.open(server.listeningPort).let { socket ->
                val output = socket.getOutputStream()
                Thread.sleep(150)
                output.write(request, 0, 20)
                Thread.sleep(150)
                output.write(request, 20, request.size - 20)
                // 这么久没人收，中间的缓冲早就满了
                Thread.sleep(600)
                val reply = socket.getInputStream().readBytes()
                socket.close()
                assertTrue(reply.decodeToString(0, 15).startsWith("HTTP/1.1 200 OK"))
                assertContentEquals(content, reply.copyOfRange(reply.size - content.size, reply.size))
            }
        } finally {
            server.stop()
        }
    }
}
