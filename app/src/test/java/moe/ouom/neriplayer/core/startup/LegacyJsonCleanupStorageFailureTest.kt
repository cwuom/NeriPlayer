package moe.ouom.neriplayer.core.startup

import android.content.Context
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.startup.legacy.LegacyJsonCleanupCoordinator
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 启动后的清理在后台协程里跑，漏出去的异常会让应用闪退 */
@RunWith(AndroidJUnit4::class)
@Config(manifest = Config.NONE, sdk = [35])
class LegacyJsonCleanupStorageFailureTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aDatabaseThatCannotBeReadWaitsForTheNextAttempt() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(context, NeriUserDataDatabase::class.java).build()
        val coordinator = LegacyJsonCleanupCoordinator(context, database)
        assertNotNull("a readable database gives a plan", LegacyJsonCleanupScheduler.storageStepOrNull { coordinator.buildPlan() })

        database.openHelper.writableDatabase.execSQL("DROP TABLE migration_metadata")
        assertThrows("nobody else catches it", SQLiteException::class.java) { runBlocking { coordinator.buildPlan() } }
        assertNull(LegacyJsonCleanupScheduler.storageStepOrNull { coordinator.buildPlan() })
        database.close()
    }

    @Test
    fun aFullDiskWaitsForTheNextAttemptAndASuccessKeepsItsResult() = runBlocking {
        assertNull(LegacyJsonCleanupScheduler.storageStepOrNull<String> { throw SQLiteFullException("database or disk is full") })
        assertEquals("done", LegacyJsonCleanupScheduler.storageStepOrNull { "done" })
    }

    @Test
    fun cancellingTheCleanupStillStopsIt() {
        assertThrows(CancellationException::class.java) {
            runBlocking { LegacyJsonCleanupScheduler.storageStepOrNull<String> { throw CancellationException("stopped") } }
        }
    }
}
