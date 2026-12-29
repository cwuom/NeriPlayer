package moe.ouom.neriplayer.core.startup

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.startup.legacy.LegacyJsonCleanupCoordinator
import moe.ouom.neriplayer.data.local.database.DatabaseOpenException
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

    /** 装回旧版本时，数据库是更新的版本写的，连打开都不行 */
    @Test
    fun aDatabaseThatCannotBeOpenedWaitsAsWell() = runBlocking {
        val opened = NeriUserDataDatabase.replaceForTest(null)
        // 没有清单时不知道主进程叫什么，数据库会先因为这个打不开
        context.applicationInfo.processName = Application.getProcessName()
        val file = context.getDatabasePath(NeriUserDataDatabase.DATABASE_NAME).apply { parentFile?.mkdirs() }
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { it.version = 9_999 }
            assertThrows(DatabaseOpenException::class.java) { LegacyJsonCleanupCoordinator(context) }
            assertNull(LegacyJsonCleanupScheduler.storageStepOrNull { LegacyJsonCleanupCoordinator(context) })
        } finally {
            NeriUserDataDatabase.replaceForTest(opened)
            context.deleteDatabase(NeriUserDataDatabase.DATABASE_NAME)
        }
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
