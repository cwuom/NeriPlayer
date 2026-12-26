package moe.ouom.neriplayer.data.local.playlist.sourcesync

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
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

interface PlaylistSourceRemoteGateway {
    fun hasLogin(type: PlaylistSyncSourceType): Boolean
    suspend fun fetchSource(
        source: PlaylistSyncSource,
        forceRefresh: Boolean,
        existingSongs: List<SongItem>
    ): PlaylistSourceFetchResult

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
        forceRefresh: Boolean,
        existingSongs: List<SongItem>
    ): PlaylistSourceFetchResult = when (source.sourceType) {
        PlaylistSyncSourceType.NETEASE_PLAYLIST -> {
            val existingNeteaseById = existingSongs
                .asSequence()
                .filter { it.isNeteaseSource() }
                .associateBy { it.id }
            neteaseFetcher.fetchPlaylist(
                playlistId = source.remoteId,
                previousSignature = source.lastSnapshotSignature,
                forceRefresh = forceRefresh,
                existingSongsById = existingNeteaseById
            )
        }
        PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> {
            biliFetcher.fetchFolder(
                mediaId = source.remoteId,
                previousSignature = source.lastSnapshotSignature,
                forceRefresh = forceRefresh
            )
        }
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
    suspend fun <T> commitSyncedPlaylistUpdate(
        playlistId: Long,
        block: suspend (
            currentPlaylist: LocalPlaylist?,
            applySongs: suspend (songsToAdd: List<SongItem>, songsToRemove: List<SongItem>) -> Pair<Int, Int>
        ) -> T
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

    override suspend fun <T> commitSyncedPlaylistUpdate(
        playlistId: Long,
        block: suspend (
            currentPlaylist: LocalPlaylist?,
            applySongs: suspend (songsToAdd: List<SongItem>, songsToRemove: List<SongItem>) -> Pair<Int, Int>
        ) -> T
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
    private val lastAutoAttemptMs = ConcurrentHashMap<Long, Long>()

    private val _runtimeStates = MutableStateFlow<Map<Long, PlaylistSourceSyncRuntimeState>>(emptyMap())
    val runtimeStates: StateFlow<Map<Long, PlaylistSourceSyncRuntimeState>> = _runtimeStates.asStateFlow()

    fun observeConfigs(): Flow<List<PlaylistSyncConfig>> = syncRepo.observeConfigs()

    fun observeConfig(playlistId: Long): Flow<PlaylistSyncConfig?> = syncRepo.observeConfig(playlistId)

    fun hasLogin(type: PlaylistSyncSourceType): Boolean = remoteGateway.hasLogin(type)

    suspend fun loadCandidates(type: PlaylistSyncSourceType): List<PlaylistSyncSourceCandidate> =
        remoteGateway.loadCandidates(type)

    suspend fun refreshPeriodicSchedule() {
        val shouldSchedule = runCatching { syncRepo.hasAnyAutoSyncEnabled() }.getOrDefault(false)
        scheduler.updatePeriodicSchedule(shouldSchedule)
    }

    suspend fun saveConfigAndSync(
        playlistId: Long,
        autoSyncEnabled: Boolean,
        candidates: List<PlaylistSyncSourceCandidate>,
        triggerImmediateSync: Boolean = true
    ): PlaylistSourceSyncResult? {
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        val saved = stateMutex.withLock {
            syncRepo.saveConfigAndSources(
                playlistId = playlistId,
                autoSyncEnabled = autoSyncEnabled,
                candidates = candidates,
                now = clock()
            )
        }
        refreshPeriodicSchedule()
        if (saved == null || !triggerImmediateSync) return null
        return syncPlaylistInternal(
            playlistId = playlistId,
            forceRefresh = false,
            respectCooldown = false,
            cooldownMs = ENTER_PLAYLIST_COOLDOWN_MS,
            roundCache = null,
            waitIfBusy = true
        )
    }

    suspend fun setAutoSyncEnabled(playlistId: Long, enabled: Boolean) {
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        stateMutex.withLock {
            syncRepo.setAutoSyncEnabled(playlistId, enabled, now = clock())
        }
        refreshPeriodicSchedule()
    }

    suspend fun setSourceEnabled(playlistId: Long, sourceKey: String, enabled: Boolean) {
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        stateMutex.withLock {
            syncRepo.setSourceEnabled(playlistId, sourceKey, enabled, now = clock())
        }
        refreshPeriodicSchedule()
    }

    suspend fun removeSource(
        playlistId: Long,
        sourceKey: String,
        removeExclusiveSongs: Boolean
    ): Int {
        val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
        val removedSongsCount = withContext(NonCancellable) {
            if (removeExclusiveSongs && targetStore.awaitInitialized()) {
                // 与同步提交保持一致的锁顺序（歌单提交锁 -> 配置状态锁），并先删歌再删来源，避免中途失败丢失待删托管依据
                targetStore.commitSyncedPlaylistUpdate(playlistId) { currentPlaylist, applySongs ->
                    stateMutex.withLock {
                        val exclusiveKeys = syncRepo.getExclusiveManagedKeysForSource(playlistId, sourceKey)
                        val removed = if (exclusiveKeys.isNotEmpty() && currentPlaylist != null) {
                            val toRemove = currentPlaylist.songs.filter { it.stableKey() in exclusiveKeys }
                            if (toRemove.isNotEmpty()) applySongs(emptyList(), toRemove).second else 0
                        } else {
                            0
                        }
                        syncRepo.removeSource(playlistId, sourceKey, now = clock())
                        removed
                    }
                }
            } else {
                stateMutex.withLock {
                    syncRepo.removeSource(playlistId, sourceKey, now = clock())
                    0
                }
            }
        }
        refreshPeriodicSchedule()
        return removedSongsCount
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
                syncPlaylist(
                    playlistId = playlistId,
                    forceRefresh = false,
                    respectCooldown = true,
                    cooldownMs = ENTER_PLAYLIST_COOLDOWN_MS
                )
            }.onFailure { error ->
                if (error is CancellationException) throw error
                NPLogger.w(TAG, "Enter playlist auto sync failed: playlistId=$playlistId", error)
            }
        }
    }

    suspend fun syncAllAutoEnabled(
        reason: String,
        forceRefresh: Boolean = false,
        cooldownMs: Long = FOREGROUND_COOLDOWN_MS
    ): List<PlaylistSourceSyncResult> = withContext(Dispatchers.IO) {
        if (isOffline()) return@withContext emptyList()
        if (!targetStore.awaitInitialized()) return@withContext emptyList()
        val existingIds = targetStore.allPlaylistIds()
        val configs = syncRepo.getConfigs().filter { config ->
            config.playlistId in existingIds && config.autoSyncEnabled && config.enabledSources.isNotEmpty()
        }
        if (configs.isEmpty()) return@withContext emptyList()
        NPLogger.d(TAG, "Start multi-playlist source sync: reason=$reason, playlists=${configs.size}")
        val roundCache = ConcurrentHashMap<String, PlaylistSourceFetchResult>()
        configs.map { config ->
            syncPlaylistInternal(
                playlistId = config.playlistId,
                forceRefresh = forceRefresh,
                respectCooldown = !forceRefresh,
                cooldownMs = cooldownMs,
                roundCache = roundCache
            )
        }
    }

    suspend fun syncPlaylist(
        playlistId: Long,
        forceRefresh: Boolean = true,
        respectCooldown: Boolean = false,
        cooldownMs: Long = ENTER_PLAYLIST_COOLDOWN_MS
    ): PlaylistSourceSyncResult = withContext(Dispatchers.IO) {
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
        waitIfBusy: Boolean = false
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
                return PlaylistSourceSyncResult(playlistId = playlistId, completedAt = now)
            }
            val playlist = targetStore.findPlaylist(playlistId)
                ?: return PlaylistSourceSyncResult(playlistId = playlistId, completedAt = now)
            val stateMutex = configStateMutexes.computeIfAbsent(playlistId) { Mutex() }
            val (config, previousManaged) = stateMutex.withLock {
                syncRepo.getConfig(playlistId) to syncRepo.getManagedKeysBySource(playlistId)
            }
            val enabledSources = config?.enabledSources.orEmpty()
            if (config == null || enabledSources.isEmpty()) {
                return PlaylistSourceSyncResult(playlistId = playlistId, unchanged = true, completedAt = now)
            }

            if (respectCooldown) lastAutoAttemptMs[playlistId] = now
            publishSyncing(playlistId, true)
            val result = executePlaylistSync(
                playlist = playlist,
                enabledSources = enabledSources,
                initialManaged = previousManaged,
                forceRefresh = forceRefresh,
                roundCache = roundCache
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
        initialManaged: Map<String, Set<String>>,
        forceRefresh: Boolean,
        roundCache: ConcurrentHashMap<String, PlaylistSourceFetchResult>?
    ): PlaylistSourceSyncResult {
        val snapshots = LinkedHashMap<String, PlaylistSourceFetchResult>(enabledSources.size)
        for (source in enabledSources) {
            val hasManaged = initialManaged[source.sourceKey]?.isNotEmpty() == true
            val hasSyncedBefore = source.lastSyncedAt > 0L && source.lastStatus == PlaylistSyncSourceStatus.SUCCESS
            val effectiveForce = forceRefresh || (!hasManaged && !hasSyncedBefore)
            val fetched = fetchSourceWithThrottle(
                source = source,
                forceRefresh = effectiveForce,
                existingSongs = playlist.songs,
                roundCache = roundCache
            )
            snapshots[source.sourceKey] = fetched
        }

        // 在歌单提交锁 + 配置状态锁 + NonCancellable 下读取最新歌单曲目、计算归属并原子提交，
        // 避免并发手动加歌被夺取托管权，也防止面板关闭取消导致歌曲与托管关系分裂
        val stateMutex = configStateMutexes.computeIfAbsent(playlist.id) { Mutex() }
        return withContext(NonCancellable) {
            targetStore.commitSyncedPlaylistUpdate(playlist.id) { latestPlaylist, applySongs ->
                if (latestPlaylist == null) {
                    return@commitSyncedPlaylistUpdate PlaylistSourceSyncResult(
                        playlistId = playlist.id,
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
                    val activeSources = latestConfig.enabledSources.filter { it.sourceKey in snapshots }
                    if (activeSources.isEmpty()) {
                        return@withLock PlaylistSourceSyncResult(
                            playlistId = playlist.id,
                            unchanged = true,
                            completedAt = clock()
                        )
                    }
                    val latestManaged = syncRepo.getManagedKeysBySource(playlist.id)
                    val activeSourceKeys = activeSources.map { it.sourceKey }
                    val activeSnapshots = snapshots.filterKeys { it in activeSourceKeys }

                    val plan = computePlaylistSourceReconcilePlan(
                        currentSongs = latestPlaylist.songs,
                        enabledSourceKeys = activeSourceKeys,
                        snapshots = activeSnapshots,
                        previousManagedKeysBySource = latestManaged
                    )

                    val now = clock()
                    if (plan.songsToAdd.isNotEmpty()) {
                        val addedKeys = plan.songsToAdd.mapTo(HashSet(plan.songsToAdd.size)) { it.stableKey() }
                        val incomingBySource = plan.nextManagedKeysBySource.mapValues { (_, keys) ->
                            keys.filterTo(LinkedHashSet()) { it in addedKeys }
                        }.filterValues { it.isNotEmpty() }
                        // 先预登记新增曲目托管键（不改签名），再写歌单；即使最终提交异常，下次重跑也不会误判为手动曲目
                        syncRepo.stageIncomingManagedTracks(playlist.id, incomingBySource, now)
                    }

                    val (addedCount, removedCount) = if (plan.hasPlaylistChanges) {
                        applySongs(plan.songsToAdd, plan.songsToRemove)
                    } else {
                        0 to 0
                    }

                    val completedAt = clock()
                    val outcomes = ArrayList<PlaylistSyncSourceOutcome>(activeSources.size)
                    val updatedSources = activeSources.map { source ->
                        val snapshot = activeSnapshots.getValue(source.sourceKey)
                        val outcome = buildOutcome(
                            source,
                            snapshot,
                            plan.nextManagedKeysBySource[source.sourceKey]?.size ?: source.lastTrackCount
                        )
                        outcomes.add(outcome)
                        applyOutcomeToSource(source, snapshot, outcome, completedAt)
                    }
                    syncRepo.commitSyncOutcome(
                        playlistId = playlist.id,
                        updatedSources = updatedSources,
                        managedKeysBySource = plan.nextManagedKeysBySource,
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

    private suspend fun fetchSourceWithThrottle(
        source: PlaylistSyncSource,
        forceRefresh: Boolean,
        existingSongs: List<SongItem>,
        roundCache: ConcurrentHashMap<String, PlaylistSourceFetchResult>?
    ): PlaylistSourceFetchResult {
        if (!forceRefresh && roundCache != null) {
            val cached = roundCache[source.sourceKey]
            if (cached is PlaylistSourceFetchResult.Updated) return cached
        }
        val semaphore = when (source.sourceType) {
            PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> biliSemaphore
            PlaylistSyncSourceType.NETEASE_PLAYLIST -> neteaseSemaphore
        }
        val fetched = semaphore.withPermit {
            remoteGateway.fetchSource(source, forceRefresh, existingSongs)
        }
        if (roundCache != null && fetched is PlaylistSourceFetchResult.Updated) {
            roundCache[source.sourceKey] = fetched
        }
        return fetched
    }

    private fun buildOutcome(
        source: PlaylistSyncSource,
        snapshot: PlaylistSourceFetchResult,
        managedCount: Int
    ): PlaylistSyncSourceOutcome = when (snapshot) {
        is PlaylistSourceFetchResult.Updated -> PlaylistSyncSourceOutcome(
            sourceKey = source.sourceKey,
            displayName = snapshot.displayName ?: source.displayName,
            sourceType = source.sourceType,
            status = PlaylistSyncSourceStatus.SUCCESS,
            trackCount = snapshot.songs.size,
            reusedCache = snapshot.reusedCache
        )
        is PlaylistSourceFetchResult.Unchanged -> PlaylistSyncSourceOutcome(
            sourceKey = source.sourceKey,
            displayName = snapshot.displayName ?: source.displayName,
            sourceType = source.sourceType,
            status = PlaylistSyncSourceStatus.SUCCESS,
            trackCount = snapshot.trackCount.coerceAtLeast(managedCount),
            reusedCache = true
        )
        is PlaylistSourceFetchResult.Failed -> PlaylistSyncSourceOutcome(
            sourceKey = source.sourceKey,
            displayName = source.displayName,
            sourceType = source.sourceType,
            status = snapshot.status,
            trackCount = source.lastTrackCount,
            errorMessage = snapshot.message
        )
    }

    private fun applyOutcomeToSource(
        source: PlaylistSyncSource,
        snapshot: PlaylistSourceFetchResult,
        outcome: PlaylistSyncSourceOutcome,
        now: Long
    ): PlaylistSyncSource = when (snapshot) {
        is PlaylistSourceFetchResult.Updated -> source.copy(
            displayName = snapshot.displayName ?: source.displayName,
            coverUrl = snapshot.coverUrl ?: source.coverUrl,
            lastSyncedAt = now,
            lastSnapshotSignature = snapshot.snapshotSignature,
            lastTrackCount = snapshot.songs.size,
            lastStatus = PlaylistSyncSourceStatus.SUCCESS,
            lastErrorMessage = null
        )
        is PlaylistSourceFetchResult.Unchanged -> source.copy(
            displayName = snapshot.displayName ?: source.displayName,
            coverUrl = snapshot.coverUrl ?: source.coverUrl,
            lastSyncedAt = now,
            lastSnapshotSignature = snapshot.snapshotSignature,
            lastTrackCount = outcome.trackCount,
            lastStatus = PlaylistSyncSourceStatus.SUCCESS,
            lastErrorMessage = null
        )
        is PlaylistSourceFetchResult.Failed -> source.copy(
            lastStatus = snapshot.status,
            lastErrorMessage = snapshot.message
        )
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
