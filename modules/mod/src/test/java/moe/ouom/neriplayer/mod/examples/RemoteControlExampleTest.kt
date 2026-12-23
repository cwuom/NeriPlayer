package moe.ouom.neriplayer.mod.examples

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.broker.ModPlayerState
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.server.freePort
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 遥控器示例从浏览器的角度走一遍 */
class RemoteControlExampleTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val id = "com.example.remote-control"
    private val client = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()

    @Before
    fun engine() = HostEngine.require()

    @Test
    fun thePageShowsTheSongAndControlsThePlayer() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            harness.keepServers()
            val port = freePort()
            harness.install(File(System.getProperty("neri.mod.docs"), "examples/remote-control.js").readText())
            harness.manager.setSetting(id, "port", JsonPrimitive("$port"))
            withTimeout(10_000) { harness.manager.servers.states.first { it[id]?.spec?.port == port } }
            val key = checkNotNull(harness.manager.servers.address(id)).local.substringAfter("key=")
            fun request(path: String, body: String? = null) = client.newCall(
                Request.Builder().url("http://127.0.0.1:$port$path").header("Authorization", "Bearer $key")
                    .apply { if (body != null) post(body.toRequestBody()) }.build()
            ).execute()

            request("/").use { assertTrue("new EventSource('/events')" in it.body.string()) }
            request("/api/now").use { assertTrue(""""title":"晴天"""" in it.body.string()) }
            request("/events").use { stream ->
                assertTrue(""""playing":true""" in stream.body.source().readUtf8Line().orEmpty())
                harness.manager.report(ModHook.StateChanged) { ModPlayerState(harness.services.song, playing = false, positionMs = 2_000L) }
                stream.body.source().readUtf8Line()
                assertTrue(""""playing":false""" in stream.body.source().readUtf8Line().orEmpty())
            }
            listOf("/api/toggle", "/api/next", "/api/previous").forEach { path -> request(path, "").use { assertEquals(path, 204, it.code) } }
            request("/events").use { stream ->
                stream.body.source().readUtf8Line()
                request("/api/seek", """{"positionMs":30000}""").use { assertEquals(204, it.code) }
                stream.body.source().readUtf8Line()
                assertTrue("the page hears where the song is now", """"positionMs":30000""" in stream.body.source().readUtf8Line().orEmpty())
            }
            request("/api/seek", """{"positionMs":-1}""").use { assertEquals(400, it.code) }
            assertEquals(listOf("toggle", "next", "previous", "seek:30000"), harness.services.calls.toList())
            assertEquals("a link opened by mistake changes nothing", 404, request("/api/next").use { it.code })
        }
    }
}
