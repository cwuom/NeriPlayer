package moe.ouom.neriplayer.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "local_playlist_sync_config")
data class LocalPlaylistSyncConfigEntity(
    @PrimaryKey
    @ColumnInfo(name = "playlist_id")
    val playlistId: Long,
    @ColumnInfo(name = "auto_sync_enabled")
    val autoSyncEnabled: Boolean,
    @ColumnInfo(name = "last_synced_at")
    val lastSyncedAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)

@Entity(
    tableName = "local_playlist_sync_source",
    primaryKeys = ["playlist_id", "source_key"],
    foreignKeys = [
        ForeignKey(
            entity = LocalPlaylistSyncConfigEntity::class,
            parentColumns = ["playlist_id"],
            childColumns = ["playlist_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(
            value = ["playlist_id", "sort_order"],
            name = "index_local_playlist_sync_source_order"
        )
    ]
)
data class LocalPlaylistSyncSourceEntity(
    @ColumnInfo(name = "playlist_id")
    val playlistId: Long,
    @ColumnInfo(name = "source_key")
    val sourceKey: String,
    @ColumnInfo(name = "source_type")
    val sourceType: String,
    @ColumnInfo(name = "remote_id")
    val remoteId: Long,
    @ColumnInfo(name = "remote_sub_id")
    val remoteSubId: Long,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "cover_url")
    val coverUrl: String?,
    val enabled: Boolean,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "last_synced_at")
    val lastSyncedAt: Long,
    @ColumnInfo(name = "last_snapshot_signature")
    val lastSnapshotSignature: String?,
    @ColumnInfo(name = "last_track_count")
    val lastTrackCount: Int,
    @ColumnInfo(name = "last_status")
    val lastStatus: String,
    @ColumnInfo(name = "last_error_message")
    val lastErrorMessage: String?
)

@Entity(
    tableName = "local_playlist_sync_managed_track",
    primaryKeys = ["playlist_id", "source_key", "identity_key"],
    foreignKeys = [
        ForeignKey(
            entity = LocalPlaylistSyncSourceEntity::class,
            parentColumns = ["playlist_id", "source_key"],
            childColumns = ["playlist_id", "source_key"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(
            value = ["playlist_id", "identity_key"],
            name = "index_local_playlist_sync_managed_track_identity"
        )
    ]
)
data class LocalPlaylistSyncManagedTrackEntity(
    @ColumnInfo(name = "playlist_id")
    val playlistId: Long,
    @ColumnInfo(name = "source_key")
    val sourceKey: String,
    @ColumnInfo(name = "identity_key")
    val identityKey: String,
    val state: String,
    /** 同步加进歌单时这首歌的成员标识，用户移出后又手动加回来的会对不上 */
    @ColumnInfo(name = "membership_token")
    val membershipToken: String? = null
)
