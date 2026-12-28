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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.kmp.app.CoreConfig
import moe.ouom.neriplayer.kmp.app.CredentialVault
import moe.ouom.neriplayer.kmp.app.MusicCore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.mod.ModBuzzBeat
import moe.ouom.neriplayer.kmp.mod.ModCandidate
import moe.ouom.neriplayer.kmp.mod.ModDownloadJob
import moe.ouom.neriplayer.kmp.mod.ModInfo
import moe.ouom.neriplayer.kmp.mod.ModNotice
import moe.ouom.neriplayer.kmp.mod.ModPageLink
import moe.ouom.neriplayer.kmp.mod.ModPlayerSpot
import moe.ouom.neriplayer.kmp.mod.ModQuestion
import moe.ouom.neriplayer.kmp.mod.HomeFact
import moe.ouom.neriplayer.kmp.mod.ModSnack
import moe.ouom.neriplayer.kmp.mod.ModSurface
import moe.ouom.neriplayer.kmp.mod.ModTroubleKind
import moe.ouom.neriplayer.kmp.mod.ModWork
import moe.ouom.neriplayer.kmp.mod.ModsConfig
import moe.ouom.neriplayer.kmp.mod.PlatformData
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.AudioEngine
import moe.ouom.neriplayer.kmp.playback.EngineItem
import moe.ouom.neriplayer.kmp.playback.PlaybackStatus

/** 真正的脚本引擎加上完整的核心，网络是假的。各个测试共用 */
internal abstract class ModTestCase {
    protected val main: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    protected val folder = temporaryDatabasePath().removeSuffix(".db")
    protected val secrets = HashMap<String, String>()

    /** 钥匙串写不进去时不报错，只是内容没变 */
    protected var refusesSecrets = false
    protected var onSecretRead: (String) -> Unit = {}
    protected val vault = object : CredentialVault {
        override fun read(name: String): String? {
            onSecretRead(name)
            return secrets[name]
        }
        override fun write(name: String, value: String?) {
            if (refusesSecrets) return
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
    private var round = 0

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
        shown = emptyList()
        val current = ++round
        // 上一轮的列表可能晚一步才到，不能混进这一轮
        val watching = core.mods.observe { if (current == round) shown = it }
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

    /** 菜单要等脚本登记好才有 */
    protected suspend fun runOnlyMenu(song: Song) {
        until("the menu is there") { core.mods.menu(core.mods.about(song)).isNotEmpty() }
        core.mods.runMenu(core.mods.menu(core.mods.about(song)).single(), core.mods.about(song))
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
        val TEXTS = testEnvironment("NERI_MOD_TEXTS")!!
    }
}

/** 再加上一个假的发声器，歌能真的一首首放下去 */
internal abstract class ModPlayerCase : ModTestCase() {
    /** 一装上就开始放，进度由测试拨 */
    protected inner class Speaker : AudioEngine {
        val loaded = mutableListOf<EngineItem>()
        var position = 0L
        override fun prepareForLoad() = Unit
        override fun load(item: EngineItem, startMs: Long, autoplay: Boolean) {
            loaded += item
            position = startMs
            core.player.onPlaybackChanged(item.token, playing = autoplay, buffering = false)
        }
        override fun enqueueNext(item: EngineItem?) = Unit
        override fun skipToEnqueued() = Unit
        override fun play() = core.player.onPlaybackChanged(loaded.last().token, playing = true, buffering = false)
        override fun pause() = core.player.onPlaybackChanged(loaded.last().token, playing = false, buffering = false)
        override fun stop() = Unit
        override fun seek(positionMs: Long) { position = positionMs }
        override fun setRate(rate: Float) = Unit
        override fun positionMs(): Long = position
    }

    protected val speaker = Speaker()

    /** 本机文件不用联网就能放 */
    protected fun file(name: String) = Song(Platform.LOCAL, id = name, title = name, artist = "歌手", durationMs = 200_000, relativePath = "$name.mp3")

    protected fun withPlayer(block: suspend () -> Unit) = withMods {
        withContext(main) { core.player.attach(speaker) }
        block()
    }

    protected suspend fun play(vararg names: String, index: Int = 0) = withContext(main) { core.player.play(names.map(::file), index, shuffle = false) }

    /** 一秒一秒地放过去 */
    protected suspend fun listen(seconds: IntRange) = withContext(main) {
        for (second in seconds) {
            speaker.position = second * 1_000L
            core.player.onProgress(speaker.loaded.last().token, speaker.position, 200_000)
        }
    }

    protected suspend fun playing(name: String) = until("$name is playing") { core.player.current.let { it.song?.title == name && it.status == PlaybackStatus.PLAYING } }

    protected fun said(id: String): List<String> = core.mods.logs(id).asReversed().map { it.message }

    protected fun script(id: String, permissions: List<String>, body: String) =
        (listOf("/**", " * @neri 1", " * @id com.example.$id", " * @name $id") + permissions.map { " * @permission $it" } + " */" + body.trimIndent()).joinToString("\n")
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
    val snacks = mutableListOf<ModSnack>()
    override fun show(snack: ModSnack) {
        snacks += snack
    }
    var home = emptyList<HomeFact>()
    override fun homeFacts() = home
    override fun copy(text: String) = Unit
    val opened = mutableListOf<String>()
    override fun open(url: String) {
        opened += url
    }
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
    val sounds = mutableListOf<Pair<Int, Float>>()
    val beats = mutableListOf<ModBuzzBeat>()
    override fun vibrate(beats: List<ModBuzzBeat>): Boolean = this.beats.addAll(beats)
    override fun canVibrate() = true
    override fun playSound(sound: PlatformData, volume: Float): String? = null.also { sounds += sound.length.toInt() to volume }
    var work: ModWork? = null
    override fun showWork(work: ModWork?) {
        this.work = work
    }
    val pages = mutableListOf<ModPageLink>()
    val signIns = mutableListOf<String>()
    override fun signIn(modId: String) {
        signIns += modId
    }
    override fun open(page: ModPageLink) {
        pages += page
    }
    val spots = mutableListOf<ModPlayerSpot>()
    override fun open(spot: ModPlayerSpot) {
        spots += spot
    }
}
