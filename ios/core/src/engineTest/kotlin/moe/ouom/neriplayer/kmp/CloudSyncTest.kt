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

    /** 钥匙串写不进去时不报错，只是内容没变 */
    var refusedSecret: String? = null
    var unreadableSecret: String? = null
    val vault = object : CredentialVault {
        val values = HashMap<String, String>()
        override fun read(name: String): String? = if (credentialsAvailable && name != unreadableSecret) values[name] else null
        override fun write(name: String, value: String?) {
            if (name == refusedSecret) return
            if (value == null) values.remove(name) else values[name] = value
        }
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

    private fun server(id: String, password: String) = ServerAccount(id, id, "https://$id.example.com", "neri", password)

    private suspend fun Phone.signIn(key: String, secret: String, user: String) {
        vault.write(key, secret)
        library.setValue("account_$key", "{\"userId\":\"$user\",\"name\":\"听众 $user\"}")
    }

    /** 另一台设备上登了三个平台、加了两台服务器、连着 GitHub，导出的一份 */
    private suspend fun fullBackup(): String {
        val phone = Phone("旧手机")
        phone.open()
        listOf(MusicCore.KEY_NETEASE, MusicCore.KEY_BILI, MusicCore.KEY_YOUTUBE).forEach { phone.signIn(it, "文件里的", "1") }
        phone.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "文件里的"), server("b", "文件里的"))))
        phone.sync.restoreTargets(SavedTargets(github = listOf("someone", "neri-sync", "token"), manual = listOf("GITHUB")))
        return phone.logins().export().also { phone.close() }
    }

    /** 导入以后又换过的登录、服务器和同步，撤销时要留着。自己续期换了内容的不算换过 */
    @Test
    fun whatWasChangedAfterAnImportSurvivesItsUndo() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.signIn(MusicCore.KEY_YOUTUBE, "原来的", "7")
        val before = phone.logins().export()
        phone.logins().restore(imported)
        phone.signIn(MusicCore.KEY_NETEASE, "后来登的", "2")
        phone.vault.write(MusicCore.KEY_BILI, null)
        phone.vault.write(MusicCore.KEY_YOUTUBE, "续过期的")
        phone.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("a", "改过的"), server("b", "文件里的"))))
        phone.sync.disconnect(SyncTarget.GITHUB)
        val later = listOf("me", "later", "mine")
        phone.sync.restoreTargets(SavedTargets(github = later))
        phone.logins().rewind(before, imported)
        assertEquals("后来登的", phone.vault.read(MusicCore.KEY_NETEASE))
        assertTrue("听众 2" in phone.library.value("account_${MusicCore.KEY_NETEASE}").orEmpty())
        assertNull(phone.vault.read(MusicCore.KEY_BILI))
        assertEquals("原来的", phone.vault.read(MusicCore.KEY_YOUTUBE))
        assertTrue("听众 7" in phone.library.value("account_${MusicCore.KEY_YOUTUBE}").orEmpty())
        assertEquals(listOf("a" to "改过的"), decodeServers(phone.vault.read(MusicCore.KEY_SERVERS)).map { it.id to it.password })
        assertEquals(later, phone.sync.savedTargets().github)
        phone.close()
    }

    /** 换手机以后只剩地址、等着重新登录的，导入又撤销以后地址还在 */
    @Test
    fun anAddressWithoutItsLoginComesBackWhenAnImportIsUndone() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.sync.restoreTargets(SavedTargets(github = listOf("me", "mine", "lost"), webDav = listOf("https://example.test", "sync", "user", "lost")))
        phone.vault.write("sync_github_token", null)
        phone.vault.write("sync_webdav_password", null)
        val before = phone.logins().export()
        assertEquals(mapOf("GITHUB" to listOf("me", "mine"), "WEBDAV" to listOf("https://example.test", "sync", "user")), phone.sync.savedTargets().addresses)
        assertTrue(phone.sync.savedTargets().github.isEmpty() && phone.sync.savedTargets().webDav.isEmpty())
        phone.logins().restore(imported)
        assertEquals("neri-sync", phone.sync.savedTargets().github[1])
        assertEquals(listOf("GITHUB"), phone.sync.savedTargets().manual)
        phone.logins().rewind(before, imported)
        assertEquals(before, phone.logins().export())
        // 登录那一步没成，已经换好的同步也要换回来
        phone.refusedSecret = MusicCore.KEY_NETEASE
        assertFailsWith<NeriException> { phone.logins().restore(imported) }
        phone.logins().rewind(before, imported)
        assertEquals(before, phone.logins().export())
        phone.close()
    }

    /** 密码没存进钥匙串，地址和开关就都不能换 */
    @Test
    fun aTargetWhoseLoginCannotBeSavedIsNotConnected() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        phone.sync.restoreTargets(SavedTargets(webDav = listOf("https://example.test", "sync", "user", "lost")))
        phone.vault.write("sync_webdav_password", null)
        val before = phone.logins().export()
        phone.refusedSecret = "sync_webdav_password"
        val wanted = SavedTargets(webDav = listOf("https://other.test", "sync", "user", "secret"), manual = listOf("WEBDAV"))
        assertEquals(ErrorKind.STORAGE, assertFailsWith<NeriException> { phone.sync.restoreTargets(wanted) }.kind)
        assertEquals(before, phone.logins().export())
        phone.close()
    }

    /** 有一项换不回来时要说出来，别的照样换回来 */
    @Test
    fun oneLoginThatCannotBeUndoneDoesNotKeepTheRest() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        val before = phone.logins().export()
        phone.logins().restore(imported)
        phone.refusedSecret = MusicCore.KEY_NETEASE
        assertEquals(ErrorKind.STORAGE, assertFailsWith<NeriException> { phone.logins().rewind(before, imported) }.kind)
        assertEquals("文件里的", phone.vault.read(MusicCore.KEY_NETEASE))
        assertNull(phone.vault.read(MusicCore.KEY_BILI))
        assertNull(phone.vault.read(MusicCore.KEY_SERVERS))
        assertTrue(phone.sync.savedTargets().github.isEmpty())
        phone.close()
    }

    /** 两个同步是分开的，一个的令牌删不掉，另一个也要换回来 */
    @Test
    fun oneTargetThatCannotBeUndoneDoesNotKeepTheOther() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        val before = phone.sync.savedTargets()
        val imported = SavedTargets(github = listOf("someone", "neri-sync", "token"), webDav = listOf("https://example.test", "sync", "user", "secret"))
        phone.sync.restoreTargets(imported)
        phone.refusedSecret = "sync_github_token"
        assertEquals(ErrorKind.STORAGE, assertFailsWith<NeriException> { phone.sync.rewindTargets(before, imported) }.kind)
        val left = phone.sync.savedTargets()
        assertEquals(imported.github to emptyList(), left.github to left.webDav, "没删掉的还算连着，界面上看得到")
        phone.close()
    }

    /** 导入以后去同步页拨过开关，这个连接就算是用户自己的了 */
    @Test
    fun aTargetWhoseSwitchWasMovedStaysAfterTheUndo() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        val before = phone.sync.savedTargets()
        val login = listOf("someone", "neri-sync", "token")
        for (manual in listOf(null, listOf("GITHUB"))) for (isMoved in listOf(true, false)) {
            val imported = SavedTargets(github = login, manual = manual)
            phone.sync.restoreTargets(imported)
            if (isMoved) phone.sync.setAutomatic(SyncTarget.GITHUB, enabled = manual != null)
            phone.sync.rewindTargets(before, imported)
            assertEquals(if (isMoved) login else emptyList(), phone.sync.savedTargets().github, "$manual $isMoved")
            phone.sync.disconnect(SyncTarget.GITHUB)
            phone.sync.setAutomatic(SyncTarget.GITHUB, enabled = true)
        }
        phone.close()
    }

    /** 和云端合并过的歌单撤销不了，“撤销”的提示还在时先不自己同步 */
    @Test
    fun nothingIsSyncedByItselfWhileAnImportCanBeUndone() = runTest {
        val phone = Phone("手机")
        val calls = mutableListOf<SyncTarget>()
        val sync = phone.automatic(this) { target -> calls += target; Result.success(SyncResult(true, "ok")) }
        phone.library.createPlaylist("待同步")
        sync.hold(true)
        sync.syncEdits()
        assertEquals(emptyList(), calls)
        sync.hold(false)
        sync.syncEdits()
        assertEquals(listOf(SyncTarget.WEBDAV, SyncTarget.GITHUB), calls, "放开以后补上，只补一次")
        phone.close()
    }

    /** 以前导出的可能带着空密码，不能拿它换掉这里等着重新登录的地址 */
    @Test
    fun aTargetWithoutAPasswordInTheFileIsLeftOut() = runBlocking {
        val phone = Phone("新手机")
        phone.open()
        phone.sync.restoreTargets(SavedTargets(webDav = listOf("https://example.test", "sync", "user", "lost")))
        phone.vault.write("sync_webdav_password", null)
        val before = phone.logins().export()
        phone.sync.restoreTargets(SavedTargets(github = listOf("someone", "neri-sync", " "), webDav = listOf("https://other.test", "sync", "user", "")))
        assertEquals(before, phone.logins().export())
        phone.sync.restoreTargets(SavedTargets(github = listOf("someone", "", "token"), webDav = listOf("", "sync", "user", "secret")))
        assertEquals(before, phone.logins().export())
        phone.close()
    }

    /** 钥匙串一时读不出来，不能当成一台服务器都没有 */
    @Test
    fun serversThatCannotBeReadAreNotWipedByAnUndo() = runBlocking {
        val imported = fullBackup()
        val phone = Phone("新手机")
        phone.open()
        phone.vault.write(MusicCore.KEY_SERVERS, encodeServers(listOf(server("c", "自己的"))))
        val before = phone.logins().export()
        phone.logins().restore(imported)
        phone.unreadableSecret = MusicCore.KEY_SERVERS
        phone.logins().rewind(before, imported)
        phone.unreadableSecret = null
        assertEquals(listOf("c", "a", "b"), decodeServers(phone.vault.read(MusicCore.KEY_SERVERS)).map { it.id })
        phone.close()
    }
}
