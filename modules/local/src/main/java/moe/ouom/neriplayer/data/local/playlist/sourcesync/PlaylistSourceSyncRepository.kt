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

    suspend fun getManagedKeysBySource(playlistId: Long): Map<String, Set<String>> {
        val rows = dao.getManagedTracksForPlaylist(playlistId)
        val result = LinkedHashMap<String, MutableSet<String>>()
        rows.forEach { row ->
            result.getOrPut(row.sourceKey) { LinkedHashSet() }.add(row.identityKey)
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

    /** 计算仅由该来源托管的曲目 identityKey 集合，不修改数据库。 */
    suspend fun getExclusiveManagedKeysForSource(
        playlistId: Long,
        sourceKey: String
    ): Set<String> {
        val managedBySource = getManagedKeysBySource(playlistId)
        val targetKeys = managedBySource[sourceKey].orEmpty()
        if (targetKeys.isEmpty()) return emptySet()
        val otherKeys = HashSet<String>()
        managedBySource.forEach { (key, keys) ->
            if (key != sourceKey) otherKeys.addAll(keys)
        }
        return targetKeys - otherKeys
    }

    /**
     * 在向歌单写入新增歌曲前预登记托管键（不更新签名），防止歌曲落盘后同步状态提交失败或中途中断导致新增歌曲被误判为手动添加。
     */
    suspend fun stageIncomingManagedTracks(
        playlistId: Long,
        incomingKeysBySource: Map<String, Set<String>>,
        now: Long = System.currentTimeMillis()
    ) {
        val existingSourceKeys = dao.getSourcesForPlaylist(playlistId).mapTo(HashSet()) { it.sourceKey }
        if (existingSourceKeys.isEmpty()) return
        val rows = buildList {
            incomingKeysBySource.forEach { (sourceKey, keys) ->
                if (sourceKey in existingSourceKeys) {
                    keys.forEach { identityKey ->
                        add(
                            LocalPlaylistSyncManagedTrackEntity(
                                playlistId = playlistId,
                                sourceKey = sourceKey,
                                identityKey = identityKey,
                                firstSeenAt = now,
                                lastSeenAt = now
                            )
                        )
                    }
                }
            }
        }
        if (rows.isNotEmpty()) {
            dao.upsertManagedTracks(rows)
        }
    }

    /**
     * 解绑单个来源；返回仅由该来源托管的曲目 identityKey 集合，供调用方按用户选择决定是否一并从歌单移除。
     */
    suspend fun removeSource(
        playlistId: Long,
        sourceKey: String,
        now: Long = System.currentTimeMillis()
    ): Set<String> {
        val exclusiveKeys = getExclusiveManagedKeysForSource(playlistId, sourceKey)

        dao.deleteSource(playlistId, sourceKey)
        val remaining = dao.getSourcesForPlaylist(playlistId)
        if (remaining.isEmpty()) {
            dao.deleteConfig(playlistId)
        } else {
            dao.getConfig(playlistId)?.let { existing ->
                dao.upsertConfig(existing.copy(updatedAt = now))
            }
        }
        return exclusiveKeys
    }

    suspend fun commitSyncOutcome(
        playlistId: Long,
        updatedSources: List<PlaylistSyncSource>,
        managedKeysBySource: Map<String, Set<String>>,
        now: Long = System.currentTimeMillis()
    ) {
        val existingConfig = dao.getConfig(playlistId) ?: return
        val existingSourcesByKey = dao.getSourcesForPlaylist(playlistId).associateBy { it.sourceKey }
        if (existingSourcesByKey.isEmpty()) return
        val existingManaged = dao.getManagedTracksForPlaylist(playlistId)
            .associateBy { it.sourceKey to it.identityKey }
        val configEntity = existingConfig.copy(
            lastSyncedAt = now,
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
        val managedEntities = managedKeysBySource
            .filterKeys { it in existingSourcesByKey }
            .mapValues { (sourceKey, keys) ->
                keys.map { identityKey ->
                    val prev = existingManaged[sourceKey to identityKey]
                    LocalPlaylistSyncManagedTrackEntity(
                        playlistId = playlistId,
                        sourceKey = sourceKey,
                        identityKey = identityKey,
                        firstSeenAt = prev?.firstSeenAt ?: now,
                        lastSeenAt = now
                    )
                }
            }
        dao.commitSyncState(configEntity, sourceEntities, managedEntities)
    }

    suspend fun resetAuthErrorsForType(type: PlaylistSyncSourceType) {
        dao.clearStatusForSourceType(
            sourceType = type.name,
            expectedStatus = PlaylistSyncSourceStatus.AUTH_REQUIRED.name,
            nextStatus = PlaylistSyncSourceStatus.IDLE.name
        )
    }

    suspend fun hasAnyAutoSyncEnabled(): Boolean {
        val configs = dao.getConfigs()
        return configs.any { config ->
            config.autoSyncEnabled && dao.getSourcesForPlaylist(config.playlistId).any { it.enabled }
        }
    }

    suspend fun pruneOrphanConfigs(existingPlaylistIds: Set<Long>) {
        dao.getConfigs().forEach { config ->
            if (config.playlistId !in existingPlaylistIds) {
                dao.deleteConfig(config.playlistId)
            }
        }
    }
}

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
