package moe.ouom.neriplayer.data.local.playlist.sourcesync

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.retryWhen
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.dao.PlaylistSourceSyncDao
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncConfigEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncManagedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncSourceEntity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncTrackState
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken

class PlaylistSourceSyncRepository(
    private val dao: PlaylistSourceSyncDao
) {
    fun observeConfigs(): Flow<List<PlaylistSyncConfig>> = combine(
        dao.observeConfigs(),
        dao.observeAllSources()
    ) { configs, sources ->
        val grouped = sources.groupBy { it.playlistId }
        configs.map { config ->
            config.toDomain(grouped[config.playlistId].orEmpty())
        }
    }.readAgainOnFailure()

    fun observeConfig(playlistId: Long): Flow<PlaylistSyncConfig?> = combine(
        dao.observeConfig(playlistId),
        dao.observeSourcesForPlaylist(playlistId)
    ) { config, sources ->
        config?.toDomain(sources)
    }.readAgainOnFailure()

    suspend fun getConfigs(): List<PlaylistSyncConfig> {
        val configs = dao.getConfigs()
        return configs.map { config ->
            config.toDomain(dao.getSourcesForPlaylist(config.playlistId))
        }
    }

    suspend fun getConfig(playlistId: Long): PlaylistSyncConfig? {
        val config = dao.getConfig(playlistId) ?: return null
        return config.toDomain(dao.getSourcesForPlaylist(playlistId))
    }

    /**
     * [songs] 是歌单里现在的歌，同步加进来、又被用户移出并手动加回的从此归用户。
     * [removedTokens] 是从歌单移除过的歌的成员标识，只在有没确认写成、现在又不在歌单里的歌时才去读。
     */
    internal suspend fun getTracksBySource(
        playlistId: Long,
        songs: List<SongItem>,
        removedTokens: () -> Set<SyncCausalToken>
    ): Map<String, PlaylistSourceTracks> {
        val tokensByKey = songs.associate { it.stableKey() to it.membershipTokens() }
        val removed by lazy { removedTokens().mapTo(HashSet()) { it.membershipToken() } }
        val result = LinkedHashMap<String, MutableMap<String, PlaylistSyncTrackState>>()
        dao.getManagedTracksForPlaylist(playlistId).forEach { row ->
            result.getOrPut(row.sourceKey) { LinkedHashMap() }[row.identityKey] =
                row.trackState(tokensByKey[row.identityKey]) { it in removed }
        }
        return result
    }

    /** 每个来源上次有哪些歌，不管现在归谁 */
    internal suspend fun getTrackKeysBySource(playlistId: Long): Map<String, List<String>> =
        dao.getManagedTracksForPlaylist(playlistId).groupBy({ it.sourceKey }, { it.identityKey })

    /** 上次加歌没有做完的来源 */
    internal suspend fun getInterruptedSourceKeys(playlistId: Long): Set<String> =
        dao.getSourceKeysWithTrackState(playlistId, PlaylistSyncTrackState.ADDING.name).toSet()

    /**
     * [shownSourceKeys] 是用户开始选择时已绑定的来源，只有和它不同的地方才算用户的改动：
     * 期间解绑掉的不会因为还勾着就绑回来，期间新绑定的也不会因为没勾就被解绑。
     * 为 null 时 [candidates] 就是全部来源。
     */
    suspend fun saveConfigAndSources(
        playlistId: Long,
        autoSyncEnabled: Boolean,
        candidates: List<PlaylistSyncSourceCandidate>,
        shownSourceKeys: Set<String>? = null,
        now: Long = System.currentTimeMillis()
    ): PlaylistSyncConfig? {
        val existingConfig = dao.getConfig(playlistId)
        val existingSources = dao.getSourcesForPlaylist(playlistId).associateBy { it.sourceKey }
        val distinctCandidates = candidates.distinctBy { it.sourceKey }
            .filter { it.sourceKey in existingSources || it.sourceKey !in shownSourceKeys.orEmpty() }
        val selectedKeys = distinctCandidates.mapTo(HashSet()) { it.sourceKey }
        val linkedMeanwhile = existingSources.values
            .filter { shownSourceKeys != null && it.sourceKey !in shownSourceKeys && it.sourceKey !in selectedKeys }
        if (distinctCandidates.isEmpty() && linkedMeanwhile.isEmpty()) {
            dao.deleteConfig(playlistId)
            return null
        }
        val configEntity = LocalPlaylistSyncConfigEntity(
            playlistId = playlistId,
            autoSyncEnabled = autoSyncEnabled,
            lastSyncedAt = existingConfig?.lastSyncedAt ?: 0L,
            updatedAt = now
        )
        val sourceEntities = distinctCandidates.mapIndexed { index, candidate ->
            val previous = existingSources[candidate.sourceKey]
            LocalPlaylistSyncSourceEntity(
                playlistId = playlistId,
                sourceKey = candidate.sourceKey,
                sourceType = candidate.sourceType.name,
                remoteId = candidate.remoteId,
                remoteSubId = candidate.remoteSubId,
                displayName = candidate.displayName,
                coverUrl = candidate.coverUrl ?: previous?.coverUrl,
                enabled = previous?.enabled ?: true,
                sortOrder = index,
                lastSyncedAt = previous?.lastSyncedAt ?: 0L,
                lastSnapshotSignature = previous?.lastSnapshotSignature,
                lastTrackCount = previous?.lastTrackCount ?: candidate.trackCount,
                lastStatus = previous?.lastStatus ?: PlaylistSyncSourceStatus.IDLE.name,
                lastErrorMessage = previous?.lastErrorMessage
            )
        } + linkedMeanwhile.mapIndexed { index, source -> source.copy(sortOrder = distinctCandidates.size + index) }
        dao.saveConfigAndSources(configEntity, sourceEntities)
        return configEntity.toDomain(sourceEntities)
    }

    suspend fun setAutoSyncEnabled(
        playlistId: Long,
        enabled: Boolean,
        now: Long = System.currentTimeMillis()
    ) {
        val existing = dao.getConfig(playlistId) ?: return
        dao.upsertConfig(existing.copy(autoSyncEnabled = enabled, updatedAt = now))
    }

    suspend fun setSourceEnabled(
        playlistId: Long,
        sourceKey: String,
        enabled: Boolean,
        now: Long = System.currentTimeMillis()
    ) {
        val existingConfig = dao.getConfig(playlistId) ?: return
        val sources = dao.getSourcesForPlaylist(playlistId)
        val target = sources.firstOrNull { it.sourceKey == sourceKey } ?: return
        dao.upsertConfig(existingConfig.copy(updatedAt = now))
        dao.upsertSources(listOf(target.copy(enabled = enabled)))
    }

    /** 由同步加进歌单、且只有该来源包含的歌 */
    suspend fun getExclusiveSyncedKeys(playlistId: Long, sourceKey: String, songs: List<SongItem>): Set<String> {
        // 只用来挑歌单里还有的歌，已经移除的不用分清
        val tracksBySource = getTracksBySource(playlistId, songs) { emptySet() }
        val otherKeys = tracksBySource.filterKeys { it != sourceKey }.values.flatMapTo(HashSet()) { it.keys }
        return tracksBySource[sourceKey].orEmpty()
            .filter { (key, state) -> state.addedBySync && key !in otherKeys }
            .keys
    }

    /**
     * 往歌单写歌之前先记下来，写完歌但状态没存上时，下次才不会把它们当成用户自己加的。
     * [added] 带着这次写入用的成员标识：没写成的话，用户之后自己加的同一首歌标识不同。
     */
    internal suspend fun markTracksAdding(
        playlistId: Long,
        tracksBySource: Map<String, PlaylistSourceTracks>,
        added: List<SongItem>
    ) {
        val sourceKeys = dao.getSourcesForPlaylist(playlistId).mapTo(HashSet()) { it.sourceKey }
        val tokenByKey = added.membershipTokenByKey()
        val rows = tracksBySource.filterKeys { it in sourceKeys }.flatMap { (sourceKey, tracks) ->
            tokenByKey.filterKeys { it in tracks }.map { (identityKey, token) ->
                trackEntity(playlistId, sourceKey, identityKey, PlaylistSyncTrackState.ADDING, token)
            }
        }
        if (rows.isNotEmpty()) dao.upsertManagedTracks(rows)
    }

    suspend fun removeSource(
        playlistId: Long,
        sourceKey: String,
        now: Long = System.currentTimeMillis()
    ) {
        dao.deleteSource(playlistId, sourceKey)
        if (dao.getSourcesForPlaylist(playlistId).isEmpty()) {
            dao.deleteConfig(playlistId)
        } else {
            dao.getConfig(playlistId)?.let { dao.upsertConfig(it.copy(updatedAt = now)) }
        }
    }

    /** [songs] 是增删完成后歌单里的歌 */
    internal suspend fun commitSyncOutcome(
        playlistId: Long,
        updatedSources: List<PlaylistSyncSource>,
        tracksBySource: Map<String, PlaylistSourceTracks>,
        songs: List<SongItem>,
        now: Long = System.currentTimeMillis()
    ) {
        val existingConfig = dao.getConfig(playlistId) ?: return
        val existingSourcesByKey = dao.getSourcesForPlaylist(playlistId).associateBy { it.sourceKey }
        if (existingSourcesByKey.isEmpty()) return
        // 所有来源都失败时不算同步过，界面上的“上次同步”保持原样
        val lastSyncedAt = updatedSources.maxOfOrNull { it.lastSyncedAt } ?: 0L
        val configEntity = existingConfig.copy(
            lastSyncedAt = maxOf(existingConfig.lastSyncedAt, lastSyncedAt),
            updatedAt = now
        )
        // 仅回写仍存在于最新配置中的来源状态，并保留其最新 enabled/sortOrder，防止过期同步覆盖用户开关或复活已解绑来源
        val sourceEntities = updatedSources.mapNotNull { source ->
            val latest = existingSourcesByKey[source.sourceKey] ?: return@mapNotNull null
            latest.copy(
                displayName = source.displayName,
                coverUrl = source.coverUrl,
                lastSyncedAt = source.lastSyncedAt,
                lastSnapshotSignature = source.lastSnapshotSignature,
                lastTrackCount = source.lastTrackCount,
                lastStatus = source.lastStatus.name,
                lastErrorMessage = source.lastErrorMessage
            )
        }
        // 大歌单每次同步大多没有变化，没变的来源不重写
        val storedTracks = dao.getManagedTracksForPlaylist(playlistId).groupByTo(HashMap()) { it.sourceKey }
        val tokenByKey = songs.membershipTokenByKey()
        val changedTracks = tracksBySource
            .filterKeys { it in existingSourcesByKey }
            .mapValues { (sourceKey, tracks) ->
                tracks.map { (identityKey, state) ->
                    val token = tokenByKey[identityKey].takeIf { state == PlaylistSyncTrackState.SYNCED }
                    trackEntity(playlistId, sourceKey, identityKey, state, token)
                }
            }
            .filter { (sourceKey, rows) -> rows.toSet() != storedTracks[sourceKey].orEmpty().toSet() }
        dao.commitSyncState(configEntity, sourceEntities, changedTracks)
    }

    suspend fun resetAuthErrorsForType(type: PlaylistSyncSourceType) {
        dao.clearStatusForSourceType(
            sourceType = type.name,
            expectedStatus = PlaylistSyncSourceStatus.AUTH_REQUIRED.name,
            nextStatus = PlaylistSyncSourceStatus.IDLE.name
        )
    }

    suspend fun hasAnyAutoSyncEnabled(existingPlaylistIds: Set<Long>): Boolean = getConfigs().any { config ->
        config.playlistId in existingPlaylistIds && config.autoSyncEnabled && config.enabledSources.isNotEmpty()
    }
}

private const val TAG = "PlaylistSourceSyncRepo"
private const val READ_RETRY_BASE_MS = 1_000L
private const val MAX_READ_RETRY_SHIFT = 6L

/** 界面直接订阅这些数据，异常传过去会让整个界面停掉；读不出来就先保持原样，过一会儿再读 */
private fun <T> Flow<T>.readAgainOnFailure(): Flow<T> = retryWhen { error, attempt ->
    val delayMs = READ_RETRY_BASE_MS shl attempt.coerceAtMost(MAX_READ_RETRY_SHIFT).toInt()
    NPLogger.w(TAG, "Failed to read playlist sync config, retrying in $delayMs ms", error)
    delay(delayMs)
    true
}

private fun trackEntity(
    playlistId: Long,
    sourceKey: String,
    identityKey: String,
    state: PlaylistSyncTrackState,
    membershipToken: String? = null
) = LocalPlaylistSyncManagedTrackEntity(
    playlistId = playlistId,
    sourceKey = sourceKey,
    identityKey = identityKey,
    state = state.name,
    membershipToken = membershipToken
)

/** 认不出的状态当作归用户，宁可不删；[currentTokens] 为空表示这首歌现在不在歌单里 */
private fun LocalPlaylistSyncManagedTrackEntity.trackState(
    currentTokens: List<String>?,
    wasRemoved: (membershipToken: String) -> Boolean
): PlaylistSyncTrackState {
    val stored = PlaylistSyncTrackState.entries.firstOrNull { it.name == state } ?: PlaylistSyncTrackState.DETACHED
    if (currentTokens == null) {
        // 没来得及确认写成的，有移除记录就说明写成过、又被用户移除了，不能再加回来
        val removedAfterWriting = stored == PlaylistSyncTrackState.ADDING && membershipToken?.let(wasRemoved) == true
        return if (removedAfterWriting) PlaylistSyncTrackState.DETACHED else stored
    }
    val addedByUser = when (stored) {
        PlaylistSyncTrackState.SYNCED -> membershipToken != null && membershipToken !in currentTokens
        // 没确认写成的，标识对得上才是同步加的；早先的记录没有标识，分不清也归用户
        PlaylistSyncTrackState.ADDING -> membershipToken == null || membershipToken !in currentTokens
        else -> false
    }
    // 多出来的标识来自云同步合并：用户在另一台设备上也加过这首歌
    return if (addedByUser || currentTokens.size > 1) PlaylistSyncTrackState.DETACHED else stored
}

private fun List<SongItem>.membershipTokenByKey(): Map<String, String?> =
    associate { it.stableKey() to it.membershipTokens().firstOrNull() }

/** 每次加进歌单都会得到新的成员标识 */
private fun SongItem.membershipTokens(): List<String> =
    syncMembershipTokens.orEmpty().map { it.membershipToken() }

private fun SyncCausalToken.membershipToken(): String = "$deviceId:$counter"

private fun LocalPlaylistSyncConfigEntity.toDomain(
    sources: List<LocalPlaylistSyncSourceEntity>
): PlaylistSyncConfig = PlaylistSyncConfig(
    playlistId = playlistId,
    autoSyncEnabled = autoSyncEnabled,
    lastSyncedAt = lastSyncedAt,
    updatedAt = updatedAt,
    sources = sources.map { it.toDomain() }
)

private fun LocalPlaylistSyncSourceEntity.toDomain(): PlaylistSyncSource = PlaylistSyncSource(
    playlistId = playlistId,
    sourceKey = sourceKey,
    sourceType = runCatching { PlaylistSyncSourceType.valueOf(sourceType) }
        .getOrDefault(PlaylistSyncSourceType.NETEASE_PLAYLIST),
    remoteId = remoteId,
    remoteSubId = remoteSubId,
    displayName = displayName,
    coverUrl = coverUrl,
    enabled = enabled,
    sortOrder = sortOrder,
    lastSyncedAt = lastSyncedAt,
    lastSnapshotSignature = lastSnapshotSignature,
    lastTrackCount = lastTrackCount,
    lastStatus = runCatching { PlaylistSyncSourceStatus.valueOf(lastStatus) }
        .getOrDefault(PlaylistSyncSourceStatus.IDLE),
    lastErrorMessage = lastErrorMessage
)
