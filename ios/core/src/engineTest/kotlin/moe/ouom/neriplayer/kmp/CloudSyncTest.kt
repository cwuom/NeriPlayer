package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.kmp.app.CloudSync
import moe.ouom.neriplayer.kmp.app.CoreConfig
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.decodeServers
import moe.ouom.neriplayer.kmp.app.encodeServers
import moe.ouom.neriplayer.kmp.app.LoginArchive
import moe.ouom.neriplayer.kmp.app.MusicCore
import moe.ouom.neriplayer.kmp.app.SavedTargets
import moe.ouom.neriplayer.kmp.app.SyncConnection
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount

/** 一台装着应用的设备，[open] 相当于冷启动 */
private class Phone(private val name: String) {
    private val folder = temporaryDatabasePath() + "-files"
    val vault = object : CredentialVault {
        val values = HashMap<String, String>()
        override fun read(name: String): String? = values[name]
        override fun write(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
        override fun clear() = values.clear()
    }
    private val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()))
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val library = LibraryStore(context)
    lateinit var sync: CloudSync
        private set

    suspend fun open() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val config = CoreConfig("$folder/db", "$folder/documents", "$folder/downloads", "$folder/sync", "$folder/cache", name)
        sync = CloudSync(scope, context, config, vault) {}
        library.ensureFavorites()
        sync.start()
    }

    fun close() = scope.cancel()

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
        tablet.sync.syncEdits()
        tablet.close()

        val opened = Clock.System.now().toEpochMilliseconds()
        phone.open()
        phone.awaitSync(opened)
        phone.close()
        assertEquals(setOf("我喜欢的音乐", "平板上建的"), phone.names())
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

        var restored = 0
        new.logins { restored++ }.restore(old.logins().export())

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
        old.close()
        new.close()
    }
}
