package moe.ouom.neriplayer.mod

import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus
import moe.ouom.neriplayer.mod.broker.AppPage
import moe.ouom.neriplayer.mod.broker.ModClosest
import moe.ouom.neriplayer.mod.broker.ModDevice
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.broker.ModLibrary
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.ModPlatform
import moe.ouom.neriplayer.mod.broker.ModPlatformPlaylist
import moe.ouom.neriplayer.mod.broker.ModPlatforms
import moe.ouom.neriplayer.mod.broker.ModPlayer
import moe.ouom.neriplayer.mod.broker.ModPlayerState
import moe.ouom.neriplayer.mod.broker.ModQueue
import moe.ouom.neriplayer.mod.broker.ModRadioPhase
import moe.ouom.neriplayer.mod.broker.ModRadioPlayer
import moe.ouom.neriplayer.mod.broker.ModRemoval
import moe.ouom.neriplayer.mod.broker.ModRepeat
import moe.ouom.neriplayer.mod.broker.ModScreen
import moe.ouom.neriplayer.mod.broker.ModSignedOutException
import moe.ouom.neriplayer.mod.broker.ModSnackbar
import moe.ouom.neriplayer.mod.broker.ModSnackbarEnd
import moe.ouom.neriplayer.mod.broker.ModSongFacts
import moe.ouom.neriplayer.mod.broker.ModSongMatch
import moe.ouom.neriplayer.mod.broker.ModVolume
import moe.ouom.neriplayer.mod.consent.ModConsent
import moe.ouom.neriplayer.mod.consent.ModConsentAnswer
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.dialog.ModProgress
import moe.ouom.neriplayer.mod.engine.NativeScriptEngine
import moe.ouom.neriplayer.mod.haptic.HapticFeel
import moe.ouom.neriplayer.mod.haptic.ModHaptics
import moe.ouom.neriplayer.mod.haptic.ModVibration
import moe.ouom.neriplayer.mod.live.SteadySound
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.page.ModHomeSection
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.sandbox.IsolateOutbox
import moe.ouom.neriplayer.mod.sandbox.ModIsolate
import moe.ouom.neriplayer.mod.sandbox.Sandbox
import moe.ouom.neriplayer.mod.sandbox.SandboxConnector
import moe.ouom.neriplayer.mod.sandbox.TurnWatchdog
import moe.ouom.neriplayer.mod.server.ModPorts
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue

/** 找到 buildHostScriptEngine 编出来的库；没有 CMake 的机器上跳过需要真引擎的用例 */
internal object HostEngine {
    private val library: File? = System.getProperty("neri.mod.hostEngineDirectory")?.let(::File)
        ?.listFiles { file -> file.extension in setOf("so", "dylib", "dll") }?.firstOrNull()

    fun require() {
        assumeTrue("host script engine is not available", library != null)
        NativeScriptEngine.loadLibrary = { System.load(checkNotNull(library).absolutePath) }
    }

    fun runtimeScript(name: String): String = File(System.getProperty("neri.mod.assets"), name).readText()
}

/** 记下模组让应用做的每一件事 */
internal class FakeServices {
    val calls = CopyOnWriteArrayList<String>()
    val song = SongItem(186016, "晴天", "周杰伦", "Netease叶惠美", 18905, 269_000, null)

    /** 本地文件，模组只拿得到摘要 */
    val localSong = SongItem(7, "我的录音", "我", "Local", 0, 60_000, null, "content://media/7")
    var state = ModPlayerState(song, playing = true, positionMs = 1_000L, speed = 1.1f)
    var queue = ModQueue(listOf(song, localSong), 0)
    var lyrics: ModLyrics? = ModLyrics("[00:01.00]故事的小黄花", null, null)
    val playlists = linkedMapOf(1L to mutableListOf(song), 2L to mutableListOf(localSong))

    /** 收藏正在和平台账号双向同步 */
    @Volatile
    var synced = false

    /** 用户对弹窗的回答，null 是关掉 */
    var answer: JsonElement? = JsonPrimitive(true)

    /** 弹窗一直开着，直到应用自己把它收走 */
    @Volatile
    var nobodyAnswers = false
    /** 一连几个弹窗的回答不一样时按顺序放进来，用完了才用 [answer] */
    val answers = ArrayDeque<JsonElement?>()
    val dialogs = CopyOnWriteArrayList<ModDialog>()

    /** 正在显示的进度弹窗，[cancel] 相当于用户点了取消 */
    val progress = MutableStateFlow<ModProgress?>(null)
    private val cancelled = MutableStateFlow(0)
    fun cancel() { cancelled.value++ }

    /** 正在放的和接着要放的 */
    @Volatile
    var upcoming = emptyList<SongItem>()

    val player = object : ModPlayer {
        override fun upcoming() = this@FakeServices.upcoming
        override suspend fun state() = this@FakeServices.state
        override suspend fun queue() = this@FakeServices.queue
        override suspend fun lyrics() = this@FakeServices.lyrics
        override suspend fun play() { calls += "play" }
        override suspend fun pause() { calls += "pause" }
        override suspend fun toggle() { calls += "toggle" }
        override suspend fun next() { calls += "next" }
        override suspend fun previous() { calls += "previous" }
        override suspend fun seekTo(positionMs: Long) { calls += "seek:$positionMs" }
        override suspend fun setRepeat(mode: ModRepeat) { calls += "repeat:${mode.id}" }
        override suspend fun setShuffle(enabled: Boolean) { calls += "shuffle:$enabled" }
        override suspend fun setSpeed(speed: Float) { calls += "speed:$speed" }
        override suspend fun playSongs(songs: List<SongItem>, index: Int) { calls += "playSongs:${names(songs)}:$index" }
        override suspend fun enqueue(songs: List<SongItem>, next: Boolean): Int {
            calls += "enqueue:${names(songs)}:$next"
            return songs.size
        }
        override suspend fun skipTo(index: Int) { calls += "skipTo:$index" }
    }

    val library = object : ModLibrary {
        override fun rebuild(track: ListenTogetherTrack) =
            SongItem(
                track.audioId.orEmpty().toLongOrNull() ?: 0L, track.name, track.artist, "rebuilt", 0, track.durationMs, track.coverUrl,
                channelId = track.channelId, audioId = track.audioId
            )

        override suspend fun playlists() = playlists.map { (id, songs) -> ModLibraryPlaylist(id, "歌单 $id", songs.size, id == 1L) }
        override suspend fun songs(playlistId: Long): List<SongItem>? = playlists[playlistId]
        override suspend fun isFavorite(song: SongItem) = song in playlists.getValue(1L)
        override suspend fun setFavorite(song: SongItem, favorite: Boolean) { calls += "favorite:${song.name}:$favorite" }
        override suspend fun create(title: String, songs: List<SongItem>): Long = 9L.also {
            calls += "create:$title:${names(songs)}"
            playlists[it] = songs.toMutableList()
        }
        override suspend fun add(playlistId: Long, songs: List<SongItem>): Int = songs.size.also {
            calls += "add:$playlistId:${names(songs)}"
            playlists[playlistId]?.addAll(songs)
        }
        override suspend fun remove(playlistId: Long, songs: List<SongItem>) { calls += "remove:$playlistId:${names(songs)}" }
        override suspend fun syncedRemoval(playlistId: Long?, songs: List<SongItem>): ModRemoval? =
            songs.filter { synced && (playlistId ?: 1L) == 1L && it.id == song.id }.takeIf(List<SongItem>::isNotEmpty)
                ?.let { ModRemoval("网易云音乐", null, listOf(song)) }
        override suspend fun isSynced(playlistId: Long?) = synced && (playlistId ?: 1L) == 1L
    }

    /** 用户对权限询问的回答 */
    var consent: (ModConsent) -> ModConsentAnswer = { ModConsentAnswer.Deny }
    val consents = CopyOnWriteArrayList<ModConsent>()

    @Volatile
    var onScreen = true

    /** 屏幕底部的提示条，和它们各自是怎么没的 */
    val snackbars = CopyOnWriteArrayList<ModSnackbar>()
    var snackbarEnd: suspend (ModSnackbar) -> ModSnackbarEnd = { ModSnackbarEnd.Timeout }
    var sections = listOf(ModHomeSection("continue", "继续播放", true), ModHomeSection("radar", "私人雷达", false))

    val screen = object : ModScreen {
        override val visible: Boolean get() = onScreen
        override suspend fun consent(question: ModConsent): ModConsentAnswer {
            consents += question
            return consent.invoke(question)
        }
        override fun toast(modName: String, message: String) { calls += "toast:$modName:$message" }
        override suspend fun snackbar(modName: String, snackbar: ModSnackbar): ModSnackbarEnd {
            snackbars += snackbar
            return snackbarEnd(snackbar)
        }
        override suspend fun homeSections() = sections
        override suspend fun ask(modName: String, dialog: ModDialog): JsonElement? {
            dialogs += dialog
            if (nobodyAnswers) try { awaitCancellation() } finally { calls += "closed:${dialog.title}" }
            return if (answers.isEmpty()) answer else answers.removeFirst()
        }
        override suspend fun progress(modName: String, progress: ModProgress) {
            val before = cancelled.value
            this@FakeServices.progress.value = progress
            try {
                cancelled.first { it > before }
            } finally {
                this@FakeServices.progress.compareAndSet(progress, null)
            }
        }
        override suspend fun copy(modName: String, text: String) { calls += "copy:$modName:$text" }
        override suspend fun open(modName: String, url: String): Boolean = (answer != null).also { calls += "open:$url" }
        override suspend fun share(text: String) { calls += "share:$text" }
        override fun show(page: AppPage) { calls += "show:${page.id}" }
        override fun openPage(modId: String, target: ModPageTarget) { calls += "page:$modId:${target.page}:${target.playlist ?: target.album ?: target.artist ?: target.params}" }
        override suspend fun confirmRemoval(modName: String, removal: ModRemoval): Boolean =
            (answer != null).also { calls += "confirm:${removal.platform}:${removal.playlist}:${removal.songs.joinToString(",")}" }
    }

    val platforms = FakePlatforms(calls)
    /** 播放器说效果链现在怎么样，[installed] 是它已经装上了哪些模组的 */
    var sound = AudioChainStatus(null, cpuPercent = 0.5f, reductionDb = 1f)
    var installed: () -> Set<String> = { emptySet() }
    val live = SteadySound()
    val data = FakeUserData(calls) { answer != null }

    @Volatile
    var volume = 9
    val device = object : ModDevice {
        override fun vibrate(vibration: ModVibration): Boolean {
            calls += "vibrate:" + when (vibration) {
                is ModVibration.Pattern -> vibration.millis.joinToString("-")
                is ModVibration.Touches -> vibration.touches.joinToString("+") { it.feel.id }
                is ModVibration.Curve -> "curve"
            }
            return true
        }
        override fun haptics() = ModHaptics(on = true, strength = true, curve = false, tuned = setOf(HapticFeel.Click, HapticFeel.Thud))
        override fun sound(sound: ByteArray, volume: Float) = calls.add("sound:${sound.size}@$volume")
        override fun volume() = ModVolume(volume, 15)
        override fun setVolume(level: Int) { volume = level }
    }
    @Volatile
    var radioPhase = ModRadioPhase.Off
    val radio = object : ModRadioPlayer {
        override suspend fun start(modId: String, song: SongItem?) {
            calls += "radio:$modId:${song?.name}"
            radioPhase = ModRadioPhase.Starting
        }
        override suspend fun stop(modId: String) { calls += "radioStop:$modId" }
        override suspend fun phase(modId: String) = radioPhase
    }
    val all = ModHostServices(player, library, screen, platforms, data.all, device, live, { sound.copy(heard = installed()) }, radio)

    private fun names(songs: List<SongItem>) = songs.joinToString(",") { it.name }
}

internal class MemoryVault : ModSessionVault {
    val sessions = ConcurrentHashMap<String, String>()

    @Volatile
    var full = false

    override fun read(modId: String): String? = sessions[modId]
    override fun write(modId: String, session: String?) {
        if (full) throw IOException("no space left")
        if (session == null) sessions.remove(modId) else sessions[modId] = session
    }
}

/** 与 ModSandboxService 相同的隔离单元，只是没有跨进程这一步 */
internal class InProcessConnector : SandboxConnector {
    val connections = AtomicInteger()
    val closed = AtomicInteger()
    private val opened = CopyOnWriteArrayList<Sandbox>()

    /** 每次启动交给隔离单元的回信口，用来模拟迟到的消息 */
    val outboxes = CopyOnWriteArrayList<IsolateOutbox>()

    @Volatile
    var died: (Set<String>) -> Unit = {}

    override suspend fun connect(onDied: (running: Set<String>) -> Unit): Sandbox {
        connections.incrementAndGet()
        died = onDied
        return object : Sandbox {
            private val isolates = ConcurrentHashMap<String, ModIsolate>()
            private val watchdog = TurnWatchdog(60_000L, System::currentTimeMillis) {}

            override fun start(modId: String, boot: IsolateBoot, inbox: IsolateOutbox) {
                outboxes += inbox
                val isolate = ModIsolate(boot, inbox, watchdog, { NativeScriptEngine(it) }, turnBudgetMillis = 500L)
                isolates.put(modId, isolate)?.stop()
                isolate.start()
            }

            override fun deliver(modId: String, type: String, payload: String?) {
                isolates[modId]?.deliver(type, payload)
            }

            override fun stop(modId: String) {
                isolates.remove(modId)?.stop()
            }

            override fun close() {
                closed.incrementAndGet()
                isolates.values.forEach(ModIsolate::stop)
                isolates.clear()
            }
        }.also(opened::add)
    }

    /** 引擎是本机内存，用例结束后要还回去 */
    fun closeAll() = opened.forEach(Sandbox::close)
}

internal class ModTestHarness(
    private val directory: File,
    private val bundle: BundledMods = NoBundle,
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val tunnelled: Boolean = false,
    private val ports: ModPorts = ModPorts.Local
) : AutoCloseable {
    val services = FakeServices()
    val vault = MemoryVault()
    val connector = InProcessConnector()
    val clock = AtomicLong(1_000_000L)

    @Volatile
    var language = "zh"

    @Volatile
    var today: LocalDate = LocalDate.of(2026, 3, 20)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val manager = create().also { mods -> services.installed = { mods.sound.plan.value.chain?.owners.orEmpty() } }

    /** [load] 为 false 时像刚打开的应用，安装列表还没读 */
    fun create(load: Boolean = true) = ModManager(
        ModEnvironment(
            directory = directory,
            scope = scope,
            httpClient = httpClient,
            services = services.all,
            vault = vault,
            appVersion = "test",
            language = { language },
            readRuntimeScript = HostEngine::runtimeScript,
            bundle = bundle,
            connector = connector,
            now = clock::get,
            clock = { Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC) },
            tunnelled = { tunnelled },
            ports = ports
        )
    ).apply { if (load) load() }

    /** 和应用里一样让端口跟着模组走，不调用它就不会真的监听 */
    fun keepServers(manager: ModManager = this.manager) = scope.launch { manager.keepServers() }

    suspend fun install(script: String, grants: Set<ModPermission>? = null): InstalledMod = install(ModPackage.ofScript(script), grants)

    suspend fun install(code: ModPackage, grants: Set<ModPermission>? = null): InstalledMod {
        val preview = manager.inspect(code)
        return manager.install(preview, grants ?: preview.manifest.requestedPermissions)
    }

    fun log(modId: String): String = manager.logs.of(modId).joinToString("\n") { it.message }

    suspend fun waitFor(what: String, condition: () -> Boolean) {
        try {
            withTimeout(10_000) { while (!condition()) delay(5) }
        } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("timed out waiting for $what", error)
        }
    }

    /** 正在进行的写入停不下来，要等它写完，不然会盖掉用例接下来自己写的内容 */
    override fun close() {
        scope.cancel()
        connector.closeAll()
        runBlocking { withTimeoutOrNull(CLOSE_MILLIS) { scope.coroutineContext.job.join() } }
    }

    companion object {
        val NoBundle = BundledMods("none", emptyList()) { error("nothing is bundled") }

        /** 随应用附带的真实文件 */
        fun assets(stamp: String = "1") = BundledMods(stamp) { HostEngine.runtimeScript("bundled/$it.js") }

        private const val CLOSE_MILLIS = 5_000L
        const val ID = "com.example.test"

        /** 去掉写在播放地址里的模组标识 */
        fun plain(url: String?): String? = url?.substringBefore('#')

        fun neri(body: String, vararg tags: String): String = buildString {
            appendLine("/**")
            appendLine(" * @neri 1")
            appendLine(" * @id $ID")
            appendLine(" * @name Test")
            tags.forEach { appendLine(" * @$it") }
            appendLine(" */")
            append(body)
        }
    }
}

/** 登录了一个内置平台，另一个没登录 */
internal class FakePlatforms(private val calls: MutableList<String>) : ModPlatforms {
    val songs = linkedMapOf("5" to mutableListOf(song(1, "晴天", "周杰伦"), song(2, "稻香", "周杰伦")), "6" to mutableListOf())

    /** 平台一次只肯加这么多首，移出也一样 */
    var accepts = Int.MAX_VALUE

    /** 平台这时出的差错，只碰得到叫这个名字的歌。歌名为空时每首都这样 */
    var broken: Pair<String, Exception>? = null

    private fun check(songs: List<SongItem>) = broken?.let { (name, error) -> if (songs.any { name in it.name }) throw error }

    fun song(id: Long, name: String, artist: String) =
        SongItem(id, name, artist, "Netease", 0, 200_000, null, channelId = "netease", audioId = "$id")

    override suspend fun all() = listOf(ModPlatform("netease", "网易云音乐", true), ModPlatform("bilibili", "哔哩哔哩", false))

    override suspend fun playlists(platform: String): List<ModPlatformPlaylist> {
        if (platform != "netease") throw ModSignedOutException(platform)
        return songs.map { (id, songs) -> ModPlatformPlaylist(id, "歌单 $id", songs.size, liked = id == "5") }
    }

    /** 读歌单时先等这个，测试用它停在读到一半的时候 */
    var beforeReading: suspend () -> Unit = {}

    override suspend fun songs(platform: String, playlistId: String): List<SongItem> {
        beforeReading()
        return songs[playlistId] ?: throw IOException("no such playlist")
    }
    override suspend fun find(platform: String, playlistId: String, songs: List<SongItem>): List<SongItem> {
        val wanted = songs.map { it.audioId ?: "${it.id}" }
        return songs(platform, playlistId).filter { it.audioId in wanted }
    }
    override suspend fun search(platform: String, query: String) = songs.values.flatten().filter { query in it.name }
    override suspend fun match(platform: String, song: SongItem): ModSongMatch? {
        check(listOf(song))
        return songs.values.flatten().firstOrNull { it.name == song.name }?.let { ModSongMatch(it, 90, sure = true) }
    }

    override fun closest(song: ModSongFacts, candidates: List<ModSongFacts>) =
        candidates.indexOfFirst { it.title == song.title }.takeIf { it >= 0 }?.let { ModClosest(it, 88, sure = candidates[it].artist == song.artist) }

    override suspend fun create(platform: String, title: String) = "7".also { calls += "create:$platform:$title"; songs[it] = mutableListOf() }
    override suspend fun add(platform: String, playlistId: String, songs: List<SongItem>): Int {
        check(songs)
        calls += "add:$platform:$playlistId:${songs.joinToString(",") { it.name }}"
        return songs.take(accepts).also { this.songs[playlistId]?.addAll(it) }.size
    }
    override suspend fun remove(platform: String, playlistId: String, songs: List<SongItem>) =
        songs.take(accepts).also { gone ->
            calls += "remove:$platform:$playlistId:${songs.joinToString(",") { it.name }}"
            this.songs[playlistId]?.removeAll { song -> gone.any { it.audioId == song.audioId } }
        }.size
    override suspend fun setLiked(platform: String, song: SongItem, liked: Boolean) { calls += "liked:$platform:${song.name}:$liked" }
}
