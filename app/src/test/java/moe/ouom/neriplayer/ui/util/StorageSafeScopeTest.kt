package moe.ouom.neriplayer.ui.util

import android.app.Application
import android.database.sqlite.SQLiteFullException
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.crash.isIsolatedCoroutineFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 直接运行 Compose 的重组循环，和真实窗口的接法一样；测试规则自带的环境不会因协程失败而停掉界面 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class StorageSafeScopeTest {
    private class Reported(val error: Throwable, val isolated: Boolean)

    private class QueueDispatcher : CoroutineDispatcher() {
        private val tasks = ConcurrentLinkedQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks += block
        }

        fun drain() = generateSequence(tasks::poll).forEach(Runnable::run)
    }

    private object NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
    private val threadHandler = Thread.currentThread().uncaughtExceptionHandler
    private val reported = CopyOnWriteArrayList<Reported>()
    private val dispatcher = QueueDispatcher()
    private val clock = BroadcastFrameClock()
    private val value = mutableIntStateOf(0)
    private val visible = mutableStateOf(true)
    private var frameTime = 0L
    private var drawn = -1
    private lateinit var recomposer: Recomposer
    private lateinit var scope: CoroutineScope

    @Before
    fun recordUncaughtFailures() {
        val recorder = Thread.UncaughtExceptionHandler { _, error ->
            reported += Reported(error, isIsolatedCoroutineFailure(error))
        }
        Thread.setDefaultUncaughtExceptionHandler(recorder)
        Thread.currentThread().uncaughtExceptionHandler = recorder
    }

    @After
    fun restoreHandlers() {
        recomposer.cancel()
        settle()
        Thread.setDefaultUncaughtExceptionHandler(defaultHandler)
        Thread.currentThread().uncaughtExceptionHandler = threadHandler
        // 协程测试库会记下没人接的异常，留到下一个用 runTest 的测试才报出来
        runCatching { runTest { } }
    }

    @Test
    fun `a failed write in an ordinary screen scope freezes the screen and has to end the app`() =
        assertFreezes(EmptyCoroutineContext)

    @Test
    fun `leaving the main thread does not save an ordinary screen scope`() = assertFreezes(Dispatchers.IO)

    @Test
    fun `settings that cannot be saved leave the screen working`() {
        show { rememberStorageSafeScope() }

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
        show { rememberStorageSafeScope() }
        val bug = IllegalStateException("bug")

        failAndWait(EmptyCoroutineContext, bug)

        assertEquals(listOf<Throwable>(bug), reported.map(Reported::error))
        assertFalse(reported.single().isolated)
    }

    @Test
    fun `work ends together with the screen`() {
        show { rememberStorageSafeScope() }
        assertTrue(scope.isActive)

        visible.value = false
        settle()

        assertFalse(scope.isActive)
    }

    private fun assertFreezes(context: CoroutineContext) {
        show { rememberCoroutineScope() }

        failAndWait(context, SQLiteFullException("disk"))
        value.intValue++
        settle()

        assertNotEquals(value.intValue, drawn)
        assertTrue(reported.isNotEmpty())
        assertFalse(reported.any(Reported::isolated))
    }

    private fun show(rememberScope: @Composable () -> CoroutineScope) {
        val context = dispatcher + clock
        recomposer = Recomposer(context)
        CoroutineScope(context).launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
        Composition(NoNodes, recomposer).setContent {
            if (visible.value) {
                scope = rememberScope()
                val current = value.intValue
                SideEffect { drawn = current }
            }
        }
        value.intValue++
        settle()
        assertEquals(value.intValue, drawn)
    }

    private fun failAndWait(context: CoroutineContext, error: Throwable) {
        val job = scope.launch(context) { throw error }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!job.isCompleted && System.nanoTime() < deadline) {
            settle()
            Thread.sleep(1)
        }
        assertTrue(job.isCompleted)
        settle()
    }

    private fun settle() = repeat(3) {
        Snapshot.sendApplyNotifications()
        dispatcher.drain()
        clock.sendFrame(frameTime++)
        dispatcher.drain()
    }
}
