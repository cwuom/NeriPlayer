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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.data.sync.engine.SyncFailure
import moe.ouom.neriplayer.data.sync.engine.SyncProblem
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.kmp.app.CloudSync
import moe.ouom.neriplayer.kmp.app.CoreConfig
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.SyncTarget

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
                path.startsWith("/quick/") -> 200 to ""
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

    /** 等服务器回答时还能改输入框。答应的是当时查的那个，换了令牌或仓库名要重新问 */
    @Test
    fun agreeingCountsOnlyForTheRepositoryThatWasAskedAbout() = runBlocking {
        isPrivate = false
        engine.connectGitHub("token", "backup")
        for ((token, repository) in listOf("token" to "another", "other-token" to "another")) {
            val refused = engine.connectGitHub(token, repository, allowsPublic = true).exceptionOrNull() as SyncFailure
            assertEquals(SyncProblem.PUBLIC_REPOSITORY, refused.problem, "$token $repository")
            assertNull(engine.github.getRepoName())
        }
        assertTrue(engine.connectGitHub("other-token", "another", allowsPublic = true).isSuccess)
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

    private class Vault(private val onWrite: () -> Unit = {}) : CredentialVault {
        private val values = HashMap<String, String>()
        override fun read(name: String): String? = values[name]
        override fun write(name: String, value: String?) {
            if (value == null) values.remove(name) else values[name] = value
            if (value != null) onWrite()
        }
        override fun clear() = values.clear()
    }

    private fun sync(vault: CredentialVault) = CloudSync(
        CoroutineScope(SupervisorJob() + Dispatchers.Default), Device("手机") { 1_790_000_000_000L }.context,
        CoreConfig("$folder/db", "$folder/documents", "$folder/downloads", "$folder/sync", "$folder/sync-cache", "手机"), vault,
        syncTarget = { _, _ -> synchronized(asked) { asked += "sync" }; Result.success(SyncResult(true, "ok")) }
    ) {}

    /** 网慢时点了取消，再连一次、断开别的都不用等上一次的服务器回答 */
    @Test
    fun aSlowServerHoldsUpNothingElse() = runBlocking {
        val sync = sync(Vault())
        gate = CountDownLatch(1)
        val slow = async(Dispatchers.Default) { runCatching { sync.connectWebDav("http://127.0.0.1:${server.address.port}/slow", "", "neri", "password") } }
        reached.await()
        withTimeout(10_000) { sync.disconnect(SyncTarget.GITHUB) }
        sync.stopConnecting()
        withTimeout(10_000) { assertNull(sync.connectWebDav("http://127.0.0.1:${server.address.port}/quick", "", "neri", "password")) }
        val connected = sync.savedTargets().webDav
        assertTrue(connected.first().endsWith("/quick"))
        gate?.countDown()
        assertTrue(slow.await().isFailure)
        assertEquals(connected, sync.savedTargets().webDav)
    }

    /** 正在存的那一下点了取消：不能留下来，过一会儿自己开始同步 */
    @Test
    fun cancellingWhileItIsBeingSavedLeavesNothingBehind() = runBlocking {
        lateinit var sync: CloudSync
        sync = sync(Vault { sync.stopConnecting() })
        assertTrue(runCatching { sync.connectWebDav("http://127.0.0.1:${server.address.port}/quick", "", "neri", "password") }.isFailure)
        assertEquals(emptyList(), sync.savedTargets().webDav)
        sync.syncEdits()
        assertEquals(0, asked.count { it == "sync" })
    }
}
