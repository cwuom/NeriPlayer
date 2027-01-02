package moe.ouom.neriplayer.data.local.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.data.local.database.entity.TrackInsightEntity
import moe.ouom.neriplayer.data.local.database.entity.stats.PlaybackStatEntity

/** 一首歌在统计时段内的收听量，连同它在某个来源下的情绪与标签。 */
data class TrackMoodListeningRow(
    @ColumnInfo(name = "identity_key") val identityKey: String,
    val source: String,
    val moods: String,
    val tags: String,
    @ColumnInfo(name = "listen_ms") val listenMs: Long
)

@Dao
interface TrackInsightDao {
    @Query("SELECT * FROM track_insight WHERE identity_key = :identityKey")
    fun observe(identityKey: String): Flow<List<TrackInsightEntity>>

    @Query("SELECT * FROM track_insight WHERE identity_key = :identityKey AND source = :source")
    suspend fun find(identityKey: String, source: String): TrackInsightEntity?

    @Query("SELECT * FROM track_insight WHERE identity_key IN (:identityKeys)")
    fun observeAll(identityKeys: List<String>): Flow<List<TrackInsightEntity>>

    @Query("SELECT * FROM track_insight WHERE identity_key IN (:identityKeys)")
    suspend fun findAll(identityKeys: List<String>): List<TrackInsightEntity>

    @Query("SELECT * FROM track_insight WHERE COALESCE(moods, '') != '' OR tags != ''")
    suspend fun findAllMoods(): List<TrackInsightEntity>

    /** 分析过情绪、又听过的歌；不在任何歌单里的也在内，最近听的在前 */
    @Query(
        "SELECT * FROM playback_stat WHERE identity_key IN " +
            "(SELECT identity_key FROM track_insight WHERE COALESCE(moods, '') != '' OR tags != '') " +
            "ORDER BY last_played_at DESC"
    )
    suspend fun findPlayedWithMood(): List<PlaybackStatEntity>

    /** 表有任何写入都会再发一次，行数不变也发，不能对它去重；用来触发统计重算。 */
    @Query("SELECT COUNT(*) FROM track_insight")
    fun observeChanges(): Flow<Int>

    @Upsert
    suspend fun upsert(entity: TrackInsightEntity)

    @Upsert
    suspend fun upsertAll(entities: List<TrackInsightEntity>)

    @RawQuery
    suspend fun queryMoodListening(query: SupportSQLiteQuery): List<TrackMoodListeningRow>
}
