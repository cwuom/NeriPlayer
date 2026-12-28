package moe.ouom.neriplayer.kmp

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import moe.ouom.neriplayer.kmp.app.CloudSync
import moe.ouom.neriplayer.kmp.app.CoreConfig
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.decodeServers
import moe.ouom.neriplayer.kmp.app.encodeServers
import moe.ouom.neriplayer.kmp.app.LoginArchive
import moe.ouom.neriplayer.kmp.app.MusicCore
import moe.ouom.neriplayer.kmp.app.SavedTargets
import moe.ouom.neriplayer.kmp.app.SyncConnection
import moe.ouom.neriplayer.kmp.app.SyncTarget
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount

/** 一台装着应用的设备，[open] 相当于冷启动 */
private class Phone(name: String, now: () -> Long = { Clock.System.now().toEpochMilliseconds() }) {
    private val folder = temporaryDatabasePath() + "-files"
    private val config = CoreConfig("$folder/db", "$folder/documents", "$folder/downloads", "$folder/sync", "$folder/cache", name)
    var credentialsAvailable = true
    val vault = object : CredentialVault {
        val values = HashMap<String, String>()
        override fun read(name: String): String? = if (credentialsAvailable) values[name] else null
        override fun write(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
        override fun clear() = values.clear()
    }
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()), now)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val library = LibraryStore(context)
    lateinit var sync: CloudSync
        private set

    suspend fun open() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        sync = CloudSync(scope, context, config, vault) {}
        library.ensureFavorites()
        sync.start()
    }

    fun close() = scope.cancel()

    suspend fun automatic(scope: CoroutineScope, send: suspend (SyncTarget) -> Result<SyncResult>): CloudSync {
        val automatic = CloudSync(scope, context, config, vault, syncTarget = { send(it) }) {}
        automatic.restoreTargets(SavedTargets(listOf("owner", "repo", "test"), listOf("https://example.test", "sync", "user", "test")))
        return automatic
    }

    /** 等到 [time] 之后的那次自动同步做完 */
    suspend fun awaitSync(time: Long) = withTimeout(60_000) {
        val states = MutableStateFlow(emptyList<SyncConnection>())
        val watching = sync.observe { states.value = it }
        states.first { list -> list.any { !it.isRunning && it.lastSyncedAt > time } }
        watching.cancel()
    }

    fun logins(onRestored: () -> Unit = {}) = LoginArchive(vault, library, sync, onRestored)

    suspend fun names() = library.playlists().filterNot { it.isLocalFiles }.map { it.name }.toSet()
}

class CloudSyncTest {
    @Test
    fun disablingTheNextTargetDuringAutomaticSyncStillAllowsManualSync() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        lateinit var sync: CloudSync
        sync = phone.automatic(this) { target ->
            calls += target
            if (target == SyncTarget.WEBDAV) sync.setAutomatic(SyncTarget.GITHUB, enabled = false)
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV), calls)
        sync.run(SyncTarget.GITHUB)
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB), calls)
        phone.close()
    }

    @Test
    fun aTargetSwitchedOffDuringTheRunStillGetsTheEditsLater() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        lateinit var sync: CloudSync
        sync = phone.automatic(this) { target ->
            calls += target
            if (calls.size == 1) sync.setAutomatic(SyncTarget.GITHUB, enabled = false)
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.syncEdits()
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV), calls, "关着的那个不用管，另一个也已经传过了")
        sync.setAutomatic(SyncTarget.GITHUB, enabled = true)
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.WEBDAV, SyncTarget.GITHUB), calls)
        sync.syncEdits()
        assertEquals(3, calls.size)
        phone.close()
    }

    @Test
    fun aSyncTheUserStartsCountsForItsTargetOnly() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(this) { target ->
            calls += target
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("待同步")
        sync.run(SyncTarget.WEBDAV)
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.WEBDAV, SyncTarget.GITHUB), calls)
        sync.syncEdits()
        assertEquals(3, calls.size)
        phone.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedTargetLeavesEditsForBackgroundSync() = runTest {
        val phone = Phone("手机") { testScheduler.currentTime }
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(backgroundScope) { target ->
            calls += target
            if (calls.size == 1) Result.failure(IllegalStateException("offline")) else Result.success(SyncResult(true, "ok"))
        }
        sync.start()
        runCurrent()
        phone.library.createPlaylist("离线")
        sync.syncEdits()
        val both = listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB)
        assertEquals(both, calls)
        advanceTimeBy(31_000)
        assertEquals(both, calls, "启动检查和改动防抖都不能额外重试")
        sync.syncEdits()
        assertEquals(both + both, calls)
        sync.syncEdits()
        assertEquals(4, calls.size)
        phone.close()
    }

    @Test
    fun onlyEditsPresentAtTheStartAreAcknowledged() = runTest {
        val phone = Phone("手机")
        var calls = 0
        val sync = phone.automatic(this) {
            if (++calls == 1) phone.library.createPlaylist("传输期间")
            Result.success(SyncResult(true, "ok"))
        }
        phone.library.createPlaylist("传输之前")
        sync.syncEdits()
        sync.syncEdits()
        assertEquals(4, calls)
        sync.syncEdits()
        assertEquals(4, calls)
        phone.close()
    }

    @Test
    fun cancellationAndDeferredResultsKeepTheSameEditsPending() = runTest {
        val phone = Phone("手机")
        var calls = 0
        val sync = phone.automatic(this) {
            when (++calls) {
                1 -> throw CancellationException("cancelled")
                in 2..4 -> Result.success(SyncResult(true, "pending", messageKind = SyncResultMessage.LOCAL_CHANGES_PENDING))
                else -> Result.success(SyncResult(true, "ok"))
            }
        }
        phone.library.createPlaylist("待上传")
        assertFailsWith<CancellationException> { sync.syncEdits() }
        sync.syncEdits()
        assertEquals(5, calls)
        sync.syncEdits()
        assertEquals(7, calls)
        sync.syncEdits()
        assertEquals(7, calls)
        phone.close()
    }

    /** 一个进程里同时只能有一次同步，两台设备要轮着来 */
    @Test
    fun changesTravelWithoutAnybodyPressingSync() = runBlocking {
        val address = testEnvironment("NERI_WEBDAV_URL")?.takeIf { it.isNotBlank() } ?: return@runBlocking
        val folder = "auto-${temporaryDatabasePath().hashCode().toUInt()}"
        val phone = Phone("手机")
        val tablet = Phone("平板")
        for (device in listOf(phone, tablet)) {
            device.open()
            assertNull(device.sync.connectWebDav(address, folder, "neri", "neri-test"))
            device.awaitSync(0)
            if (device === phone) device.close()
        }
        tablet.library.createPlaylist("平板上建的")
        tablet.credentialsAvailable = false
        tablet.sync.syncEdits()
        tablet.credentialsAvailable = true
        tablet.sync.syncEdits()
        tablet.close()

        val opened = Clock.System.now().toEpochMilliseconds()
        phone.open()
        phone.awaitSync(opened)
        phone.close()
        assertEquals(setOf("我喜欢的音乐", "平板上建的"), phone.names())
    }

    /** 自动同步的开关跟着文件里的来；以前导出的没有记，就保持现状 */
    @Test
    fun theAutomaticSwitchComesWithTheConnection() = runBlocking {
        val github = listOf("someone", "neri-sync", "token")
        val phone = Phone("新手机")
        phone.open()
        phone.sync.setAutomatic(SyncTarget.GITHUB, false)
        phone.sync.restoreTargets(SavedTargets(github = github))
        assertEquals(listOf("GITHUB"), phone.sync.savedTargets().manual)
        phone.sync.disconnect(SyncTarget.GITHUB)
        phone.sync.setAutomatic(SyncTarget.GITHUB, false)
        phone.sync.restoreTargets(SavedTargets(github = github, manual = emptyList()))
        assertEquals(emptyList<String>(), phone.sync.savedTargets().manual)
        phone.close()
    }

    @Test
    fun loginsMoveToANewDeviceAndLeaveTheRestAlone() = runBlocking {
        val old = Phone("旧手机")
        val new = Phone("新手机")
        old.open()
        new.open()
        old.vault.write(MusicCore.KEY_NETEASE, "{\"MUSIC_U\":\"old\"}")
        old.library.setValue("account_${MusicCore.KEY_NETEASE}", "旧昵称")
        old.sync.restoreTargets(SavedTargets(github = listOf("someone", "neri-sync", "token")))
        new.vault.write(MusicCore.KEY_BILI, "{\"SESSDATA\":\"new\"}")
        new.sync.restoreTargets(SavedTargets(github = listOf("other", "other-sync", "kept")))

        fun server(id: String, password: String) = ServerAccount(id, id, "https://$id.example.com", "neri", password)
        old.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "从文件来"))))
        new.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "旧的"), server("b", "后来加的"))))

        old.sync.setAutomatic(SyncTarget.GITHUB, false)
        old.sync.restoreTargets(SavedTargets(webDav = listOf("https://example.test", "sync", "user", "secret"), manual = listOf("WEBDAV")))
        val before = new.logins().export()
        var restored = 0
        val imported = old.logins().export()
        new.logins { restored++ }.restore(imported)
        assertEquals(listOf("WEBDAV"), new.sync.savedTargets().manual, "新连上的照原来的开关，已经连着的不动")

        assertEquals("{\"MUSIC_U\":\"old\"}", new.vault.read(MusicCore.KEY_NETEASE))
        assertEquals("旧昵称", new.library.value("account_${MusicCore.KEY_NETEASE}"))
        assertEquals("{\"SESSDATA\":\"new\"}", new.vault.read(MusicCore.KEY_BILI), "文件里没有的账号不能动")
        assertEquals(listOf("other", "other-sync", "kept"), new.sync.savedTargets().github, "已经连着的同步不能换掉")
        assertEquals(
            mapOf("a" to "从文件来", "b" to "后来加的"),
            decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).associate { it.id to it.password }, "导出之后才加的服务器要留着"
        )
        assertEquals(1, restored)
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { new.logins().restore("not json") }.kind)

        // 撤销以后和导入之前一模一样
        new.logins().rewind(before, imported)
        assertEquals(before, new.logins().export())
        assertNull(new.vault.read(MusicCore.KEY_NETEASE))
        assertEquals("旧的", decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).first { it.id == "a" }.password)
        assertTrue(new.sync.savedTargets().webDav.isEmpty())

        // 导入以后才登录的账号、才添加的服务器，撤销时不能跟着没了
        new.logins().restore(imported)
        new.vault.write(MusicCore.KEY_BILI, "{\"SESSDATA\":\"later\"}")
        new.vault.write(MusicCore.KEY_SERVERS, encodeServers(decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).filter { it.id != "b" } + server("c", "刚加的")))
        new.logins().rewind(before, imported)
        assertEquals("{\"SESSDATA\":\"later\"}", new.vault.read(MusicCore.KEY_BILI))
        assertEquals(listOf("a" to "旧的", "c" to "刚加的"), decodeServers(new.vault.read(MusicCore.KEY_SERVERS)).map { it.id to it.password }, "导入之后删掉的不能又回来")
        old.close()
        new.close()
    }
}
