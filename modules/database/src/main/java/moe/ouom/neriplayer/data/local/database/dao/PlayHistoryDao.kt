package moe.ouom.neriplayer.data.local.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import moe.ouom.neriplayer.data.local.database.entity.PlayHistoryEntity

@Dao
interface PlayHistoryDao {
    @Query("SELECT * FROM play_history ORDER BY played_at DESC, identity_key ASC")
    suspend fun getAll(): List<PlayHistoryEntity>

    @Upsert
    suspend fun upsert(entries: List<PlayHistoryEntity>)

    /** 只改一行的播放位置，返回改到的行数 */
    @Query(
        "UPDATE play_history SET resume_position_ms = :resumePositionMs, played_at = :playedAt " +
            "WHERE identity_key = :identityKey"
    )
    suspend fun updateResumePosition(identityKey: String, resumePositionMs: Long, playedAt: Long): Int

    @Query("DELETE FROM play_history WHERE identity_key IN (:identityKeys)")
    suspend fun deleteByIdentityKeys(identityKeys: List<String>)

    @Query("DELETE FROM play_history")
    suspend fun deleteAll()
}
