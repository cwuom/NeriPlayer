package moe.ouom.neriplayer.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import moe.ouom.neriplayer.data.local.database.entity.PlaybackQueueSongEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaybackQueueStateEntity

@Dao
interface PlaybackQueueDao {
    @Query("SELECT * FROM playback_queue_state WHERE id = 1")
    suspend fun getState(): PlaybackQueueStateEntity?

    @Query(
        "SELECT * FROM playback_queue_song WHERE queue_id = :queueId " +
            "ORDER BY position ASC"
    )
    suspend fun getSongs(queueId: String): List<PlaybackQueueSongEntity>

    /** 每行都可能带着歌词，长队列要分页读；从 -1 开始，按位置接着往后读 */
    @Query(
        "SELECT * FROM playback_queue_song WHERE queue_id = :queueId AND position > :afterPosition " +
            "ORDER BY position ASC LIMIT :limit"
    )
    suspend fun getSongPage(queueId: String, afterPosition: Int, limit: Int): List<PlaybackQueueSongEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertState(state: PlaybackQueueStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSongs(songs: List<PlaybackQueueSongEntity>)

    @Query("DELETE FROM playback_queue_state")
    suspend fun deleteState()

    @Query("DELETE FROM playback_queue_song")
    suspend fun deleteSongs()

    @Query("DELETE FROM playback_queue_song WHERE queue_id = :queueId")
    suspend fun deleteSongs(queueId: String)
}
