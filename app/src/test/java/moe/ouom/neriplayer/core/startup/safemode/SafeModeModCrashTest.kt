package moe.ouom.neriplayer.core.startup.safemode

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.keepModCrashClues
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.openModCrashClues
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.util.crash.CrashReportStore
import moe.ouom.neriplayer.util.crash.CrashReportStore.CrashOrigin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SafeModeModCrashTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val mods = File(context.filesDir, "mods")
    private val report get() = File(checkNotNull(ExceptionHandler.resolveCrashDirectory(context)), "crash.log")

    @Before
    fun install() {
        mods.mkdirs()
        File(mods, "index.json").writeText(Json.encodeToString(listOf(InstalledMod(ModManifest("a.b", ModKind.Neri, "雪花"), "", enabled = true))))
    }

    @After
    fun tidy() {
        mods.deleteRecursively()
        CrashReportStore.clearPendingCrashReport(context)
        // 这一条记在进程里，不清掉会影响后面的测试
        SafeModeManager.settleModCrash(context)
    }

    private fun crash(origin: CrashOrigin, clues: String) {
        report.writeText("Thread: main")
        CrashReportStore.markPendingCrash(context, report, origin)
        File(mods, "running.json").writeText(clues)
    }

    private val index get() = File(mods, "index.json").readText()

    @Test
    fun `a crash caused by a mod turns it off and the app starts normally`() {
        crash(CrashOrigin.Jvm, """{"thrownBy":"a.b","message":"IllegalStateException: x"}""")
        SafeModeManager.settleModCrash(context)
        assertFalse(SafeModeManager.shouldEnterSafeMode(context))
        assertTrue(index, "\"halt\":\"crashed\"" in index)
    }

    @Test
    fun `a freeze is never blamed on a mod`() {
        crash(CrashOrigin.Anr, """{"thrownBy":"a.b"}""")
        SafeModeManager.settleModCrash(context)
        assertTrue(SafeModeManager.shouldEnterSafeMode(context))
        assertFalse(index, "halt" in index)
    }

    @Test
    fun `when it is not certain safe mode names the mods and turns them off on request`() = runBlocking {
        crash(CrashOrigin.Jvm, """{"active":{"view":["a.b"]},"onMain":true}""")
        SafeModeManager.settleModCrash(context)
        assertTrue(SafeModeManager.shouldEnterSafeMode(context))
        assertEquals(listOf("雪花"), SafeModeManager.suspectedMods(context, report))
        assertEquals(1, SafeModeManager.disableSuspectedMods(context))
        assertEquals(emptyList<String>(), SafeModeManager.suspectedMods(context, report))
    }

    /** 空间满了写不成报告，也不能一直启动、一直崩溃 */
    @Test
    fun `a crash that left no report still opens safe mode`() = runBlocking {
        File(mods, "running.json").writeText("""{"active":{"view":["a.b"]},"onMain":true,"message":"IllegalStateException: x"}""")
        SafeModeManager.settleModCrash(context)
        assertTrue(SafeModeManager.shouldEnterSafeMode(context))
        assertEquals(listOf("雪花"), SafeModeManager.suspectedMods(context, null))
        SafeModeManager.restoreNormalStartup(context)
        assertFalse(SafeModeManager.shouldEnterSafeMode(context))
        SafeModeManager.settleModCrash(context)
        assertFalse("the user has seen it", SafeModeManager.shouldEnterSafeMode(context))
    }

    /** 实际的顺序：先把模组系统启动起来，再清掉上次的记录 */
    @Test
    fun `the last crash is forgotten although the mods are already running`() {
        File(mods, "running.json").writeText("""{"active":{"view":["a.b"]},"onMain":true,"message":"IllegalStateException: x"}""")
        SafeModeManager.settleModCrash(context)
        assertTrue(SafeModeManager.shouldEnterSafeMode(context))
        openModCrashClues(context)
        SafeModeManager.restoreNormalStartup(context)
        SafeModeManager.settleModCrash(context)
        assertFalse(SafeModeManager.shouldEnterSafeMode(context))
    }

    /** 报告没写成时，系统记着应用是怎么退出的 */
    @Test
    fun `a native crash that only the system knows about opens safe mode`() {
        fun startAfter(reason: Int, process: String = context.packageName): Boolean {
            File(mods, "running.json").writeText("""{"active":{"sound":["a.b"]}}""")
            shadowOf(context.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
                ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setReason(reason).setProcessName(process)
                    .setTimestamp(System.currentTimeMillis() + 60_000).build()
            )
            SafeModeManager.settleModCrash(context)
            return SafeModeManager.shouldEnterSafeMode(context)
        }
        assertFalse("the system needed the memory", startAfter(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertFalse("a script has its own process", startAfter(ApplicationExitInfo.REASON_CRASH_NATIVE, "${context.packageName}:mods"))
        assertTrue(startAfter(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertFalse(index, "halt" in index)
    }

    @Test
    fun `a normal start leaves the mods alone`() {
        SafeModeManager.settleModCrash(context)
        assertFalse(SafeModeManager.shouldEnterSafeMode(context))
        assertFalse("halt" in index)
    }

    /** 从崩溃处理器写下记录，到下次启动停用它，走一遍完整的过程 */
    @Test
    fun `an uncaught exception from a mod is found again at the next start`() {
        val error = IllegalStateException("boom")
        val watch = CoroutineScope(Dispatchers.Unconfined).apply { launch { keepModCrashClues(context) } }
        ModCrashWatch.passing("a.b", error)
        ModCrashWatch.crashed(RuntimeException(error), onMain = true)
        watch.cancel()
        report.writeText("Thread: main")
        CrashReportStore.markPendingCrash(context, report, CrashOrigin.Jvm)
        SafeModeManager.settleModCrash(context)
        assertFalse(SafeModeManager.shouldEnterSafeMode(context))
        assertTrue(index, "IllegalStateException: boom" in index)
    }
}
