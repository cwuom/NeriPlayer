package moe.ouom.neriplayer.kmp.jdk

import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.read
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.usleep
import platform.posix.write

/** 慢网络上传大文件要很久，只要还有数据往来就不能放弃 */
class AppleHttpTest {
    @Test
    fun aSlowTransferIsNotCutOff() {
        val client = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build()
        val answer = client.newCall(request(DripServer(count = 10))).execute()
        assertEquals("..........", answer.body.source().readUtf8())
    }

    @Test
    fun aCallLimitCoversTheWholeTransfer() {
        val call = OkHttpClient().newCall(request(DripServer(count = 10)))
        call.timeout().timeout(1_000, TimeUnit.MILLISECONDS)
        assertFailsWith<SocketTimeoutException> { call.execute() }
    }

    /** 流量统计靠它，两条发请求的路都要报 */
    @Test
    fun bodySizesAreReported() {
        for (usesSockets in listOf(false, true)) {
            var sent = 0L
            var received = 0L
            val listener = object : EventListener() {
                override fun requestBodyEnd(call: Call, byteCount: Long) { sent += byteCount }
                override fun responseBodyEnd(call: Call, byteCount: Long) { received += byteCount }
            }
            val builder = OkHttpClient.Builder().eventListener(listener)
            if (usesSockets) builder.addNetworkInterceptor { it.proceed(it.request()) }
            val request = request(DripServer(count = 3)).newBuilder().post("hello".toRequestBody()).build()
            assertEquals("...", builder.build().newBuilder().build().newCall(request).execute().body.source().readUtf8())
            assertEquals(5L to 3L, sent to received, "usesSockets=$usesSockets")
        }
    }

    /** 收到一半断了，已经收下的也算流量 */
    @Test
    fun aBrokenDownloadIsStillCounted() {
        for (usesSockets in listOf(false, true)) {
            var received = 0L
            val listener = object : EventListener() {
                override fun responseBodyEnd(call: Call, byteCount: Long) { received += byteCount }
            }
            val builder = OkHttpClient.Builder().eventListener(listener)
            if (usesSockets) builder.addNetworkInterceptor { it.proceed(it.request()) }
            assertFailsWith<java.io.IOException> { builder.build().newCall(request(DripServer(count = 3, promised = 10))).execute().body.source().readUtf8() }
            assertEquals(3L, received, "usesSockets=$usesSockets")
        }
    }

    /** 没连上就没有用掉流量 */
    @Test
    fun anUploadThatNeverStartedIsNotCounted() {
        var sent = 0L
        val listener = object : EventListener() {
            override fun requestBodyEnd(call: Call, byteCount: Long) { sent += byteCount }
        }
        val request = Request.Builder().url("http://127.0.0.1:1/").post("hello".toRequestBody()).build()
        assertFailsWith<java.io.IOException> { OkHttpClient.Builder().eventListener(listener).build().newCall(request).execute() }
        assertEquals(0L, sent)
    }

    private fun request(server: DripServer) = Request.Builder().url("http://127.0.0.1:${server.port}/").build()
}

/** 只回答一次，每 0.4 秒给一个字节。[promised] 比 [count] 大时，说好的没给完就断开 */
@OptIn(ObsoleteWorkersApi::class, ExperimentalForeignApi::class)
private class DripServer(count: Int, promised: Int = count) {
    val port: Int

    init {
        val listener = socket(AF_INET, SOCK_STREAM, 0)
        port = memScoped {
            val address = alloc<sockaddr_in>().apply {
                sin_family = AF_INET.convert()
                sin_addr.s_addr = 0x0100007Fu
            }
            check(bind(listener, address.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0 && listen(listener, 1) == 0)
            val size = alloc<socklen_tVar>().apply { value = sizeOf<sockaddr_in>().convert() }
            getsockname(listener, address.ptr.reinterpret(), size.ptr)
            (address.sin_port.toInt() and 0xff shl 8) or (address.sin_port.toInt() shr 8)
        }
        Worker.start(name = "drip").executeAfter(0) {
            val peer = accept(listener, null, null)
            memScoped {
                val on = alloc<IntVar>().apply { value = 1 }
                setsockopt(peer, SOL_SOCKET, SO_NOSIGPIPE, on.ptr, sizeOf<IntVar>().convert())
            }
            ByteArray(4096).usePinned { read(peer, it.addressOf(0), 4096u) }
            send(peer, "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: $promised\r\nConnection: close\r\n\r\n")
            repeat(count) {
                usleep(400_000u)
                send(peer, ".")
            }
            close(peer)
            close(listener)
        }
    }

    private fun send(peer: Int, text: String) {
        val bytes = text.encodeToByteArray()
        bytes.usePinned { write(peer, it.addressOf(0), bytes.size.convert()) }
    }
}
