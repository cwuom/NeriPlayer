package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRemoteFile
import moe.ouom.neriplayer.core.player.karaoke.assets.sha256Of
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpatialModelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val requests = CopyOnWriteArrayList<String>()
    private val weights = ByteArray(50_000) { (it * 31).toByte() }
    private val file = KaraokeRemoteFile("model.bin", weights.size.toLong(), sha256Of(weights))
    private val files by lazy { KaraokeAssetStore(File(folder.root, "model")) }
    private val model by lazy {
        SpatialModel(
            files, { permitted -> KaraokeDownloader(OkHttpClient(), permitted = permitted) }, Dispatchers.IO, file, server.url("/release/").toString()
        ) { now }
    }
    private var now = 0L
    private var answer: () -> MockResponse = { MockResponse.Builder().body(Buffer().write(weights)).build() }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.url.encodedPath
                return answer()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun `it is downloaded once, when it is first needed`() = runBlocking {
        assertEquals(SpatialModelState.MISSING, model.state.value)
        List(3) { async { model.load() } }.awaitAll().forEach { assertArrayEquals(weights, it) }
        assertEquals(listOf("/release/model.bin"), requests)
        assertEquals(SpatialModelState.READY, model.state.value)
    }

    @Test
    fun `a network that may not be used is left alone`() = runBlocking {
        assertNull(model.load { false })
        assertEquals(SpatialModelState.MISSING, model.state.value)
        assertEquals(emptyList<String>(), requests)
        model.load()
        assertArrayEquals("no network is needed for a stored model", weights, model.load { false })
    }

    @Test
    fun `a failed download can be tried again`() = runBlocking {
        val good = answer
        for (bad in listOf(MockResponse(code = 404), MockResponse.Builder().body(Buffer().write(ByteArray(weights.size))).build())) {
            answer = { bad }
            model.retry()
            assertEquals(SpatialModelState.FAILED, model.state.value)
        }
        answer = good
        model.retry()
        assertArrayEquals(weights, model.load())
        assertEquals(SpatialModelState.READY, model.state.value)
    }

    @Test
    fun `a whole list of songs does not ask for a missing model again and again`() = runBlocking {
        val good = answer
        answer = { MockResponse(code = 404) }
        repeat(5) { assertNull(model.load()) }
        assertEquals(1, requests.size)
        now += SpatialModel.PAUSE_MS - 1
        assertNull(model.load())
        assertEquals(1, requests.size)
        answer = good
        now++
        assertArrayEquals(weights, model.load())
        assertEquals(2, requests.size)
    }

    @Test
    fun `a download stops as soon as the network may not be used any more`() = runBlocking {
        var asked = 0
        assertNull(model.load { asked++ == 0 })
        assertEquals(SpatialModelState.FAILED, model.state.value)
        assertEquals(emptyList<String>(), requests)
        assertEquals(2, asked)
    }

    @Test
    fun `a stored model that was damaged is downloaded again`() = runBlocking {
        model.load()
        files.modelFile(file).writeBytes(ByteArray(weights.size))
        assertArrayEquals(weights, model.load())
        assertEquals(2, requests.size)
    }

    /** 应用里写死的校验值，和核心仓库里测试用的那份一致，发布时传的也是它 */
    @Test
    fun `the published model is the one the core was tested with`() {
        val core = generateSequence(File("").absoluteFile, File::getParentFile)
            .map { it.resolve("np-submodule/NeriPlayer-Core/spatial/assets/spatial/shares.bin") }.first(File::isFile)
        assertEquals(SPATIAL_MODEL, KaraokeRemoteFile(SPATIAL_MODEL.name, core.length(), sha256Of(core)))
        assertTrue(SPATIAL_RELEASE_BASE_URL.startsWith("https://github.com/cwuom/NeriPlayer/releases/download/"))
    }
}
