package moe.ouom.neriplayer.kmp

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.data.sync.engine.SyncFailure
import moe.ouom.neriplayer.data.sync.engine.SyncProblem
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.data.sync.store.github.SecureTokenStorage
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.kmp.app.CloudSync
import moe.ouom.neriplayer.kmp.app.CoreConfig
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.SavedTargets
import moe.ouom.neriplayer.kmp.app.SyncTarget
import moe.ouom.neriplayer.kmp.app.SyncTrouble

class GitHubConnectionTest {
    private var isPrivate = true
    private var exists = true
    private val asked = mutableListOf<String>()
    private val moved = AtomicLong()
    private val reached = CompletableDeferred<Unit>()
    private var gate: CountDownLatch? = null
    private val threads = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = threads
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            moved.addAndGet(exchange.requestBody.readAllBytes().size.toLong())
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
            moved.addAndGet(bytes.size.toLong())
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

    /** 流量统计里要看得到同步用了多少，新建仓库时发出去的也算 */
    @Test
    fun whatSyncSendsAndReceivesIsCounted() = runBlocking {
        TrafficSource.entries.forEach(TrafficCount::take)
        exists = false
        assertTrue(engine.connectGitHub("token", "backup").isSuccess)
        assertTrue(asked.any { it.startsWith("POST") })
        assertEquals(moved.get(), TrafficCount.take(TrafficSource.SYNC))
        assertEquals(0, TrafficCount.take(TrafficSource.SYNC))
        assertEquals(0, TrafficCount.take(TrafficSource.CONTENT))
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

    private fun problem() = runBlocking { (engine.syncGitHub().exceptionOrNull() as SyncFailure).problem }

    /** 从备份恢复的连接没有经过上面那一问，仓库可能一直是公开的，也可能是后来改的 */
    @Test
    fun aRestoredPublicRepositoryIsNotSyncedBeforeTheUserAgrees() = runBlocking {
        val repository = "GET /repos/neri/backup"
        engine.github.save("neri", "backup", "token")
        isPrivate = false
        repeat(2) {
            asked.clear()
            assertEquals(SyncProblem.PUBLIC_REPOSITORY, problem())
            assertEquals(listOf(repository), asked, "除了问是不是公开的，什么都不能做")
        }
        assertTrue(engine.github.isAutoSyncEnabled(), "开关留在原来的样子")
        exists = false
        asked.clear()
        assertEquals(SyncProblem.NOT_FOUND, problem())
        assertEquals(listOf(repository), asked, "问不到就先不同步")

        // 改成私有的以后不用再问用户
        exists = true
        isPrivate = true
        asked.clear()
        problem()
        assertTrue(asked.size > 1)
    }

    /** 上一版连着的私有仓库升级以后照样同步，不用重新登录，进度和开关都在。里面没有记查没查过 */
    @Test
    fun aConnectionOfTheLastReleaseKeepsSyncing() = runBlocking {
        fun opened(name: String, extra: String = ""): SyncEngine {
            File("$folder/$name").mkdirs()
            File("$folder/$name/github.json").writeText(
                "{\"owner\":\"neri\",\"repository\":\"backup\",\"auto_sync\":\"false\",\"target\":\"4:neri6:backup\",\"generation\":\"3\"," +
                    "\"last_sync_time\":\"5\",\"last_completed_sync_time\":\"5\",\"remote_version\":\"sha\",\"playlist_checkpoint\":\"seen\"$extra}"
            )
            return SyncEngine("$folder/$name", "$folder/cache", object : SyncSecrets {
                override fun read(name: String): String? = "token"
                override fun write(name: String, value: String?) = Unit
            }, Device("手机") { 1_790_000_000_000L }.sync, "http://127.0.0.1:${server.address.port}")
        }
        val engine = opened("old")
        val failure = engine.syncGitHub().exceptionOrNull() as SyncFailure
        assertNotEquals(SyncProblem.PUBLIC_REPOSITORY, failure.problem)
        assertTrue(asked.size > 1, "查过以后接着去同步")
        assertTrue(engine.github.isVetted())
        assertEquals(listOf("neri", "backup", "token"), listOf(engine.github.getRepoOwner(), engine.github.getRepoName(), engine.github.getToken()))
        assertEquals("seen" to "sha", engine.github.playlistCheckpoint() to engine.github.getLastRemoteSha())
        assertFalse(engine.github.isAutoSyncEnabled())

        // 装回旧版本换过仓库，记着的还是以前那个
        isPrivate = false
        val again = opened("downgraded", ",\"vetted\":\"neri/another\"").syncGitHub().exceptionOrNull() as SyncFailure
        assertEquals(SyncProblem.PUBLIC_REPOSITORY, again.problem)
    }

    /** 答应一次就够了，换成别的仓库、又从备份恢复一次都要重新问 */
    @Test
    fun agreeingLetsTheRestoredRepositorySync() = runBlocking {
        isPrivate = false
        val sync = sync(Vault())
        fun isVetted() = SecureTokenStorage(File("$folder/sync"), object : SyncSecrets {
            override fun read(name: String): String? = null
            override fun write(name: String, value: String?) = Unit
        }).isVetted()
        val saved = SavedTargets(github = listOf("neri", "backup", "token"))
        sync.restoreTargets(saved)
        assertFalse(isVetted())
        sync.usePublicRepository("neri/another")
        assertFalse(isVetted())
        sync.usePublicRepository("neri/backup")
        assertTrue(isVetted())
        assertEquals("sync GITHUB", asked.last())
        sync.disconnect(SyncTarget.GITHUB)
        sync.restoreTargets(saved)
        assertFalse(isVetted())

        // 自己连上的已经问过，不用再查
        engine.connectGitHub("token", "backup")
        engine.connectGitHub("token", "backup", allowsPublic = true)
        asked.clear()
        assertNotEquals(SyncProblem.PUBLIC_REPOSITORY, problem())
        engine.github.save("neri", "backup", "token")
        assertEquals(SyncProblem.PUBLIC_REPOSITORY, problem())
        engine.github.vet("neri", "backup")
        assertNotEquals(SyncProblem.PUBLIC_REPOSITORY, problem())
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
        syncTarget = { target, _ ->
            synchronized(asked) { asked += "sync $target" }
            if (target == SyncTarget.GITHUB) delay(500)
            Result.success(SyncResult(true, "ok"))
        }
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
        assertEquals(0, asked.count { it.startsWith("sync") })
    }

    /** 正在存的时候取消、马上又连一次，第二次紧跟着第一次存下。给出最后存着的地址 */
    private fun addressAfterConnectingAgain(stopsAgain: Boolean): String? = runBlocking {
        lateinit var sync: CloudSync
        var next: Deferred<Result<SyncTrouble?>>? = null
        sync = sync(Vault {
            if (next != null) {
                if (stopsAgain) sync.stopConnecting()
                return@Vault
            }
            sync.stopConnecting()
            next = async(Dispatchers.Default) { runCatching { sync.connectWebDav("http://127.0.0.1:${server.address.port}/quick/next", "", "neri", "password") } }
            // 等第二次问完服务器、排在后面等着存
            val isAsked = { synchronized(asked) { asked.any { "/quick/next" in it } } }
            for (i in 0 until 500) if (isAsked()) break else Thread.sleep(10)
            assertTrue(isAsked())
            Thread.sleep(500)
        })
        assertTrue(runCatching { sync.connectWebDav("http://127.0.0.1:${server.address.port}/quick", "", "neri", "password") }.isFailure)
        assertEquals(!stopsAgain, withTimeout(10_000) { next!!.await() }.isSuccess)
        sync.savedTargets().webDav.firstOrNull()?.substringAfter("127.0.0.1:${server.address.port}")
    }

    @Test
    fun cleaningUpACancelledConnectionLeavesTheNextOneAlone() = assertEquals("/quick/next", addressAfterConnectingAgain(stopsAgain = false))

    /** 取消以后还没去掉的，排在前面的同步不能拿去用 */
    @Test
    fun aCancelledConnectionIsNotSyncedBeforeItIsGone() = runBlocking {
        lateinit var sync: CloudSync
        var isReady = false
        var isShown = false
        sync = sync(Vault {
            if (!isReady) return@Vault
            sync.stopConnecting()
            // 前一个同步慢，等它的工夫刚存下的已经出现在名单里
            for (target in listOf(SyncTarget.GITHUB, SyncTarget.WEBDAV)) {
                launch(Dispatchers.Default) { sync.run(target) }
                Thread.sleep(100)
            }
        })
        sync.observe { list -> if (list.any { it.target == SyncTarget.WEBDAV }) isShown = true }
        sync.restoreTargets(SavedTargets(github = listOf("neri", "backup", "token"), webDav = emptyList()))
        isReady = true
        assertTrue(runCatching { sync.connectWebDav("http://127.0.0.1:${server.address.port}/quick", "", "neri", "password") }.isFailure)
        assertEquals(listOf("sync GITHUB"), synchronized(asked) { asked.filter { it.startsWith("sync") } })
        assertEquals(emptyList(), sync.savedTargets().webDav)
        assertFalse(isShown)
    }

    /** 等的人自己走了，服务器后来答应的也不算；再连一次照样会同步 */
    @Test
    fun aConnectionNobodyWaitsForIsNotKept() = runBlocking {
        val sync = sync(Vault())
        gate = CountDownLatch(1)
        val waiting = launch(Dispatchers.Default) { sync.connectWebDav("http://127.0.0.1:${server.address.port}/slow", "", "neri", "password") }
        reached.await()
        waiting.cancel()
        gate?.countDown()
        withTimeout(10_000) { waiting.join() }
        assertEquals(emptyList(), sync.savedTargets().webDav)
        assertNull(sync.connectWebDav("http://127.0.0.1:${server.address.port}/quick", "", "neri", "password"))
        withTimeout(10_000) { while (synchronized(asked) { "sync WEBDAV" !in asked }) delay(20) }
    }

    @Test
    fun nothingIsLeftWhenTheNextOneIsCancelledToo() = assertNull(addressAfterConnectingAgain(stopsAgain = true))
}
