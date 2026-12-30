package moe.ouom.neriplayer.engine.lan

import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import okhttp3.OkHttpClient
import okhttp3.Request

class SharingTest {
    private val content = ByteArray(300_000) { (it * 7).toByte() }

    /** 还在一点点往下下的文件 */
    private class Growing(folder: File, private val content: ByteArray) : HostAudio {
        private val file = RandomAccessFile(File(folder, "audio"), "rw")
        override val path: String = File(folder, "audio").path
        override val lengthBytes: Long = content.size.toLong()

        @kotlin.concurrent.Volatile
        var ready = 0
        @kotlin.concurrent.Volatile
        var isBroken = false

        fun grow(to: Int) {
            file.seek(ready.toLong())
            file.write(content, ready, to - ready)
            ready = to
        }

        override fun available(offset: Long): Long = if (isBroken) -1 else (ready - offset).coerceAtLeast(0)
    }

    private fun sharing(block: suspend CoroutineScope.(audio: Growing, get: (String?) -> Pair<Int, ByteArray>, broken: () -> Int) -> Unit) {
        val folder = File.createTempFile("neri-share", null).also { it.delete(); it.mkdirs() }
        val server = LanMediaServer()
        var broken = 0
        try {
            server.start(30_000, true)
            val audio = Growing(folder, content)
            val id = UUID.randomUUID().toString()
            server.share(id, "audio/flac", audio) { broken++ }
            val token = server.grant("guest")
            val http = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).callTimeout(20, TimeUnit.SECONDS).build()
            val url = LanEndpoint("http://127.0.0.1:1/ws?x=1", server.listeningPort, token).url(id)
            runBlocking {
                block(audio, { range ->
                    val request = Request.Builder().url(url).header("Authorization", "Bearer $token").header("Accept-Encoding", "identity")
                    range?.let { request.header("Range", it) }
                    http.newCall(request.build()).execute().use { it.code to it.body.bytes() }
                }, { broken })
            }
        } finally {
            server.stop()
            folder.deleteRecursively()
        }
    }

    @Test
    fun guestsReadWhileTheHostIsStillDownloading() = sharing { audio, get, broken ->
        audio.grow(100_000)
        val whole = async(Dispatchers.Default) { get(null) }
        delay(150)
        audio.grow(200_000)
        delay(150)
        audio.grow(content.size)
        val (code, bytes) = whole.await()
        assertEquals(200, code)
        assertContentEquals(content, bytes)
        val part = get("bytes=1000-1999")
        assertEquals(206, part.first)
        assertContentEquals(content.copyOfRange(1000, 2000), part.second)
        assertEquals(0, broken())
    }

    @Test
    fun hostIsToldWhenItsOwnSourceBreaks() = sharing { audio, get, broken ->
        audio.grow(50_000)
        val whole = async(Dispatchers.Default) { runCatching { get(null) } }
        delay(100)
        audio.isBroken = true
        val received = whole.await().getOrNull()
        assertTrue(received == null || received.second.size < content.size)
        assertTrue(broken() >= 1)
    }

    @Test
    fun addressesAreBuiltFromTheControlConnection() {
        assertEquals("http://192.168.1.9:5000/media/abc", LanEndpoint("http://user:pw@192.168.1.9:39001/ws?q=1#f", 5000, "t").url("abc"))
    }

    @Test
    fun startsMoveOnWhenTheyComeTooLate() {
        assertEquals(StartPlan(1_500, 10_000), StartTiming.plan(1_000, 1_500.0, 0.0, 0, 10.0, 200_000))
        val nudged = checkNotNull(StartTiming.plan(1_000, 1_500.0, 0.0, 100, 10.0, 200_000))
        assertEquals(1_400, nudged.atMs, "正的偏移是提前出声")
        val late = checkNotNull(StartTiming.plan(5_000, 1_500.0, 0.0, 0, 10.0, 200_000))
        assertTrue(late.atMs >= 5_000)
        assertEquals(10_000 + late.atMs - 1_500, late.positionMs)
        assertNull(StartTiming.plan(300_000, 1_500.0, 0.0, 0, 10.0, 200_000))
        assertEquals(StartPlan(1_500, 10_000), StartTiming.agreed(1_000, 1_500.0, 0.0, 0, 10.0, 200_000))
        assertEquals(StartPlan(1_400, 10_000), StartTiming.agreed(1_400, 1_900.4, 400.0, 100, 10.0, 200_000))
        assertNull(StartTiming.agreed(1_501, 1_500.0, 0.0, 0, 10.0, 200_000), "约好的时刻过了不能自己改")
        assertNull(StartTiming.agreed(1_450, 1_500.0, 0.0, 100, 10.0, 200_000))
        assertTrue(StartTiming.isPreview("netease", 200_000, 30_000))
        assertTrue(!StartTiming.isPreview("netease", 200_000, 199_000))
    }
}
