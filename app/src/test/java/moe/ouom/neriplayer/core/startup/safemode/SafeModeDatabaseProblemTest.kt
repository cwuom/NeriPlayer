package moe.ouom.neriplayer.core.startup.safemode

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.local.database.DatabaseVersionState
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.ui.screen.safemode.safeModeReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SafeModeDatabaseProblemTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = context.getDatabasePath(NeriUserDataDatabase.DATABASE_NAME)

    @Before
    fun forgetEarlierCheck() = clearDatabase()

    @After
    fun clearDatabase() {
        context.deleteDatabase(NeriUserDataDatabase.DATABASE_NAME)
        SafeModeManager.databaseProblem(context, recheck = true)
    }

    @Test
    fun `data written by a newer app opens safe mode until a compatible database is found`() {
        assertFalse(SafeModeManager.shouldEnterSafeMode(context))
        writeVersion(NeriUserDataDatabase.FINAL_DB_VERSION + 1)

        assertNull("the answer is kept for the whole process", SafeModeManager.databaseProblem(context))
        val problem = SafeModeManager.databaseProblem(context, recheck = true)
        assertTrue(problem is DatabaseVersionState.NewerThanApp)
        assertTrue(SafeModeManager.shouldEnterSafeMode(context))
        assertEquals(R.string.safe_mode_database_newer, safeModeReason(problem))

        writeVersion(NeriUserDataDatabase.FINAL_DB_VERSION)
        assertNull(SafeModeManager.databaseProblem(context, recheck = true))
        assertFalse(SafeModeManager.shouldEnterSafeMode(context))
    }

    @Test
    fun `each reason has its own explanation`() {
        assertEquals(R.string.safe_mode_subtitle, safeModeReason(null))
        assertEquals(
            R.string.safe_mode_database_unreadable,
            safeModeReason(DatabaseVersionState.Unreadable(IllegalStateException("broken")))
        )
    }

    @Test
    fun `a database that cannot be opened still gives the user a report to export`() = runBlocking {
        assertNull(SafeModeManager.readPendingCrashReport(context))
        writeVersion(NeriUserDataDatabase.FINAL_DB_VERSION + 1)
        SafeModeManager.databaseProblem(context, recheck = true)

        val report = requireNotNull(SafeModeManager.readPendingCrashReport(context))
        assertTrue(report.previewContent.contains("supported: ${NeriUserDataDatabase.FINAL_DB_VERSION}"))
        assertEquals(report.previewContent, SafeModeManager.readFullCrashReport(report.file))
        assertEquals(report.file, SafeModeManager.readPendingCrashReport(context)?.file)
        assertFalse("the report must not keep safe mode open", SafeModeCrashReports(context).hasPendingReport())
    }

    private fun writeVersion(version: Int) {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = version }
    }
}
