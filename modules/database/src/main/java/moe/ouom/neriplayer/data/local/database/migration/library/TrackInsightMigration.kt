package moe.ouom.neriplayer.data.local.database.migration.library

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** 新增逐曲高潮与情绪记录，不改动已有表。 */
internal object TrackInsightMigration : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE track_insight (identity_key TEXT NOT NULL, source TEXT NOT NULL, " +
                "chorus TEXT, moods TEXT, tags TEXT NOT NULL, bpm INTEGER, subject TEXT, audio_ms INTEGER, " +
                "revision INTEGER NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY(identity_key, source))"
        )
        db.execSQL("CREATE INDEX index_track_insight_updated_at ON track_insight(updated_at)")
    }
}
