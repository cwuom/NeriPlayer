package moe.ouom.neriplayer.mod

import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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
import kotlinx.serialization.json.putJsonObject
import moe.ouom.neriplayer.mod.broker.ModBroker
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.broker.ModHttp
import moe.ouom.neriplayer.mod.broker.ModPrivateData
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import moe.ouom.neriplayer.mod.manifest.ManifestException
import moe.ouom.neriplayer.mod.manifest.ManifestProblem
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.runtime.ModFaultPolicy
import moe.ouom.neriplayer.mod.runtime.ModHooks
import moe.ouom.neriplayer.mod.runtime.ModLogs
import moe.ouom.neriplayer.mod.runtime.ModRuntime
import moe.ouom.neriplayer.mod.runtime.ModRuntimeEvents
import moe.ouom.neriplayer.mod.sandbox.IsolateBoot
import moe.ouom.neriplayer.mod.sandbox.IsolateScript
import moe.ouom.neriplayer.mod.sandbox.ModIsolate
import moe.ouom.neriplayer.mod.sandbox.SandboxConnector
import moe.ouom.neriplayer.mod.store.EffectLedger
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.LxMode
import moe.ouom.neriplayer.mod.store.ModFile
import moe.ouom.neriplayer.mod.store.ModHalt
import moe.ouom.neriplayer.mod.store.ModRegistry
import moe.ouom.neriplayer.mod.store.ModStore
import moe.ouom.neriplayer.mod.store.ModUpdateNotice
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import okhttp3.OkHttpClient

/** 模组登录会话的加密存储，由宿主提供 */
interface ModSessionVault {
    fun read(modId: String): String?
    fun write(modId: String, session: String?)
}

class ModEnvironment internal constructor(
    val directory: File,
    val scope: CoroutineScope,
    val httpClient: OkHttpClient,
    val services: ModHostServices,
    val vault: ModSessionVault,
    val appVersion: String,
    val language: () -> String,
    val readRuntimeScript: (String) -> String,
    val bundle: BundledMods,
    internal val connector: SandboxConnector,
    val now: () -> Long,
    val clock: () -> Clock = Clock::systemDefaultZone
)

/** 模组系统对应用其余部分的唯一门面 */
class ModManager internal constructor(private val environment: ModEnvironment) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    internal val scope get() = environment.scope
    private val store = ModStore(environment.directory)
    private val registry: ModRegistry = ModRegistry(store, scope) { hooks.update(it) }
    private val faults = ModFaultPolicy(environment.now)
    private val data = PrivateData()

    val logs = ModLogs(environment.now)
    val mods: StateFlow<List<InstalledMod>> get() = registry.mods

    /** 任何一个模组的状态变化都会递增 */
    val revision: Int get() = registry.revision

    private val runtime = ModRuntime(
        scope = scope,
        connector = environment.connector,
        broker = ModBroker(registry::find, environment.services, ModHttp(environment.httpClient), data),
        events = RuntimeEvents(),
        loadBoot = ::loadBoot,
        idleMillis = ::idleMillis,
        now = environment.now
    )

    val hooks: ModHooks = ModHooks(scope, runtime, logs)

    private val effects = EffectLedger(File(environment.directory, "effects.json"))
    private val loaded = CompletableDeferred<Unit>()
    private val today = MutableStateFlow("")

    @Volatile
    private var syncedStamp: String? = null

    /** 背景、动效和文字的合成结果，模组开关或授权变化后立即更新 */
    val appearance: StateFlow<ModAppearance> = combine(registry.mods, effects.stopped, today, ModAppearance::of)
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, ModAppearance.None)

    /** 只读一份索引，不启动任何模组。读盘，需在后台线程调用 */
    fun load() {
        effects.load().forEach { key ->
            logs.append(key.substringBefore('/'), 'e', "effect ${key.split('/')[1]} stopped: the app closed while it was on trial")
        }
        registry.load()
        refreshToday()
        syncedStamp = store.bundleStamp
        val changed = syncScripts()
        loaded.complete(Unit)
        changed.forEach { id -> scope.launch { activate(id) } }
    }

    /** 名称、说明和设置项的文字跟着界面语言走。语言没变时只比较一次字符串 */
    suspend fun refreshLanguage() {
        awaitLoaded()
        withContext(Dispatchers.IO) { syncScripts() }.forEach { activate(it) }
    }

    /** 界面回到前台和过零点时调用，按日期生效的外观随之切换 */
    fun refreshToday() {
        today.value = LocalDate.now(environment.clock()).toString()
    }

    /** 应用更新或界面语言变化后，重新读取自带模组和清单里的文字。返回需要重新运行的模组 */
    @Synchronized
    private fun syncScripts(): List<String> {
        val language = environment.language()
        val stamp = "${environment.bundle.stamp}/$language"
        if (syncedStamp == stamp) return emptyList()
        val before = registry.mods.value
        for (mod in before) {
            if (mod.bundled && !mod.edited) {
                if (mod.id !in environment.bundle.ids) registry.remove(mod.id)
                continue
            }
            val manifest = readManifest(mod.id, language, mod.manifest.name) { store.readScript(mod.id) } ?: continue
            registry.change(mod.id) { it.copy(manifest = manifest) }
        }
        environment.bundle.ids.forEach { syncBundled(it, language) }
        store.bundleStamp = stamp
        syncedStamp = stamp
        return before.filter { old ->
            val current = registry.find(old.id)
            current?.running == true && (current.manifest != old.manifest || current.sha256 != old.sha256)
        }.map(InstalledMod::id)
    }

    private fun syncBundled(id: String, language: String) {
        val previous = registry.find(id)
        if (previous?.edited == true) return
        val manifest = readManifest(id, language) { environment.bundle.read(id) } ?: return
        registry.put(
            (previous ?: InstalledMod(manifest, "", enabled = id == BundledMods.LX_HOST, bundled = true)).copy(
                manifest = manifest,
                sha256 = ModManifestParser.sha256Hex(environment.bundle.read(id)),
                // 自带模组新增的权限不需要再问，用户自己关掉的保持关着
                grants = previous?.grants.orEmpty() + (manifest.permissions - previous?.manifest?.permissions.orEmpty().toSet())
            )
        )
    }

    private fun readManifest(id: String, language: String, knownName: String = "", read: () -> String) = try {
        ModManifestParser.parse(read(), language, knownName)
    } catch (error: IOException) {
        logs.append(id, 'e', "script could not be read: ${error.message}")
        null
    } catch (error: ManifestException) {
        logs.append(id, 'e', "script header is invalid: ${error.message}")
        null
    }

    /** 冷启动时点播放可能早于索引读完，等一下比误报“模组不存在”好 */
    suspend fun awaitLoaded() = loaded.await()

    /** 着色器编译失败或拖慢界面时停掉这一个效果，模组的其他功能不受影响 */
    fun stopEffect(effect: OwnedEffect, reason: String) {
        logs.append(effect.modId, 'e', "effect ${effect.id} stopped: $reason")
        scope.launch(Dispatchers.IO) { effects.stop(effect.key) }
    }

    /** 图标画不出来时用回应用自己的，原因写进这个模组的日志 */
    fun reportIcon(modId: String, slot: String, reason: String) = logs.append(modId, 'e', "icon $slot is not usable: $reason")

    /** 绘制前必须先等它返回：记录写进磁盘以后，着色器就算把应用弄崩也有据可查 */
    suspend fun beginEffectTrial(effect: OwnedEffect) = withContext(Dispatchers.IO) { effects.begin(effect.key) }

    /** [passed] 为 false 表示界面提前离开，还没有结论 */
    fun finishEffectTrial(effect: OwnedEffect, passed: Boolean) {
        scope.launch(Dispatchers.IO) { effects.finish(effect.key, passed) }
    }

    /** 出问题时一次关掉全部模组 */
    suspend fun disableAll() = registry.mods.value.filter(InstalledMod::enabled).forEach { setEnabled(it.id, false) }

    fun find(modId: String): InstalledMod? = registry.find(modId)

    fun inspect(script: String): ModInstallPreview {
        val preview = preview(script)
        // 自带模组有应用给的权限，不能让外来的文件顶替它
        if (preview.manifest.id.startsWith(BundledMods.RESERVED_PREFIX)) {
            throw ManifestException(ManifestProblem.InvalidId, preview.manifest.id)
        }
        return preview
    }

    /** 在应用里改源码。标识不能变，变了就成了另一个模组，原来的数据和权限都对不上 */
    fun inspectEdit(modId: String, script: String): ModInstallPreview {
        val preview = preview(script, registry.find(modId)?.manifest?.name.orEmpty())
        if (preview.manifest.id != modId) throw ManifestException(ManifestProblem.InvalidId, preview.manifest.id)
        return preview
    }

    private fun preview(script: String, knownName: String = ""): ModInstallPreview {
        val manifest = ModManifestParser.parse(script, environment.language(), knownName)
        return ModInstallPreview(manifest, script, ModManifestParser.sha256Hex(script), registry.find(manifest.id))
    }

    suspend fun source(modId: String): String = withContext(Dispatchers.IO) {
        readScript(registry.find(modId) ?: throw IOException("mod is not installed"))
    }

    /** 放弃对自带模组源码的修改，设置和数据保留 */
    suspend fun restore(modId: String) {
        val mod = registry.find(modId)?.takeIf { it.bundled && it.edited } ?: return
        runtime.stop(modId, "restoring")
        withContext(Dispatchers.IO) {
            store.deleteScript(modId)
            effects.forget(modId)
            registry.put(mod.copy(edited = false, halt = null, haltMessage = "", contributions = ModContributions()))
            syncBundled(modId, environment.language())
        }
        if (mod.enabled) activate(modId)
    }

    /** 磁盘上的脚本与安装时核对过的不一致就拒绝运行 */
    private fun readScript(mod: InstalledMod): String {
        val script = if (mod.bundled && !mod.edited) environment.bundle.read(mod.id) else store.readScript(mod.id)
        if (ModManifestParser.sha256Hex(script) != mod.sha256) throw IOException("script does not match its installed digest")
        return script
    }

    /**
     * 写入脚本并试运行一次，拿到它声明的接入点。[grants] 是用户在确认页勾选的权限
     *
     * 试运行失败时模组仍会留下但保持关闭，用户可以到日志里看原因
     */
    suspend fun install(preview: ModInstallPreview, grants: Set<ModPermission>): InstalledMod {
        val previous = registry.find(preview.manifest.id)
        runtime.stop(preview.manifest.id, "updating")
        withContext(Dispatchers.IO) {
            store.writeScript(preview.manifest.id, preview.script)
            effects.forget(preview.manifest.id)
        }
        faults.reset(preview.manifest.id)
        val mod = InstalledMod(
            manifest = preview.manifest,
            sha256 = preview.sha256,
            // 更新一个关着的模组不应该顺手把它打开
            enabled = previous?.enabled ?: true,
            grants = grants.intersect(preview.manifest.requestedPermissions).mapTo(HashSet(), ModPermission::id),
            serverHosts = previous?.serverHosts.orEmpty(),
            accountName = previous?.accountName,
            lxMode = previous?.lxMode ?: LxMode.Fallback,
            installedAt = environment.now(),
            bundled = previous?.bundled == true,
            edited = previous?.bundled == true,
            activatedAt = previous?.activatedAt ?: environment.now()
        )
        registry.put(mod)
        // 导入洛雪脚本就是想用它，总开关关着的话一起打开
        if (mod.manifest.kind == ModKind.Lx && registry.find(BundledMods.LX_HOST)?.enabled == false) {
            setEnabled(BundledMods.LX_HOST, true)
        }
        if (mod.enabled) activate(mod.id)
        return registry.find(mod.id) ?: mod
    }

    suspend fun setEnabled(modId: String, enabled: Boolean) {
        faults.reset(modId)
        if (enabled) withContext(Dispatchers.IO) { effects.forget(modId) }
        val activatedAt = environment.now()
        registry.change(modId) {
            it.copy(enabled = enabled, halt = null, haltMessage = "", activatedAt = if (enabled) activatedAt else it.activatedAt)
        }
        if (enabled) activate(modId) else managedBy(modId).forEach { runtime.stop(it, "disabled") }
    }

    suspend fun setGranted(modId: String, permission: ModPermission, granted: Boolean) {
        registry.change(modId) {
            it.copy(grants = if (granted) it.grants + permission.id else it.grants - permission.id)
        }
        if (!granted) managedBy(modId).forEach(runtime::cancelRequests)
    }

    /** 洛雪音源自己不运行脚本，对它的操作要落到导入的每一个脚本上 */
    private fun managedBy(modId: String): List<String> = if (modId != BundledMods.LX_HOST) listOf(modId)
    else registry.mods.value.filter { it.manifest.kind == ModKind.Lx }.map(InstalledMod::id)

    fun setLxMode(modId: String, mode: LxMode) = registry.change(modId) { it.copy(lxMode = mode) }

    suspend fun uninstall(modId: String) {
        if (registry.find(modId)?.bundled != false) return
        runtime.stop(modId, "uninstalled")
        registry.remove(modId)
        logs.clear(modId)
        withContext(Dispatchers.IO) {
            environment.vault.write(modId, null)
            store.delete(modId)
            effects.forget(modId)
        }
    }

    suspend fun settings(modId: String): Map<String, JsonPrimitive> = withContext(Dispatchers.IO) {
        settingValues(modId)
    }

    suspend fun setSetting(modId: String, key: String, value: JsonPrimitive) {
        val values = withContext(Dispatchers.IO) {
            (settingValues(modId) + (key to value)).also { store.writeObject(modId, ModFile.Settings, it) }
        }
        // 设置可能影响背景、文字这类静态内容，订阅了变化的模组需要跑一次才能重新声明
        val mod = registry.find(modId)?.takeIf(InstalledMod::running) ?: return
        if (SETTINGS_CHANGED in mod.contributions.events) {
            runCatchingMod(modId) { runtime.emit(modId, SETTINGS_CHANGED, JsonObject(values)) }
        } else {
            runtime.emitIfRunning(modId, SETTINGS_CHANGED, JsonObject(values))
        }
    }

    /** 调用音源方法或菜单动作，权限在这里核对一次，执行过程中的请求仍由 broker 逐次核对 */
    suspend fun call(
        modId: String,
        method: String,
        value: JsonElement,
        permission: ModPermission,
        timeoutMillis: Long = CALL_TIMEOUT_MILLIS
    ): JsonElement {
        val mod = registry.find(modId)?.takeIf(InstalledMod::running) ?: throw IOException("mod is not running")
        if (!mod.isGranted(permission)) throw IOException("permission ${permission.id} is not granted")
        return runtime.invoke(modId, method, value, timeoutMillis)
    }

    /** [serverHosts] 是登录表单里的服务器地址，用户亲手填写即视为允许该模组访问 */
    suspend fun login(modId: String, values: Map<String, String>, serverHosts: List<String>): String {
        registry.change(modId) { it.copy(serverHosts = serverHosts) }
        val payload = buildJsonObject {
            putJsonObject("values") { values.forEach { (key, value) -> put(key, value) } }
        }
        val account = call(modId, "source.login", payload, ModPermission.Account) as? JsonObject
        val name = (account?.get("name") as? JsonPrimitive)?.content ?: throw IOException("login returned no account")
        withContext(Dispatchers.IO) { environment.vault.write(modId, (account["session"] ?: JsonNull).toString()) }
        registry.change(modId) { it.copy(accountName = name.take(MAX_ACCOUNT_CHARS)) }
        return name
    }

    suspend fun logout(modId: String) {
        runCatchingMod(modId) { call(modId, "source.logout", JsonNull, ModPermission.Account, LOGOUT_TIMEOUT_MILLIS) }
        withContext(Dispatchers.IO) { environment.vault.write(modId, null) }
        registry.change(modId) { it.copy(accountName = null, serverHosts = emptyList()) }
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
        val mod = registry.find(modId) ?: throw IOException("mod is not installed")
        val script = readScript(mod)
        val runtimeScripts = if (mod.manifest.kind == ModKind.Lx) LX_RUNTIME else MOD_RUNTIME
        IsolateBoot(
            bootJson = bootJson(mod, script).toString(),
            scripts = runtimeScripts.map { IsolateScript("neri:$it", environment.readRuntimeScript(it)) } +
                IsolateScript("mod.js", script)
        )
    }

    private fun bootJson(mod: InstalledMod, script: String): JsonObject = buildJsonObject {
        val manifest = mod.manifest
        put("hostApi", ModManifestParser.API_LEVEL)
        put("api", manifest.api)
        put("appVersion", environment.appVersion)
        put("language", environment.language())
        put("minimumInterval", ModIsolate.MINIMUM_INTERVAL_MILLIS)
        putJsonObject("mod") {
            put("id", manifest.id)
            put("name", manifest.name)
            put("version", manifest.version)
        }
        put("settings", JsonObject(settingValues(mod.id)))
        if (manifest.kind == ModKind.Lx) putJsonObject("script") {
            put("name", manifest.name)
            put("description", manifest.description)
            put("version", manifest.version)
            put("author", manifest.author)
            put("homepage", manifest.homepage)
            put("rawScript", script)
        }
    }

    private fun settingValues(modId: String): Map<String, JsonPrimitive> {
        val declared = registry.find(modId)?.manifest?.settings.orEmpty()
        val stored = store.readObject(modId, ModFile.Settings)
        return declared.mapNotNull { setting ->
            (stored[setting.key] as? JsonPrimitive ?: setting.default)?.let { setting.key to it }
        }.toMap()
    }

    /** 每首歌都要先问的洛雪脚本也留久一点，一首歌往往比两分钟长，不然每次切歌都得重新启动它 */
    private fun idleMillis(modId: String): Long {
        val mod = registry.find(modId) ?: return IDLE_MILLIS
        val asked = mod.manifest.kind == ModKind.Lx && mod.lxMode == LxMode.Always
        return if (asked || mod.contributions.events.isNotEmpty()) BUSY_IDLE_MILLIS else IDLE_MILLIS
    }

    private inner class RuntimeEvents : ModRuntimeEvents {
        override fun onContributions(modId: String, declared: JsonElement) {
            val contributions = try {
                json.decodeFromJsonElement<ModContributions>(declared)
            } catch (error: SerializationException) {
                logs.append(modId, 'e', "invalid declaration: ${error.message}")
                return
            }
            registry.change(modId) { it.copy(contributions = contributions) }
        }

        override fun onUpdateNotice(modId: String, notice: JsonElement) =
            registry.change(modId) { it.copy(updateNotice = json.decodeFromJsonElement<ModUpdateNotice>(notice)) }

        override fun onLog(modId: String, level: Char, message: String) = logs.append(modId, level, message)

        override fun onFault(modId: String, failure: ScriptFailure, message: String) {
            logs.append(modId, 'e', message)
            if (failure == ScriptFailure.Script || !faults.record(modId)) return
            registry.change(modId) { it.copy(halt = ModHalt.Faulty, haltMessage = message.take(MAX_HALT_CHARS)) }
        }
    }

    private inner class PrivateData : ModPrivateData {
        private val lock = Any()

        override fun read(modId: String): JsonObject = synchronized(lock) { store.readObject(modId, ModFile.Data) }

        override fun update(modId: String, change: (JsonObject) -> JsonObject) = synchronized(lock) {
            store.writeObject(modId, ModFile.Data, change(store.readObject(modId, ModFile.Data)))
        }

        override fun session(modId: String): JsonElement =
            environment.vault.read(modId)?.let(json::parseToJsonElement) ?: JsonNull
    }

    companion object {
        const val CALL_TIMEOUT_MILLIS = 20_000L
        private val MOD_RUNTIME = listOf("core.js", "neri.js")
        private val LX_RUNTIME = listOf("core.js", "web.js", "lx.js")
        private const val SETTINGS_CHANGED = "settings.changed"
        private const val LOGOUT_TIMEOUT_MILLIS = 5_000L
        private const val IDLE_MILLIS = 2L * 60 * 1000
        private const val BUSY_IDLE_MILLIS = 10L * 60 * 1000
        private const val MAX_ACCOUNT_CHARS = 80
        private const val MAX_HALT_CHARS = 500
    }
}
