package moe.ouom.neriplayer.data.local.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistEntity
import moe.ouom.neriplayer.data.local.database.entity.LocalPlaylistSummaryProjection
import moe.ouom.neriplayer.data.local.database.entity.PlaylistMemberEntity
import moe.ouom.neriplayer.data.local.database.entity.PlaylistMemberTokenEntity
import moe.ouom.neriplayer.data.local.database.entity.TrackEntity

data class PlaylistMemberReadRow(@Embedded val member: PlaylistMemberEntity, val payloadBytes: Int)

data class PlaylistTrackReadRow(@Embedded val track: TrackEntity, val payloadBytes: Int)

data class PlaylistMemberPosition(
    @ColumnInfo(name = "identity_key") val identityKey: String,
    @ColumnInfo(name = "display_position") val displayPosition: Int
)

@Dao
interface LocalPlaylistDao {
    @Query(
        """
        SELECT
            playlist.playlist_id AS playlist_id,
            playlist.name AS name,
            playlist.custom_cover_url AS custom_cover_url,
            COUNT(member.identity_key) AS song_count,
            playlist.modified_at AS modified_at,
            playlist.song_order_version AS song_order_version
        FROM local_playlist AS playlist
        LEFT JOIN playlist_member AS member
            ON member.playlist_id = playlist.playlist_id
        GROUP BY
            playlist.playlist_id,
            playlist.name,
            playlist.custom_cover_url,
            playlist.modified_at,
            playlist.song_order_version,
            playlist.display_position
        ORDER BY playlist.display_position ASC, playlist.playlist_id ASC
        """
    )
    fun observePlaylistSummaries(): Flow<List<LocalPlaylistSummaryProjection>>

    @Query("SELECT COUNT(*) FROM local_playlist")
    suspend fun countPlaylists(): Int

    @Query(
        "SELECT * FROM local_playlist ORDER BY display_position ASC, playlist_id ASC"
    )
    suspend fun getPlaylists(): List<LocalPlaylistEntity>

    @Query("SELECT * FROM local_playlist WHERE playlist_id = :playlistId LIMIT 1")
    suspend fun getPlaylist(playlistId: Long): LocalPlaylistEntity?

    @Query(
        "SELECT * FROM playlist_member ORDER BY playlist_id ASC, display_position ASC, " +
            "identity_key ASC"
    )
    suspend fun getMembers(): List<PlaylistMemberEntity>

    @Query(
        "SELECT * FROM playlist_member WHERE playlist_id = :playlistId " +
            "ORDER BY display_position ASC, identity_key ASC"
    )
    suspend fun getMembersForPlaylist(playlistId: Long): List<PlaylistMemberEntity>

    /** 每行都带着整首歌和歌词，大歌单要分页读；从空串开始，按身份键接着往后读 */
    @Query(
        """
        SELECT playlist_id, identity_key, display_position, added_at, order_tie_break, playlist_context_id,
            member_payload_schema_version, length(CAST(member_payload_json AS BLOB)) AS payloadBytes,
            CASE WHEN length(CAST(member_payload_json AS BLOB)) <= :maxBytes THEN member_payload_json
                ELSE '' END AS member_payload_json
        FROM playlist_member WHERE playlist_id = :playlistId AND identity_key > :afterIdentityKey
        ORDER BY identity_key ASC LIMIT :limit
        """
    )
    suspend fun getBoundedMemberPage(
        playlistId: Long, afterIdentityKey: String, limit: Int, maxBytes: Int
    ): List<PlaylistMemberReadRow>

    @Query(
        "SELECT substr(CAST(member_payload_json AS BLOB), :startByte, :byteCount) FROM playlist_member " +
            "WHERE playlist_id = :playlistId AND identity_key = :identityKey"
    )
    suspend fun getMemberPayloadChunk(
        playlistId: Long, identityKey: String, startByte: Int, byteCount: Int
    ): ByteArray

    @Query(
        "SELECT * FROM playlist_member_token ORDER BY playlist_id ASC, identity_key ASC, " +
            "token_index ASC, device_id ASC, counter ASC"
    )
    suspend fun getMemberTokens(): List<PlaylistMemberTokenEntity>

    @Query(
        "SELECT * FROM playlist_member_token WHERE playlist_id = :playlistId " +
            "ORDER BY identity_key ASC, token_index ASC, device_id ASC, counter ASC"
    )
    suspend fun getMemberTokensForPlaylist(playlistId: Long): List<PlaylistMemberTokenEntity>

    @Query("SELECT * FROM track ORDER BY identity_key ASC")
    suspend fun getTracks(): List<TrackEntity>

    @Query(
        """
        SELECT identity_key, identity_id, identity_album, identity_media_uri, song_id, name, artist, album,
            album_id, duration_ms, cover_url, media_uri, channel_id, audio_id, sub_audio_id, source_stable_key,
            local_file_name, local_file_path, payload_schema_version, length(CAST(durable_payload_json AS BLOB)) AS payloadBytes,
            CASE WHEN length(CAST(durable_payload_json AS BLOB)) <= :maxBytes THEN durable_payload_json
                ELSE '' END AS durable_payload_json
        FROM track WHERE identity_key IN (:identityKeys)
        """
    )
    suspend fun getBoundedTracks(identityKeys: List<String>, maxBytes: Int): List<PlaylistTrackReadRow>

    @Query(
        "SELECT substr(CAST(durable_payload_json AS BLOB), :startByte, :byteCount) FROM track " +
            "WHERE identity_key = :identityKey"
    )
    suspend fun getTrackPayloadChunk(identityKey: String, startByte: Int, byteCount: Int): ByteArray

    @Upsert
    suspend fun insertPlaylists(playlists: List<LocalPlaylistEntity>)

    @Upsert
    suspend fun insertTracks(tracks: List<TrackEntity>)

    @Upsert
    suspend fun insertMembers(members: List<PlaylistMemberEntity>)

    @Upsert
    suspend fun insertMemberTokens(tokens: List<PlaylistMemberTokenEntity>)

    @Delete
    suspend fun deleteMemberTokenRows(tokens: List<PlaylistMemberTokenEntity>)

    @Query("DELETE FROM playlist_member WHERE playlist_id = :playlistId AND identity_key IN (:identityKeys)")
    suspend fun deleteMembersByIdentityKeys(playlistId: Long, identityKeys: List<String>)

    @Query("SELECT identity_key, display_position FROM playlist_member WHERE playlist_id = :playlistId")
    suspend fun getMemberPositions(playlistId: Long): List<PlaylistMemberPosition>

    @Query(
        "SELECT identity_key, display_position FROM playlist_member " +
            "WHERE playlist_id = :playlistId AND identity_key IN (:identityKeys)"
    )
    suspend fun getMemberPositionsByIdentityKeys(
        playlistId: Long, identityKeys: List<String>
    ): List<PlaylistMemberPosition>

    @Query(
        "UPDATE playlist_member SET display_position = :displayPosition, order_tie_break = :displayPosition " +
            "WHERE playlist_id = :playlistId AND identity_key = :identityKey"
    )
    suspend fun updateMemberPosition(playlistId: Long, identityKey: String, displayPosition: Int)

    @Query(
        "DELETE FROM track WHERE identity_key IN (:identityKeys) AND NOT EXISTS " +
            "(SELECT 1 FROM playlist_member WHERE playlist_member.identity_key = track.identity_key)"
    )
    suspend fun deleteOrphanTracksByIdentityKeys(identityKeys: List<String>)

    @Query("DELETE FROM playlist_member_token")
    suspend fun deleteMemberTokens()

    @Query("DELETE FROM playlist_member_token WHERE playlist_id = :playlistId")
    suspend fun deleteMemberTokensForPlaylist(playlistId: Long)

    @Query("DELETE FROM playlist_member")
    suspend fun deleteMembers()

    @Query("DELETE FROM playlist_member WHERE playlist_id = :playlistId")
    suspend fun deleteMembersForPlaylist(playlistId: Long)

    @Query("DELETE FROM local_playlist")
    suspend fun deletePlaylists()

    @Query("DELETE FROM local_playlist WHERE playlist_id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Query("DELETE FROM track")
    suspend fun deleteTracks()

    @Query(
        "DELETE FROM track WHERE identity_key NOT IN " +
            "(SELECT DISTINCT identity_key FROM playlist_member)"
    )
    suspend fun deleteOrphanTracks()

    @Transaction
    suspend fun replaceSnapshot(
        playlists: List<LocalPlaylistEntity>,
        tracks: List<TrackEntity>,
        members: List<PlaylistMemberEntity>,
        memberTokens: List<PlaylistMemberTokenEntity>
    ) {
        deleteMemberTokens()
        deleteMembers()
        deletePlaylists()
        deleteTracks()
        insertTracks(tracks)
        insertPlaylists(playlists)
        insertMembers(members)
        insertMemberTokens(memberTokens)
    }
}
