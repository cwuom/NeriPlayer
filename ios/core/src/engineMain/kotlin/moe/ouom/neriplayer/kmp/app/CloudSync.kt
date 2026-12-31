package moe.ouom.neriplayer.kmp.app

import java.io.IOException
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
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
enum class SyncTrouble { SIGN_IN_FAILED, PUBLIC_REPOSITORY, ACCESS_DENIED, NOT_FOUND, OFFLINE, RATE_LIMITED, OLD_FORMAT, STILL_CHANGING, UNKNOWN }

data class SyncConnection(
    val target: SyncTarget,
    /** 服务器地址或仓库名 */
    val title: String,
    val username: String,
    /** WebDAV 上放同步文件的目录，同一个账号的两个目录是两份数据 */
    val folder: String,
    /** 0 表示还没同步过 */
    val lastSyncedAt: Long,
    val isAutomatic: Boolean,
    /** 换手机以后可能只剩地址，令牌或密码要重新填 */
    val hasLogin: Boolean = true,
    val isRunning: Boolean = false,
    val trouble: SyncTrouble? = null
)

/** 自动同步现在能做到什么程度，手动同步不受影响 */
enum class SyncPace {
    /** 该同步的时候都同步 */
    FULL,
    /** 省电：只在打开、回到应用和切到后台时同步 */
    SPARING,
    /** 用户只让用 Wi-Fi，现在不是 */
    PAUSED
}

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
    private val syncTarget: suspend SyncEngine.(SyncTarget, isRequested: Boolean) -> Result<SyncResult> = { target, isRequested ->
        if (target == SyncTarget.WEBDAV) syncWebDav(isRequested) else syncGitHub(isRequested)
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

    /** 服务器说账号不对的。自动同步不再拿它去试，用户重新连接、自己点了同步或者重启应用才再试 */
    @Volatile
    private var rejected = emptySet<SyncTarget>()

    /** 这一轮同步期间用户动过的自动同步开关。读写开关都要拿着 [switches]，不然收尾时会盖掉用户刚点的 */
    private var switched = emptyMap<SyncTarget, Boolean>()
    private val switches = Mutex()

    /** 界面上正在等的那次连接，取消以后是空的 */
    @Volatile
    private var connecting: Job? = null

    /** 刚连上、那次连接还没收尾的，不列出来也不同步，取消了就要去掉。本来就连着、只是换了登录的不在里面。往里加要拿着 [lock] */
    private val unsettled = MutableStateFlow(emptyMap<SyncTarget, Any>())

    /** 刚导入了设置，还能撤销。撤销换得回连接，换不回已经和云端合并的歌单，这一阵先不自己同步 */
    @Volatile
    private var isHeld = false

    fun hold(on: Boolean) {
        isHeld = on
        if (!on) scope.launch { syncEdits() }
    }

    @Volatile
    private var pace = SyncPace.FULL

    /** 少同步的这一阵听过几首。听歌不算改动，要另外记着，每个目标带走到第几首也分开记，没传成的还欠着 */
    private val heldPlays = MutableStateFlow(0L)
    private var handledPlays = emptyMap<SyncTarget, Long>()

    /** 停过或者少同步过以后恢复，把这一阵攒下的补上 */
    fun changePace(value: SyncPace) {
        val before = pace
        pace = value
        if (value != SyncPace.FULL || before == SyncPace.FULL) return
        if (before == SyncPace.PAUSED) syncIfStale()
        scope.launch { syncEdits() }
    }

    val currentConnections: List<SyncConnection> get() = connections.value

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
                if (pace == SyncPace.FULL && context.edits.value != attemptedEdits) syncEdits()
            }
        }
    }

    /** 听到新的一首时，离上次同步至少过这么久才再传一次；0 是每首都传 */
    var historyIntervalMinutes: Int = DEFAULT_HISTORY_MINUTES

    /** 又听了一首。正在同步时不排队，不然网慢时会越攒越多 */
    internal fun syncHistory() {
        if (pace != SyncPace.FULL) {
            heldPlays.update { it + 1 }
            return
        }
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
        if (owesUpload()) runAutomatic(onlyOwed = true)
    }

    private fun owesUpload(): Boolean = connections.value.any {
        it.runsItself && ((handledEdits[it.target] ?: 0L) != context.edits.value || (handledPlays[it.target] ?: 0L) != heldPlays.value)
    }

    private val SyncConnection.runsItself: Boolean get() = isAutomatic && target !in rejected

    /** 成功返回 null。地址、账号先向服务器确认过才保存，接着马上同步一次 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun connectWebDav(address: String, folder: String, username: String, password: String): SyncTrouble? =
        connect(SyncTarget.WEBDAV) { commit -> connectWebDav(address, folder, username, password, commit) }

    /** [repository] 不存在时会新建一个私有仓库；已经有了而且是公开的，要 [allowsPublic] 才用它 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun connectGitHub(token: String, repository: String, allowsPublic: Boolean): SyncTrouble? =
        connect(SyncTarget.GITHUB) { commit -> connectGitHub(token.trim(), repository.trim(), allowsPublic, commit) }

    /** 还在等服务器回答时点了取消，这次就不算 */
    fun stopConnecting() {
        connecting?.cancel()
        connecting = null
    }

    private suspend fun connect(target: SyncTarget, action: suspend SyncEngine.(commit: suspend (() -> Unit) -> Unit) -> Result<Unit>): SyncTrouble? = guarded {
        val attempt = Any()
        // 单独起一个任务，界面上的取消才停得下它
        val work = scope.async(Dispatchers.Default) {
            // 只有存的时候要排队。等服务器可能要很久，取消了再连、同步别的都不该跟着等
            engine.action { save ->
                lock.withLock {
                    // 上一次取消了还没来得及去掉的，不算本来就连着
                    val isNew = target in unsettled.value || !isStored(target)
                    save()
                    if (isNew) unsettled.update { it + (target to attempt) }
                    // 换上了新的登录，之前那个被拒绝过不算数。要在放开锁之前，后面用新登录再被拒绝的不能一起抹掉
                    rejected = rejected - target
                }
            }.exceptionOrNull()?.trouble()
        }
        connecting = work
        var isStopped = false
        val trouble = try {
            work.await()
        } finally {
            // 等的人自己走了和点了取消一样
            val isAbandoned = !currentCoroutineContext().isActive
            withContext(NonCancellable) {
                work.cancelAndJoin()
                // 存好以后、开始同步之前点的取消也算，刚连上的要去掉，不然过一会儿它自己就同步了
                isStopped = isAbandoned || connecting !== work
                if (isStopped) clear(target, attempt) else {
                    unsettled.update { if (it[target] === attempt) it - target else it }
                    connecting = null
                }
                refresh()
            }
        }
        if (isStopped) throw CancellationException("connecting was stopped")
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
                handledPlays = handledPlays - target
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
        val before = savedTargets()
        try {
            withContext(Dispatchers.Default) { change() }
        } catch (error: IOException) {
            throw NeriException(ErrorKind.STORAGE, "sync target: ${error.message}", error)
        } finally {
            withContext(NonCancellable) {
                // 换上的是新的登录，之前那个被拒绝过不算数。没有动过的不会因此就好了
                val now = savedTargets()
                val replaced = setOfNotNull(SyncTarget.GITHUB.takeIf { now.github != before.github }, SyncTarget.WEBDAV.takeIf { now.webDav != before.webDav })
                rejected = rejected - replaced
                refresh()
                replaced.forEach { target -> mark(target) { it.copy(trouble = null) } }
            }
        }
    }

    /** 只断开这台设备，云端的数据留着 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun disconnect(target: SyncTarget) = guarded { clear(target) }

    /** 给了 [attempt] 就只去掉那次连接存下的。它收尾之前可能又连了一次，后来存的不能动 */
    private suspend fun clear(target: SyncTarget, attempt: Any? = null) {
        fun isWanted() = attempt == null || unsettled.value[target] === attempt
        if (!isWanted()) return
        changeTargets {
            if (!isWanted()) return@changeTargets
            when (target) {
                SyncTarget.WEBDAV -> engine.webDav.clear()
                SyncTarget.GITHUB -> engine.github.clear()
            }
            // 下次连上的可能是另一个地方，那里什么都还没有
            handledEdits = handledEdits - target
            handledPlays = handledPlays - target
            rejected = rejected - target
            unsettled.update { it - target }
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setAutomatic(target: SyncTarget, enabled: Boolean) = guarded {
        withContext(Dispatchers.Default) {
            switches.withLock {
                store(target).setAutoSyncEnabled(enabled)
                switched = switched + (target to enabled)
            }
        }
        refresh()
    }

    /** 恢复来的仓库是公开的，用户看过提醒仍然要用。[title] 是当时问的那个，中间换过的不算 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun usePublicRepository(title: String) = guarded {
        withContext(Dispatchers.Default) { engine.github.vet(title.substringBefore('/'), title.substringAfter('/')) }
        run(SyncTarget.GITHUB)
    }

    /** 立即同步；正在同步时排在后面 */
    @Throws(CancellationException::class)
    suspend fun run(target: SyncTarget) {
        lock.withLock { runLocked(target, isRequested = true) }
    }

    private suspend fun runLocked(target: SyncTarget, isRequested: Boolean) {
        // 刚连上还没收尾的先不碰，用户可能已经点了取消，只是还没轮到去掉它
        if (target in unsettled.value || connections.value.none { it.target == target }) return
        lastAttemptAt = context.now()
        // 同步期间的新改动不一定带得走，只认开始之前的
        val edits = context.edits.value
        val plays = heldPlays.value
        val wasAutomatic = switches.withLock {
            switched = switched - target
            store(target).isAutoSyncEnabled()
        }
        // 刚关掉、界面上的名单还没跟上的，也不能再自己去同步
        if (!isRequested && !wasAutomatic) return
        mark(target) { it.copy(isRunning = true, trouble = null) }
        var trouble: SyncTrouble? = null
        try {
            val result = attempt(target, isRequested)
            val failure = result.exceptionOrNull()
            trouble = failure?.trouble()
            // 断网、限流这些说明不了登录好了没有
            if ((failure as? SyncFailure)?.problem == SyncProblem.SIGN_IN_FAILED) rejected = rejected + target else if (failure == null) rejected = rejected - target
            val synced = result.getOrNull() ?: return
            when {
                synced.messageKind == SyncResultMessage.LOCAL_CHANGES_PENDING -> if (isRequested) trouble = SyncTrouble.STILL_CHANGING
                synced.success -> {
                    handledEdits = handledEdits + (target to edits)
                    handledPlays = handledPlays + (target to plays)
                }
            }
        } finally {
            // GitHub 的令牌失效时底下会把自动同步关掉。那不是用户关的，换回来；[rejected] 里有它，这一阵本来就不会自己去试
            withContext(NonCancellable) {
                switches.withLock { runCatching { store(target).setAutoSyncEnabled(switched[target] ?: wasAutomatic) } }
            }
            val syncedAt = runCatching { store(target).getLastSyncTime() }.getOrNull()
            val isAutomatic = runCatching { store(target).isAutoSyncEnabled() }.getOrNull()
            mark(target) { it.copy(isRunning = false, trouble = trouble, lastSyncedAt = syncedAt ?: it.lastSyncedAt, isAutomatic = isAutomatic ?: it.isAutomatic) }
        }
    }

    /** 自动同步没有人接异常，存储满了、数据库读不出来也只能变成一条提示 */
    private suspend fun attempt(target: SyncTarget, isRequested: Boolean): Result<SyncResult> {
        val before = context.revision.value
        val result = syncUntilCaughtUp(target, isRequested)
        // 歌单写好以后才出的错，后面的统计没写成，内存里的名单照样要跟上
        if (result.isFailure && context.revision.value == before) return result
        return try {
            onApplied()
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (result.isFailure) result else Result.failure(error)
        }
    }

    private suspend fun syncUntilCaughtUp(target: SyncTarget, isRequested: Boolean): Result<SyncResult> = try {
        var result = sync(target, isRequested)
        // 同步期间用户又改了歌单，这次的结果没有写回来，马上再来一次。用户自己点的，里面已经补过几轮，再来一次还不行就把原因说出来
        var retries = if (isRequested) 1 else MAX_RETRIES
        while (result.getOrNull()?.messageKind == SyncResultMessage.LOCAL_CHANGES_PENDING && retries-- > 0) {
            // 同步到一半被关掉，或者离开了 Wi-Fi 的，不再把后来的改动传上去
            if (!isRequested && (pace == SyncPace.PAUSED || !switches.withLock { store(target).isAutoSyncEnabled() })) break
            result = sync(target, isRequested)
        }
        result
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private suspend fun sync(target: SyncTarget, isRequested: Boolean): Result<SyncResult> =
        withContext(Dispatchers.Default) { engine.syncTarget(target, isRequested) }

    // 进入后台时等上一轮结束再判断是否还要补传
    private suspend fun runAutomatic(onlyOwed: Boolean = false) = lock.withLock {
        if (isHeld || pace == SyncPace.PAUSED || onlyOwed && !owesUpload()) return@withLock
        attemptedEdits = context.edits.value
        for (connection in connections.value.filter { it.runsItself }) {
            // 这一轮里可能刚被关掉，也可能刚离开 Wi-Fi
            if (pace != SyncPace.PAUSED && connections.value.any { it.target == connection.target && it.isAutomatic }) runLocked(connection.target, isRequested = false)
        }
    }

    private fun mark(target: SyncTarget, change: (SyncConnection) -> SyncConnection) =
        connections.update { list -> list.map { if (it.target == target) change(it) else it } }

    internal suspend fun refresh() {
        val next = withContext(Dispatchers.Default) {
            listOfNotNull(
                engine.webDav.getServerUrl()?.takeIf { it.isNotBlank() }?.let { connection(SyncTarget.WEBDAV, it.substringAfter("://").trimEnd('/'), engine.webDav.getUsername()) },
                engine.github.getRepoName()?.takeIf { it.isNotBlank() }?.let { connection(SyncTarget.GITHUB, "${engine.github.getRepoOwner()}/$it", engine.github.getRepoOwner()) }
            )
        }
        // 读设置的工夫同步可能刚结束，在不在同步要看这一刻的
        connections.update { list ->
            val known = list.associateBy { it.target }
            next.filter { it.target !in unsettled.value }.map { item -> known[item.target]?.let { item.copy(isRunning = it.isRunning, trouble = it.trouble) } ?: item }
        }
    }

    private fun connection(target: SyncTarget, title: String, username: String?) =
        SyncConnection(
            target, title, username.orEmpty(), if (target == SyncTarget.WEBDAV) engine.webDav.getBasePath() else "",
            store(target).getLastSyncTime(), store(target).isAutoSyncEnabled(),
            hasLogin = !(if (target == SyncTarget.WEBDAV) engine.webDav.getPassword() else engine.github.getToken()).isNullOrBlank()
        )

    private fun isStored(target: SyncTarget): Boolean =
        !(if (target == SyncTarget.WEBDAV) engine.webDav.getServerUrl() else engine.github.getRepoName()).isNullOrBlank()

    /** 这台设备和现在连着的哪个云端对过一次了 */
    internal val hasSynced: Boolean get() = SyncTarget.entries.any { isStored(it) && store(it).getLastSyncTime() > 0L }

    private fun store(target: SyncTarget): SyncTargetStore = if (target == SyncTarget.WEBDAV) engine.webDav else engine.github

    private fun Throwable.trouble(): SyncTrouble = when ((this as? SyncFailure)?.problem) {
        SyncProblem.SIGN_IN_FAILED, SyncProblem.NOT_CONFIGURED -> SyncTrouble.SIGN_IN_FAILED
        SyncProblem.PUBLIC_REPOSITORY -> SyncTrouble.PUBLIC_REPOSITORY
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
