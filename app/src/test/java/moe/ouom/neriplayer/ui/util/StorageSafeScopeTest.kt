package moe.ouom.neriplayer.ui.util

import android.app.Application
import android.database.sqlite.SQLiteFullException
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.crash.isIsolatedCoroutineFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 用真实窗口的 Compose 环境，测试规则自带的环境不会因协程失败而停掉界面 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class StorageSafeScopeTest {
    private class Reported(val error: Throwable, val isolated: Boolean)

    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
    private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
    private val mainHandler = Thread.currentThread().uncaughtExceptionHandler
    private val reported = CopyOnWriteArrayList<Reported>()
    private val value = mutableIntStateOf(0)
    private val visible = mutableStateOf(true)
    private var drawn = -1
    private lateinit var scope: CoroutineScope

    @Before
    fun recordUncaughtFailures() {
        val recorder = Thread.UncaughtExceptionHandler { _, error ->
            reported += Reported(error, isIsolatedCoroutineFailure(error))
        }
        Thread.setDefaultUncaughtExceptionHandler(recorder)
        Thread.currentThread().uncaughtExceptionHandler = recorder
        controller.setup()
    }

    @After
    fun restoreHandlers() {
        controller.close()
        Thread.setDefaultUncaughtExceptionHandler(defaultHandler)
        Thread.currentThread().uncaughtExceptionHandler = mainHandler
        // 协程测试库会记下没人接的异常，留到下一个用 runTest 的测试才报出来
        runCatching { runTest { } }
    }

    @Test
    fun `a failure in an ordinary screen scope stops the whole screen and must end the app`() {
        for (context in listOf(EmptyCoroutineContext, Dispatchers.IO)) {
            controller.newScreen { rememberCoroutineScope() }
            reported.clear()

            scope.launch(context) { throw SQLiteFullException("disk") }
            settleUntil { reported.isNotEmpty() }

            assertFalse("$context", reported.any(Reported::isolated))
            value.intValue++
            settle()
            assertTrue("$context", drawn != value.intValue)
        }
    }

    @Test
    fun `settings that cannot be saved leave the screen working`() {
        controller.newScreen { rememberStorageSafeScope() }

        failAndWait(EmptyCoroutineContext, SQLiteFullException("disk"))
        failAndWait(Dispatchers.IO, IOException("ENOSPC"))
        value.intValue++
        settle()

        assertEquals(value.intValue, drawn)
        assertTrue(scope.isActive)
        assertTrue(reported.isEmpty())
    }

    @Test
    fun `other failures are still reported as crashes`() {
        controller.newScreen { rememberStorageSafeScope() }
        val bug = IllegalStateException("bug")

        failAndWait(EmptyCoroutineContext, bug)

        assertEquals(listOf<Throwable>(bug), reported.map(Reported::error))
        assertFalse(reported.single().isolated)
    }

    @Test
    fun `work ends together with the screen`() {
        controller.newScreen { rememberStorageSafeScope() }
        assertTrue(scope.isActive)

        visible.value = false
        settle()

        assertFalse(scope.isActive)
    }

    private fun org.robolectric.android.controller.ActivityController<ComponentActivity>.newScreen(
        rememberScope: @Composable () -> CoroutineScope
    ) {
        recreate()
        get().setContent {
            if (visible.value) {
                scope = rememberScope()
                val current = value.intValue
                SideEffect { drawn = current }
            }
        }
        settle()
        assertEquals(value.intValue, drawn)
    }

    private fun failAndWait(context: CoroutineContext, error: Throwable) {
        val job = scope.launch(context) { throw error }
        settleUntil { job.isCompleted }
    }

    private fun settleUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!done() && System.nanoTime() < deadline) {
            settle()
            Thread.sleep(5)
        }
        assertTrue(done())
        settle()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
}
