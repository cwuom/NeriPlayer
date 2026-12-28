package moe.ouom.neriplayer.kmp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.data.sync.engine.SyncFailure
import moe.ouom.neriplayer.data.sync.engine.SyncProblem
import moe.ouom.neriplayer.data.sync.store.SyncSecrets

class GitHubConnectionTest {
    private var isPrivate = true
    private var exists = true
    private val asked = mutableListOf<String>()
    private val reached = CompletableDeferred<Unit>()
    private var gate: CountDownLatch? = null
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            synchronized(asked) { asked += "${exchange.requestMethod} $path" }
            val (status, body) = when {
                path == "/user" -> 200 to """{"login":"neri"}"""
                exchange.requestMethod == "POST" -> 201 to repository(isPrivate = true)
                !exists -> 404 to """{"message":"Not Found"}"""
                else -> {
                    reached.complete(Unit)
                    gate?.await()
                    200 to repository(isPrivate)
                }
            }
            val bytes = body.encodeToByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val folder = temporaryDatabasePath() + "-github"
    private val engine = Device("手机") { 1_790_000_000_000L }.let { device ->
        SyncEngine("$folder/state", "$folder/cache", object : SyncSecrets {
            private val values = HashMap<String, String>()
            override fun read(name: String): String? = values[name]
            override fun write(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
        }, device.sync, "http://127.0.0.1:${server.address.port}")
    }

    private fun repository(isPrivate: Boolean) = """{"name":"backup","full_name":"neri/backup","owner":{"login":"neri"},"private":$isPrivate,"default_branch":"main"}"""

    @AfterTest
    fun stop() {
        gate?.countDown()
        server.stop(0)
        threads.shutdownNow()
    }

    @Test
    fun aPublicRepositoryIsUsedOnlyWhenTheUserAgrees() = runBlocking {
        isPrivate = false
        val refused = engine.connectGitHub("token", "backup").exceptionOrNull() as SyncFailure
        assertEquals(SyncProblem.PUBLIC_REPOSITORY, refused.problem)
        assertNull(engine.github.getRepoName())
        assertTrue(engine.connectGitHub("token", "backup", allowsPublic = true).isSuccess)
        assertEquals("neri" to "backup", engine.github.getRepoOwner() to engine.github.getRepoName())
    }

    @Test
    fun aPrivateOrNewRepositoryNeedsNoQuestion() = runBlocking {
        assertTrue(engine.connectGitHub("token", "backup").isSuccess)
        assertEquals(0, asked.count { it.startsWith("POST") })
        exists = false
        assertTrue(engine.connectGitHub("token", "backup").isSuccess)
        assertEquals("POST /user/repos", asked.last())
    }

    /** 等的时候点了取消，服务器后来才答应也不能存下来 */
    @Test
    fun cancellingWhileWaitingSavesNothing() = runBlocking {
        gate = CountDownLatch(1)
        val connecting = async(Dispatchers.Default) { engine.connectGitHub("token", "backup") }
        reached.await()
        connecting.cancel()
        gate?.countDown()
        connecting.join()
        assertTrue(connecting.isCancelled)
        assertNull(engine.github.getRepoName())
    }
}
