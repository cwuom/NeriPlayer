package moe.ouom.neriplayer.data.local.database.migration

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackHeartbeatMigrationTest {
    @Test
    fun `version 25 queue keeps its position with no heartbeat ownership`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .callback(object : SupportSQLiteOpenHelper.Callback(25) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    NeriUserDataDatabase.MIGRATION_7_8.migrate(db)
                    db.execSQL("INSERT INTO playback_queue_state " +
                        "(id, current_index, position_ms, should_resume_playback, updated_at) VALUES (1, 2, 1500, 1, 42)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            NeriUserDataDatabase.allMigrations().single { it.startVersion == 25 }.migrate(db)
            db.query("SELECT current_index, position_ms, heartbeat_mode, heartbeat_inserted_keys_json " +
                "FROM playback_queue_state WHERE id = 1").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(2, row.getInt(0))
                assertEquals(1_500L, row.getLong(1))
                assertTrue(row.isNull(2))
                assertTrue(row.isNull(3))
            }
        }
    }
}
