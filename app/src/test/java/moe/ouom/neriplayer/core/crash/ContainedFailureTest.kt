package moe.ouom.neriplayer.core.crash

import android.database.sqlite.SQLiteFullException
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainedFailureTest {
    @Test
    fun `full disks unreadable files and revoked folders are storage failures even when wrapped`() {
        assertTrue(IOException("read").isStorageFailure())
        assertTrue(SQLiteFullException("database or disk is full").isStorageFailure())
        assertTrue(SecurityException("folder revoked").isStorageFailure())
        assertTrue(RuntimeException(IllegalStateException(IOException("write"))).isStorageFailure())
    }

    @Test
    fun `programming errors are never treated as storage failures`() {
        listOf(IllegalStateException("bug"), NullPointerException(), IndexOutOfBoundsException(), OutOfMemoryError())
            .forEach { assertFalse(it.toString(), it.isStorageFailure()) }
        assertFalse(cyclicFailure().isStorageFailure())
    }

    @Test
    fun `only a full disk asks for the storage notice`() {
        assertTrue(SQLiteFullException().isStorageFull())
        assertTrue(IOException("write failed: ENOSPC (No space left on device)").isStorageFull())
        assertFalse(IOException("timeout").isStorageFull())
    }

    @Test
    fun `only a failed coroutine can be left behind and an escaped exception still ends the app`() {
        val fromCoroutine = CompletableFuture<Boolean>()
        val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task).apply {
                setUncaughtExceptionHandler { _, error -> fromCoroutine.complete(isIsolatedCoroutineFailure(error)) }
            }
        }
        val fromThread = CompletableFuture<Boolean>()
        try {
            CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher()).launch { throw IOException("disk") }
            assertTrue(fromCoroutine.get(5, TimeUnit.SECONDS))
            assertEquals("still running", worker.submit<String> { "still running" }.get(5, TimeUnit.SECONDS))

            Thread { throw IOException("disk") }.apply {
                setUncaughtExceptionHandler { _, error -> fromThread.complete(isIsolatedCoroutineFailure(error)) }
                start()
            }
            assertFalse(fromThread.get(5, TimeUnit.SECONDS))
        } finally {
            worker.shutdownNow()
            // 协程测试库会记下没人接的异常，留到下一个用 runTest 的测试才报出来，会让不相干的测试失败
            runCatching { runTest { } }
        }
    }

    private fun cyclicFailure(): Throwable {
        val first = IllegalStateException("first")
        val second = IllegalStateException("second", first)
        first.initCause(second)
        return first
    }
}
