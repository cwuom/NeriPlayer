package moe.ouom.neriplayer.data.local.database.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import moe.ouom.neriplayer.data.local.database.entity.MigrationMetadataEntity
import moe.ouom.neriplayer.data.local.database.entity.SyncOutboxEntity
import moe.ouom.neriplayer.data.local.database.entity.SyncReplicaCheckpointEntity

data class SyncOutboxReadRow(@Embedded val entry: SyncOutboxEntity, val payloadBytes: Int)

@Dao
interface SyncMetadataDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOutbox(entry: SyncOutboxEntity): Long

    @Query(
        "SELECT * FROM sync_outbox WHERE status IN (:statuses) " +
            "ORDER BY sequence ASC LIMIT :limit"
    )
    suspend fun getOutbox(statuses: List<String>, limit: Int): List<SyncOutboxEntity>

    /** 一次移除上万首歌会写出比 CursorWindow 还大的一行，超过 [maxBytes] 的内容留空，再分段读 */
    @Query(
        """
        SELECT sequence, operation_id, expected_domain_revision, payload_version, status, attempt_count,
            last_error_type, created_at, updated_at, length(CAST(mutation_payload_json AS BLOB)) AS payloadBytes,
            CASE WHEN length(CAST(mutation_payload_json AS BLOB)) <= :maxBytes THEN mutation_payload_json
                ELSE '' END AS mutation_payload_json
        FROM sync_outbox WHERE status IN (:statuses) AND sequence > :afterSequence
        ORDER BY sequence ASC LIMIT :limit
        """
    )
    suspend fun getBoundedOutboxPage(
        statuses: List<String>, afterSequence: Long, limit: Int, maxBytes: Int
    ): List<SyncOutboxReadRow>

    @Query(
        "SELECT substr(CAST(mutation_payload_json AS BLOB), :startByte, :byteCount) FROM sync_outbox " +
            "WHERE sequence = :sequence"
    )
    suspend fun getOutboxPayloadChunk(sequence: Long, startByte: Int, byteCount: Int): ByteArray

    @Query("DELETE FROM sync_outbox WHERE status = :status")
    suspend fun deleteOutboxByStatus(status: String)

    @Query(
        "UPDATE sync_outbox SET status = :status, attempt_count = :attemptCount, " +
            "last_error_type = :lastErrorType, updated_at = :updatedAt " +
            "WHERE sequence = :sequence"
    )
    suspend fun updateOutbox(
        sequence: Long,
        status: String,
        attemptCount: Int,
        lastErrorType: String?,
        updatedAt: Long
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(checkpoint: SyncReplicaCheckpointEntity)

    @Query(
        "SELECT * FROM sync_replica_checkpoint WHERE transport_id = :transportId"
    )
    suspend fun getCheckpoint(transportId: String): SyncReplicaCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMigrationMetadata(metadata: MigrationMetadataEntity)

    @Query("SELECT * FROM migration_metadata WHERE key = :key")
    suspend fun getMigrationMetadata(key: String): MigrationMetadataEntity?

    @Query("DELETE FROM migration_metadata WHERE key IN (:keys)")
    suspend fun deleteMigrationMetadata(keys: List<String>)
}
