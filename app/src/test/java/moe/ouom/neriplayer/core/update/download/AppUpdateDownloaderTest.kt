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
import moe.ouom.neriplayer.core.update.AppUpdateDownload
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateException
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures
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

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.url.encodedPath.removePrefix("/")
                requested += name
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
    fun `cancelling interrupts a stalled download right away`() = runBlocking {
        slowBody = true
        // 2 MiB 以 160 KiB/s 下发要十几秒，第一份进度在 128 KiB 时就会到
        files["large.apk"] = ByteArray(2 shl 20)
        val large = candidate().copy(apk = download("large.apk"))
        val reading = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) { downloader().obtain(large, null, true) { reading.complete(Unit) } }
        // 收到第一份进度才说明响应体已经在读，此时取消才能证明能打断阻塞中的读取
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

    private fun downloader() = AppUpdateDownloader(client, directory, "NeriPlayer/test")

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
}
