package moe.ouom.neriplayer.mod.audio

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModStream
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import okio.Buffer
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/** 模组的歌曲文件都从这里取：范围、备用地址，和把播放列表接成一个文件 */
class ModFilesTest {
    private val folder = File(NSTemporaryDirectory(), "mod-files-${NSUUID().UUIDString}").apply { mkdirs() }
    private val server = MockWebServer()
    private val answers = HashMap<String, MockResponse>()
    private val media = ModMedia()
    private lateinit var harness: ModTestHarness
    private lateinit var audio: ModAudio
    private lateinit var files: ModFiles
    private val base get() = "http://localhost:${server.port}"

    @BeforeTest
    fun setUp() {
        harness = ModTestHarness(folder)
        audio = ModAudio(harness.manager, FakeLxPlatforms(), media, harness.clock::get)
        files = ModFiles(harness.manager, media, Dispatchers.IO)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answers[request.url.encodedPath] ?: MockResponse(code = 404)
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        harness.close()
        server.close()
        folder.deleteRecursively()
    }

    private suspend fun stream(answer: String, hosts: String = "localhost:${server.port}"): ModStream {
        harness.install(neri(
            "neri.source({ name: 'D', url: async () => ($answer) })", "permission source", "permission network $hosts", "permission network.lan"
        ))
        return audio.resolve(SongItem(1, "n", "a", "b", 0, 0, null, ModSongRef(ID, "1").mediaUri), "standard")
    }

    private fun ModFetch.readAll(): ByteArray {
        val all = Buffer()
        val chunk = ByteArray(1000)
        while (true) all.write(chunk, 0, read(chunk).takeIf { it >= 0 } ?: return all.readByteArray())
    }

    private fun answer(path: String, body: ByteArray, code: Int = 200) {
        answers[path] = MockResponse.Builder().code(code).body(Buffer().write(body)).build()
    }

    @Test
    fun aFileComesWithTheHeadersOfItsMod() = runBlocking {
        val sound = Random(1).nextBytes(300_000)
        answer("/a.mp3", sound, code = 206)
        val url = stream("{ url: '$base/a.mp3', headers: { Referer: 'https://r' } }").url
        assertTrue(ModFiles.isOwned(url))
        files.fetch(url, mapOf("Range" to "bytes=0-9")).use { fetch ->
            assertEquals(206, fetch.open().status)
            assertContentEquals(sound, fetch.readAll())
        }
        val request = server.takeRequest().headers
        assertEquals("https://r" to "bytes=0-9", request["Referer"] to request["Range"])
    }

    @Test
    fun anotherAddressIsTriedWhenTheFirstFails() = runBlocking {
        answer("/b.mp3", byteArrayOf(1, 2, 3))
        val stream = stream("{ url: 'http://localhost:1/a.mp3', urls: ['$base/gone.mp3', '$base/b.mp3'] }", "localhost:1 localhost:${server.port}")
        files.remember(stream.url, stream.candidateUrls)
        files.fetch(stream.url, emptyMap()).use { fetch ->
            assertEquals(200, fetch.open().status)
            assertContentEquals(byteArrayOf(1, 2, 3), fetch.readAll())
        }
        files.remember(stream.url, stream.candidateUrls.take(1))
        assertFailsWith<IOException> { files.fetch(stream.url, emptyMap()).open() }
        files.remember(stream.candidateUrls.first(), emptyList())
        assertEquals(404, files.fetch(stream.candidateUrls.first(), emptyMap()).open().status)
    }

    @Test
    fun aPlaceOutsideTheListIsRefusedOnce() = runBlocking {
        answers["/a.mp3"] = MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:${server.port}/b.mp3").build()
        assertEquals(403, files.fetch(stream("'$base/a.mp3'").url, emptyMap()).open().status)
        assertEquals(1, server.requestCount)
        answer("/list.m3u8", "#EXTM3U\n#EXTINF:1,\nhttp://127.0.0.1:${server.port}/1.aac\n#EXT-X-ENDLIST".encodeToByteArray())
        assertEquals(403, files.fetch(stream("'$base/list.m3u8'").url, emptyMap()).open().status)
        assertEquals(2, server.requestCount)
        assertTrue("127.0.0.1" in harness.log(ID))
    }

    private fun adts(size: Int, seed: Int): ByteArray = Random(seed).nextBytes(size).also { byteArrayOf(-1, -15, 80).copyInto(it) }
    private suspend fun join(list: String): Pair<ModFetch.Head, ByteArray> {
        answer("/list.m3u8", list.encodeToByteArray())
        return files.fetch(stream("'$base/list.m3u8'").url, emptyMap()).use { it.open() to if (list.isEmpty()) ByteArray(0) else it.readAll() }
    }

    @Test
    fun segmentsBecomeOneFile() = runBlocking {
        val sounds = (0 until 9).map { adts(5_000 + it, it) }
        val tag = "ID3".encodeToByteArray() + byteArrayOf(4, 0, 0, 0, 0, 1, 2) + ByteArray(130)
        sounds.forEachIndexed { index, sound -> answer("/hq/$index.aac", tag + sound) }
        answer("/hq/list.m3u8", ("#EXTM3U\r\n#EXT-X-TARGETDURATION:10\r\n" + sounds.indices.joinToString("") { "#EXTINF:9.9,\r\n$it.aac\r\n" } + "#EXT-X-ENDLIST").encodeToByteArray())
        val (head, joined) = join(
            """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.2,mp4a.40.5"
            lq/list.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=320000,CODECS="mp4a.40.2"
            hq/list.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=1920x1080
            video.m3u8
            """.trimIndent()
        )
        assertEquals("audio/aac", head.headers["Content-Type"])
        assertContentEquals(sounds.reduce(ByteArray::plus), joined)
    }

    @Test
    fun encryptedAndSlicedSegmentsAreJoinedToo() = runBlocking {
        val secret = Random(5).nextBytes(16)
        val sounds = (0 until 3).map { adts(1_000 + it, it) }
        fun sealed(index: Int, iv: ByteArray) = Cipher.getInstance("AES/CBC/PKCS5Padding")
            .apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(iv)) }.doFinal(sounds[index])
        answer("/key", secret)
        answer("/0", sealed(0, ByteArray(16).also { it[15] = 7 }))
        answer("/1", sealed(1, ByteArray(16) { 0x11 }))
        // 这台服务器不认区间，每次都从头给
        answer("/2", ByteArray(100) + sounds[2])
        val (_, joined) = join(
            """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:7
            #EXT-X-KEY:METHOD=AES-128,URI="key"
            #EXTINF:1,
            0
            #EXT-X-KEY:METHOD=AES-128,URI="key",IV=0x${"11".repeat(16)}
            #EXTINF:1,
            1
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:1,
            #EXT-X-BYTERANGE:400@100
            2
            #EXTINF:1,
            #EXT-X-BYTERANGE:602
            2
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        assertContentEquals(sounds.reduce(ByteArray::plus), joined)
        assertEquals(1, generateSequence { if (server.requestCount > 0) runCatching(server::takeRequest).getOrNull() else null }.take(server.requestCount).count { it.url.encodedPath == "/key" })
    }

    /** 每个包 188 字节：先是节目表，然后画面和声音混在一起 */
    private fun transport(sound: ByteArray): ByteArray {
        val out = Buffer()
        fun packet(pid: Int, starts: Boolean, content: ByteArray) {
            val room = 184 - content.size
            out.write(byteArrayOf(0x47, ((if (starts) 0x40 else 0) or (pid shr 8)).toByte(), pid.toByte(), if (room > 0) 0x30 else 0x10))
            if (room > 0) out.write(ByteArray(room) { if (it == 0) (room - 1).toByte() else if (it == 1) 0 else -1 })
            out.write(content)
        }
        fun section(vararg bytes: Int) = byteArrayOf(0) + bytes.map(Int::toByte).toByteArray() + ByteArray(4)
        packet(0, true, section(0, 0xb0, 13, 0, 1, 0xc1, 0, 0, 0, 1, 0xe1, 0))
        packet(0x100, true, section(2, 0xb0, 23, 0, 1, 0xc1, 0, 0, 0xe1, 1, 0xf0, 0, 0x1b, 0xe1, 1, 0xf0, 0, 0x0f, 0xe1, 2, 0xf0, 0))
        val header = byteArrayOf(0, 0, 1, 0xc0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5) + ByteArray(5)
        var rest = header + sound
        var first = true
        while (rest.isNotEmpty()) {
            packet(0x101, first, ByteArray(184) { 9 })
            packet(0x102, first, rest.copyOf(minOf(184, rest.size)))
            rest = rest.drop(184).toByteArray()
            first = false
        }
        return out.readByteArray()
    }

    @Test
    fun onlyTheSoundIsTakenOutOfTransportStreams() = runBlocking {
        val sounds = (0 until 3).map { adts(3_000 + 111 * it, it) }
        sounds.forEachIndexed { index, sound -> answer("/$index.ts", transport(sound)) }
        val (head, joined) = join("#EXTM3U\n" + sounds.indices.joinToString("") { "#EXTINF:9,\n$it.ts\n" } + "#EXT-X-ENDLIST\n")
        assertEquals("audio/aac", head.headers["Content-Type"])
        assertContentEquals(sounds.reduce(ByteArray::plus), joined)
    }

    @Test
    fun whatCannotBeJoinedIsSaidOnce() = runBlocking {
        answer("/1.aac", ByteArray(500) { 'x'.code.toByte() })
        for ((list, reason) in listOf(
            "#EXTM3U\n#EXTINF:1,\n1.aac\n" to "live playlists",
            "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:1,\n1.aac\n#EXT-X-ENDLIST" to "encrypted",
            "#EXTM3U\n#EXTINF:1,\nmissing.aac\n#EXT-X-ENDLIST" to "HTTP 404",
            "#EXTM3U\n#EXTINF:1,\n1.aac\n#EXT-X-ENDLIST" to "not audio",
            "#EXTM3U\n#EXT-X-ENDLIST" to "empty",
            "<html></html>" to "not a playlist"
        )) {
            answer("/list.m3u8", list.encodeToByteArray())
            assertEquals(415, files.fetch(stream("'$base/list.m3u8'").url, emptyMap()).use { it.open().status }, reason)
            assertTrue(reason in harness.log(ID), harness.log(ID))
        }
    }

    @Test
    fun closingLetsAWaitingReaderGo() = runBlocking {
        answers["/a.mp3"] = MockResponse.Builder().body("x".repeat(10_000)).throttleBody(1_000, 600, TimeUnit.SECONDS).build()
        val fetch = files.fetch(stream("'$base/a.mp3'").url, emptyMap())
        val reading = async(Dispatchers.IO) { runCatching { fetch.open(); fetch.readAll() }.exceptionOrNull() }
        delay(300)
        fetch.close()
        assertTrue(reading.await() is IOException)
        assertNull(runCatching { fetch.open() }.getOrNull())
    }

    /** 播放器常在两次读取之间取消，这时没有哪次读取正等着被打断 */
    @Test
    fun readingOnAfterClosingIsAnOrdinaryFailure() = runBlocking<Unit> {
        answer("/a.mp3", Random(2).nextBytes(2_000_000))
        val fetch = files.fetch(stream("'$base/a.mp3'").url, emptyMap())
        fetch.open()
        assertTrue(fetch.read(ByteArray(1000)) > 0)
        fetch.close()
        assertFailsWith<IOException> { fetch.readAll() }
    }
}
