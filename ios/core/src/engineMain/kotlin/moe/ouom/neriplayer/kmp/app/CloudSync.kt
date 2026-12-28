package moe.ouom.neriplayer.kmp.app

import java.io.IOException
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.data.sync.engine.SyncFailure
import moe.ouom.neriplayer.data.sync.engine.SyncProblem
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.data.sync.store.SyncTargetStore
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibrarySync
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.Subscription

enum class SyncTarget { WEBDAV, GITHUB }

/** 同步停下来的原因，界面按它给出说明 */
enum class SyncTrouble { SIGN_IN_FAILED, ACCESS_DENIED, NOT_FOUND, OFFLINE, RATE_LIMITED, OLD_FORMAT, UNKNOWN }

data class SyncConnection(
    val target: SyncTarget,
    /** 服务器地址或仓库名 */
    val title: String,
    val username: String,
    /** 0 表示还没同步过 */
    val lastSyncedAt: Long,
    val isAutomatic: Boolean,
    val isRunning: Boolean = false,
    val trouble: SyncTrouble? = null
)

/**
 * 歌单、收藏、播放历史和统计的多设备同步，与安卓、桌面端用同一份数据。
 *
 * 归档格式、合并规则和传输都是安卓的同一份代码，这里只决定什么时候同步、怎么告诉界面
 */
class CloudSync internal constructor(
    private val scope: CoroutineScope,
    private val context: LibraryContext,
    private val config: CoreConfig,
    private val vault: CredentialVault,
    private val syncTarget: suspend SyncEngine.(SyncTarget) -> Result<SyncResult> = { target ->
        if (target == SyncTarget.WEBDAV) syncWebDav() else syncGitHub()
    },
    private val onApplied: suspend () -> Unit
) {
    private val engine by lazy {
        SyncEngine(
            statePath = config.syncPath,
            cachePath = config.syncCachePath,
            secrets = object : SyncSecrets {
                override fun read(name: String): String? = vault.read(name)
                override fun write(name: String, value: String?) = vault.write(name, value)
            },
            local = LibrarySync(context, SyncEngine.datasetStore(config.syncCachePath), config.deviceName)
        )
    }
    private val connections = MutableStateFlow<List<SyncConnection>>(emptyList())
    private val lock = Mutex()
    private var lastAttemptAt = 0L
    private var attemptedEdits = 0L

    /** 每个目标已经带走的改动，对应 [LibraryContext.edits]。分开记，关掉过自动同步的那个再打开时才知道还欠着 */
    private var handledEdits = emptyMap<SyncTarget, Long>()

    /** 刚导入了设置，还能撤销。撤销换得回连接，换不回已经和云端合并的歌单，这一阵先不自己同步 */
    @Volatile
    private var isHeld = false

    fun hold(on: Boolean) {
        isHeld = on
        if (!on) scope.launch { syncEdits() }
    }

    fun observe(onChange: (List<SyncConnection>) -> Unit): Subscription = Subscription(scope.launch { connections.collect { onChange(it) } })

    /** 启动后先取一次别的设备的改动，再开始盯着曲库：改动停下来半分钟后自动同步 */
    @OptIn(FlowPreview::class)
    internal suspend fun start() {
        refresh()
        scope.launch {
            // 让首页先显示出来
            delay(LAUNCH_DELAY_MS)
            syncIfStale()
        }
        scope.launch {
            context.edits.drop(1).debounce(EDIT_QUIET_MS).collect {
                // 已经试过的改动只在进入后台时补传，不让防抖计时再触发一次
                if (context.edits.value != attemptedEdits) syncEdits()
            }
        }
    }

    /** 听到新的一首时，离上次同步至少过这么久才再传一次；0 是每首都传 */
    var historyIntervalMinutes: Int = DEFAULT_HISTORY_MINUTES

    /** 又听了一首。正在同步时不排队，不然网慢时会越攒越多 */
    internal fun syncHistory() {
        if (lock.isLocked || context.now() - lastAttemptAt < historyIntervalMinutes * 60_000L) return
        scope.launch { runAutomatic() }
    }

    /** 启动和应用回到前台时调用；十分钟内同步过就不再重复 */
    fun syncIfStale() {
        if (context.now() - lastAttemptAt < STALE_AFTER_MS) return
        scope.launch { runAutomatic() }
    }

    /** 应用进入后台时调用：还没传的改动马上传完，换一台设备打开就能看到 */
    @Throws(CancellationException::class)
    suspend fun syncEdits() {
        if (hasPendingEdits()) runAutomatic(onlyEdits = true)
    }

    private fun hasPendingEdits(): Boolean =
        connections.value.any { it.isAutomatic && (handledEdits[it.target] ?: 0L) != context.edits.value }

    /** 成功返回 null。地址、账号先向服务器确认过才保存，接着马上同步一次 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun connectWebDav(address: String, folder: String, username: String, password: String): SyncTrouble? =
        connect(SyncTarget.WEBDAV) { connectWebDav(address, folder, username, password) }

    /** [repository] 不存在时会新建一个私有仓库 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun connectGitHub(token: String, repository: String): SyncTrouble? =
        connect(SyncTarget.GITHUB) { connectGitHub(token.trim(), repository.trim()) }

    private suspend fun connect(target: SyncTarget, action: suspend SyncEngine.() -> Result<Unit>): SyncTrouble? = guarded {
        val trouble = lock.withLock { withContext(Dispatchers.Default) { engine.action() }.exceptionOrNull()?.trouble() }
        refresh()
        if (trouble == null) scope.launch { run(target) }
        trouble
    }

    /** 写进加密备份的连接信息 */
    internal suspend fun savedTargets(): SavedTargets = withContext(Dispatchers.Default) {
        val github = engine.github
        val webDav = engine.webDav
        val repository = if (github.getRepoName().isNullOrBlank()) emptyList() else listOf(github.getRepoOwner().orEmpty(), github.getRepoName().orEmpty())
        val folder = if (webDav.getServerUrl().isNullOrBlank()) emptyList()
            else listOf(webDav.getServerUrl().orEmpty(), webDav.getBasePath(), webDav.getUsername().orEmpty())
        // 换手机以后地址可能跟着系统备份过来了，令牌和密码没有，这样不算连着
        val token = github.getToken()?.takeIf { it.isNotBlank() && repository.isNotEmpty() }
        val password = webDav.getPassword()?.takeIf { it.isNotBlank() && folder.isNotEmpty() }
        SavedTargets(
            github = token?.let { repository + it }.orEmpty(),
            webDav = password?.let { folder + it }.orEmpty(),
            manual = SyncTarget.entries.filterNot { store(it).isAutoSyncEnabled() }.map { it.name },
            addresses = mapOf(
                SyncTarget.GITHUB.name to repository.takeIf { token == null }.orEmpty(), SyncTarget.WEBDAV.name to folder.takeIf { password == null }.orEmpty()
            ).filterValues { it.isNotEmpty() }
        )
    }

    /** 这台设备已经连着的不动，只补上没有的 */
    internal suspend fun restoreTargets(saved: SavedTargets) = changeTargets {
        val now = savedTargets()
        fun automatic(target: SyncTarget) = saved.manual?.let { target.name !in it }
        // 以前导出的可能缺了令牌、密码或地址，那样连不上，也就不能拿它换掉这里的地址
        if (saved.github.size == 3 && saved.github.none { it.isBlank() } && now.github.isEmpty()) {
            saved.github.let { (owner, name, token) -> engine.github.save(owner, name, token, automatic(SyncTarget.GITHUB)) }
        }
        if (saved.webDav.size == 4 && saved.webDav.first().isNotBlank() && saved.webDav.last().isNotBlank() && now.webDav.isEmpty()) {
            saved.webDav.let { (server, path, user, password) -> engine.webDav.save(server, path, user, password, automatic(SyncTarget.WEBDAV)) }
        }
    }

    /** 撤销 [restoreTargets]：把那次从 [imported] 连上的换回 [before] 的样子。本来就连着的、后来又自己连的、拨过自动同步开关的都不动 */
    internal suspend fun rewindTargets(before: SavedTargets, imported: SavedTargets) = changeTargets {
        val now = savedTargets()
        // 以前导出的没有记开关，导入时也就没有动它
        val manual = (imported.manual ?: before.manual).orEmpty()
        var failure: IOException? = null
        fun rewind(target: SyncTarget, login: SavedTargets.() -> List<String>, change: (address: List<String>?, automatic: Boolean) -> Unit) {
            val isImported = before.login().isEmpty() && now.login().isNotEmpty() && now.login() == imported.login()
            if (!isImported || (target.name in now.manual.orEmpty()) != (target.name in manual)) return
            // 有一个换不回来，另一个照样要换
            try {
                change(before.addresses[target.name], target.name !in before.manual.orEmpty())
                handledEdits = handledEdits - target
            } catch (error: IOException) {
                failure = failure ?: error
            }
        }
        rewind(SyncTarget.GITHUB, { github }) { address, automatic ->
            address?.let { (owner, name) -> engine.github.save(owner, name, null, automatic) } ?: engine.github.clear(automatic)
        }
        rewind(SyncTarget.WEBDAV, { webDav }) { address, automatic ->
            address?.let { (server, path, user) -> engine.webDav.save(server, path, user, null, automatic) } ?: engine.webDav.clear(automatic)
        }
        failure?.let { throw it }
    }

    /** 换完、界面和自动同步都看到新的样子以后才放开锁，不然排在后面的自动同步会照旧的开关去连新的地方 */
    private suspend fun changeTargets(change: suspend () -> Unit) = lock.withLock {
        try {
            withContext(Dispatchers.Default) { change() }
        } catch (error: IOException) {
            throw NeriException(ErrorKind.STORAGE, "sync target: ${error.message}", error)
        } finally {
            withContext(NonCancellable) { refresh() }
        }
    }

    /** 只断开这台设备，云端的数据留着 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun disconnect(target: SyncTarget) = guarded {
        changeTargets {
            when (target) {
                SyncTarget.WEBDAV -> engine.webDav.clear()
                SyncTarget.GITHUB -> engine.github.clear()
            }
            // 下次连上的可能是另一个地方，那里什么都还没有
            handledEdits = handledEdits - target
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setAutomatic(target: SyncTarget, enabled: Boolean) = guarded {
        withContext(Dispatchers.Default) { store(target).setAutoSyncEnabled(enabled) }
        refresh()
    }

    /** 立即同步；正在同步时排在后面 */
    @Throws(CancellationException::class)
    suspend fun run(target: SyncTarget) {
        lock.withLock { runLocked(target) }
    }

    private suspend fun runLocked(target: SyncTarget) {
        if (connections.value.none { it.target == target }) return
        lastAttemptAt = context.now()
        // 同步期间的新改动不一定带得走，只认开始之前的
        val edits = context.edits.value
        mark(target) { it.copy(isRunning = true, trouble = null) }
        var trouble: SyncTrouble? = null
        try {
            val result = attempt(target)
            trouble = result.exceptionOrNull()?.trouble()
            val synced = result.getOrNull() ?: return
            if (synced.success && synced.messageKind != SyncResultMessage.LOCAL_CHANGES_PENDING) handledEdits = handledEdits + (target to edits)
        } finally {
            val syncedAt = runCatching { store(target).getLastSyncTime() }.getOrNull()
            mark(target) { it.copy(isRunning = false, trouble = trouble, lastSyncedAt = syncedAt ?: it.lastSyncedAt) }
        }
    }

    /** 自动同步没有人接异常，存储满了、数据库读不出来也只能变成一条提示 */
    private suspend fun attempt(target: SyncTarget): Result<SyncResult> = try {
        var result = sync(target)
        // 同步期间用户又改了歌单，这次的结果没有写回来，马上再来一次
        var retries = MAX_RETRIES
        while (result.getOrNull()?.messageKind == SyncResultMessage.LOCAL_CHANGES_PENDING && retries-- > 0) result = sync(target)
        if (result.isSuccess) onApplied()
        result
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private suspend fun sync(target: SyncTarget): Result<SyncResult> =
        withContext(Dispatchers.Default) { engine.syncTarget(target) }

    // 进入后台时等上一轮结束再判断是否还要补传
    private suspend fun runAutomatic(onlyEdits: Boolean = false) = lock.withLock {
        if (isHeld || onlyEdits && !hasPendingEdits()) return@withLock
        attemptedEdits = context.edits.value
        for (connection in connections.value.filter { it.isAutomatic }) {
            // 这一轮里可能刚被关掉
            if (connections.value.any { it.target == connection.target && it.isAutomatic }) runLocked(connection.target)
        }
    }

    private fun mark(target: SyncTarget, change: (SyncConnection) -> SyncConnection) =
        connections.update { list -> list.map { if (it.target == target) change(it) else it } }

    internal suspend fun refresh() {
        val known = connections.value.associateBy { it.target }
        val next = withContext(Dispatchers.Default) {
            listOfNotNull(
                engine.webDav.getServerUrl()?.takeIf { it.isNotBlank() }?.let { connection(SyncTarget.WEBDAV, it.substringAfter("://").trimEnd('/'), engine.webDav.getUsername()) },
                engine.github.getRepoName()?.takeIf { it.isNotBlank() }?.let { connection(SyncTarget.GITHUB, "${engine.github.getRepoOwner()}/$it", engine.github.getRepoOwner()) }
            )
        }
        connections.value = next.map { item -> known[item.target]?.let { item.copy(isRunning = it.isRunning, trouble = it.trouble) } ?: item }
    }

    private fun connection(target: SyncTarget, title: String, username: String?) =
        SyncConnection(target, title, username.orEmpty(), store(target).getLastSyncTime(), store(target).isAutoSyncEnabled())

    private fun store(target: SyncTarget): SyncTargetStore = if (target == SyncTarget.WEBDAV) engine.webDav else engine.github

    private fun Throwable.trouble(): SyncTrouble = when ((this as? SyncFailure)?.problem) {
        SyncProblem.SIGN_IN_FAILED, SyncProblem.NOT_CONFIGURED -> SyncTrouble.SIGN_IN_FAILED
        SyncProblem.ACCESS_DENIED -> SyncTrouble.ACCESS_DENIED
        SyncProblem.NOT_FOUND -> SyncTrouble.NOT_FOUND
        SyncProblem.OFFLINE -> SyncTrouble.OFFLINE
        SyncProblem.RATE_LIMITED -> SyncTrouble.RATE_LIMITED
        SyncProblem.OLD_FORMAT -> SyncTrouble.OLD_FORMAT
        SyncProblem.BUSY, SyncProblem.UNKNOWN, null -> SyncTrouble.UNKNOWN
    }

    private companion object {
        const val LAUNCH_DELAY_MS = 3_000L
        const val EDIT_QUIET_MS = 30_000L
        const val MAX_RETRIES = 2
        const val STALE_AFTER_MS = 10 * 60_000L
        const val DEFAULT_HISTORY_MINUTES = 10
    }
}
