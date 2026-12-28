package moe.ouom.neriplayer.core.download.execution.clear

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.execution.DownloadExecutionHostTestSupport
import moe.ouom.neriplayer.core.download.storage.facade.CancelledDownloadCleanupTestSupport
import moe.ouom.neriplayer.core.player.download.runtime.cleanupCancelledPendingArtifactsWithLease
import moe.ouom.neriplayer.core.player.download.runtime.withDefaultDownloadRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class ManagedDownloadDirectoryMutationFenceLeaseTest {

    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun `a cancelled caller still cleans pending files and releases the directory for migration`() = runTest {
        withDefaultDownloadRoot(directory) { app, root ->
            val (audio, metadata) = CancelledDownloadCleanupTestSupport(app, root).writePendingPair()
            var cleaned: Int? = null
            launch {
                cancel()
                cleaned = cleanupCancelledPendingArtifactsWithLease(app, "key", "op").cleanedCount
            }.join()

            assertEquals(2, cleaned)
            assertFalse(audio.exists())
            assertFalse(metadata.exists())
            withTimeout(1_000L) { ManagedDownloadDirectoryMutationFence.closeAndDrain() }.close()
        }
    }

    @Test
    fun `cleanup reports a deferred operation while the directory is moving`() = runTest {
        ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
            val result = cleanupCancelledPendingArtifactsWithLease(context, "key", "op")
            assertEquals(1, result.failedCount)
        }
    }

    @Test
    fun `cancellation while reading the migration gate reaches the cleanup caller`() = runTest {
        val cancelled = CancellationException("directory state cancelled")
        `when`(context.applicationContext).thenReturn(context).thenThrow(cancelled)

        val error = runCatching {
            cleanupCancelledPendingArtifactsWithLease(context, "key", "op")
        }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertEquals(cancelled.message, error?.message)
    }

    @Test
    fun `a failed directory read reports unfinished cleanup and releases the delete lease`() = runTest {
        // 存储层会把普通异常转成统计结果，读取错误详情时再次失败才能传到租约持有方
        var readErrorDetails = false
        val unavailable = object : IOException() {
            override val message: String
                get() {
                    readErrorDetails = true
                    throw IOException("provider disconnected")
                }
        }
        val external = object : File(directory.root, "external") {
            override fun isAbsolute(): Boolean = throw unavailable
        }
        `when`(context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC)).thenReturn(external)

        val result = cleanupCancelledPendingArtifactsWithLease(context, "key", "op")

        assertTrue(readErrorDetails)
        assertEquals(1, result.failedCount)
        assertEquals(0, result.cleanedCount)
        withTimeout(1_000L) { ManagedDownloadDirectoryMutationFence.closeAndDrain() }.close()
    }

    @Test
    fun `cancellation while resolving the download directory propagates and frees the lease`() = runTest {
        val external = object : File(directory.root, "external") {
            override fun isAbsolute(): Boolean = throw CancellationException("storage cancelled")
        }
        `when`(context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC)).thenReturn(external)

        val error = runCatching {
            cleanupCancelledPendingArtifactsWithLease(context, "key", "op")
        }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertEquals("storage cancelled", error?.message)
        withTimeout(1_000L) { ManagedDownloadDirectoryMutationFence.closeAndDrain() }.close()
    }

    private val context = mock(Context::class.java).also { context ->
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSharedPreferences(anyString(), anyInt()))
            .thenReturn(DownloadExecutionHostTestSupport.StatefulSharedPreferences())
    }

    @Test
    fun `directory mutation waits for held leases and refuses new ones until it reopens`() = runTest {
        assertFalse(ManagedDownloadDirectoryMutationFence.isActive(context))
        val deleteLease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(context)
        assertNotNull(deleteLease)
        val mutation = async { ManagedDownloadDirectoryMutationFence.closeAndDrain() }
        try {
            runCurrent()
            assertFalse(mutation.isCompleted)
            assertTrue(ManagedDownloadDirectoryMutationFence.isActive(context))
            assertNull(ManagedDownloadDirectoryMutationFence.acquireRecoveryLeaseOrNull(context))
            assertNull(ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(context))

            deleteLease?.close()
            runCurrent()
            assertTrue(mutation.isCompleted)
        } finally {
            deleteLease?.close()
            mutation.await().close()
        }

        assertFalse(ManagedDownloadDirectoryMutationFence.isActive(context))
        val recoveryLease = ManagedDownloadDirectoryMutationFence.acquireRecoveryLeaseOrNull(context)
        assertNotNull(recoveryLease)
        val nextMutation = async { ManagedDownloadDirectoryMutationFence.closeAndDrain() }
        try {
            runCurrent()
            assertFalse(nextMutation.isCompleted)
        } finally {
            recoveryLease?.close()
            nextMutation.await().close()
        }
        assertFalse(ManagedDownloadDirectoryMutationFence.isActive(context))
    }
}
