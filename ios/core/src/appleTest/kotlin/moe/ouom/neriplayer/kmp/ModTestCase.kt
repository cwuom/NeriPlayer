package moe.ouom.neriplayer.kmp

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.kmp.app.CoreConfig
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.MusicCore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.mod.ModCandidate
import moe.ouom.neriplayer.kmp.mod.ModDownloadJob
import moe.ouom.neriplayer.kmp.mod.ModInfo
import moe.ouom.neriplayer.kmp.mod.ModNotice
import moe.ouom.neriplayer.kmp.mod.ModQuestion
import moe.ouom.neriplayer.kmp.mod.ModSurface
import moe.ouom.neriplayer.kmp.mod.ModTroubleKind
import moe.ouom.neriplayer.kmp.mod.ModsConfig
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.NeriException

/** 真正的脚本引擎加上完整的核心，网络是假的。各个测试共用 */
internal abstract class ModTestCase {
    protected val main: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    protected val folder = temporaryDatabasePath().removeSuffix(".db")
    protected val secrets = HashMap<String, String>()
    protected val vault = object : CredentialVault {
        override fun read(name: String) = secrets[name]
        override fun write(name: String, value: String?) {
            if (value == null) secrets.remove(name) else secrets[name] = value
        }
        override fun clear() = secrets.clear()
    }
    protected val surface = RecordingSurface()
    protected var answer = "{}"
    protected val http = FakeHttp { reply(it) }
    protected lateinit var database: Database
    protected lateinit var core: MusicCore
    protected var shown: List<ModInfo> = emptyList()

    @AfterTest
    fun cleanUp() {
        File(folder).deleteRecursively()
    }

    protected fun withMods(assets: String = testEnvironment("NERI_MOD_ASSETS")!!, block: suspend () -> Unit) = runBlocking(Dispatchers.Default) {
        File(folder).mkdirs()
        val config = CoreConfig(
            "$folder/library.db", "$folder/files", "$folder/downloads", "$folder/sync", "$folder/cache", "测试",
            mods = ModsConfig("$folder/home", assets, "1.0.0", "build-1", "zh-CN", TEXTS)
        )
        database = Database(config.databasePath, createSqliteDriver(), createDatabaseDispatcher())
        core = MusicCore(config, vault, http, database, main)
        core.start()
        core.mods.start(surface)
        core.mods.visibilityChanged(isShown = true)
        val watching = core.mods.observe { shown = it }
        until("the bundled mods are listed") { shown.size >= 11 }
        try {
            block()
        } finally {
            watching.cancel()
        }
    }

    protected open fun reply(request: HttpRequest): String = answer

    protected suspend fun until(what: String, check: suspend () -> Boolean) = try {
        withTimeout(10_000) { while (!check()) delay(20) }
    } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("timed out waiting until $what; notices ${surface.notices}; logs ${shown.associate { it.id to core.mods.logs(it.id).map { line -> line.message } }.filterValues { it.isNotEmpty() }}")
    }

    protected fun mod(id: String) = shown.first { it.id == id }

    protected suspend fun read(script: String): ModCandidate {
        val file = File(folder, "mod.js").apply { writeBytes(script.encodeToByteArray()) }
        return core.mods.readFile(file.path)
    }

    protected suspend fun install(script: String, vararg more: String): String {
        val candidate = read(script)
        core.mods.install(candidate, candidate.info.rights.filter { it.isGranted }.map { it.id }.toSet() + more)
        val id = candidate.info.id
        until("$id is installed") { shown.any { it.id == id } }
        return id
    }

    protected suspend fun trouble(action: suspend () -> Unit): ModTroubleKind {
        val error = assertFailsWith<NeriException> { action() }
        assertEquals(ErrorKind.MOD, error.kind)
        return assertNotNull(error.trouble).kind
    }

    private companion object {
        /** 应用里带的那一份对照表 */
        val TEXTS = testEnvironment("NERI_MOD_ASSETS")!!.substringBefore("/modules/") + "/ios/app/NeriPlayer/Resources/mod-texts.json"
    }
}

internal class RecordingSurface : ModSurface {
    val notices = mutableListOf<ModNotice>()
    var question: ModQuestion? = null
    override fun say(notice: ModNotice) {
        notices += notice
    }
    override fun show(question: ModQuestion?) {
        this.question = question
    }
    override fun copy(text: String) = Unit
    override fun open(url: String) = Unit
    override fun share(text: String) = Unit
    val started = mutableListOf<Song>()
    val deleted = mutableListOf<Song>()
    override fun startDownloads(job: ModDownloadJob) {
        started += job.songs
        job.finish(job.songs.size)
    }
    override fun deleteDownloads(job: ModDownloadJob) {
        deleted += job.songs
        job.finish(job.songs.size)
    }
    override fun vibrate(preset: String) = true
    override fun vibrate(pattern: List<Long>) = true
}
