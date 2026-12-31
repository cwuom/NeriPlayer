package moe.ouom.neriplayer.data.local.database.migration.library

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object SongSubtitleMigration : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `platform_playlist_cache_track` ADD COLUMN `subtitle` TEXT")
        db.execSQL("ALTER TABLE `playback_queue_song` ADD COLUMN `subtitle` TEXT")
        db.execSQL("ALTER TABLE `play_history` ADD COLUMN `subtitle` TEXT")
    }
}

internal object DownloadedSongSubtitleMigration : Migration(28, 29) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `managed_library_item` ADD COLUMN `subtitle` TEXT")
    }
}
