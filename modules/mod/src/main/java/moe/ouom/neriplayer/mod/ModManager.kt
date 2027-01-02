package moe.ouom.neriplayer.mod

import java.io.File
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.account.ModAccountCard
import moe.ouom.neriplayer.mod.account.ModAccounts
import moe.ouom.neriplayer.mod.audio.ModHome
import moe.ouom.neriplayer.mod.audio.ModSongBook
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.broker.AccountOperations
import moe.ouom.neriplayer.mod.broker.DeviceOperations
import moe.ouom.neriplayer.mod.broker.LocalConnections
import moe.ouom.neriplayer.mod.broker.ModAttention
import moe.ouom.neriplayer.mod.broker.ModBroker
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModHttp
import moe.ouom.neriplayer.mod.broker.ModPlatforms
import moe.ouom.neriplayer.mod.broker.ModPlayerState
import moe.ouom.neriplayer.mod.broker.ModPrivateData
import moe.ouom.neriplayer.mod.broker.ModTrigger
import moe.ouom.neriplayer.mod.broker.PlatformOperations
import moe.ouom.neriplayer.mod.broker.ProgressOperations
import moe.ouom.neriplayer.mod.broker.ScreenOperations
import moe.ouom.neriplayer.mod.broker.SnackbarOperations
import moe.ouom.neriplayer.mod.broker.SongOperations
import moe.ouom.neriplayer.mod.broker.data.UserDataOperations
import moe.ouom.neriplayer.mod.broker.describe
import moe.ouom.neriplayer.mod.broker.withinStorage
import moe.ouom.neriplayer.mod.consent.ConsentOperations
import moe.ouom.neriplayer.mod.consent.ModCaller
import moe.ouom.neriplayer.mod.consent.ModQuestions
import moe.ouom.neriplayer.mod.consent.ModSwitches
import moe.ouom.neriplayer.mod.consent.ModWish
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.dialog.ModDialogReader
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import moe.ouom.neriplayer.mod.live.ModLiveFeed
import moe.ouom.neriplayer.mod.manifest.GestureSpot
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.manifest.ModSubject
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.ModHomeDesk
import moe.ouom.neriplayer.mod.page.ModPages
import moe.ouom.neriplayer.mod.page.PageFrames
import moe.ouom.neriplayer.mod.page.PageHost
import moe.ouom.neriplayer.mod.runtime.ModCallException
import moe.ouom.neriplayer.mod.runtime.ModFaultPolicy
import moe.ouom.neriplayer.mod.runtime.ModHooks
import moe.ouom.neriplayer.mod.runtime.ModLogs
import moe.ouom.neriplayer.mod.runtime.ModRuntime
import moe.ouom.neriplayer.mod.runtime.ModRuntimeEvents
import moe.ouom.neriplayer.mod.runtime.ModStoppedException
import moe.ouom.neriplayer.mod.runtime.ModTasks
import moe.ouom.neriplayer.mod.runtime.boot
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.pack.AssetOperations
import moe.ouom.neriplayer.mod.pack.ModCode
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.pack.SoundOperations as PackSoundOperations
import moe.ouom.neriplayer.mod.pack.ModWords
import moe.ouom.neriplayer.mod.pack.PackPaths
import moe.ouom.neriplayer.mod.pack.StoredCode
import moe.ouom.neriplayer.mod.sandbox.IsolateScript
import moe.ouom.neriplayer.mod.server.ModServers
import moe.ouom.neriplayer.mod.sound.ModSound
import moe.ouom.neriplayer.mod.sound.SoundOperations
import moe.ouom.neriplayer.mod.source.ModSync
import moe.ouom.neriplayer.mod.store.EffectLedger
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode
import moe.ouom.neriplayer.mod.store.ModAnswerer
import moe.ouom.neriplayer.mod.store.ModFile
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.mod.store.ModQualityPicks
import moe.ouom.neriplayer.mod.store.ModRegistry
import moe.ouom.neriplayer.mod.store.ModStore
import moe.ouom.neriplayer.mod.store.ModUpdateNotice
import moe.ouom.neriplayer.mod.store.withoutGaps
import moe.ouom.neriplayer.mod.trace.ModTraces
import moe.ouom.neriplayer.mod.trace.TraceFile
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.OwnedEffect

/** 模组系统对应用其余部分的唯一门面 */
class ModManager internal constructor(private val environment: ModEnvironment) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    internal val scope get() = environment.scope
    private val store = ModStore(environment.directory)
    private val registry: ModRegistry = ModRegistry(store, scope) { hooks.update(it) }
    private val faults = ModFaultPolicy(environment.now)
    private val data = PrivateData()
    private val attention = ModAttention(environment.now)

    private val dialogs = ModDialogReader { ModGlyph.parse(environment.readRuntimeScript("glyphs.json")) }

    /** 页面上每个图标都可能是名字，不能每次都读一遍 */
    private val glyphs = lazy { ModGlyph.parse(environment.readRuntimeScript("glyphs.json")).associate { it.key to ModIcon(listOf(ModIconLayer(it.outline))) } }
    private val tasks = ModTasks(File(environment.directory, "tasks.json"), environment.now)
    private val live = ModLiveFeed(environment.services.live, { id, message -> logs.append(id, 'e', message) }) { id, frame -> deliverLive(id, frame, Long.MAX_VALUE) }

    /** 交给模组的歌都从这里出去，模组交回来时才认得出是哪一首 */
    internal val book = ModSongBook(environment.services.library::rebuild)

    internal val platforms: ModPlatforms get() = environment.services.platforms

    val logs = ModLogs(environment.now)
    val mods: StateFlow<List<InstalledMod>> get() = registry.mods

    /** 每个模组做过什么，给用户看 */
    val traces = ModTraces(TraceFile(store) { registry.find(it) != null }, scope, registry::find, ::playlistTitle, environment.now)
    val accounts: ModAccounts = ModAccounts(registry, environment.vault, logs, traces, environment.now) { modId, method, input, timeout ->
        call(modId, method, input, ModPermission.Account, timeout, ModCaller(tapped = false))
    }
    private val questions = ModQuestions(registry, environment.services.screen, logs, Switches())
    private val agreed = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 用户在询问里打开了选项的模组，正显示着它的设置的页面要重新读一次 */
    val agreedOptions: SharedFlow<String> = agreed.asSharedFlow()

    /** 模组开放的端口。请求在这里再核对一次授权，端口还没来得及关上时也进不去 */
    val servers: ModServers = ModServers(
        environment.vault, environment.ports, logs::append, read = { modId, path -> registry.find(modId)?.let { code(it).read(path) } }
    ) { modId, request ->
        call(modId, SERVER_REQUEST, request, ModPermission.Server)
    }

    /** 任何一个模组的状态变化都会递增 */
    val revision: Int get() = registry.revision

    /** 模组自己的页面 */
    val pages: ModPages = ModPages(PagesHost(), attention)

    /** 首页归谁管 */
    val homeDesk = ModHomeDesk(registry, environment.services.screen, { id, message -> logs.append(id, 'w', message) }, environment.now)

    private val runtime = ModRuntime(
        scope = scope,
        connector = environment.connector,
        broker = ModBroker(
            registry::find, ModHttp(environment.httpClient, LocalConnections(environment.tunnelled)), data,
            listOf(
                AccountOperations(accounts).all,
                SongOperations(environment.services, book, attention).all,
                PlatformOperations(environment.services, book, attention, environment.now) { id, message -> logs.append(id, 'i', message) }.all,
                ScreenOperations(environment.services.screen, attention, dialogs).all,
                SnackbarOperations(environment.services.screen, attention, dialogs, environment.now).all,
                ProgressOperations(environment.services.screen, attention, dialogs, environment.now).all,
                servers.operations,
                SoundOperations { sound }.all,
                live.all,
                UserDataOperations(environment.services, book, attention, environment.clock, environment.now) { id, message ->
                    logs.append(id, 'i', message)
                }.all,
                DeviceOperations(environment.services.device, environment.now) { id, message -> logs.append(id, 'i', message) }.all,
                ConsentOperations(questions).all,
                AssetOperations { mod, path -> code(mod).read(path) }.all,
                PackSoundOperations(environment.services.device, environment.now) { mod, path -> code(mod).read(path) }.all,
                pages.operations,
                homeDesk.operations
            ),
            traces::moved,
            ask = { mod, permission -> questions.agree(mod.id, ModWish.Permission(permission)) }
        ),
        events = RuntimeEvents(),
        traces = traces,
        loadBoot = ::loadBoot,
        idleMillis = ::idleMillis,
        readsHistory = { registry.find(it)?.manifest?.requestedPermissions?.contains(ModPermission.HistoryRead) == true },
        now = environment.now
    )

    val hooks: ModHooks = ModHooks(scope, runtime, logs)

    /** 模组放在首页的分区。打开应用就会问，这时候不让它弹窗口 */
    val home: ModHome = ModHome(store, registry.mods, environment.now) { modId ->
        call(modId, "source.home", JsonObject(emptyMap()), ModPermission.Source)
    }

    private val effects = EffectLedger(File(environment.directory, "effects.json"), trying = ModCrashWatch::trying)
    private val settingWrites = Mutex()
    private val loaded = CompletableDeferred<Unit>()

    /** 标签栏用的模组列表，还没读出来时是 null。更新模组时它的标签不会消失一下，见 [withoutGaps] */
    val steadyMods: StateFlow<List<InstalledMod>?> = flow {
        awaitLoaded()
        emitAll(registry.mods.withoutGaps())
    }.stateIn(scope, SharingStarted.Eagerly, null)
    private val today = MutableStateFlow("")

    @Volatile
    private var syncedStamp: String? = null

    /** 应用这次启动的时刻 */
    val startedAt: Long get() = environment.startedAt

    /** 这次打开应用时要先运行一遍的模组。跑完以前还不知道它们现在听什么 */
    @Volatile
    internal var starting: Map<String, Job> = emptyMap()
        private set

    /** 同步没做完时，开始以前是什么样 */
    private var unsynced: List<InstalledMod>? = null

    /** 背景、动效和文字的合成结果，模组开关或授权变化后立即更新 */
    val appearance: StateFlow<ModAppearance> = combine(registry.mods, effects.stopped, today, ModAppearance::of)
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, ModAppearance.None)

    /** 各个模组的效果链合成的一条。播放器只跟着它走，不需要启动任何模组 */
    val sound = ModSound(registry.mods, scope, environment.services.sound)

    /** 内置平台的标识对应的名字，跟随界面语言 */
    suspend fun platformNames(): Map<String, String> = platforms.all().associate { it.id to it.name }

    private suspend fun playlistTitle(id: String): String? =
        environment.services.library.playlists().firstOrNull { it.id.toString() == id }?.title

    /** 只读一份索引，不启动任何模组。读盘，需在后台线程调用 */
    fun load() {
        effects.load().forEach { key ->
            logs.append(key.substringBefore('/'), 'e', "effect ${key.split('/')[1]} stopped: the app closed while it was on trial")
        }
        registry.load()
        registry.mods.value.filter(InstalledMod::haltNews).forEach { mod ->
            logs.append(mod.id, 'e', "turned off by the app: ${mod.haltMessage}")
            traces.note(mod.id, ModTraces.HALTED)
        }
        refreshToday()
        val changed = syncOrKeep { syncedStamp = store.bundleStamp }
        // 更新写好了、新脚本还没说自己有什么，应用就关了。不再启动一次的话，它的标签和页面就一直不在
        val undeclared = registry.mods.value.filter(InstalledMod::awaitsStart).map(InstalledMod::id)
        starting = (changed + undeclared).distinct().associateWith { id -> scope.launch(start = CoroutineStart.LAZY) { activate(id) } }
        loaded.complete(Unit)
        starting.values.forEach(Job::start)
    }

    /** 名称、说明和设置项的文字跟着界面语言走。语言没变时只比较一次字符串 */
    suspend fun refreshLanguage() {
        awaitLoaded()
        withContext(Dispatchers.IO) { syncOrKeep() }.forEach {
            // 语言只在启动时交给脚本，已经在运行的要重来一次，菜单标题才会跟着换
            runtime.stop(it, "language changed")
            activate(it)
        }
    }

    /** 界面回到前台和过零点时调用，按日期生效的外观随之切换 */
    fun refreshToday() {
        today.value = LocalDate.now(environment.clock()).toString()
    }

    /** 写不进去多半是空间满了。自带模组下次再同步，已经装好的照样能用 */
    private fun syncOrKeep(prepare: () -> Unit = {}): List<String> = try {
        prepare()
        syncScripts()
    } catch (error: IOException) {
        NPLogger.e("ModManager", "the bundled mods could not be synced", error)
        emptyList()
    }

    /** 应用更新或界面语言变化后，重新读取自带模组和清单里的文字。返回需要重新运行的模组 */
    @Synchronized
    private fun syncScripts(): List<String> {
        val language = environment.language()
        val stamp = "${environment.bundle.stamp}/$language"
        if (syncedStamp == stamp) return emptyList()
        store.requireIndex()
        // 上次没做完的话，那时已经换掉的也还没有重新运行
        val before = unsynced ?: registry.mods.value.also { unsynced = it }
        // 菜单标题这类内容由脚本自己按语言给出，清单没变也要重新运行
        val relocalized = syncedStamp?.substringAfterLast('/') != language
        for (mod in registry.mods.value) {
            if (mod.bundled && !mod.edited) {
                if (mod.id !in environment.bundle.ids) registry.remove(mod.id)
                continue
            }
            val manifest = readManifest(mod.id, language, mod.manifest.name) { code(mod) } ?: continue
            registry.change(mod.id) { it.copy(manifest = manifest) }
        }
        environment.bundle.ids.forEach { syncBundled(it, language) }
        // 先确定列表写好了。只有标记写了进去的话，以后就不会再同步，旧的列表和新的脚本对不上
        registry.save()
        store.bundleStamp = stamp
        syncedStamp = stamp
        unsynced = null
        val known = before.associateBy(InstalledMod::id)
        return registry.mods.value.filter { mod ->
            val old = known[mod.id]
            mod.running && (relocalized || old?.running != true || mod.manifest != old.manifest || mod.sha256 != old.sha256)
        }.map(InstalledMod::id)
    }

    private fun syncBundled(id: String, language: String) {
        val previous = registry.find(id)
        if (previous?.edited == true) return
        val code = ModPackage.ofScript(environment.bundle.read(id))
        val manifest = readManifest(id, language) { code } ?: return
        val turnOn = id == BundledMods.FESTIVAL && previous?.defaulted != true
        registry.put(
            (previous ?: InstalledMod(manifest, "", bundled = true)).copy(
                manifest = manifest,
                sha256 = code.sha256,
                enabled = turnOn || (previous?.enabled ?: (id == BundledMods.LX_HOST)),
                defaulted = turnOn || previous?.defaulted == true,
                // 自带模组新增的权限不需要再问，用户自己关掉的保持关着
                grants = previous?.grants.orEmpty() + (manifest.permissions - previous?.manifest?.permissions.orEmpty().toSet())
            )
        )
    }

    private fun readManifest(id: String, language: String, knownName: String = "", read: () -> ModCode) = try {
        manifestOf(read(), language, knownName)
    } catch (error: IOException) {
        logs.append(id, 'e', "script could not be read: ${error.message}")
        null
    } catch (error: ManifestException) {
        logs.append(id, 'e', "script header is invalid: ${error.message}")
        null
    }

    /** 一直运行，每隔几小时做一次的事到了时候就去做。没有模组登记时不占任何东西 */
    suspend fun keepTasks() {
        awaitLoaded()
        withContext(Dispatchers.IO) { tasks.load() }
        withContext(Dispatchers.IO) {
            tasks.follow(registry.mods) { modId, taskId ->
                logs.append(modId, 'i', "task $taskId started")
                runCatchingMod(modId) { runTask(modId, taskId) }
            }
        }
    }

    /** 一直运行，模组开放的端口随着开关和授权打开、关上。没有模组声明端口时不占任何东西 */
    suspend fun keepServers() {
        awaitLoaded()
        withContext(Dispatchers.IO) { servers.follow(registry.mods) }
    }

    /** 一直运行，把正在播放的声音交给在听的模组。没有模组在听时不占任何东西 */
    suspend fun keepListening() {
        awaitLoaded()
        live.follow(registry.mods)
    }

    /** 等脚本处理完才返回，权限每一帧都核对。编辑器里试运行也用它，太慢时直接告诉写代码的人 */
    internal suspend fun deliverLive(
        modId: String, frame: JsonObject, timeoutMillis: Long = LIVE_TRIAL_TIMEOUT_MILLIS, trigger: ModTrigger? = null
    ) {
        call(modId, "audio.frame", frame, ModPermission.AudioRead, timeoutMillis, trigger?.caller(), trigger == ModTrigger.Trial)
    }

    /** 立即做一次，编辑器里试运行也用它。[trigger] 为空表示到了时间自己做的 */
    internal suspend fun runTask(modId: String, taskId: String, trigger: ModTrigger? = null): JsonElement {
        // 排到它的时候模组可能刚被停用
        if (registry.find(modId)?.running != true) throw ModStoppedException()
        return runtime.invoke(modId, "task.$taskId", JsonNull, ACTION_TIMEOUT_MILLIS, ownRequests = trigger == ModTrigger.Trial)
    }

    /** 整个 [action] 都算在 [trigger] 头上，包括任务和钩子这些平时没人看着的 */
    internal suspend fun <T> during(modId: String, trigger: ModTrigger, action: suspend () -> T): T =
        attention.during(modId, trigger, action)

    /** 冷启动时点播放可能早于索引读完，等一下比误报“模组不存在”好 */
    suspend fun awaitLoaded() = loaded.await()

    /** 索引读完没有。首页据此决定要不要等一等，免得先画出来又换掉 */
    val isLoaded: Boolean get() = loaded.isCompleted

    /** 着色器编译失败或拖慢界面时停掉这一个效果，模组的其他功能不受影响 */
    fun stopEffect(effect: OwnedEffect, reason: String) {
        logs.append(effect.modId, 'e', "effect ${effect.id} stopped: $reason")
        scope.launch(Dispatchers.IO) { effects.stop(effect.key) }
    }

    /** 图标画不出来时用回应用自己的，原因写进这个模组的日志 */
    fun reportIcon(modId: String, slot: String, reason: String) = reportLook(modId, "icon $slot is not usable: $reason")

    /** 这一个模组在某一天的外观，不和别的模组混在一起。出过错被停掉的效果不在里面 */
    fun lookOf(mod: InstalledMod, day: String): ModAppearance = ModAppearance.of(listOf(mod), effects.stopped.value, day)

    /** 外观里画不出来的部分，写进这个模组的日志 */
    fun reportLook(modId: String, problem: String) = logs.append(modId, 'e', problem)

    /**
     * 绘制前必须先等它返回：记录写进磁盘以后，着色器就算把应用弄崩也有据可查。
     * 返回 false 时没有记上，不要画。返回 true 以后，不画了要用 [finishEffectTrial] 说一声，正好一次
     */
    suspend fun beginEffectTrial(effect: OwnedEffect): Boolean = withContext(Dispatchers.IO) { effects.begin(effect.key) }

    /** [passed] 为 true 表示平稳地画过一阵了，会来报很多次；为 false 表示这一处不再画了 */
    fun finishEffectTrial(effect: OwnedEffect, passed: Boolean) {
        scope.launch(Dispatchers.IO) { if (passed) effects.pass(effect.key) else effects.end(effect.key) }
    }

    /** 应用替用户停用了、还没有说过的模组 */
    val haltNews: StateFlow<List<InstalledMod>> = registry.mods.map { mods -> mods.filter(InstalledMod::haltNews) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** 用户在弹窗里看过 [shown] 了。弹窗开着时又停用的不在里面，还要再说 */
    fun haltsSeen(shown: List<InstalledMod>) = shown.forEach { mod ->
        registry.change(mod.id) { if (it.halt == mod.halt && it.haltMessage == mod.haltMessage) it.copy(haltNews = false) else it }
    }

    /** 出问题时一次关掉全部模组 */
    suspend fun disableAll() {
        registry.mods.value.filter(InstalledMod::enabled).forEach { setEnabled(it.id, false) }
        withContext(Dispatchers.IO) { registry.disableForeign() }
    }

    fun find(modId: String): InstalledMod? = registry.find(modId)

    fun inspect(script: String): ModInstallPreview = inspect(ModPackage.ofScript(script))

    fun inspect(code: ModPackage): ModInstallPreview {
        val preview = preview(code)
        // 自带模组有应用给的权限，不能让外来的文件顶替它
        if (preview.manifest.id.startsWith(BundledMods.RESERVED_PREFIX)) {
            throw ManifestException(ManifestProblem.InvalidId, preview.manifest.id)
        }
        return preview
    }

    /** 在应用里改源码。标识不能变，变了就成了另一个模组，原来的数据和权限都对不上 */
    fun inspectEdit(modId: String, code: ModPackage): ModInstallPreview {
        val preview = preview(code, registry.find(modId)?.manifest?.name.orEmpty())
        if (preview.manifest.id != modId) throw ManifestException(ManifestProblem.InvalidId, preview.manifest.id)
        return preview
    }

    /** 只改入口脚本，包里别的文件不动。读盘，需在后台线程调用 */
    fun inspectEdit(modId: String, script: String): ModInstallPreview {
        val whole = registry.find(modId)?.takeIf(InstalledMod::isPackage)?.let(::whole)
        return inspectEdit(modId, whole?.with(PackPaths.ENTRY, script) ?: ModPackage.ofScript(script))
    }

    private fun preview(code: ModPackage, knownName: String = ""): ModInstallPreview {
        val manifest = manifestOf(code, environment.language(), knownName)
        return ModInstallPreview(manifest, code, registry.find(manifest.id))
    }

    private fun manifestOf(code: ModCode, language: String, knownName: String): ModManifest =
        ModManifestParser.parse(code.script, language, knownName, ModWords.read(code, language))

    /** 不执行代码，只看语法。返回引擎给出的说明，里面带着 `文件:行号`，例如 `lib/api.js:12` */
    suspend fun checkSyntax(script: String): String? = checkSyntax(ModPackage.ofScript(script))

    suspend fun checkSyntax(code: ModCode): String? = try {
        // 启动检查时还要同步序列化依赖并写入共享内存
        withContext(Dispatchers.IO) {
            val boot = IsolateBoot("", listOf(IsolateScript(PackPaths.ENTRY, code.script)), code.importable())
            ensureActive()
            runtime.check(boot)
        }
    } catch (error: IOException) {
        NPLogger.w("ModManager", "syntax could not be checked", error)
        null
    }

    /** 入口脚本 */
    suspend fun source(modId: String): String = withContext(Dispatchers.IO) { code(installed(modId)).script }

    /** 全部内容，编辑和导出时用 */
    suspend fun code(modId: String): ModPackage = withContext(Dispatchers.IO) { whole(installed(modId)) }

    /** 包里的一个文件，应用自己显示模组的图片时用。没有时为空 */
    suspend fun file(modId: String, path: String): ByteArray? = withContext(Dispatchers.IO) { code(installed(modId)).read(path) }

    private fun installed(modId: String): InstalledMod = registry.find(modId) ?: throw ModStoppedException("mod is not installed")

    /** 上一次更新之前的源码，没有更新过时为空 */
    suspend fun previousSource(modId: String): String? = previousCode(modId)?.script

    suspend fun previousCode(modId: String): ModPackage? = withContext(Dispatchers.IO) {
        store.earlierCode(modId, registry.find(modId)?.sha256)?.whole()
    }

    /** 放弃对自带模组源码的修改，设置和数据保留 */
    suspend fun restore(modId: String) {
        val mod = registry.find(modId)?.takeIf { it.bundled && it.edited } ?: return
        runtime.stop(modId, "restoring")
        withContext(Dispatchers.IO) {
            store.deleteCode(modId)
            effects.forget(modId)
            registry.put(mod.withoutHalt().copy(edited = false, contributions = ModContributions(), declaredBy = ""))
            syncBundled(modId, environment.language())
        }
        if (mod.enabled) activate(modId)
    }

    /** 磁盘上的内容与安装时核对过的不一致就拒绝运行 */
    private fun code(mod: InstalledMod): ModCode =
        (if (isOriginal(mod)) ModPackage.ofScript(environment.bundle.read(mod.id)).takeIf { it.sha256 == mod.sha256 } else store.findCode(mod.id, mod.sha256))
            ?: throw IOException("the code does not match its installed digest")

    private fun whole(mod: InstalledMod): ModPackage = code(mod).let { it as? ModPackage ?: (it as StoredCode).whole() }

    /** 没改过的自带模组不在磁盘上，用的是安装包里的那一份 */
    private fun isOriginal(mod: InstalledMod): Boolean = mod.bundled && !mod.edited

    /**
     * 写入脚本并试运行一次，拿到它声明的接入点。[grants] 是用户在确认页勾选的权限
     *
     * 试运行失败时模组仍会留下但保持关闭，用户可以到日志里看原因。[assisted] 是第一次由 AI 工具交上来的。
     * [ticked] 是更新时用户自己新勾上的权限，写进去以后脚本第一次运行就用得到。
     * [check] 在写入前的最后一刻看一眼现在装着的那一个，不合适就抛出，什么都不会改
     */
    suspend fun install(
        preview: ModInstallPreview, grants: Set<ModPermission>, assisted: Boolean = false, ticked: Set<ModPermission> = emptySet(), check: (InstalledMod?) -> Unit = {}
    ): InstalledMod {
        val known = registry.find(preview.manifest.id) != null
        val mod = runtime.replace(preview.manifest.id, { check(registry.find(preview.manifest.id)) }) {
            withContext(Dispatchers.IO) { commit(preview, grants, ticked, assisted) }
        }
        faults.reset(mod.id)
        traces.note(mod.id, if (known) ModTraces.UPDATED else ModTraces.INSTALLED, subject = mod.manifest.version, items = mod.grants.size)
        // 导入洛雪脚本就是想用它，总开关关着的话一起打开
        if (mod.manifest.kind == ModKind.Lx && registry.find(BundledMods.LX_HOST)?.enabled == false) {
            setEnabled(BundledMods.LX_HOST, true)
        }
        if (mod.enabled) tryOut(mod.id)
        return registry.find(mod.id) ?: mod
    }

    /** 脚本和索引都写进磁盘才算数，写不进去时恢复成原来的样子 */
    private fun commit(preview: ModInstallPreview, grants: Set<ModPermission>, ticked: Set<ModPermission>, assisted: Boolean): InstalledMod {
        val replaced = registry.find(preview.manifest.id).let { old ->
            store.writeCode(preview.manifest.id, preview.code, old?.takeUnless(::isOriginal)?.let { store.findCode(it.id, it.sha256) })
        }
        lateinit var mod: InstalledMod
        val previous = registry.replace(preview.manifest.id) { old -> successor(preview, old, grants, ticked, assisted).also { mod = it } }
        try {
            registry.save()
        } catch (error: IOException) {
            registry.takeBack(mod, previous)
            replaced.restore()
            throw error
        }
        replaced.keep()
        // 新的一份真的装上了，停掉过的动效才再给一次机会
        effects.forget(mod.id)
        return mod
    }

    /** 接替 [previous] 的那一份：设置、账号和开关沿用原来的 */
    private fun successor(
        preview: ModInstallPreview, previous: InstalledMod?, grants: Set<ModPermission>, ticked: Set<ModPermission>, assisted: Boolean
    ): InstalledMod {
        // 以登记这一刻为准，预览之后用户收回的权限不能又给回去；这次新要的、自己勾上的除外
        val allowed = grants.filterTo(HashSet()) {
            it in ticked || previous?.isGranted(it) != false || preview.needsConsent && preview.installed?.isGranted(it) != true
        }
        val granted = allowed.intersect(preview.manifest.requestedPermissions).mapTo(HashSet(), ModPermission::id)
        return InstalledMod(
            manifest = preview.manifest,
            sha256 = preview.sha256,
            files = if (preview.code.isPackage) preview.code.sizes.keys.toList() else emptyList(),
            sizeBytes = preview.code.sizes.values.sum(),
            // 更新一个关着的模组不应该顺手把它打开
            enabled = previous?.enabled ?: true,
            grants = granted,
            asked = previous?.asked.orEmpty() - granted,
            muted = previous?.muted.orEmpty() - granted,
            serverHosts = previous?.serverHosts.orEmpty(),
            accountName = previous?.accountName,
            accountAt = previous?.accountAt ?: 0L,
            signedInAt = previous?.signedInAt ?: 0L,
            accountExpired = previous?.accountExpired == true,
            accountCard = previous?.accountCard ?: ModAccountCard(),
            synced = previous?.synced.orEmpty(),
            lxMode = previous?.lxMode ?: LxMode.Fallback,
            quality = previous?.quality ?: ModQualityPicks(),
            installedAt = environment.now(),
            bundled = previous?.bundled == true,
            edited = previous?.bundled == true,
            activatedAt = previous?.activatedAt ?: environment.now(),
            assisted = assisted || previous?.assisted == true,
            homeTurn = previous?.homeTurn ?: 0L
        )
    }

    suspend fun setEnabled(modId: String, enabled: Boolean) {
        faults.reset(modId)
        if (enabled) withContext(Dispatchers.IO) { effects.forget(modId) }
        val activatedAt = environment.now()
        registry.change(modId) {
            it.withoutHalt().copy(enabled = enabled, activatedAt = if (enabled) activatedAt else it.activatedAt)
        }
        traces.note(modId, if (enabled) ModTraces.ENABLED else ModTraces.DISABLED)
        if (enabled) tryOut(modId) else managedBy(modId).forEach {
            runtime.stop(it, "disabled")
            traces.save(it)
        }
    }

    suspend fun setGranted(modId: String, permission: ModPermission, granted: Boolean) {
        registry.change(modId) {
            if (granted) homeDesk.seat(it.copy(grants = it.grants + permission.id).forgetting(permission.id))
            else it.copy(grants = it.grants - permission.id, homeTurn = if (permission == ModPermission.Home) 0L else it.homeTurn)
        }
        traces.note(modId, if (granted) ModTraces.GRANTED else ModTraces.REVOKED, permission)
        if (!granted) managedBy(modId).forEach(runtime::cancelRequests)
    }

    /** 撤销“不再提示”，模组下次用到时重新从头问起 */
    fun askAgain(modId: String, wish: ModWish) {
        forgetQuestions(modId, wish.key)
        questions.forget(modId, wish)
    }

    /** 没有问过就不动它，不为此多写一次索引 */
    private fun forgetQuestions(modId: String, key: String) {
        if (registry.find(modId)?.let { it.forgetting(key) !== it } == true) registry.change(modId) { it.forgetting(key) }
    }

    /** 洛雪音源自己不运行脚本，对它的操作要落到导入的每一个脚本上 */
    private fun managedBy(modId: String): List<String> = if (modId != BundledMods.LX_HOST) listOf(modId)
    else registry.mods.value.filter { it.manifest.kind == ModKind.Lx }.map(InstalledMod::id)

    /** 是否允许连进来的 AI 工具读写它 */
    fun setAssisted(modId: String, assisted: Boolean) = registry.change(modId) { it.copy(assisted = assisted) }

    fun setLxMode(modId: String, mode: LxMode) = registry.change(modId) { it.copy(lxMode = mode) }

    /** [level] 是档位的编号，null 表示跟着应用的音质设置走 */
    fun setQuality(modId: String, use: ModQualityUse, level: String?) =
        registry.change(modId) { it.copy(quality = it.quality.with(use, level)) }

    /** 收藏和播放记录要不要告诉这个平台 */
    fun setSynced(modId: String, sync: ModSync, on: Boolean) =
        registry.change(modId) { it.copy(synced = if (on) it.synced + sync.id else it.synced - sync.id) }

    internal suspend fun readLikes(modId: String): JsonObject = withContext(Dispatchers.IO) { store.readObject(modId, ModFile.Likes) }

    /** 模组已经卸载时不写，不然它的目录又会冒出来 */
    internal suspend fun writeLikes(modId: String, value: JsonObject) = withContext(Dispatchers.IO) {
        if (registry.find(modId) != null) store.writeObject(modId, ModFile.Likes, value)
    }

    suspend fun uninstall(modId: String) {
        if (registry.find(modId)?.bundled != false) return
        runtime.stop(modId, "uninstalled")
        // 端口的密钥和登录信息一样，删不掉就不卸载
        withContext(Dispatchers.IO) { servers.forget(modId) }
        accounts.forget(modId)
        logs.clear(modId)
        traces.forget(modId)
        withContext(Dispatchers.IO) {
            store.delete(modId)
            effects.forget(modId)
        }
    }

    suspend fun settings(modId: String): Map<String, JsonPrimitive> = withContext(Dispatchers.IO) {
        settingValues(modId)
    }

    suspend fun setSetting(modId: String, key: String, value: JsonPrimitive) = setSetting(modId, key, value) {}

    /** [check] 在写入前的最后一刻再看一眼，不合适就抛出 */
    internal suspend fun setSetting(modId: String, key: String, value: JsonPrimitive, check: () -> Unit) {
        // 接连改两项时两次读改写会同时进行，不排队就会丢掉其中一项。通知也排在里面，模组才会按顺序收到新值
        settingWrites.withLock {
            check()
            val values = withContext(Dispatchers.IO) {
                store.writeObject(modId, ModFile.Settings, settingValues(modId) + (key to value))
                JsonObject(settingValues(modId))
            }
            if (value == JsonPrimitive(true)) forgetQuestions(modId, ModWish.optionKey(key))
            // 设置可能影响背景、文字这类静态内容，订阅了变化的模组需要跑一次才能重新声明
            val mod = registry.find(modId)?.takeIf(InstalledMod::running) ?: return
            if (SETTINGS_CHANGED in mod.contributions.events) {
                runCatchingMod(modId) { runtime.emit(modId, SETTINGS_CHANGED, values) }
            } else {
                runtime.emitIfRunning(modId, SETTINGS_CHANGED, values)
            }
            // 模组知道新的设置以后再说它变了，马上重新来问的才不会拿到旧答案
            registry.change(modId) { it.copy(settingsRevision = it.settingsRevision + 1) }
        }
    }

    /** 现在会回答 [asked] 的模组。留着答案不再重复问的地方，要在它变了以后重新问 */
    fun answering(vararg asked: ModHook): List<ModAnswerer> = mods.value.mapNotNull { mod ->
        val answered = asked.filter { hooks.subscribes(mod.id, it) }.ifEmpty { return@mapNotNull null }
        ModAnswerer(mod.id, mod.sha256, answered, mod.grants, mod.accountName, mod.settingsRevision)
    }

    /** 模组用 `neri.storage` 存下的内容 */
    suspend fun storage(modId: String): JsonObject = withContext(Dispatchers.IO) { data.read(modId) }

    /** 开发时清掉或换掉存下的内容，和模组自己存一样有大小限制 */
    suspend fun changeStorage(modId: String, change: (JsonObject) -> JsonObject) = withContext(Dispatchers.IO) {
        if (registry.find(modId) == null) throw ModStoppedException("mod is not installed")
        data.update(modId) { change(it).withinStorage() }
    }

    /**
     * 调用音源方法或菜单动作，权限在这里核对一次，执行过程中的请求仍由 broker 逐次核对
     *
     * [caller] 是在界面上等着结果的用户，取播放地址这类后台的事不要传。
     * [ownRequests] 给 AI 工具的试运行用：没人等了，这次开着的弹窗和请求也一起收走，同一个模组正在做的别的事不受影响
     */
    suspend fun call(
        modId: String,
        method: String,
        value: JsonElement,
        permission: ModPermission,
        timeoutMillis: Long = CALL_TIMEOUT_MILLIS,
        caller: ModCaller? = null,
        ownRequests: Boolean = false
    ): JsonElement {
        val mod = registry.find(modId)?.takeIf(InstalledMod::running) ?: throw ModStoppedException()
        if (!mod.isGranted(permission)) throw ModDeniedException(permission, "permission ${permission.id} is not granted")
        return answer(modId, method, value, timeoutMillis, caller, ownRequests)
    }

    /** 用户在等的事没做成时，界面上只有一句话，原因和出错的行数写进日志给作者看。后台的事由各处自己记 */
    private suspend fun answer(
        modId: String, method: String, value: JsonElement, timeoutMillis: Long, caller: ModCaller?, ownRequests: Boolean
    ): JsonElement = try {
        runtime.invoke(modId, method, value, timeoutMillis, caller, ownRequests)
    } catch (error: IOException) {
        val failure = error as? ModCallException
        if (caller != null && failure?.code != ModCallException.DECLINED) {
            logs.append(modId, 'e', "$method failed: ${error.message}${failure?.place.orEmpty()}")
        }
        throw error
    }

    /** 用户点了歌曲菜单里的一项。模组可能要等用户在弹窗里选，所以给足时间 */
    suspend fun runMenuItem(modId: String, itemId: String, song: SongItem): JsonElement = runMenuItem(modId, itemId, ModSubject.Song(song))

    suspend fun runMenuItem(modId: String, itemId: String, subject: ModSubject): JsonElement = runMenuItem(modId, itemId, subject, ModTrigger.Tap)

    internal suspend fun runMenuItem(modId: String, itemId: String, subject: ModSubject, trigger: ModTrigger): JsonElement =
        attention.during(modId, trigger) {
            val value = describe(subject)
            call(modId, "menu.$itemId", value, ModPermission.Menu, ACTION_TIMEOUT_MILLIS, trigger.caller(), trigger == ModTrigger.Trial)
        }

    /** 用户点了设置里的按钮 */
    suspend fun pressSetting(modId: String, key: String) = pressSetting(modId, key, ModTrigger.Tap)

    internal suspend fun pressSetting(modId: String, key: String, trigger: ModTrigger) {
        val mod = registry.find(modId)?.takeIf(InstalledMod::running) ?: throw ModStoppedException()
        if (mod.manifest.settings.none { it.key == key && it.type == ModSettingType.Button }) throw IOException("there is no button $key")
        // 刚改的设置先存好，按钮里读到的才是新值
        settingWrites.withLock {}
        attention.during(modId, trigger) {
            answer(modId, "button.$key", JsonNull, ACTION_TIMEOUT_MILLIS, trigger.caller(), trigger == ModTrigger.Trial)
        }
    }

    /**
     * 用户在播放页上做了模组接手的手势，算作用户用了这个模组。[direction] 只有拖动封面时才有
     *
     * 只告诉它是哪里的哪一种手势，不给坐标
     */
    suspend fun runGesture(modId: String, spot: GestureSpot, direction: String?) = runGesture(modId, spot, direction, ModTrigger.Tap)

    internal suspend fun runGesture(modId: String, spot: GestureSpot, direction: String?, trigger: ModTrigger): JsonElement =
        attention.during(modId, trigger) {
            val value = describeGesture(spot, direction)
            call(modId, spot.handler, value, ModPermission.Gesture, ACTION_TIMEOUT_MILLIS, trigger.caller(), trigger == ModTrigger.Trial)
        }

    /** 告诉只想知道的模组，不等它们处理，也不算用户用了它们 */
    suspend fun reportGesture(modId: String, spot: GestureSpot) {
        val mod = registry.find(modId)?.takeIf { it.running && it.isGranted(ModPermission.Gesture) } ?: return
        runCatchingMod(mod.id) { runtime.emit(mod.id, spot.handler, describeGesture(spot, null)) }
    }

    private fun describeGesture(spot: GestureSpot, direction: String?) = buildJsonObject {
        put("area", spot.area.id)
        put("kind", spot.kind.id)
        if (direction != null) put("direction", direction)
    }

    /** 说清楚是哪一种东西，脚本按种类的名字取 */
    private fun describe(subject: ModSubject): JsonObject = buildJsonObject {
        put("target", subject.kind)
        put(subject.kind, subject.describe(book))
    }

    /** 从歌单、专辑这些页面上打开模组的页面时，把说的是哪一个放进参数里。模组自己写了的不换 */
    fun pageFor(target: ModPageTarget, subject: ModSubject?): ModPageTarget =
        if (subject == null || target.playlist != null) target
        else target.copy(params = JsonObject(mapOf(subject.kind to subject.describe(book)) + target.params))

    /** 用户点了顶栏上的按钮，[subject] 是在哪个歌单、专辑、歌手或哪首歌的页面上点的 */
    suspend fun pressBar(modId: String, id: String, subject: ModSubject? = null) = pressBar(modId, id, subject, ModTrigger.Tap)

    internal suspend fun pressBar(modId: String, id: String, subject: ModSubject?, trigger: ModTrigger) {
        attention.during(modId, trigger) {
            call(modId, "bar.$id", subject?.let(::describe) ?: JsonNull, ModPermission.Bar, ACTION_TIMEOUT_MILLIS, trigger.caller(), trigger == ModTrigger.Trial)
        }
    }

    /** 不再等这个模组了，它开着的弹窗和请求一起收走 */
    internal fun abandon(modId: String) {
        attention.end(modId)
        runtime.cancelRequests(modId)
    }

    /** 播放状态变化时通知订阅了的模组 */
    fun report(hook: ModHook, state: () -> ModPlayerState) = hooks.emit(hook) { state().describe(book) }

    /** 一首歌听完或被切走，[playedMs] 是真正听了多久 */
    fun reportFinished(song: SongItem, playedMs: Long, completed: Boolean) = hooks.emit(ModHook.TrackFinished) {
        buildJsonObject {
            put("song", book.describe(song))
            put("playedMs", playedMs)
            put("completed", completed)
        }
    }

    /** 模组交回来的歌对应到应用里真正的那几首，认不出来的不在结果里 */
    internal suspend fun songsOf(modId: String, values: List<JsonElement>): List<SongItem> =
        registry.find(modId)?.let { book.find(it, values, environment.services::everySong) }.orEmpty()

    /** 用户刚装上或刚打开时运行一次。脚本一启动就报错的话直接停用，界面上能看到原因 */
    private suspend fun tryOut(modId: String) {
        if (modId == BundledMods.LX_HOST) return
        try {
            runtime.start(modId)
        } catch (failure: ModCallException) {
            registry.change(modId) { it.haltedBy(ModHalt.Faulty, failure.message.orEmpty(), news = false) }
            traces.note(modId, ModTraces.HALTED)
        } catch (error: IOException) {
            logs.append(modId, 'e', error.message ?: "failed")
        }
    }

    private suspend fun activate(modId: String) {
        // 它只是洛雪脚本的总开关，没有需要运行的内容
        if (modId != BundledMods.LX_HOST) runCatchingMod(modId) { runtime.start(modId) }
    }

    private suspend fun runCatchingMod(modId: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (error: IOException) {
            logs.append(modId, 'e', error.message ?: "failed")
        }
    }

    private suspend fun loadBoot(modId: String): IsolateBoot = withContext(Dispatchers.IO) {
        val mod = registry.find(modId) ?: throw ModStoppedException("mod is not installed")
        // 调用前看过一次，排队的工夫它可能刚被停用。洛雪脚本的总开关关着时照样可以试一下，所以只看它自己的开关
        if (!mod.switchedOn) throw ModStoppedException()
        environment.boot(mod, code(mod), settingValues(modId))
    }

    private fun settingValues(modId: String): Map<String, JsonPrimitive> {
        val declared = registry.find(modId)?.manifest?.settings.orEmpty()
        val stored = store.readObject(modId, ModFile.Settings)
        return declared.mapNotNull { setting ->
            (stored[setting.key] as? JsonPrimitive ?: setting.default)?.let { setting.key to it }
        }.toMap()
    }

    /**
     * 正在放的和下一首是谁的，谁就一直留着，地址失效和切歌时才不用等它重新启动
     *
     * 每首歌都要先问的洛雪脚本也留久一点，一首歌往往比两分钟长，不然每次切歌都得重新启动它
     */
    internal fun idleMillis(modId: String): Long {
        val playing = environment.services.player.upcoming().any { ModSongRef.from(it)?.modId == modId }
        if (playing || pages.isWatching(modId)) return Long.MAX_VALUE
        val mod = registry.find(modId) ?: return IDLE_MILLIS
        val asked = mod.manifest.kind == ModKind.Lx && mod.lxMode == LxMode.Always
        val follows = mod.contributions.events.isNotEmpty() || mod.contributions.live != null
        return if (asked || follows) BUSY_IDLE_MILLIS else IDLE_MILLIS
    }

    private inner class Switches : ModSwitches {
        override suspend fun isOn(mod: InstalledMod, wish: ModWish): Boolean = when (wish) {
            is ModWish.Permission -> mod.isGranted(wish.permission)
            is ModWish.Option -> settings(mod.id)[wish.setting.key] == JsonPrimitive(true)
        }

        override suspend fun turnOn(modId: String, wish: ModWish) = when (wish) {
            is ModWish.Permission -> setGranted(modId, wish.permission, true)
            is ModWish.Option -> {
                setSetting(modId, wish.setting.key, JsonPrimitive(true))
                agreed.emit(modId)
            }
        }
    }

    private inner class RuntimeEvents : ModRuntimeEvents {
        override fun onContributions(modId: String, declared: JsonElement) {
            val contributions = try {
                json.decodeFromJsonElement<ModContributions>(declared)
            } catch (error: SerializationException) {
                logs.append(modId, 'e', "invalid declaration: ${error.message}")
                return
            }
            if (contributions.tasks != registry.find(modId)?.contributions?.tasks) {
                ModTasks.problems(contributions.tasks).forEach { logs.append(modId, 'w', it) }
            }
            // 每次声明都会送来全部内容，只写这次才有的
            val known = registry.find(modId)?.contributions?.let(ModBars::problems).orEmpty()
            (ModBars.problems(contributions) - known.toSet()).forEach { logs.append(modId, 'w', it) }
            registry.change(modId) { homeDesk.seat(it.copy(contributions = contributions, declaredBy = it.sha256)) }
        }

        override fun onUpdateNotice(modId: String, notice: JsonElement) =
            registry.change(modId) { it.copy(updateNotice = json.decodeFromJsonElement<ModUpdateNotice>(notice)) }

        override fun onLog(modId: String, level: Char, message: String) = logs.append(modId, level, servers.hideKey(modId, message))

        override fun onFault(modId: String, failure: ScriptFailure, message: String) {
            logs.append(modId, 'e', message)
            if (failure == ScriptFailure.Script || !faults.record(modId)) return
            registry.change(modId) { it.haltedBy(ModHalt.Faulty, message, news = true) }
            traces.note(modId, ModTraces.HALTED)
        }
    }

    private inner class PagesHost : PageHost {
        override fun find(modId: String) = registry.find(modId)
        override suspend fun call(
            modId: String, name: String, value: JsonElement, timeoutMillis: Long, caller: ModCaller?, ownRequests: Boolean
        ) = this@ModManager.call(modId, name, value, ModPermission.Page, timeoutMillis, caller, ownRequests)

        override fun tell(modId: String, name: String, value: JsonElement) = runtime.emitIfRunning(modId, name, value)
        override fun isRunning(modId: String) = modId in runtime.activeModIds
        override suspend fun songs(modId: String, values: List<JsonElement>) = songsOf(modId, values)
        override suspend fun during(modId: String, trigger: ModTrigger, action: suspend () -> JsonElement) = attention.during(modId, trigger, action)
        override fun log(modId: String, message: String) = logs.append(modId, 'w', message)
        override fun open(modId: String, target: ModPageTarget) = environment.services.screen.openPage(modId, target)

        // 名单有几百 KB，页面在主线程上，不能让它来读
        override suspend fun glyphs() = if (glyphs.isInitialized()) glyphs.value else withContext(Dispatchers.IO) { readGlyphs() }

        /** 少几个图标不要紧，页面照样能用 */
        private fun readGlyphs(): Map<String, ModIcon> = try {
            glyphs.value
        } catch (error: IOException) {
            NPLogger.e("ModManager", "the named icons could not be read", error)
            emptyMap()
        }

        override fun frames(modId: String, target: ModPageTarget) =
            PageFrames(store, modId, { "${registry.find(modId)?.signIn}" }, scope) {
                "${registry.find(modId)?.sha256}/${environment.language()}/${target.page}/${target.params}"
            }
    }

    private inner class PrivateData : ModPrivateData {
        private val lock = Any()

        override fun read(modId: String): JsonObject = synchronized(lock) { store.readObject(modId, ModFile.Data) }

        override fun update(modId: String, change: (JsonObject) -> JsonObject) = synchronized(lock) {
            store.writeObject(modId, ModFile.Data, change(store.readObject(modId, ModFile.Data)))
        }
    }

    companion object {
        const val CALL_TIMEOUT_MILLIS = 20_000L
        internal const val SERVER_REQUEST = "server.request"
        private const val ACTION_TIMEOUT_MILLIS = 5L * 60 * 1000

        /** 闲置后第一帧要先把脚本启动起来 */
        private const val LIVE_TRIAL_TIMEOUT_MILLIS = 5_000L
        private const val SETTINGS_CHANGED = "settings.changed"
        private const val IDLE_MILLIS = 2L * 60 * 1000
        private const val BUSY_IDLE_MILLIS = 10L * 60 * 1000
    }
}
