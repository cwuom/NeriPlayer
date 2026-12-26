package moe.ouom.neriplayer.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import moe.ouom.neriplayer.data.local.database.entity.PlatformPlaylistCacheEntity
import moe.ouom.neriplayer.data.local.database.entity.PlatformPlaylistCacheFoundTrack
import moe.ouom.neriplayer.data.local.database.entity.PlatformPlaylistCacheTrackArtistEntity
import moe.ouom.neriplayer.data.local.database.entity.PlatformPlaylistCacheTrackEntity

@Dao
interface PlatformPlaylistCacheDao {
    @Query("SELECT * FROM platform_playlist_cache WHERE platform = :platform ORDER BY saved_at_ms DESC, cache_key ASC")
    suspend fun listCaches(platform: String): List<PlatformPlaylistCacheEntity>

    @Query(
        "SELECT * FROM platform_playlist_cache " +
            "WHERE platform = :platform AND cache_key = :cacheKey"
    )
    suspend fun getCache(
        platform: String,
        cacheKey: String
    ): PlatformPlaylistCacheEntity?

    @Query(
        "SELECT * FROM platform_playlist_cache_track " +
            "WHERE platform = :platform AND cache_key = :cacheKey " +
            "ORDER BY position ASC"
    )
    suspend fun getTracks(
        platform: String,
        cacheKey: String
    ): List<PlatformPlaylistCacheTrackEntity>

    @Query(
        "SELECT * FROM platform_playlist_cache_track_artist " +
            "WHERE platform = :platform AND cache_key = :cacheKey " +
            "ORDER BY track_position ASC, artist_position ASC"
    )
    suspend fun getArtists(
        platform: String,
        cacheKey: String
    ): List<PlatformPlaylistCacheTrackArtistEntity>

    /** 按编号或歌名找缓存歌单里的歌，最近打开过的歌单在前。两个列表加起来不能超过 SQLite 的参数上限 */
    @Query(
        "SELECT track.*, cache.title AS playlist_title FROM platform_playlist_cache_track AS track " +
            "JOIN platform_playlist_cache AS cache " +
            "ON cache.platform = track.platform AND cache.cache_key = track.cache_key " +
            "WHERE track.platform = :platform AND (track.item_id IN (:itemIds) OR track.name IN (:names)) " +
            "ORDER BY cache.saved_at_ms DESC, track.position ASC"
    )
    suspend fun findTracks(
        platform: String,
        itemIds: List<Long>,
        names: List<String>
    ): List<PlatformPlaylistCacheFoundTrack>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCache(cache: PlatformPlaylistCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<PlatformPlaylistCacheTrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArtists(artists: List<PlatformPlaylistCacheTrackArtistEntity>)

    @Query(
        "DELETE FROM platform_playlist_cache_track_artist " +
            "WHERE platform = :platform AND cache_key = :cacheKey"
    )
    suspend fun deleteArtists(
        platform: String,
        cacheKey: String
    )

    @Query(
        "DELETE FROM platform_playlist_cache_track " +
            "WHERE platform = :platform AND cache_key = :cacheKey"
    )
    suspend fun deleteTracks(
        platform: String,
        cacheKey: String
    )

    @Query(
        "DELETE FROM platform_playlist_cache " +
            "WHERE platform = :platform AND cache_key = :cacheKey"
    )
    suspend fun deleteCache(
        platform: String,
        cacheKey: String
    )

    @Query(
        "DELETE FROM platform_playlist_cache_track_artist " +
            "WHERE platform IN (:platforms)"
    )
    suspend fun deleteArtistsForPlatforms(platforms: List<String>)

    @Query(
        "DELETE FROM platform_playlist_cache_track " +
            "WHERE platform IN (:platforms)"
    )
    suspend fun deleteTracksForPlatforms(platforms: List<String>)

    @Query(
        "DELETE FROM platform_playlist_cache " +
            "WHERE platform IN (:platforms)"
    )
    suspend fun deleteCachesForPlatforms(platforms: List<String>)

    @Query(
        "SELECT COUNT(*) FROM platform_playlist_cache " +
            "WHERE platform IN (:platforms)"
    )
    suspend fun countCachesForPlatforms(platforms: List<String>): Int
}
