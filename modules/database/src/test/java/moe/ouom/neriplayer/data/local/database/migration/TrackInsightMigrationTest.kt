package moe.ouom.neriplayer.data.local.database.migration

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.migration.library.TrackInsightMigration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackInsightMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** 升级得到的表必须和全新安装的一致，否则 Room 会在打开时拒绝。 */
    @Test
    fun `upgraded table matches a fresh install`() {
        val fresh = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).allowMainThreadQueries().build()
        val expected = fresh.openHelper.writableDatabase.describeTrackInsight()
        fresh.close()

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(24) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build()
        )
        helper.use {
            TrackInsightMigration.migrate(it.writableDatabase)
            assertEquals(expected, it.writableDatabase.describeTrackInsight())
        }
        assertEquals(10, expected.count { it.startsWith("column") })
    }

    private fun SupportSQLiteDatabase.describeTrackInsight(): List<String> = buildList {
        query("PRAGMA table_info(track_insight)").use { rows ->
            while (rows.moveToNext()) {
                add("column ${rows.getString(1)} ${rows.getString(2)} notnull=${rows.getInt(3)} pk=${rows.getInt(5)}")
            }
        }
        query("PRAGMA index_list(track_insight)").use { rows ->
            while (rows.moveToNext()) add("index ${rows.getString(1)} unique=${rows.getInt(2)}")
        }
    }.sorted()
}
