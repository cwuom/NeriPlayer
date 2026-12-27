package moe.ouom.neriplayer.data.local.playlist.sourcesync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import moe.ouom.neriplayer.data.local.database.dao.PlaylistSourceSyncDao
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncConfigEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncManagedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncSourceEntity
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSource
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceCandidate
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncTrackState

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
    }

    fun observeConfig(playlistId: Long): Flow<PlaylistSyncConfig?> = combine(
        dao.observeConfig(playlistId),
        dao.observeSourcesForPlaylist(playlistId)
    ) { config, sources ->
        config?.toDomain(sources)
    }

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

    internal suspend fun getTracksBySource(playlistId: Long): Map<String, PlaylistSourceTracks> {
        val result = LinkedHashMap<String, MutableMap<String, PlaylistSyncTrackState>>()
        dao.getManagedTracksForPlaylist(playlistId).forEach { row ->
            result.getOrPut(row.sourceKey) { LinkedHashMap() }[row.identityKey] = row.trackState()
        }
        return result
    }

    suspend fun saveConfigAndSources(
        playlistId: Long,
        autoSyncEnabled: Boolean,
        candidates: List<PlaylistSyncSourceCandidate>,
        now: Long = System.currentTimeMillis()
    ): PlaylistSyncConfig? {
        val existingConfig = dao.getConfig(playlistId)
        val existingSources = dao.getSourcesForPlaylist(playlistId).associateBy { it.sourceKey }
        val distinctCandidates = candidates.distinctBy { it.sourceKey }
        if (distinctCandidates.isEmpty()) {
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
        }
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
    suspend fun getExclusiveSyncedKeys(playlistId: Long, sourceKey: String): Set<String> {
        val tracksBySource = getTracksBySource(playlistId)
        val otherKeys = tracksBySource.filterKeys { it != sourceKey }.values.flatMapTo(HashSet()) { it.keys }
        return tracksBySource[sourceKey].orEmpty()
            .filter { (key, state) -> state != PlaylistSyncTrackState.DETACHED && key !in otherKeys }
            .keys
    }

    /** 往歌单写歌之前先记下来，写完歌但状态没存上时，下次才不会把它们当成用户自己加的 */
    suspend fun markTracksAdding(playlistId: Long, keysBySource: Map<String, Set<String>>) {
        val sourceKeys = dao.getSourcesForPlaylist(playlistId).mapTo(HashSet()) { it.sourceKey }
        val rows = keysBySource.filterKeys { it in sourceKeys }.flatMap { (sourceKey, keys) ->
            keys.map { trackEntity(playlistId, sourceKey, it, PlaylistSyncTrackState.ADDING) }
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

    internal suspend fun commitSyncOutcome(
        playlistId: Long,
        updatedSources: List<PlaylistSyncSource>,
        tracksBySource: Map<String, PlaylistSourceTracks>,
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
        val storedTracks = getTracksBySource(playlistId)
        val changedTracks = tracksBySource
            .filter { (sourceKey, tracks) ->
                sourceKey in existingSourcesByKey && tracks != storedTracks[sourceKey].orEmpty()
            }
            .mapValues { (sourceKey, tracks) ->
                tracks.map { (identityKey, state) -> trackEntity(playlistId, sourceKey, identityKey, state) }
            }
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

private fun trackEntity(
    playlistId: Long,
    sourceKey: String,
    identityKey: String,
    state: PlaylistSyncTrackState
) = LocalPlaylistSyncManagedTrackEntity(
    playlistId = playlistId,
    sourceKey = sourceKey,
    identityKey = identityKey,
    state = state.name
)

/** 认不出的状态当作归用户，宁可不删 */
private fun LocalPlaylistSyncManagedTrackEntity.trackState(): PlaylistSyncTrackState =
    PlaylistSyncTrackState.entries.firstOrNull { it.name == state } ?: PlaylistSyncTrackState.DETACHED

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
