package moe.ouom.neriplayer.core.update.download

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import moe.ouom.neriplayer.core.update.AppUpdateDownload
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures
import moe.ouom.neriplayer.core.update.route.GitHubAccess
import moe.ouom.neriplayer.network.proxy.GitHubProxy
import okio.Buffer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdateDownloaderTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val requested = CopyOnWriteArrayList<String>()
    private val files = mutableMapOf<String, ByteArray>()
    private lateinit var directory: File
    @Volatile
    private var slowBody = false
    private val ranges = CopyOnWriteArrayList<String?>()
    private var answers: (String) -> MockResponse? = { null }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.url.encodedPath.removePrefix("/")
                requested += name
                ranges += request.headers["Range"]
                answers(name)?.let { return it }
                val body = files[name] ?: return MockResponse(code = 404)
                val response = MockResponse.Builder().code(200).body(Buffer().write(body))
                if (slowBody) response.throttleBody(160 * 1024, 1, TimeUnit.SECONDS)
                return response.build()
            }
        }
        server.start()
        directory = temporary.newFolder("updates")
        files["target.apk"] = fixture("target.zip")
        files["patch.npdelta"] = fixture("patch.npdelta")
    }

    @After
    fun tearDown() {
        server.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun `matching delta is downloaded and patched instead of the full APK`() = runTest {
        val progress = mutableListOf<AppUpdateProgress>()

        val apk = downloader().obtain(candidate(delta = download("patch.npdelta")), base(), true, progress::add)

        assertArrayEquals(files.getValue("target.apk"), apk.readBytes())
        assertEquals(listOf("patch.npdelta"), requested)
        assertTrue(progress.all { it.usingDelta })
        assertEquals(AppUpdateProgress.Stage.Patch, progress.last().stage)
        assertEquals(listOf(apk.name), directory.list()?.toList())
    }

    @Test
    fun `broken delta falls back to the full APK`() = runTest {
        files["broken.npdelta"] = files.getValue("patch.npdelta").copyOf().also { it[it.size - 20] = 0x7f }

        val apk = downloader().obtain(candidate(delta = download("broken.npdelta")), base(), true) {}

        assertArrayEquals(files.getValue("target.apk"), apk.readBytes())
        assertEquals(listOf("broken.npdelta", "target.apk"), requested)
    }

    @Test
    fun `delta preference off or missing base downloads the full APK`() = runTest {
        downloader().obtain(candidate(delta = download("patch.npdelta")), base(), false) {}
        downloader().clearDirectory()
        downloader().obtain(candidate(delta = download("patch.npdelta")), null, true) {}

        assertEquals(listOf("target.apk", "target.apk"), requested)
    }

    @Test
    fun `a file name that points elsewhere cannot touch anything outside the update folder`() = runTest {
        val outside = File(directory.parentFile, "settings.pb").apply { writeText("mine") }
        listOf("../settings.pb", "..", "", outside.path).forEach { name ->
            val full = candidate().let { it.copy(apk = it.apk.copy(name = name)) }
            val error = runCatching { downloader().obtain(full, null, true) {} }.exceptionOrNull()
            assertEquals(name, AppUpdateError.InvalidMetadata, (error as? AppUpdateException)?.error)

            downloader().clearDirectory()
            val patch = download("patch.npdelta").copy(name = name)
            assertEquals("target.apk", downloader().obtain(candidate(patch), base(), true) {}.name)
        }
        assertEquals("mine", outside.readText())
    }

    @Test
    fun `a package that could fill the storage is refused before anything is requested`() = runTest {
        val apk = candidate().apk
        suspend fun refusal(size: Long, free: Long): AppUpdateError? = runCatching {
            downloader(freeSpace = free).obtain(candidate().copy(apk = apk.copy(size = size)), null, true) {}
        }.exceptionOrNull().let { (it as? AppUpdateException)?.error }

        listOf(300 * MEBIBYTE, Long.MAX_VALUE, 0L, -1L).forEach { size ->
            assertEquals("size=$size", AppUpdateError.InvalidMetadata, refusal(size, free = Long.MAX_VALUE))
        }
        assertEquals(AppUpdateError.Storage, refusal(200 * MEBIBYTE, free = 210 * MEBIBYTE))
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `without room for the delta only the full APK is downloaded`() = runTest {
        val apk = files.getValue("target.apk").size
        val patch = download("patch.npdelta")
        val progress = mutableListOf<AppUpdateProgress>()

        downloader(freeSpace = 64 * MEBIBYTE + apk).obtain(candidate(patch), base(), true, progress::add)
        listOf(300 * MEBIBYTE, Long.MAX_VALUE, 0L).forEach { size ->
            downloader().clearDirectory()
            downloader().obtain(candidate(patch.copy(size = size)), base(), true, progress::add)
        }

        assertEquals(List(4) { "target.apk" }, requested)
        assertFalse(progress.any { it.usingDelta })
        assertEquals(0L, progress.first().completedBytes)
    }

    @Test
    fun `a delta that cannot be unpacked for lack of space gives way to the full APK`() = runTest {
        val patch = download("patch.npdelta")
        // 两个安装文件放得下，但合成时还要展开旧安装包
        val free = 64 * MEBIBYTE + patch.size + files.getValue("target.apk").size

        val apk = downloader(freeSpace = free).obtain(candidate(patch), base(), true) {}

        assertArrayEquals(files.getValue("target.apk"), apk.readBytes())
        assertEquals(listOf("patch.npdelta", "target.apk"), requested)
    }

    @Test
    fun `a patch for another APK is not applied`() = runTest {
        files["other.apk"] = files.getValue("target.apk") + 1
        val other = candidate(download("patch.npdelta")).copy(apk = download("other.apk"))
        val stages = mutableSetOf<AppUpdateProgress.Stage>()

        val apk = downloader().obtain(other, base(), true) { stages += it.stage }

        assertArrayEquals(files.getValue("other.apk"), apk.readBytes())
        assertEquals(setOf(AppUpdateProgress.Stage.Download), stages)
    }

    @Test
    fun `verified APK from an earlier attempt is reused without network`() = runTest {
        val first = downloader().obtain(candidate(), null, true) {}
        requested.clear()

        val second = downloader().obtain(candidate(), null, true) {}

        assertEquals(first, second)
        assertTrue(requested.isEmpty())
    }

    @Test
    fun `checksum mismatch never leaves an installable file behind`() = runTest {
        val wrong = candidate().let { it.copy(apk = it.apk.copy(sha256 = "0".repeat(64))) }

        try {
            downloader().obtain(wrong, null, true) {}
            fail("Mismatching APK was accepted")
        } catch (error: AppUpdateException) {
            assertEquals(AppUpdateError.Verification, error.error)
        }
        assertTrue(directory.list().isNullOrEmpty())
    }

    @Test
    fun `a package that is no longer published asks for a new check`() = runTest {
        val missing = candidate().let { it.copy(apk = it.apk.copy(url = server.url("/missing.apk").toString())) }

        try {
            downloader().obtain(missing, null, true) {}
            fail("Missing package was accepted")
        } catch (error: AppUpdateException) {
            assertEquals(AppUpdateError.NoRelease, error.error)
        }
    }

    @Test
    fun `resuming asks only for the missing part and starts over when it does not fit`() = runTest {
        val whole = files.getValue("target.apk")
        val half = whole.size / 2
        val received = whole.copyOf(half)
        val range = "bytes=$half-"
        val rest = MockResponse.Builder().code(206).addHeader("Content-Range", "bytes $half-${whole.size - 1}/${whole.size}")
            .body(Buffer().write(whole, half, whole.size - half)).build()

        // 第一条线路给出的前半份正确：只补后半份
        assertArrayEquals(whole, downloadAfterBreak(received, resumed = { rest }).readBytes())
        assertEquals(listOf(null, range), ranges)

        // 前半份是错的：接起来校验不过，在同一条线路上从头下载
        ranges.clear()
        val shown = mutableListOf<Long>()
        assertArrayEquals(whole, downloadAfterBreak(ByteArray(half), resumed = { rest }, shown::add).readBytes())
        assertEquals(listOf(null, range, null), ranges)
        assertTrue("$shown", 0L in shown.drop(1))

        // 服务器认为已经没有内容可续
        ranges.clear()
        assertArrayEquals(whole, downloadAfterBreak(received, resumed = { MockResponse(code = 416) }).readBytes())
        assertEquals(listOf(null, range, null), ranges)
    }

    @Test
    fun `a web page from a proxy is thrown away and the next address is used`() = runTest {
        files["proxy/${server.url("/target.apk")}"] = "<html>verify you are human</html>".toByteArray()

        val apk = downloader(GitHubProxy(server.url("/proxy/"))).obtain(candidate(), null, true) {}

        assertArrayEquals(files.getValue("target.apk"), apk.readBytes())
        assertEquals(listOf(null, null), ranges)
        assertEquals("target.apk", requested.last())
    }

    @Test
    fun `a file that cannot be written is a storage problem, not a network one`() = runTest {
        val blocked = temporary.newFile("not-a-folder")

        try {
            AppUpdateDownloader(client, blocked, "NeriPlayer/test").obtain(candidate(), null, true) {}
            fail("Package was stored inside a file")
        } catch (error: AppUpdateException) {
            assertEquals(AppUpdateError.Storage, error.error)
        }
    }

    @Test
    fun `an increment that does not fit is not followed by the larger full package`() = runTest {
        // 同名目录占住位置，写入必然失败
        answers = { name -> File(directory, "$name.part").mkdirs(); null }

        try {
            downloader().obtain(candidate(delta = download("patch.npdelta")), base(), true) {}
            fail("Increment was stored over a folder")
        } catch (error: AppUpdateException) {
            assertEquals(AppUpdateError.Storage, error.error)
        }
        assertEquals(listOf("patch.npdelta"), requested)
    }

    @Test
    fun `too many requests while downloading is not a network problem`() = runTest {
        answers = { MockResponse(code = 429) }

        try {
            downloader().obtain(candidate(), null, true) {}
            fail("A refused request was accepted")
        } catch (error: AppUpdateException) {
            assertEquals(AppUpdateError.RateLimited, error.error)
        }
    }

    @Test
    fun `cancelling interrupts a stalled download right away`() = runBlocking {
        slowBody = true
        // 2 MiB 以 160 KiB/s 下发要十几秒，第一份进度在 128 KiB 时就会到
        files["large.apk"] = ByteArray(2 shl 20)
        val large = candidate().copy(apk = download("large.apk"))
        val reading = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) { downloader().obtain(large, null, true) { if (it.completedBytes > 0L) reading.complete(Unit) } }
        // 收到第一批字节才说明响应体已经在读，此时取消才能证明能打断阻塞中的读取
        withTimeout(10_000) { reading.await() }
        val cancelled = System.nanoTime()
        job.cancelAndJoin()

        // 慢速响应要几十秒才能读完，取消应在读取中途立即生效
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelled) < 2_000)
        assertTrue(directory.list().isNullOrEmpty())
    }

    @Test
    fun `stale cleanup drops interrupted and old files but keeps fresh APKs`() {
        val fresh = File(directory, "fresh.apk").apply { writeText("x") }
        val partial = File(directory, "fresh.apk.part").apply { writeText("x") }
        val old = File(directory, "old.apk").apply { writeText("x"); setLastModified(1_000L) }
        val work = File(directory, "work").apply { mkdirs() }

        downloader().clearStale(now = fresh.lastModified() + 1_000L)

        assertTrue(fresh.exists())
        assertFalse(partial.exists())
        assertFalse(old.exists())
        assertFalse(work.exists())
    }

    /** 第一个地址声明了完整长度却只发出 [received] 就断开，第二个地址用 [resumed] 回应续传请求 */
    private suspend fun downloadAfterBreak(received: ByteArray, resumed: () -> MockResponse, onBytes: (Long) -> Unit = {}): File {
        val whole = files.getValue("target.apk")
        files["second"] = whole
        var broken = true
        answers = { name ->
            when {
                name == "target.apk" && broken -> {
                    broken = false
                    MockResponse.Builder().code(200).body(Buffer().write(received))
                        .setHeader("Content-Length", whole.size).onResponseEnd(SocketEffect.CloseSocket()).build()
                }
                name == "second" && ranges.last() != null -> resumed()
                else -> null
            }
        }
        val target = candidate().let { it.copy(apk = it.apk.copy(apiUrl = server.url("/second").toString())) }
        return downloader().also { it.clearDirectory() }.obtain(target, null, true) { onBytes(it.completedBytes) }
    }

    private fun downloader(vararg proxies: GitHubProxy, freeSpace: Long = Long.MAX_VALUE) =
        AppUpdateDownloader(client, directory, "NeriPlayer/test", access = GitHubAccess { proxies.toList() }, freeSpace = { freeSpace })

    private fun base(): File = temporary.newFile().apply { writeBytes(fixture("base.zip")) }

    private fun candidate(delta: AppUpdateDownload? = null) = AppUpdateTestFixtures.candidate(delta = delta).let {
        it.copy(apk = download("target.apk"))
    }

    private fun download(name: String): AppUpdateDownload {
        val bytes = files.getValue(name)
        return AppUpdateDownload(name, server.url("/$name").toString(), bytes.size.toLong(), sha256(bytes))
    }

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("update/delta/$name")).use { it.readBytes() }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MEBIBYTE = 1L shl 20
    }
}
