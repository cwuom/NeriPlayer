package moe.ouom.neriplayer.data.local.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncConfigEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncManagedTrackEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSyncSourceEntity

@Dao
interface PlaylistSourceSyncDao {
    @Query("SELECT * FROM local_playlist_sync_config ORDER BY playlist_id ASC")
    fun observeConfigs(): Flow<List<LocalPlaylistSyncConfigEntity>>

    @Query("SELECT * FROM local_playlist_sync_source ORDER BY playlist_id ASC, sort_order ASC, source_key ASC")
    fun observeAllSources(): Flow<List<LocalPlaylistSyncSourceEntity>>

    @Query("SELECT * FROM local_playlist_sync_config WHERE playlist_id = :playlistId LIMIT 1")
    fun observeConfig(playlistId: Long): Flow<LocalPlaylistSyncConfigEntity?>

    @Query(
        "SELECT * FROM local_playlist_sync_source WHERE playlist_id = :playlistId " +
            "ORDER BY sort_order ASC, source_key ASC"
    )
    fun observeSourcesForPlaylist(playlistId: Long): Flow<List<LocalPlaylistSyncSourceEntity>>

    @Query("SELECT * FROM local_playlist_sync_config ORDER BY playlist_id ASC")
    suspend fun getConfigs(): List<LocalPlaylistSyncConfigEntity>

    @Query("SELECT * FROM local_playlist_sync_config WHERE playlist_id = :playlistId LIMIT 1")
    suspend fun getConfig(playlistId: Long): LocalPlaylistSyncConfigEntity?

    @Query(
        "SELECT * FROM local_playlist_sync_source WHERE playlist_id = :playlistId " +
            "ORDER BY sort_order ASC, source_key ASC"
    )
    suspend fun getSourcesForPlaylist(playlistId: Long): List<LocalPlaylistSyncSourceEntity>

    @Query("SELECT * FROM local_playlist_sync_managed_track WHERE playlist_id = :playlistId")
    suspend fun getManagedTracksForPlaylist(playlistId: Long): List<LocalPlaylistSyncManagedTrackEntity>

    @Query(
        "SELECT * FROM local_playlist_sync_managed_track " +
            "WHERE playlist_id = :playlistId AND source_key = :sourceKey"
    )
    suspend fun getManagedTracksForSource(
        playlistId: Long,
        sourceKey: String
    ): List<LocalPlaylistSyncManagedTrackEntity>

    @Upsert
    suspend fun upsertConfig(config: LocalPlaylistSyncConfigEntity)

    @Upsert
    suspend fun upsertSources(sources: List<LocalPlaylistSyncSourceEntity>)

    @Upsert
    suspend fun upsertManagedTracks(tracks: List<LocalPlaylistSyncManagedTrackEntity>)

    @Query("DELETE FROM local_playlist_sync_config WHERE playlist_id = :playlistId")
    suspend fun deleteConfig(playlistId: Long)

    @Query(
        "DELETE FROM local_playlist_sync_source " +
            "WHERE playlist_id = :playlistId AND source_key = :sourceKey"
    )
    suspend fun deleteSource(playlistId: Long, sourceKey: String)

    @Query(
        "DELETE FROM local_playlist_sync_source " +
            "WHERE playlist_id = :playlistId AND source_key NOT IN (:retainedKeys)"
    )
    suspend fun deleteSourcesNotIn(playlistId: Long, retainedKeys: List<String>)

    @Query("DELETE FROM local_playlist_sync_source WHERE playlist_id = :playlistId")
    suspend fun deleteAllSourcesForPlaylist(playlistId: Long)

    @Query(
        "DELETE FROM local_playlist_sync_managed_track " +
            "WHERE playlist_id = :playlistId AND source_key = :sourceKey"
    )
    suspend fun deleteManagedTracksForSource(playlistId: Long, sourceKey: String)

    @Query(
        "UPDATE local_playlist_sync_source " +
            "SET last_status = :nextStatus, last_error_message = NULL " +
            "WHERE source_type = :sourceType AND last_status = :expectedStatus"
    )
    suspend fun clearStatusForSourceType(
        sourceType: String,
        expectedStatus: String,
        nextStatus: String
    )

    @Transaction
    suspend fun saveConfigAndSources(
        config: LocalPlaylistSyncConfigEntity,
        sources: List<LocalPlaylistSyncSourceEntity>
    ) {
        if (sources.isEmpty()) {
            deleteConfig(config.playlistId)
            return
        }
        upsertConfig(config)
        deleteSourcesNotIn(config.playlistId, sources.map { it.sourceKey })
        upsertSources(sources)
    }

    @Transaction
    suspend fun replaceManagedTracksForSource(
        playlistId: Long,
        sourceKey: String,
        tracks: List<LocalPlaylistSyncManagedTrackEntity>
    ) {
        deleteManagedTracksForSource(playlistId, sourceKey)
        if (tracks.isNotEmpty()) {
            upsertManagedTracks(tracks)
        }
    }

    @Transaction
    suspend fun commitSyncState(
        config: LocalPlaylistSyncConfigEntity,
        updatedSources: List<LocalPlaylistSyncSourceEntity>,
        managedTracksBySource: Map<String, List<LocalPlaylistSyncManagedTrackEntity>>
    ) {
        upsertConfig(config)
        if (updatedSources.isNotEmpty()) {
            upsertSources(updatedSources)
        }
        managedTracksBySource.forEach { (sourceKey, tracks) ->
            replaceManagedTracksForSource(config.playlistId, sourceKey, tracks)
        }
    }
}
