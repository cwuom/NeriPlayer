package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.coroutines.runCatchingNonCancellation
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.editing.ApplySyncedSongs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncRuntimeState
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceOutcome
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.platform.bilibili.favorite.BiliFavoriteFolderSourceFetcher
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistSourceFetcher
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceFetchResult
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

interface PlaylistSourceRemoteGateway {
    fun hasLogin(type: PlaylistSyncSourceType): Boolean
    suspend fun fetchSource(
        source: PlaylistSyncSource,
        forceRefresh: Boolean
    ): PlaylistSourceFetchResult

    /** 来源里现在有哪些歌，只用来核对要删的；没问到或列不全时是 null */
    suspend fun listMembers(source: PlaylistSyncSource): List<SongItem>?

    suspend fun loadCandidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate>
}

class DefaultPlaylistSourceRemoteGateway(
    private val neteaseFetcher: NeteasePlaylistSourceFetcher,
    private val biliFetcher: BiliFavoriteFolderSourceFetcher
) : PlaylistSourceRemoteGateway {
    override fun hasLogin(type: PlaylistSyncSourceType): Boolean = when (type) {
        PlaylistSyncSourceType.NETEASE_PLAYLIST -> neteaseFetcher.hasLogin()
        PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> biliFetcher.hasLogin()
    }

    override suspend fun fetchSource(
        source: PlaylistSyncSource,
        forceRefresh: Boolean
    ): PlaylistSourceFetchResult = when (source.sourceType) {
        PlaylistSyncSourceType.NETEASE_PLAYLIST -> neteaseFetcher.fetchPlaylist(
            playlistId = source.remoteId,
            previousSignature = source.lastSnapshotSignature,
            forceRefresh = forceRefresh
        )
        PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> biliFetcher.fetchFolder(
            mediaId = source.remoteId,
            previousSignature = source.lastSnapshotSignature,
            forceRefresh = forceRefresh
        )
    }

    override suspend fun listMembers(source: PlaylistSyncSource): List<SongItem>? = when (source.sourceType) {
        PlaylistSyncSourceType.NETEASE_PLAYLIST -> neteaseFetcher.listMembers(source.remoteId)
        PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> biliFetcher.listMembers(source.remoteId)
    }

    override suspend fun loadCandidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate> =
        when (type) {
            PlaylistSyncSourceType.NETEASE_PLAYLIST -> neteaseFetcher.loadUserPlaylistCandidates()
            PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> biliFetcher.loadUserFavoriteFolderCandidates()
        }
}

interface PlaylistSourceTargetStore {
    suspend fun awaitInitialized(): Boolean
    fun findPlaylist(playlistId: Long): LocalPlaylist?
    fun allPlaylistIds(): Set<Long>
    fun observePlaylistIds(): Flow<Set<Long>>

    /** 从这个歌单移除过的歌当时用的成员标识 */
    fun removedMembershipTokens(playlistId: Long): Set<SyncCausalToken>
    suspend fun <T> commitSyncedPlaylistUpdate(
        playlistId: Long,
        block: suspend (currentPlaylist: LocalPlaylist?, applySongs: ApplySyncedSongs) -> T
    ): T
}

class LocalPlaylistRepositorySourceTargetStore(
    private val repository: () -> LocalPlaylistRepository
) : PlaylistSourceTargetStore {
    override suspend fun awaitInitialized(): Boolean = repository().awaitInitialized()

    override fun findPlaylist(playlistId: Long): LocalPlaylist? =
        repository().playlists.value.firstOrNull { it.id == playlistId }

    override fun allPlaylistIds(): Set<Long> =
        repository().playlists.value.mapTo(HashSet()) { it.id }

    override fun observePlaylistIds(): Flow<Set<Long>> = repository().playlists
        .map { playlists -> playlists.mapTo(HashSet()) { it.id } }
        .distinctUntilChanged()

    override fun removedMembershipTokens(playlistId: Long): Set<SyncCausalToken> =
        repository().membership.removedMembershipTokens(playlistId)

    override suspend fun <T> commitSyncedPlaylistUpdate(
        playlistId: Long,
        block: suspend (currentPlaylist: LocalPlaylist?, applySongs: ApplySyncedSongs) -> T
    ): T = repository().commitSyncedPlaylistUpdate(playlistId, block)
}

class PlaylistSourceSyncManager internal constructor(
    private val scope: CoroutineScope,
    private val syncRepo: PlaylistSourceSyncRepository,
    private val targetStore: PlaylistSourceTargetStore,
    private val remoteGateway: PlaylistSourceRemoteGateway,
    private val scheduler: PlaylistSourceSyncScheduler,
    private val isOffline: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        syncRepo: PlaylistSourceSyncRepository,
        localPlaylistRepo: () -> LocalPlaylistRepository,
        neteaseFetcher: NeteasePlaylistSourceFetcher,
        biliFetcher: BiliFavoriteFolderSourceFetcher,
        isOffline: () -> Boolean = { false }
    ) : this(
        scope = scope,
        syncRepo = syncRepo,
        targetStore = LocalPlaylistRepositorySourceTargetStore(localPlaylistRepo),
        remoteGateway = DefaultPlaylistSourceRemoteGateway(neteaseFetcher, biliFetcher),
        scheduler = WorkManagerPlaylistSourceSyncScheduler(context),
        isOffline = isOffline
    )

    private val playlistMutexes = ConcurrentHashMap<Long, Mutex>()
    private val configStateMutexes = ConcurrentHashMap<Long, Mutex>()
    private val biliSemaphore = Semaphore(1)
    private val neteaseSemaphore = Semaphore(2)
    private val scheduleMutex = Mutex()
    private val lastAutoAttemptMs = ConcurrentHashMap<Long, Long>()

    private val _runtimeStates = MutableStateFlow<Map<Long, PlaylistSourceSyncRuntimeState>>(emptyMap())
    val runtimeStates: StateFlow<Map<Long, PlaylistSourceSyncRuntimeState>> = _runtimeStates.asStateFlow()

    fun observeConfigs(): Flow<List<PlaylistSyncConfig>> = syncRepo.observeConfigs()

    fun observeConfig(playlistId: Long): Flow<PlaylistSyncConfig?> = syncRepo.observeConfig(playlistId)

    fun hasLogin(type: PlaylistSyncSourceType): Boolean = remoteGateway.hasLogin(type)

    suspend fun loadCandidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate> =
        remoteGateway.loadCandidates(type)

    /** 查不清还有没有歌单要自动同步时不动已有的后台任务 */
    suspend fun refreshPeriodicSchedule() = scheduleMutex.withLock {
        runCatchingNonCancellation {
            if (targetStore.awaitInitialized()) {
                scheduler.updatePeriodicSchedule(syncRepo.hasAnyAutoSyncEnabled(targetStore.allPlaylistIds()))
            }
        }.onFailure { error -> NPLogger.w(TAG, "Failed to refresh periodic source sync schedule", error) }
        Unit
    }

    /** 歌单被删掉或撤销删除时，后台任务跟着停掉或恢复 */
    suspend fun keepPeriodicScheduleUpdated() {
        runCatchingNonCancellation { targetStore.observePlaylistIds().collect { refreshPeriodicSchedule() } }
            .onFailure { error -> NPLogger.w(TAG, "Failed to follow playlist changes for periodic source sync", error) }
    }

    /** 用户点下的操作在应用范围里做完，面板关掉只是不再等结果 */
    private suspend fun <T> runDetached(block: suspend CoroutineScope.() -> T): T =
        scope.async(Dispatchers.IO, block = block).await()

    suspend fun saveConfigAndSync(
        playlistId: Long,
        autoSyncEnabled: Boolean,
        candidates: List<PlaylistSyncSourceCandidate>,
        shownSourceKeys: Set<String>? = null,
        triggerImmediateSync: Boolean = true
    ): PlaylistSourceSyncResult? = runDetached {
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        val saved = stateMutex.withLock {
            syncRepo.saveConfigAndSources(
                playlistId = playlistId,
                autoSyncEnabled = autoSyncEnabled,
                candidates = candidates,
                shownSourceKeys = shownSourceKeys,
                now = clock()
            )
        }
        refreshPeriodicSchedule()
        if (saved == null || !triggerImmediateSync) {
            null
        } else {
            syncPlaylistInternal(
                playlistId = playlistId,
                forceRefresh = false,
                respectCooldown = false,
                cooldownMs = ENTER_PLAYLIST_COOLDOWN_MS,
                roundCache = null,
                waitIfBusy = true
            )
        }
    }

    suspend fun setAutoSyncEnabled(playlistId: Long, enabled: Boolean) = runDetached {
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        stateMutex.withLock {
            syncRepo.setAutoSyncEnabled(playlistId, enabled, now = clock())
        }
        refreshPeriodicSchedule()
    }

    suspend fun setSourceEnabled(playlistId: Long, sourceKey: String, enabled: Boolean) = runDetached {
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        stateMutex.withLock {
            syncRepo.setSourceEnabled(playlistId, sourceKey, enabled, now = clock())
        }
        refreshPeriodicSchedule()
    }

    /** 返回移除了多少首歌；要一并移除歌曲但本地歌单读不出来时返回 null，什么都不改 */
    suspend fun removeSource(
        playlistId: Long,
        sourceKey: String,
        removeExclusiveSongs: Boolean
    ): Int? = runDetached {
        if (removeExclusiveSongs && !targetStore.awaitInitialized()) return@runDetached null
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        val removedSongsCount = if (removeExclusiveSongs) {
            // 与同步提交保持一致的锁顺序（歌单提交锁 -> 配置状态锁），并先删歌再删来源，避免中途失败丢失待删依据
            targetStore.commitSyncedPlaylistUpdate(playlistId) { currentPlaylist, applySongs ->
                stateMutex.withLock {
                    val songs = currentPlaylist?.songs.orEmpty()
                    val exclusiveKeys = syncRepo.getExclusiveSyncedKeys(playlistId, sourceKey, songs)
                    val toRemove = songs.filter { it.stableKey() in exclusiveKeys }
                    val removed = if (toRemove.isNotEmpty()) applySongs(emptyList(), toRemove) {}.second else 0
                    syncRepo.removeSource(playlistId, sourceKey, now = clock())
                    removed
                }
            }
        } else {
            stateMutex.withLock { syncRepo.removeSource(playlistId, sourceKey, now = clock()) }
            0
        }
        refreshPeriodicSchedule()
        removedSongsCount
    }

    fun onPlatformAuthChanged(type: PlaylistSyncSourceType) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                syncRepo.resetAuthErrorsForType(type)
            }.onFailure { error ->
                if (error is CancellationException) throw error
                NPLogger.w(TAG, "Failed to reset auth errors for $type", error)
            }
        }
    }

    fun requestForegroundAutoSync() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                syncAllAutoEnabled(
                    reason = "foreground",
                    cooldownMs = FOREGROUND_COOLDOWN_MS
                )
            }.onFailure { error ->
                if (error is CancellationException) throw error
                NPLogger.w(TAG, "Foreground playlist source sync failed", error)
            }
        }
    }

    fun requestPlaylistEnterAutoSync(playlistId: Long) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val config = syncRepo.getConfig(playlistId) ?: return@launch
                if (!config.autoSyncEnabled || config.enabledSources.isEmpty()) return@launch
                syncPlaylistInternal(
                    playlistId = playlistId,
                    forceRefresh = false,
                    respectCooldown = true,
                    cooldownMs = ENTER_PLAYLIST_COOLDOWN_MS,
                    roundCache = null,
                    requireAutoSyncEnabled = true
                )
            }.onFailure { error ->
                if (error is CancellationException) throw error
                NPLogger.w(TAG, "Enter playlist auto sync failed: playlistId=$playlistId", error)
            }
        }
    }

    /**
     * 后台定时同步；返回 false 表示有来源因为网络没拉到，值得过一会儿再试
     *
     * [isRetry] 时只拉这一轮没连上和还没轮到的来源，拉好的和被拒绝的不再请求一遍；多久后重试由系统排，不受冷却限制
     */
    suspend fun runPeriodicSync(isRetry: Boolean): Boolean =
        syncAllAutoEnabled(reason = if (isRetry) "periodic retry" else "periodic", isRetry = isRetry).none { result ->
            result.sourceOutcomes.any { it.status == PlaylistSyncSourceStatus.NETWORK_ERROR }
        }

    suspend fun syncAllAutoEnabled(
        reason: String,
        forceRefresh: Boolean = false,
        cooldownMs: Long = FOREGROUND_COOLDOWN_MS,
        isRetry: Boolean = false
    ): List<PlaylistSourceSyncResult> = withContext(Dispatchers.IO) {
        if (isOffline()) return@withContext emptyList()
        if (!targetStore.awaitInitialized()) return@withContext emptyList()
        val existingIds = targetStore.allPlaylistIds()
        val configs = syncRepo.getConfigs().filter { config ->
            config.playlistId in existingIds && config.autoSyncEnabled && config.sourcesToSync(isRetry).isNotEmpty()
        }
        if (configs.isEmpty()) return@withContext emptyList()
        NPLogger.d(TAG, "Start multi-playlist source sync: reason=$reason, playlists=${configs.size}")
        val roundCache = ConcurrentHashMap<String, PlaylistSourceFetchResult>()
        configs.map { config ->
            syncPlaylistInternal(
                playlistId = config.playlistId,
                forceRefresh = forceRefresh,
                respectCooldown = !forceRefresh && !isRetry,
                cooldownMs = cooldownMs,
                roundCache = roundCache,
                requireAutoSyncEnabled = true,
                isRetry = isRetry
            )
        }
    }

    private fun PlaylistSyncConfig.sourcesToSync(isRetry: Boolean): List<PlaylistSyncSource> =
        if (isRetry && triedThisRound(clock())) enabledSources.filter { it.lastStatus in WORTH_RETRYING } else enabledSources

    suspend fun syncPlaylist(
        playlistId: Long,
        forceRefresh: Boolean = true,
        respectCooldown: Boolean = false,
        cooldownMs: Long = ENTER_PLAYLIST_COOLDOWN_MS
    ): PlaylistSourceSyncResult = runDetached {
        syncPlaylistInternal(
            playlistId = playlistId,
            forceRefresh = forceRefresh,
            respectCooldown = respectCooldown,
            cooldownMs = cooldownMs,
            roundCache = null
        )
    }

    private suspend fun syncPlaylistInternal(
        playlistId: Long,
        forceRefresh: Boolean,
        respectCooldown: Boolean,
        cooldownMs: Long,
        roundCache: ConcurrentHashMap<String, PlaylistSourceFetchResult>?,
        waitIfBusy: Boolean = false,
        requireAutoSyncEnabled: Boolean = false,
        isRetry: Boolean = false
    ): PlaylistSourceSyncResult {
        if (isOffline()) {
            return PlaylistSourceSyncResult(
                playlistId = playlistId,
                skippedBecauseOffline = true,
                completedAt = clock()
            )
        }
        val mutex = playlistMutexes.computeIfAbsent(playlistId) { Mutex() }
        if (waitIfBusy) {
            mutex.lock()
        } else if (!mutex.tryLock()) {
            return PlaylistSourceSyncResult(
                playlistId = playlistId,
                skippedBecauseBusy = true,
                completedAt = clock()
            )
        }
        try {
            val now = clock()
            if (respectCooldown && isWithinCooldown(playlistId, now, cooldownMs)) {
                return PlaylistSourceSyncResult(
                    playlistId = playlistId,
                    skippedBecauseCooldown = true,
                    completedAt = now
                )
            }
            if (!targetStore.awaitInitialized()) {
                return PlaylistSourceSyncResult(playlistId = playlistId, playlistUnavailable = true, completedAt = now)
            }
            val playlist = targetStore.findPlaylist(playlistId)
                ?: return PlaylistSourceSyncResult(playlistId = playlistId, playlistUnavailable = true, completedAt = now)
            val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
            val (config, interruptedSourceKeys) = stateMutex.withLock {
                syncRepo.getConfig(playlistId) to syncRepo.getInterruptedSourceKeys(playlistId)
            }
            val enabledSources = config?.sourcesToSync(isRetry).orEmpty()
            if (config == null || enabledSources.isEmpty() || (requireAutoSyncEnabled && !config.autoSyncEnabled)) {
                return PlaylistSourceSyncResult(playlistId = playlistId, unchanged = true, completedAt = now)
            }

            if (respectCooldown || isRetry) lastAutoAttemptMs[playlistId] = now
            publishSyncing(playlistId, true)
            val result = executePlaylistSync(
                playlist = playlist,
                enabledSources = enabledSources,
                interruptedSourceKeys = interruptedSourceKeys,
                forceRefresh = forceRefresh,
                roundCache = roundCache,
                requireAutoSyncEnabled = requireAutoSyncEnabled
            )
            publishCompleted(playlistId, result)
            return result
        } finally {
            if (_runtimeStates.value[playlistId]?.syncing == true) {
                publishSyncing(playlistId, false)
            }
            mutex.unlock()
        }
    }

    private suspend fun executePlaylistSync(
        playlist: LocalPlaylist,
        enabledSources: List<PlaylistSyncSource>,
        interruptedSourceKeys: Set<String>,
        forceRefresh: Boolean,
        roundCache: ConcurrentHashMap<String, PlaylistSourceFetchResult>?,
        requireAutoSyncEnabled: Boolean = false
    ): PlaylistSourceSyncResult {
        val fetched = LinkedHashMap<String, PlaylistSourceFetchResult>(enabledSources.size)
        for (source in enabledSources) {
            // 上次加歌没有做完，来源没变化也要重新对一遍
            val interrupted = source.sourceKey in interruptedSourceKeys
            fetched[source.sourceKey] = fetchSourceWithThrottle(source, forceRefresh || interrupted, roundCache)
        }
        val snapshots = confirmSourceRemovals(fetched, syncRepo.getTrackKeysBySource(playlist.id)) { sourceKey ->
            listMembersWithThrottle(enabledSources.first { it.sourceKey == sourceKey })
        }

        // 在歌单提交锁 + 配置状态锁 + NonCancellable 下读取最新歌单曲目、计算归属并原子提交，
        // 避免并发手动加歌被夺取托管权，也防止面板关闭取消导致歌曲与托管关系分裂
        val stateMutex = configStateMutexes.computeIfAbsent(playlist.id) { Mutex() }
        val requestedSignatures = enabledSources.associate { it.sourceKey to it.lastSnapshotSignature }
        return withContext(NonCancellable) {
            targetStore.commitSyncedPlaylistUpdate(playlist.id) { latestPlaylist, applySongs ->
                if (latestPlaylist == null) {
                    return@commitSyncedPlaylistUpdate PlaylistSourceSyncResult(
                        playlistId = playlist.id,
                        playlistUnavailable = true,
                        completedAt = clock()
                    )
                }
                stateMutex.withLock {
                    val latestConfig = syncRepo.getConfig(playlist.id)
                        ?: return@withLock PlaylistSourceSyncResult(
                            playlistId = playlist.id,
                            unchanged = true,
                            completedAt = clock()
                        )
                    if (requireAutoSyncEnabled && !latestConfig.autoSyncEnabled) {
                        return@withLock PlaylistSourceSyncResult(
                            playlistId = playlist.id,
                            unchanged = true,
                            completedAt = clock()
                        )
                    }
                    // 拉取期间解绑又重新绑定的来源从头算起，不能用旧绑定的结果
                    val activeSources = latestConfig.enabledSources.filter {
                        it.sourceKey in snapshots && it.lastSnapshotSignature == requestedSignatures[it.sourceKey]
                    }
                    if (activeSources.isEmpty()) {
                        return@withLock PlaylistSourceSyncResult(
                            playlistId = playlist.id,
                            unchanged = true,
                            completedAt = clock()
                        )
                    }
                    val activeSourceKeys = activeSources.map { it.sourceKey }
                    val activeSnapshots = snapshots.filterKeys { it in activeSourceKeys }

                    val plan = computePlaylistSourceReconcilePlan(
                        currentSongs = latestPlaylist.songs,
                        enabledSourceKeys = activeSourceKeys,
                        snapshots = activeSnapshots,
                        previousTracksBySource = syncRepo.getTracksBySource(playlist.id, latestPlaylist.songs) {
                            targetStore.removedMembershipTokens(playlist.id)
                        }
                    )

                    val (addedCount, removedCount) = if (plan.hasPlaylistChanges) {
                        applySongs(plan.songsToAdd, plan.songsToRemove) { added ->
                            syncRepo.markTracksAdding(playlist.id, plan.nextTracksBySource, added)
                        }
                    } else {
                        0 to 0
                    }

                    val completedAt = clock()
                    val updatedSources = activeSources.map { source ->
                        source.withSnapshot(activeSnapshots.getValue(source.sourceKey), completedAt)
                    }
                    val outcomes = updatedSources.map { it.toOutcome() }
                    syncRepo.commitSyncOutcome(
                        playlistId = playlist.id,
                        updatedSources = updatedSources,
                        tracksBySource = plan.nextTracksBySource,
                        songs = targetStore.findPlaylist(playlist.id)?.songs.orEmpty(),
                        now = completedAt
                    )
                    NPLogger.i(
                        TAG,
                        "Synced playlist=${playlist.id}: added=$addedCount, removed=$removedCount, sources=${outcomes.size}, failures=${outcomes.count { it.status != PlaylistSyncSourceStatus.SUCCESS }}"
                    )
                    PlaylistSourceSyncResult(
                        playlistId = playlist.id,
                        addedCount = addedCount,
                        removedCount = removedCount,
                        unchanged = addedCount == 0 && removedCount == 0 && outcomes.all { it.status == PlaylistSyncSourceStatus.SUCCESS },
                        sourceOutcomes = outcomes,
                        completedAt = completedAt
                    )
                }
            }
        }
    }

    private suspend fun listMembersWithThrottle(source: PlaylistSyncSource): List<SongItem>? {
        if (!remoteGateway.hasLogin(source.sourceType)) return null
        return throttleOf(source).withPermit { remoteGateway.listMembers(source) }
    }

    private fun throttleOf(source: PlaylistSyncSource): Semaphore = when (source.sourceType) {
        PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> biliSemaphore
        PlaylistSyncSourceType.NETEASE_PLAYLIST -> neteaseSemaphore
    }

    private suspend fun fetchSourceWithThrottle(
        source: PlaylistSyncSource,
        forceRefresh: Boolean,
        roundCache: ConcurrentHashMap<String, PlaylistSourceFetchResult>?
    ): PlaylistSourceFetchResult {
        if (!forceRefresh && roundCache != null) {
            val cached = roundCache[source.sourceKey]
            if (cached is PlaylistSourceFetchResult.Updated) return cached
        }
        val fetched = throttleOf(source).withPermit {
            remoteGateway.fetchSource(source, forceRefresh)
        }
        if (roundCache != null && fetched is PlaylistSourceFetchResult.Updated) {
            roundCache[source.sourceKey] = fetched
        }
        return fetched
    }

    private fun isWithinCooldown(playlistId: Long, now: Long, cooldownMs: Long): Boolean {
        val last = lastAutoAttemptMs[playlistId] ?: return false
        return now - last in 0L until cooldownMs
    }

    private fun publishSyncing(playlistId: Long, syncing: Boolean) {
        _runtimeStates.update { map ->
            val current = map[playlistId] ?: PlaylistSourceSyncRuntimeState(playlistId)
            map + (playlistId to current.copy(syncing = syncing))
        }
    }

    private fun publishCompleted(playlistId: Long, result: PlaylistSourceSyncResult) {
        _runtimeStates.update { map ->
            map + (playlistId to PlaylistSourceSyncRuntimeState(playlistId, syncing = false, lastResult = result))
        }
    }

    companion object {
        private const val TAG = "PlaylistSourceSyncMgr"
        const val FOREGROUND_COOLDOWN_MS = 15L * 60L * 1000L
        const val ENTER_PLAYLIST_COOLDOWN_MS = 3L * 60L * 1000L
    }
}

/** 够一轮定时同步连同它的重试做完，又比两轮之间的间隔短 */
private const val RETRY_ROUND_MS = 3L * 60L * 60L * 1000L

/** 每同步一次都会更新配置的时间，成不成都算；中途停下时没轮到的歌单，时间和状态都还是更早一轮的 */
private fun PlaylistSyncConfig.triedThisRound(now: Long): Boolean = now - updatedAt in 0L until RETRY_ROUND_MS

/** 没连上的，和刚绑定还没同步过的。登录失效、来源没了、被限流的，马上再拉也是一样，留给下一个周期 */
private val WORTH_RETRYING = setOf(PlaylistSyncSourceStatus.NETWORK_ERROR, PlaylistSyncSourceStatus.IDLE)

private fun PlaylistSyncSource.withSnapshot(snapshot: PlaylistSourceFetchResult, now: Long): PlaylistSyncSource =
    when (snapshot) {
        is PlaylistSourceFetchResult.Updated -> copy(
            displayName = snapshot.displayName ?: displayName,
            coverUrl = snapshot.coverUrl ?: coverUrl,
            lastSyncedAt = now,
            lastSnapshotSignature = snapshot.snapshotSignature,
            lastTrackCount = snapshot.songs.size + snapshot.unavailableSongs.size,
            lastStatus = syncedStatus(snapshot.complete),
            lastErrorMessage = null
        )
        is PlaylistSourceFetchResult.Unchanged -> copy(
            displayName = snapshot.displayName ?: displayName,
            coverUrl = snapshot.coverUrl ?: coverUrl,
            lastSyncedAt = now,
            lastSnapshotSignature = snapshot.snapshotSignature,
            lastStatus = syncedStatus(snapshot.complete),
            lastErrorMessage = null
        )
        is PlaylistSourceFetchResult.Failed -> copy(
            lastStatus = snapshot.status,
            lastErrorMessage = snapshot.message
        )
    }

private fun syncedStatus(complete: Boolean): PlaylistSyncSourceStatus =
    if (complete) PlaylistSyncSourceStatus.SUCCESS else PlaylistSyncSourceStatus.INCOMPLETE

private fun PlaylistSyncSource.toOutcome() = PlaylistSyncSourceOutcome(
    sourceKey = sourceKey,
    displayName = displayName,
    sourceType = sourceType,
    status = lastStatus,
    trackCount = lastTrackCount,
    errorMessage = lastErrorMessage
)
