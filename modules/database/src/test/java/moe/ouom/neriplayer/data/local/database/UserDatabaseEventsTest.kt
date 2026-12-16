package moe.ouom.neriplayer.data.local.database

import android.app.Application
import android.content.Context
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock

@RunWith(AndroidJUnit4::class)
class UserDatabaseEventsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val events = CopyOnWriteArrayList<Pair<String, Throwable?>>()

    @Before fun listen() {
        context.applicationInfo.processName = Application.getProcessName()
        context.deleteDatabase(NeriUserDataDatabase.DATABASE_NAME)
        UserDatabaseEvents.bind { message, error -> events += message to error }
    }

    @After fun stopListening() {
        UserDatabaseEvents.bind(null)
        context.deleteDatabase(NeriUserDataDatabase.DATABASE_NAME)
    }

    @Test fun `opening a new database reports the missing file creation and version`() {
        val database = NeriUserDataDatabase.create(context)
        try {
            database.openHelper.writableDatabase
        } finally {
            database.close()
        }

        assertEquals(
            listOf(
                "User database file: Missing",
                "User database created",
                "User database opened: version=${NeriUserDataDatabase.FINAL_DB_VERSION}"
            ),
            events.map { it.first }
        )
    }

    @Test fun `an upgrade reports its versions and keeps throwing the original failure`() {
        val failure = IllegalStateException("column already exists")
        val db = mock(SupportSQLiteDatabase::class.java)

        migration { }.reported().migrate(db)
        val thrown = assertThrows(IllegalStateException::class.java) { migration { throw failure }.reported().migrate(db) }

        assertSame(failure, thrown)
        assertTrue(events[0].first, events[0].first.startsWith("User database upgraded 7 -> 8 in "))
        assertTrue(events[1].first, events[1].first.startsWith("User database upgrade 7 -> 8 failed after "))
        assertSame(failure, events[1].second)
    }

    private fun migration(work: () -> Unit) = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) = work()
    }
}
