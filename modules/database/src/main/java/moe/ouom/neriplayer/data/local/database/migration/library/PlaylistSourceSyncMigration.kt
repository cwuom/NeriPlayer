package moe.ouom.neriplayer.data.local.database.migration.library

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** 新增本地歌单多源自动同步配置、来源状态与托管曲目表，不改动已有表。 */
internal object PlaylistSourceSyncMigration : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `local_playlist_sync_config` (" +
                "`playlist_id` INTEGER NOT NULL, " +
                "`auto_sync_enabled` INTEGER NOT NULL, " +
                "`last_synced_at` INTEGER NOT NULL, " +
                "`updated_at` INTEGER NOT NULL, " +
                "PRIMARY KEY(`playlist_id`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `local_playlist_sync_source` (" +
                "`playlist_id` INTEGER NOT NULL, " +
                "`source_key` TEXT NOT NULL, " +
                "`source_type` TEXT NOT NULL, " +
                "`remote_id` INTEGER NOT NULL, " +
                "`remote_sub_id` INTEGER NOT NULL, " +
                "`display_name` TEXT NOT NULL, " +
                "`cover_url` TEXT, " +
                "`enabled` INTEGER NOT NULL, " +
                "`sort_order` INTEGER NOT NULL, " +
                "`last_synced_at` INTEGER NOT NULL, " +
                "`last_snapshot_signature` TEXT, " +
                "`last_track_count` INTEGER NOT NULL, " +
                "`last_status` TEXT NOT NULL, " +
                "`last_error_message` TEXT, " +
                "PRIMARY KEY(`playlist_id`, `source_key`), " +
                "FOREIGN KEY(`playlist_id`) REFERENCES `local_playlist_sync_config`(`playlist_id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_local_playlist_sync_source_order` " +
                "ON `local_playlist_sync_source` (`playlist_id`, `sort_order`)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `local_playlist_sync_managed_track` (" +
                "`playlist_id` INTEGER NOT NULL, " +
                "`source_key` TEXT NOT NULL, " +
                "`identity_key` TEXT NOT NULL, " +
                "`first_seen_at` INTEGER NOT NULL, " +
                "`last_seen_at` INTEGER NOT NULL, " +
                "PRIMARY KEY(`playlist_id`, `source_key`, `identity_key`), " +
                "FOREIGN KEY(`playlist_id`, `source_key`) " +
                "REFERENCES `local_playlist_sync_source`(`playlist_id`, `source_key`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_local_playlist_sync_managed_track_identity` " +
                "ON `local_playlist_sync_managed_track` (`playlist_id`, `identity_key`)"
        )
    }
}
